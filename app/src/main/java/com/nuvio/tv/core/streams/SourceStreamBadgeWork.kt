package com.nuvio.tv.core.streams

import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One observer for a worker's lifetime; cancellation and normal completion both release it. */
private suspend fun withSourceStreamBadgeRules(
    settings: Flow<StreamBadgeSettings>,
    block: suspend (currentRules: () -> StreamBadgeRules) -> Unit
) = coroutineScope {
    val current = MutableStateFlow<StreamBadgeRules?>(null)
    val observer = launch(start = CoroutineStart.UNDISPATCHED) {
        settings.collect { current.value = it.rules }
        if (current.value == null) current.value = StreamBadgeRules()
    }
    try {
        current.filterNotNull().first()
        block { checkNotNull(current.value) }
    } finally {
        observer.cancel()
    }
}

/** Opaque source identity plus the exact text consumed by the matcher; never logged or persisted. */
internal data class SourceStreamBadgeInput(val sourceKey: String, val candidates: List<String>) {
    override fun toString(): String = "SourceStreamBadgeInput([redacted])"
}

private fun Stream.sourceStreamBadgeInput(): SourceStreamBadgeInput =
    SourceStreamBadgeInput(stableKey(), StreamBadgeMatcher.badgeMatchCandidates(this))

/** Match independently of live provider facts. A provider label wins only on its own row. */
internal fun Stream.withoutSourceBadges(): Stream =
    if (badges.isEmpty()) this else copy(badges = emptyList())

/** Per-screen cache, bounded to the current results. One worker builds immutable snapshots. */
internal class SourceStreamBadgeWork {
    private class Snapshot(
        val rules: StreamBadgeRules? = null,
        val updates: SourceStreamBadgeUpdates = SourceStreamBadgeUpdates(emptyMap())
    )

    @Volatile private var snapshot = Snapshot()

    fun reset() {
        snapshot = Snapshot()
    }

    fun applyKnown(streams: List<Stream>): List<Stream> = snapshot.updates.apply(streams)

    /** Match in cancellable chunks on the worker, then publish one update for the batch. */
    suspend fun process(
        settings: Flow<StreamBadgeSettings>,
        presentation: StreamBadgePresentation,
        current: () -> Boolean,
        rows: () -> List<Stream>,
        publish: (SourceStreamBadgeUpdates) -> Unit
    ) {
        if (!current()) return
        withSourceStreamBadgeRules(settings) { currentRules ->
            passes@ while (current()) {
                val previous = snapshot
                val rules = currentRules()
                if (!presentation.hasActiveFilters(rules)) {
                    if (previous.rules != null) withContext(Dispatchers.Main.immediate) {
                        if (current() && snapshot === previous) reset()
                    }
                    break
                }
                val known = if (previous.rules == rules) previous.updates.matches else emptyMap()
                val matches = hashMapOf<SourceStreamBadgeInput, List<StreamBadge>>()
                val pending = linkedMapOf<SourceStreamBadgeInput, Stream>()
                for (row in rows()) {
                    val key = row.sourceStreamBadgeInput()
                    val cached = known[key]
                    if (cached == null) pending.putIfAbsent(key, row) else matches[key] = cached
                }
                if (pending.isEmpty() && matches.size == known.size) break
                for (chunk in pending.entries.chunked(16)) {
                    currentCoroutineContext().ensureActive()
                    if (!current()) return@withSourceStreamBadgeRules
                    if (currentRules() != rules) continue@passes
                    val group = AddonStreams("", null, chunk.map { it.value.withoutSourceBadges() })
                    val result = presentation.apply(listOf(group), rules).single().streams
                    chunk.forEachIndexed { index, entry -> matches[entry.key] = result[index].badges }
                }
                val updates = SourceStreamBadgeUpdates(matches)
                withContext(Dispatchers.Main.immediate) {
                    if (current() && snapshot === previous && currentRules() == rules) {
                        snapshot = Snapshot(rules, updates)
                        if (!updates.isEmpty && pending.isNotEmpty()) publish(updates)
                    }
                }
            }
        }
    }
}

/** Only matched badges cross the async boundary. Never restore a previous provider status. */
internal class SourceStreamBadgeUpdates(val matches: Map<SourceStreamBadgeInput, List<StreamBadge>>) {
    constructor(matchedRows: List<Stream>) : this(matchedRows.associate { it.sourceStreamBadgeInput() to it.badges })

    private val matchedKeys = matches.entries.filter { it.value.isNotEmpty() }.mapTo(hashSetOf()) { it.key.sourceKey }

    val isEmpty: Boolean get() = matchedKeys.isEmpty()

    fun apply(streams: List<Stream>): List<Stream> {
        if (isEmpty || streams.isEmpty()) return streams
        var changed = false
        val updated = streams.map { stream ->
            if (stream.stableKey() !in matchedKeys) return@map stream
            val extra = matches[stream.sourceStreamBadgeInput()] ?: return@map stream
            val added = if (stream.badges.isEmpty()) extra else {
                val keys = stream.badges.mapTo(hashSetOf()) { it.dedupeKey() }
                extra.filter { keys.add(it.dedupeKey()) }
            }
            if (added.isEmpty()) stream else {
                changed = true
                stream.copy(badges = if (stream.badges.isEmpty()) added else stream.badges + added)
            }
        }
        return if (changed) updated else streams
    }
}
