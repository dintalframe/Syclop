package com.nuvio.tv.ui.screens.player

import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.nuvio.tv.core.anime.NativeAnimeEpisodeMappings
import com.nuvio.tv.core.debrid.DirectDebridFailure
import com.nuvio.tv.core.debrid.DirectDebridPlayableResult
import com.nuvio.tv.core.debrid.DirectDebridResolveResult
import com.nuvio.tv.core.debrid.recoveryFailure
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.core.player.automaticSourceIdentity
import com.nuvio.tv.core.player.hasPinnedHosterContract
import com.nuvio.tv.core.streams.ServicePlaybackOrigin
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.data.local.toTrackPreference
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.screens.stream.AutomaticStreamAttempt
import com.nuvio.tv.ui.screens.stream.resolveAutomaticStreamFallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Hard ceiling for next-episode stream search to prevent hanging forever. */
private const val NEXT_EPISODE_HARD_TIMEOUT_MS = 120_000L
private const val CLOUD_LIBRARY_AUTO_NEXT_TIMEOUT_MS = 65_000L

/**
 * Schedules incremental badge matching for source streams in the background.
 * Only processes addon groups not yet badged, emits UI update every 5 streams.
 */
internal fun PlayerRuntimeController.scheduleSourceBadgeApplication() {
    val state = _uiState.value
    val requestKey = state.sourceStreamsRequestKey
    val newAddons = state.sourceAvailableAddons.filter { it !in sourceBadgedAddonNames }
    if (newAddons.isEmpty()) return

    sourceBadgeJob = scope.launch(kotlinx.coroutines.Dispatchers.Default) {
        val allNewStreams = newAddons.flatMap { addonName ->
            state.sourceAllStreams.filter { it.addonName == addonName }
        }
        if (_uiState.value.sourceStreamsRequestKey != requestKey) return@launch
        if (allNewStreams.isEmpty() || !streamBadgePresentation.hasActiveFilters()) {
            currentCoroutineContext().ensureActive()
            if (_uiState.value.sourceStreamsRequestKey != requestKey) return@launch
            sourceBadgedAddonNames = sourceBadgedAddonNames + newAddons.toSet()
            return@launch
        }
        val chunks = allNewStreams.chunked(5)
        for (chunk in chunks) {
            val chunkGroup = com.nuvio.tv.domain.model.AddonStreams(addonName = "", addonLogo = null, streams = chunk)
            val badgedChunk = streamBadgePresentation.apply(listOf(chunkGroup))
                .firstOrNull()?.streams ?: chunk
            currentCoroutineContext().ensureActive()
            val badgedByKey = badgedChunk.associateBy { it.sourceBadgeMergeKey() }
            _uiState.update { current ->
                if (!isActive || current.sourceStreamsRequestKey != requestKey) return@update current
                val updatedAll = current.sourceAllStreams.map { s ->
                    badgedByKey[s.sourceBadgeMergeKey()] ?: s
                }
                val selectedAddon = current.sourceSelectedAddonFilter
                val fullFiltered = updatedAll.filterByAddon(selectedAddon)
                sourceFilterFullList = fullFiltered
                val pageEnd = current.sourceFilteredStreams.size.coerceAtMost(fullFiltered.size)
                    .coerceAtLeast(SOURCE_FILTER_PAGE_SIZE.coerceAtMost(fullFiltered.size))
                current.copy(
                    sourceAllStreams = updatedAll,
                    sourceFilteredStreams = if (pageEnd >= fullFiltered.size) fullFiltered
                        else fullFiltered.subList(0, pageEnd)
                )
            }
            if (_uiState.value.sourceStreamsRequestKey != requestKey) return@launch
            val coveredAddons = chunk.map { it.addonName }.toSet()
            sourceBadgedAddonNames = sourceBadgedAddonNames + coveredAddons
        }
    }
}

/**
 * Schedules badge matching for episode streams in the background.
 */
internal fun PlayerRuntimeController.scheduleEpisodeBadgeApplication() {
    episodeBadgeJob?.cancel()
    episodeBadgeJob = scope.launch(kotlinx.coroutines.Dispatchers.Default) {
        val streams = _uiState.value.episodeAllStreams
        if (streams.isEmpty()) return@launch
        val group = com.nuvio.tv.domain.model.AddonStreams(addonName = "", addonLogo = null, streams = streams)
        val badged = streamBadgePresentation.apply(listOf(group))
        val badgedStreams = badged.flatMap { it.streams }
        if (badgedStreams == streams) return@launch
        _uiState.update { current ->
            val selectedAddon = current.episodeSelectedAddonFilter
            current.copy(
                episodeAllStreams = badgedStreams,
                episodeFilteredStreams = if (selectedAddon == null) badgedStreams else badgedStreams.filter { it.addonName == selectedAddon }
            )
        }
    }
}

private fun Stream.sourceBadgeMergeKey(): Pair<String, String?> {
    infoHash?.lowercase()?.let { return "$addonName|$it:${fileIdx ?: ""}" to nativeSourceProofKey }
    val playableUrl = url ?: clientResolve?.let { resolve ->
        resolve.stream?.raw?.filename ?: resolve.infoHash
    }
    if (playableUrl != null) return "$addonName|$playableUrl" to nativeSourceProofKey
    return "$addonName|${name}:${title}:${description?.hashCode() ?: 0}" to nativeSourceProofKey
}

internal fun PlayerRuntimeController.showEpisodesPanel() {
    cancelNextEpisodeSourceSelection()
    _uiState.update {
        it.copy(
            showEpisodesPanel = true,
            showControls = true,
            showAudioOverlay = false,
            showSubtitleOverlay = false,
            showSubtitleStylePanel = false,
            showSubtitleTimingDialog = false,
            showSpeedDialog = false,
            showMoreDialog = false
        )
    }

    val desiredSeason = currentSeason ?: _uiState.value.episodesSelectedSeason
    if (_uiState.value.episodesAll.isNotEmpty() && desiredSeason != null) {
        selectEpisodesSeason(desiredSeason)
    } else {
        loadEpisodesIfNeeded()
    }
}

private fun Stream.isReadyForDebridPreparation(): Boolean =
    getStreamUrl().isNullOrBlank() &&
        (isDirectDebrid() || (needsLocalDebridResolve() && debridCacheStatus?.state == StreamDebridCacheState.CACHED))

internal fun PlayerRuntimeController.showSourcesPanel() {
    cancelNextEpisodeSourceSelection()
    _uiState.update {
        it.copy(
            showSourcesPanel = true,
            showControls = true,
            showAudioOverlay = false,
            showSubtitleOverlay = false,
            showSubtitleStylePanel = false,
            showSubtitleTimingDialog = false,
            showSpeedDialog = false,
            showMoreDialog = false,
            showEpisodesPanel = false,
            showEpisodeStreams = false
        )
    }
    loadSourceStreams(forceRefresh = false)
}

internal fun PlayerRuntimeController.buildSourceRequestKey(type: String, videoId: String, season: Int?, episode: Int?): String {
    return "$type|$videoId|${season ?: -1}|${episode ?: -1}"
}

internal data class SourceStreamsRequest(
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?
)

internal fun PlayerRuntimeController.currentSourceStreamsRequest(): SourceStreamsRequest? {
    val type = contentType
    val videoId = currentVideoId
    if (type != null && type != "movie" && videoId != null && NativeAnimeEpisodeMappings.kitsuIdentity(videoId) != null) {
        return SourceStreamsRequest(type, videoId, currentSeason, currentEpisode)
    }
    return if (type in listOf("series", "tv") && currentSeason != null && currentEpisode != null) {
        SourceStreamsRequest(
            type = type ?: return null,
            videoId = videoId ?: contentId ?: return null,
            season = currentSeason,
            episode = currentEpisode
        )
    } else {
        SourceStreamsRequest(
            type = type ?: "movie",
            videoId = contentId ?: return null,
            season = null,
            episode = null
        )
    }
}

internal fun PlayerRuntimeController.loadSourceStreams(forceRefresh: Boolean) {
    streamRepository.setLocalPluginSearchPaused(false)
    val request = currentSourceStreamsRequest() ?: return
    val nativeVideoId = currentVideoId
    val type = request.type
    val vid = request.videoId
    val seasonArg = request.season
    val episodeArg = request.episode

    val requestKey = buildSourceRequestKey(type = type, videoId = vid, season = seasonArg, episode = episodeArg)
    val state = _uiState.value
    val hasCachedPayload = state.sourceAllStreams.isNotEmpty() || state.sourceStreamsError != null

    // Fully completed cache hit — nothing to do
    if (!forceRefresh && requestKey == sourceStreamsCacheRequestKey && state.sourceAllStreams.isNotEmpty() && sourceStreamsFetchCompleted) {
        return
    }
    // Already loading the same request — don't restart
    if (!forceRefresh && state.isLoadingSourceStreams && requestKey == sourceStreamsCacheRequestKey) {
        return
    }

    val targetChanged = requestKey != sourceStreamsCacheRequestKey
    if (forceRefresh || targetChanged) {
        cancelStreamResolution(StreamResolutionOwner.CURRENT_SOURCES)
        _uiState.update { it.copy(sourceResolutionFailure = null, sourceFailedStreamKey = null) }
    }
    val isResume = !forceRefresh && !targetChanged && requestKey == sourceStreamsCacheRequestKey && hasCachedPayload && !sourceStreamsFetchCompleted
    sourceStreamsScope?.cancel()
    sourceStreamsJob = null
    val newScope = kotlinx.coroutines.CoroutineScope(scope.coroutineContext + kotlinx.coroutines.SupervisorJob())
    sourceStreamsScope = newScope
    sourceChipErrorDismissJob?.cancel()
    sourceStreamsJob = newScope.launch {
        sourceStreamsFetchCompleted = false
        if (forceRefresh || targetChanged) {
            sourceBadgedAddonNames = emptySet()
            sourceBadgeJob?.cancel()
            sourceFilterFullList = emptyList()
        }
        _uiState.update {
            it.copy(
                isLoadingSourceStreams = true,
                sourceStreamsError = null,
                sourceStreamsRequestKey = requestKey,
                sourceAllStreams = if (forceRefresh || targetChanged) emptyList() else it.sourceAllStreams,
                sourceSelectedAddonFilter = if (forceRefresh || targetChanged) null else it.sourceSelectedAddonFilter,
                sourceFilteredStreams = if (forceRefresh || targetChanged) emptyList() else it.sourceFilteredStreams,
                sourceAvailableAddons = if (forceRefresh || targetChanged) emptyList() else it.sourceAvailableAddons,
                sourceChips = if (forceRefresh || targetChanged) emptyList() else it.sourceChips
            )
        }

        val installedAddons = streamAddonsFor(vid)
        val installedAddonOrder = installedAddons.map { it.displayName }
        val installedAddonNames = installedAddonOrder.toSet()
        val preferredServerNames = serverStreams.preferredSourceNames(type, vid)
        var debridPreparationLaunched = false

        // On resume, skip chip reset — keep existing chip statuses
        if (!isResume) {
            updateSourceChipsForFetchStart(type, vid, installedAddons, requestKey)
        }

        streamRepository.getStreamsFromAllAddons(
            type = type,
            videoId = vid,
            season = seasonArg,
            episode = episodeArg,
            forceRefresh = forceRefresh
        ).collect { result ->
            currentCoroutineContext().ensureActive()
            if (_uiState.value.sourceStreamsRequestKey != requestKey) return@collect
            when (result) {
                is NetworkResult.Success -> {
                    val addonStreams = StreamAutoPlaySelector.orderAddonStreams(result.data, installedAddonOrder, preferredServerNames)
                    val allStreams = addonStreams.flatMap { it.streams }
                    val availableAddons = addonStreams.map { it.addonName }
                    _uiState.update {
                        if (!newScope.isActive || it.sourceStreamsRequestKey != requestKey) return@update it
                        // On resume, merge fresh results with any previously cached streams
                        val mergedAllStreams = if (isResume && it.sourceAllStreams.isNotEmpty()) {
                            mergeSourceStreams(it.sourceAllStreams, allStreams)
                        } else {
                            allStreams
                        }
                        // Preserve badges already computed by prior badge jobs
                        val existingBadged = it.sourceAllStreams
                            .filter { s -> s.badges.isNotEmpty() }
                            .associateBy { s -> s.sourceBadgeMergeKey() }
                        val badgePreserved = if (existingBadged.isEmpty()) {
                            mergedAllStreams
                        } else {
                            mergedAllStreams.map { s ->
                                val existing = existingBadged[s.sourceBadgeMergeKey()]
                                if (existing != null && s.badges.isEmpty()) s.copy(badges = existing.badges) else s
                            }
                        }
                        val mergedAvailableAddons = if (isResume && it.sourceAvailableAddons.isNotEmpty()) {
                            (it.sourceAvailableAddons + availableAddons).distinct()
                        } else {
                            availableAddons
                        }
                        val selectedAddon = it.sourceSelectedAddonFilter
                        val filteredStreams = if (selectedAddon == null) {
                            badgePreserved
                        } else {
                            badgePreserved.filter { stream -> stream.addonName == selectedAddon }
                        }
                        sourceFilterFullList = filteredStreams
                        val paginatedStreams = if (filteredStreams.size > SOURCE_FILTER_PAGE_SIZE) {
                            filteredStreams.subList(0, SOURCE_FILTER_PAGE_SIZE)
                        } else {
                            filteredStreams
                        }
                        it.copy(
                            isLoadingSourceStreams = false,
                            sourceAllStreams = badgePreserved,
                            sourceFilteredStreams = paginatedStreams,
                            sourceAvailableAddons = mergedAvailableAddons,
                            sourceChips = mergeSourceChipStatuses(
                                existing = it.sourceChips,
                                succeededNames = addonStreams.map { group -> group.addonName }
                            ),
                            sourceStreamsError = null
                        )
                    }
                    if (!newScope.isActive || _uiState.value.sourceStreamsRequestKey != requestKey) return@collect
                    launchSourceDebridPreparationIfNeeded(
                        launched = debridPreparationLaunched,
                        streams = allStreams,
                        season = seasonArg,
                        episode = episodeArg,
                        installedAddonNames = installedAddonNames,
                        requestKey = requestKey,
                        nativeVideoId = nativeVideoId,
                    ) { debridPreparationLaunched = true }
                    scheduleSourceBadgeApplication()
                }

                is NetworkResult.Error -> {
                    _uiState.update {
                        if (!newScope.isActive || it.sourceStreamsRequestKey != requestKey) return@update it
                        it.copy(
                            isLoadingSourceStreams = false,
                            sourceStreamsError = result.message
                        )
                    }
                }

                NetworkResult.Loading -> {
                    _uiState.update {
                        if (!newScope.isActive || it.sourceStreamsRequestKey != requestKey) it
                        else it.copy(isLoadingSourceStreams = true)
                    }
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (_uiState.value.sourceStreamsRequestKey != requestKey) return@launch
        sourceStreamsFetchCompleted = true
        markRemainingSourceChipsAsError(requestKey)
    }
}

/**
 * Merge fresh stream results with previously cached streams.
 * Newer entries for the same stream (matched by addon + url/infoHash) replace older ones.
 */
private fun mergeSourceStreams(cached: List<Stream>, fresh: List<Stream>): List<Stream> {
    val merged = LinkedHashMap<Pair<String, String?>, Stream>()
    cached.forEach { stream -> merged[stream.mergeKey()] = stream }
    fresh.forEach { stream -> merged[stream.mergeKey()] = stream }
    return merged.values.toList()
}

private fun Stream.mergeKey(): Pair<String, String?> {
    val source = infoHash?.lowercase()?.let { hash -> "$addonName|$hash:${fileIdx ?: ""}" }
        ?: "$addonName|${getStreamUrl() ?: externalUrl ?: ytId ?: "${name}:${title}"}"
    return source to if (nativeKitsuProofCacheKey != null) "kitsu" else nativeSourceProofKey
}

private fun PlayerRuntimeController.launchSourceDebridPreparationIfNeeded(
    launched: Boolean,
    streams: List<Stream>,
    season: Int?,
    episode: Int?,
    installedAddonNames: Set<String>,
    requestKey: String,
    nativeVideoId: String?,
    markLaunched: () -> Unit
) {
    if (launched || streams.none { it.isReadyForDebridPreparation() }) {
        return
    }
    markLaunched()
    scope.launch {
        val playerSettings = playerSettingsDataStore.playerSettings.first()
        if (_uiState.value.sourceStreamsRequestKey != requestKey) return@launch
        directDebridStreamPreparer.prepare(
            streams = streams,
            season = season,
            episode = episode,
            playerSettings = playerSettings,
            installedAddonNames = installedAddonNames,
            nativeVideoId = nativeVideoId
        ) { original, prepared ->
            replacePreparedSourceStream(original, prepared, requestKey)
        }
    }
}

private fun PlayerRuntimeController.replacePreparedSourceStream(
    original: Stream,
    prepared: Stream,
    requestKey: String
) {
    _uiState.update { state ->
        if (state.sourceStreamsRequestKey != requestKey) return@update state
        val updatedStreams = replacePreparedFlatStreams(
            streams = state.sourceAllStreams,
            original = original,
            prepared = prepared
        )
        if (updatedStreams == state.sourceAllStreams) {
            state
        } else {
            val selectedAddon = state.sourceSelectedAddonFilter
            val fullFiltered = updatedStreams.filterByAddon(selectedAddon)
            sourceFilterFullList = fullFiltered
            val pageEnd = state.sourceFilteredStreams.size.coerceAtMost(fullFiltered.size)
                .coerceAtLeast(SOURCE_FILTER_PAGE_SIZE.coerceAtMost(fullFiltered.size))
            state.copy(
                sourceAllStreams = updatedStreams,
                sourceFilteredStreams = if (pageEnd >= fullFiltered.size) fullFiltered
                    else fullFiltered.subList(0, pageEnd)
            )
        }
    }
}

internal fun PlayerRuntimeController.dismissSourcesPanel() {
    cancelStreamResolution(StreamResolutionOwner.CURRENT_SOURCES)
    sourceStreamsScope?.cancel()
    sourceStreamsScope = null
    sourceStreamsJob = null
    sourceChipErrorDismissJob?.cancel()
    streamRepository.setLocalPluginSearchPaused(true)
    _uiState.update {
        it.copy(
            showSourcesPanel = false,
            isLoadingSourceStreams = false
        )
    }
    scheduleHideControls()
}

internal fun PlayerRuntimeController.filterSourceStreamsByAddon(addonName: String?) {
    val allStreams = _uiState.value.sourceAllStreams
    val fullFiltered = if (addonName == null) {
        allStreams
    } else {
        allStreams.filter { it.addonName == addonName }
    }
    sourceFilterFullList = fullFiltered
    val paginatedStreams = if (fullFiltered.size > SOURCE_FILTER_PAGE_SIZE) {
        fullFiltered.subList(0, SOURCE_FILTER_PAGE_SIZE)
    } else {
        fullFiltered
    }
    _uiState.update {
        it.copy(
            sourceSelectedAddonFilter = addonName,
            sourceFilteredStreams = paginatedStreams
        )
    }
}

internal fun PlayerRuntimeController.expandSourceFilteredStreamsIfNeeded() {
    val current = _uiState.value.sourceFilteredStreams
    val full = sourceFilterFullList
    if (current.size >= full.size) return
    val nextEnd = (current.size + SOURCE_FILTER_PAGE_SIZE).coerceAtMost(full.size)
    _uiState.update {
        it.copy(sourceFilteredStreams = full.subList(0, nextEnd))
    }
}

private const val SOURCE_FILTER_PAGE_SIZE = 100

private suspend fun PlayerRuntimeController.updateSourceChipsForFetchStart(
    type: String,
    videoId: String,
    installedAddons: List<com.nuvio.tv.domain.model.Addon>,
    requestKey: String
) {
    val addonNames = installedAddons
        .filter { it.supportsStreamResourceForChip(type, videoId) }
        .map { it.displayName }

    val pluginNames = try {
        if (!serverStreams.isNativeRequest(videoId) && pluginManager.pluginsEnabled.first()) {
            val mediaType = when (type.lowercase()) {
                "series", "tv", "show" -> "tv"
                else -> type.lowercase()
            }
            val groupByRepository = pluginManager.groupStreamsByRepository.first()
            val scrapers = pluginManager.enabledScrapers.first()
                .filter { it.supportsType(mediaType) }
            if (groupByRepository) {
                val repositoriesById = pluginManager.repositories.first().associateBy { it.id }
                scrapers
                    .map { scraper ->
                        repositoriesById[scraper.repositoryId]?.name?.takeIf { it.isNotBlank() } ?: scraper.name
                    }
                    .distinct()
            } else {
                scrapers
                    .map { it.name }
                    .distinct()
            }
        } else {
            emptyList()
        }
    } catch (_: Exception) {
        emptyList()
    }

    val ordered = (serverSourceNames(type, videoId) + addonNames + pluginNames).distinct()
    val work = currentCoroutineContext()
    work.ensureActive()
    _uiState.update {
        if (!work.isActive || it.sourceStreamsRequestKey != requestKey) return@update it
        it.copy(
            sourceChips = ordered.map { name -> SourceChipItem(name, SourceChipStatus.LOADING) }
        )
    }
}

private fun PlayerRuntimeController.mergeSourceChipStatuses(
    existing: List<SourceChipItem>,
    succeededNames: List<String>
): List<SourceChipItem> {
    if (succeededNames.isEmpty()) return existing
    if (existing.isEmpty()) {
        return succeededNames.distinct().map { SourceChipItem(it, SourceChipStatus.SUCCESS) }
    }

    val successSet = succeededNames.toSet()
    val updated = existing.map { chip ->
        if (chip.name in successSet) chip.copy(status = SourceChipStatus.SUCCESS) else chip
    }.toMutableList()

    val known = updated.map { it.name }.toSet()
    succeededNames.forEach { name ->
        if (name !in known) updated += SourceChipItem(name, SourceChipStatus.SUCCESS)
    }
    return updated
}

private fun PlayerRuntimeController.markRemainingSourceChipsAsError(requestKey: String) {
    var markedAnyError = false
    _uiState.update { state ->
        if (state.sourceStreamsRequestKey != requestKey) return@update state
        if (!state.sourceChips.any { it.status == SourceChipStatus.LOADING }) return@update state
        markedAnyError = true
        state.copy(
            sourceChips = state.sourceChips.map { chip ->
                if (chip.status == SourceChipStatus.LOADING) {
                    chip.copy(status = SourceChipStatus.ERROR)
                } else {
                    chip
                }
            }
        )
    }
    if (!markedAnyError) return

    sourceChipErrorDismissJob?.cancel()
    sourceChipErrorDismissJob = scope.launch {
        delay(1600L)
        _uiState.update { state ->
            if (state.sourceStreamsRequestKey != requestKey) return@update state
            state.copy(
                sourceChips = state.sourceChips.filterNot { it.status == SourceChipStatus.ERROR }
            )
        }
    }
}

private suspend fun PlayerRuntimeController.updateEpisodeSourceChipsForFetchStart(
    type: String,
    videoId: String,
    installedAddons: List<com.nuvio.tv.domain.model.Addon>
) {
    val addonNames = installedAddons
        .filter { it.supportsStreamResourceForChip(type, videoId) }
        .map { it.displayName }

    val pluginNames = try {
        if (!serverStreams.isNativeRequest(videoId) && pluginManager.pluginsEnabled.first()) {
            val mediaType = when (type.lowercase()) {
                "series", "tv", "show" -> "tv"
                else -> type.lowercase()
            }
            val groupByRepository = pluginManager.groupStreamsByRepository.first()
            val scrapers = pluginManager.enabledScrapers.first()
                .filter { it.supportsType(mediaType) }
            if (groupByRepository) {
                val repositoriesById = pluginManager.repositories.first().associateBy { it.id }
                scrapers
                    .map { scraper ->
                        repositoriesById[scraper.repositoryId]?.name?.takeIf { it.isNotBlank() } ?: scraper.name
                    }
                    .distinct()
            } else {
                scrapers
                    .map { it.name }
                    .distinct()
            }
        } else {
            emptyList()
        }
    } catch (_: Exception) {
        emptyList()
    }

    val ordered = (serverSourceNames(type, videoId) + addonNames + pluginNames).distinct()
    _uiState.update {
        it.copy(
            episodeSourceChips = ordered.map { name -> SourceChipItem(name, SourceChipStatus.LOADING) }
        )
    }
}

private fun PlayerRuntimeController.markRemainingEpisodeSourceChipsAsError() {
    var markedAnyError = false
    _uiState.update { state ->
        if (!state.episodeSourceChips.any { it.status == SourceChipStatus.LOADING }) return@update state
        markedAnyError = true
        state.copy(
            episodeSourceChips = state.episodeSourceChips.map { chip ->
                if (chip.status == SourceChipStatus.LOADING) {
                    chip.copy(status = SourceChipStatus.ERROR)
                } else {
                    chip
                }
            }
        )
    }
    if (!markedAnyError) return

    scope.launch {
        delay(1600L)
        _uiState.update { state ->
            state.copy(
                episodeSourceChips = state.episodeSourceChips.filterNot { it.status == SourceChipStatus.ERROR }
            )
        }
    }
}

private fun com.nuvio.tv.domain.model.Addon.supportsStreamResourceForChip(type: String, videoId: String): Boolean {
    return resources.any { resource ->
        resource.name == "stream" &&
            (resource.types.isEmpty() || resource.types.any { it.equals(type, ignoreCase = true) }) &&
            run {
                val prefixes = resource.idPrefixes?.takeIf { it.isNotEmpty() }
                    ?: idPrefixes.takeIf { it.isNotEmpty() }
                prefixes == null || prefixes.any { prefix -> videoId.startsWith(prefix) }
            }
    }
}

// The launch stream's filename belongs to that stream only, so a newly selected stream without a
// filename hint falls back to its own url rather than inheriting it.
internal fun streamFilenameFromUrl(url: String): String? =
    url.substringBefore('?').substringAfterLast('/', "")
        .takeIf { it.isNotBlank() && it.contains('.') }

private fun PlayerRuntimeController.RememberedTrackSelection.forDifferentSource():
    PlayerRuntimeController.RememberedTrackSelection? {
    val knownLanguage = language?.let(PlayerSubtitleUtils::normalizeLanguageCode) ?: return null
    if (knownLanguage.substringBefore('-') in listOf("", "und", "unk", "unknown", "mul", "mis", "zxx")) return null
    return copy(language = knownLanguage, trackId = null, indexHint = null, languageIndexHint = null)
}

private fun PlayerRuntimeController.TrackPreference.forDifferentSource(): PlayerRuntimeController.TrackPreference? {
    val sourceSubtitle = when (val selected = subtitle) {
        PlayerRuntimeController.RememberedSubtitleSelection.Disabled -> selected
        is PlayerRuntimeController.RememberedSubtitleSelection.Internal -> selected.track.forDifferentSource()
            ?.let { PlayerRuntimeController.RememberedSubtitleSelection.Internal(it) }
        else -> null // An addon URL/ID belongs to its selected file, like embedded track IDs.
    }
    return copy(audio = audio?.forDifferentSource(), subtitle = sourceSubtitle)
        .takeUnless { it.audio == null && it.subtitle == null }
}

private fun PlayerRuntimeController.applySelectedStreamState(
    stream: Stream,
    url: String,
    headers: Map<String, String>
) {
    val playbackRequest = PlayerMediaSourceFactory.normalizePlaybackRequest(url, headers)
    currentStreamUrl = playbackRequest.url
    currentHeaders = playbackRequest.headers
    currentFilename = stream.behaviorHints?.filename ?: streamFilenameFromUrl(playbackRequest.url)
    currentStreamResponseHeaders = stream.behaviorHints?.proxyHeaders?.response.orEmpty()
    currentStreamMimeType = PlayerMediaSourceFactory.inferMimeType(
        url = playbackRequest.url,
        filename = currentFilename,
        responseHeaders = currentStreamResponseHeaders
    )
    // A source switch mints a new debrid link for the same file, and without a file index a
    // multi-file torrent could hand one file's bytes to another, so that case keys on the url.
    val fileIdx = stream.getEffectiveFileIdx()
    currentStreamCacheKey = stream.getEffectiveInfoHash()?.lowercase()?.takeIf { fileIdx != null }?.let { hash ->
        "$hash:$fileIdx"
    }
    parsingErrorProbeAttempted = false
    applyStreamMetadata(stream)
}

/**
 * Apply stream metadata that is common to both HTTP and torrent paths.
 * Ensures binge-group, addon info, and video hints are always set regardless
 * of stream type — critical for next-episode binge matching.
 */
private fun PlayerRuntimeController.applyStreamMetadata(stream: Stream) {
    currentStreamBingeGroup = stream.behaviorHints?.bingeGroup
    applyStreamAudioDelay(stream.behaviorHints?.audioDelayMs, stream.behaviorHints?.audioDelayLanguage)
    currentVideoHash = stream.behaviorHints?.videoHash
    currentVideoSize = stream.behaviorHints?.videoSize
    streamSubtitles = stream.subtitles
    currentAddonName = stream.addonName
    currentAddonLogo = stream.addonLogo
    currentStreamDescription = stream.description
    currentVideoCodec = null
    currentVideoWidth = null
    currentVideoHeight = null
    currentVideoBitrate = null
    persistBingeGroup(stream.behaviorHints?.bingeGroup, stream.behaviorHints?.filename, stream.infoHash)
}

// Persist binge group per content so subsequent episode plays
// (from CW, Details, or next-episode) can reuse the same source group.
private fun PlayerRuntimeController.persistBingeGroup(bingeGroup: String?, filename: String? = null, infoHash: String? = null) {
    val cid = contentId
    if (cid != null) {
        scope.launch(kotlinx.coroutines.NonCancellable) {
            bingeGroupCacheDataStore.replace(cid, bingeGroup, filename, infoHash)
        }
    }
}

/**
 * Moves the stream metadata onto the release an addon redirected playback to.
 *
 * Some addons fail over by redirecting the player to the next stream they listed, and the player
 * follows that silently, so without this the stream info, the filename hints and the saved link
 * keep describing the stream that never opened. The target is looked up
 * only among streams already in memory: a search started here would compete with playback.
 */
internal fun PlayerRuntimeController.handleStreamRedirect(requestedUrl: String, resolvedUrl: String) {
    scope.launch {
        if (requestedUrl != currentStreamUrl) return@launch
        val addonName = currentAddonName
        val target = findRedirectTargetStream(_uiState.value.sourceAllStreams, addonName, requestedUrl, resolvedUrl)
            ?: currentSourceStreamsRequest()?.let { request ->
                streamRepository.getCachedStreamsFromAllAddons(
                    type = request.type,
                    videoId = request.videoId,
                    season = request.season,
                    episode = request.episode
                )?.let { cached ->
                    findRedirectTargetStream(cached.flatMap { it.streams }, addonName, requestedUrl, resolvedUrl)
                }
            }
        if (target == null) {
            Log.d(PlayerRuntimeController.TAG, "Stream redirect matched no listed stream")
            return@launch
        }
        // The lookup suspends, so the user may have switched streams meanwhile.
        if (requestedUrl != currentStreamUrl) return@launch
        Log.i(
            PlayerRuntimeController.TAG,
            "Stream redirected to another listed release, now showing ${target.name ?: target.addonName}"
        )
        currentFilename = target.behaviorHints?.filename
        currentVideoHash = target.behaviorHints?.videoHash
        currentVideoSize = target.behaviorHints?.videoSize
        currentStreamBingeGroup = target.behaviorHints?.bingeGroup
        currentAddonName = target.addonName
        currentAddonLogo = target.addonLogo
        currentStreamDescription = target.description
        persistBingeGroup(currentStreamBingeGroup)
        _uiState.update {
            it.copy(
                currentStreamName = target.name ?: target.addonName,
                currentStreamAddonName = target.addonName
            )
        }
        // The saved link points at the release that played, so a resume goes straight to it.
        val targetRequest = PlayerMediaSourceFactory.normalizePlaybackRequest(
            target.getStreamUrl() ?: resolvedUrl,
            currentHeaders
        )
        persistSelectedStreamForReuse(stream = target, url = targetRequest.url, headers = targetRequest.headers)
    }
}

private fun PlayerRuntimeController.persistSelectedStreamForReuse(
    stream: Stream,
    url: String,
    headers: Map<String, String>
) {
    if (!streamReuseLastLinkEnabled || stream.serverTarget != null) return

    val key = streamCacheKey ?: return
    val streamName = (stream.name?.takeIf { it.isNotBlank() } ?: stream.addonName)?.takeIf { it.isNotBlank() }
        ?: title

    scope.launch {
        streamLinkCacheDataStore.save(
            contentKey = key,
            url = url,
            streamName = streamName,
            headers = headers,
            filename = currentFilename,
            videoHash = currentVideoHash,
            videoSize = currentVideoSize,
            bingeGroup = stream.behaviorHints?.bingeGroup,
            contentLanguage = contentLanguage,
            year = year,
            audioDelayMs = stream.behaviorHints?.audioDelayMs,
            audioDelayLanguage = stream.behaviorHints?.audioDelayLanguage
        )
    }
}

private fun PlayerRuntimeController.persistTorrentStreamForReuse(stream: Stream) {
    if (!streamReuseLastLinkEnabled) return

    val key = streamCacheKey ?: return
    val infoHash = stream.getEffectiveInfoHash() ?: return
    val streamName = (stream.name?.takeIf { it.isNotBlank() } ?: stream.addonName)?.takeIf { it.isNotBlank() }
        ?: title

    scope.launch {
        streamLinkCacheDataStore.save(
            contentKey = key,
            url = "",
            streamName = streamName,
            headers = emptyMap(),
            filename = stream.behaviorHints?.filename,
            videoHash = stream.behaviorHints?.videoHash,
            videoSize = stream.behaviorHints?.videoSize,
            infoHash = infoHash,
            fileIdx = stream.getEffectiveFileIdx(),
            sources = stream.sources,
            bingeGroup = stream.behaviorHints?.bingeGroup,
            contentLanguage = contentLanguage,
            year = year,
            audioDelayMs = stream.behaviorHints?.audioDelayMs,
            audioDelayLanguage = stream.behaviorHints?.audioDelayLanguage
        )
    }
}

internal enum class StreamResolutionOwner { CURRENT_SOURCES, EPISODE_SOURCES, AUTOMATIC_NEXT }

internal fun PlayerRuntimeController.cancelStreamResolution(owner: StreamResolutionOwner? = null) {
    val job = debridResolveJob ?: return
    val currentOwner = streamResolutionOwner
    if (owner != null && currentOwner != owner) return
    job.cancel()
    debridResolveJob = null
    streamResolutionOwner = null
    _uiState.update {
        when (currentOwner) {
            StreamResolutionOwner.CURRENT_SOURCES -> it.copy(isLoadingSourceStreams = false)
            StreamResolutionOwner.EPISODE_SOURCES, StreamResolutionOwner.AUTOMATIC_NEXT ->
                it.copy(isLoadingEpisodeStreams = false)
            null -> it
        }
    }
}

private fun <T> PlayerRuntimeController.launchStreamResolution(
    owner: StreamResolutionOwner,
    resolve: suspend () -> T,
    onResult: (T) -> Unit
) {
    // Register before starting: a cached result can synchronously start another resolution.
    val job = scope.launch(start = CoroutineStart.LAZY) {
        try {
            val result = resolve()
            currentCoroutineContext().ensureActive()
            debridResolveJob = null
            streamResolutionOwner = null
            onResult(result)
        } finally {
            if (debridResolveJob === currentCoroutineContext()[Job]) {
                debridResolveJob = null
                streamResolutionOwner = null
            }
        }
    }
    streamResolutionOwner = owner
    debridResolveJob = job
    job.start()
}

private fun PlayerRuntimeController.openExternalStreamInBrowser(
    stream: Stream,
    owner: StreamResolutionOwner
): Boolean {
    if (!stream.isExternal()) return false
    val fromEpisodePanel = owner != StreamResolutionOwner.CURRENT_SOURCES

    val externalUrl = stream.getStreamUrl()
    if (externalUrl.isNullOrBlank()) {
        _uiState.update {
            if (fromEpisodePanel) {
                it.copy(episodeStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_external_url))
            } else {
                it.copy(sourceStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_external_url))
            }
        }
        return true
    }

    _uiState.update {
        if (fromEpisodePanel) it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null)
        else it.copy(isLoadingSourceStreams = true, sourceStreamsError = null)
    }
    launchStreamResolution(owner, resolve = {
        directDebridResolver.isPlaybackAuthorized(externalUrl, profileId, currentVideoId, currentSeason, currentEpisode, contentType)
    }) { authorized ->
        if (!authorized) {
            _uiState.update {
                if (fromEpisodePanel) it.copy(isLoadingEpisodeStreams = false,
                    episodeStreamsError = com.nuvio.tv.core.streams.SyclopPlaybackPolicy.BLOCKED_MESSAGE)
                else it.copy(isLoadingSourceStreams = false,
                    sourceStreamsError = com.nuvio.tv.core.streams.SyclopPlaybackPolicy.BLOCKED_MESSAGE)
            }
            return@launchStreamResolution
        }
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(externalUrl))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        runCatching {
            context.startActivity(browserIntent)
        }.onSuccess {
            _uiState.update {
                if (fromEpisodePanel) {
                    it.copy(
                        showEpisodesPanel = false,
                        showEpisodeStreams = false,
                        isLoadingEpisodeStreams = false,
                        episodeStreamsError = null
                    )
                } else {
                    it.copy(
                        showSourcesPanel = false,
                        isLoadingSourceStreams = false,
                        sourceStreamsError = null
                    )
                }
            }
        }.onFailure { error ->
            _uiState.update {
                if (fromEpisodePanel) {
                    it.copy(isLoadingEpisodeStreams = false,
                        episodeStreamsError = error.message ?: context.getString(com.nuvio.tv.R.string.player_stream_error_open_external_link_failed))
                } else {
                    it.copy(isLoadingSourceStreams = false,
                        sourceStreamsError = error.message ?: context.getString(com.nuvio.tv.R.string.player_stream_error_open_external_link_failed))
                }
            }
        }
    }
    return true
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlayerRuntimeController.switchToSourceStream(
    stream: Stream
) {
    cancelNextEpisodeSourceSelection()
    cancelStreamResolution()
    _uiState.update { it.copy(sourceResolutionFailure = null, sourceFailedStreamKey = null) }
    sourceStreamsScope?.cancel()
    sourceStreamsScope = null
    sourceStreamsJob = null
    streamRepository.setLocalPluginSearchPaused(true)
    if (openExternalStreamInBrowser(stream = stream, owner = StreamResolutionOwner.CURRENT_SOURCES)) {
        return
    }

    if (stream.serverTarget != null && stream.getStreamUrl().isNullOrBlank()) {
        _uiState.update { it.copy(isLoadingSourceStreams = true, sourceStreamsError = null) }
        launchStreamResolution(StreamResolutionOwner.CURRENT_SOURCES, resolve = { prepareServerStream(stream) }) { prepared ->
            if (prepared != null) {
                switchToSourceStream(prepared)
            } else {
                _uiState.update { it.copy(isLoadingSourceStreams = false) }
            }
        }
        return
    }

    if (stream.youTubeIdToResolve() != null) {
        _uiState.update { it.copy(isLoadingSourceStreams = true, sourceStreamsError = null) }
        launchStreamResolution(StreamResolutionOwner.CURRENT_SOURCES, resolve = { resolveYouTubeStream(stream) }) { resolved ->
            if (resolved != null) {
                switchToSourceStream(resolved)
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingSourceStreams = false,
                        sourceStreamsError = context.getString(com.nuvio.tv.R.string.youtube_resolution_failed)
                    )
                }
            }
        }
        return
    }

    if (stream.isTorrent() || stream.hasPinnedHosterContract()) {
        _uiState.update { it.copy(isLoadingSourceStreams = true, sourceStreamsError = null) }
        launchStreamResolution(StreamResolutionOwner.CURRENT_SOURCES, resolve = { resolveDirectDebridStreamIfNeeded(stream, currentSeason, currentEpisode) }) { resolved ->
            if (resolved != null && !resolved.getStreamUrl().isNullOrBlank()) {
                switchToSourceStream(resolved)
            } else if (resolved != null) {
                _uiState.update { it.copy(isLoadingSourceStreams = false,
                    sourceStreamsError = com.nuvio.tv.core.streams.SyclopPlaybackPolicy.BLOCKED_MESSAGE) }
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingSourceStreams = false,
                        sourceStreamsError = if (it.sourceResolutionFailure == null)
                            context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url) else null
                    )
                }
            }
        }
        return
    }

    val url = stream.getStreamUrl()
    if (url.isNullOrBlank()) {
        if (stream.isDirectDebrid()) {
            _uiState.update { it.copy(isLoadingSourceStreams = true, sourceStreamsError = null) }
            launchStreamResolution(StreamResolutionOwner.CURRENT_SOURCES, resolve = { resolveDirectDebridStreamIfNeeded(stream, currentSeason, currentEpisode) }) { resolved ->
                if (resolved != null && !resolved.getStreamUrl().isNullOrBlank()) {
                    switchToSourceStream(resolved)
                } else {
                    _uiState.update {
                        it.copy(
                            isLoadingSourceStreams = false,
                            sourceStreamsError = if (it.sourceResolutionFailure == null)
                                context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url) else null
                        )
                    }
                }
            }
            return
        }
        _uiState.update { it.copy(sourceStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url)) }
        return
    }

    val newHeaders = PlayerMediaSourceFactory.sanitizeHeaders(stream.behaviorHints?.proxyHeaders?.request)
    val selectedRequest = PlayerMediaSourceFactory.normalizePlaybackRequest(url, newHeaders)
    val selectedMime = PlayerMediaSourceFactory.inferMimeType(selectedRequest.url,
        stream.behaviorHints?.filename ?: streamFilenameFromUrl(selectedRequest.url),
        stream.behaviorHints?.proxyHeaders?.response)
    val continuationPlayer = continuationRetryPlayer()?.takeIf {
        selectedMime == androidx.media3.common.MimeTypes.VIDEO_MP4
    }
    val continuationProgress = continuationPlayer?.let { player ->
        if (isInBackground) return
        val owner = currentProgressWriteOwner() ?: return
        val lease = progressWriteCoordinator.capture(owner, completedAtCapture = false) ?: return
        if (!progressWriteCoordinator.mayPublish(lease)) return
        currentWatchProgress(owner.contentId, owner.contentType,
            player.currentPosition.coerceIn(0L, player.duration), player.duration, System.currentTimeMillis())
    }
    val continuationPaused = continuationPlayer?.let { userPausedManually || !it.playWhenReady } ?: false
    val continuationTracks = if (continuationProgress != null) {
        resumeRequestGate.invalidate()
        rememberCurrentTrackPreferenceForEngineSwitch()
        pendingEngineSwitchTrackPreference?.preference?.forDifferentSource()
    } else null

    // Stop any active torrent before switching to HTTP stream
    stopTorrentStream()

    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null

    flushPlaybackSnapshotForSwitchOrExit()

    resetLoadingOverlayForNewStream()
    releasePlayer(flushPlaybackState = false)

    applySelectedStreamState(
        stream = stream,
        url = url,
        headers = newHeaders
    )
    val playbackUrl = currentStreamUrl
    val playbackHeaders = currentHeaders
    persistSelectedStreamForReuse(stream = stream, url = playbackUrl, headers = playbackHeaders)

    // Reset stream-state error flags for the new stream.
    hasRetriedCurrentStreamAfter416 = false
    resetErrorRetryState()
    hasRetriedCurrentStreamAfterUnexpectedNpe = false
    hasRetriedCurrentStreamAfterMediaPeriodHolderCrash = false
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    lastSavedPosition = 0L
    _exoPlayer?.stop()
    resetLoadingOverlayForNewStream()

    _uiState.update {
        it.clearFrameRateDetection().copy(
            isBuffering = true,
            error = null,
            currentStreamName = stream.name ?: stream.addonName,
            currentStreamUrl = playbackUrl,
            currentStreamInfoHash = stream.infoHash ?: stream.clientResolve?.infoHash,
            currentStreamFileIdx = stream.clientResolve?.fileIdx,
            currentStreamAddonName = stream.addonName,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            selectedAudioTrackIndex = -1,
            selectedSubtitleTrackIndex = -1,
            chapters = emptyList(),
            showChaptersPanel = false,
            showSourcesPanel = false,
            isLoadingSourceStreams = false,
            sourceStreamsError = null,
            isTorrentStream = false
        )
    }
    showStreamSourceIndicator(stream)
    resetPostPlayOverlayState(clearEpisode = false)

    if (continuationProgress != null) {
        pendingResumeProgress = continuationProgress
        _uiState.update { it.copy(pendingSeekPosition = null) }
        persistedTrackPreference = null
        pendingEngineSwitchTrackPreference = continuationTracks?.let {
            PlayerRuntimeController.PendingEngineSwitchTrackPreference(playbackUrl, it, InternalPlayerEngine.EXOPLAYER)
        }
        initializePlayer(playbackUrl, playbackHeaders,
            overrideInternalPlayerEngine = InternalPlayerEngine.EXOPLAYER,
            allowEngineFailover = false, startPaused = continuationPaused)
        return
    }

    _exoPlayer?.let { player ->
        scope.launch {
            try {
                val playerSettings = playerSettingsDataStore.playerSettings.first()
                runAfrPreflightIfEnabled(
                    url = playbackUrl,
                    headers = playbackHeaders,
                    frameRateMatchingMode = playerSettings.frameRateMatchingMode,
                    resolutionMatchingEnabled = playerSettings.resolutionMatchingEnabled,
                    mimeType = currentStreamMimeType
                )
                player.setMediaSource(
                    mediaSourceFactory.createMediaSource(
                        context = context,
                        url = playbackUrl,
                        headers = playbackHeaders,
                        filename = currentFilename,
                        responseHeaders = currentStreamResponseHeaders,
                        mimeTypeOverride = currentStreamMimeType,
                        audioDelayUsProvider = audioDelayUs::get,
                        cacheKey = currentStreamCacheKey
                    )
                )
                player.playWhenReady = true
                player.prepare()
            } catch (e: Exception) {
                _uiState.update { it.copy(error = e.message ?: context.getString(com.nuvio.tv.R.string.player_error_play_stream_failed)) }
            }
        }
    } ?: run {
        // The resume read owns its generation before the initializer captures it.
        loadSavedProgressFor(currentSeason, currentEpisode)
        initializePlayer(playbackUrl, playbackHeaders)
        return
    }

    loadSavedProgressFor(currentSeason, currentEpisode)
}

internal fun PlayerRuntimeController.dismissEpisodesPanel() {
    cancelStreamResolution(StreamResolutionOwner.EPISODE_SOURCES)
    episodeStreamsScope?.cancel()
    episodeStreamsScope = null
    episodeStreamsJob = null
    streamRepository.setLocalPluginSearchPaused(true)
    _uiState.update {
        it.copy(
            showEpisodesPanel = false,
            showEpisodeStreams = false,
            isLoadingEpisodeStreams = false
        )
    }
    scheduleHideControls()
}

internal fun PlayerRuntimeController.selectEpisodesSeason(season: Int) {
    cancelStreamResolution(StreamResolutionOwner.EPISODE_SOURCES)
    val all = _uiState.value.episodesAll
    if (all.isEmpty()) return

    val seasons = _uiState.value.episodesAvailableSeasons
    if (seasons.isNotEmpty() && season !in seasons) return

    val episodesForSeason = all
        .filter { (it.season ?: -1) == season }
        .sortedWith(compareBy<Video> { it.episode ?: Int.MAX_VALUE }.thenBy { it.title })

    _uiState.update {
        it.copy(
            episodesSelectedSeason = season,
            episodes = episodesForSeason
        )
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun PlayerRuntimeController.switchToTorrentSourceStream(
    stream: Stream
) {
    val infoHash = stream.getEffectiveInfoHash() ?: return
    sourceStreamsScope?.cancel()
    sourceStreamsScope = null
    sourceStreamsJob = null
    stopTorrentStream()
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    flushPlaybackSnapshotForSwitchOrExit()
    resetLoadingOverlayForNewStream()
    releasePlayer(flushPlaybackState = false)
    hasRetriedCurrentStreamAfter416 = false
    errorRetryCount = 0
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    lastSavedPosition = 0L
    _uiState.update {
        it.clearFrameRateDetection().copy(
            isBuffering = true,
            error = null,
            currentStreamName = stream.name ?: stream.addonName,
            currentStreamUrl = "",
            currentStreamInfoHash = stream.infoHash ?: stream.clientResolve?.infoHash,
            currentStreamFileIdx = stream.clientResolve?.fileIdx,
            currentStreamAddonName = stream.addonName,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            selectedAudioTrackIndex = -1,
            selectedSubtitleTrackIndex = -1,
            chapters = emptyList(),
            showChaptersPanel = false,
            showSourcesPanel = false,
            isLoadingSourceStreams = false,
            sourceStreamsError = null,
            isTorrentStream = true
        )
    }
    applyStreamMetadata(stream)
    currentFilename = stream.behaviorHints?.filename
    showStreamSourceIndicator(stream)
    resetPostPlayOverlayState(clearEpisode = false)
    launchTorrentSourceStream(stream, infoHash, loadSavedProgress = true)
    persistTorrentStreamForReuse(stream)
}

private fun PlayerRuntimeController.switchToTorrentEpisodeStream(
    stream: Stream,
    forcedTargetVideo: Video?,
    isAutoPlay: Boolean
) {
    val infoHash = stream.getEffectiveInfoHash() ?: return
    consecutiveAutoPlayCount = nextConsecutiveAutoPlayCount(
        currentCount = consecutiveAutoPlayCount,
        isAutoPlay = isAutoPlay
    )
    stopTorrentStream()
    switchToEpisodeStreamCommon(stream, forcedTargetVideo)
    launchTorrentSourceStream(stream, infoHash, loadSavedProgress = true)
    persistTorrentStreamForReuse(stream)
}

internal fun PlayerRuntimeController.loadEpisodesIfNeeded() {
    val type = contentType
    val id = contentId
    if (type.isNullOrBlank() || id.isNullOrBlank()) return
    if (type !in listOf("series", "tv")) return
    if (_uiState.value.episodesAll.isNotEmpty() || _uiState.value.isLoadingEpisodes) return

    scope.launch {
        _uiState.update { it.copy(isLoadingEpisodes = true, episodesError = null) }

        when (
            val result = metaRepository.getMetaFromAllAddons(type = type, id = id)
                .first { it !is NetworkResult.Loading }
        ) {
            is NetworkResult.Success -> {
                val allEpisodes = result.data.videos
                    .sortedWith(
                        compareBy<Video> { it.season ?: Int.MAX_VALUE }
                            .thenBy { it.episode ?: Int.MAX_VALUE }
                            .thenBy { it.title }
                    )

                applyMetaDetails(result.data)

                val seasons = allEpisodes
                    .mapNotNull { it.season }
                    .distinct()
                    .sorted()

                val preferredSeason = when {
                    currentSeason != null && seasons.contains(currentSeason) -> currentSeason
                    initialSeason != null && seasons.contains(initialSeason) -> initialSeason
                    else -> seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull() ?: 1
                }

                val selectedSeason = preferredSeason ?: 1
                val episodesForSeason = allEpisodes
                    .filter { (it.season ?: -1) == selectedSeason }
                    .sortedWith(compareBy<Video> { it.episode ?: Int.MAX_VALUE }.thenBy { it.title })

                _uiState.update {
                    it.copy(
                        isLoadingEpisodes = false,
                        episodesAll = allEpisodes,
                        episodesAvailableSeasons = seasons,
                        episodesSelectedSeason = selectedSeason,
                        episodes = episodesForSeason,
                        episodesError = null
                    )
                }
            }

            is NetworkResult.Error -> {
                _uiState.update { it.copy(isLoadingEpisodes = false, episodesError = result.message) }
            }

            NetworkResult.Loading -> {
            }
        }
    }
}

internal fun PlayerRuntimeController.loadStreamsForEpisode(video: Video) {
    loadStreamsForEpisode(video = video, forceRefresh = false)
}

internal fun PlayerRuntimeController.buildEpisodeRequestKey(type: String, video: Video): String {
    return "$type|${video.id}|${video.season ?: -1}|${video.episode ?: -1}"
}

internal fun PlayerRuntimeController.loadStreamsForEpisode(video: Video, forceRefresh: Boolean) {
    cancelNextEpisodeSourceSelection()
    cancelStreamResolution(StreamResolutionOwner.EPISODE_SOURCES)
    streamRepository.setLocalPluginSearchPaused(false)
    val type = contentType
    if (type.isNullOrBlank()) {
        _uiState.update { it.copy(episodeStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_missing_content_type)) }
        return
    }

    val requestKey = buildEpisodeRequestKey(type = type, video = video)
    val state = _uiState.value
    if (forceRefresh || state.episodeStreamsForVideoId != video.id ||
        state.episodeStreamsSeason != video.season || state.episodeStreamsEpisode != video.episode) {
        _uiState.update {
        it.copy(episodeResolutionFailure = null, episodeFailedStreamKey = null, episodeAttemptedSourceKeys = emptySet())
    }
    }
    val hasCachedPayload = state.episodeAllStreams.isNotEmpty() ||
        (state.episodeStreamsError != null && episodeStreamsJob?.isActive == true)
    if (!forceRefresh && requestKey == episodeStreamsCacheRequestKey && hasCachedPayload) {
        _uiState.update {
            it.copy(
                showEpisodeStreams = true,
                isLoadingEpisodeStreams = false,
                episodeStreamsForVideoId = video.id,
                episodeStreamsSeason = video.season,
                episodeStreamsEpisode = video.episode,
                episodeStreamsTitle = video.title
            )
        }
        return
    }

    val targetChanged = requestKey != episodeStreamsCacheRequestKey
    episodeStreamsScope?.cancel()
    episodeStreamsScope = null
    episodeStreamsJob = null
    val newScope = kotlinx.coroutines.CoroutineScope(scope.coroutineContext + kotlinx.coroutines.SupervisorJob())
    episodeStreamsScope = newScope
    episodeStreamsJob = newScope.launch {
        episodeStreamsCacheRequestKey = requestKey
        val previousAddonFilter = _uiState.value.episodeSelectedAddonFilter
        _uiState.update {
            it.copy(
                showEpisodeStreams = true,
                isLoadingEpisodeStreams = true,
                episodeStreamsError = null,
                episodeAllStreams = if (forceRefresh || targetChanged) emptyList() else it.episodeAllStreams,
                episodeSelectedAddonFilter = if (forceRefresh || targetChanged) null else it.episodeSelectedAddonFilter,
                episodeFilteredStreams = if (forceRefresh || targetChanged) emptyList() else it.episodeFilteredStreams,
                episodeAvailableAddons = if (forceRefresh || targetChanged) emptyList() else it.episodeAvailableAddons,
                episodeSourceChips = if (forceRefresh || targetChanged) emptyList() else it.episodeSourceChips,
                episodeStreamsForVideoId = video.id,
                episodeStreamsSeason = video.season,
                episodeStreamsEpisode = video.episode,
                episodeStreamsTitle = video.title
            )
        }

        val installedAddons = streamAddonsFor(video.id)
        val installedAddonOrder = installedAddons.map { it.displayName }
        val installedAddonNames = installedAddonOrder.toSet()
        val preferredServerNames = serverStreams.preferredSourceNames(type, video.id)
        var debridPreparationLaunched = false

        // Initialize episode source chips with LOADING status
        updateEpisodeSourceChipsForFetchStart(type, video.id, installedAddons)

        streamRepository.getStreamsFromAllAddons(
            type = type,
            videoId = video.id,
            season = video.season,
            episode = video.episode,
            forceRefresh = forceRefresh
        ).collect { result ->
            when (result) {
                is NetworkResult.Success -> {
                    val addonStreams = StreamAutoPlaySelector.orderAddonStreams(result.data, installedAddonOrder, preferredServerNames)
                    val allStreams = addonStreams.flatMap { it.streams }
                    val availableAddons = addonStreams.map { it.addonName }
                    val currentFilter = _uiState.value.episodeSelectedAddonFilter
                    val filteredStreams = if (currentFilter == null) {
                        allStreams
                    } else {
                        allStreams.filter { it.addonName == currentFilter }
                    }
                    _uiState.update {
                        it.copy(
                            isLoadingEpisodeStreams = false,
                            episodeAllStreams = allStreams,
                            episodeFilteredStreams = filteredStreams,
                            episodeAvailableAddons = availableAddons,
                            episodeSourceChips = mergeSourceChipStatuses(
                                existing = it.episodeSourceChips,
                                succeededNames = addonStreams.map { group -> group.addonName }
                            ),
                            episodeStreamsError = null
                        )
                    }
                    launchEpisodeDebridPreparationIfNeeded(
                        launched = debridPreparationLaunched,
                        streams = allStreams,
                        season = video.season,
                        episode = video.episode,
                        installedAddonNames = installedAddonNames,
                    ) { debridPreparationLaunched = true }
                    scheduleEpisodeBadgeApplication()
                }

                is NetworkResult.Error -> {
                    _uiState.update {
                        it.copy(
                            isLoadingEpisodeStreams = false,
                            episodeStreamsError = result.message
                        )
                    }
                }

                NetworkResult.Loading -> {
                    _uiState.update { it.copy(isLoadingEpisodeStreams = true) }
                }
            }
        }
        markRemainingEpisodeSourceChipsAsError()
    }
}

private fun PlayerRuntimeController.launchEpisodeDebridPreparationIfNeeded(
    launched: Boolean,
    streams: List<Stream>,
    season: Int?,
    episode: Int?,
    installedAddonNames: Set<String>,
    markLaunched: () -> Unit
) {
    if (launched || streams.none { it.isReadyForDebridPreparation() }) {
        return
    }
    markLaunched()
    scope.launch {
        val playerSettings = playerSettingsDataStore.playerSettings.first()
        directDebridStreamPreparer.prepare(
            streams = streams,
            season = season,
            episode = episode,
            playerSettings = playerSettings,
            installedAddonNames = installedAddonNames,
            nativeVideoId = _uiState.value.episodeStreamsForVideoId ?: currentVideoId
        ) { original, prepared ->
            replacePreparedEpisodeStream(original, prepared)
        }
    }
}

private fun PlayerRuntimeController.replacePreparedEpisodeStream(
    original: Stream,
    prepared: Stream
) {
    _uiState.update { state ->
        val updatedStreams = replacePreparedFlatStreams(
            streams = state.episodeAllStreams,
            original = original,
            prepared = prepared
        )
        if (updatedStreams == state.episodeAllStreams) {
            state
        } else {
            val selectedAddon = state.episodeSelectedAddonFilter
            state.copy(
                episodeAllStreams = updatedStreams,
                episodeFilteredStreams = updatedStreams.filterByAddon(selectedAddon)
            )
        }
    }
}

private fun PlayerRuntimeController.replacePreparedFlatStreams(
    streams: List<Stream>,
    original: Stream,
    prepared: Stream
): List<Stream> {
    if (streams.isEmpty()) return streams
    return directDebridStreamPreparer.replacePreparedStream(
        groups = listOf(
            AddonStreams(
                addonName = "",
                addonLogo = null,
                streams = streams
            )
        ),
        original = original,
        prepared = prepared
    ).firstOrNull()?.streams ?: streams
}

private fun List<Stream>.filterByAddon(addonName: String?): List<Stream> =
    if (addonName == null) {
        this
    } else {
        filter { it.addonName == addonName }
    }

internal fun PlayerRuntimeController.reloadEpisodeStreams() {
    val state = _uiState.value
    val targetVideoId = state.episodeStreamsForVideoId
    val targetVideo = sequenceOf(
        state.episodes.firstOrNull { it.id == targetVideoId },
        state.episodesAll.firstOrNull { it.id == targetVideoId },
        state.episodes.firstOrNull {
            it.season == state.episodeStreamsSeason && it.episode == state.episodeStreamsEpisode
        },
        state.episodesAll.firstOrNull {
            it.season == state.episodeStreamsSeason && it.episode == state.episodeStreamsEpisode
        }
    ).firstOrNull { it != null }

    if (targetVideo != null) {
        loadStreamsForEpisode(video = targetVideo, forceRefresh = true)
    }
}

internal fun PlayerRuntimeController.switchToEpisodeStream(
    stream: Stream,
    forcedTargetVideo: Video? = null,
    isAutoPlay: Boolean = false
) {
    if (!isAutoPlay) cancelNextEpisodeSourceSelection()
    cancelStreamResolution()
    val resolutionOwner = if (isAutoPlay) StreamResolutionOwner.AUTOMATIC_NEXT else StreamResolutionOwner.EPISODE_SOURCES
    _uiState.update {
        it.copy(episodeResolutionFailure = null, episodeFailedStreamKey = null, episodeAttemptedSourceKeys = emptySet())
    }
    if (openExternalStreamInBrowser(stream = stream, owner = resolutionOwner)) {
        return
    }

    if (stream.serverTarget != null && stream.getStreamUrl().isNullOrBlank()) {
        _uiState.update { it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null) }
        launchStreamResolution(resolutionOwner, resolve = { prepareServerStream(stream) }) { prepared ->
            if (prepared != null) {
                switchToEpisodeStream(prepared, forcedTargetVideo, isAutoPlay)
            } else {
                _uiState.update { it.copy(isLoadingEpisodeStreams = false) }
            }
        }
        return
    }

    if (stream.youTubeIdToResolve() != null) {
        _uiState.update { it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null) }
        launchStreamResolution(resolutionOwner, resolve = { resolveYouTubeStream(stream) }) { resolved ->
            if (resolved != null) {
                switchToEpisodeStream(resolved, forcedTargetVideo, isAutoPlay)
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingEpisodeStreams = false,
                        episodeStreamsError = context.getString(com.nuvio.tv.R.string.youtube_resolution_failed)
                    )
                }
            }
        }
        return
    }

    if (stream.isTorrent() || stream.hasPinnedHosterContract()) {
        val resolveSeason = forcedTargetVideo?.season ?: _uiState.value.episodeStreamsSeason ?: currentSeason
        val resolveEpisode = forcedTargetVideo?.episode ?: _uiState.value.episodeStreamsEpisode ?: currentEpisode
        val resolveVideoId = forcedTargetVideo?.id ?: _uiState.value.episodeStreamsForVideoId ?: currentVideoId
        _uiState.update { it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null) }
        launchStreamResolution(resolutionOwner, resolve = { resolveDirectDebridStreamIfNeeded(stream, resolveSeason, resolveEpisode, resolveVideoId) }) { resolved ->
            if (resolved != null && !resolved.getStreamUrl().isNullOrBlank()) {
                switchToEpisodeStream(resolved, forcedTargetVideo, isAutoPlay)
            } else if (resolved != null) {
                _uiState.update { it.copy(isLoadingEpisodeStreams = false,
                    episodeStreamsError = com.nuvio.tv.core.streams.SyclopPlaybackPolicy.BLOCKED_MESSAGE) }
            } else {
                _uiState.update {
                    it.copy(
                        isLoadingEpisodeStreams = false,
                        episodeStreamsError = if (it.episodeResolutionFailure == null)
                            context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url) else null
                    )
                }
            }
        }
        return
    }

    val url = stream.getStreamUrl()
    if (url.isNullOrBlank()) {
        if (stream.isDirectDebrid()) {
            val resolveSeason = forcedTargetVideo?.season ?: _uiState.value.episodeStreamsSeason ?: currentSeason
            val resolveEpisode = forcedTargetVideo?.episode ?: _uiState.value.episodeStreamsEpisode ?: currentEpisode
            val resolveVideoId = forcedTargetVideo?.id ?: _uiState.value.episodeStreamsForVideoId ?: currentVideoId
            _uiState.update { it.copy(isLoadingEpisodeStreams = true, episodeStreamsError = null) }
            launchStreamResolution(resolutionOwner, resolve = { resolveDirectDebridStreamIfNeeded(stream, resolveSeason, resolveEpisode, resolveVideoId) }) { resolved ->
                if (resolved != null && !resolved.getStreamUrl().isNullOrBlank()) {
                    switchToEpisodeStream(resolved, forcedTargetVideo, isAutoPlay)
                } else {
                    _uiState.update {
                        it.copy(
                            isLoadingEpisodeStreams = false,
                            episodeStreamsError = if (it.episodeResolutionFailure == null)
                                context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url) else null
                        )
                    }
                }
            }
            return
        }
        _uiState.update { it.copy(episodeStreamsError = context.getString(com.nuvio.tv.R.string.player_stream_error_invalid_url)) }
        return
    }

    consecutiveAutoPlayCount = nextConsecutiveAutoPlayCount(
        currentCount = consecutiveAutoPlayCount,
        isAutoPlay = isAutoPlay,
    )

    // Stop any active torrent before switching to HTTP stream
    stopTorrentStream()

    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    stillWatchingPromptJob?.cancel()
    stillWatchingPromptJob = null

    flushPlaybackSnapshotForSwitchOrExit()

    // Pause current playback immediately so the old stream doesn't continue
    // playing audio/video in the background while the new episode is being prepared.
    _exoPlayer?.stop()
    cancelAfrPreflight()

    val newHeaders = PlayerMediaSourceFactory.sanitizeHeaders(
        stream.behaviorHints?.proxyHeaders?.request
    )
    val targetVideo = forcedTargetVideo
        ?: _uiState.value.episodes.firstOrNull { it.id == _uiState.value.episodeStreamsForVideoId }

    currentStreamBingeGroup = stream.behaviorHints?.bingeGroup
    currentVideoHash = stream.behaviorHints?.videoHash
    currentVideoSize = stream.behaviorHints?.videoSize
    pendingAddonSubtitleLanguage = null
    pendingAddonSubtitleTrackId = null
    pendingAudioSelectionAfterSubtitleRefresh = null
    attachedAddonSubtitleKeys = emptySet()

    applySelectedStreamState(
        stream = stream,
        url = url,
        headers = newHeaders
    )
    val playbackUrl = currentStreamUrl
    val playbackHeaders = currentHeaders
    val targetVideoId = targetVideo?.id ?: _uiState.value.episodeStreamsForVideoId ?: currentVideoId
    // Do not persist an episode switch under the outgoing episode's reuse key.
    if (targetVideoId == currentVideoId) {
        persistSelectedStreamForReuse(stream = stream, url = playbackUrl, headers = playbackHeaders)
    }
    persistedTrackPreference = null
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    hasRetriedCurrentStreamAfter416 = false
    resetErrorRetryState()
    resetSubtitleDelayIfVideoChanges(targetVideoId)
    currentVideoId = targetVideoId
    currentSeason = if (targetVideo != null) targetVideo.season else _uiState.value.episodeStreamsSeason ?: currentSeason
    currentEpisode = targetVideo?.episode ?: _uiState.value.episodeStreamsEpisode ?: currentEpisode
    currentEpisodeTitle = targetVideo?.title ?: _uiState.value.episodeStreamsTitle ?: currentEpisodeTitle
    // Until the new file loads, MPV keeps reporting the old one, which is often at its end.
    hasRenderedFirstFrame = false
    mpvView?.markMediaRequested(playbackUrl)
    endDetectionArmed = false
    mpvEofSeenClear = false
    currentTraktEpisodeMapping = null
    currentTraktEpisodeMappingKey = null
    lastSavedPosition = 0L

    _uiState.update {
        it.clearFrameRateDetection().copy(
            isBuffering = true,
            error = null,
            currentSeason = currentSeason,
            currentEpisode = currentEpisode,
            currentVideoId = currentVideoId,
            currentEpisodeTitle = currentEpisodeTitle,
            currentStreamName = stream.name ?: stream.addonName,
            currentStreamUrl = playbackUrl,
            currentStreamInfoHash = stream.infoHash ?: stream.clientResolve?.infoHash,
            currentStreamFileIdx = stream.clientResolve?.fileIdx,
            currentStreamAddonName = stream.addonName,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            selectedAudioTrackIndex = -1,
            selectedSubtitleTrackIndex = -1,
            chapters = emptyList(),
            showChaptersPanel = false,
            showEpisodesPanel = false,
            showEpisodeStreams = false,
            isLoadingEpisodeStreams = false,
            episodeStreamsError = null,
            episodeResolutionFailure = null,
            episodeFailedStreamKey = null,
            episodeAttemptedSourceKeys = emptySet(),
            sourceResolutionFailure = null,
            sourceFailedStreamKey = null,
            isTorrentStream = false,

            parentalWarnings = emptyList(),
            showParentalGuide = false,
            parentalGuideHasShown = false,

            activeSkipInterval = null,
            skipIntervalDismissed = false,
            postPlayMode = null,
            postPlayDismissedForCurrentEpisode = true,
            playbackEnded = false,
            isNextEpisodeMetadataResolved = false,
        )
    }
    showStreamSourceIndicator(stream)
    recomputeNextEpisode(resetVisibility = true)

    updateEpisodeDescription()

    playbackStartedForParentalGuide = false
    skipIntervals = emptyList()
    skipIntroFetchedKey = null
    lastActiveSkipType = null
    autoSkippedIntervalKeys.clear()

    fetchParentalGuide(contentId, contentType, currentSeason, currentEpisode)
    fetchSkipIntervals(contentId, currentSeason, currentEpisode)

    queuePlaybackRawEventLine(
        "LINK_SELECTED: source=in_player_source host=${playbackUrl.safeStreamTraceHost()} " +
            "streamName=${stream.name} addon=${stream.addonName} " +
            "contentId=${contentId ?: "n/a"} videoId=${currentVideoId ?: "n/a"} " +
            "S${currentSeason ?: "-"}E${currentEpisode ?: "-"} torrent=false"
    )
    preparePlaybackBeforeStart(
        url = playbackUrl,
        headers = playbackHeaders,
        loadSavedProgress = true
    )
}

private fun String.safeStreamTraceHost(): String {
    return runCatching {
        Uri.parse(this).host ?: substringBefore("://").takeIf { it.isNotBlank() } ?: "unknown"
    }.getOrDefault("unknown")
}

private fun PlayerRuntimeController.resetSubtitleDelayIfVideoChanges(videoId: String?) {
    if (videoId == currentVideoId) return
    subtitleDelayUs.set(0L)
    _uiState.update { it.copy(subtitleDelayMs = 0) }
}

/**
 * Shared episode stream setup used by both torrent and HTTP episode switching.
 */
private fun PlayerRuntimeController.switchToEpisodeStreamCommon(
    stream: Stream,
    forcedTargetVideo: Video? = null
) {
    episodeStreamsScope?.cancel()
    episodeStreamsScope = null
    episodeStreamsJob = null
    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = null
    stillWatchingPromptJob?.cancel()
    stillWatchingPromptJob = null
    streamRepository.setLocalPluginSearchPaused(true)
    flushPlaybackSnapshotForSwitchOrExit()

    val targetVideo = forcedTargetVideo
        ?: _uiState.value.episodes.firstOrNull { it.id == _uiState.value.episodeStreamsForVideoId }

    resetLoadingOverlayForNewStream()
    releasePlayer(flushPlaybackState = false)

    applyStreamMetadata(stream)
    currentFilename = stream.behaviorHints?.filename

    persistedTrackPreference = null
    subtitleDisabledByPersistedPreference = false
    subtitleAddonRestoredByPersistedPreference = false
    pendingRestoredAddonSubtitle = null
    // Reset stream-state error flags for the new stream.
    hasRetriedCurrentStreamAfter416 = false
    hasRetriedCurrentStreamAfterUnexpectedNpe = false
    hasRetriedCurrentStreamAfterMediaPeriodHolderCrash = false

    val targetVideoId = targetVideo?.id ?: _uiState.value.episodeStreamsForVideoId ?: currentVideoId
    resetSubtitleDelayIfVideoChanges(targetVideoId)
    currentVideoId = targetVideoId
    currentSeason = targetVideo?.season ?: _uiState.value.episodeStreamsSeason ?: currentSeason
    currentEpisode = targetVideo?.episode ?: _uiState.value.episodeStreamsEpisode ?: currentEpisode
    currentEpisodeTitle = targetVideo?.title ?: _uiState.value.episodeStreamsTitle ?: currentEpisodeTitle
    refreshScrobbleItem()

    lastSavedPosition = 0L
    _exoPlayer?.stop()
    resetLoadingOverlayForNewStream()

    _uiState.update {
        it.clearFrameRateDetection().copy(
            isBuffering = true,
            error = null,
            currentSeason = currentSeason,
            currentEpisode = currentEpisode,
            currentEpisodeTitle = currentEpisodeTitle,
            currentStreamName = stream.name ?: stream.addonName,
            currentStreamUrl = "",
            currentStreamInfoHash = stream.infoHash ?: stream.clientResolve?.infoHash,
            currentStreamFileIdx = stream.clientResolve?.fileIdx,
            currentStreamAddonName = stream.addonName,
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            selectedAudioTrackIndex = -1,
            selectedSubtitleTrackIndex = -1,
            chapters = emptyList(),
            showChaptersPanel = false,
            showEpisodesPanel = false,
            showEpisodeStreams = false,
            isLoadingEpisodeStreams = false,
            episodeStreamsError = null,
            episodeResolutionFailure = null,
            episodeFailedStreamKey = null,
            episodeAttemptedSourceKeys = emptySet(),
            sourceResolutionFailure = null,
            sourceFailedStreamKey = null,
            isTorrentStream = true,

            parentalWarnings = emptyList(),
            showParentalGuide = false,
            parentalGuideHasShown = false,

            activeSkipInterval = null,
            skipIntervalDismissed = false,
            postPlayMode = null,
            postPlayDismissedForCurrentEpisode = true,
            playbackEnded = false,
            isNextEpisodeMetadataResolved = false,
        )
    }
    showStreamSourceIndicator(stream)
    recomputeNextEpisode(resetVisibility = true)
    updateEpisodeDescription()
    refreshSubtitlesForCurrentEpisode()

    playbackStartedForParentalGuide = false
    skipIntervals = emptyList()
    skipIntroFetchedKey = null
    lastActiveSkipType = null
    autoSkippedIntervalKeys.clear()

    fetchParentalGuide(contentId, contentType, currentSeason, currentEpisode)
    fetchSkipIntervals(contentId, currentSeason, currentEpisode)
}

internal fun PlayerRuntimeController.showEpisodeStreamPicker(video: Video, forceRefresh: Boolean = true) {
    _uiState.update {
        val targetChanged = it.episodeStreamsForVideoId != video.id ||
            it.episodeStreamsSeason != video.season || it.episodeStreamsEpisode != video.episode
        it.copy(
            showEpisodesPanel = true,
            showEpisodeStreams = true,
            showSourcesPanel = false,
            showControls = true,
            showAudioOverlay = false,
            showSubtitleOverlay = false,
            showSubtitleStylePanel = false,
            showSubtitleTimingDialog = false,
            showSpeedDialog = false,
            showMoreDialog = false,
            episodesSelectedSeason = video.season ?: it.episodesSelectedSeason,
            episodeStreamsForVideoId = video.id,
            episodeStreamsSeason = video.season,
            episodeStreamsEpisode = video.episode,
            episodeStreamsTitle = video.title,
            episodeAllStreams = if (targetChanged) emptyList() else it.episodeAllStreams,
            episodeFilteredStreams = if (targetChanged) emptyList() else it.episodeFilteredStreams,
            episodeAvailableAddons = if (targetChanged) emptyList() else it.episodeAvailableAddons,
            episodeSourceChips = if (targetChanged) emptyList() else it.episodeSourceChips,
            episodeResolutionFailure = if (targetChanged) null else it.episodeResolutionFailure,
            episodeFailedStreamKey = if (targetChanged) null else it.episodeFailedStreamKey,
            episodeAttemptedSourceKeys = if (targetChanged) emptySet() else it.episodeAttemptedSourceKeys
        )
    }
    loadEpisodesIfNeeded()
    loadStreamsForEpisode(video = video, forceRefresh = forceRefresh)
}

internal suspend fun PlayerRuntimeController.resolveYouTubeStream(stream: Stream): Stream? {
    recordLoadingDiagnosticEvent(
        phase = "resolving_youtube",
        message = context.getString(com.nuvio.tv.R.string.youtube_resolving_stream),
        detail = stream.addonName
    )
    val resolved = youTubeStreamResolver.resolve(stream)
    recordLoadingDiagnosticEvent(
        phase = if (resolved != null) "resolving_youtube_done" else "resolving_youtube_failed",
        message = context.getString(com.nuvio.tv.R.string.youtube_resolving_stream),
        detail = stream.addonName
    )
    return resolved
}

internal suspend fun PlayerRuntimeController.resolveDirectDebridStreamIfNeeded(
    stream: Stream,
    season: Int?,
    episode: Int?,
    nativeVideoId: String? = currentVideoId
): Stream? {
    val owner = streamResolutionOwner
    val target = streamResolutionTarget(owner)
    val attempt = resolveDirectDebridStreamAttempt(stream, season, episode, nativeVideoId)
    currentCoroutineContext().ensureActive()
    if (owner == StreamResolutionOwner.CURRENT_SOURCES || owner == StreamResolutionOwner.EPISODE_SOURCES) {
        if (streamResolutionOwner != owner || streamResolutionTarget(owner) != target) {
            throw CancellationException("Source selection changed")
        }
        val failure = attempt.failure.recoveryFailure()
        if (failure != null) _uiState.update {
            if (owner == StreamResolutionOwner.CURRENT_SOURCES) {
                it.copy(sourceResolutionFailure = failure, sourceFailedStreamKey = stream.automaticSourceIdentity(),
                    sourceStreamsError = null)
            } else {
                it.copy(episodeResolutionFailure = failure, episodeFailedStreamKey = stream.automaticSourceIdentity(),
                    episodeStreamsError = null)
            }
        }
    }
    return attempt.playback
}

private fun PlayerRuntimeController.streamResolutionTarget(owner: StreamResolutionOwner?): Triple<String?, Int?, Int?> =
    if (owner == StreamResolutionOwner.EPISODE_SOURCES) {
        val state = _uiState.value
        Triple(state.episodeStreamsForVideoId, state.episodeStreamsSeason, state.episodeStreamsEpisode)
    } else {
        Triple(currentVideoId ?: contentId, currentSeason, currentEpisode)
    }

private suspend fun PlayerRuntimeController.resolveDirectDebridStreamAttempt(
    stream: Stream,
    season: Int?,
    episode: Int?,
    nativeVideoId: String?
): AutomaticStreamAttempt<Stream> {
    recordLoadingDiagnosticEvent(
        phase = "resolving_debrid",
        message = context.getString(com.nuvio.tv.R.string.player_loading_preparing),
        detail = stream.addonName
    )
    return when (val result = directDebridResolver.resolveToPlayableStream(stream, season, episode,
        nativeVideoId = nativeVideoId, nativeMediaType = contentType, onProviderAttempt = { providerId ->
        recordLoadingDiagnosticEvent(phase = "resolving_debrid",
            message = context.getString(com.nuvio.tv.R.string.syclop_debrid_trying_service,
                com.nuvio.tv.core.debrid.DebridProviders.displayName(providerId)))
    })) {
        is DirectDebridPlayableResult.Failure -> {
            recordLoadingDiagnosticEvent(
                phase = "resolving_debrid_failed",
                message = result.detail.localizedMessage(context.resources),
                detail = result.detail.reason.name
            )
            AutomaticStreamAttempt(failure = DirectDebridResolveResult.Failure(result.detail))
        }
        is DirectDebridPlayableResult.Success -> {
            recordLoadingDiagnosticEvent(
                phase = "resolving_debrid_done",
                message = context.getString(com.nuvio.tv.R.string.player_loading_preparing),
                detail = stream.addonName
            )
            AutomaticStreamAttempt(playback = result.stream)
        }
        DirectDebridPlayableResult.NotCached -> {
            recordLoadingDiagnosticEvent(
                phase = "resolving_debrid_failed",
                message = context.getString(com.nuvio.tv.R.string.syclop_debrid_not_ready),
                detail = "NotReady"
            )
            AutomaticStreamAttempt(failure = DirectDebridResolveResult.NotCached)
        }
        DirectDebridPlayableResult.MissingApiKey,
        DirectDebridPlayableResult.Stale,
        DirectDebridPlayableResult.Error -> {
            recordLoadingDiagnosticEvent(
                phase = "resolving_debrid_failed",
                message = context.getString(com.nuvio.tv.R.string.player_loading_preparing),
                detail = result.javaClass.simpleName
            )
            AutomaticStreamAttempt(failure = when (result) {
                DirectDebridPlayableResult.MissingApiKey -> DirectDebridResolveResult.MissingApiKey
                DirectDebridPlayableResult.Error -> DirectDebridResolveResult.Error
                else -> null
            })
        }
    }
}

/**
 * Starts fetching addon streams for the next episode in the background.
 * Results are stored in [StreamSearchSessionCache] so that the subsequent
 * [playNextEpisode] call hits the cache and plays instantly.
 */
internal fun PlayerRuntimeController.preloadNextEpisodeSources() {
    if (nextEpisodePreloadTriggered) return
    val nextVideo = nextEpisodeVideo ?: return
    val type = contentType ?: return
    val nextInfo = _uiState.value.nextEpisode ?: return
    if (!nextInfo.hasAired) return

    nextEpisodePreloadTriggered = true
    nextEpisodePreloadJob?.cancel()
    nextEpisodePreloadJob = scope.launch {
        Log.d(PlayerRuntimeController.TAG, "Preloading sources for next episode: S${nextVideo.season}E${nextVideo.episode}")
        streamRepository.getStreamsFromAllAddons(
            type = type,
            videoId = nextVideo.id,
            season = nextVideo.season,
            episode = nextVideo.episode
        ).collect { /* results cached by StreamSearchSessionCache */ }
    }
}

internal fun PlayerRuntimeController.cancelNextEpisodePreload() {
    nextEpisodePreloadJob?.cancel()
    nextEpisodePreloadJob = null
    nextEpisodePreloadTriggered = false
}

internal fun PlayerRuntimeController.cancelNextEpisodeSourceSelection() {
    val job = nextEpisodeAutoPlayJob ?: return
    if (nextEpisodeAutoPlayJob !== job) return
    nextEpisodeAutoPlayJob = null
    _uiState.update { it.copy(postPlayMode = null, postPlayDismissedForCurrentEpisode = true) }
    job.cancel()
}

internal fun PlayerRuntimeController.playNextEpisode(userInitiated: Boolean = false) {
    if (isPartyControlLocked) {
        if (userInitiated) partyBlocksControl()
        return
    }
    val nextVideo = nextEpisodeVideo ?: return
    val type = contentType ?: return
    nextEpisodePreloadTriggered = false

    val state = _uiState.value
    val nextInfo = state.nextEpisode ?: return
    if (!nextInfo.hasAired || (nextInfo.released.isNullOrBlank() && nextInfo.available == false)) {
        return
    }
    val activeAutoPlay = state.postPlayMode as? PostPlayMode.AutoPlay
    if (activeAutoPlay != null &&
        (activeAutoPlay.searching || activeAutoPlay.countdownSec != null)
    ) {
        return
    }

    if (!state.playbackEnded) suppressPlaybackCleanup()
    if (type.equals("cloud", ignoreCase = true)) {
        playNextCloudLibraryFile(nextVideo = nextVideo, userInitiated = userInitiated)
        return
    }

    val episodeForMode = state.nextEpisode ?: nextInfo
    _uiState.update {
        it.copy(
            postPlayMode = PostPlayMode.AutoPlay(
                nextEpisode = episodeForMode,
                searching = true,
            ),
            playbackEnded = false,
        )
    }

    nextEpisodeAutoPlayJob?.cancel()
    val pickerTarget = Triple(state.episodeStreamsForVideoId, state.episodeStreamsSeason, state.episodeStreamsEpisode)
    val nextTarget = Triple(nextVideo.id, nextVideo.season, nextVideo.episode)
    val autoPlayJob = scope.launch(start = CoroutineStart.LAZY) {
        val requestJob = currentCoroutineContext().job
        val startingVideoId = currentVideoId
        fun accountOrigin() = debridSettingsDataStore?.let {
            ServicePlaybackOrigin(it.activeProfileId.value, it.activeProfileSelectionRevision, it.activeCredentialRevision)
        }
        val account = accountOrigin()
        fun playbackContextIsCurrent() = isActive && currentVideoId == startingVideoId &&
            Triple(nextEpisodeVideo?.id, nextEpisodeVideo?.season, nextEpisodeVideo?.episode) == nextTarget &&
            accountOrigin() == account && (account == null || account.profileId == profileId && account.accountRevision >= 0L)
        fun isCurrent() = playbackContextIsCurrent() && nextEpisodeAutoPlayJob === requestJob &&
            _uiState.value.let { Triple(it.episodeStreamsForVideoId, it.episodeStreamsSeason, it.episodeStreamsEpisode) == pickerTarget }
        val attemptedSourceKeys = linkedSetOf<String>()
        var lastAttemptedSourceKey: String? = null
        fun openRecoveryPicker(failure: DirectDebridFailure?, forceRefresh: Boolean) {
            if (!isCurrent()) return
            _uiState.update { it.copy(postPlayMode = null, postPlayDismissedForCurrentEpisode = true) }
            if (nextEpisodeAutoPlayJob !== requestJob) return
            nextEpisodeAutoPlayJob = null
            showEpisodeStreamPicker(video = nextVideo, forceRefresh = forceRefresh)
            val attempted = attemptedSourceKeys.toSet()
            _uiState.update { current ->
                if (playbackContextIsCurrent() && nextEpisodeAutoPlayJob == null &&
                    Triple(current.episodeStreamsForVideoId, current.episodeStreamsSeason, current.episodeStreamsEpisode) == nextTarget) {
                    current.copy(episodeResolutionFailure = failure.takeIf { attempted.isNotEmpty() },
                        episodeFailedStreamKey = lastAttemptedSourceKey, episodeAttemptedSourceKeys = attempted,
                        episodeStreamsError = if (attempted.isNotEmpty() && failure != null) null else current.episodeStreamsError)
                } else current
            }
        }
        try {
            streamRepository.setLocalPluginSearchPaused(false)
            val playerSettings = playerSettingsDataStore.playerSettings.first()
            if (!isCurrent()) {
                if (nextEpisodeAutoPlayJob === requestJob) _uiState.update { it.copy(postPlayMode = null) }
                return@launch
            }
            val shouldAutoSelectInManualMode =
                playerSettings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL &&
                    (
                        playerSettings.streamAutoPlayNextEpisodeEnabled ||
                            playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode
                        )
            val bingeGroupOnlyManualMode =
                shouldAutoSelectInManualMode &&
                    (!playerSettings.streamAutoPlayNextEpisodeEnabled ||
                        !playerSettings.streamAutoPlayNextEpisodeFallbackEnabled) &&
                    playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode
            if (playerSettings.streamAutoPlayMode == StreamAutoPlayMode.MANUAL && !shouldAutoSelectInManualMode) {
                openRecoveryPicker(failure = null, forceRefresh = true)
                return@launch
            }

            val installedAddons = streamAddonsFor(nextVideo.id)
            val installedAddonOrder = installedAddons.map { it.displayName }
            val preferredServerNames = serverStreams.preferredSourceNames(type, nextVideo.id)
            val sourceSettings = debridSettingsDataStore?.settings?.first()

            fun rankCandidates(streams: List<Stream>): List<Stream> = sourceSettings?.let { settings ->
                debridStreamPresentation?.rankAll(streams, settings, enforceLimits = false,
                    episodeRequest = true)
            } ?: streams

            val effectiveMode = if (shouldAutoSelectInManualMode) {
                StreamAutoPlayMode.FIRST_STREAM
            } else {
                playerSettings.streamAutoPlayMode
            }
            val effectiveSource = if (shouldAutoSelectInManualMode) {
                StreamAutoPlaySource.ALL_SOURCES
            } else {
                playerSettings.streamAutoPlaySource
            }
            val effectiveSelectedAddons = if (shouldAutoSelectInManualMode) {
                emptySet()
            } else {
                playerSettings.streamAutoPlaySelectedAddons
            }
            val effectiveSelectedPlugins = if (shouldAutoSelectInManualMode) {
                emptySet()
            } else {
                playerSettings.streamAutoPlaySelectedPlugins
            }
            val effectiveRegex = if (shouldAutoSelectInManualMode) {
                ""
            } else {
                playerSettings.streamAutoPlayRegex
            }
            var selectedStream: Stream? = null
            var lastSuccessData: List<AddonStreams>? = null
            var autoSelectTriggered = false
            var timeoutElapsed = false
            var lastError: NetworkResult.Error? = null
            // Completed as soon as a stream is selected or the addon search
            // finishes, so the waiting code below resumes without polling.
            val searchSettled = CompletableDeferred<Unit>()

            fun orderedSources(data: List<AddonStreams>): List<Stream> =
                StreamAutoPlaySelector.orderAddonStreams(data, installedAddonOrder, preferredServerNames)
                    .flatMap { it.streams }

            fun selectStreams(streams: List<Stream>, bingeGroupOnly: Boolean = bingeGroupOnlyManualMode): Sequence<Stream> =
                StreamAutoPlaySelector.selectAutoPlayCandidates(
                    streams = streams,
                    mode = effectiveMode,
                    regexPattern = effectiveRegex,
                    source = effectiveSource,
                    installedAddonNames = installedAddonOrder.toSet(),
                    selectedAddons = effectiveSelectedAddons,
                    selectedPlugins = effectiveSelectedPlugins,
                    preferredBingeGroup = if (playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode) {
                        currentStreamBingeGroup
                    } else {
                        null
                    },
                    preferBingeGroupInSelection = playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode,
                    bingeGroupOnly = bingeGroupOnly
                )

            fun selectStream(streams: List<Stream>, bingeGroupOnly: Boolean = bingeGroupOnlyManualMode): Stream? =
                selectStreams(streams, bingeGroupOnly).firstOrNull()

            fun trySelectStream(data: List<AddonStreams>): Stream? = selectStream(rankCandidates(orderedSources(data)))

            fun tryBingeGroupOnly(data: List<AddonStreams>): Stream? {
                if (currentStreamBingeGroup == null || !playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode) return null
                val allStreams = orderedSources(data)
                // Early: binge group + filename match (most precise)
                val nextFilename = com.nuvio.tv.core.player.FilenameEpisodeMatcher.buildNextFilename(
                    filename = currentFilename.orEmpty(),
                    currentSeason = _uiState.value.currentSeason,
                    currentEpisode = _uiState.value.currentEpisode ?: 0,
                    nextSeason = nextVideo.season,
                    nextEpisode = nextVideo.episode ?: 0
                ) ?: currentFilename?.takeIf { it.isNotBlank() }
                if (nextFilename != null) {
                    val bingeAndFilename = rankCandidates(allStreams.filter { stream ->
                        !stream.isExternal() &&
                            stream.behaviorHints?.bingeGroup == currentStreamBingeGroup &&
                            com.nuvio.tv.core.player.FilenameEpisodeMatcher.matches(
                                stream.behaviorHints?.filename, nextFilename
                            )
                    }).firstOrNull()
                    if (bingeAndFilename != null) return bingeAndFilename
                }
                // Early fallback: binge group alone
                return selectStream(rankCandidates(allStreams), bingeGroupOnly = true)
            }

            fun tryFilenameOnly(data: List<AddonStreams>): Stream? {
                if (bingeGroupOnlyManualMode) return null
                val nextFilename = com.nuvio.tv.core.player.FilenameEpisodeMatcher.buildNextFilename(
                    filename = currentFilename.orEmpty(),
                    currentSeason = _uiState.value.currentSeason,
                    currentEpisode = _uiState.value.currentEpisode ?: 0,
                    nextSeason = nextVideo.season,
                    nextEpisode = nextVideo.episode ?: 0
                ) ?: currentFilename?.takeIf { it.isNotBlank() }
                    ?: return null
                return rankCandidates(orderedSources(data).filter { stream ->
                    !stream.isExternal() &&
                        com.nuvio.tv.core.player.FilenameEpisodeMatcher.matches(
                            stream.behaviorHints?.filename, nextFilename
                        )
                }).firstOrNull()
            }

            fun recordSelection(candidate: Stream) {
                autoSelectTriggered = true
                selectedStream = candidate
                searchSettled.complete(Unit)
            }

            val timeoutSeconds = playerSettings.streamAutoPlayTimeoutSeconds

            val innerJob = launch {
                streamRepository.getStreamsFromAllAddons(
                    type = type,
                    videoId = nextVideo.id,
                    season = nextVideo.season,
                    episode = nextVideo.episode
                ).collect { result ->
                    when (result) {
                        is NetworkResult.Success -> {
                            lastSuccessData = result.data
                            if (!autoSelectTriggered) {
                                val candidate = when {
                                    timeoutElapsed -> trySelectStream(result.data)
                                    playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode ->
                                        tryBingeGroupOnly(result.data)
                                    else -> null
                                }
                                if (candidate != null) recordSelection(candidate)
                            }
                        }
                        is NetworkResult.Error -> lastError = result
                        NetworkResult.Loading -> Unit
                    }
                }
                // Every addon has responded: take whatever matched, then settle so
                // the waiting code below resumes even if nothing was selected.
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { data -> trySelectStream(data)?.let { recordSelection(it) } }
                }
                searchSettled.complete(Unit)
            }

            val timeoutMs = timeoutSeconds * 1_000L
            if (PlayerSettings.isBoundedTimeout(timeoutSeconds)) {
                // Wait for the timeout, resuming as soon as a stream is settled.
                withTimeoutOrNull(timeoutMs) { searchSettled.await() }
                timeoutElapsed = true
                if (!autoSelectTriggered) {
                    // Filename match before full select — same release, any binge group.
                    lastSuccessData?.let { tryFilenameOnly(it)?.let { s -> recordSelection(s) } }
                }
                if (!autoSelectTriggered) {
                    val data = lastSuccessData
                    if (data != null) {
                        trySelectStream(data)?.let { recordSelection(it) }
                    } else {
                        withTimeoutOrNull(timeoutMs) { searchSettled.await() }
                        if (!autoSelectTriggered) {
                            lastSuccessData?.let { tryFilenameOnly(it)?.let { s -> recordSelection(s) } }
                        }
                        if (!autoSelectTriggered) {
                            lastSuccessData?.let { trySelectStream(it)?.let { s -> recordSelection(s) } }
                        }
                    }
                }
                innerJob.cancel()
            } else if (timeoutSeconds == 0) {
                timeoutElapsed = true
                withTimeoutOrNull(NEXT_EPISODE_HARD_TIMEOUT_MS) { searchSettled.await() }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { tryFilenameOnly(it)?.let { s -> recordSelection(s) } }
                }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { data -> trySelectStream(data)?.let { recordSelection(it) } }
                }
                innerJob.cancel()
            } else {
                withTimeoutOrNull(NEXT_EPISODE_HARD_TIMEOUT_MS) { searchSettled.await() }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { tryFilenameOnly(it)?.let { s -> recordSelection(s) } }
                }
                if (!autoSelectTriggered) {
                    lastSuccessData?.let { data -> trySelectStream(data)?.let { recordSelection(it) } }
                }
                innerJob.cancel()
            }

            val outcome = selectedStream?.let {
                resolveAutomaticStreamFallback(
                    initial = it,
                    ranked = rankCandidates(lastSuccessData?.let(::orderedSources).orEmpty()),
                    eligible = { candidate -> !candidate.isExternal() },
                    selectCandidates = { remaining -> selectStreams(remaining) },
                    isCurrent = ::isCurrent
                ) { candidate ->
                    val identity = candidate.automaticSourceIdentity()
                    lastAttemptedSourceKey = identity
                    attemptedSourceKeys += identity
                    resolveDirectDebridStreamAttempt(candidate, nextVideo.season, nextVideo.episode, nextVideo.id)
                }
            }
            val streamToPlay = outcome?.playback
            if (streamToPlay != null && isCurrent()) {
                val sourceName = (streamToPlay.name?.takeIf { it.isNotBlank() } ?: streamToPlay.addonName).trim()
                for (remaining in 3 downTo 1) {
                    if (!isCurrent()) break
                    _uiState.update { current ->
                        val episodeForMode = current.nextEpisode ?: nextInfo
                        current.copy(
                            postPlayMode = PostPlayMode.AutoPlay(
                                nextEpisode = episodeForMode,
                                searching = false,
                                sourceName = sourceName,
                                countdownSec = remaining,
                            ),
                        )
                    }
                    delay(1000)
                }
                if (!isCurrent()) return@launch
                _uiState.update {
                    it.copy(
                        postPlayMode = null,
                        postPlayDismissedForCurrentEpisode = true,
                        playbackEnded = false,
                    )
                }
                if (isCurrent()) {
                    nextEpisodeAutoPlayJob = null
                    switchToEpisodeStream(
                        stream = streamToPlay,
                        forcedTargetVideo = nextVideo,
                        isAutoPlay = !userInitiated
                    )
                }
            } else {
                openRecoveryPicker((outcome?.failure).recoveryFailure(),
                    forceRefresh = lastError != null || selectedStream != null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            openRecoveryPicker(DirectDebridResolveResult.Error.recoveryFailure(), forceRefresh = false)
        } finally {
            if (nextEpisodeAutoPlayJob === requestJob) {
                nextEpisodeAutoPlayJob = null
                _uiState.update { it.copy(postPlayMode = null) }
            }
        }
    }
    nextEpisodeAutoPlayJob = autoPlayJob
    autoPlayJob.start()
}

private fun PlayerRuntimeController.playNextCloudLibraryFile(
    nextVideo: Video,
    userInitiated: Boolean
) {
    val playbackContext = cloudPlaybackContext ?: return
    val nextFile = playbackContext.nextFile ?: return
    val nextInfo = _uiState.value.nextEpisode ?: return
    _uiState.update {
        it.copy(postPlayMode = PostPlayMode.AutoPlay(nextEpisode = nextInfo, searching = true))
    }

    nextEpisodeAutoPlayJob?.cancel()
    nextEpisodeAutoPlayJob = scope.launch {
        try {
            when (val result = withTimeoutOrNull(CLOUD_LIBRARY_AUTO_NEXT_TIMEOUT_MS) {
                cloudLibraryRepository.resolvePlayback(playbackContext.item, nextFile)
            }) {
                is com.nuvio.tv.core.cloud.CloudLibraryPlaybackResult.Success -> {
                    val filename = result.filename ?: nextFile.name
                    val stream = Stream(
                        name = playbackContext.item.providerName,
                        title = filename,
                        description = playbackContext.item.name,
                        url = result.url,
                        ytId = null,
                        infoHash = null,
                        fileIdx = null,
                        externalUrl = null,
                        behaviorHints = com.nuvio.tv.domain.model.StreamBehaviorHints(
                            notWebReady = null,
                            bingeGroup = null,
                            countryWhitelist = null,
                            proxyHeaders = null,
                            videoSize = result.videoSizeBytes ?: nextFile.sizeBytes,
                            filename = filename
                        ),
                        addonName = playbackContext.item.providerName,
                        addonLogo = null
                    )
                    val advancedContext = playbackContext.advanceTo(nextFile)
                    cloudSessionToken?.let { cloudPlaybackSessionStore.update(it, advancedContext) }
                    cloudPlaybackContext = advancedContext
                    _uiState.update { it.copy(title = filename) }
                    switchToEpisodeStream(
                        stream = stream,
                        forcedTargetVideo = nextVideo,
                        isAutoPlay = !userInitiated
                    )
                }
                else -> {
                    _uiState.update {
                        it.copy(
                            postPlayMode = null,
                            postPlayDismissedForCurrentEpisode = true,
                            error = context.getString(com.nuvio.tv.R.string.cloud_library_play_failed)
                        )
                    }
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            _uiState.update {
                it.copy(
                    postPlayMode = null,
                    postPlayDismissedForCurrentEpisode = true,
                    error = context.getString(com.nuvio.tv.R.string.cloud_library_play_failed)
                )
            }
        }
    }
}
