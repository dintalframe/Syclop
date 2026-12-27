package com.nuvio.tv.ui.screens.player

import androidx.media3.exoplayer.ExoPlayer
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests the dispatch decision shared by the runtime listener's seven mutating callbacks. */
class PlayerExoEventOwnershipTest {
    @Test fun `the current engine can deliver playback events`() {
        val f = Fixture()

        assertTrue(f.controller.shouldHandleExoPlayerEvent(f.outgoing))
    }

    @Test fun `an outgoing engine cannot deliver events after replacement`() {
        val f = Fixture()
        f.current = mockk(relaxed = true)

        assertFalse(f.controller.shouldHandleExoPlayerEvent(f.outgoing))
        assertTrue(f.controller.shouldHandleExoPlayerEvent(checkNotNull(f.current)))
    }

    @Test fun `events after releasing the current engine cannot rearm playback or recovery`() {
        val f = Fixture()
        f.current = null

        assertFalse(f.controller.shouldHandleExoPlayerEvent(f.outgoing))
    }

    @Test fun `teardown events cannot run recovery while the outgoing pointer is retained`() {
        val f = Fixture()
        f.releasing = true

        assertFalse(f.controller.shouldHandleExoPlayerEvent(f.outgoing))
    }

    @Test fun `background events remain available to save position and defer codec recovery`() {
        val f = Fixture()
        every { f.controller.isInBackground } returns true

        assertTrue(f.controller.shouldHandleExoPlayerEvent(f.outgoing))
    }

    private class Fixture {
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val outgoing = mockk<ExoPlayer>(relaxed = true)
        var current: ExoPlayer? = outgoing
        var releasing = false

        init {
            every { controller._exoPlayer } answers { current }
            every { controller.isReleasingPlayer } answers { releasing }
        }
    }
}
