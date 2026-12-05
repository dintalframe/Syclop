package com.nuvio.tv.core.player

import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.debrid.canonicalAvailabilityHash
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState

object StreamAutoPlaySelector {
    fun orderAddonStreams(
        streams: List<AddonStreams>,
        installedOrder: List<String>,
        preferredNames: Set<String> = emptySet()
    ): List<AddonStreams> {
        if (streams.isEmpty()) return streams
        if (preferredNames.isNotEmpty()) {
            val (preferred, rest) = streams.partition { it.addonName in preferredNames }
            return preferred + orderAddonStreams(rest, installedOrder)
        }

        val addonRankByName = HashMap<String, Int>(installedOrder.size)
        installedOrder.forEachIndexed { index, addonName ->
            if (addonName !in addonRankByName) {
                addonRankByName[addonName] = index
            }
        }

        val (directDebridEntries, remainingEntries) = streams.partition {
            it.streams.any { stream -> stream.isDirectDebrid() }
        }
        if (installedOrder.isEmpty()) return directDebridEntries + remainingEntries
        val (addonEntries, pluginEntries) = remainingEntries.partition { it.addonName in addonRankByName }
        val orderedAddons = addonEntries.sortedBy { addonRankByName.getValue(it.addonName) }
        return directDebridEntries + orderedAddons + pluginEntries
    }

    private fun isPlayable(stream: Stream): Boolean {
        // External URL streams (e.g. error pages, web links) are not playable.
        if (stream.isExternal()) return false
        if (stream.serverTarget != null) return true
        // Streams with a direct URL are always playable regardless of debrid cache status.
        if (stream.getStreamUrl() != null) return true
        when (stream.debridCacheStatus?.state) {
            StreamDebridCacheState.CHECKING,
            StreamDebridCacheState.NOT_CACHED,
            StreamDebridCacheState.UNKNOWN -> return false
            StreamDebridCacheState.CACHED,
            null -> Unit
        }
        return stream.isTorrent() ||
            stream.isDirectDebrid() ||
            // A YouTube id is resolved to a playable URL on the device when the stream is played.
            // Builds without in-app YouTube playback open the watch page instead, an external link.
            (AppFeaturePolicy.inAppTrailerPlaybackEnabled && stream.youTubeIdToResolve() != null)
    }



    fun selectAutoPlayStream(
        streams: List<Stream>,
        mode: StreamAutoPlayMode,
        regexPattern: String,
        source: StreamAutoPlaySource,
        installedAddonNames: Set<String>,
        selectedAddons: Set<String>,
        selectedPlugins: Set<String>,
        preferredBingeGroup: String? = null,
        preferBingeGroupInSelection: Boolean = false,
        bingeGroupOnly: Boolean = false
    ): Stream? = selectAutoPlayCandidates(streams, mode, regexPattern, source, installedAddonNames,
        selectedAddons, selectedPlugins, preferredBingeGroup, preferBingeGroupInSelection, bingeGroupOnly).firstOrNull()

    /** The same choices as repeated single selection, admitting preferences and aliases once. */
    fun selectAutoPlayCandidates(
        streams: List<Stream>,
        mode: StreamAutoPlayMode,
        regexPattern: String,
        source: StreamAutoPlaySource,
        installedAddonNames: Set<String>,
        selectedAddons: Set<String>,
        selectedPlugins: Set<String>,
        preferredBingeGroup: String? = null,
        preferBingeGroupInSelection: Boolean = false,
        bingeGroupOnly: Boolean = false
    ): Sequence<Stream> = sequence {
        if (streams.isEmpty()) return@sequence

        val effectiveSource = if (!AppFeaturePolicy.pluginsEnabled && source == StreamAutoPlaySource.ENABLED_PLUGINS_ONLY) {
            StreamAutoPlaySource.INSTALLED_ADDONS_ONLY
        } else {
            source
        }

        val candidateStreams = streams.filter { stream ->
            val isAddonStream = stream.addonName in installedAddonNames
            val inSource = when (effectiveSource) {
                StreamAutoPlaySource.ALL_SOURCES -> true
                StreamAutoPlaySource.INSTALLED_ADDONS_ONLY -> stream.serverTarget != null || isAddonStream
                StreamAutoPlaySource.ENABLED_PLUGINS_ONLY -> !isAddonStream
            }
            if (!inSource) return@filter false
            if (stream.serverTarget != null) {
                true
            } else if (isAddonStream) {
                selectedAddons.isEmpty() || stream.addonName in selectedAddons
            } else {
                selectedPlugins.isEmpty() || stream.addonName in selectedPlugins
            }
        }
        if (candidateStreams.isEmpty()) return@sequence

        // Binge group matching takes priority over mode and source filters — even in MANUAL mode,
        // a persisted binge group should auto-play without showing the picker.
        // Search ALL streams, not just candidateStreams, since binge group reuse should
        // not be limited by autoplay source/addon selection filters.
        val targetBingeGroup = preferredBingeGroup?.trim().orEmpty()
        val selectedIdentities = HashSet<String>()
        if (preferBingeGroupInSelection && targetBingeGroup.isNotEmpty()) {
            var remainingScopedIdentities: MutableSet<String>? = null
            for (stream in streams) {
                if (remainingScopedIdentities?.isEmpty() == true) break
                if (stream.behaviorHints?.bingeGroup != targetBingeGroup || !isPlayable(stream)) continue
                val identity = stream.automaticSourceIdentity()
                if (!selectedIdentities.add(identity)) continue
                yield(stream)
                // A single first-choice lookup never needs to build the remaining queue.
                val scoped = remainingScopedIdentities ?: candidateStreams
                    .mapTo(HashSet()) { it.automaticSourceIdentity() }
                    .also { remainingScopedIdentities = it }
                scoped.remove(identity)
            }
        }

        if (bingeGroupOnly || mode == StreamAutoPlayMode.MANUAL) return@sequence

        val matchesMode: (Stream) -> Boolean = when (mode) {
            StreamAutoPlayMode.MANUAL -> return@sequence
            StreamAutoPlayMode.FIRST_STREAM -> { _ -> true }
            StreamAutoPlayMode.REGEX_MATCH -> {
                val pattern = regexPattern.trim()
 
                // Try to compile the user regex
                val userRegex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
                if (userRegex == null) return@sequence

                // Auto-extract exclusion patterns from negative lookaheads
                val exclusionMatches = Regex("\\(\\?![^)]*?\\(([^)]+)\\)").findAll(pattern)

                val exclusionWords = exclusionMatches
                    .flatMap { match -> match.groupValues[1].split("|") }
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .toList()

                val excludeRegex = if (exclusionWords.isNotEmpty()) {
                    Regex("\\b(${exclusionWords.joinToString("|")})\\b", RegexOption.IGNORE_CASE)
                } else null

                val matches: (Stream) -> Boolean = { stream ->
                    val searchableText = buildString {
                        append(stream.addonName).append(' ')
                        append(stream.name.orEmpty()).append(' ')
                        append(stream.title.orEmpty()).append(' ')
                        append(stream.description.orEmpty()).append(' ')
                        append(stream.getStreamUrl().orEmpty())
                        if (stream.isTorrent()) append(' ').append(stream.infoHash.orEmpty())
                    }

                    userRegex.containsMatchIn(searchableText) &&
                        (excludeRegex == null || !excludeRegex.containsMatchIn(searchableText))
                }
                matches
            }
        }
        for (stream in candidateStreams) {
            if (!isPlayable(stream) || !matchesMode(stream)) continue
            if (selectedIdentities.add(stream.automaticSourceIdentity())) yield(stream)
        }
    }
}

internal fun Stream.automaticSourceIdentity(): String {
    val identity = canonicalAvailabilityHash(getEffectiveInfoHash())?.let { "hash:$it" }
        ?: getStreamUrl()?.let { "url:$it" }
        ?: stableKey(0)
    return nativeTurkishBroadcastEpisode?.let { "$identity:${it.cacheKey}" } ?: identity
}
