package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.DebridSettingsDataStore

import com.nuvio.tv.core.debrid.DirectDebridFailure
import com.nuvio.tv.core.debrid.DirectDebridFailureReason
import com.nuvio.tv.core.debrid.DirectDebridPlayableResult
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.streams.SourceStreamBadgeWork
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.Video
import io.mockk.Runs
import io.mockk.just
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSourceRecoveryTest {
    private val staticFiles = listOf("PlayerRuntimeControllerStreams", "PlayerLoadingDiagnostics",
        "PlayerRuntimeControllerLifecycle", "PlayerRuntimeControllerInitialization", "PlayerRuntimeControllerScrobble",
        "PlayerRuntimeControllerMetadata", "PlayerRuntimeControllerTorrent", "PlayerRuntimeControllerPlaybackEvents",
        "PlayerRuntimeControllerObservers")

    @After fun cleanup() {
        staticFiles.forEach { unmockkStatic("com.nuvio.tv.ui.screens.player.${it}Kt") }
    }

    @Test fun `debrid failure leaves playback and source rows intact without replacing it with invalid URL`() = runTest {
        for (episode in listOf(false, true)) {
            val f = fixture()
            val failure = DirectDebridFailure(DirectDebridFailureReason.AUTH_EXPIRED, "realdebrid")
            coEvery { f.controller.directDebridResolver.resolveToPlayableStream(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                DirectDebridPlayableResult.Failure(failure)

            f.select(episode, f.source)
            runCurrent()

            assertEquals(failure, if (episode) f.ui.value.episodeResolutionFailure else f.ui.value.sourceResolutionFailure)
            assertEquals("hash:${"a".repeat(40)}",
                if (episode) f.ui.value.episodeFailedStreamKey else f.ui.value.sourceFailedStreamKey)
            assertNull(if (episode) f.ui.value.sourceResolutionFailure else f.ui.value.episodeResolutionFailure)
            assertNull(if (episode) f.ui.value.episodeStreamsError else f.ui.value.sourceStreamsError)
            assertEquals("https://fixture.test/original.mp4", f.ui.value.currentStreamUrl)
            assertEquals(listOf(f.source), f.ui.value.sourceAllStreams)
            assertEquals(listOf(f.source), f.ui.value.episodeAllStreams)
            assertFalse(if (episode) f.ui.value.isLoadingEpisodeStreams else f.ui.value.isLoadingSourceStreams)
            verify(exactly = 0) { f.controller.releasePlayer(any(), any()) }
            verify(exactly = 0) { f.controller.preparePlaybackBeforeStart(any(), any(), any()) }
        }
    }

    @Test fun `a canceled debrid failure cannot fail the newer menu selection`() = runTest {
        for (episode in listOf(false, true)) {
            val f = fixture()
            val release = CompletableDeferred<Unit>()
            coEvery { f.controller.directDebridResolver.resolveToPlayableStream(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                withContext(NonCancellable) { release.await() }
                DirectDebridPlayableResult.Failure(DirectDebridFailure(DirectDebridFailureReason.PROCESSING))
            }
            coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers { CompletableDeferred<Stream?>().await() }
            f.select(episode, f.source)
            runCurrent()
            f.select(episode, f.source.copy(infoHash = null, ytId = "new"))
            runCurrent()
            val current = checkNotNull(f.controller.debridResolveJob)
            release.complete(Unit)
            runCurrent()

            assertSame(current, f.controller.debridResolveJob)
            assertTrue(current.isActive)
            assertNull(f.ui.value.sourceStreamsError)
            assertNull(f.ui.value.episodeStreamsError)
            assertNull(f.ui.value.sourceResolutionFailure)
            assertNull(f.ui.value.episodeResolutionFailure)
            verify(exactly = 0) { f.controller.releasePlayer(any(), any()) }
        }
    }

    @Test fun `URL bearing pinned hoster contracts resolve before either menu replaces playback`() = runTest {
        for (episode in listOf(false, true)) for (type in listOf("hoster", "http")) {
            val f = fixture()
            val hoster = f.source.copy(infoHash = null, url = "https://hoster.fixture.test/source", clientResolve =
                StreamClientResolve(type, null, null, null, null, null, null, null, null, null, null,
                    null, null, "realdebrid", null, null, true))
            val verified = hoster.copy(url = "https://service.fixture.test/verified.mp4", clientResolve = null)
            coEvery { f.controller.directDebridResolver.resolveToPlayableStream(any(), any(), any(), any(), any(), any(), any(), any()) } returns
                DirectDebridPlayableResult.Success(verified)

            f.select(episode, hoster)
            runCurrent()

            assertEquals("episode=$episode type=$type playback preparation",
                listOf("https://service.fixture.test/verified.mp4"), f.preparations)
            assertEquals("episode=$episode type=$type published playback URL",
                "https://service.fixture.test/verified.mp4", f.ui.value.currentStreamUrl)
            coVerify(exactly = 1) {
                f.controller.directDebridResolver.resolveToPlayableStream(hoster, 1, if (episode) 2 else 1,
                    true, if (episode) "fixture:1:2" else "fixture:1:1", true, "series", any())
            }
        }
    }

    @Test fun `a new selection clears only its menu failure`() = runTest {
        for (episode in listOf(false, true)) {
            val f = fixture()
            val failure = DirectDebridFailure(DirectDebridFailureReason.PROCESSING)
            f.ui.value = f.ui.value.copy(sourceResolutionFailure = failure, sourceFailedStreamKey = "old-source",
                episodeResolutionFailure = failure, episodeFailedStreamKey = "old-episode",
                episodeAttemptedSourceKeys = setOf("old-episode"))
            coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers { CompletableDeferred<Stream?>().await() }

            f.select(episode, f.source.copy(infoHash = null, ytId = "new"))

            assertNull(if (episode) f.ui.value.episodeResolutionFailure else f.ui.value.sourceResolutionFailure)
            assertNull(if (episode) f.ui.value.episodeFailedStreamKey else f.ui.value.sourceFailedStreamKey)
            assertEquals(if (episode) emptySet<String>() else setOf("old-episode"), f.ui.value.episodeAttemptedSourceKeys)
            assertEquals(failure, if (episode) f.ui.value.sourceResolutionFailure else f.ui.value.episodeResolutionFailure)
        }
    }

    @Test fun `refresh cancels the menu resolver and clears its failure before searching again`() = runTest {
        for (episode in listOf(false, true)) {
            val f = fixture()
            coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers { CompletableDeferred<Stream?>().await() }
            f.select(episode, f.source.copy(infoHash = null, ytId = "pending"))
            runCurrent()
            val outgoing = checkNotNull(f.controller.debridResolveJob)
            val failure = DirectDebridFailure(DirectDebridFailureReason.PROCESSING)
            f.ui.value = f.ui.value.copy(sourceResolutionFailure = failure, sourceFailedStreamKey = "old-source",
                episodeResolutionFailure = failure, episodeFailedStreamKey = "old-episode",
                episodeAttemptedSourceKeys = setOf("old-episode"))

            if (episode) f.controller.loadStreamsForEpisode(video("fixture:1:2", 2), forceRefresh = true)
            else f.controller.loadSourceStreams(forceRefresh = true)

            assertTrue(outgoing.isCancelled)
            assertNull(if (episode) f.ui.value.episodeResolutionFailure else f.ui.value.sourceResolutionFailure)
            assertNull(if (episode) f.ui.value.episodeFailedStreamKey else f.ui.value.sourceFailedStreamKey)
            assertEquals(if (episode) emptySet<String>() else setOf("old-episode"), f.ui.value.episodeAttemptedSourceKeys)
            assertEquals(failure, if (episode) f.ui.value.sourceResolutionFailure else f.ui.value.episodeResolutionFailure)
            f.controller.sourceStreamsScope?.cancel()
            f.controller.episodeStreamsScope?.cancel()
        }
    }

    @Test fun `reopening current sources after a completed error searches again without forcing refresh`() = runTest {
        val f = fixture()
        val recovered = f.source.copy(infoHash = null, url = "https://fixture.test/recovered.mp4")
        f.ui.value = f.ui.value.copy(sourceAllStreams = emptyList(), sourceFilteredStreams = emptyList(),
            sourceStreamsError = "Synthetic previous search failure", sourceStreamsRequestKey = "series|fixture:1:1|1|1")
        var completed = true
        every { f.controller.sourceStreamsFetchCompleted } answers { completed }
        every { f.controller.sourceStreamsFetchCompleted = any() } answers { completed = firstArg() }
        every { f.controller.sourceStreamsCacheRequestKey } returns "series|fixture:1:1|1|1"
        every { f.controller.addonRepository.getInstalledAddons() } returns flowOf(emptyList())
        every { f.controller.pluginManager.pluginsEnabled } returns flowOf(false)
        every { f.controller.serverStreams.isNativeRequest(any()) } returns false
        every { f.controller.serverStreams.preferredSourceNames(any(), any()) } returns emptySet()
        every { f.controller.serverStreams.sources(any(), any(), any(), any(), any()) } returns emptyList()
        every { f.controller.scheduleSourceBadgeApplication() } just Runs
        every { f.controller.sourceBadgeWork } returns SourceStreamBadgeWork()
        every { f.controller.streamRepository.getStreamsFromAllAddons("series", "fixture:1:1", 1, 1, false) } returns
            flowOf(NetworkResult.Success(listOf(AddonStreams("Synthetic sources", null, listOf(recovered)))))
        try {
            f.controller.loadSourceStreams(forceRefresh = false)
            runCurrent()

            assertEquals(listOf(recovered), f.ui.value.sourceFilteredStreams)
            assertNull(f.ui.value.sourceStreamsError)
            assertFalse(f.ui.value.isLoadingSourceStreams)
            assertEquals("https://fixture.test/original.mp4", f.ui.value.currentStreamUrl)
        } finally { f.controller.sourceStreamsScope?.cancel() }
    }

    @Test fun `opening a different cached episode clears the old episode failure`() = runTest {
        val f = fixture()
        every { f.controller.episodeStreamsCacheRequestKey } returns "series|fixture:1:3|1|3"
        f.ui.value = f.ui.value.copy(episodeResolutionFailure = DirectDebridFailure(DirectDebridFailureReason.PROCESSING),
            episodeFailedStreamKey = "old-episode")

        f.controller.loadStreamsForEpisode(video("fixture:1:3", 3))

        assertEquals("fixture:1:3", f.ui.value.episodeStreamsForVideoId)
        assertNull(f.ui.value.episodeResolutionFailure)
        assertNull(f.ui.value.episodeFailedStreamKey)
    }

    @Test fun `a late failure for a changed target cannot populate either current menu`() = runTest {
        for (episode in listOf(false, true)) {
            val f = fixture()
            val release = CompletableDeferred<Unit>()
            coEvery { f.controller.directDebridResolver.resolveToPlayableStream(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                release.await()
                DirectDebridPlayableResult.Failure(DirectDebridFailure(DirectDebridFailureReason.PROCESSING))
            }
            f.select(episode, f.source)
            runCurrent()
            f.ui.value = if (episode) f.ui.value.copy(episodeStreamsForVideoId = "fixture:1:3", episodeStreamsEpisode = 3)
                else f.ui.value.copy(currentVideoId = "fixture:1:3", currentEpisode = 3)

            release.complete(Unit)
            runCurrent()

            assertNull(f.ui.value.sourceResolutionFailure)
            assertNull(f.ui.value.episodeResolutionFailure)
            assertNull(f.ui.value.sourceStreamsError)
            assertNull(f.ui.value.episodeStreamsError)
            assertNull(f.controller.debridResolveJob)
            verify(exactly = 0) { f.controller.releasePlayer(any(), any()) }
        }
    }

    private fun video(id: String, episode: Int) = Video(id = id, title = "Episode $episode", released = null,
        thumbnail = null, season = 1, episode = episode, overview = null)

    private data class Fixture(val controller: PlayerRuntimeController, val ui: MutableStateFlow<PlayerUiState>,
        val source: Stream, val preparations: MutableList<String>) {
        fun select(episode: Boolean, stream: Stream) {
            if (episode) controller.switchToEpisodeStream(stream) else controller.switchToSourceStream(stream)
        }
    }

    private fun TestScope.fixture(): Fixture {
        staticFiles.forEach { mockkStatic("com.nuvio.tv.ui.screens.player.${it}Kt") }
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val sourceOwner = mockk<DebridSettingsDataStore> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileSelectionRevision } returns 1L
            every { activeCredentialRevision } returns 1L
        }
        every { controller.debridSettingsDataStore } returns sourceOwner
        every { controller.profileId } returns 1
        val source = Stream("Selected source", null, null, null, null, "a".repeat(40), null,
            null, null, "Synthetic sources", null)
        val ui = MutableStateFlow(PlayerUiState(currentVideoId = "fixture:1:1", currentSeason = 1,
            currentEpisode = 1, currentStreamUrl = "https://fixture.test/original.mp4",
            sourceAllStreams = listOf(source), sourceFilteredStreams = listOf(source),
            episodeAllStreams = listOf(source), episodeFilteredStreams = listOf(source),
            episodeStreamsForVideoId = "fixture:1:2", episodeStreamsSeason = 1, episodeStreamsEpisode = 2))
        val preparations = mutableListOf<String>()
        var currentUrl = "https://fixture.test/original.mp4"
        var resolution: Job? = null
        var sourceScope: CoroutineScope? = null
        var episodeScope: CoroutineScope? = null
        var owner: StreamResolutionOwner? = null
        every { controller.scope } returns backgroundScope
        every { controller._uiState } returns ui
        every { controller.debridResolveJob } answers { resolution }
        every { controller.debridResolveJob = any() } answers { resolution = firstArg() }
        every { controller.streamResolutionOwner } answers { owner }
        every { controller.streamResolutionOwner = any() } answers { owner = firstArg() }
        every { controller.sourceStreamsScope } answers { sourceScope }
        every { controller.sourceStreamsScope = any() } answers { sourceScope = firstArg() }
        every { controller.episodeStreamsScope } answers { episodeScope }
        every { controller.episodeStreamsScope = any() } answers { episodeScope = firstArg() }
        every { controller.contentType } returns "series"
        every { controller.contentId } returns null
        every { controller.currentStreamUrl } answers { currentUrl }
        every { controller.currentStreamUrl = any() } answers { currentUrl = firstArg() }
        every { controller.currentVideoId } answers { ui.value.currentVideoId }
        every { controller.currentSeason } answers { ui.value.currentSeason }
        every { controller.currentEpisode } answers { ui.value.currentEpisode }
        every { controller.nextEpisodeAutoPlayJob } returns null
        every { controller._exoPlayer } returns null
        every { controller.currentHeaders } returns emptyMap()
        every { controller.stopTorrentStream() } just Runs
        every { controller.flushPlaybackSnapshotForSwitchOrExit() } just Runs
        every { controller.scheduleHideControls() } just Runs
        every { controller.applyStreamAudioDelay(any(), any()) } just Runs
        every { controller.resetLoadingOverlayForNewStream() } just Runs
        every { controller.showStreamSourceIndicator(any()) } just Runs
        every { controller.recomputeNextEpisode(any()) } just Runs
        every { controller.updateEpisodeDescription() } just Runs
        every { controller.fetchParentalGuide(any(), any(), any(), any()) } just Runs
        every { controller.fetchSkipIntervals(any(), any(), any()) } just Runs
        every { controller.loadSavedProgressFor(any(), any()) } just Runs
        every { controller.releasePlayer(false, false) } just Runs
        every { controller.preparePlaybackBeforeStart(any(), any(), any()) } answers { preparations += secondArg<String>() }
        every { controller.initializePlayer(any(), any(), any(), any(), any()) } answers { preparations += secondArg<String>() }
        every { controller.context.getString(any()) } returns "Invalid URL fallback"
        every { controller.context.resources.getString(any()) } returns "Typed failure"
        every { controller.recordLoadingDiagnosticEvent(any(), any(), any(), any()) } returns Unit
        return Fixture(controller, ui, source, preparations)
    }
}
