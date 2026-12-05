package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.debrid.DebridStreamFormatter
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.DebridStreamTemplateEngine
import com.nuvio.tv.domain.model.*
import io.mockk.mockk
import org.junit.Assert.*
import org.junit.Test

class PlayerSourcePanelRankingReuseTest {
    private val settings = DebridSettings(enabled = true, allDebridApiKey = "fixture-key",
        preferredResolverProviderId = "alldebrid", streamPreferences = DebridStreamPreferences(
            sortCriteria = DebridStreamSortCriterion.bitrateFirstOrder()))

    @Test fun `playback updates addon filtering and pagination reuse ranked lists`() {
        val fixture = Fixture()
        val input = state()
        val first = fixture.apply(input)
        assertEquals(2, fixture.rankCalls)
        assertEquals(listOf("b", "c", "a"), first.sourceAllStreams.hashes())

        var latest = first
        repeat(40) { update ->
            latest = fixture.apply(input.copy(isPlaying = update % 2 == 0,
                isBuffering = update % 3 == 0, loadingIssueElapsedMs = update.toLong(),
                showControls = update % 4 == 0))
        }
        assertEquals(2, fixture.rankCalls)
        assertSame(first.sourceAllStreams, latest.sourceAllStreams)
        assertSame(first.episodeAllStreams, latest.episodeAllStreams)

        val filteredInput = input.copy(sourceSelectedAddonFilter = "A",
            sourceFilteredStreams = input.sourceAllStreams.take(1), episodeSelectedAddonFilter = "Episode B")
        val filtered = fixture.apply(filteredInput)
        assertEquals(listOf("c"), filtered.sourceFilteredStreams.hashes())
        assertEquals(listOf("e"), filtered.episodeFilteredStreams.hashes())
        val expanded = fixture.apply(filteredInput.copy(sourceFilteredStreams = input.sourceAllStreams.take(2)))
        assertEquals(listOf("c", "a"), expanded.sourceFilteredStreams.hashes())
        assertSame(first.sourceAllStreams, expanded.sourceAllStreams)
        assertSame(first.episodeAllStreams, expanded.episodeAllStreams)
        assertEquals(2, fixture.rankCalls)
    }

    @Test fun `current and episode source changes invalidate only their own ranking`() {
        val fixture = Fixture()
        val input = state()
        val first = fixture.apply(input)
        val changedCurrent = input.copy(sourceAllStreams = input.sourceAllStreams.map { stream ->
            if (stream.infoHash == "a".repeat(40)) stream.copy(nativeFileMetadata = metadata(40_000_000)) else stream
        })
        val current = fixture.apply(changedCurrent)
        assertEquals(3, fixture.rankCalls)
        assertEquals(listOf("a", "b", "c"), current.sourceAllStreams.hashes())
        assertNotSame(first.sourceAllStreams, current.sourceAllStreams)
        assertSame(first.episodeAllStreams, current.episodeAllStreams)

        val changedEpisode = changedCurrent.copy(episodeAllStreams = changedCurrent.episodeAllStreams.map { stream ->
            if (stream.infoHash == "d".repeat(40)) stream.copy(nativeFileMetadata = metadata(50_000_000)) else stream
        })
        val episode = fixture.apply(changedEpisode)
        assertEquals(4, fixture.rankCalls)
        assertEquals(listOf("d", "e"), episode.episodeAllStreams.hashes())
        assertSame(current.sourceAllStreams, episode.sourceAllStreams)
        assertNotSame(current.episodeAllStreams, episode.episodeAllStreams)

        val equalLists = fixture.apply(changedEpisode.copy(sourceAllStreams = changedEpisode.sourceAllStreams.toList(),
            episodeAllStreams = changedEpisode.episodeAllStreams.toList()))
        assertSame(episode.sourceAllStreams, equalLists.sourceAllStreams)
        assertSame(episode.episodeAllStreams, equalLists.episodeAllStreams)
        assertEquals(4, fixture.rankCalls)
    }

    @Test fun `hidden panels defer changed sources and settings until each panel reopens`() {
        val fixture = Fixture()
        val hiddenInput = state().copy(showSourcesPanel = false, showEpisodesPanel = false, showEpisodeStreams = false,
            title = "Still playing", isPlaying = true, currentStreamInfoHash = "a".repeat(40), currentStreamFileIdx = 0,
            currentStreamAddonName = "A", currentStreamUrl = "https://playing.test/current.mkv")
        val initial = fixture.apply(hiddenInput)
        assertEquals(0, fixture.rankCalls)
        assertTrue(initial.sourceAllStreams.isEmpty())
        assertTrue(initial.episodeAllStreams.isEmpty())
        assertTrue(fixture.apply(hiddenInput.copy(showEpisodesPanel = true)).episodeAllStreams.isEmpty())
        assertTrue(fixture.apply(hiddenInput.copy(showEpisodeStreams = true)).episodeAllStreams.isEmpty())
        assertEquals(0, fixture.rankCalls)

        val current = fixture.apply(hiddenInput.copy(showSourcesPanel = true))
        assertEquals(1, fixture.rankCalls)
        assertEquals(listOf("b", "c", "a"), current.sourceAllStreams.hashes())
        assertTrue(current.episodeAllStreams.isEmpty())
        val changed = hiddenInput.copy(sourceAllStreams = hiddenInput.sourceAllStreams.reversed())
        val originalOrder = settings.copy(streamPreferences = settings.streamPreferences.copy(
            sortCriteria = DebridStreamSortCriterion.originalOrder))
        val hidden = fixture.apply(changed, originalOrder)
        assertEquals(1, fixture.rankCalls)
        assertSame(current.sourceAllStreams, hidden.sourceAllStreams)

        val episode = fixture.apply(changed.copy(showEpisodesPanel = true, showEpisodeStreams = true), originalOrder)
        assertEquals(2, fixture.rankCalls)
        assertSame(current.sourceAllStreams, episode.sourceAllStreams)
        assertEquals(listOf("d", "e"), episode.episodeAllStreams.hashes())
        val reopened = fixture.apply(changed.copy(showSourcesPanel = true,
            showEpisodesPanel = true, showEpisodeStreams = true), originalOrder)
        assertEquals(3, fixture.rankCalls)
        assertEquals(listOf("c", "b", "a"), reopened.sourceAllStreams.hashes())
        assertSame(episode.episodeAllStreams, reopened.episodeAllStreams)

        fixture.apply(changed, originalOrder)
        val cleanReopen = fixture.apply(changed.copy(showSourcesPanel = true,
            showEpisodesPanel = true, showEpisodeStreams = true), originalOrder)
        assertEquals(3, fixture.rankCalls)
        assertSame(reopened.sourceAllStreams, cleanReopen.sourceAllStreams)
        assertSame(reopened.episodeAllStreams, cleanReopen.episodeAllStreams)
        assertTrue(cleanReopen.isPlaying)
        assertEquals("Still playing", cleanReopen.title)
        assertEquals(hiddenInput.currentStreamInfoHash, cleanReopen.currentStreamInfoHash)
        assertEquals(hiddenInput.currentStreamFileIdx, cleanReopen.currentStreamFileIdx)
        assertEquals(hiddenInput.currentStreamAddonName, cleanReopen.currentStreamAddonName)
        assertEquals(hiddenInput.currentStreamUrl, cleanReopen.currentStreamUrl)
        assertEquals(hiddenInput.currentVideoId, cleanReopen.currentVideoId)
        assertEquals(hiddenInput.episodeStreamsForVideoId, cleanReopen.episodeStreamsForVideoId)
    }

    @Test fun `changed hidden targets discard only their own retained source rows`() {
        val fixture = Fixture()
        val input = state()
        val first = fixture.apply(input)
        val changedCurrent = input.copy(showSourcesPanel = false, showEpisodesPanel = false, showEpisodeStreams = false,
            currentVideoId = "show:1:3", currentEpisode = 3)
        val hiddenCurrent = fixture.apply(changedCurrent)
        assertEquals(2, fixture.rankCalls)
        assertTrue(hiddenCurrent.sourceAllStreams.isEmpty())
        assertSame(first.episodeAllStreams, hiddenCurrent.episodeAllStreams)
        val current = fixture.apply(changedCurrent.copy(showSourcesPanel = true))
        assertEquals(3, fixture.rankCalls)
        assertEquals(listOf("b", "c", "a"), current.sourceAllStreams.hashes())
        assertSame(first.episodeAllStreams, current.episodeAllStreams)

        val changedEpisode = changedCurrent.copy(showSourcesPanel = true, episodeStreamsForVideoId = "show:1:4",
            episodeStreamsEpisode = 4)
        val hiddenEpisode = fixture.apply(changedEpisode)
        assertEquals(3, fixture.rankCalls)
        assertSame(current.sourceAllStreams, hiddenEpisode.sourceAllStreams)
        assertTrue(hiddenEpisode.episodeAllStreams.isEmpty())
        val episode = fixture.apply(changedEpisode.copy(showEpisodesPanel = true, showEpisodeStreams = true))
        assertEquals(4, fixture.rankCalls)
        assertSame(current.sourceAllStreams, episode.sourceAllStreams)
        assertEquals(listOf("e", "d"), episode.episodeAllStreams.hashes())
    }

    @Test fun `equal metadata snapshots reuse ordering while changed facts refresh current sources only`() {
        val fixture = Fixture()
        val input = state()
        val request = PlayerSourceMetadataRequest(PlayerSourceMetadataContext("show:1:1", "series", 1, 1,
            null, null), input.sourceAllStreams, fixture.scope.profileId, fixture.scope.selectionRevision,
            fixture.scope.credentialRevision, "current-request", null)
        val empty = PlayerSourceMetadataSnapshot(request)
        val first = fixture.apply(input, metadata = empty)
        val equal = fixture.apply(input.copy(loadingIssueElapsedMs = 1), metadata = empty.copy(
            request = request.copy(streams = input.sourceAllStreams.toList())))
        assertEquals(2, fixture.rankCalls)
        assertSame(first.sourceAllStreams, equal.sourceAllStreams)

        val changed = PlayerSourceMetadataSnapshot(request,
            mapOf(input.sourceAllStreams.first().stableKey(0) to metadata(40_000_000)))
        val refreshed = fixture.apply(input, metadata = changed)
        assertEquals(3, fixture.rankCalls)
        assertEquals(listOf("a", "b", "c"), refreshed.sourceAllStreams.hashes())
        assertSame(first.episodeAllStreams, refreshed.episodeAllStreams)
        assertEquals(10_000_000L, input.sourceAllStreams.first().nativeFileMetadata?.selectedFileBytes)

        val sameFacts = fixture.apply(input, metadata = changed.copy(metadata = changed.metadata.toMap()))
        assertEquals(3, fixture.rankCalls)
        assertSame(refreshed.sourceAllStreams, sameFacts.sourceAllStreams)
        val removedFacts = fixture.apply(input, metadata = empty)
        assertEquals(4, fixture.rankCalls)
        assertEquals(listOf("b", "c", "a"), removedFacts.sourceAllStreams.hashes())
        assertSame(first.episodeAllStreams, removedFacts.episodeAllStreams)
    }

    @Test fun `native availability expiry refreshes only the affected unchanged source list`() {
        val fixture = Fixture()
        val raw = state()
        val unavailable = raw.sourceAllStreams.first().copy(nativeDebridAvailability = listOf(
            StreamDebridCacheStatus("alldebrid", "AllDebrid", StreamDebridCacheState.NOT_CACHED,
                nativeScope = fixture.scope, infoHash = "a".repeat(40), checkedAtMs = 1_000L, expiresAtMs = 2_000L)))
        val input = raw.copy(sourceAllStreams = listOf(unavailable) + raw.sourceAllStreams.drop(1))
        val first = fixture.apply(input)
        assertEquals(2, fixture.rankCalls)
        assertEquals(listOf("b", "c"), first.sourceAllStreams.hashes())
        fixture.now = 1_500L
        val fresh = fixture.apply(input)
        assertEquals(2, fixture.rankCalls)
        assertSame(first.sourceAllStreams, fresh.sourceAllStreams)

        fixture.now = 2_000L
        val expired = fixture.apply(input)
        assertEquals(3, fixture.rankCalls)
        assertEquals(listOf("b", "c", "a"), expired.sourceAllStreams.hashes())
        assertSame(first.episodeAllStreams, expired.episodeAllStreams)
        fixture.now = 2_001L
        assertSame(expired.sourceAllStreams, fixture.apply(input).sourceAllStreams)
        assertEquals(3, fixture.rankCalls)
    }

    @Test fun `native URL grant changes refresh only the affected unchanged source list`() {
        val fixture = Fixture()
        val raw = state()
        val direct = source("Cloud", "f", 10_000_000).copy(infoHash = null,
            url = "https://native-cloud.test/file.mkv", nativeFileMetadata = null)
        val input = raw.copy(sourceAllStreams = raw.sourceAllStreams + direct)
        val first = fixture.apply(input)
        assertEquals(2, fixture.rankCalls)
        assertFalse(first.sourceAllStreams.any { it.url == direct.url })
        assertEquals(1, fixture.grantPreparations)
        repeat(40) { fixture.apply(input.copy(loadingIssueElapsedMs = it.toLong())) }
        assertEquals(2, fixture.rankCalls)
        assertEquals(1, fixture.grantPreparations)

        fixture.grants.add(direct.url!!)
        val granted = fixture.apply(input)
        assertEquals(3, fixture.rankCalls)
        assertTrue(granted.sourceAllStreams.any { it.url == direct.url })
        assertSame(first.episodeAllStreams, granted.episodeAllStreams)
        fixture.grants.clear()
        val revoked = fixture.apply(input)
        assertEquals(4, fixture.rankCalls)
        assertFalse(revoked.sourceAllStreams.any { it.url == direct.url })
        assertSame(first.episodeAllStreams, revoked.episodeAllStreams)
        assertEquals(1, fixture.grantPreparations)
    }

    @Test fun `scope changes refresh both lists and stale cache hits hide sources`() {
        val fixture = Fixture()
        val input = state().copy(title = "Still playing")
        val first = fixture.apply(input)
        fixture.scope = fixture.scope.copy(credentialRevision = fixture.scope.credentialRevision + 1)
        val changedScope = fixture.apply(input)
        assertEquals(4, fixture.rankCalls)
        assertNotSame(first.sourceAllStreams, changedScope.sourceAllStreams)
        assertNotSame(first.episodeAllStreams, changedScope.episodeAllStreams)

        var checks = 0
        val staleHit = fixture.apply(input, isCurrent = { ++checks == 1 })
        assertEquals(4, fixture.rankCalls)
        assertTrue(staleHit.sourceAllStreams.isEmpty())
        assertTrue(staleHit.episodeAllStreams.isEmpty())
        assertEquals("Still playing", staleHit.title)
    }

    @Test fun `controller request key discards hidden current rows before UI target catches up`() {
        val fixture = Fixture()
        val input = state().copy(currentVideoId = null, currentSeason = null, currentEpisode = null,
            sourceStreamsRequestKey = "series:show:1:1")
        val first = fixture.apply(input, sourceRequestKey = "series:show:1:1")
        val hiddenInput = input.copy(showSourcesPanel = false, showEpisodesPanel = false, showEpisodeStreams = false)
        val changedRequest = fixture.apply(hiddenInput, sourceRequestKey = "series:show:1:3")
        assertEquals(2, fixture.rankCalls)
        assertTrue(changedRequest.sourceAllStreams.isEmpty())
        assertSame(first.episodeAllStreams, changedRequest.episodeAllStreams)

        val reopened = fixture.apply(input.copy(sourceStreamsRequestKey = "series:show:1:3"),
            sourceRequestKey = "series:show:1:3")
        assertEquals(3, fixture.rankCalls)
        assertEquals(listOf("b", "c", "a"), reopened.sourceAllStreams.hashes())
        assertSame(first.episodeAllStreams, reopened.episodeAllStreams)
        assertNull(reopened.currentVideoId)
        assertNull(reopened.currentSeason)
        assertNull(reopened.currentEpisode)
    }

    @Test fun `stale metadata cannot restore rows masked by a newer source request`() {
        val fixture = Fixture()
        val input = state().copy(sourceStreamsRequestKey = "old-request")
        val request = PlayerSourceMetadataRequest(PlayerSourceMetadataContext("show:1:1", "series", 1, 1,
            null, null), input.sourceAllStreams, fixture.scope.profileId, fixture.scope.selectionRevision,
            fixture.scope.credentialRevision, "old-request", null)
        val stale = PlayerSourceMetadataSnapshot(request,
            mapOf(input.sourceAllStreams.first().stableKey(0) to metadata(40_000_000)))
        fixture.apply(input, metadata = stale, sourceRequestKey = "old-request")
        fixture.scope = fixture.scope.copy(credentialRevision = fixture.scope.credentialRevision + 1)

        val empty = fixture.apply(input.copy(sourceAllStreams = emptyList(), sourceFilteredStreams = emptyList(),
            sourceStreamsRequestKey = "new-request"),
            metadata = stale, sourceRequestKey = "new-request")
        assertTrue(empty.sourceAllStreams.isEmpty())
        assertTrue(empty.sourceFilteredStreams.isEmpty())
        val replacement = source("New provider", "f", 50_000_000)
        val changed = fixture.apply(input.copy(sourceAllStreams = listOf(replacement),
            sourceFilteredStreams = listOf(replacement), sourceStreamsRequestKey = "new-request"),
            metadata = stale, sourceRequestKey = "new-request")
        assertEquals(listOf("f"), changed.sourceAllStreams.hashes())
        assertEquals(listOf("f"), changed.sourceFilteredStreams.hashes())
        assertEquals(listOf("New provider"), changed.sourceAvailableAddons)
    }

    @Test fun `buffered rows from an older request cannot replace the current target sources`() {
        val fixture = Fixture()
        val old = state().copy(sourceStreamsRequestKey = "request-A")
        fixture.apply(old, sourceRequestKey = "request-A")
        val replacement = source("New provider", "f", 50_000_000)
        val input = old.copy(currentVideoId = "show:1:3", currentEpisode = 3, sourceStreamsRequestKey = "request-B",
            sourceAllStreams = listOf(replacement), sourceFilteredStreams = listOf(replacement))
        val current = fixture.apply(input, sourceRequestKey = "request-B")
        assertEquals(3, fixture.rankCalls)
        assertEquals(listOf("f"), current.sourceAllStreams.hashes())

        val buffered = fixture.apply(input.copy(sourceStreamsRequestKey = "request-A",
            sourceAllStreams = old.sourceAllStreams, sourceFilteredStreams = old.sourceFilteredStreams),
            sourceRequestKey = "request-B")
        assertEquals(3, fixture.rankCalls)
        assertTrue(buffered.sourceAllStreams.isEmpty())
        assertTrue(buffered.sourceFilteredStreams.isEmpty())
        assertTrue(buffered.sourceAvailableAddons.isEmpty())
        assertSame(current.episodeAllStreams, buffered.episodeAllStreams)
        assertEquals("show:1:3", buffered.currentVideoId)

        val restored = fixture.apply(input, sourceRequestKey = "request-B")
        assertEquals(4, fixture.rankCalls)
        assertEquals(listOf("f"), restored.sourceAllStreams.hashes())
        assertSame(current.episodeAllStreams, restored.episodeAllStreams)
    }

    private inner class Fixture {
        var rankCalls = 0
            private set
        var grantPreparations = 0
            private set
        var scope = StreamAvailabilityScope(1, 2L, 3L)
        var now = 1_000L
        val grants = mutableSetOf<String>()
        private val ranking = DebridStreamPresentation(mockk(), mockk(),
            DebridStreamFormatter(DebridStreamTemplateEngine()), nativeGrant = { it in grants },
            currentScope = { scope }, clock = { now })
        private val subject = PlayerSourcePanelPresentation(prepareNativeGrant = { url ->
            grantPreparations++
            val permitted = { url in grants }
            permitted
        }, clock = { now }) { streams, configured ->
            rankCalls++
            ranking.rankAll(streams, configured)
        }

        fun apply(state: PlayerUiState, configured: DebridSettings = settings,
            metadata: PlayerSourceMetadataSnapshot? = null,
            sourceRequestKey: String? = null,
            isCurrent: () -> Boolean = { true }): PlayerUiState = subject.apply(state, configured,
                scope = scope, metadata = metadata, sourceRequestKey = sourceRequestKey, isCurrent = isCurrent)
    }

    private fun state(): PlayerUiState {
        val current = listOf(source("A", "a", 10_000_000), source("B", "b", 30_000_000), source("A", "c", 20_000_000))
        val episodes = listOf(source("Episode A", "d", 10_000_000), source("Episode B", "e", 20_000_000))
        return PlayerUiState(showSourcesPanel = true, showEpisodesPanel = true, showEpisodeStreams = true, contentType = "series",
            currentVideoId = "show:1:1", currentSeason = 1, currentEpisode = 1,
            episodeStreamsForVideoId = "show:1:2", episodeStreamsSeason = 1, episodeStreamsEpisode = 2,
            sourceAllStreams = current, sourceFilteredStreams = current.take(2), sourceAvailableAddons = listOf("A", "B"),
            episodeAllStreams = episodes, episodeFilteredStreams = episodes,
            episodeAvailableAddons = listOf("Episode A", "Episode B"))
    }

    private fun source(addon: String, hash: String, bytes: Long) = Stream(null, "Show.S01E01", null,
        null, null, hash.repeat(40), 0, null, null, addon, null, nativeFileMetadata = metadata(bytes))

    private fun metadata(bytes: Long) = StreamFileMetadata(selectedFileBytes = bytes,
        durationMillis = 100_000, durationOrigin = StreamDurationOrigin.NATIVE_CONTAINER)

    private fun List<Stream>.hashes() = map { it.infoHash!!.take(1) }
}
