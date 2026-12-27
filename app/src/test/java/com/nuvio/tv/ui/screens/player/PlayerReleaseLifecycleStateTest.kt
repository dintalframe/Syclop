package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.data.local.InternalPlayerEngine
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs real release with no native engine; outgoing persistence is recorded at its boundary. */
class PlayerReleaseLifecycleStateTest {
    @After fun cleanup() {
        unmockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeControllerPlaybackEventsKt")
    }

    @Test fun `release explicitly clears playing state without relying on an outgoing callback`() {
        val f = fixture()

        f.controller.releasePlayer(flushPlaybackState = false)

        assertFalse(f.ui.value.isPlaying)
        assertTrue(f.flushedPlayingStates.isEmpty())
    }

    @Test fun `release flushes the outgoing playing snapshot before clearing playing state`() {
        val f = fixture()

        f.controller.releasePlayer(flushPlaybackState = true, keepTorrentStream = true)

        assertEquals(listOf(true), f.flushedPlayingStates)
        assertFalse(f.ui.value.isPlaying)
    }

    @Test fun `release cancels both outgoing watchdog jobs`() {
        val f = fixture()

        f.controller.releasePlayer(flushPlaybackState = false)

        assertTrue(f.firstFrame.isCancelled)
        assertTrue(f.stall.isCancelled)
    }

    @Test fun `retry cannot consume its saved selections against tracks from the released player`() {
        val f = fixture()
        f.ui.value = f.ui.value.copy(
            audioTracks = listOf(TrackInfo(0, "Turkish", "tr", isSelected = true)),
            subtitleTracks = listOf(TrackInfo(0, "English", "en", isSelected = true)),
            selectedAudioTrackIndex = 0, selectedSubtitleTrackIndex = 0, isHdrVideo = true
        )
        f.controller.releasePlayer(flushPlaybackState = true, keepTorrentStream = true)

        assertTrue(f.ui.value.audioTracks.isEmpty())
        assertTrue(f.ui.value.subtitleTracks.isEmpty())
        assertEquals(-1, f.ui.value.selectedAudioTrackIndex)
        assertEquals(-1, f.ui.value.selectedSubtitleTrackIndex)
        assertFalse(f.ui.value.isHdrVideo)
    }

    private class Fixture {
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val ui = MutableStateFlow(PlayerUiState(isPlaying = true))
        val firstFrame = Job()
        val stall = Job()
        val flushedPlayingStates = mutableListOf<Boolean>()
    }

    private fun fixture(): Fixture {
        mockkStatic("com.nuvio.tv.ui.screens.player.PlayerRuntimeControllerPlaybackEventsKt")
        val f = Fixture()
        every { f.controller._uiState } returns f.ui
        every { f.controller._exoPlayer } returns null
        every { f.controller.mpvView } returns null
        every { f.controller.mpvEventRelay } returns null
        every { f.controller.currentMediaSession } returns null
        every { f.controller.exoSubtitleViewRef } returns null
        every { f.controller.currentScrobbleItem } returns null
        every { f.controller.currentInternalPlayerEngine } returns InternalPlayerEngine.EXOPLAYER
        every { f.controller.afrPreflightGate } returns AfrPreflightGate()
        every { f.controller.firstFrameWatchdogJob } returns f.firstFrame
        every { f.controller.stallWatchdogJob } returns f.stall
        every { f.controller.flushPlaybackSnapshotForSwitchOrExit() } answers {
            f.flushedPlayingStates += f.ui.value.isPlaying
        }
        return f
    }
}
