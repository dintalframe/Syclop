package com.nuvio.tv.core.streams

import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.StreamBadge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StreamBadgePresentation @Inject constructor(
    private val dataStore: StreamBadgeSettingsDataStore
) {
    private val badgeFilterCache = AtomicReference<Pair<StreamBadgeRules, List<CompiledStreamBadgeFilter>>?>()

    private val lastRulesFilters = AtomicReference<Pair<StreamBadgeRules, List<CompiledStreamBadgeFilter>>?>()

    suspend fun apply(groups: List<AddonStreams>): List<AddonStreams> {
        return withContext(Dispatchers.Default) {
            apply(groups, dataStore.settings.first().rules)
        }
    }

    suspend fun hasActiveFilters(): Boolean =
        withContext(Dispatchers.Default) {
            hasActiveFilters(dataStore.settings.first().rules)
        }

    internal fun hasActiveFilters(rules: StreamBadgeRules): Boolean = getBadgeFilters(rules).isNotEmpty()

    fun apply(groups: List<AddonStreams>, rules: StreamBadgeRules): List<AddonStreams> {
        val filters = getBadgeFilters(rules)
        if (filters.isEmpty()) return groups
        return groups.map { group ->
            group.copy(
                streams = group.streams.map { stream ->
                    val matchedBadges = StreamBadgeMatcher.matchedBadges(stream, filters)
                    if (matchedBadges.isEmpty()) {
                        stream
                    } else {
                        stream.copy(badges = mergeBadges(stream.badges, matchedBadges))
                    }
                }
            )
        }
    }

    private fun getBadgeFilters(rules: StreamBadgeRules): List<CompiledStreamBadgeFilter> {
        // The settings flow hands out one rules instance per change, so the same
        // instance arrives for every batch: skip normalizing and deep-comparing it.
        lastRulesFilters.get()?.let { (source, compiled) ->
            if (source === rules) return compiled
        }
        val normalized = rules.normalized()
        val cached = badgeFilterCache.get()
        if (cached?.first == normalized) {
            lastRulesFilters.set(rules to cached.second)
            return cached.second
        }
        val compiled = StreamBadgeMatcher.compile(normalized)
        badgeFilterCache.set(normalized to compiled)
        lastRulesFilters.set(rules to compiled)
        return compiled
    }

    private fun mergeBadges(
        existing: List<StreamBadge>,
        matched: List<StreamBadge>
    ): List<StreamBadge> {
        if (existing.isEmpty()) return matched

        val capacity = existing.size + matched.size
        val merged = LinkedHashMap<String, StreamBadge>(capacity)
        existing.forEach { badge ->
            val key = badge.dedupeKey()
            if (key !in merged) merged[key] = badge
        }
        matched.forEach { badge ->
            val key = badge.dedupeKey()
            if (key !in merged) merged[key] = badge
        }
        return merged.values.toList()
    }
}
