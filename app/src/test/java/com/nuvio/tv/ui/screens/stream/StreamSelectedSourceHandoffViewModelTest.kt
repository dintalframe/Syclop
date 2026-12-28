package com.nuvio.tv.ui.screens.stream

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.debrid.DebridBitrateMetadataService
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.DirectDebridResolveResult
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.mediafacts.SelectedSourceFactsService
import com.nuvio.tv.core.mediafacts.SelectedSourceProbeResult
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.party.PartyRepository
import com.nuvio.tv.core.party.PartyUiState
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants
import com.nuvio.tv.core.streams.StreamBadgePresentation
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.core.streams.SyclopPlaybackPolicy
import com.nuvio.tv.core.torrent.TorrentSettings
import com.nuvio.tv.data.local.BingeGroupCacheDataStore
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.StreamLinkCacheDataStore
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.domain.model.*
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.screens.player.StreamSidecarSubtitles
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real VM handoff with controlled optional inspection; no Android/network/account work. */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamSelectedSourceHandoffViewModelTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    @Test fun `direct and fresh native handoffs finish while optional inspection is blocked`() = runTest {
        for (native in listOf(false, true)) withFixture(native = native) { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue("The authorized handoff must not await optional file facts.", handoff.isCompleted)
            assertEquals(f.playbackUrl, handoff.await().getOrThrow()?.url)
            assertTrue(f.probeStarted.isCompleted)
            assertFalse(f.probeFinished.isCompleted)
            assertFalse(f.vm.uiState.value.showDirectAutoPlayOverlay)
            assertNull(f.vm.uiState.value.directAutoPlayMessage)
            assertEquals(f.source.subtitles, StreamSidecarSubtitles.forUrl(f.playbackUrl))
            f.verifySaved(f.playbackUrl)
        }
    }

    @Test fun `fresh native facts are cleared before handoff even while inspection is pending`() = runTest {
        withFixture { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            val metadata = requireNotNull(f.vm.uiState.value.allStreams.single().nativeFileMetadata)
            assertEquals(200L, metadata.selectedFileBytes)
            assertNull(metadata.verifiedTracks)
            assertNull(metadata.durationMillis)
            assertNull(metadata.durationOrigin)
            assertFalse(f.probeFinished.isCompleted)
        }
    }

    @Test fun `valid late facts enrich only metadata without overlay playback or error writes`() = runTest {
        withFixture { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            f.viewerNotice()
            val before = f.vm.uiState.value
            f.probeRelease.complete(FACTS)
            runCurrent()
            assertEquals(FACTS.tracks, f.vm.uiState.value.allStreams.single().nativeFileMetadata?.verifiedTracks)
            assertEquals(300L, f.vm.uiState.value.allStreams.single().nativeFileMetadata?.selectedFileBytes)
            assertEquals(before.playbackErrorMessage, f.vm.uiState.value.playbackErrorMessage)
            assertEquals(before.directAutoPlayMessage, f.vm.uiState.value.directAutoPlayMessage)
            assertFalse(f.vm.uiState.value.showDirectAutoPlayOverlay)
            assertNull(f.vm.uiState.value.autoPlayStream)
            assertNull(f.vm.uiState.value.autoPlayPlaybackInfo)
            f.verifySaved(f.playbackUrl)
        }
    }

    @Test fun `null and failing optional probes cannot fail or change a completed handoff`() = runTest {
        for (throws in listOf(false, true)) withFixture { f ->
            f.probeBehavior = { f.probeRelease.await(); if (throws) throw IOException("owned probe failure") else null }
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            f.viewerNotice()
            val before = f.vm.uiState.value
            f.probeRelease.complete(null)
            runCurrent()
            assertEquals(before, f.vm.uiState.value)
        }
    }

    @Test fun `optional inspection is bounded without holding the playback result`() = runTest {
        withFixture { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            advanceTimeBy(5_000L)
            runCurrent()
            assertTrue("The existing 4500 ms optional probe budget must remain bounded.", f.probeCancelled.isCompleted)
            assertNull(f.vm.uiState.value.playbackErrorMessage)
            assertFalse(f.vm.uiState.value.showDirectAutoPlayOverlay)
        }
    }

    @Test fun `late grant denial is silent and cannot replace a user explanation`() = runTest {
        withFixture { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            f.viewerNotice()
            val before = f.vm.uiState.value
            f.authorized.set(false)
            f.probeRelease.complete(FACTS)
            runCurrent()
            assertEquals(before, f.vm.uiState.value)
        }
    }

    @Test fun `grant watcher failure silently cancels optional inspection`() = runTest {
        withFixture { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            f.viewerNotice()
            val before = f.vm.uiState.value
            coEvery { f.resolver.isPlaybackAuthorized(any(), any(), any(), any(), any(), any()) } throws IOException("owned authorization failure")
            ConnectedServicePlaybackGrants.registry.clear()
            runCurrent()
            assertTrue(f.probeCancelled.isCompleted)
            assertEquals(before, f.vm.uiState.value)
        }
    }

    @Test fun `optional timeout also bounds late authorization`() = runTest {
        withFixture { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            val cancelled = CompletableDeferred<Unit>()
            coEvery { f.resolver.isPlaybackAuthorized(any(), any(), any(), any(), any(), any()) } coAnswers {
                try { CompletableDeferred<Boolean>().await() }
                finally { cancelled.complete(Unit) }
            }
            val before = f.vm.uiState.value
            f.probeRelease.complete(FACTS)
            runCurrent()
            advanceTimeBy(5_000L)
            runCurrent()
            assertTrue(cancelled.isCompleted)
            assertEquals(before, f.vm.uiState.value)
        }
    }

    @Test fun `selected metadata never sorts on handoff and sorts once on resume even without enrichment`() = runTest {
        for (result in listOf(null, FACTS)) withFixture(completeDiscovery = true) { f ->
            assertTrue(f.vm.uiState.value.searchSettled)
            val ranksBefore = f.uiRanks.get()
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            assertEquals(ranksBefore, f.uiRanks.get())
            f.probeRelease.complete(result)
            runCurrent()
            assertEquals(ranksBefore, f.uiRanks.get())
            f.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals(ranksBefore + 1, f.uiRanks.get())
            f.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals(ranksBefore + 1, f.uiRanks.get())
            assertEquals(1, f.discoveryCalls.get())
        }
    }

    @Test fun `profile credentials grant revoke configuration and selection cancel optional work`() = runTest {
        for (change in listOf("profile", "selection-revision", "credentials", "revoke", "configuration",
            "reselect", "refresh", "cancel-load", "cancel-request", "clear")) withFixture { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(change, handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            when (change) {
                "profile" -> f.profile.value = 2
                "selection-revision" -> { f.selectionRevision.incrementAndGet(); ConnectedServicePlaybackGrants.registry.clear() }
                "credentials" -> { f.credentialRevision.incrementAndGet(); f.settings.value = f.settings.value.copy(realDebridApiKey = "") }
                "revoke" -> { f.authorized.set(false); ConnectedServicePlaybackGrants.registry.clear() }
                "configuration" -> f.settings.value = f.settings.value.copy(streamNameTemplate = "Changed fixture settings")
                "reselect" -> f.vm.onEvent(StreamScreenEvent.OnStreamSelected(f.source.copy(url = SECOND_URL)))
                "refresh" -> f.vm.onEvent(StreamScreenEvent.OnRefresh)
                "cancel-load" -> f.vm.cancelStreamsLoad()
                "cancel-request" -> f.vm.cancelSourceRecovery()
                "clear" -> f.models.clear()
            }
            runCurrent()
            assertTrue("Owned probe must be cancelled after $change.", f.probeCancelled.isCompleted)
            val before = f.vm.uiState.value
            f.probeRelease.complete(FACTS)
            runCurrent()
            assertEquals(change, before, f.vm.uiState.value)
        }
    }

    @Test fun `noncooperative stale inspection cannot publish after another selection`() = runTest {
        withFixture { f ->
            f.probeBehavior = { withContext(NonCancellable) { f.probeRelease.await() } }
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            f.vm.onEvent(StreamScreenEvent.OnStreamSelected(f.source.copy(url = SECOND_URL)))
            f.viewerNotice()
            val before = f.vm.uiState.value
            f.probeRelease.complete(FACTS)
            runCurrent()
            assertEquals(before, f.vm.uiState.value)
        }
    }

    @Test fun `newer metadata cannot be overwritten by an older selected source probe`() = runTest {
        withFixture { f ->
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            val newer = f.source.copy(nativeFileMetadata = StreamFileMetadata(900L, 90_000L,
                StreamDurationOrigin.NATIVE_CONTAINER, verifiedTracks = NEWER_TRACKS))
            coEvery { f.bitrate.enrichKnownFiles(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
                listOf(f.source to newer)
            f.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals(NEWER_TRACKS, f.vm.uiState.value.allStreams.single().nativeFileMetadata?.verifiedTracks)
            f.probeRelease.complete(FACTS)
            runCurrent()
            assertEquals(NEWER_TRACKS, f.vm.uiState.value.allStreams.single().nativeFileMetadata?.verifiedTracks)
            assertEquals(900L, f.vm.uiState.value.allStreams.single().nativeFileMetadata?.selectedFileBytes)
        }
    }

    @Test fun `selected file facts never enter raw groups or survive an account scope reset`() = runTest {
        withFixture { f ->
            val raw = f.vm.uiState.value.addonStreams
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNotNull(handoff.await().getOrThrow())
            assertEquals(raw, f.vm.uiState.value.addonStreams)
            f.probeRelease.complete(FACTS)
            runCurrent()
            assertEquals(FACTS.tracks, f.vm.uiState.value.allStreams.single().nativeFileMetadata?.verifiedTracks)
            assertEquals(raw, f.vm.uiState.value.addonStreams)
            f.credentialRevision.incrementAndGet()
            f.settings.value = f.settings.value.copy(realDebridApiKey = "owned-different-not-a-real-key")
            runCurrent()
            assertEquals(raw, f.vm.uiState.value.addonStreams)
            assertEquals(f.source.nativeFileMetadata, f.vm.uiState.value.allStreams.single().nativeFileMetadata)
        }
    }

    @Test fun `invalid access is denied synchronously without inspection or saved playback`() = runTest {
        for (native in listOf(false, true)) withFixture(native = native) { f ->
            f.authorized.set(false)
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNull(handoff.await().getOrThrow())
            assertEquals(SyclopPlaybackPolicy.BLOCKED_MESSAGE, f.vm.uiState.value.playbackErrorMessage)
            assertFalse(f.probeStarted.isCompleted)
            assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
            f.verifySaved(null)
        }
    }

    @Test fun `a rejected resolved URL cannot be handed off or inspected`() = runTest {
        withFixture { f ->
            val rejected = "http://fixture.invalid/rejected.mp4"
            coEvery { f.resolver.resolve(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                DirectDebridResolveResult.Success(rejected, "fixture.mp4", 200L, providerId = "realdebrid")
            coEvery { f.resolver.isPlaybackAuthorized(rejected, any(), any(), any(), any(), any()) } returns false
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNull(handoff.await().getOrThrow())
            assertFalse(f.probeStarted.isCompleted)
            assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
            f.verifySaved(null)
        }
    }

    @Test fun `a different active owner is denied before resolution inspection and saving`() = runTest {
        withFixture { f ->
            f.profile.value = 2
            val handoff = f.begin(this)
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertNull(handoff.await().getOrThrow())
            assertFalse(f.probeStarted.isCompleted)
            coVerify(exactly = 0) { f.resolver.resolve(any(), any(), any(), any(), any(), any(), any(), any()) }
            f.verifySaved(null)
        }
    }

    @Test fun `request cancellation before verified resolution never starts inspection`() = runTest {
        withFixture { f ->
            val resolving = CompletableDeferred<DirectDebridResolveResult>()
            coEvery { f.resolver.resolve(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers { resolving.await() }
            val handoff = f.begin(this)
            runCurrent()
            assertFalse(handoff.isCompleted)
            assertFalse(f.probeStarted.isCompleted)
            handoff.cancel()
            resolving.complete(DirectDebridResolveResult.Success(PLAYBACK_URL, "fixture.mp4", 200L, providerId = "realdebrid"))
            runCurrent()
            assertFalse(f.probeStarted.isCompleted)
            assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
            f.verifySaved(null)
        }
    }

    @Test fun `saving remains synchronous and optional inspection begins only after it succeeds`() = runTest {
        withFixture { f ->
            val saving = CompletableDeferred<Unit>()
            val releaseSave = CompletableDeferred<Unit>()
            coEvery { f.links.save(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                saving.complete(Unit); releaseSave.await()
            }
            val handoff = f.begin(this)
            try {
                runCurrent()
                assertTrue(saving.isCompleted)
                assertFalse(handoff.isCompleted)
                assertFalse(f.probeStarted.isCompleted)
                assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
                releaseSave.complete(Unit)
                runCurrent()
                assertTrue(handoff.isCompleted)
                assertNotNull(handoff.await().getOrThrow())
                assertTrue(f.probeStarted.isCompleted)
                assertEquals(f.source.subtitles, StreamSidecarSubtitles.forUrl(f.playbackUrl))
            } finally { releaseSave.complete(Unit) }
        }
    }

    @Test fun `selected metadata is published only after a saved handoff remains authorized`() = runTest {
        for (deny in listOf(true, false)) withFixture { f ->
            val before = f.vm.uiState.value
            val saving = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            coEvery { f.links.save(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                saving.complete(Unit)
                release.await()
            }
            val handoff = f.begin(this)
            try {
                runCurrent()
                assertTrue(saving.isCompleted)
                assertFalse(handoff.isCompleted)
                assertEquals("Saving must not publish selected metadata or its provider.", before.allStreams, f.vm.uiState.value.allStreams)
                assertEquals(before.filteredStreams, f.vm.uiState.value.filteredStreams)
                assertEquals(before.addonStreams, f.vm.uiState.value.addonStreams)
                assertFalse(f.probeStarted.isCompleted)
                assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))

                if (deny) f.authorized.set(false)
                release.complete(Unit)
                runCurrent()
                assertTrue(handoff.isCompleted)
                val playback = handoff.await().getOrThrow()
                assertEquals(before.addonStreams, f.vm.uiState.value.addonStreams)
                if (deny) {
                    assertNull(playback)
                    assertEquals("Final URL denial must retain the displayed metadata and provider.", before.allStreams, f.vm.uiState.value.allStreams)
                    assertEquals(before.filteredStreams, f.vm.uiState.value.filteredStreams)
                    assertFalse(f.probeStarted.isCompleted)
                    assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
                } else {
                    assertEquals(f.playbackUrl, playback?.url)
                    val displayed = f.vm.uiState.value.allStreams.single()
                    assertEquals("realdebrid", displayed.nativeResolvedProviderId)
                    assertEquals(200L, displayed.nativeFileMetadata?.selectedFileBytes)
                    assertNull(displayed.nativeFileMetadata?.verifiedTracks)
                    assertEquals(displayed, f.vm.uiState.value.filteredStreams.single())
                    assertTrue(f.probeStarted.isCompleted)
                    assertEquals(f.source.subtitles, StreamSidecarSubtitles.forUrl(f.playbackUrl))
                }
            } finally { release.complete(Unit) }
        }
    }

    @Test fun `queued cache edits recheck the selected URL permission before replacing saved values`() = runTest {
        for (cache in listOf("link", "binge")) for (revoke in listOf(true, false)) withFixture { f ->
            val queuedPredicate = CompletableDeferred<() -> Boolean>()
            val release = CompletableDeferred<Unit>()
            val previous = if (cache == "link") PREVIOUS_URL else "previous-binge"
            val replacement = if (cache == "link") f.playbackUrl else requireNotNull(f.source.behaviorHints?.bingeGroup)
            var stored = previous
            var permittedAtEdit: Boolean? = null
            if (cache == "link") {
                coEvery { f.links.save(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                    val isCurrent = arg<() -> Boolean>(16)
                    val url = secondArg<String>()
                    queuedPredicate.complete(isCurrent)
                    release.await()
                    permittedAtEdit = isCurrent()
                    if (permittedAtEdit == true) stored = url
                }
            } else {
                coEvery { f.binge.replace(any(), any(), any(), any(), any(), any()) } coAnswers {
                    val isCurrent = arg<() -> Boolean>(5)
                    val bingeGroup = requireNotNull(secondArg<String?>())
                    queuedPredicate.complete(isCurrent)
                    release.await()
                    permittedAtEdit = isCurrent()
                    if (permittedAtEdit == true) stored = bingeGroup
                }
            }
            val handoff = f.begin(this)
            try {
                runCurrent()
                assertTrue("The $cache edit must be queued.", queuedPredicate.isCompleted)
                assertFalse(handoff.isCompleted)
                assertEquals(previous, stored)
                assertTrue("A normal authorized $cache edit must have a live predicate.", queuedPredicate.await().invoke())
                if (revoke) f.authorized.set(false)
                release.complete(Unit)
                runCurrent()
                assertTrue(handoff.isCompleted)
                assertEquals("The queued $cache predicate must include the current URL permission.", !revoke, permittedAtEdit)
                assertEquals(if (revoke) previous else replacement, stored)
                val playback = handoff.await().getOrThrow()
                if (revoke) {
                    assertNull(playback)
                    assertFalse(f.probeStarted.isCompleted)
                    assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
                } else {
                    assertEquals(f.playbackUrl, playback?.url)
                    assertTrue(f.probeStarted.isCompleted)
                    assertEquals(f.source.subtitles, StreamSidecarSubtitles.forUrl(f.playbackUrl))
                }
            } finally { release.complete(Unit) }
        }
    }

    @Test fun `refresh or final denial during saving cannot replace the previous sidecars or start a probe`() = runTest {
        for (deny in listOf(false, true)) withFixture { f ->
            val saving = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            coEvery { f.links.save(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                saving.complete(Unit); release.await()
            }
            val handoff = f.begin(this)
            try {
                runCurrent()
                assertTrue(saving.isCompleted)
                assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
                if (deny) f.authorized.set(false) else f.vm.onEvent(StreamScreenEvent.OnRefresh)
                release.complete(Unit)
                runCurrent()
                assertTrue(handoff.isCompleted)
                val outcome = handoff.await()
                if (deny) assertNull(outcome.getOrThrow())
                else assertTrue(outcome.exceptionOrNull() is CancellationException)
                assertFalse(f.probeStarted.isCompleted)
                assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
            } finally { release.complete(Unit) }
        }
    }

    @Test fun `explicit refresh cancels a held resolution before it can publish private facts or sidecars`() = runTest {
        withFixture { f ->
            val resolving = CompletableDeferred<DirectDebridResolveResult>()
            coEvery { f.resolver.resolve(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                withContext(NonCancellable) { resolving.await() }
            }
            val handoff = f.begin(this)
            try {
                runCurrent()
                assertFalse(handoff.isCompleted)
                f.vm.onEvent(StreamScreenEvent.OnRefresh)
                runCurrent()
                val before = f.vm.uiState.value
                resolving.complete(DirectDebridResolveResult.Success(PLAYBACK_URL, "fixture.mp4", 200L, providerId = "realdebrid"))
                runCurrent()
                assertTrue(handoff.isCompleted)
                assertTrue(handoff.await().exceptionOrNull() is CancellationException)
                assertEquals(before, f.vm.uiState.value)
                assertFalse(f.probeStarted.isCompleted)
                assertEquals(PREVIOUS_SIDECARS, StreamSidecarSubtitles.forUrl(PREVIOUS_URL))
                f.verifySaved(null)
            } finally { resolving.complete(DirectDebridResolveResult.Error) }
        }
    }

    @Test fun `fallback schedules inspection only for its verified winning source`() = runTest {
        withFixture { f ->
            val winner = f.source.copy(name = "Winner", url = SECOND_URL)
            f.rows.value = NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(f.source, winner))))
            runCurrent()
            coEvery { f.resolver.resolve(f.source, any(), any(), any(), any(), any(), any(), any()) } returns DirectDebridResolveResult.NotCached
            val handoff = backgroundScope.async { runCatching { f.vm.resolveAutomaticStreamForPlayback(f.source) } }
            runCurrent()
            assertTrue(handoff.isCompleted)
            assertEquals(PLAYBACK_URL, handoff.await().getOrThrow()?.url)
            assertEquals(listOf(PLAYBACK_URL), f.inspectedUrls)
            f.verifySaved(PLAYBACK_URL)
        }
    }

    private suspend fun TestScope.withFixture(native: Boolean = true, completeDiscovery: Boolean = false,
        block: suspend (Fixture) -> Unit) {
        val fixture = Fixture(native, completeDiscovery)
        try {
            runCurrent()
            StreamSidecarSubtitles.set(PREVIOUS_URL, PREVIOUS_SIDECARS)
            block(fixture)
        } finally {
            fixture.probeRelease.complete(null)
            fixture.models.clear()
            runCurrent()
            StreamSidecarSubtitles.set(null, emptyList())
        }
    }

    private class Fixture(native: Boolean, completeDiscovery: Boolean) {
        val source = source()
        val profile = MutableStateFlow(1)
        val selectionRevision = AtomicLong(1L)
        val credentialRevision = AtomicLong(1L)
        val authorized = AtomicBoolean(true)
        val settings = MutableStateFlow(DebridSettings(enabled = true, realDebridApiKey = "owned-not-a-real-key"))
        val rows = MutableStateFlow<NetworkResult<List<AddonStreams>>>(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(source)))))
        val probeRelease = CompletableDeferred<SelectedSourceProbeResult?>()
        val probeStarted = CompletableDeferred<Unit>()
        val probeFinished = CompletableDeferred<Unit>()
        val probeCancelled = CompletableDeferred<Unit>()
        val inspectedUrls = mutableListOf<String>()
        val uiRanks = AtomicInteger()
        val discoveryCalls = AtomicInteger()
        var probeBehavior: suspend (String) -> SelectedSourceProbeResult? = { probeRelease.await() }
        val playbackUrl = if (native) PLAYBACK_URL else INPUT_URL
        val resolver = mockk<DirectDebridResolver>(relaxed = true) {
            every { preparePlaybackPermitCheck(any()) } answers { { authorized.get() } }
            coEvery { shouldResolveToPlayableStream(any()) } returns native
            coEvery { resolve(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                DirectDebridResolveResult.Success(PLAYBACK_URL, "fixture.mp4", 200L, providerId = "realdebrid")
            coEvery { isPlaybackAuthorized(any(), any(), any(), any(), any(), any()) } answers { authorized.get() }
        }
        private val inspector = mockk<SelectedSourceFactsService> {
            coEvery { inspect(any(), any(), any(), any()) } coAnswers {
                val url = firstArg<String>()
                inspectedUrls += url
                probeStarted.complete(Unit)
                try { probeBehavior(url) }
                catch (cancelled: CancellationException) { probeCancelled.complete(Unit); throw cancelled }
                finally { probeFinished.complete(Unit) }
            }
        }
        val bitrate = mockk<DebridBitrateMetadataService>(relaxed = true) {
            coEvery { enrichKnownFiles(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns emptyList()
        }
        val links = mockk<StreamLinkCacheDataStore>(relaxed = true) { coEvery { getValid(any(), any()) } returns null }
        val binge = mockk<BingeGroupCacheDataStore>(relaxed = true)
        private val context = mockk<Context>(relaxed = true)
        private val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                discoveryCalls.incrementAndGet()
                if (completeDiscovery) flowOf(rows.value) else rows
            }
        }
        private val debridStore = mockk<DebridSettingsDataStore>(relaxed = true) {
            every { this@mockk.settings } returns this@Fixture.settings
            every { activeProfileId } returns profile
            every { activeProfileSelectionRevision } answers { selectionRevision.get() }
            every { activeCredentialRevision } answers { credentialRevision.get() }
        }
        private val players = mockk<PlayerSettingsDataStore> {
            every { playerSettings } returns flowOf(PlayerSettings(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM,
                streamReuseLastLinkEnabled = false))
        }
        private val badges = mockk<StreamBadgeSettingsDataStore> { every { this@mockk.settings } returns flowOf(StreamBadgeSettings()) }
        private val badgePresentation = mockk<StreamBadgePresentation>(relaxed = true) {
            coEvery { hasActiveFilters() } returns false
            every { hasActiveFilters(any()) } returns false
        }
        private val party = mockk<PartyRepository> {
            every { state } returns MutableStateFlow(PartyUiState())
            every { sharedStream } returns MutableStateFlow(null)
        }
        private val addons = mockk<AddonRepository> { every { getInstalledAddons() } returns flowOf(emptyList()) }
        private val plugins = mockk<PluginManager> { every { pluginsEnabled } returns flowOf(false) }
        private val meta = mockk<MetaRepository> {
            every { getMetaFromAllAddons(any(), any()) } returns flowOf(NetworkResult.Error("No fixture metadata"))
        }
        private val torrent = mockk<TorrentSettings> { every { this@mockk.settings } returns emptyFlow() }
        private val progress = mockk<WatchProgressRepository> {
            every { getProgress(any(), any()) } returns flowOf(null)
            every { getEpisodeProgress(any(), any(), any(), any()) } returns flowOf(null)
        }
        private val presentation = mockk<DebridStreamPresentation> {
            every { rankAll(any(), any(), any(), any()) } answers {
                if (thirdArg<Boolean>()) uiRanks.incrementAndGet()
                firstArg()
            }
        }
        val vm = StreamScreenViewModel(context, repository, addons, plugins, meta, players, links,
            badgePresentation, badges, binge, torrent, progress, mockk(relaxed = true), resolver,
            mockk(relaxed = true), presentation, bitrate, inspector, debridStore, mockk(relaxed = true),
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk<ServerStreams>(relaxed = true), mockk(relaxed = true), party,
            mockk(relaxed = true), SavedStateHandle(mapOf("profileId" to "1", "videoId" to "fixture",
                "contentType" to "movie", "title" to "Fixture", "manualSelection" to "true")))
        val models = ViewModelStore().apply { put("fixture", vm) }
        @Suppress("UNCHECKED_CAST")
        private val state = StreamScreenViewModel::class.java.getDeclaredField("_uiState")
            .apply { isAccessible = true }.get(vm) as MutableStateFlow<StreamScreenUiState>

        fun begin(scope: TestScope): Deferred<Result<StreamPlaybackInfo?>> = scope.backgroundScope.async {
            runCatching { vm.resolveStreamForPlayback(source) }
        }
        fun viewerNotice() { state.value = state.value.copy(playbackErrorMessage = "Keep viewer explanation",
            directAutoPlayMessage = "Keep viewer message", showDirectAutoPlayOverlay = false) }
        fun verifySaved(url: String?) {
            coVerify(exactly = if (url == null) 0 else 1) {
                links.save(any(), url ?: any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
            }
            coVerify(exactly = if (url == null) 0 else 1) { binge.replace(any(), any(), any(), any(), any(), any()) }
        }
    }

    companion object {
        private const val INPUT_URL = "https://fixture.invalid/input.mp4"
        private const val SECOND_URL = "https://fixture.invalid/second.mp4"
        private const val PLAYBACK_URL = "https://fixture.invalid/native.mp4"
        private const val PREVIOUS_URL = "https://fixture.invalid/previous.mp4"
        private val PREVIOUS_SIDECARS = listOf(Subtitle("previous", "https://fixture.invalid/previous.vtt", "en", "Previous", null))
        private val OLD_TRACKS = VerifiedSourceMediaFacts(video = VerifiedSourceVideo(codec = VerifiedSourceVideoCodec.AV1), durationMillis = 10_000L)
        private val NEWER_TRACKS = VerifiedSourceMediaFacts(video = VerifiedSourceVideo(width = 3840, height = 2160), durationMillis = 90_000L)
        private val FACTS = SelectedSourceProbeResult(VerifiedSourceMediaFacts(video = VerifiedSourceVideo(width = 1920, height = 1080),
            durationMillis = 60_000L), 300L)
        private fun source() = Stream("Owned source", "Owned fixture", null, INPUT_URL, null, null, null, null,
            StreamBehaviorHints(null, "fixture-binge", null, null, filename = "fixture.mp4"), "Fixture", null,
            clientResolve = StreamClientResolve("hoster", null, null, null, null, null, "fixture.mp4",
                "movie", "fixture", null, "Fixture", null, null, "realdebrid", null, null, true),
            subtitles = listOf(Subtitle("fixture", "https://fixture.invalid/subtitle.vtt", "en", "Fixture", null)),
            nativeFileMetadata = StreamFileMetadata(100L, 10_000L, StreamDurationOrigin.NATIVE_CONTAINER, verifiedTracks = OLD_TRACKS))
    }
}
