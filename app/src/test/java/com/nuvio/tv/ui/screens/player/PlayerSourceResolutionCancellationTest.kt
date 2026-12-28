package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.DebridSettingsDataStore

import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.Video
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Real selection handlers; resolution and native playback preparation are external boundaries. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSourceResolutionCancellationTest {
    @After fun cleanup() {
        listOf("Streams", "Scrobble", "Lifecycle", "Initialization", "Metadata", "Torrent", "PlaybackEvents", "Observers")
            .forEach { unmockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeController${it}Kt") }
    }

    @Test fun `a directly playable episode cancels the previous source before preparation finishes`() = runTest {
        val f = fixture()
        val release = CompletableDeferred<Stream?>()
        coEvery { f.controller.resolveDirectDebridStreamIfNeeded(any(), any(), any(), any()) } coAnswers {
            release.await()
        }
        f.controller.switchToEpisodeStream(source("Resolving A").copy(infoHash = "a".repeat(40)))
        runCurrent()
        val outgoing = checkNotNull(f.controller.debridResolveJob)

        f.controller.switchToEpisodeStream(source("Selected B", "https://fixture.test/b.mp4"))
        assertTrue(outgoing.isCancelled)
        release.complete(source("Resolved A", "https://fixture.test/a.mp4"))
        runCurrent()

        assertEquals(listOf("https://fixture.test/b.mp4"), f.preparations)
        assertEquals("https://fixture.test/b.mp4", f.ui.value.currentStreamUrl)
    }

    @Test fun `a canceled resolver returning late cannot clear or fail the newer selection`() = runTest {
        for (episodePanel in listOf(false, true)) {
            val f = fixture()
            val release = CompletableDeferred<Unit>()
            coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers {
                if (secondArg<Stream>().ytId == "old") {
                    withContext(NonCancellable) { release.await() }
                    null
                } else {
                    CompletableDeferred<Stream?>().await()
                }
            }
            fun select(id: String) {
                val selected = source(id).copy(ytId = id)
                if (episodePanel) f.controller.switchToEpisodeStream(selected)
                else f.controller.switchToSourceStream(selected)
            }
            select("old")
            runCurrent()
            val outgoing = checkNotNull(f.controller.debridResolveJob)
            select("new")
            runCurrent()
            val current = checkNotNull(f.controller.debridResolveJob)
            assertTrue(outgoing.isCancelled)

            release.complete(Unit)
            runCurrent()

            assertSame(current, f.controller.debridResolveJob)
            assertTrue(current.isActive)
            assertNull(f.ui.value.sourceStreamsError)
            assertNull(f.ui.value.episodeStreamsError)
            assertTrue(if (episodePanel) f.ui.value.isLoadingEpisodeStreams else f.ui.value.isLoadingSourceStreams)
            assertTrue(f.preparations.isEmpty())
        }
    }

    @Test fun `successful resolution can reenter either selection handler without canceling itself`() = runTest {
        for (episodePanel in listOf(false, true)) {
            val f = fixture()
            val release = CompletableDeferred<Stream?>()
            coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers { release.await() }
            val selected = source("Selected").copy(ytId = "selected")
            if (episodePanel) f.controller.switchToEpisodeStream(selected)
            else f.controller.switchToSourceStream(selected)
            runCurrent()
            val resolution = checkNotNull(f.controller.debridResolveJob)

            release.complete(source("Selected", "https://fixture.test/selected.mp4"))
            runCurrent()

            assertEquals(listOf("https://fixture.test/selected.mp4"), f.preparations)
            assertFalse(resolution.isCancelled)
            assertTrue(resolution.isCompleted)
            assertNull(f.controller.debridResolveJob)
        }
    }

    @Test fun `an invalid replacement stops resolver loading in either source panel`() = runTest {
        for (episodePanel in listOf(false, true)) {
            val f = fixture()
            coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers { CompletableDeferred<Stream?>().await() }
            fun select(stream: Stream) {
                if (episodePanel) f.controller.switchToEpisodeStream(stream)
                else f.controller.switchToSourceStream(stream)
            }
            select(source("Resolving").copy(ytId = "selected"))
            runCurrent()
            val outgoing = checkNotNull(f.controller.debridResolveJob)

            select(source("Invalid replacement"))
            runCurrent()

            assertTrue(outgoing.isCancelled)
            assertNull(f.controller.debridResolveJob)
            assertFalse(f.ui.value.isLoadingSourceStreams)
            assertFalse(f.ui.value.isLoadingEpisodeStreams)
            assertTrue(f.preparations.isEmpty())
        }
    }

    @Test fun `an immediate resolver cannot overwrite the live nested browser authorization job`() = runTest {
        val f = fixture(immediate = true)
        val authorization = CompletableDeferred<Boolean>()
        coEvery { f.controller.resolveYouTubeStream(any()) } returns
            source("External video").copy(externalUrl = "https://fixture.test/watch")
        coEvery { f.controller.directDebridResolver.isPlaybackAuthorized(any(), any(), any(), any(), any(), any()) } coAnswers {
            withContext(NonCancellable) { authorization.await() }
        }

        f.controller.switchToSourceStream(source("Video").copy(ytId = "selected"))
        val nested = checkNotNull(f.controller.debridResolveJob)
        val nestedWasActive = nested.isActive

        f.controller.switchToSourceStream(source("Invalid replacement"))
        val replacement = f.ui.value
        authorization.complete(false)
        runCurrent()

        assertTrue(nestedWasActive)
        assertTrue(nested.isCancelled)
        assertNull(f.controller.debridResolveJob)
        assertEquals(replacement, f.ui.value)
        assertTrue(f.preparations.isEmpty())
    }

    @Test fun `explicit Back cancels its menu resolution before a late source can start playback`() = runTest {
        for (back in listOf(PlayerEvent.OnDismissSourcesPanel, PlayerEvent.OnBackFromEpisodeStreams,
            PlayerEvent.OnDismissEpisodesPanel)) {
            val f = fixture()
            val release = CompletableDeferred<Stream?>()
            coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers {
                withContext(NonCancellable) { release.await() }
            }
            val sourcePanel = back == PlayerEvent.OnDismissSourcesPanel
            f.ui.value = f.ui.value.copy(showSourcesPanel = sourcePanel,
                showEpisodesPanel = !sourcePanel, showEpisodeStreams = !sourcePanel)
            val selected = source("Pending source").copy(ytId = "selected")
            if (sourcePanel) f.controller.switchToSourceStream(selected)
            else f.controller.switchToEpisodeStream(selected)
            runCurrent()
            val outgoing = checkNotNull(f.controller.debridResolveJob)

            f.controller.onEvent(back)
            val afterBack = f.ui.value
            release.complete(source("Late source", "https://fixture.test/late.mp4"))
            runCurrent()

            assertTrue(outgoing.isCancelled)
            assertEquals(afterBack, f.ui.value)
            assertTrue(f.preparations.isEmpty())
        }
    }

    @Test fun `opening a different cached episode target cancels the old menu selection`() = runTest {
        val f = fixture()
        val release = CompletableDeferred<Stream?>()
        coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers {
            withContext(NonCancellable) { release.await() }
        }
        every { f.controller.contentType } returns "series"
        every { f.controller.episodeStreamsCacheRequestKey } returns "series|fixture:1:3|1|3"
        f.ui.value = f.ui.value.copy(episodeAllStreams = listOf(source("Cached source")))
        f.controller.switchToEpisodeStream(source("Pending episode 2").copy(ytId = "selected"))
        runCurrent()
        val outgoing = checkNotNull(f.controller.debridResolveJob)

        f.controller.loadStreamsForEpisode(Video(id = "fixture:1:3", title = "Episode 3", released = null,
            thumbnail = null, season = 1, episode = 3, overview = null))
        val newTarget = f.ui.value
        release.complete(source("Late episode 2", "https://fixture.test/episode2.mp4"))
        runCurrent()

        assertTrue(outgoing.isCancelled)
        assertEquals("fixture:1:3", f.ui.value.episodeStreamsForVideoId)
        assertEquals(newTarget, f.ui.value)
        assertTrue(f.preparations.isEmpty())
    }

    @Test fun `explicit Back prevents a late authorization from opening the source in a browser`() = runTest {
        for (episodePanel in listOf(false, true)) {
            val f = fixture()
            val authorization = CompletableDeferred<Boolean>()
            coEvery { f.controller.directDebridResolver.isPlaybackAuthorized(any(), any(), any(), any(), any(), any()) } coAnswers {
                withContext(NonCancellable) { authorization.await() }
            }
            val selected = source("External source").copy(externalUrl = "https://fixture.test/watch")
            if (episodePanel) f.controller.switchToEpisodeStream(selected)
            else f.controller.switchToSourceStream(selected)
            runCurrent()
            val outgoing = f.controller.debridResolveJob

            f.controller.onEvent(if (episodePanel) PlayerEvent.OnBackFromEpisodeStreams else PlayerEvent.OnDismissSourcesPanel)
            val afterBack = f.ui.value
            authorization.complete(true)
            runCurrent()

            assertNotNull(outgoing)
            assertTrue(outgoing!!.isCancelled)
            assertEquals(afterBack, f.ui.value)
            verify(exactly = 0) { f.controller.context.startActivity(any()) }
        }
    }

    @Test fun `closing unrelated menus leaves automatic next episode resolution active`() = runTest {
        val f = fixture()
        val release = CompletableDeferred<Stream?>()
        coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers { release.await() }
        f.controller.switchToEpisodeStream(source("Automatic next").copy(ytId = "selected"), isAutoPlay = true)
        runCurrent()
        val automatic = checkNotNull(f.controller.debridResolveJob)

        f.controller.onEvent(PlayerEvent.OnDismissSourcesPanel)
        f.controller.onEvent(PlayerEvent.OnBackFromEpisodeStreams)
        f.controller.onEvent(PlayerEvent.OnDismissEpisodesPanel)
        val stillActive = automatic.isActive
        release.complete(source("Automatic next", "https://fixture.test/next.mp4"))
        runCurrent()

        assertTrue(stillActive)
        assertEquals(listOf("https://fixture.test/next.mp4"), f.preparations)
    }

    @Test fun `canceling a source selection preserves unrelated episode discovery loading`() = runTest {
        val f = fixture()
        coEvery { f.controller.resolveYouTubeStream(any()) } coAnswers { CompletableDeferred<Stream?>().await() }
        f.controller.switchToSourceStream(source("Pending source").copy(ytId = "selected"))
        runCurrent()
        f.ui.value = f.ui.value.copy(isLoadingEpisodeStreams = true)

        f.controller.switchToSourceStream(source("Invalid replacement"))

        assertFalse(f.ui.value.isLoadingSourceStreams)
        assertTrue(f.ui.value.isLoadingEpisodeStreams)
        f.controller.switchToSourceStream(source("Another invalid replacement"))
        assertTrue(f.ui.value.isLoadingEpisodeStreams)
    }

    private data class Fixture(val controller: PlayerRuntimeController,
        val ui: MutableStateFlow<PlayerUiState>, val preparations: MutableList<String>)

    private fun TestScope.fixture(immediate: Boolean = false): Fixture {
        listOf("Streams", "Scrobble", "Lifecycle", "Initialization", "Metadata", "Torrent", "PlaybackEvents", "Observers")
            .forEach { mockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeController${it}Kt") }
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val sourceOwner = mockk<DebridSettingsDataStore> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileSelectionRevision } returns 1L
            every { activeCredentialRevision } returns 1L
        }
        every { controller.debridSettingsDataStore } returns sourceOwner
        every { controller.profileId } returns 1
        val ui = MutableStateFlow(PlayerUiState(currentVideoId = "fixture:1:1", currentSeason = 1,
            currentEpisode = 1, episodeStreamsForVideoId = "fixture:1:2", episodeStreamsSeason = 1,
            episodeStreamsEpisode = 2))
        val preparations = mutableListOf<String>()
        var resolution: Job? = null
        var resolutionOwner: StreamResolutionOwner? = null
        var url = "https://fixture.test/original.mp4"
        every { controller.scope } returns if (immediate)
            CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)) else backgroundScope
        every { controller._uiState } returns ui
        every { controller.debridResolveJob } answers { resolution }
        every { controller.debridResolveJob = any() } answers { resolution = firstArg() }
        every { controller.streamResolutionOwner } answers { resolutionOwner }
        every { controller.streamResolutionOwner = any() } answers { resolutionOwner = firstArg() }
        every { controller.currentStreamUrl } answers { url }
        every { controller.currentStreamUrl = any() } answers { url = firstArg() }
        every { controller.sourceStreamsScope } returns null
        every { controller.episodeStreamsScope } returns null
        every { controller._exoPlayer } returns null
        every { controller.contentId } returns null
        every { controller.currentVideoId } returns "fixture:1:1"
        every { controller.currentSeason } returns 1
        every { controller.currentEpisode } returns 1
        every { controller.currentHeaders } returns emptyMap()
        every { controller.releasePlayer(false, false) } answers {
            resolution?.cancel()
            resolution = null
            resolutionOwner = null
        }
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
        every { controller.preparePlaybackBeforeStart(any(), any(), any()) } answers { preparations += secondArg<String>() }
        every { controller.initializePlayer(any(), any(), any(), any(), any()) } answers { preparations += secondArg<String>() }
        return Fixture(controller, ui, preparations)
    }

    private fun source(name: String, url: String? = null) = Stream(name, null, null, url,
        null, null, null, null, null, "Synthetic sources", null)
}
