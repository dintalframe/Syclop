package com.nuvio.tv.ui.screens.player

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicLong

internal const val PLAYER_ENGINE_SETTLE_MS = 120L

/** Process-wide native release history; tests inject an isolated history and monotonic clock. */
internal class PlayerEngineReleaseHistory(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private val releasedAtMs = AtomicLong(Long.MIN_VALUE)

    fun nowMs(): Long = clockMs()

    fun recordRelease() {
        val now = nowMs()
        releasedAtMs.updateAndGet { previous -> maxOf(previous, now) }
    }

    fun remainingDelayMs(): Long {
        val released = releasedAtMs.get()
        if (released == Long.MIN_VALUE) return 0L
        return (PLAYER_ENGINE_SETTLE_MS - (nowMs() - released).coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    companion object {
        val process = PlayerEngineReleaseHistory()
    }
}

internal data class PlayerInitializationAttempt(val revision: Long, val cleanAtRequest: Boolean)

/** Lifetime state is never reset when an engine reference or per-stream diagnostics are cleared. */
internal class PlayerStartupSettleState(private val releases: PlayerEngineReleaseHistory = PlayerEngineReleaseHistory.process) {
    private val revision = AtomicLong()

    fun beginInitialization(cleanAtRequest: Boolean): PlayerInitializationAttempt =
        PlayerInitializationAttempt(revision.incrementAndGet(), cleanAtRequest)

    fun onPlayerReleased() {
        revision.incrementAndGet()
    }

    fun onEngineReleased() {
        onPlayerReleased()
        releases.recordRelease()
    }

    suspend fun awaitBeforeExoBuild(
        attempt: PlayerInitializationAttempt,
        cleanAtBuild: Boolean,
        initializationIsCurrent: () -> Boolean
    ): Boolean {
        val started = releases.nowMs()
        while (true) {
            // A zero wait must retain delay's cancellation boundary before construction.
            currentCoroutineContext().ensureActive()
            val cleanFirstStart = attempt.revision == 1L && revision.get() == attempt.revision &&
                attempt.cleanAtRequest && cleanAtBuild
            val requiredInterval = if (cleanFirstStart) 0L else PLAYER_ENGINE_SETTLE_MS
            val remaining = maxOf(
                (requiredInterval - (releases.nowMs() - started).coerceAtLeast(0L)).coerceAtLeast(0L),
                releases.remainingDelayMs()
            )
            if (remaining == 0L) return initializationIsCurrent()
            delay(remaining)
            if (!initializationIsCurrent()) return false
        }
    }
}
