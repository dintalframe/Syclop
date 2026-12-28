package com.nuvio.tv.ui.screens.player

import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The production pre-build barrier and real release paths; codec construction is the boundary. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerExoStartupSettleTest {
    @After fun cleanup() {
        unmockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeControllerLifecycleKt")
    }

    @Test fun `an untouched first Exo start reaches construction without the rebuild timer`() = runTest {
        val f = fixture()
        val attempt = f.controller.beginPlayerInitializationAttempt()
        val builds = mutableListOf<Long>()
        launch { if (f.controller.prepareExoPlayerBuild(attempt) { true }) builds += testScheduler.currentTime }

        runCurrent()

        assertEquals(listOf(0L), builds)
    }

    @Test fun `a canceled coroutine cannot construct through the zero wait fast path`() = runTest {
        val f = fixture()
        val attempt = f.controller.beginPlayerInitializationAttempt()
        val canceledOwner = Job().apply { cancel() }
        var entered = false
        var constructed = false
        val request = CoroutineScope(backgroundScope.coroutineContext + canceledOwner).launch(start = CoroutineStart.UNDISPATCHED) {
            entered = true
            if (f.controller.prepareExoPlayerBuild(attempt) { true }) constructed = true
        }

        runCurrent()

        assertTrue(entered)
        assertTrue(request.isCancelled)
        assertFalse(constructed)
    }

    @Test fun `the clean first start still checks initialization ownership before construction`() = runTest {
        val f = fixture()
        val attempt = f.controller.beginPlayerInitializationAttempt()
        var accepted: Boolean? = null
        launch { accepted = f.controller.prepareExoPlayerBuild(attempt) { false } }

        runCurrent()

        assertEquals(false, accepted)
    }

    @Test fun `a released and nulled Exo still requires the full rebuild interval after a quiet period`() = runTest {
        val f = fixture()
        f.controller.beginPlayerInitializationAttempt()
        f.exo = mockk(relaxed = true)
        f.controller.releaseExoEngine()
        assertNull(f.exo)
        advanceTimeBy(1_000L)
        val attempt = f.controller.beginPlayerInitializationAttempt()
        val builds = mutableListOf<Long>()
        launch { if (f.controller.prepareExoPlayerBuild(attempt) { true }) builds += testScheduler.currentTime }
        runCurrent()
        advanceTimeBy(119L)
        runCurrent()
        assertEquals(emptyList<Long>(), builds)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(1_120L), builds)
    }

    @Test fun `a first request with an existing Exo disposes it and keeps the full safety interval`() = runTest {
        val f = fixture()
        f.exo = mockk(relaxed = true)
        val attempt = f.controller.beginPlayerInitializationAttempt()
        val builds = mutableListOf<Long>()
        launch { if (f.controller.prepareExoPlayerBuild(attempt) { true }) builds += testScheduler.currentTime }
        runCurrent()
        assertNull(f.exo)
        advanceTimeBy(119L)
        runCurrent()
        assertEquals(emptyList<Long>(), builds)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(120L), builds)
    }

    @Test fun `prior MPV state cannot become a clean first Exo start when its references are cleared`() = runTest {
        val f = fixture()
        f.engine = InternalPlayerEngine.MVP_PLAYER
        f.mpv = mockk(relaxed = true)
        f.mpvPrepared = true
        val attempt = f.controller.beginPlayerInitializationAttempt()
        f.controller.releaseMpvPlayer()
        f.mpv = null
        f.mpvPrepared = false
        f.engine = InternalPlayerEngine.EXOPLAYER
        advanceTimeBy(1_000L)
        val builds = mutableListOf<Long>()
        launch { if (f.controller.prepareExoPlayerBuild(attempt) { true }) builds += testScheduler.currentTime }
        runCurrent()
        advanceTimeBy(119L)
        runCurrent()
        assertEquals(emptyList<Long>(), builds)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(1_120L), builds)
    }

    @Test fun `release before engine creation and a canceled attempt cannot restore first start eligibility`() = runTest {
        val f = fixture()
        f.controller.beginPlayerInitializationAttempt()
        f.controller.releasePlayer(flushPlaybackState = false)
        val resumed = f.controller.beginPlayerInitializationAttempt()
        val builds = mutableListOf<Long>()
        launch { if (f.controller.prepareExoPlayerBuild(resumed) { true }) builds += testScheduler.currentTime }
        runCurrent()
        advanceTimeBy(119L)
        runCurrent()
        assertEquals(emptyList<Long>(), builds)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(120L), builds)
    }

    @Test fun `a stale request cannot dispose a newer player or extend release history`() = runTest {
        val releases = history()
        val f = fixture(releases)
        val outgoing = f.controller.beginPlayerInitializationAttempt()
        f.controller.beginPlayerInitializationAttempt()
        val replacement = mockk<ExoPlayer>(relaxed = true)
        f.exo = replacement

        assertFalse(f.controller.prepareExoPlayerBuild(outgoing) { false })

        assertSame(replacement, f.exo)
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(0L, releases.remainingDelayMs())
    }

    @Test fun `a competing start revokes the first request fast path and preserves the current request check`() = runTest {
        val f = fixture()
        val outgoing = f.controller.beginPlayerInitializationAttempt()
        val current = f.controller.beginPlayerInitializationAttempt()
        val builds = mutableListOf<Long>()
        var outgoingAccepted: Boolean? = null
        launch { outgoingAccepted = f.controller.prepareExoPlayerBuild(outgoing) { false } }
        launch { if (f.controller.prepareExoPlayerBuild(current) { true }) builds += testScheduler.currentTime }
        runCurrent()
        assertEquals(false, outgoingAccepted)
        advanceTimeBy(119L)
        runCurrent()
        assertEquals(emptyList<Long>(), builds)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(false, outgoingAccepted)
        assertEquals(listOf(120L), builds)
    }

    @Test fun `a new controller waits only the outstanding interval after another controller releases its engine`() = runTest {
        val releases = history()
        val outgoing = fixture(releases)
        outgoing.exo = mockk(relaxed = true)
        outgoing.controller.releaseExoEngine()
        advanceTimeBy(50L)
        val incoming = fixture(releases)
        val attempt = incoming.controller.beginPlayerInitializationAttempt()
        val builds = mutableListOf<Long>()
        launch { if (incoming.controller.prepareExoPlayerBuild(attempt) { true }) builds += testScheduler.currentTime }
        runCurrent()
        advanceTimeBy(69L)
        runCurrent()
        assertEquals(emptyList<Long>(), builds)

        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(120L), builds)
    }

    @Test fun `a new controller has no artificial timer once the prior engine release has settled`() = runTest {
        val releases = history()
        val outgoing = fixture(releases)
        outgoing.exo = mockk(relaxed = true)
        outgoing.controller.releaseExoEngine()
        advanceTimeBy(120L)
        val incoming = fixture(releases)
        val attempt = incoming.controller.beginPlayerInitializationAttempt()
        val builds = mutableListOf<Long>()
        launch { if (incoming.controller.prepareExoPlayerBuild(attempt) { true }) builds += testScheduler.currentTime }

        runCurrent()

        assertEquals(listOf(120L), builds)
    }

    @Test fun `another real release during the wait extends protection and invalidation still prevents construction`() = runTest {
        val releases = history()
        val outgoing = fixture(releases)
        outgoing.exo = mockk(relaxed = true)
        outgoing.controller.releaseExoEngine()
        advanceTimeBy(50L)
        val incoming = fixture(releases)
        val attempt = incoming.controller.beginPlayerInitializationAttempt()
        var current = true
        var accepted: Boolean? = null
        launch { accepted = incoming.controller.prepareExoPlayerBuild(attempt) { current } }
        runCurrent()
        advanceTimeBy(30L)
        outgoing.exo = mockk(relaxed = true)
        outgoing.controller.releaseExoEngine()
        advanceTimeBy(119L)
        runCurrent()
        assertNull(accepted)
        current = false

        advanceTimeBy(1L)
        runCurrent()

        assertFalse(requireNotNull(accepted))
    }

    private class Fixture(val controller: PlayerRuntimeController) {
        var exo: ExoPlayer? = null
        var mpv: NuvioMpvSurfaceView? = null
        var mpvPrepared = false
        var engine = InternalPlayerEngine.EXOPLAYER
    }

    private fun TestScope.history() = PlayerEngineReleaseHistory { testScheduler.currentTime }

    private fun TestScope.fixture(releases: PlayerEngineReleaseHistory = history()): Fixture {
        mockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeControllerLifecycleKt")
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val f = Fixture(controller)
        every { controller.playerStartupSettleState } returns PlayerStartupSettleState(releases)
        every { controller._uiState } returns MutableStateFlow(PlayerUiState())
        every { controller._exoPlayer } answers { f.exo }
        every { controller._exoPlayer = any() } answers { f.exo = firstArg() }
        every { controller.mpvView } answers { f.mpv }
        every { controller.mpvMediaLoadPrepared } answers { f.mpvPrepared }
        every { controller.mpvInitializationInProgress } returns false
        every { controller.currentInternalPlayerEngine } answers { f.engine }
        every { controller.currentMediaSession } returns null
        every { controller.isReleasingPlayer } returns false
        every { controller.mpvEventRelay } returns null
        every { controller.exoSubtitleViewRef } returns null
        every { controller.currentScrobbleItem } returns null
        every { controller.afrPreflightGate } returns AfrPreflightGate()
        every { controller.firstFrameWatchdogJob } returns null
        every { controller.stallWatchdogJob } returns null
        every { controller.notifyAudioSessionUpdate(any()) } just Runs
        return f
    }
}
