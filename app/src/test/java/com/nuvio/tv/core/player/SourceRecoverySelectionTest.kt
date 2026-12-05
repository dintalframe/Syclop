package com.nuvio.tv.core.player

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.core.streams.ServicePlaybackGrantRegistry
import com.nuvio.tv.core.streams.ServicePlaybackOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceRecoverySelectionTest {
    @Test fun `failed first row and all its aliases are skipped`() {
        val failed = source("Failed", 'a')
        val alias = source("Alias from another addon", 'a').copy(addonName = "Other")
        val alternate = source("Alternate", 'b')
        assertEquals(2, sourceRecoveryTargetIndex(listOf(failed, alias, alternate), failed.automaticSourceIdentity()))
        assertNull(sourceRecoveryTargetIndex(listOf(failed, alias), failed.automaticSourceIdentity()))
    }

    @Test fun `a failed last row wraps and a removed failed row still excludes its aliases`() {
        val failed = source("Failed", 'a')
        val alternate = source("Alternate", 'b')
        assertEquals(0, sourceRecoveryTargetIndex(listOf(alternate, failed), failed.automaticSourceIdentity()))
        assertEquals(1, sourceRecoveryTargetIndex(listOf(source("Alias", 'a'), alternate), failed.automaticSourceIdentity()))
        assertEquals(0, sourceRecoveryTargetIndex(listOf(alternate), failed.automaticSourceIdentity()))
    }

    @Test fun `recovery respects displayed scope and excludes policy and episode gated rows`() {
        val failed = source("Failed", 'a')
        val pack = source("Show S01 Complete", 'b')
        val blocked = source("Untrusted URL", 'c').copy(infoHash = null, url = "https://fixture.invalid/file.mp4")
        val wrongFile = source("Verified wrong file", 'd')
        val alternate = source("Show S01E02", 'e')
        val rows = listOf(failed, pack, blocked, wrongFile, alternate)
        assertEquals(4, sourceRecoveryTargetIndex(rows, failed.automaticSourceIdentity(), episodeRequest = true,
            eligible = { it != wrongFile }))
        assertNull(sourceRecoveryTargetIndex(listOf(failed, pack, blocked), failed.automaticSourceIdentity(),
            episodeRequest = true))
    }

    @Test fun `exhausted attempts stay excluded until an untouched progressive source arrives`() {
        val first = source("First", 'a')
        val last = source("Last", 'b')
        val attempted = setOf(first.automaticSourceIdentity(), last.automaticSourceIdentity())
        val rows = listOf(first, source("First alias", 'a'), last)
        assertNull(sourceRecoveryTargetIndex(rows, last.automaticSourceIdentity(), attemptedSourceIdentities = attempted))
        assertEquals(3, sourceRecoveryTargetIndex(rows + source("New source", 'c'), last.automaticSourceIdentity(),
            attemptedSourceIdentities = attempted))
        assertNull(sourceRecoveryTargetIndex(rows, failedSourceIdentity = null))
    }

    @Test fun `checking duplicate is skipped in favor of the exact cached occurrence`() {
        val failed = source("Failed", 'a')
        val checking = source("Candidate", 'b').copy(debridCacheStatus =
            StreamDebridCacheStatus("realdebrid", "Real-Debrid", StreamDebridCacheState.CHECKING))
        val cached = checking.copy(debridCacheStatus = checking.debridCacheStatus!!.copy(state = StreamDebridCacheState.CACHED))
        assertEquals(checking.stableKey(0), cached.stableKey(0))
        assertEquals(2, sourceRecoveryTargetIndex(listOf(failed, checking, cached), failed.automaticSourceIdentity()))
    }

    @Test fun `only supported pinned hoster contracts are offered without a playback grant`() {
        val failed = source("Failed", 'a')
        fun target(candidate: Stream) = sourceRecoveryTargetIndex(listOf(failed, candidate), failed.automaticSourceIdentity(),
            hasPlaybackGrant = { false })
        for (provider in listOf("realdebrid", "alldebrid")) {
            for (type in listOf("hoster", "http")) {
                assertEquals(1, target(hoster(provider, type)))
            }
        }
        for (provider in listOf("torbox", "premiumize", "unsupported", null)) {
            assertNull(target(hoster(provider, "hoster")))
        }
        for (type in listOf("debrid", "torrent", null)) {
            assertNull(target(hoster("realdebrid", type)))
        }
        for (url in listOf("ftp://hoster.invalid/file", "https://user:secret@hoster.invalid/file", "not-a-url")) {
            assertNull(target(hoster("realdebrid", "hoster").copy(url = url)))
        }
        assertNull(target(hoster("realdebrid", "hoster").copy(clientResolve = null)))
    }

    @Test fun `native playback grants admit a URL only for their live account scope`() {
        var origin = ServicePlaybackOrigin(1, 2L, 3L)
        val registry = ServicePlaybackGrantRegistry({ 100L }, requireLiveOrigin = true)
        registry.bindLiveOrigin { origin }
        val scope = registry.observe(1, mapOf("realdebrid" to "synthetic-credential"), 2L, 3L)
        val failed = source("Failed", 'a')
        val url = "https://native.invalid/verified.mp4"
        val granted = source("Native source", 'b').copy(infoHash = null, url = url)
        fun target() = sourceRecoveryTargetIndex(listOf(failed, granted), failed.automaticSourceIdentity(),
            hasPlaybackGrant = { registry.permits(it, scope) })
        assertNull(target())
        assertTrue(registry.issue(url, "realdebrid", scope))
        assertEquals(1, target())
        origin = origin.copy(accountRevision = 4L)
        assertNull(target())
    }

    private fun hoster(provider: String?, type: String?) = source("Pinned hoster", 'b').copy(infoHash = null,
        url = "https://hoster.invalid/file.mp4", clientResolve = StreamClientResolve(type = type,
            infoHash = null, fileIdx = null, magnetUri = null, sources = null, torrentName = null, filename = null,
            mediaType = null, mediaId = null, mediaOnlyId = null, title = null, season = null, episode = null,
            service = provider, serviceIndex = null, serviceExtension = null, isCached = null))

    private fun source(name: String, hash: Char) = Stream(name, null, null, null, null,
        hash.toString().repeat(40), null, null, null, "Fixture", null)
}
