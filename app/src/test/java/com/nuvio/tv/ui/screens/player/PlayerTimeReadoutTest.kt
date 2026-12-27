package com.nuvio.tv.ui.screens.player

import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerTimeReadoutTest {
    @Test fun `VOD updates at second boundaries, duration changes and backwards seeks`() = runTest {
        val start = PlaybackTimelineState(currentPosition = 1_050L)
        val known = start.copy(duration = 90_500L)
        val tick = known.copy(currentPosition = 2_000L)
        val seek = tick.copy(currentPosition = 550L)
        val updates = listOf(
            start, start.copy(bufferedPosition = 5_000L), known,
            known.copy(currentPosition = 1_999L, duration = 90_999L), tick, seek
        )
        assertEquals(listOf(start, known, tick, seek),
            updates.asFlow().distinctUntilChanged(PlaybackTimelineState::sameTimeReadout).toList())
    }

    @Test fun `live clock ignores window motion and changes modes even at zero`() = runTest {
        val vod = PlaybackTimelineState()
        val live = vod.copy(isLive = true)
        val tick = live.copy(watchedDurationMs = 1_000L)
        val updates = listOf(live, live.copy(currentPosition = 9_000L, duration = 50_000L,
            bufferedPosition = 20_000L, watchedDurationMs = 999L), tick, vod, live)
        assertEquals(listOf(live, tick, vod, live),
            updates.asFlow().distinctUntilChanged(PlaybackTimelineState::sameTimeReadout).toList())
    }
}
