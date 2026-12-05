package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.debrid.DirectDebridFailure
import com.nuvio.tv.core.debrid.DirectDebridFailureReason
import com.nuvio.tv.core.debrid.DirectDebridResolveResult
import com.nuvio.tv.core.debrid.canTryAnotherSource
import com.nuvio.tv.core.player.automaticSourceIdentity
import com.nuvio.tv.domain.model.Stream
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.coroutines.coroutineContext

internal data class AutomaticStreamAttempt<T>(val playback: T? = null,
    val failure: DirectDebridResolveResult? = null)

internal const val SOURCE_RESOLUTION_TIMEOUT_MS = 30_000L

/** One bounded selection: aliases of the same source and episode proof are attempted once. */
internal suspend fun <T> resolveAutomaticStreamFallback(
    initial: Stream,
    ranked: List<Stream>,
    eligible: (Stream) -> Boolean,
    selectCandidates: (List<Stream>) -> Sequence<Stream>,
    isCurrent: () -> Boolean,
    budgetMillis: Long = SOURCE_RESOLUTION_TIMEOUT_MS,
    onAttempt: (Int, Int) -> Unit = { _, _ -> },
    resolve: suspend (Stream) -> AutomaticStreamAttempt<T>
): AutomaticStreamAttempt<T> {
    coroutineContext.ensureActive()
    if (!isCurrent() || !eligible(initial)) return AutomaticStreamAttempt()
    val initialIdentity = initial.automaticSourceIdentity()
    val remaining = ranked.filter { eligible(it) && it.automaticSourceIdentity() != initialIdentity }
    yield()
    if (!isCurrent()) return AutomaticStreamAttempt()
    val available = remaining.toHashSet()
    val selectedIdentities = hashSetOf(initialIdentity)
    val candidates = mutableListOf(initial)
    for (candidate in selectCandidates(remaining)) {
        coroutineContext.ensureActive()
        if (!isCurrent()) return AutomaticStreamAttempt()
        if (candidate !in available) break
        if (selectedIdentities.add(candidate.automaticSourceIdentity())) candidates += candidate
    }
    var last = AutomaticStreamAttempt<T>()
    for ((index, selected) in candidates.withIndex()) {
        coroutineContext.ensureActive()
        if (!isCurrent()) return AutomaticStreamAttempt()
        onAttempt(index + 1, candidates.size)
        last = withTimeoutOrNull(budgetMillis.coerceAtLeast(1L)) { resolve(selected) }
            ?: AutomaticStreamAttempt(failure = DirectDebridResolveResult.Failure(
                DirectDebridFailure(DirectDebridFailureReason.TIMED_OUT)))
        coroutineContext.ensureActive()
        if (!isCurrent()) return AutomaticStreamAttempt()
        if (last.playback != null || !last.failure.canTryAnotherSource()) return last
    }
    return last
}
