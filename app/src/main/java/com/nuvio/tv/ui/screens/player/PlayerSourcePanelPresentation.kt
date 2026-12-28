package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.debrid.EpisodeSourcePolicy
import com.nuvio.tv.core.debrid.isFreshNativeAvailability
import com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamAvailabilityScope
import com.nuvio.tv.domain.model.StreamDebridCacheStatus

/** Display-only projection; never rewrites streams used by native resolution or bookkeeping. */
internal class PlayerSourcePanelPresentation(
    private val prepareNativeGrant: (String) -> (() -> Boolean) = { ConnectedServicePlaybackGrants.registry.preparePermitCheck(it) },
    private val clock: () -> Long = System::currentTimeMillis,
    private val rankAll: (List<Stream>, DebridSettings) -> List<Stream>
) {
    private val currentSources = Ranking()
    private val episodeSources = Ranking()

    fun apply(state: PlayerUiState, settings: DebridSettings,
        scope: StreamAvailabilityScope? = null, metadata: PlayerSourceMetadataSnapshot? = null,
        sourceRequestKey: String? = null,
        isCurrent: () -> Boolean): PlayerUiState {
        if (!isCurrent()) return clear(state)
        val sourceOwned = sourceRequestKey == null || sourceRequestKey == state.sourceStreamsRequestKey
        if (!sourceOwned) currentSources.clear()
        val currentMetadata = metadata?.takeIf { snapshot ->
            val request = snapshot.request
            sourceOwned && request != null && scope != null && request.streams == state.sourceAllStreams &&
                request.profileId == scope.profileId && request.selectionRevision == scope.selectionRevision &&
                request.credentialRevision == scope.credentialRevision &&
                (if (sourceRequestKey != null) request.sourceRequestKey == sourceRequestKey
                else request.context.mediaType == state.contentType && request.context.nativeVideoId == state.currentVideoId &&
                    request.context.season == state.currentSeason && request.context.episode == state.currentEpisode)
        }
        val sources = if (sourceOwned) currentSources.apply(state.sourceAllStreams, settings,
            Target(state.contentType, state.currentVideoId, state.currentSeason, state.currentEpisode, scope, sourceRequestKey),
            state.showSourcesPanel, currentMetadata) else emptyList()
        val episodes = episodeSources.apply(state.episodeAllStreams, settings,
            Target(state.contentType, state.episodeStreamsForVideoId, state.episodeStreamsSeason, state.episodeStreamsEpisode, scope),
            state.showEpisodesPanel && state.showEpisodeStreams)
        if (!isCurrent()) return clear(state)
        val filteredSources = sources.filterForAddon(state.sourceSelectedAddonFilter)
        // The controller owns page expansion. Rank the complete list first, then preserve its
        // requested page size so hidden raw entries cannot consume the visible first page.
        val sourcePage = filteredSources.take(state.sourceFilteredStreams.size)
        val sourceNames = sources.mapTo(mutableSetOf()) { it.addonName }
        val episodeNames = episodes.mapTo(mutableSetOf()) { it.addonName }
        return state.copy(
            sourceAllStreams = sources,
            sourceFilteredStreams = sourcePage,
            sourceAvailableAddons = (state.sourceAvailableAddons + sourceNames).distinct().filter { it in sourceNames },
            sourceChips = if (sourceOwned) state.sourceChips else emptyList(),
            sourceSearchDiagnostics = if (sourceOwned) state.sourceSearchDiagnostics else emptyList(),
            sourceHiddenByPreferencesCount = if (sourceOwned) state.sourceHiddenByPreferencesCount else 0,
            sourceIsRetryingFailedProviders = sourceOwned && state.sourceIsRetryingFailedProviders,
            sourceSearchSettled = sourceOwned && state.sourceSearchSettled,
            sourceRetrySessionUnavailable = sourceOwned && state.sourceRetrySessionUnavailable,
            episodeAllStreams = episodes,
            episodeFilteredStreams = episodes.filterForAddon(state.episodeSelectedAddonFilter),
            episodeAvailableAddons = (state.episodeAvailableAddons + episodeNames).distinct().filter { it in episodeNames }
        )
    }

    private data class Target(val type: String?, val videoId: String?, val season: Int?,
        val episode: Int?, val scope: StreamAvailabilityScope?, val requestKey: String? = null)

    private data class Inputs(val streams: List<Stream>, val settings: DebridSettings,
        val metadata: PlayerSourceMetadataSnapshot?)

    private inner class Ranking {
        private var target: Target? = null
        private var inputs: Inputs? = null
        private var rows: List<Stream> = emptyList()
        private var grantChecks: List<() -> Boolean> = emptyList()
        private var observations: List<StreamDebridCacheStatus> = emptyList()
        private var grants: List<Boolean> = emptyList()
        private var availability: List<Boolean> = emptyList()

        fun clear() {
            target = null
            inputs = null
            rows = emptyList()
            grantChecks = emptyList()
            observations = emptyList()
            grants = emptyList()
            availability = emptyList()
        }

        fun apply(streams: List<Stream>, settings: DebridSettings, requestedTarget: Target,
            visible: Boolean, metadata: PlayerSourceMetadataSnapshot? = null): List<Stream> {
            if (target != requestedTarget) {
                clear()
                target = requestedTarget
            }
            // Retained rows are hidden; validate changed data and expiring facts on reopening.
            if (!visible) return rows
            val requestedInputs = Inputs(streams, settings, metadata)
            val sameInputs = inputs == requestedInputs
            if (!sameInputs) {
                grantChecks = streams.mapNotNull { it.getStreamUrl() }.distinct().map(prepareNativeGrant)
                observations = streams.flatMap { it.nativeDebridAvailability }
            }
            val now = clock()
            if (sameInputs && grantChecks.indices.all { grants[it] == grantChecks[it]() } &&
                observations.indices.all { index ->
                    val observation = observations[index]
                    availability[index] == (observation.nativeScope == requestedTarget.scope && observation.isFreshNativeAvailability(now))
                }) return rows
            inputs = requestedInputs
            grants = grantChecks.map { it() }
            availability = observations.map { it.nativeScope == requestedTarget.scope && it.isFreshNativeAvailability(now) }
            val displayed = metadata?.request?.let { PlayerSourcePanelMetadata.displayStreams(it, metadata) } ?: streams
            val candidates = EpisodeSourcePolicy.filter(displayed,
                EpisodeSourcePolicy.isEpisodeRequest(requestedTarget.type, requestedTarget.episode))
            rows = if (candidates.isEmpty()) emptyList() else rankAll(candidates, settings)
            return rows
        }
    }

    private fun clear(state: PlayerUiState): PlayerUiState {
        currentSources.clear()
        episodeSources.clear()
        return withoutSources(state)
    }

    fun withoutCurrentSources(state: PlayerUiState): PlayerUiState {
        currentSources.clear()
        return state.copy(sourceAllStreams = emptyList(), sourceFilteredStreams = emptyList(),
            sourceAvailableAddons = emptyList(), sourceChips = emptyList(),
            sourceSearchDiagnostics = emptyList(), sourceHiddenByPreferencesCount = 0,
            sourceIsRetryingFailedProviders = false, sourceRetrySessionUnavailable = false, sourceSearchSettled = false)
    }

    private fun List<Stream>.filterForAddon(addon: String?): List<Stream> =
        if (addon == null) this else filter { it.addonName == addon }

    companion object {
        fun withoutSources(state: PlayerUiState): PlayerUiState = state.copy(
            sourceAllStreams = emptyList(), sourceFilteredStreams = emptyList(),
            sourceAvailableAddons = emptyList(), sourceChips = emptyList(),
            episodeAllStreams = emptyList(), episodeFilteredStreams = emptyList(),
            episodeAvailableAddons = emptyList(), episodeSourceChips = emptyList(),
            sourceSearchDiagnostics = emptyList(), sourceHiddenByPreferencesCount = 0,
            sourceIsRetryingFailedProviders = false, sourceRetrySessionUnavailable = false, sourceSearchSettled = false,
            episodeSearchDiagnostics = emptyList(), episodeHiddenByPreferencesCount = 0,
            episodeIsRetryingFailedProviders = false, episodeRetrySessionUnavailable = false, episodeSearchSettled = false
        )
    }
}
