package com.nuvio.tv.core.debrid

import com.nuvio.tv.core.streams.ServicePlaybackGrantRegistry
import com.nuvio.tv.core.streams.ServicePlaybackOrigin
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.stream.AutomaticStreamAttempt
import com.nuvio.tv.ui.screens.stream.resolveAutomaticStreamFallback
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DirectDebridResolutionBudgetTest {
    @Test fun `resolution and cached playback each use one verified settings read before dispatch and one before grant`() = runTest {
        val h = Harness(this, fallback = false)
        runCurrent() // The long-lived account observer has already subscribed.
        var reads = 0
        every { h.store.settings } returns h.settings.onStart { reads++ }
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers {
            assertEquals(1, reads)
            h.success
        }

        assertTrue(h.resolver.resolve(source(), null, null) is DirectDebridResolveResult.Success)
        assertEquals(2, reads)
        coVerify(exactly = 2) { h.store.playbackCredentialsForProfile(1) }
        reads = 0
        assertNotNull(h.resolver.cachedPlayableStream(source(), null, null))
        assertEquals(2, reads)
        coVerify(exactly = 4) { h.store.playbackCredentialsForProfile(1) }
        coVerify(exactly = 0) { h.store.credentialForProfile(any(), any()) }
        coVerify(exactly = 1) { h.ad.resolve(any(), any(), any(), any()) }
    }

    @Test fun `queued save checks the exact granted URL and the live viewer without another settings read`() = runTest {
        val h = Harness(this, fallback = false)
        coEvery { h.ad.resolve(any(), any(), any(), any()) } returns h.success
        assertTrue(h.resolver.resolve(source(), null, null) is DirectDebridResolveResult.Success)
        val permitted = h.resolver.preparePlaybackPermitCheck(h.success.url)

        assertTrue(permitted())
        assertFalse(h.resolver.preparePlaybackPermitCheck(h.success.url + "?different")())
        h.selection.incrementAndGet()
        assertFalse(permitted())
        coVerify(exactly = 2) { h.store.playbackCredentialsForProfile(1) }
    }

    @Test fun `a mismatched account snapshot never dispatches to a service`() = runTest {
        val h = Harness(this)
        coEvery { h.store.playbackCredentialsForProfile(1) } answers { h.keys() + (DebridProviders.ALL_DEBRID_ID to "other-fixture") }
        assertEquals(DirectDebridResolveResult.MissingApiKey, h.resolver.resolve(source(), null, null))
        assertNull(h.resolver.cachedPlayableStream(source(), null, null))
        coVerify(exactly = 0) { h.ad.resolve(any(), any(), any(), any()) }
        coVerify(exactly = 0) { h.rd.resolve(any(), any(), any(), any()) }
    }

    @Test fun `an account snapshot mismatch after the provider reply still blocks the grant`() = runTest {
        val h = Harness(this, fallback = false)
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers {
            coEvery { h.store.playbackCredentialsForProfile(1) } answers { h.keys() + (DebridProviders.ALL_DEBRID_ID to "other-fixture") }
            h.success
        }
        assertEquals(DirectDebridResolveResult.Error, h.resolver.resolve(source(), null, null))
        assertFalse(h.resolver.isPlaybackAuthorized(h.success.url))
    }

    @Test fun `blank provider credentials remain part of account mismatch verification`() = runTest {
        for (provider in listOf(DebridProviders.TORBOX_ID, DebridProviders.PREMIUMIZE_ID)) {
            val h = Harness(this)
            coEvery { h.store.playbackCredentialsForProfile(1) } answers { h.keys() + (provider to "unexpected-owned-key") }
            assertEquals(DirectDebridResolveResult.MissingApiKey, h.resolver.resolve(source(), null, null))
            assertFalse(h.resolver.isPlaybackAuthorized(h.success.url))
            coVerify(exactly = 0) { h.ad.resolve(any(), any(), any(), any()) }
            coVerify(exactly = 0) { h.rd.resolve(any(), any(), any(), any()) }
        }
    }

    @Test fun `profile selection and credential changes during the bulk read prevent service dispatch`() = runTest {
        for (change in listOf("profile", "selection", "credentials")) {
            val h = Harness(this)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Map<String, String>>()
            coEvery { h.store.playbackCredentialsForProfile(1) } coAnswers {
                entered.complete(Unit)
                release.await()
            }
            val request = async { h.resolver.resolve(source(), null, null) }
            entered.await()
            when (change) {
                "profile" -> h.profile.value = 2
                "selection" -> h.selection.incrementAndGet()
                "credentials" -> h.credentials.incrementAndGet()
            }
            release.complete(h.keys())
            assertEquals(change, DirectDebridResolveResult.MissingApiKey, request.await())
            coVerify(exactly = 0) { h.ad.resolve(any(), any(), any(), any()) }
            coVerify(exactly = 0) { h.rd.resolve(any(), any(), any(), any()) }
        }
    }

    @Test fun `earlier valid parallel service wins without waiting for the stalled service deadline`() = runTest {
        val h = Harness(this)
        var stalledCancelled = false
        var winnerStartedAt = -1L
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers {
            try { awaitCancellation() } finally { stalledCancelled = true }
        }
        coEvery { h.rd.resolve(any(), any(), any(), any()) } coAnswers {
            winnerStartedAt = testScheduler.currentTime
            delay(500L)
            h.success
        }
        val request = async { h.resolver.resolve(source(), null, null) }
        runCurrent()
        assertEquals(h.success.copy(providerId = DebridProviders.REAL_DEBRID_ID), request.await())
        runCurrent()
        coVerify(exactly = 1) { h.ad.resolve(any(), any(), any(), any()) }
        coVerify(exactly = 1) { h.rd.resolve(any(), any(), any(), any()) }
        assertTrue(stalledCancelled)
        assertEquals(winnerStartedAt + 500L, testScheduler.currentTime)
        assertTrue(testScheduler.currentTime < 1_000L)
        assertTrue(h.resolver.isPlaybackAuthorized(h.success.url))
    }

    @Test fun `per service deadlines cancel every stalled operation before the overall deadline`() = runTest {
        val h = Harness(this, overall = 3_000L, service = 1_000L)
        val cancelled = mutableSetOf<String>()
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers {
            try { awaitCancellation() } finally { cancelled += DebridProviders.ALL_DEBRID_ID }
        }
        coEvery { h.rd.resolve(any(), any(), any(), any()) } coAnswers {
            try { awaitCancellation() } finally { cancelled += DebridProviders.REAL_DEBRID_ID }
        }
        val result = h.resolver.resolve(source(), null, null)
        runCurrent()
        assertEquals(DirectDebridFailureReason.TIMED_OUT, (result as DirectDebridResolveResult.Failure).detail.reason)
        assertEquals(1_250L, testScheduler.currentTime)
        assertEquals(setOf(DebridProviders.ALL_DEBRID_ID, DebridProviders.REAL_DEBRID_ID), cancelled)
        assertFalse(h.resolver.isPlaybackAuthorized(h.success.url))
        coVerify(exactly = 1) { h.ad.resolve(any(), any(), any(), any()) }
        coVerify(exactly = 1) { h.rd.resolve(any(), any(), any(), any()) }
    }

    @Test fun `overall deadline bounds all fallback attempts and never grants a timed out result`() = runTest {
        val h = Harness(this, overall = 1_500L, service = 5_000L)
        val cancelled = mutableSetOf<String>()
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers {
            try { awaitCancellation() } finally { cancelled += DebridProviders.ALL_DEBRID_ID }
        }
        coEvery { h.rd.resolve(any(), any(), any(), any()) } coAnswers {
            try { awaitCancellation() } finally { cancelled += DebridProviders.REAL_DEBRID_ID }
        }
        val result = h.resolver.resolve(source(), null, null)
        runCurrent()
        assertEquals(DirectDebridFailureReason.TIMED_OUT, (result as DirectDebridResolveResult.Failure).detail.reason)
        assertEquals(1_500L, testScheduler.currentTime)
        assertEquals(setOf(DebridProviders.ALL_DEBRID_ID, DebridProviders.REAL_DEBRID_ID), cancelled)
        assertFalse(h.resolver.isPlaybackAuthorized(h.success.url))
        coVerify(exactly = 1) { h.ad.resolve(any(), any(), any(), any()) }
        coVerify(exactly = 1) { h.rd.resolve(any(), any(), any(), any()) }
    }

    @Test fun `cancelling the only waiter cancels its service work and cannot start fallback`() = runTest {
        val h = Harness(this, fallback = false)
        val cancelled = CompletableDeferred<Unit>()
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers {
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        val request = async { h.resolver.resolve(source(), null, null) }
        runCurrent(); request.cancelAndJoin(); runCurrent()
        assertTrue(cancelled.isCompleted)
        advanceTimeBy(4_000); runCurrent()
        coVerify(exactly = 0) { h.rd.resolve(any(), any(), any(), any()) }
    }

    @Test fun `a second waiter retains the bounded shared service operation when first cancels`() = runTest {
        val h = Harness(this, fallback = false)
        val response = CompletableDeferred<DirectDebridResolveResult>()
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers { response.await() }
        val first = async { h.resolver.resolve(source(), null, null) }
        runCurrent()
        val second = async { h.resolver.resolve(source(), null, null) }
        runCurrent(); first.cancelAndJoin(); runCurrent()
        response.complete(h.success)
        assertEquals(h.success.copy(providerId = DebridProviders.ALL_DEBRID_ID), second.await())
        assertTrue(h.resolver.isPlaybackAuthorized(h.success.url))
        coVerify(exactly = 1) { h.ad.resolve(any(), any(), any(), any()) }
        coVerify(exactly = 0) { h.rd.resolve(any(), any(), any(), any()) }
    }

    @Test fun `rate limit cooldown applies to its account snapshot across sources then expires`() = runTest {
        val h = Harness(this)
        coEvery { h.ad.resolve(any(), any(), any(), any()) } returns failure(DirectDebridFailureReason.RATE_LIMITED, 10L)
        coEvery { h.rd.resolve(any(), any(), any(), any()) } returns DirectDebridResolveResult.NotCached
        val first = h.resolver.resolve(source(), null, null)
        assertEquals(DirectDebridFailureReason.RATE_LIMITED, (first as DirectDebridResolveResult.Failure).detail.reason)
        assertEquals(first, h.resolver.resolve(source("b"), null, null))
        coVerify(exactly = 1) { h.ad.resolve(any(), any(), any(), any()) }
        advanceTimeBy(10_001L); runCurrent()
        h.resolver.resolve(source("c"), null, null)
        coVerify(exactly = 2) { h.ad.resolve(any(), any(), any(), any()) }
        h.credentials.incrementAndGet()
        h.settings.value = h.settings.value.copy(allDebridApiKey = "synthetic-new-ad-account")
        runCurrent()
        h.resolver.resolve(source("d"), null, null)
        coVerify(exactly = 3) { h.ad.resolve(any(), any(), any(), any()) }
    }

    @Test fun `source recovery advances past a rejection when another provider is cooling down`() = runTest {
        val h = Harness(this)
        val rejected = source("a")
        val playable = source("b")
        coEvery { h.rd.resolve(any(), any(), any(), any()) } returns
            directDebridHttpFailure(429, DebridProviders.REAL_DEBRID_ID, retryAfterSeconds = 60L)
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers {
            if (firstArg<Stream>().getEffectiveInfoHash() == rejected.infoHash) {
                directDebridHttpFailure(451, DebridProviders.ALL_DEBRID_ID)
            } else h.success
        }
        val result = resolveAutomaticStreamFallback(initial = rejected, ranked = listOf(rejected, playable),
            eligible = { true }, selectCandidates = { it.asSequence() }, isCurrent = { true }) { stream ->
            when (val resolved = h.resolver.resolve(stream, null, null)) {
                is DirectDebridResolveResult.Success -> AutomaticStreamAttempt(playback = resolved)
                is DirectDebridResolveResult.Failure -> {
                    assertEquals(DirectDebridFailureReason.RATE_LIMITED, resolved.detail.reason)
                    assertEquals(DebridProviders.REAL_DEBRID_ID, resolved.detail.providerId)
                    assertEquals(60L, resolved.detail.retryAfterSeconds)
                    AutomaticStreamAttempt(failure = resolved)
                }
                else -> error("Unexpected resolver outcome: $resolved")
            }
        }
        assertEquals(h.success.copy(providerId = DebridProviders.ALL_DEBRID_ID), result.playback)
        assertTrue(h.resolver.isPlaybackAuthorized(h.success.url))
        coVerify(exactly = 1) { h.rd.resolve(any(), any(), any(), any()) }
    }

    @Test fun `first wrong episode response cancels pending service dispatch without a playback grant`() = runTest {
        val h = Harness(this)
        val attempted = mutableListOf<String>()
        coEvery { h.ad.resolve(any(), any(), any(), any()) } returns failure(DirectDebridFailureReason.WRONG_EPISODE)
        coEvery { h.rd.resolve(any(), any(), any(), any()) } returns DirectDebridResolveResult.Failure(
            DirectDebridFailure(DirectDebridFailureReason.WRONG_EPISODE, DebridProviders.REAL_DEBRID_ID))
        val result = h.resolver.resolve(source(), 1, 4, onProviderAttempt = { attempted += it })
        assertEquals(DirectDebridFailureReason.WRONG_EPISODE, (result as DirectDebridResolveResult.Failure).detail.reason)
        assertEquals(1, attempted.size)
        assertEquals(attempted.single(), result.detail.providerId)
        assertEquals(0L, testScheduler.currentTime)
        if (attempted.single() == DebridProviders.ALL_DEBRID_ID) {
            coVerify(exactly = 1) { h.ad.resolve(any(), any(), any(), any()) }
            coVerify(exactly = 0) { h.rd.resolve(any(), any(), any(), any()) }
        } else {
            coVerify(exactly = 0) { h.ad.resolve(any(), any(), any(), any()) }
            coVerify(exactly = 1) { h.rd.resolve(any(), any(), any(), any()) }
        }
        assertFalse(h.resolver.isPlaybackAuthorized(h.success.url))
    }

    @Test fun `base32 neutral source uses the same canonical hex hash for cache check and service resolution`() = runTest {
        val h = Harness(this, initialSettings = DebridSettings(enabled = true,
            preferredResolverProviderId = "torbox", torboxApiKey = "synthetic-tb"))
        val canonical = "0".repeat(40)
        coEvery { h.local.isCached(any(), canonical) } returns true
        var selected: Stream? = null
        coEvery { h.tb.resolve(any(), any(), any(), any()) } coAnswers {
            selected = firstArg(); h.success
        }
        assertEquals(h.success.copy(providerId = DebridProviders.TORBOX_ID),
            h.resolver.resolve(source().copy(infoHash = "A".repeat(32)), null, null))
        coVerify(exactly = 1) { h.local.isCached(any(), canonical) }
        assertEquals(canonical, selected!!.clientResolve!!.infoHash)
        assertEquals("magnet:?xt=urn:btih:$canonical", selected!!.clientResolve!!.magnetUri)
    }

    @Test fun `selected cache rate limit skips service resolve and uses account cooldown before fallback`() = runTest {
        val h = Harness(this, initialSettings = DebridSettings(enabled = true,
            preferredResolverProviderId = "torbox", torboxApiKey = "synthetic-tb", realDebridApiKey = "synthetic-rd"))
        var rateLimitedAt = -1L
        coEvery { h.local.isCached(any(), any()) } coAnswers {
            rateLimitedAt = testScheduler.currentTime
            throw DirectDebridHttpException(429, 120L)
        }
        coEvery { h.rd.resolve(any(), any(), any(), any()) } coAnswers { delay(500L); h.success }
        val winner = h.success.copy(providerId = DebridProviders.REAL_DEBRID_ID)
        assertEquals(winner, h.resolver.resolve(source(), null, null))
        assertEquals(winner, h.resolver.resolve(source("b"), null, null))
        val rateLimited = h.resolver.resolve(source("c"), null, null, allowFallback = false) as DirectDebridResolveResult.Failure
        assertEquals(DirectDebridFailureReason.RATE_LIMITED, rateLimited.detail.reason)
        val remainingSeconds = (rateLimitedAt + 120_000L - testScheduler.currentTime + 999L) / 1_000L
        assertEquals(remainingSeconds, rateLimited.detail.retryAfterSeconds)
        assertTrue(remainingSeconds in 1L..120L)
        coVerify(exactly = 1) { h.local.isCached(any(), any()) }
        coVerify(exactly = 0) { h.tb.resolve(any(), any(), any(), any()) }
        coVerify(exactly = 2) { h.rd.resolve(any(), any(), any(), any()) }
    }

    @Test fun `late shorter selected resolution retry after cannot shorten an existing account cooldown`() = runTest {
        val h = Harness(this, initialSettings = DebridSettings(enabled = true,
            preferredResolverProviderId = "alldebrid", allDebridApiKey = "synthetic-ad"))
        val longEntered = CompletableDeferred<Unit>()
        val shortEntered = CompletableDeferred<Unit>()
        val releaseLong = CompletableDeferred<Unit>()
        val releaseShort = CompletableDeferred<Unit>()
        coEvery { h.ad.resolve(any(), any(), any(), any()) } coAnswers {
            when (firstArg<Stream>().getEffectiveInfoHash()) {
                "a".repeat(40) -> { longEntered.complete(Unit); releaseLong.await(); failure(DirectDebridFailureReason.RATE_LIMITED, 120L) }
                "b".repeat(40) -> { shortEntered.complete(Unit); releaseShort.await(); failure(DirectDebridFailureReason.RATE_LIMITED, 60L) }
                else -> failure(DirectDebridFailureReason.UNAVAILABLE)
            }
        }
        val longer = async { h.resolver.resolve(source(), null, null) }
        val shorter = async { h.resolver.resolve(source("b"), null, null) }
        longEntered.await(); shortEntered.await()
        releaseLong.complete(Unit)
        assertEquals(120L, (longer.await() as DirectDebridResolveResult.Failure).detail.retryAfterSeconds)
        releaseShort.complete(Unit)
        assertEquals(60L, (shorter.await() as DirectDebridResolveResult.Failure).detail.retryAfterSeconds)
        advanceTimeBy(61_000L); runCurrent()
        val later = h.resolver.resolve(source("c"), null, null) as DirectDebridResolveResult.Failure
        assertEquals(DirectDebridFailureReason.RATE_LIMITED, later.detail.reason)
        assertEquals(59L, later.detail.retryAfterSeconds)
        coVerify(exactly = 2) { h.ad.resolve(any(), any(), any(), any()) }
    }

    private class Harness(scope: TestScope, overall: Long = 3_000L, service: Long = 1_000L,
        fallback: Boolean = true,
        initialSettings: DebridSettings = DebridSettings(enabled = true, preferredResolverProviderId = "alldebrid",
            allDebridApiKey = "synthetic-ad", realDebridApiKey = "synthetic-rd")) {
        val settings = MutableStateFlow(initialSettings.copy(connectedServiceFallbackEnabled = fallback))
        val profile = MutableStateFlow(1)
        val selection = AtomicLong(1L)
        val credentials = AtomicLong(1L)
        val ad = mockk<AllDebridDirectDebridResolver>()
        val rd = mockk<RealDebridDirectDebridResolver>()
        val tb = mockk<TorboxDirectDebridResolver>()
        val local = mockk<LocalDebridService>()
        val success = DirectDebridResolveResult.Success("https://cdn.example.test/video.mkv", "video.mkv", 123L)
        val store = mockk<DebridSettingsDataStore>()
        val resolver: DirectDebridResolver
        init {
            every { store.activeProfileId } returns profile
            every { store.activeProfileSelectionRevision } answers { selection.get() }
            every { store.activeCredentialRevision } answers { credentials.get() }
            every { store.settings } returns settings
            coEvery { store.credentialForProfile(any(), any()) } answers { settings.value.apiKeyFor(secondArg()) }
            coEvery { store.playbackCredentialsForProfile(any()) } answers { keys() }
            val grants = ServicePlaybackGrantRegistry({ scope.testScheduler.currentTime }, requireLiveOrigin = true)
            grants.bindLiveOrigin { ServicePlaybackOrigin(profile.value, selection.get(), credentials.get()) }
            resolver = DirectDebridResolver(store, tb, rd, ad, mockk(), local, scope.backgroundScope, grants,
                overallBudgetMillis = overall, serviceBudgetMillis = service, clock = { scope.testScheduler.currentTime })
        }
        fun keys() = DebridProviders.all().associate { it.id to settings.value.apiKeyFor(it.id) }
    }

    private fun failure(reason: DirectDebridFailureReason, seconds: Long? = null) =
        DirectDebridResolveResult.Failure(DirectDebridFailure(reason, "alldebrid", seconds))
    private fun source(hashCharacter: String = "a") = Stream("Synthetic", "Movie", null, null, null,
        hashCharacter.repeat(40), null, null, null, "Synthetic", null)
}
