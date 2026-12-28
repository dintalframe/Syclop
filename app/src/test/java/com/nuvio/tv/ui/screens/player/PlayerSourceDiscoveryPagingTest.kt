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
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceProviderOutcome
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceConfigurationChangedException
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.data.local.DebridSettingsDataStore
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.CompletableDeferred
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

    @Test fun `both menus retry failed providers without clearing filters rows playback or a source resolution`() = runTest {
        for (episode in listOf(false, true)) {
            val finishRetry = CompletableDeferred<Unit>()
            val recovered = row.copy(name = "Recovered", url = "https://fixture.invalid/b.mp4")
            val initial = AddonStreams("Fixture", null, listOf(row), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE))
            val fixture = Fixture(this, flowOf(NetworkResult.Success(listOf(initial))))
            var retries = 0
            every { fixture.repository.retryFailedProviders(any(), any(), any(), any()) } answers {
                retries++
                flow {
                    emit(NetworkResult.Success(listOf(initial.copy(searchDiagnostics = diagnostic(SourceProviderStatus.RUNNING)))))
                    finishRetry.await()
                    emit(NetworkResult.Success(listOf(initial.copy(streams = listOf(row, recovered),
                        searchDiagnostics = diagnostic(SourceProviderStatus.SUCCEEDED)))))
                }
            }
            try {
                fixture.load(episode)
                runCurrent()
                if (episode) fixture.controller.filterEpisodeStreamsByAddon("Fixture")
                else fixture.controller.filterSourceStreamsByAddon("Fixture")
                val resolving = Job()
                every { fixture.controller.debridResolveJob } returns resolving
                every { fixture.controller.streamResolutionOwner } returns
                    if (episode) StreamResolutionOwner.EPISODE_SOURCES else StreamResolutionOwner.CURRENT_SOURCES
                fixture.state.value = fixture.state.value.copy(currentStreamUrl = "https://fixture.invalid/active.mp4",
                    isLoadingSourceStreams = !episode, isLoadingEpisodeStreams = episode)
                fixture.load(episode, retry = true)
                fixture.load(episode, retry = true)
                runCurrent()
                assertEquals(1, retries)
                assertEquals(listOf(row), fixture.rows(episode))
                assertEquals("Fixture", if (episode) fixture.state.value.episodeSelectedAddonFilter else fixture.state.value.sourceSelectedAddonFilter)
                assertTrue("Retry cannot cancel a source the viewer is already resolving", resolving.isActive)
                assertTrue(if (episode) fixture.state.value.episodeIsRetryingFailedProviders else fixture.state.value.sourceIsRetryingFailedProviders)
                finishRetry.complete(Unit)
                runCurrent()
                assertEquals(listOf(row, recovered), fixture.rows(episode))
                assertEquals("https://fixture.invalid/active.mp4", fixture.state.value.currentStreamUrl)
                assertFalse(if (episode) fixture.state.value.episodeIsRetryingFailedProviders else fixture.state.value.sourceIsRetryingFailedProviders)
                assertTrue(resolving.isActive)
                assertTrue("Retry must preserve the explicit resolver's progress", fixture.loading(episode))
                resolving.cancel()
            } finally { finishRetry.complete(Unit); fixture.close() }
        }
    }

    @Test fun `both menus retain an expired retry and require an explicit full refresh`() = runTest {
        for (episode in listOf(false, true)) {
            val initial = AddonStreams("Fixture", null, listOf(row), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE))
            val fixture = Fixture(this, flowOf(NetworkResult.Success(listOf(initial))))
            var retries = 0
            every { fixture.repository.retryFailedProviders(any(), any(), any(), any()) } answers {
                retries++
                flowOf(NetworkResult.Error("synthetic expired search", NetworkResult.SOURCE_SEARCH_SESSION_EXPIRED_CODE))
            }
            try {
                fixture.load(episode)
                runCurrent()
                fixture.load(episode, retry = true)
                runCurrent()
                assertEquals(listOf(row), fixture.rows(episode))
                assertEquals(null, fixture.error(episode))
                assertTrue(if (episode) fixture.state.value.episodeRetrySessionUnavailable else fixture.state.value.sourceRetrySessionUnavailable)
                fixture.load(episode, retry = true)
                runCurrent()
                assertEquals(1, retries)
                fixture.load(episode, refresh = true)
                runCurrent()
                assertFalse(if (episode) fixture.state.value.episodeRetrySessionUnavailable else fixture.state.value.sourceRetrySessionUnavailable)
            } finally { fixture.close() }
        }
    }

    @Test fun `retry uses the full fresh projection preserving equal URL candidates and removing unavailable rows`() = runTest {
        for (episode in listOf(false, true)) {
            val first = row.copy(title = "First candidate", fileIdx = 1)
            val second = row.copy(title = "Different candidate sharing URL", fileIdx = 2)
            val unavailable = row.copy(name = "No longer available", url = "https://fixture.invalid/old.mp4")
            val initial = AddonStreams("Fixture", null, listOf(first, second, unavailable), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE))
            val fresh = initial.copy(streams = listOf(first, second), searchDiagnostics = diagnostic(SourceProviderStatus.SUCCEEDED))
            val fixture = Fixture(this, flowOf(NetworkResult.Success(listOf(initial))))
            every { fixture.repository.retryFailedProviders(any(), any(), any(), any()) } returns flowOf(NetworkResult.Success(listOf(fresh)))
            try {
                fixture.load(episode)
                runCurrent()
                fixture.load(episode, retry = true)
                runCurrent()
                assertEquals("The repository owns the complete availability projection", listOf(first, second), fixture.rows(episode))
            } finally { fixture.close() }
        }
    }

    @Test fun `reviewing filters reobserves the same request without full refresh and restores the provider selection`() = runTest {
        for (episode in listOf(false, true)) {
            val initial = AddonStreams("Fixture", null, listOf(row), diagnostic(SourceProviderStatus.SUCCEEDED), hiddenByPreferencesCount = 1)
            val restored = row.copy(name = "Restored by reviewed filters", url = "https://fixture.invalid/restored.mp4")
            val fixture = Fixture(this, flowOf(NetworkResult.Success(listOf(initial))))
            val fullRefreshFlags = mutableListOf<Boolean>()
            every { fixture.repository.getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                fullRefreshFlags += arg<Boolean>(4)
                flowOf(NetworkResult.Success(listOf(if (fullRefreshFlags.size == 1) initial else initial.copy(
                    streams = listOf(row, restored), hiddenByPreferencesCount = 0))))
            }
            try {
                fixture.load(episode)
                runCurrent()
                if (episode) fixture.controller.filterEpisodeStreamsByAddon("Fixture") else fixture.controller.filterSourceStreamsByAddon("Fixture")
                fixture.state.value = fixture.state.value.copy(showSourcesPanel = !episode, showEpisodesPanel = episode,
                    showEpisodeStreams = episode, currentStreamUrl = "https://fixture.invalid/playing.mp4")
                fixture.controller.reviewSourceFilters()
                fixture.controller.resumeSourceFilterReview()
                runCurrent()
                assertEquals(listOf(false, false), fullRefreshFlags)
                assertEquals(listOf(row, restored), fixture.rows(episode))
                assertEquals("Fixture", if (episode) fixture.state.value.episodeSelectedAddonFilter else fixture.state.value.sourceSelectedAddonFilter)
                assertEquals("https://fixture.invalid/playing.mp4", fixture.state.value.currentStreamUrl)
                assertEquals(0, if (episode) fixture.state.value.episodeHiddenByPreferencesCount else fixture.state.value.sourceHiddenByPreferencesCount)
            } finally { fixture.close() }
        }
    }

    @Test fun `both menus wait for the slower provider before enabling a failed provider retry`() = runTest {
        for (episode in listOf(false, true)) {
            val finishSlowProvider = CompletableDeferred<Unit>()
            val initial = AddonStreams("Fixture", null, listOf(row), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE))
            val fixture = Fixture(this, flow {
                emit(NetworkResult.Success(listOf(initial)))
                finishSlowProvider.await()
                emit(NetworkResult.Success(listOf(initial)))
            })
            var retries = 0
            every { fixture.repository.retryFailedProviders(any(), any(), any(), any()) } answers {
                retries++
                flowOf(NetworkResult.Success(listOf(initial.copy(searchDiagnostics = diagnostic(SourceProviderStatus.SUCCEEDED)))))
            }
            try {
                fixture.load(episode)
                runCurrent()
                assertFalse(if (episode) fixture.state.value.episodeSearchSettled else fixture.state.value.sourceSearchSettled)
                fixture.load(episode, retry = true)
                runCurrent()
                assertEquals(0, retries)
                assertEquals(listOf(row), fixture.rows(episode))
                finishSlowProvider.complete(Unit)
                runCurrent()
                assertTrue(if (episode) fixture.state.value.episodeSearchSettled else fixture.state.value.sourceSearchSettled)
                fixture.load(episode, retry = true)
                runCurrent()
                assertEquals(1, retries)
            } finally { finishSlowProvider.complete(Unit); fixture.close() }
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    @Test fun `changing the selected episode drops a noncooperative late retry including obsolete badges and playback effects`() = runTest {
        val lateOldResult = CompletableDeferred<Unit>()
        val finishNewEpisode = CompletableDeferred<Unit>()
        val initial = AddonStreams("Fixture", null, listOf(row), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE))
        val late = row.copy(name = "Obsolete episode source", badges = listOf(StreamBadge("Obsolete episode badge")))
        val fresh = row.copy(name = "Selected episode 4 source", url = "https://fixture.invalid/episode4.mp4",
            badges = listOf(StreamBadge("Episode 4 badge")))
        val fixture = Fixture(this, flowOf(NetworkResult.Success(listOf(initial))))
        val newVideo = fixture.video.copy(id = "fixture:1:4", episode = 4, title = "Episode 4")
        every { fixture.repository.getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
            if (arg<String>(1) == fixture.video.id) flowOf(NetworkResult.Success(listOf(initial)))
            else flow {
                emit(NetworkResult.Loading)
                finishNewEpisode.await()
                emit(NetworkResult.Success(listOf(initial.copy(streams = listOf(fresh),
                    searchDiagnostics = diagnostic(SourceProviderStatus.SUCCEEDED)))))
            }
        }
        every { fixture.repository.retryFailedProviders(any(), any(), any(), any()) } returns
            object : Flow<NetworkResult<List<AddonStreams>>> {
                override suspend fun collect(collector: FlowCollector<NetworkResult<List<AddonStreams>>>) {
                    collector.emit(NetworkResult.Success(listOf(initial.copy(searchDiagnostics = diagnostic(SourceProviderStatus.RUNNING)))))
                    // A provider callback may already be queued when the viewer changes episode.
                    withContext(NonCancellable) {
                        lateOldResult.await()
                        collector.emit(NetworkResult.Success(listOf(initial.copy(streams = listOf(late),
                            searchDiagnostics = diagnostic(SourceProviderStatus.SUCCEEDED)))))
                    }
                }
            }
        try {
            fixture.state.value = fixture.state.value.copy(currentStreamUrl = "https://fixture.invalid/playing-episode2.mp4",
                currentVideoId = "fixture:1:2", currentSeason = 1, currentEpisode = 2,
                streamAutoPlayMode = com.nuvio.tv.data.local.StreamAutoPlayMode.FIRST_STREAM,
                streamAutoPlayNextEpisodeEnabled = true)
            fixture.load(episode = true)
            runCurrent()
            fixture.load(episode = true, retry = true)
            runCurrent()
            assertTrue(fixture.state.value.episodeIsRetryingFailedProviders)
            val oldRetry = checkNotNull(fixture.controller.episodeStreamsJob)
            fixture.controller.loadStreamsForEpisode(newVideo, forceRefresh = false)
            runCurrent()
            assertTrue(oldRetry.isCancelled)
            val selectedNewEpisode = fixture.state.value
            assertEquals(newVideo.id, selectedNewEpisode.episodeStreamsForVideoId)
            assertTrue(selectedNewEpisode.isLoadingEpisodeStreams)
            assertTrue(selectedNewEpisode.episodeAllStreams.isEmpty())
            lateOldResult.complete(Unit)
            runCurrent()
            assertEquals("An old episode's result and completion cannot change the replacement generation", selectedNewEpisode, fixture.state.value)
            finishNewEpisode.complete(Unit)
            runCurrent()
            assertEquals(listOf(fresh), fixture.rows(episode = true))
            assertEquals(listOf("Episode 4 badge"), fixture.rows(true).single().badges.map { it.name })
            assertEquals("fixture:1:2", fixture.state.value.currentVideoId)
            assertEquals(2, fixture.state.value.currentEpisode)
            assertEquals("https://fixture.invalid/playing-episode2.mp4", fixture.state.value.currentStreamUrl)
            assertEquals(null, fixture.state.value.postPlayMode)
            assertFalse(fixture.state.value.playbackEnded)
        } finally { lateOldResult.complete(Unit); finishNewEpisode.complete(Unit); fixture.close() }
    }

    @Test fun `viewer ownership loss and provider removal clear retained retry rows in both menus and explicit refresh recovers`() = runTest {
        for (episode in listOf(false, true)) for (providerRemoved in listOf(false, true)) {
            val finishRetry = CompletableDeferred<Unit>()
            val credentials = AtomicLong(1L)
            val initial = AddonStreams("Fixture", null, listOf(row), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE))
            val obsolete = row.copy(name = "Obsolete retained target", badges = listOf(StreamBadge("Obsolete account badge")))
            val restored = row.copy(name = "Current viewer refreshed source", url = "https://fixture.invalid/current-viewer.mp4")
            val fixture = Fixture(this, flowOf(NetworkResult.Success(listOf(initial))))
            val store = mockk<DebridSettingsDataStore>(relaxed = true) {
                every { activeProfileId } returns MutableStateFlow(1)
                every { activeProfileSelectionRevision } returns 1L
                every { activeCredentialRevision } answers { credentials.get() }
            }
            every { fixture.controller.debridSettingsDataStore } returns store
            every { fixture.controller.profileId } returns 1
            var searches = 0
            every { fixture.repository.getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                flowOf(NetworkResult.Success(listOf(if (searches == 1) initial else initial.copy(streams = listOf(restored),
                    searchDiagnostics = diagnostic(SourceProviderStatus.SUCCEEDED)))))
            }
            every { fixture.repository.retryFailedProviders(any(), any(), any(), any()) } returns flow {
                emit(NetworkResult.Success(listOf(initial.copy(searchDiagnostics = diagnostic(SourceProviderStatus.RUNNING)))))
                finishRetry.await()
                if (providerRemoved) throw SourceConfigurationChangedException()
                emit(NetworkResult.Success(listOf(initial.copy(streams = listOf(obsolete),
                    searchDiagnostics = diagnostic(SourceProviderStatus.SUCCEEDED)))))
            }
            try {
                fixture.state.value = fixture.state.value.copy(currentStreamUrl = "https://fixture.invalid/active.mp4",
                    currentVideoId = "fixture:1:2", currentSeason = 1, currentEpisode = 2)
                fixture.load(episode)
                runCurrent()
                fixture.load(episode, retry = true)
                runCurrent()
                assertEquals(listOf(row), fixture.rows(episode))
                assertTrue(if (episode) fixture.state.value.episodeIsRetryingFailedProviders else fixture.state.value.sourceIsRetryingFailedProviders)
                if (!providerRemoved) credentials.incrementAndGet()
                finishRetry.complete(Unit)
                runCurrent()
                val cleared = fixture.state.value
                assertTrue("Old viewer/provider rows must be removed", fixture.rows(episode).isEmpty())
                assertFalse(fixture.loading(episode))
                assertFalse(if (episode) cleared.episodeIsRetryingFailedProviders else cleared.sourceIsRetryingFailedProviders)
                assertFalse(if (episode) cleared.episodeRetrySessionUnavailable else cleared.sourceRetrySessionUnavailable)
                assertTrue(if (episode) cleared.episodeSearchDiagnostics.isEmpty() else cleared.sourceSearchDiagnostics.isEmpty())
                assertTrue(if (episode) cleared.episodeSourceChips.isEmpty() else cleared.sourceChips.isEmpty())
                assertEquals(null, if (episode) cleared.episodeResolutionFailure else cleared.sourceResolutionFailure)
                assertEquals(null, if (episode) cleared.episodeFailedStreamKey else cleared.sourceFailedStreamKey)
                assertEquals(null, if (episode) fixture.controller.episodeStreamsCacheRequestKey else cleared.sourceStreamsRequestKey)
                if (!episode) assertFalse(fixture.controller.sourceStreamsFetchCompleted)
                assertEquals("https://fixture.invalid/active.mp4", cleared.currentStreamUrl)
                assertEquals("fixture:1:2", cleared.currentVideoId)
                assertEquals(null, cleared.postPlayMode)
                assertEquals(1, searches)
                fixture.load(episode, refresh = true)
                runCurrent()
                assertEquals(2, searches)
                assertEquals(listOf(restored), fixture.rows(episode))
                assertEquals(null, fixture.error(episode))
                assertEquals("https://fixture.invalid/active.mp4", fixture.state.value.currentStreamUrl)
            } finally { finishRetry.complete(Unit); fixture.close() }
        }
    }

    private fun diagnostic(status: SourceProviderStatus) = SourceSearchDiagnostics(providers = 1,
        completed = if (status == SourceProviderStatus.RUNNING) 0 else 1,
        failed = if (status == SourceProviderStatus.TEMPORARY_FAILURE) 1 else 0,
        complete = status != SourceProviderStatus.RUNNING,
        providerOutcomes = listOf(SourceProviderOutcome("fixture", status)))

    private val row = Stream("Available", null, null, "https://fixture.invalid/a.mp4",
        null, null, null, null, null, "Fixture", null)

    private class Fixture(test: TestScope, batches: Flow<NetworkResult<List<AddonStreams>>>) {
        private val lifetime = SupervisorJob(test.backgroundScope.coroutineContext.job)
        private val playerScope = CoroutineScope(test.backgroundScope.coroutineContext + lifetime)
        private var playerBadgeWorker: Job? = null
        private var episodeBadgeWorker: Job? = null
        val requestKey = "movie|fixture|-1|-1"
        val video = Video(id = "fixture:1:3", title = "Episode 3", released = null,
            thumbnail = null, season = 1, episode = 3, overview = null)
        private var episodeScope: CoroutineScope? = null
        private var episodeJob: Job? = null
        private var episodeKey: String? = null
        private var complete = false
        private var reviewPending = false
        val state = MutableStateFlow(PlayerUiState(sourceStreamsRequestKey = requestKey, episodesAll = listOf(video)))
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
            every { sourceFilterReviewPending } answers { reviewPending }
            every { sourceFilterReviewPending = any() } answers { reviewPending = firstArg() }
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

        fun load(episode: Boolean, refresh: Boolean = false, retry: Boolean = false) {
            if (episode) controller.loadStreamsForEpisode(video, forceRefresh = refresh, retryFailedProviders = retry)
            else controller.loadSourceStreams(forceRefresh = refresh, retryFailedProviders = retry)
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
