package com.nuvio.tv.ui.screens.player

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Native engine commands are recorded while real watchdog coroutines run with virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerWatchdogOwnershipTest {
    @After fun cleanup() { unmockkStatic(SystemClock::class) }

    @Test fun `current first frame watchdog starts its ready engine only once`() = runTest {
        val f = fixture(Player.STATE_READY)
        f.controller.maybeScheduleFirstFrameWatchdog()
        runCurrent()

        advanceTimeBy(24_000L)
        runCurrent()

        assertEquals(listOf("play"), f.commands)
    }

    @Test fun `outgoing first frame watchdog cannot start a replacement engine`() = runTest {
        val f = fixture(Player.STATE_READY)
        f.controller.maybeScheduleFirstFrameWatchdog()
        runCurrent()
        f.player = f.engine(Player.STATE_READY)

        advanceTimeBy(12_000L)
        runCurrent()

        assertTrue(f.commands.isEmpty())
    }

    @Test fun `a missing first frame after a forced start gets one codec recovery check`() = runTest {
        val f = fixture(Player.STATE_READY)
        val fallbacks = f.enableDvRecovery()
        f.controller.maybeScheduleFirstFrameWatchdog()
        runCurrent()
        advanceTimeBy(12_000L)
        runCurrent()
        assertEquals(listOf("play"), f.commands)
        assertTrue(fallbacks.isEmpty())
        advanceTimeBy(12_000L)
        runCurrent()
        assertEquals(setOf("https://fixture.invalid/clip"), fallbacks)
        assertEquals(listOf("play"), f.commands)
    }

    @Test fun `a manual pause vetoes a pending codec fallback even while playWhenReady is stale`() = runTest {
        val f = fixture(Player.STATE_READY)
        val fallbacks = f.enableDvRecovery(started = true)
        f.controller.maybeScheduleFirstFrameWatchdog()
        runCurrent()
        f.paused = true
        advanceTimeBy(25_000L)
        runCurrent()
        assertTrue(f.commands.isEmpty())
        assertTrue(fallbacks.isEmpty())
    }

    @Test fun `a new engine or a rendered frame cancels the follow up after a forced start`() = runTest {
        for (replace in listOf(true, false)) {
            val f = fixture(Player.STATE_READY)
            val fallbacks = f.enableDvRecovery()
            f.controller.maybeScheduleFirstFrameWatchdog()
            runCurrent()
            advanceTimeBy(12_000L)
            runCurrent()
            if (replace) f.player = f.engine(Player.STATE_READY)
            else every { f.controller.hasRenderedFirstFrame } returns true
            advanceTimeBy(12_000L)
            runCurrent()
            assertEquals(listOf("play"), f.commands)
            assertTrue(fallbacks.isEmpty())
        }
    }

    @Test fun `current rebuffer watchdog issues one forward recovery seek`() = runTest {
        val f = fixture(Player.STATE_BUFFERING, renderedFirstFrame = true)
        f.controller.maybeScheduleStallWatchdog()
        runCurrent()

        advanceTimeBy(30_000L)
        runCurrent()

        assertEquals(listOf("seek:3250"), f.commands)
    }

    @Test fun `outgoing rebuffer watchdog cannot seek a replacement engine`() = runTest {
        val f = fixture(Player.STATE_BUFFERING, renderedFirstFrame = true)
        f.controller.maybeScheduleStallWatchdog()
        runCurrent()
        f.player = f.engine(Player.STATE_BUFFERING)

        advanceTimeBy(15_000L)
        runCurrent()

        assertTrue(f.commands.isEmpty())
    }

    @Test fun `a manual pause cannot trigger a forward stall recovery seek`() {
        val decision = PlayerStallWatchdogPolicy.evaluate(
            PlayerStallWatchdogPolicy.Input(
                bufferedPositionMs = 3_000L,
                playheadMs = 1_000L,
                durationMs = 100_000L,
                stalledForMs = 15_000L,
                hasRenderedFirstFrame = true,
                userPausedManually = true,
            )
        )

        assertEquals(PlayerStallWatchdogPolicy.Decision.KeepWaiting, decision)
    }

    @Test fun `time spent paused does not consume the rebuffer recovery deadline`() = runTest {
        val f = fixture(Player.STATE_BUFFERING, renderedFirstFrame = true)
        f.controller.maybeScheduleStallWatchdog()
        runCurrent()
        advanceTimeBy(10_000L)
        runCurrent()
        f.paused = true

        advanceTimeBy(60_000L)
        runCurrent()
        assertTrue(f.commands.isEmpty())
        f.paused = false
        advanceTimeBy(14_000L)
        runCurrent()
        assertTrue(f.commands.isEmpty())
        advanceTimeBy(1_000L)
        runCurrent()

        assertEquals(listOf("seek:3250"), f.commands)
    }

    private class Fixture {
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val commands = mutableListOf<String>()
        var player: ExoPlayer = engine(Player.STATE_READY)
        var firstFrameJob: Job? = null
        var stallJob: Job? = null
        var paused = false

        fun enableDvRecovery(started: Boolean = false): Set<String> {
            val fallbacks = mutableSetOf<String>()
            var playing = started
            every { player.playWhenReady } answers { playing }
            every { player.playWhenReady = any() } answers { playing = firstArg() }
            every { controller.currentStreamUrl } returns "https://fixture.invalid/clip"
            every { controller.currentHeaders } returns emptyMap()
            every { controller.isManualDv81Mode2ActiveForCurrentPlayback } returns true
            every { controller.dv7Mode1ForcedStreamUrls } returns fallbacks
            every { controller._uiState } returns MutableStateFlow(PlayerUiState())
            every { controller.resumeRequestGate.isCurrent(any()) } returns false
            return fallbacks
        }

        fun engine(state: Int): ExoPlayer = mockk<ExoPlayer>(relaxed = true).also { engine ->
            every { engine.playbackState } returns state
            every { engine.playWhenReady } returns false
            every { engine.bufferedPosition } returns 3_000L
            every { engine.currentPosition } returns 1_000L
            every { engine.duration } returns 100_000L
            every { engine.play() } answers { commands += "play" }
            every { engine.seekTo(any()) } answers { commands += "seek:${firstArg<Long>()}" }
        }
    }

    private fun TestScope.fixture(state: Int, renderedFirstFrame: Boolean = false): Fixture {
        mockkStatic(SystemClock::class)
        every { SystemClock.elapsedRealtime() } answers { testScheduler.currentTime }
        val f = Fixture()
        f.player = f.engine(state)
        every { f.controller.scope } returns backgroundScope
        every { f.controller.debridSettingsDataStore } returns null
        every { f.controller._exoPlayer } answers { f.player }
        every { f.controller.hasRenderedFirstFrame } returns renderedFirstFrame
        every { f.controller.currentStreamHasVideoTrack } returns true
        every { f.controller.userPausedManually } answers { f.paused }
        every { f.controller.firstFrameWatchdogJob } answers { f.firstFrameJob }
        every { f.controller.firstFrameWatchdogJob = any() } answers { f.firstFrameJob = firstArg() }
        every { f.controller.stallWatchdogJob } answers { f.stallJob }
        every { f.controller.stallWatchdogJob = any() } answers { f.stallJob = firstArg() }
        return f
    }
}
