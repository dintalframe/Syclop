package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DirectDebridStreamPreparer
import com.nuvio.tv.core.streams.SourceStreamBadgeWork
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.domain.model.Video
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.repository.StreamRepository
import io.mockk.every
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSourceDiscoveryPagingTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    @Test fun `player source batches preserve an expanded page until the user changes filter`() = runTest {
        val batches = MutableSharedFlow<NetworkResult<List<AddonStreams>>>(replay = 1)
        val fixture = Fixture(this, batches)
        val controller = fixture.controller
        val state = fixture.state
        val all = (0 until 300).map { index -> Stream("Source $index", null, null,
            "https://fixture.invalid/$index.mkv", null, null, null, null, null, "Fixture", null) }
        try {
            controller.loadSourceStreams(forceRefresh = false)
            runCurrent()
            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, all.take(250)))))
            runCurrent()
            assertEquals(all.take(100), state.value.sourceFilteredStreams)
            controller.expandSourceFilteredStreamsIfNeeded()
            assertEquals(all.take(200), state.value.sourceFilteredStreams)

            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, all))))
            runCurrent()
            assertEquals("A progressive update must retain the expanded page", all.take(200), state.value.sourceFilteredStreams)
            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, all.take(150)))))
            runCurrent()
            assertEquals(all.take(150), state.value.sourceFilteredStreams)

            controller.filterSourceStreamsByAddon("Fixture")
            assertEquals(all.take(100), state.value.sourceFilteredStreams)
        } finally { fixture.close() }
    }

    @Test fun `upstream cancellation stops loading and allows reopening both source menus`() = runTest {
        for (episode in listOf(false, true)) {
            var requests = 0
            val fixture = Fixture(this, flow {
                if (++requests == 1) throw CancellationException("provider stopped")
                emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(row)))))
            })
            try {
                fixture.load(episode)
                runCurrent()
                assertFalse("A cancelled provider must not leave a spinner", fixture.loading(episode))
                assertEquals("Interrupted", fixture.error(episode))
                fixture.load(episode)
                runCurrent()
                assertEquals(2, requests)
                assertEquals(listOf(row), fixture.rows(episode))
                assertEquals(null, fixture.error(episode))
            } finally { fixture.close() }
        }
    }

    @Test fun `completion after progress only offers retry in both menus`() = runTest {
        for (episode in listOf(false, true)) {
            val fixture = Fixture(this, flowOf(NetworkResult.Loading))
            try {
                fixture.load(episode)
                runCurrent()
                assertFalse(fixture.loading(episode))
                assertTrue(fixture.rows(episode).isEmpty())
            } finally { fixture.close() }
        }
    }

    @Test fun `a provider exception after results leaves usable rows and a safe message`() = runTest {
        for (episode in listOf(false, true)) {
            val fixture = Fixture(this, flow {
                emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(row)))))
                throw IllegalStateException("private provider detail")
            })
            try {
                fixture.load(episode)
                runCurrent()
                assertFalse(fixture.loading(episode))
                assertEquals("Interrupted", fixture.error(episode))
                assertEquals(listOf(row), fixture.rows(episode))
            } finally { fixture.close() }
            assertTrue("Player work must finish before resetting Main",
                fixture.controller.scope.coroutineContext.job.isCompleted)
        }
    }

    @Test fun `canceling the owner of a search cannot display a provider error`() = runTest {
        for (episode in listOf(false, true)) {
            val fixture = Fixture(this, flow { emit(NetworkResult.Loading); kotlinx.coroutines.awaitCancellation() })
            fixture.load(episode)
            runCurrent()
            fixture.close()
            runCurrent()
            assertEquals(null, fixture.error(episode))
        }
    }

    @Test fun `late preparation from a refreshed request cannot replace the new row in either menu`() = runTest {
        val candidate = row.copy(url = null, infoHash = "a".repeat(40),
            debridCacheStatus = StreamDebridCacheStatus("torbox", "TorBox", StreamDebridCacheState.CACHED))
        val updated = candidate.copy(url = "https://fixture.invalid/current.mkv")
        for (episode in listOf(false, true)) {
            val callbacks = mutableListOf<(Stream, Stream) -> Unit>()
            val fixture = Fixture(this, flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(candidate))))))
            val preparer = mockk<DirectDebridStreamPreparer> {
                coEvery { prepare(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                    callbacks.add(arg(6))
                    Unit
                }
                every { replacePreparedStream(any(), any(), any()) } answers {
                    firstArg<List<AddonStreams>>().map { it.copy(streams = listOf(thirdArg<Stream>())) }
                }
            }
            every { fixture.controller.directDebridStreamPreparer } returns preparer
            every { fixture.controller.playerSettingsDataStore.playerSettings } returns flowOf(PlayerSettings())
            try {
                fixture.load(episode)
                runCurrent()
                fixture.load(episode, refresh = true)
                runCurrent()
                assertEquals(2, callbacks.size)
                callbacks.first()(candidate, candidate.copy(url = "https://fixture.invalid/outgoing.mkv"))
                runCurrent()
                assertEquals(listOf(candidate), fixture.rows(episode))
                callbacks.last()(candidate, updated)
                runCurrent()
                assertEquals(listOf(updated), fixture.rows(episode))
            } finally { fixture.close() }
        }
    }

    private val row = Stream("Available", null, null, "https://fixture.invalid/a.mp4",
        null, null, null, null, null, "Fixture", null)

    private class Fixture(test: TestScope, batches: Flow<NetworkResult<List<AddonStreams>>>) {
        private val lifetime = SupervisorJob(test.backgroundScope.coroutineContext.job)
        private val playerScope = CoroutineScope(test.backgroundScope.coroutineContext + lifetime)
        private var playerBadgeWorker: Job? = null
        private var episodeBadgeWorker: Job? = null
        val requestKey = "movie|fixture|-1|-1"
        private val video = Video(id = "fixture:1:3", title = "Episode 3", released = null,
            thumbnail = null, season = 1, episode = 3, overview = null)
        private var episodeScope: CoroutineScope? = null
        private var episodeJob: Job? = null
        private var episodeKey: String? = null
        private var complete = false
        val state = MutableStateFlow(PlayerUiState(sourceStreamsRequestKey = requestKey))
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns batches
        }
        val servers = mockk<ServerStreams>(relaxed = true) {
            every { isNativeRequest(any()) } returns true
            every { preferredSourceNames(any(), any()) } returns emptySet()
            every { sources(any(), any(), any(), any(), any()) } returns emptyList()
        }
        val plugins = mockk<PluginManager> {
            every { pluginsEnabled } returns flowOf(false)
        }
        var sourceScope: CoroutineScope? = null
        var sourceJob: Job? = null
        var fullList: List<Stream> = emptyList()
        val controller = mockk<PlayerRuntimeController>(relaxed = true) {
            every { _uiState } returns state
            every { scope } returns playerScope
            every { nextEpisodeAutoPlayJob } returns null
            every { debridResolveJob } returns null
            every { context.getString(R.string.source_search_interrupted) } returns "Interrupted"
            every { episodeStreamsScope } answers { episodeScope }
            every { episodeStreamsScope = any() } answers { episodeScope = firstArg() }
            every { episodeStreamsJob } answers { episodeJob }
            every { episodeStreamsJob = any() } answers { episodeJob = firstArg() }
            every { episodeStreamsCacheRequestKey } answers { episodeKey }
            every { episodeStreamsCacheRequestKey = any() } answers { episodeKey = firstArg() }
            every { episodeBadgeJob } answers { episodeBadgeWorker }
            every { episodeBadgeJob = any() } answers { episodeBadgeWorker = firstArg(); Unit }
            coEvery { streamBadgePresentation.apply(any()) } coAnswers { firstArg() }
            every { contentType } returns "movie"
            every { currentVideoId } returns "fixture"
            every { contentId } returns "fixture"
            every { currentSeason } returns null
            every { currentEpisode } returns null
            every { streamRepository } returns repository
            every { serverStreams } returns servers
            every { pluginManager } returns plugins
            every { debridSettingsDataStore } returns null
            every { streamResolutionOwner } returns null
            every { sourceStreamsCacheRequestKey } answers { state.value.sourceStreamsRequestKey }
            every { sourceStreamsFetchCompleted } answers { complete }
            every { sourceStreamsFetchCompleted = any() } answers { complete = firstArg() }
            every { sourceStreamsScope } answers { sourceScope }
            every { sourceStreamsScope = any() } answers { sourceScope = firstArg() }
            every { sourceStreamsJob } answers { sourceJob }
            every { sourceStreamsJob = any() } answers { sourceJob = firstArg() }
            every { sourceChipErrorDismissJob } returns null
            every { sourceBadgeJob } answers { playerBadgeWorker }
            every { sourceBadgeJob = any() } answers { playerBadgeWorker = firstArg(); Unit }
            every { sourceBadgeWork } returns SourceStreamBadgeWork()
            every { streamBadgeSettingsDataStore.settings } returns flowOf(StreamBadgeSettings())
            every { streamBadgePresentation.hasActiveFilters(any()) } returns false
            every { sourceFilterFullList } answers { fullList }
            every { sourceFilterFullList = any() } answers { fullList = firstArg() }
        }

        fun load(episode: Boolean, refresh: Boolean = false) {
            if (episode) controller.loadStreamsForEpisode(video, forceRefresh = refresh)
            else controller.loadSourceStreams(forceRefresh = refresh)
        }

        fun loading(episode: Boolean) = if (episode) state.value.isLoadingEpisodeStreams else state.value.isLoadingSourceStreams
        fun error(episode: Boolean) = if (episode) state.value.episodeStreamsError else state.value.sourceStreamsError
        fun rows(episode: Boolean) = if (episode) state.value.episodeFilteredStreams else state.value.sourceFilteredStreams
        suspend fun close() {
            // Badge matching belongs to the player, independently of either provider search.
            lifetime.cancelAndJoin()
        }
    }
}
