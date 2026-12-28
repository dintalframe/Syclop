package com.nuvio.tv.ui.screens.player

import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real view teardown guard and controller paths; native destroy is the mocked boundary. */
@OptIn(ExperimentalCoroutinesApi::class)
class MpvReleaseSettleTest {
    @Test fun `an attached uninitialized view cannot delay another controller`() = runTest {
        val f = fixture(initialized = false)

        f.controller.releaseMpvPlayer()

        assertEquals(0, f.nativeReleases)
        assertEquals(0L, f.history.remainingDelayMs())
        val incoming = PlayerStartupSettleState(f.history)
        val attempt = incoming.beginInitialization(cleanAtRequest = true)
        val builds = mutableListOf<Long>()
        launch { if (incoming.awaitBeforeExoBuild(attempt, cleanAtBuild = true) { true }) builds += testScheduler.currentTime }
        runCurrent()
        assertEquals(listOf(0L), builds)
    }

    @Test fun `genuine MPV release protects a new controller and a repeated release cannot reset the timer`() = runTest {
        val f = fixture(initialized = true)
        f.controller.releaseMpvPlayer()
        assertEquals(1, f.nativeReleases)
        assertEquals(120L, f.history.remainingDelayMs())
        advanceTimeBy(50L)

        f.controller.releaseMpvPlayer()

        assertEquals(1, f.nativeReleases)
        assertEquals(70L, f.history.remainingDelayMs())
        val incoming = PlayerStartupSettleState(f.history)
        val attempt = incoming.beginInitialization(cleanAtRequest = true)
        val builds = mutableListOf<Long>()
        launch { if (incoming.awaitBeforeExoBuild(attempt, cleanAtBuild = true) { true }) builds += testScheduler.currentTime }
        runCurrent()
        advanceTimeBy(69L)
        runCurrent()
        assertEquals(emptyList<Long>(), builds)
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf(120L), builds)
    }

    @Test fun `hard restart uses the genuine release history and repeated uninitialized restarts do not refresh it`() = runTest {
        val f = fixture(initialized = true)
        f.hardRestart = true

        assertTrue(f.controller.performPendingMpvHardRestartIfNeeded(f.view))

        assertFalse(f.hardRestart)
        assertEquals(1, f.nativeReleases)
        assertEquals(120L, f.history.remainingDelayMs())
        assertFalse(f.controller.performPendingMpvHardRestartIfNeeded(f.view))
        advanceTimeBy(50L)
        f.hardRestart = true
        assertTrue(f.controller.performPendingMpvHardRestartIfNeeded(f.view))
        assertEquals(1, f.nativeReleases)
        assertEquals(70L, f.history.remainingDelayMs())
    }

    @Test fun `a later initialized MPV instance records its own real release`() = runTest {
        val f = fixture(initialized = true)
        f.controller.releaseMpvPlayer()
        advanceTimeBy(50L)
        f.setInitialized(true) // A new native initialization; native construction is outside this test.
        f.hardRestart = true

        assertTrue(f.controller.performPendingMpvHardRestartIfNeeded(f.view))

        assertEquals(2, f.nativeReleases)
        assertEquals(120L, f.history.remainingDelayMs())
    }

    @Test fun `the public Unit release API retains its Java and Kotlin signatures and remains idempotent`() {
        val f = fixture(PlayerEngineReleaseHistory { 0L }, initialized = true)
        val release: () -> Unit = f.view::releasePlayer

        release()
        release()

        assertEquals(Void.TYPE, NuvioMpvSurfaceView::class.java.getMethod("releasePlayer").returnType)
        assertEquals(1, f.nativeReleases)
        assertFalse(f.view.releaseIfInitialized())
    }

    private class Fixture(val history: PlayerEngineReleaseHistory) {
        val controller = mockk<PlayerRuntimeController>(relaxed = true)
        val view = mockk<NuvioMpvSurfaceView>(relaxed = true)
        var nativeReleases = 0
        var hardRestart = false

        fun setInitialized(value: Boolean) {
            NuvioMpvSurfaceView::class.java.getDeclaredField("initialized").apply {
                isAccessible = true
                setBoolean(view, value)
            }
        }
    }

    private fun TestScope.fixture(initialized: Boolean): Fixture =
        fixture(PlayerEngineReleaseHistory { testScheduler.currentTime }, initialized)

    private fun fixture(history: PlayerEngineReleaseHistory, initialized: Boolean): Fixture {
        val f = Fixture(history)
        f.setInitialized(initialized)
        every { f.controller.mpvView } returns f.view
        every { f.controller.mpvEventRelay } returns null
        every { f.controller.playerStartupSettleState } returns PlayerStartupSettleState(history)
        every { f.controller.pendingMpvHardRestartOnNextAttach } answers { f.hardRestart }
        every { f.controller.pendingMpvHardRestartOnNextAttach = any() } answers { f.hardRestart = firstArg() }
        every { f.view.releasePlayer() } answers { callOriginal() }
        every { f.view.releaseIfInitialized() } answers { callOriginal() }
        every { f.view.destroy() } answers { f.nativeReleases++; Unit }
        return f
    }
}
