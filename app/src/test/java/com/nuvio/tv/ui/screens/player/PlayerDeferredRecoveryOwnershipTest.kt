package com.nuvio.tv.ui.screens.player

import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.domain.model.WatchProgress
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the real deferred recovery across its event-loop handoff. Native release/init are boundaries. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerDeferredRecoveryOwnershipTest {
    @After fun cleanup() {
        unmockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeControllerLifecycleKt")
        unmockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeControllerInitializationKt")
    }

    @Test fun `current deferred recovery rebuilds once at the requested resume point`() = runTest {
        val f = fixture()

        f.controller.scheduleDeferredPlayerReinitialize(42_000L)
        runCurrent()

        assertEquals(1, f.releases.size)
        assertEquals(listOf("https://owned.example.test/episode-a.mp4"), f.initializedUrls)
        assertEquals(42_000L, f.ui.value.pendingSeekPosition)
    }

    @Test fun `a replaced player cannot be released by an outgoing deferred recovery`() = runTest {
        val f = fixture()
        f.controller.scheduleDeferredPlayerReinitialize(42_000L)
        f.player = mockk(relaxed = true)
        f.url = "https://owned.example.test/episode-b.mp4"
        val currentState = PlayerUiState(pendingSeekPosition = 8_000L, title = "Episode B")
        f.ui.value = currentState

        runCurrent()

        assertTrue(f.releases.isEmpty())
        assertTrue(f.initializedUrls.isEmpty())
        assertEquals(currentState, f.ui.value)
    }

    @Test fun `start over invalidates deferred recovery even when the engine is retained`() = runTest {
        val f = fixture()
        f.controller.scheduleDeferredPlayerReinitialize(42_000L)
        f.resume.invalidate()
        val currentState = PlayerUiState(pendingSeekPosition = 0L)
        f.ui.value = currentState

        runCurrent()

        assertTrue(f.releases.isEmpty())
        assertTrue(f.initializedUrls.isEmpty())
        assertEquals(currentState, f.ui.value)
    }

    @Test fun `an invalidated retry cannot leave a loading overlay over the current video`() = runTest {
        val f = fixture()
        val playing = PlayerUiState(loadingOverlayEnabled = true, showLoadingOverlay = false)
        f.ui.value = playing
        f.controller.scheduleDeferredPlayerReinitialize(42_000L)
        f.resume.invalidate()
        runCurrent()
        assertEquals(playing, f.ui.value)
        assertTrue(f.releases.isEmpty())
    }

    @Test fun `retained URLs do not let a queued retry cross an account change`() = runTest {
        val f = fixture()
        var revision = 2L
        val store = mockk<DebridSettingsDataStore> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileSelectionRevision } returns 1L
            every { activeCredentialRevision } answers { revision }
        }
        every { f.controller.profileId } returns 1
        every { f.controller.debridSettingsDataStore } returns store
        f.controller.scheduleDeferredPlayerReinitialize(42_000L)
        revision++
        runCurrent()
        assertTrue(f.releases.isEmpty())
        assertTrue(f.initializedUrls.isEmpty())
    }

    @Test fun `a pause before deferred recovery hands off a paused replacement engine`() = runTest {
        val f = fixture()
        f.controller.scheduleDeferredPlayerReinitialize(42_000L)
        f.paused = true

        runCurrent()

        assertEquals(1, f.releases.size)
        assertEquals(listOf(true), f.initializedPaused)
        assertEquals(42_000L, f.ui.value.pendingSeekPosition)
    }

    @Test fun `a replacement cannot read the outgoing recovery seek before deferred work is discarded`() = runTest {
        val f = fixture()
        f.ui.value = f.ui.value.copy(pendingSeekPosition = 8_000L)
        f.controller.scheduleDeferredPlayerReinitialize(42_000L)
        f.player = mockk(relaxed = true)
        f.url = "https://owned.example.test/episode-b.mp4"
        val replacementResumePosition = f.ui.value.pendingSeekPosition

        runCurrent()

        assertEquals(8_000L, replacementResumePosition)
        assertEquals(8_000L, f.ui.value.pendingSeekPosition)
        assertTrue(f.releases.isEmpty())
    }

    @Test fun `a canceled fallback cannot erase resume progress before the replacement reads it`() = runTest {
        val f = fixture()
        val resumeProgress = WatchProgress("owned", "series", "Owned series", null, null, null,
            "owned:1:2", 1, 2, "Episode 2", 8_000L, 100_000L, 0L)
        f.resumeProgress = resumeProgress
        f.controller.retryCurrentStreamFromStartAfter416()
        f.player = mockk(relaxed = true)
        f.url = "https://owned.example.test/episode-b.mp4"
        val replacementResumeProgress = f.controller.pendingResumeProgress

        runCurrent()

        assertSame(resumeProgress, replacementResumeProgress)
        assertSame(resumeProgress, f.controller.pendingResumeProgress)
        assertTrue(f.releases.isEmpty())
    }

    @Test fun `current range fallback clears resume progress and rebuilds once from the start`() = runTest {
        val f = fixture()
        f.resumeProgress = WatchProgress("owned", "series", "Owned series", null, null, null,
            "owned:1:2", 1, 2, "Episode 2", 8_000L, 100_000L, 0L)
        f.ui.value = f.ui.value.copy(pendingSeekPosition = 8_000L)

        f.controller.retryCurrentStreamFromStartAfter416()
        runCurrent()

        assertEquals(1, f.releases.size)
        assertEquals(listOf("https://owned.example.test/episode-a.mp4"), f.initializedUrls)
        assertNull(f.controller.pendingResumeProgress)
        assertNull(f.ui.value.pendingSeekPosition)
    }

    private class Fixture {
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val ui = MutableStateFlow(PlayerUiState())
        val resume = PlayerResumeRequestGate()
        var player: ExoPlayer? = mockk(relaxed = true)
        var url = "https://owned.example.test/episode-a.mp4"
        var paused = false
        var resumeProgress: WatchProgress? = null
        val releases = mutableListOf<Unit>()
        val initializedUrls = mutableListOf<String>()
        val initializedPaused = mutableListOf<Boolean>()
    }

    private fun TestScope.fixture(): Fixture {
        mockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeControllerLifecycleKt")
        mockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeControllerInitializationKt")
        val f = Fixture()
        every { f.controller.scope } returns backgroundScope
        every { f.controller.debridSettingsDataStore } returns null
        every { f.controller._uiState } returns f.ui
        every { f.controller._exoPlayer } answers { f.player }
        every { f.controller.currentStreamUrl } answers { f.url }
        every { f.controller.currentHeaders } returns emptyMap()
        every { f.controller.resumeRequestGate } returns f.resume
        every { f.controller.userPausedManually } answers { f.paused }
        every { f.controller.pendingResumeProgress } answers { f.resumeProgress }
        every { f.controller.pendingResumeProgress = any() } answers { f.resumeProgress = firstArg() }
        every { f.controller.firstFrameWatchdogJob } returns null
        every { f.controller.stallWatchdogJob } returns null
        every { f.controller.releasePlayer(any(), any()) } answers { f.releases += Unit }
        every { f.controller.initializePlayer(any(), any(), any(), any(), any()) } answers {
            f.initializedUrls += arg<String>(1)
            f.initializedPaused += arg<Boolean>(5)
        }
        return f
    }
}
