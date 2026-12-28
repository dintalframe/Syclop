package com.nuvio.tv.ui.screens.stream

import android.content.Context
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.DirectDebridFailure
import com.nuvio.tv.core.debrid.recoveryFailure
import com.nuvio.tv.core.player.automaticSourceIdentity
import com.nuvio.tv.core.debrid.DirectDebridResolveResult
import com.nuvio.tv.core.debrid.DirectDebridResolver
import com.nuvio.tv.core.debrid.DirectDebridStreamPreparer
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.torrent.TorrentSettings
import com.nuvio.tv.core.torrent.TorrentService
import com.nuvio.tv.core.torrent.TorrentState
import com.nuvio.tv.core.player.StreamAutoPlayPolicy
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.core.tracking.TrackingMediaKind
import com.nuvio.tv.core.tracking.TrackingMediaReference
import com.nuvio.tv.core.tracking.TrackingScrobbleAction
import com.nuvio.tv.core.tracking.TrackingScrobbleCoordinator
import com.nuvio.tv.core.tracking.TrackingScrobbleEvent
import com.nuvio.tv.core.tracking.buildTrackingMediaReference
import com.nuvio.tv.core.util.parseRuntimeMinutes
import com.nuvio.tv.core.streams.StreamBadgePresentation
import com.nuvio.tv.core.streams.SOURCE_STREAM_PAGE_SIZE
import com.nuvio.tv.core.streams.sourceStreamPage
import com.nuvio.tv.core.streams.SourceStreamBadgeWork
import com.nuvio.tv.core.streams.YouTubeStreamResolver
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.StreamLinkCacheDataStore
import com.nuvio.tv.data.local.BingeGroupCacheDataStore
import com.nuvio.tv.data.mediaserver.ServerPlayback
import com.nuvio.tv.data.mediaserver.ServerPlaybackTarget
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.data.mediaserver.serverPlaybackMessageRes
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.SourceConfigurationChangedException
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.sourceChipsForGroups
import com.nuvio.tv.ui.screens.player.StreamSidecarSubtitles
import com.nuvio.tv.ui.util.localizedGenreLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

private const val TAG = "StreamScreenViewModel"
private const val DIRECT_AUTOPLAY_HARD_TIMEOUT_MS = 60_000L
private const val SELECTED_SOURCE_FACTS_TIMEOUT_MS = 4_500L

@HiltViewModel
class StreamScreenViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val streamRepository: StreamRepository,
    private val addonRepository: AddonRepository,
    private val pluginManager: PluginManager,
    private val metaRepository: MetaRepository,
    private val playerSettingsDataStore: PlayerSettingsDataStore,
    private val streamLinkCacheDataStore: StreamLinkCacheDataStore,
    private val streamBadgePresentation: StreamBadgePresentation,
    streamBadgeSettingsDataStore: StreamBadgeSettingsDataStore,
    private val bingeGroupCacheDataStore: BingeGroupCacheDataStore,
    private val torrentSettings: TorrentSettings,
    private val watchProgressRepository: WatchProgressRepository,
    private val trackingScrobbleCoordinator: TrackingScrobbleCoordinator,
    private val directDebridResolver: DirectDebridResolver,
    private val directDebridStreamPreparer: DirectDebridStreamPreparer,
    private val debridStreamPresentation: DebridStreamPresentation,
    private val bitrateMetadata: com.nuvio.tv.core.debrid.DebridBitrateMetadataService,
    private val selectedSourceFacts: com.nuvio.tv.core.mediafacts.SelectedSourceFactsService,
    private val bitrateSettingsStore: com.nuvio.tv.data.local.DebridSettingsDataStore,
    private val youTubeStreamResolver: YouTubeStreamResolver,
    private val externalPlaybackTracker: com.nuvio.tv.core.player.ExternalPlaybackTracker,
    private val subtitleRepository: com.nuvio.tv.domain.repository.SubtitleRepository,
    private val subtitleFileCache: com.nuvio.tv.core.player.SubtitleFileCache,
    private val torrentService: TorrentService,
    private val serverStreams: ServerStreams,
    private val serverPlayback: ServerPlayback,
    party: com.nuvio.tv.core.party.PartyRepository,
    profileManager: com.nuvio.tv.core.profile.ProfileManager,
    savedStateHandle: SavedStateHandle
) : ViewModel() {
    private val navigationState = savedStateHandle
    private var autoPlayHandledForSession = savedStateHandle.get<Boolean>("streamFiltersManualSelection") == true
    private var filterReviewPending = false
    private var directAutoPlayModeInitializedForSession = false
    private var directAutoPlayFlowEnabledForSession = false
    private var isTorrentStreamStarted = false
    private var streamLoadJob: Job? = null
    private var streamLoadScope: kotlinx.coroutines.CoroutineScope? = null
    private var streamLoadCompleted = false
    private var sourceChipErrorDismissJob: Job? = null
    private var streamBadgePresentationJob: Job? = null
    private var streamFilterFullList: List<Stream> = emptyList()
    private var streamBadgePresentationRequestId = 0L
    private val streamBadgeWork = SourceStreamBadgeWork()
    private var playbackMetaVideos: List<Video>? = null
    private var bitrateJob: Job? = null
    @Volatile private var bitrateSettings: com.nuvio.tv.domain.model.DebridSettings? = null
    private val nativeMetadataStreams = java.util.concurrent.ConcurrentHashMap<String,Stream>()
    private var bitrateRequestKey: String? = null
    private var lastSelectedBitrateStream: Stream? = null
    private val selectedSourceSelection = MutableStateFlow(0L)
    private var sourceResolutionJob: Job? = null
    private var sourceResolutionIsCurrent: (() -> Boolean)? = null
    private var selectedSourceFactsJob: Job? = null
    @Volatile private var selectedSourceFactsVersion = 0L
    private var selectedSourceRankingPending = false
    private fun cancelSelectedSourceFacts(invalidatePending: Boolean = true) {
        if (invalidatePending) selectedSourceFactsVersion++
        val previous = selectedSourceFactsJob
        selectedSourceFactsJob = null
        previous?.cancel()
    }
    private fun newSelectedSourceTicket(): Long {
        cancelSelectedSourceFacts()
        dismissSourceResolutionFailure()
        sourceResolutionJob?.cancel()
        sourceResolutionJob = null
        sourceResolutionIsCurrent = null
        return synchronized(selectedSourceSelection) {
            (selectedSourceSelection.value + 1L).also { selectedSourceSelection.value = it }
        }
    }
    @Volatile private var bitrateMetadataSelectionRevision = Long.MIN_VALUE
    @Volatile private var bitrateMetadataCredentialRevision = Long.MIN_VALUE

    private fun syncBitrateMetadataScope(): Boolean {
        val selection = bitrateSettingsStore.activeProfileSelectionRevision
        val credentials = bitrateSettingsStore.activeCredentialRevision
        if (selection != bitrateMetadataSelectionRevision || credentials != bitrateMetadataCredentialRevision) {
            cancelSelectedSourceFacts()
            dismissSourceResolutionFailure()
            bitrateJob?.cancel()
            nativeMetadataStreams.clear()
            lastSelectedBitrateStream = null
            bitrateRequestKey = null
            bitrateMetadataSelectionRevision = selection
            bitrateMetadataCredentialRevision = credentials
        }
        return credentials >= 0L && bitrateSettingsStore.activeProfileId.value == playbackProfileId
    }

    private val embeddedStreamGroupName: String by lazy {
        context.getString(R.string.stream_embedded_group)
    }
    private val embeddedStreamFallbackName: String by lazy {
        context.getString(R.string.stream_embedded_fallback_name)
    }

    private val videoId: String = savedStateHandle["videoId"] ?: ""
    private val contentType: String = savedStateHandle["contentType"] ?: ""
    private val title: String = savedStateHandle["title"] ?: ""
    private val poster: String? = savedStateHandle.getOptionalString("poster")
    private val backdrop: String? = savedStateHandle.getOptionalString("backdrop")
    private val logo: String? = savedStateHandle.getOptionalString("logo")
    private val season: Int? = savedStateHandle.get<String>("season")?.toIntOrNull()
    private val episode: Int? = savedStateHandle.get<String>("episode")?.toIntOrNull()
    private val episodeName: String? = savedStateHandle.getOptionalString("episodeName")
    private val runtime: Int? = savedStateHandle.get<String>("runtime")?.toIntOrNull()
    private val genres: String? = savedStateHandle.getOptionalString("genres")
    private val year: String? = savedStateHandle.getOptionalString("year")
    private val contentId: String? = savedStateHandle.getOptionalString("contentId")
    private val contentName: String? = savedStateHandle.getOptionalString("contentName")
    private val contentLanguage: String? = savedStateHandle.getOptionalString("contentLanguage")
    private val playbackProfileId: Int = savedStateHandle.get<String>("profileId")?.toIntOrNull()
        ?: profileManager.activeProfileId.value
    private val manualSelection: Boolean = savedStateHandle.get<String>("manualSelection")
        ?.toBooleanStrictOrNull()
        ?: false
    private val streamCacheKey: String = "${contentType.lowercase()}|$videoId"
    private val partyKey: String = com.nuvio.tv.core.party.partyMediaKey(
        metaType = contentType,
        metaId = contentId ?: videoId.substringBefore(":"),
        season = season,
        episode = episode
    )

    val partySource: StateFlow<com.nuvio.tv.core.party.PartySource?> = party.state
        .map { state -> state.party?.media?.takeIf { it.key == partyKey }?.source }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sharedStream: StateFlow<SharedStream?> = combine(party.state, party.sharedStream) { state, stream ->
        val current = state.party
        if (current == null || current.isHost || stream == null || stream.mediaKey != partyKey) {
            null
        } else {
            SharedStream(
                hostName = current.member(current.hostMemberId)?.displayName.orEmpty(),
                stream = stream.toStream()
            )
        }
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _uiState = MutableStateFlow(
        StreamScreenUiState(
            videoId = videoId,
            contentType = contentType,
            title = title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            season = season,
            episode = episode,
            episodeName = episodeName,
            runtime = runtime,
            genres = genres,
            year = year
        )
    )
    val uiState: StateFlow<StreamScreenUiState> = _uiState.asStateFlow()
    val watchProgress = run {
        val id = contentId ?: videoId.substringBefore(":")
        if (season != null && episode != null) {
            watchProgressRepository.getEpisodeProgress(id, season, episode, playbackProfileId)
        } else {
            watchProgressRepository.getProgress(id, playbackProfileId)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val streamBadgeSettings = streamBadgeSettingsDataStore.settings

    val playerPreference = playerSettingsDataStore.playerSettings
        .map { it.playerPreference }
        .distinctUntilChanged()

    val p2pEnabled = torrentSettings.settings
        .map { it.p2pEnabled }
        .distinctUntilChanged()

    fun enableP2p() = torrentSettings.setP2pEnabled(true)

    private inline fun updateUiStateIfChanged(
        transform: (StreamScreenUiState) -> StreamScreenUiState
    ) {
        _uiState.update { state ->
            val next = transform(state)
            if (next == state) state else next
        }
    }

    private fun scheduleStreamBadgePresentation(groups: List<AddonStreams>) {
        if (groups.none { it.streams.isNotEmpty() } || streamBadgePresentationJob?.isActive == true) return
        val requestId = streamBadgePresentationRequestId
        val selectionRevision = bitrateSettingsStore.activeProfileSelectionRevision
        val credentialRevision = bitrateSettingsStore.activeCredentialRevision
        if (credentialRevision < 0L || bitrateSettingsStore.activeProfileId.value != playbackProfileId) return
        lateinit var job: Job
        fun current() = job.isActive && streamBadgePresentationJob === job &&
            requestId == streamBadgePresentationRequestId && credentialRevision >= 0L &&
            bitrateSettingsStore.activeProfileId.value == playbackProfileId &&
            bitrateSettingsStore.activeProfileSelectionRevision == selectionRevision &&
            bitrateSettingsStore.activeCredentialRevision == credentialRevision
        job = viewModelScope.launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
            var scanned: List<AddonStreams>? = null
            try {
                streamBadgeWork.process(
                    streamBadgeSettings, streamBadgePresentation, ::current,
                    rows = { _uiState.value.addonStreams.also { scanned = it }.flatMap { it.streams } }
                ) { updates ->
                    val fullFiltered = updates.apply(streamFilterFullList)
                    updateUiStateIfChanged { state ->
                        if (!current()) return@updateUiStateIfChanged state
                        val updatedGroups = state.addonStreams.map { group ->
                            val streams = updates.apply(group.streams)
                            if (streams === group.streams) group else group.copy(streams = streams)
                        }
                        state.copy(
                            addonStreams = updatedGroups,
                            allStreams = updates.apply(state.allStreams),
                            filteredStreams = updates.apply(state.filteredStreams)
                        )
                    }
                    if (current()) streamFilterFullList = fullFiltered
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Source badge matching failed error=${error.javaClass.simpleName}")
                scanned = null
            }
            // Finish on Main as part of this worker. Cancelled searches must not post a
            // separate callback after the viewer has left the screen.
            withContext(Dispatchers.Main.immediate) {
                if (streamBadgePresentationJob !== job) return@withContext
                val latest = _uiState.value.addonStreams
                val pending = scanned != null && scanned !== latest && current()
                streamBadgePresentationJob = null
                if (pending) scheduleStreamBadgePresentation(latest)
            }
        }
        streamBadgePresentationJob = job
        job.start()
    }

    init {
        viewModelScope.launch {
            bitrateSettingsStore.settings.collectLatest { settings ->
                if (bitrateSettings != null && bitrateSettings != settings) {
                    cancelSelectedSourceFacts()
                    dismissSourceResolutionFailure()
                }
                if (sourceResolutionIsCurrent?.invoke() == false) cancelSourceRecovery()
                if (bitrateSettingsStore.activeProfileId.value != playbackProfileId) {
                    syncBitrateMetadataScope(); return@collectLatest
                }
                syncBitrateMetadataScope()
                val previous = bitrateSettings
                if(previous != null && (previous.activeResolverProviderId != settings.activeResolverProviderId ||
                    previous.apiKeyFor(previous.activeResolverProviderId) != settings.apiKeyFor(settings.activeResolverProviderId))) {
                    bitrateJob?.cancel(); nativeMetadataStreams.clear(); bitrateRequestKey = null
                }
                bitrateSettings = settings
                refreshBitrateRanking()
                scheduleBitrateMetadata()
            }
        }
        viewModelScope.launch {
            _uiState
                .map { state -> state.directAutoPlayMessage to state.directAutoPlayProgress }
                .distinctUntilChanged()
                .collectLatest { (message, progress) ->
                    externalPlaybackTracker.updateAutoNextOverlayStatus(message, progress)
                }
        }
        if (manualSelection || autoPlayHandledForSession) {
            // Returning from a playback error: keep the user on stream selection.
            autoPlayHandledForSession = true
            directAutoPlayModeInitializedForSession = true
            directAutoPlayFlowEnabledForSession = false
            _uiState.update {
                it.copy(
                    isDirectAutoPlayFlow = false,
                    showDirectAutoPlayOverlay = false,
                    autoPlayDecided = true,
                    autoPlayStream = null,
                    autoPlayPlaybackInfo = null,
                    directAutoPlayMessage = null
                )
            }
        }
        loadMissingMetaDetailsIfNeeded()
        loadStreams()
    }

    fun isNativeSourceDisplayEligible(stream: Stream): Boolean =
        bitrateSettings?.let { com.nuvio.tv.core.debrid.NativeDebridSourceCards.eligible(stream, it) &&
            (!episodeSourceRequest || !com.nuvio.tv.core.debrid.EpisodeSourcePolicy.isReportedPack(stream)) } == true

    private val episodeSourceRequest: Boolean
        get() = com.nuvio.tv.core.debrid.EpisodeSourcePolicy.isEpisodeRequest(contentType, episode)

    private fun rankBitrateStreams(streams: List<Stream>): List<Stream> {
        syncBitrateMetadataScope()
        val state = _uiState.value
        val movieRuntime = state.bitrateDurationMillis?.takeIf {
            state.bitrateDurationOrigin == com.nuvio.tv.domain.model.StreamDurationOrigin.CATALOG_MOVIE &&
                state.season == null && state.episode == null
        }
        val merged = streams.map {
            (nativeMetadataStreams[it.stableKey(0)] ?: it).copy(reportedMovieRuntimeMillis = movieRuntime)
        }
        return bitrateSettings?.let { debridStreamPresentation.rankAll(merged, it, episodeRequest = episodeSourceRequest) } ?: emptyList()
    }

    private fun refreshBitrateRanking() {
        updateUiStateIfChanged { state ->
            val all = rankBitrateStreams(state.addonStreams.flatMap { it.streams })
            val filtered = if(state.selectedAddonFilter == null) all else all.filter { it.addonName == state.selectedAddonFilter }
            streamFilterFullList = filtered
            state.copy(allStreams = all, filteredStreams = filtered.sourceStreamPage(state.filteredStreams.size))
        }
        selectedSourceRankingPending = false
    }

    private fun scheduleBitrateMetadata(force: Boolean = false) {
        if (!syncBitrateMetadataScope()) return
        val selectionRevision = bitrateSettingsStore.activeProfileSelectionRevision
        val credentialRevision = bitrateSettingsStore.activeCredentialRevision
        if (credentialRevision < 0L) return
        val state = _uiState.value
        if (state.addonStreams.isEmpty()) return
        val settings = bitrateSettings ?: return
        val ordered = debridStreamPresentation.rankAll(state.addonStreams.flatMap { it.streams }, settings,
            enforceLimits = false, episodeRequest = episodeSourceRequest)
        val visible = (listOfNotNull(lastSelectedBitrateStream) + ordered).distinctBy { it.stableKey(0) }
            .let { com.nuvio.tv.core.debrid.EpisodeSourcePolicy.filter(it, episodeSourceRequest) }
            .map { nativeMetadataStreams[it.stableKey(0)] ?: it }
        val requestKey = visible.take(12).joinToString { it.stableKey(0) } + "|${state.bitrateDurationMillis}"
        if(!force && requestKey == bitrateRequestKey) return
        bitrateRequestKey = requestKey
        bitrateJob?.cancel()
        bitrateJob = viewModelScope.launch {
            val changed = bitrateMetadata.enrichKnownFiles(visible, state.bitrateDurationMillis, state.bitrateDurationOrigin,
                season, episode, playbackProfileId, nativeVideoId = videoId, nativeMediaType = contentType)
            ensureActive()
            if (bitrateSettingsStore.activeProfileId.value != playbackProfileId ||
                bitrateSettingsStore.activeProfileSelectionRevision != selectionRevision ||
                bitrateSettingsStore.activeCredentialRevision != credentialRevision) {
                syncBitrateMetadataScope(); return@launch
            }
            if (changed.isNotEmpty()) {
                changed.forEach { (original, enriched) -> nativeMetadataStreams[original.stableKey(0)] = enriched }
                while(nativeMetadataStreams.size > 128) nativeMetadataStreams.remove(nativeMetadataStreams.keys.first())
                refreshBitrateRanking()
            }
        }
    }

    private fun SavedStateHandle.getOptionalString(key: String): String? {
        return get<String>(key)?.takeIf { it.isNotBlank() }
    }

    fun onEvent(event: StreamScreenEvent) {
        when (event) {
            is StreamScreenEvent.OnAddonFilterSelected -> filterByAddon(event.addonName)
            is StreamScreenEvent.OnStreamSelected -> {
                newSelectedSourceTicket()
                lastSelectedBitrateStream = event.stream
                bitrateJob?.cancel()
                cancelStreamsLoad()
            }
            StreamScreenEvent.OnAutoPlayConsumed -> {
                if (autoPlayHandledForSession &&
                    _uiState.value.autoPlayStream == null &&
                    _uiState.value.autoPlayPlaybackInfo == null
                ) {
                    return
                }
                autoPlayHandledForSession = true
                directAutoPlayFlowEnabledForSession = false
                // Don't dismiss overlay if external player is active - it should
                // stay visible until user returns from external player.
                val keepOverlay = externalPlaybackTracker.isTracking
                updateUiStateIfChanged {
                    it.copy(
                        autoPlayStream = null,
                        autoPlayPlaybackInfo = null,
                        isDirectAutoPlayFlow = false,
                        showDirectAutoPlayOverlay = if (keepOverlay) true else false,
                        directAutoPlayMessage = null
                    )
                }
            }
            StreamScreenEvent.OnRefresh -> {
                cancelSourceRecovery()
                onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                dismissSourceResolutionFailure()
                updateUiStateIfChanged {
                    it.copy(
                        isLoading = true,
                        retrySessionUnavailable = false,
                        error = null,
                        selectedAddonFilter = null,
                        filteredStreams = emptyList()
                    )
                }
                loadStreams(forceRefresh = true)
            }
            StreamScreenEvent.OnRetry -> {
                val state = _uiState.value
                val diagnostics = com.nuvio.tv.domain.model.SourceSearchDiagnostics.combine(state.addonStreams.mapNotNull { it.searchDiagnostics })
                if (!state.isRetryingFailedProviders && !state.retrySessionUnavailable && state.searchSettled && diagnostics.complete && diagnostics.retryableProviderCount() > 0) {
                    onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                    updateUiStateIfChanged { it.copy(isRetryingFailedProviders = true) }
                    loadStreams(retryFailedProviders = true)
                }
            }
            StreamScreenEvent.OnBackPress -> { /* Handle in screen */ }
            StreamScreenEvent.OnResume -> {
                if (selectedSourceRankingPending) refreshBitrateRanking()
                scheduleBitrateMetadata(force = true)
                hostInForeground.value = true
                if (!externalPlaybackTracker.isTracking) {
                    streamRepository.setLocalPluginSearchPaused(false)
                }
                // Reattach to the repository-owned session if playback stopped
                // this screen's collector before every source finished.
                if (filterReviewPending || (!streamLoadCompleted && streamLoadJob == null)) {
                    filterReviewPending = false
                    loadStreams()
                }
            }
        }
    }

    fun onReviewFilters() {
        // Re-observe the same request on return: displayed rows no longer contain hidden candidates.
        onEvent(StreamScreenEvent.OnAutoPlayConsumed)
        navigationState["streamFiltersManualSelection"] = true
        filterReviewPending = true
        cancelStreamsLoad()
        streamBadgeWork.reset()
    }

    fun cancelStreamsLoad() {
        cancelSelectedSourceFacts()
        val previousScope = streamLoadScope
        streamLoadScope = null
        streamLoadJob = null
        previousScope?.cancel()
        streamBadgePresentationJob?.cancel()
        streamBadgePresentationRequestId += 1
        updateUiStateIfChanged { it.copy(isLoading = false, isRetryingFailedProviders = false) }
    }

    private fun shouldUseDirectAutoPlayFlow(
        playerPreference: PlayerPreference,
        streamAutoPlayMode: StreamAutoPlayMode
    ): Boolean {
        return streamAutoPlayMode != StreamAutoPlayMode.MANUAL
    }

    private fun launchOwnedStreamsLoad(
        owner: CoroutineScope,
        onFailure: (Throwable) -> Unit,
        onComplete: () -> Unit,
        block: suspend CoroutineScope.() -> Unit
    ): Job = owner.launch(start = CoroutineStart.LAZY) {
        try {
            coroutineScope(block)
            if (streamLoadScope === owner && owner.isActive) onComplete()
        } catch (error: CancellationException) {
            if (streamLoadScope === owner && owner.isActive) onFailure(error)
            throw error
        } catch (error: Exception) {
            if (streamLoadScope === owner && owner.isActive) onFailure(error)
        } finally {
            if (streamLoadScope === owner) {
                streamLoadScope = null
                streamLoadJob = null
                updateUiStateIfChanged { it.copy(isLoading = false, isRetryingFailedProviders = false) }
            }
            owner.cancel()
        }
    }

    private fun loadStreams(forceRefresh: Boolean = false, retryFailedProviders: Boolean = false) {
        cancelSelectedSourceFacts()
        streamRepository.setLocalPluginSearchPaused(false)
        updateUiStateIfChanged { it.copy(searchSettled = false) }
        val previousScope = streamLoadScope
        streamLoadScope = null
        streamLoadJob = null
        previousScope?.cancel()
        streamBadgePresentationJob?.cancel()
        streamBadgePresentationRequestId += 1
        if (forceRefresh || _uiState.value.addonStreams.isEmpty()) {
            streamBadgeWork.reset()
        }
        sourceChipErrorDismissJob?.cancel()
        val newScope = CoroutineScope(viewModelScope.coroutineContext +
            kotlinx.coroutines.SupervisorJob(viewModelScope.coroutineContext.job))
        streamLoadScope = newScope
        val selectionRevision = bitrateSettingsStore.activeProfileSelectionRevision
        val credentialRevision = bitrateSettingsStore.activeCredentialRevision
        var searchSettings: com.nuvio.tv.domain.model.DebridSettings? = null

        fun ownsLoad(): Boolean = streamLoadScope === newScope && newScope.isActive

        fun sourceContextIsCurrent(): Boolean =
            credentialRevision >= 0L && bitrateSettingsStore.activeProfileId.value == playbackProfileId &&
                bitrateSettingsStore.activeProfileSelectionRevision == selectionRevision &&
                bitrateSettingsStore.activeCredentialRevision == credentialRevision

        fun requireCurrentLoad() {
            if (!ownsLoad() || !sourceContextIsCurrent()) {
                throw CancellationException("The source search is no longer current.")
            }
        }

        fun failSearch(error: Throwable) {
            if (!ownsLoad()) return
            Log.w(TAG, "Source discovery interrupted error=${error.javaClass.simpleName}")
            val accountChanged = !sourceContextIsCurrent()
            val invalidated = accountChanged || error is SourceConfigurationChangedException
            val retainRows = !invalidated &&
                (searchSettings == null || bitrateSettings == searchSettings)
            // Release ownership before cancelling children, so an immediate resume can reattach.
            streamLoadScope = null
            streamLoadJob = null
            streamLoadCompleted = invalidated && _uiState.value.addonStreams.isNotEmpty()
            streamBadgePresentationJob?.cancel()
            streamBadgePresentationRequestId += 1
            directAutoPlayFlowEnabledForSession = false
            if (!retainRows) {
                cancelSourceRecovery()
                dismissSourceResolutionFailure()
                streamFilterFullList = emptyList()
                streamBadgeWork.reset()
                bitrateJob?.cancel()
                nativeMetadataStreams.clear()
                bitrateRequestKey = null
                lastSelectedBitrateStream = null
            }
            updateUiStateIfChanged { state ->
                state.copy(
                    isLoading = false,
                    isRetryingFailedProviders = false,
                    searchSettled = true,
                    retrySessionUnavailable = false,
                    autoPlayDecided = true,
                    error = context.getString(R.string.stream_error_fetch_failed),
                    isDirectAutoPlayFlow = false,
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null,
                    directAutoPlayProgress = null,
                    addonStreams = if (retainRows) state.addonStreams else emptyList(),
                    allStreams = if (retainRows) state.allStreams else emptyList(),
                    filteredStreams = if (retainRows) state.filteredStreams else emptyList(),
                    availableAddons = if (retainRows) state.availableAddons else emptyList(),
                    sourceChips = if (retainRows) state.sourceChips else emptyList(),
                    selectedAddonFilter = if (retainRows) state.selectedAddonFilter else null,
                    autoPlayStream = if (retainRows) state.autoPlayStream else null,
                    autoPlayPlaybackInfo = if (retainRows) state.autoPlayPlaybackInfo else null
                )
            }
            markRemainingSourceChipsAsError()
            externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
        }

        var retryPayloadReceived = false
        streamLoadJob = launchOwnedStreamsLoad(newScope, ::failSearch, onComplete = {
            requireCurrentLoad()
            if (retryFailedProviders) updateUiStateIfChanged {
                it.copy(retrySessionUnavailable = !retryPayloadReceived)
            }
            streamLoadCompleted = true
        }) search@{
            streamLoadCompleted = false
            requireCurrentLoad()
            searchSettings = bitrateSettingsStore.settings.first()
            requireCurrentLoad()
            bitrateSettings = searchSettings
            val playerSettings = playerSettingsDataStore.playerSettings.first()
            requireCurrentLoad()
            if (manualSelection || retryFailedProviders) {
                directAutoPlayModeInitializedForSession = true
                directAutoPlayFlowEnabledForSession = false
                autoPlayHandledForSession = true
            } else if (!directAutoPlayModeInitializedForSession) {
                directAutoPlayFlowEnabledForSession = shouldUseDirectAutoPlayFlow(
                    playerPreference = playerSettings.playerPreference,
                    streamAutoPlayMode = playerSettings.streamAutoPlayMode
                )
                // In MANUAL mode, still enable direct auto-play if a persisted
                // binge group exists - same behavior as playNextEpisode in the player.
                if (!directAutoPlayFlowEnabledForSession &&
                    playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                    playerSettings.streamAutoPlayReuseBingeGroup
                ) {
                    val hasBingeGroup = contentId?.let { bingeGroupCacheDataStore.get(it) } != null
                    if (hasBingeGroup) {
                        directAutoPlayFlowEnabledForSession = true
                    }
                }
                directAutoPlayModeInitializedForSession = true
            }

            if (
                playerSettings.streamAutoPlayMode == StreamAutoPlayMode.REGEX_MATCH &&
                !StreamAutoPlayPolicy.isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex)
            ) {
                directAutoPlayFlowEnabledForSession = false
                autoPlayHandledForSession = true
            }

            val directFlowActive = directAutoPlayFlowEnabledForSession
            var resolvedAutoPlayTarget = false

            if (directFlowActive) {
                updateUiStateIfChanged {
                    it.copy(
                        isDirectAutoPlayFlow = true,
                        showDirectAutoPlayOverlay = true,
                        autoPlayDecided = true,
                        directAutoPlayMessage = if (playerSettings.showPlayerLoadingStatus) {
                            context.getString(R.string.stream_finding_source)
                        } else {
                            null
                        }
                    )
                }
            } else {
                updateUiStateIfChanged {
                    it.copy(autoPlayDecided = true)
                }
            }

            if (!autoPlayHandledForSession && playerSettings.streamReuseLastLinkEnabled) {
                val cached = streamLinkCacheDataStore.getValid(
                    contentKey = streamCacheKey,
                    maxAgeMs = playerSettings.streamReuseLastLinkCacheHours * 60L * 60L * 1000L
                )
                requireCurrentLoad()
                if (cached != null) {
                    autoPlayHandledForSession = true
                    resolvedAutoPlayTarget = true
                    val isCachedTorrent = cached.infoHash != null && cached.url.isNullOrBlank()
                    val showOverlay = playerSettings.playerPreference == PlayerPreference.EXTERNAL
                    updateUiStateIfChanged {
                        it.copy(
                            autoPlayPlaybackInfo = StreamPlaybackInfo(
                                url = cached.url.takeIf { u -> u.isNotBlank() },
                                title = title,
                                streamName = cached.streamName,
                                year = cached.year ?: year,
                                isExternal = false,
                                isTorrent = isCachedTorrent,
                                infoHash = cached.infoHash,
                                ytId = null,
                                headers = cached.headers,
                                contentId = contentId ?: videoId.substringBefore(":"),
                                contentType = contentType,
                                contentName = contentName ?: title,
                                poster = poster,
                                backdrop = backdrop,
                                logo = logo,
                                videoId = videoId,
                                season = season,
                                episode = episode,
                                episodeTitle = episodeName,
                                bingeGroup = cached.bingeGroup,
                                profileId = playbackProfileId,
                                filename = cached.filename,
                                videoHash = cached.videoHash,
                                videoSize = cached.videoSize,
                                fileIdx = cached.fileIdx,
                                sources = cached.sources,
                                contentLanguage = cached.contentLanguage ?: contentLanguage,
                                audioDelayMs = cached.audioDelayMs,
                                audioDelayLanguage = cached.audioDelayLanguage
                            ),
                            showDirectAutoPlayOverlay = showOverlay || it.showDirectAutoPlayOverlay,
                            isDirectAutoPlayFlow = showOverlay || it.isDirectAutoPlayFlow
                        )
                    }
                }
            }

            updateUiStateIfChanged {
                it.copy(
                    isLoading = !retryFailedProviders && (forceRefresh || it.allStreams.isEmpty()),
                    isRetryingFailedProviders = retryFailedProviders,
                    error = null,
                    showDirectAutoPlayOverlay = if (directFlowActive) true else it.showDirectAutoPlayOverlay
                )
            }

            val isNativeServerRequest = serverStreams.isNativeRequest(videoId)
            val serverSourceNames = serverStreams.sources(contentType, videoId, season, episode).map { it.name }
            val preferredServerNames = serverStreams.preferredSourceNames(contentType, videoId)
            val installedAddons = if (isNativeServerRequest) {
                emptyList()
            } else {
                addonRepository.getInstalledAddons().first().enabledAddons()
            }
            val installedAddonOrder = installedAddons.map { it.displayName }
            val directDebridSourceNames = emptyList<String>()
            val directDebridAvailable = false
            val persistedBingeGroup = if (playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
                playerSettings.streamAutoPlayReuseBingeGroup) {
                contentId?.let { bingeGroupCacheDataStore.get(it) }
            } else null
            val persistedFilename = if (persistedBingeGroup != null) {
                contentId?.let { bingeGroupCacheDataStore.getFilename(it) }
            } else null
            val persistedInfoHash = if (persistedBingeGroup != null) {
                contentId?.let { bingeGroupCacheDataStore.getInfoHash(it) }
            } else null

            fun applySuccess(addonStreamGroups: List<AddonStreams>, isAllLoaded: Boolean) {
                requireCurrentLoad()
                val orderedAddonStreams = StreamAutoPlaySelector.orderAddonStreams(
                    addonStreamGroups,
                    installedAddonOrder,
                    preferredServerNames
                )

                val mergedAddonStreams = orderedAddonStreams.map { group ->
                    val streams = streamBadgeWork.applyKnown(group.streams)
                    if (streams === group.streams) group else group.copy(streams = streams)
                }

                val allStreams = rankBitrateStreams(mergedAddonStreams.flatMap { it.streams })
                val availableAddons = mergedAddonStreams.filter { it.streams.isNotEmpty() }.map { it.addonName }

                // Early binge group match: if we have a persisted binge group, try to
                // match it immediately on every emission without waiting for all addons.
                // When a persisted filename is available, prefer binge group + filename first.
                val earlyBingeGroupMatch = if (!autoPlayHandledForSession && !resolvedAutoPlayTarget && persistedBingeGroup != null) {
                    val nextFilename = if (persistedFilename != null) {
                        val extracted = com.nuvio.tv.core.player.FilenameEpisodeMatcher.extractSeasonEpisode(persistedFilename)
                        if (extracted != null) {
                            com.nuvio.tv.core.player.FilenameEpisodeMatcher.buildNextFilename(
                                filename = persistedFilename,
                                currentSeason = extracted.first,
                                currentEpisode = extracted.second,
                                nextSeason = season,
                                nextEpisode = episode ?: 0
                            ) ?: persistedFilename
                        } else {
                            // No episode pattern (e.g. movie) — match the exact filename.
                            persistedFilename
                        }
                    } else null
                    // Try binge group + filename first
                    val bingeAndFilename = if (nextFilename != null) {
                        allStreams.firstOrNull { stream ->
                            !stream.isExternal() &&
                                stream.behaviorHints?.bingeGroup == persistedBingeGroup &&
                                com.nuvio.tv.core.player.FilenameEpisodeMatcher.matches(
                                    stream.behaviorHints?.filename, nextFilename
                                )
                        }
                    } else null
                    // Try binge group + infoHash when filename match failed or was unavailable
                    val bingeAndInfoHash = if (bingeAndFilename == null && persistedInfoHash != null) {
                        allStreams.firstOrNull { stream ->
                            !stream.isExternal() &&
                                stream.behaviorHints?.bingeGroup == persistedBingeGroup &&
                                stream.infoHash?.equals(persistedInfoHash, ignoreCase = true) == true
                        }
                    } else null
                    // Fall back to binge group alone
                    bingeAndFilename ?: bingeAndInfoHash ?: StreamAutoPlaySelector.selectAutoPlayStream(
                        streams = allStreams,
                        mode = playerSettings.streamAutoPlayMode,
                        regexPattern = playerSettings.streamAutoPlayRegex,
                        source = playerSettings.streamAutoPlaySource,
                        installedAddonNames = installedAddonOrder.toSet(),
                        selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                        selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                        preferredBingeGroup = persistedBingeGroup,
                        preferBingeGroupInSelection = true,
                        bingeGroupOnly = true
                    )
                } else null

                // Auto-select only after all addons have responded or the
                // configured timeout has elapsed. This gives slower addons a
                // chance to return higher-quality streams before the selector
                // picks from whatever is available.
                val shouldAutoSelect = !autoPlayHandledForSession && !resolvedAutoPlayTarget && isAllLoaded
                val selectedAutoPlayStream = if (earlyBingeGroupMatch != null) {
                    earlyBingeGroupMatch
                } else if (!shouldAutoSelect) {
                    null
                } else {
                    StreamAutoPlaySelector.selectAutoPlayStream(
                        streams = allStreams,
                        mode = playerSettings.streamAutoPlayMode,
                        regexPattern = playerSettings.streamAutoPlayRegex,
                        source = playerSettings.streamAutoPlaySource,
                        installedAddonNames = installedAddonOrder.toSet(),
                        selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                        selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                        preferredBingeGroup = persistedBingeGroup,
                        preferBingeGroupInSelection = persistedBingeGroup != null
                    )
                }
                if (selectedAutoPlayStream != null) {
                    resolvedAutoPlayTarget = true
                }

                val currentFilter = _uiState.value.selectedAddonFilter
                val fullFiltered = if (currentFilter == null) {
                    allStreams
                } else {
                    allStreams.filter { it.addonName == currentFilter }
                }
                streamFilterFullList = fullFiltered
                val paginatedStreams = fullFiltered.sourceStreamPage(_uiState.value.filteredStreams.size)

                updateUiStateIfChanged {
                    it.copy(
                        isLoading = false,
                        addonStreams = mergedAddonStreams,
                        allStreams = allStreams,
                        filteredStreams = paginatedStreams,
                        availableAddons = availableAddons,
                        sourceChips = sourceChipsForGroups(_uiState.value.sourceChips, mergedAddonStreams),
                        // Preserve an already-resolved stream: the post-collect
                        // "isAllLoaded=true" pass re-runs the selector with
                        // shouldAutoSelect=false once a target is resolved, and
                        // would otherwise clobber the real pick with null before
                        // Compose observes it.
                        autoPlayStream = selectedAutoPlayStream ?: it.autoPlayStream,
                        error = null,
                        showDirectAutoPlayOverlay = if (directAutoPlayFlowEnabledForSession || it.autoPlayPlaybackInfo != null) {
                            true
                        } else {
                            false
                        }
                    )
                }
                scheduleStreamBadgePresentation(mergedAddonStreams)
                scheduleBitrateMetadata()
            }

            if (!retryFailedProviders && shouldAttemptEmbeddedMetaStreamLookup()) {
                getEmbeddedStreamsFromMeta()?.let { embeddedAddonStreams ->
                    Log.d(
                        TAG,
                        "Using embedded video streams for videoId=$videoId count=${embeddedAddonStreams.streams.size}"
                    )
                    applySuccess(listOf(embeddedAddonStreams), isAllLoaded = true)
                    updateSourceChipsForEmbedded(embeddedAddonStreams.addonName)
                    if (directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) {
                        directAutoPlayFlowEnabledForSession = false
                        updateUiStateIfChanged {
                            it.copy(
                                isDirectAutoPlayFlow = false,
                                showDirectAutoPlayOverlay = false,
                                directAutoPlayMessage = null
                            )
                        }
                    }
                    return@search
                }
            }

            val alreadySucceededNames = if (forceRefresh) {
                emptySet()
            } else {
                _uiState.value.addonStreams.mapTo(linkedSetOf()) { it.addonName }
            }
            if (!retryFailedProviders) updateSourceChipsForFetchStart(
                installedAddons = installedAddons,
                directDebridSourceNames = directDebridSourceNames,
                serverSourceNames = serverSourceNames,
                includePlugins = !isNativeServerRequest,
                alreadySucceededNames = alreadySucceededNames
            )

            var lastSuccessData: List<AddonStreams>? = null
            var autoSelectTriggered = false
            var timeoutElapsed = false
            var debridPreparationLaunched = false
            val isUnlimitedTimeout = playerSettings.streamAutoPlayTimeoutSeconds == PlayerSettings.STREAM_AUTOPLAY_TIMEOUT_UNLIMITED

            fun launchDirectDebridPreparationIfNeeded(streamGroups: List<AddonStreams>) {
                if (debridPreparationLaunched || streamGroups.none { group -> group.streams.any { it.isReadyForDebridPreparation() } }) {
                    return
                }
                debridPreparationLaunched = true
                launch {
                    try {
                        directDebridStreamPreparer.prepare(
                            streams = _uiState.value.allStreams,
                            season = season,
                            episode = episode,
                            playerSettings = playerSettings,
                            installedAddonNames = installedAddonOrder.toSet(),
                            nativeVideoId = videoId
                        ) { original, prepared ->
                            if (!ownsLoad() || !sourceContextIsCurrent()) return@prepare
                            updateUiStateIfChanged { state ->
                                if (!ownsLoad() || !sourceContextIsCurrent()) return@updateUiStateIfChanged state
                                val updatedGroups = directDebridStreamPreparer.replacePreparedStream(
                                    groups = state.addonStreams,
                                    original = original,
                                    prepared = prepared
                                )
                                if (updatedGroups == state.addonStreams) {
                                    state
                                } else {
                                    val updatedAllStreams = rankBitrateStreams(updatedGroups.flatMap { addonStreams ->
                                        addonStreams.streams
                                    })
                                    val currentFilter = state.selectedAddonFilter
                                    val fullFiltered = if (currentFilter == null) {
                                        updatedAllStreams
                                    } else {
                                        updatedAllStreams.filter { it.addonName == currentFilter }
                                    }
                                    streamFilterFullList = fullFiltered
                                    state.copy(
                                        addonStreams = updatedGroups,
                                        allStreams = updatedAllStreams,
                                        filteredStreams = fullFiltered.sourceStreamPage(state.filteredStreams.size)
                                    )
                                }
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "Background source preparation failed error=${error.javaClass.simpleName}")
                    }
                }
            }

            var collectionStoppedByWatchdog = false
            val streamLoadInner = launch {
                val discovery = if (retryFailedProviders) streamRepository.retryFailedProviders(
                    type = contentType, videoId = videoId, season = season, episode = episode
                ) else streamRepository.getStreamsFromAllAddons(
                    type = contentType, videoId = videoId, season = season, episode = episode, forceRefresh = forceRefresh
                )
                discovery.collect { result ->
                    requireCurrentLoad()
                    when (result) {
                        is NetworkResult.Success -> {
                            if (retryFailedProviders && result.data.isEmpty()) return@collect
                            if (retryFailedProviders) retryPayloadReceived = true
                            lastSuccessData = result.data
                            applySuccess(result.data, isAllLoaded = false)
                            launchDirectDebridPreparationIfNeeded(result.data)

                            if (autoSelectTriggered || resolvedAutoPlayTarget || autoPlayHandledForSession) {
                                // Already resolved — nothing more to do.
                            } else if (timeoutElapsed) {
                                // Timeout elapsed: run full auto-select (binge
                                // group preferred, then fallback to mode).
                                applySuccess(result.data, isAllLoaded = true)
                                if (resolvedAutoPlayTarget) {
                                    autoSelectTriggered = true
                                } else if (directAutoPlayFlowEnabledForSession && !isUnlimitedTimeout) {
                                    // Bounded/instant timeout: no match found.
                                    // If there are still torrents with a pending
                                    // debrid cache check, wait for the next emission
                                    // (which will carry the CACHED/NOT_CACHED result)
                                    // instead of showing the picker immediately.
                                    val hasCheckingTorrents = result.data.any { group ->
                                        group.streams.any { s ->
                                            s.isTorrent() && s.debridCacheStatus?.state == com.nuvio.tv.domain.model.StreamDebridCacheState.CHECKING
                                        }
                                    }
                                    if (!hasCheckingTorrents && result.data.any { it.streams.isNotEmpty() }) {
                                        autoPlayHandledForSession = true
                                        directAutoPlayFlowEnabledForSession = false
                                        updateUiStateIfChanged {
                                            it.copy(
                                                isDirectAutoPlayFlow = false,
                                                showDirectAutoPlayOverlay = false,
                                                directAutoPlayMessage = null
                                            )
                                        }
                                    }
                                }
                            } else if (directFlowActive && persistedBingeGroup != null) {
                                // Before timeout: eagerly check binge group only
                                // (no fallback to FIRST_STREAM/REGEX yet). If a
                                // match is found we can start playback immediately
                                // without waiting for the full timeout.
                                val orderedStreams = StreamAutoPlaySelector.orderAddonStreams(
                                    result.data, installedAddonOrder, preferredServerNames
                                )
                                val allStreams = rankBitrateStreams(orderedStreams.flatMap { it.streams })
                                val earlyMatch = StreamAutoPlaySelector.selectAutoPlayStream(
                                    streams = allStreams,
                                    mode = playerSettings.streamAutoPlayMode,
                                    regexPattern = playerSettings.streamAutoPlayRegex,
                                    source = playerSettings.streamAutoPlaySource,
                                    installedAddonNames = installedAddonOrder.toSet(),
                                    selectedAddons = playerSettings.streamAutoPlaySelectedAddons,
                                    selectedPlugins = playerSettings.streamAutoPlaySelectedPlugins,
                                    preferredBingeGroup = persistedBingeGroup,
                                    preferBingeGroupInSelection = true,
                                    bingeGroupOnly = true
                                )
                                if (earlyMatch != null) {
                                    resolvedAutoPlayTarget = true
                                    autoSelectTriggered = true
                                    updateUiStateIfChanged {
                                        it.copy(
                                            autoPlayStream = earlyMatch,
                                            showDirectAutoPlayOverlay = true
                                        )
                                    }
                                }
                            }
                        }
                        is NetworkResult.Error -> {
                            val expiredRetry = retryFailedProviders && result.code == NetworkResult.SOURCE_SEARCH_SESSION_EXPIRED_CODE
                            if (expiredRetry) retryPayloadReceived = false
                            lastSuccessData = lastSuccessData?.takeIf { groups ->
                                groups.any { it.streams.isNotEmpty() || it.hiddenByPreferencesCount > 0 }
                            }
                            if (directAutoPlayFlowEnabledForSession) {
                                directAutoPlayFlowEnabledForSession = false
                            }
                            updateUiStateIfChanged {
                                it.copy(
                                    isLoading = false,
                                    error = if (expiredRetry) null else result.message,
                                    retrySessionUnavailable = expiredRetry,
                                    isDirectAutoPlayFlow = false,
                                    showDirectAutoPlayOverlay = false,
                                    directAutoPlayMessage = null
                                )
                            }
                        }
                        NetworkResult.Loading -> {
                            updateUiStateIfChanged {
                                it.copy(
                                    isLoading = !retryFailedProviders && (forceRefresh || it.allStreams.isEmpty()),
                                    isRetryingFailedProviders = retryFailedProviders,
                                    showDirectAutoPlayOverlay = if (directAutoPlayFlowEnabledForSession) {
                                        true
                                    } else {
                                        it.showDirectAutoPlayOverlay
                                    }
                                )
                            }
                        }
                    }
                }
                requireCurrentLoad()
                updateUiStateIfChanged {
                    it.copy(searchSettled = true, isRetryingFailedProviders = false,
                        retrySessionUnavailable = if (retryFailedProviders) !retryPayloadReceived else it.retrySessionUnavailable)
                }
                // All addons finished — run auto-select if not yet triggered
                if (!autoSelectTriggered) {
                    autoSelectTriggered = true
                    lastSuccessData?.let { applySuccess(it, isAllLoaded = true) }
                }
                markRemainingSourceChipsAsError()
                if (directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) {
                    directAutoPlayFlowEnabledForSession = false
                    // All addons finished with no instant stream to auto-play: drop the loader and
                    // reveal the manual picker now instead of holding until the hard timeout. Clear
                    // isLoading too, so an empty result set doesn't leave the screen stuck loading.
                    updateUiStateIfChanged {
                        it.copy(
                            isLoading = false,
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                            directAutoPlayMessage = null
                        )
                    }
                    externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                }
            }
            streamLoadInner.invokeOnCompletion { error ->
                if (error != null && !collectionStoppedByWatchdog && ownsLoad()) {
                    failSearch(error)
                    newScope.cancel()
                }
            }

            // Timeout semantics:
            // - 0 (instant): timeoutElapsed immediately, first addon response
            //   triggers auto-select; if no match -> dismiss overlay at once.
            // - 1-30s (bounded): wait the configured delay, then auto-select
            //   from whatever streams arrived; if no match -> dismiss overlay.
            // - unlimited: check each addon response as it arrives; if a match
            //   is found use it immediately; otherwise keep waiting until all
            //   addons finish or the hard timeout (60s) forces a fallback.
            val timeoutMs = playerSettings.streamAutoPlayTimeoutSeconds * 1_000L
            // A manual picker has no pending auto-selection. Holding its completed load
            // open makes a quick return from playback reattach to the search and rank again.
            if (!autoPlayHandledForSession && !retryFailedProviders &&
                PlayerSettings.isBoundedTimeout(playerSettings.streamAutoPlayTimeoutSeconds)) {
                delay(timeoutMs)
            }
            timeoutElapsed = true
            val successAtTimeout = lastSuccessData
            val directDebridLoadedByTimeout = !directDebridAvailable ||
                successAtTimeout?.any { it.addonName in directDebridSourceNames } == true
            if (!autoSelectTriggered && successAtTimeout != null && directDebridLoadedByTimeout) {
                applySuccess(successAtTimeout, isAllLoaded = true)
                if (resolvedAutoPlayTarget) {
                    autoSelectTriggered = true
                }
            }

            // For instant/bounded timeout: if streams arrived but no auto-play
            // target was resolved, tear down the overlay immediately so the
            // user sees the stream picker.
            // For unlimited: keep the overlay — we continue checking as more
            // addons respond until the hard timeout below.
            if (directFlowActive && !resolvedAutoPlayTarget && lastSuccessData?.any { it.streams.isNotEmpty() } == true && !isUnlimitedTimeout) {
                // If torrents are still pending cache check, the next emission
                // will carry the result — don't tear down yet.
                val hasCheckingTorrents = lastSuccessData?.any { group ->
                    group.streams.any { s ->
                        s.isTorrent() && s.debridCacheStatus?.state == com.nuvio.tv.domain.model.StreamDebridCacheState.CHECKING
                    }
                } == true
                if (!hasCheckingTorrents) {
                    autoPlayHandledForSession = true
                    directAutoPlayFlowEnabledForSession = false
                    updateUiStateIfChanged {
                        it.copy(
                            isDirectAutoPlayFlow = false,
                            showDirectAutoPlayOverlay = false,
                            directAutoPlayMessage = null
                        )
                    }
                }
            }

            // Hard wall-clock fallback: if the upstream stream flow never terminates
            // (e.g. a scraper hangs and keeps the plugin channelFlow open), the direct
            // autoplay overlay would otherwise stay visible indefinitely. Force a
            // teardown so the user lands in the manual stream list with whatever
            // results have already arrived.
            if (directFlowActive) {
                delay(DIRECT_AUTOPLAY_HARD_TIMEOUT_MS)
                // A resolved target that never actually started playback (e.g. a dead
                // Reuse Last Link) leaves the loader up, since every earlier teardown is
                // gated on !resolvedAutoPlayTarget. Only stuck if still foregrounded: a
                // healthy external launch backgrounds us and keeps the VM alive behind
                // the player for the whole episode.
                val hasResolvedOverlay = resolvedAutoPlayTarget &&
                    (_uiState.value.showDirectAutoPlayOverlay || _uiState.value.externalPlayerOverlayVisible)
                if (hasResolvedOverlay) {
                    DirectAutoPlayWatchdogPolicy.awaitForeground(hostInForeground)
                }
                val phantomStuck = DirectAutoPlayWatchdogPolicy.shouldTearDownResolvedTarget(
                    resolvedAutoPlayTarget = resolvedAutoPlayTarget,
                    hostInForeground = hostInForeground.value,
                    showDirectAutoPlayOverlay = _uiState.value.showDirectAutoPlayOverlay,
                    externalPlayerOverlayVisible = _uiState.value.externalPlayerOverlayVisible
                )
                if ((directAutoPlayFlowEnabledForSession && !resolvedAutoPlayTarget) || phantomStuck) {
                    Log.w(TAG, "Direct autoplay hard timeout reached; falling back to manual selection")
                    lastSuccessData?.let {
                        if (!autoSelectTriggered) {
                            autoSelectTriggered = true
                            applySuccess(it, isAllLoaded = true)
                        }
                    }
                    if (!resolvedAutoPlayTarget || phantomStuck) {
                        directAutoPlayFlowEnabledForSession = false
                        updateUiStateIfChanged {
                            it.copy(
                                isLoading = false,
                                isDirectAutoPlayFlow = false,
                                showDirectAutoPlayOverlay = false,
                                externalPlayerOverlayVisible = false,
                                autoPlayPlaybackInfo = null,
                                directAutoPlayMessage = null
                            )
                        }
                        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
                        collectionStoppedByWatchdog = true
                        streamLoadInner.cancel()
                        markRemainingSourceChipsAsError()
                    }
                }
            }
            // Wait for the inner collection to actually finish before
            // marking the load as completed.  Without this join the outer
            // coroutine races past the timeout/hard-timeout blocks and
            // sets streamLoadCompleted = true while addons are still
            // being fetched — which makes OnResume think there is nothing
            // left to do when the user returns from the player.
            streamLoadInner.join()
            // Only mark completed if the coroutine was NOT cancelled.
            // ensureActive() throws CancellationException if the scope
            // was cancelled (e.g. user selected a stream and navigated
            // to the player), preventing a false "completed" flag that
            // would block resumption on return.
            ensureActive()
        }
        streamLoadJob?.start()
    }

    private fun shouldAttemptEmbeddedMetaStreamLookup(): Boolean {
        if (serverStreams.isNativeRequest(videoId)) return false
        val metaId = contentId?.takeIf { it.isNotBlank() } ?: return false
        if (contentType.isBlank()) return false
        if (metaRepository.getCachedMeta(contentType, metaId)?.videos?.any {
                it.id == videoId && it.streams.isNotEmpty()
            } == true) return true
        if (contentType.equals("other", ignoreCase = true)) return true

        val canonicalVideoMetaId = videoId.substringBefore(":")
        return !metaId.equals(canonicalVideoMetaId, ignoreCase = true)
    }

    private suspend fun updateSourceChipsForFetchStart(
        installedAddons: List<com.nuvio.tv.domain.model.Addon>,
        directDebridSourceNames: List<String>,
        serverSourceNames: List<String>,
        includePlugins: Boolean,
        alreadySucceededNames: Set<String> = emptySet()
    ) {
        val addonNames = installedAddons
            .filter { it.supportsStreamResourceForChip(contentType) }
            .map { it.displayName }

        val pluginNames = try {
            if (includePlugins && pluginManager.pluginsEnabled.first()) {
                val groupByRepository = pluginManager.groupStreamsByRepository.first()
                val scrapers = pluginManager.enabledScrapers.first()
                    .filter { it.supportsType(contentType) }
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

        val orderedNames = (directDebridSourceNames + serverSourceNames + addonNames + pluginNames).distinct()
        if (orderedNames.isEmpty()) {
            updateUiStateIfChanged { it.copy(sourceChips = emptyList()) }
            return
        }

        updateUiStateIfChanged { state ->
            state.copy(
                sourceChips = orderedNames.map { name ->
                    if (name in alreadySucceededNames) {
                        SourceChipItem(name = name, status = SourceChipStatus.SUCCESS)
                    } else {
                        SourceChipItem(name = name, status = SourceChipStatus.LOADING)
                    }
                }
            )
        }
    }

    private fun updateSourceChipsForEmbedded(name: String) {
        updateUiStateIfChanged { state ->
            val chips = if (state.sourceChips.any { it.name == name }) {
                state.sourceChips.map { chip ->
                    if (chip.name == name) chip.copy(status = SourceChipStatus.SUCCESS) else chip
                }
            } else {
                listOf(SourceChipItem(name = name, status = SourceChipStatus.SUCCESS))
            }
            state.copy(sourceChips = chips)
        }
    }

    private fun markRemainingSourceChipsAsError() {
        updateUiStateIfChanged { state ->
            val hasPending = state.sourceChips.any { it.status == SourceChipStatus.LOADING }
            if (!hasPending) return@updateUiStateIfChanged state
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
    }

    private fun com.nuvio.tv.domain.model.Addon.supportsStreamResourceForChip(type: String): Boolean {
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

    private suspend fun getEmbeddedStreamsFromMeta(): AddonStreams? {
        val metaId = contentId?.takeIf { it.isNotBlank() } ?: return null
        val cached = metaRepository.getCachedMeta(contentType, metaId)
            ?.takeIf { meta -> meta.videos.any { it.id == videoId && it.streams.isNotEmpty() } }
        val meta = cached ?: run {
            val result = metaRepository.getMetaFromAllAddons(type = contentType, id = metaId)
                .first { it !is NetworkResult.Loading }
            (result as? NetworkResult.Success)?.data
        } ?: return null
        val video = meta.videos.firstOrNull { it.id == videoId } ?: return null
        if (video.streams.isEmpty()) return null

        val streams = video.streams.map { stream ->
            stream.copy(
                name = stream.name ?: stream.title ?: stream.description ?: embeddedStreamFallbackName,
                addonName = embeddedStreamGroupName,
                addonLogo = null
            )
        }

        return AddonStreams(
            addonName = embeddedStreamGroupName,
            addonLogo = null,
            streams = streams
        )
    }

    private fun loadMissingMetaDetailsIfNeeded() {
        val requiresMetadataLookup = genres.isNullOrBlank() || year.isNullOrBlank() || runtime == null
        val metaId = contentId ?: videoId.substringBefore(":")
        if (metaId.isBlank() || contentType.isBlank()) return

        viewModelScope.launch {
            val result = metaRepository.getMetaFromAllAddons(type = contentType, id = metaId)
                .first { it !is NetworkResult.Loading }

            if (result !is NetworkResult.Success) return@launch

            val meta = result.data
            playbackMetaVideos = meta.videos
            val exactRuntime = extractRuntimeMinutes(meta)?.takeIf { it > 0 }
            val durationOrigin = when {
                season != null && episode != null -> com.nuvio.tv.domain.model.StreamDurationOrigin.CATALOG_EPISODE
                meta.apiType == "movie" -> com.nuvio.tv.domain.model.StreamDurationOrigin.CATALOG_MOVIE
                else -> null
            }
            _uiState.update { it.copy(bitrateDurationMillis = exactRuntime?.toLong()?.times(60_000L),
                bitrateDurationOrigin = durationOrigin.takeIf { exactRuntime != null }) }
            refreshBitrateRanking()
            scheduleBitrateMetadata()
            if (!requiresMetadataLookup) return@launch
            val metaGenres = meta.genres.takeIf { it.isNotEmpty() }
                ?.joinToString(" • ") { localizedGenreLabel(context, it) }
            val metaYear = meta.releaseInfo
                ?.substringBefore("-")
                ?.takeIf { it.isNotBlank() }
            val metaRuntime = extractRuntimeMinutes(meta)

            _uiState.update { state ->
                val posterValue = state.poster ?: meta.poster
                val backdropValue = state.backdrop ?: meta.backdropUrl
                val logoValue = state.logo ?: meta.logo
                val genresValue = state.genres?.takeIf { it.isNotBlank() } ?: metaGenres
                val yearValue = state.year?.takeIf { it.isNotBlank() } ?: metaYear
                val runtimeValue = state.runtime ?: metaRuntime
                if (state.poster == posterValue &&
                    state.backdrop == backdropValue &&
                    state.logo == logoValue &&
                    state.genres == genresValue &&
                    state.year == yearValue &&
                    state.runtime == runtimeValue
                ) {
                    state
                } else {
                    state.copy(
                        poster = posterValue,
                        backdrop = backdropValue,
                        logo = logoValue,
                        genres = genresValue,
                        year = yearValue,
                        runtime = runtimeValue
                    )
                }
            }
        }
    }

    private fun extractRuntimeMinutes(meta: Meta): Int? {
        if (season != null && episode != null) {
            return meta.videos.firstOrNull { it.season == season && it.episode == episode }?.runtime
        }
        return parseRuntimeMinutes(meta.runtime)
    }

    private fun filterByAddon(addonName: String?) {
        updateUiStateIfChanged { state ->
            if (state.selectedAddonFilter == addonName) {
                return@updateUiStateIfChanged state
            }
            val fullFiltered = if (addonName == null) {
                state.allStreams
            } else {
                state.allStreams.filter { it.addonName == addonName }
            }
            streamFilterFullList = fullFiltered
            val paginatedStreams = fullFiltered.sourceStreamPage(previousVisibleCount = 0)
            state.copy(
                selectedAddonFilter = addonName,
                filteredStreams = paginatedStreams
            )
        }
    }

    fun expandFilteredStreamsIfNeeded() {
        val current = _uiState.value.filteredStreams
        val full = streamFilterFullList
        if (current.size >= full.size) return
        updateUiStateIfChanged {
            it.copy(filteredStreams = full.sourceStreamPage(current.size + SOURCE_STREAM_PAGE_SIZE))
        }
    }

    suspend fun authorizePlaybackUrl(url: String): Boolean {
        val allowed = directDebridResolver.isPlaybackAuthorized(url, playbackProfileId, videoId, season, episode, contentType)
        if (!allowed) showDirectDebridPlaybackError(com.nuvio.tv.core.streams.SyclopPlaybackPolicy.BLOCKED_MESSAGE, false)
        return allowed
    }

    /** Manual and automatic choices share the same finite recovery queue. */
    suspend fun resolveAutomaticStreamForPlayback(stream: Stream): StreamPlaybackInfo? =
        resolveSelectedStreamForPlayback(stream, recoverSources = true, saveLastLink = true)

    /** Shared/party sources retain their explicit identity. */
    suspend fun resolveStreamForPlayback(stream: Stream, saveLastLink: Boolean = true): StreamPlaybackInfo? =
        resolveSelectedStreamForPlayback(stream, recoverSources = false, saveLastLink = saveLastLink)

    fun cancelSourceRecovery(): Boolean {
        cancelSelectedSourceFacts()
        if (sourceResolutionJob == null) return false
        newSelectedSourceTicket()
        autoPlayHandledForSession = true
        directAutoPlayFlowEnabledForSession = false
        updateUiStateIfChanged {
            it.copy(isDirectAutoPlayFlow = false, showDirectAutoPlayOverlay = false,
                externalPlayerOverlayVisible = false, directAutoPlayMessage = null,
                directAutoPlayProgress = null, sourceRecoveryAttempt = 0, sourceRecoveryTotal = 0,
                autoPlayStream = null, autoPlayPlaybackInfo = null, playbackErrorMessage = null)
        }
        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
        return true
    }

    private suspend fun resolveSelectedStreamForPlayback(stream: Stream, recoverSources: Boolean,
        saveLastLink: Boolean): StreamPlaybackInfo? = coroutineScope {
        val ticket = newSelectedSourceTicket()
        val requestJob = coroutineContext.job
        sourceResolutionJob = requestJob
        val selection = bitrateSettingsStore.activeProfileSelectionRevision
        val credentials = bitrateSettingsStore.activeCredentialRevision
        val isCurrent = {
            requestJob.isActive && credentials >= 0L && selectedSourceSelection.value == ticket &&
                bitrateSettingsStore.activeProfileId.value == playbackProfileId &&
                bitrateSettingsStore.activeProfileSelectionRevision == selection &&
                bitrateSettingsStore.activeCredentialRevision == credentials
        }
        sourceResolutionIsCurrent = isCurrent
        val ranked = _uiState.value.allStreams.toList()
        cancelStreamsLoad()
        updateUiStateIfChanged {
            it.copy(showDirectAutoPlayOverlay = true, playbackErrorMessage = null,
                directAutoPlayProgress = null, sourceRecoveryAttempt = 1, sourceRecoveryTotal = 1)
        }
        val invalidations = launch {
            com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants.registry.invalidations.collectLatest {
                if (!isCurrent() && selectedSourceSelection.value == ticket) cancelSourceRecovery()
            }
        }
        try {
            val settings = playerSettingsDataStore.playerSettings.first()
            val installed = addonRepository.getInstalledAddons().first().enabledAddons().map { it.displayName }.toSet()
            var lastAttemptedIdentity: String? = null
            val attemptedIdentities = linkedSetOf<String>()
            val outcome = resolveAutomaticStreamFallback(
                initial = stream, ranked = if (recoverSources) ranked else emptyList(),
                eligible = ::isNativeSourceDisplayEligible,
                selectCandidates = { remaining -> StreamAutoPlaySelector.selectAutoPlayCandidates(
                    streams = remaining, mode = settings.streamAutoPlayMode.takeUnless { it == StreamAutoPlayMode.MANUAL }
                        ?: StreamAutoPlayMode.FIRST_STREAM,
                    regexPattern = settings.streamAutoPlayRegex, source = settings.streamAutoPlaySource,
                    installedAddonNames = installed, selectedAddons = settings.streamAutoPlaySelectedAddons,
                    selectedPlugins = settings.streamAutoPlaySelectedPlugins)
                }, isCurrent = isCurrent,
                onAttempt = { attempt, total ->
                    if (isCurrent()) updateUiStateIfChanged {
                        it.copy(sourceRecoveryAttempt = attempt, sourceRecoveryTotal = total,
                            directAutoPlayMessage = context.getString(R.string.debrid_resolving_stream))
                    }
                }
            ) { candidate ->
                val identity = candidate.automaticSourceIdentity()
                lastAttemptedIdentity = identity
                attemptedIdentities += identity
                var failure: DirectDebridResolveResult? = null
                val playback = resolveStreamForPlaybackAttempt(candidate, isCurrent) { failure = it }
                AutomaticStreamAttempt(playback, failure)
            }
            coroutineContext.ensureActive()
            if (!isCurrent()) return@coroutineScope null
            outcome.failure?.let { failure ->
                showDirectDebridResolutionFailure(failure)
                updateUiStateIfChanged {
                    if (it.sourceResolutionFailure == null) it else it.copy(sourceFailedStreamKey = lastAttemptedIdentity,
                        sourceAttemptedStreamKeys = attemptedIdentities.toSet())
                }
            }
            val selected = outcome.playback ?: return@coroutineScope null
            val playback = selected.playback
            val url = playback.url ?: return@coroutineScope null
            val ownsSelected = { isCurrent() && selected.inspectionVersion == selectedSourceFactsVersion }
            sourceResolutionIsCurrent = ownsSelected
            // A queued edit can outlive an individual grant even if the account hasn't changed.
            if (saveLastLink) {
                val permitted = directDebridResolver.preparePlaybackPermitCheck(url)
                val mayPersist = { ownsSelected() && permitted() }
                saveSelectedPlayback(playback, mayPersist)
                if (!ownsSelected()) return@coroutineScope null
                if (mayPersist()) persistBingeGroupForPlayback(playback, mayPersist)
                // Both writes can suspend. Revalidate the full media context before handoff.
                if (!authorizeSelectedPlayback(url, ownsSelected)) return@coroutineScope null
            }
            coroutineContext.ensureActive()
            if (!ownsSelected()) return@coroutineScope null
            val expectedEntry = commitSelectedFile(selected, ownsSelected)
            if (!ownsSelected()) return@coroutineScope null
            StreamSidecarSubtitles.set(url, selected.source.subtitles)
            scheduleSelectedSourceFacts(selected.source, url, expectedEntry, ticket, selection, credentials)
            playback
        } finally {
            invalidations.cancel()
            if (selectedSourceSelection.value == ticket) {
                sourceResolutionJob = null
                sourceResolutionIsCurrent = null
                updateUiStateIfChanged {
                    it.copy(sourceRecoveryAttempt = 0, sourceRecoveryTotal = 0,
                        showDirectAutoPlayOverlay = false, directAutoPlayMessage = null)
                }
            }
        }
    }

    private suspend fun resolveStreamForPlaybackAttempt(stream: Stream,
        isCurrent: () -> Boolean, onResolutionFailure: (DirectDebridResolveResult) -> Unit): SelectedPlayback? {
        if (stream.serverTarget != null || stream.youTubeIdToResolve() != null) {
            showDirectDebridPlaybackError(com.nuvio.tv.core.streams.SyclopPlaybackPolicy.BLOCKED_MESSAGE, false)
            return null
        }
        if (!directDebridResolver.shouldResolveToPlayableStream(stream)) {
            Log.d(TAG, "resolveStreamForPlayback: no debrid resolve needed, using direct URL")
            val direct = stream.getStreamUrl()
            if (direct == null) return null
            return prepareSelectedSource(stream, getStreamForPlayback(stream, registerSidecars = false), isCurrent)
        }

        Log.d(TAG, "resolveStreamForPlayback: starting debrid resolve for stream=${stream.name} addon=${stream.addonName}")
        val resolveStartMs = System.currentTimeMillis()

        val showLoadingStatus = _uiState.value.sourceRecoveryAttempt > 0 ||
            playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.debrid_resolving_stream)
                } else {
                    null
                },
                playbackErrorMessage = null
            )
        }

        val basePlaybackInfo = getStreamForPlayback(stream, registerSidecars = false)
        val result = directDebridResolver.resolve(stream, season, episode, nativeVideoId = videoId,
            nativeMediaType = contentType, onProviderAttempt = { providerId ->
            if (isCurrent()) updateUiStateIfChanged {
                it.copy(directAutoPlayMessage = if (showLoadingStatus)
                    context.getString(R.string.syclop_debrid_trying_service, com.nuvio.tv.core.debrid.DebridProviders.displayName(providerId)) else null)
            }
        })
        val resolveMs = System.currentTimeMillis() - resolveStartMs
        Log.d(TAG, "resolveStreamForPlayback: debrid resolve completed in ${resolveMs}ms result=${result::class.simpleName}")
        kotlin.coroutines.coroutineContext.ensureActive()
        if (!isCurrent()) return null

        return when (result) {
            is DirectDebridResolveResult.Success -> {
                cancelStreamsLoad()
                val resolved = basePlaybackInfo.copy(
                    url = result.url,
                    isExternal = false,
                    isTorrent = false,
                    headers = null,
                    filename = result.filename ?: basePlaybackInfo.filename,
                    videoSize = result.videoSize
                )
                val resolvedSource = stream.copy(nativeResolvedProviderId = result.providerId)
                prepareSelectedSource(resolvedSource, resolved, isCurrent, freshNativeFile = true)
            }
            else -> {
                onResolutionFailure(result)
                null
            }
        }
    }

    private fun showDirectDebridResolutionFailure(result: DirectDebridResolveResult) {
        val message = when (result) {
            is DirectDebridResolveResult.Failure -> result.detail.localizedMessage(context.resources)
            DirectDebridResolveResult.MissingApiKey -> context.getString(R.string.debrid_missing_api_key)
            DirectDebridResolveResult.NotCached -> context.getString(R.string.syclop_debrid_not_ready)
            DirectDebridResolveResult.Stale -> context.getString(R.string.debrid_stale_stream)
            DirectDebridResolveResult.Error -> context.getString(R.string.debrid_resolution_failed)
            is DirectDebridResolveResult.Success -> return
        }
        showDirectDebridPlaybackError(message, refreshStreams = result == DirectDebridResolveResult.Stale,
            failure = result.recoveryFailure())
    }

    private suspend fun authorizeSelectedPlayback(url: String, isCurrent: () -> Boolean): Boolean {
        if (!isCurrent()) return false
        val allowed = directDebridResolver.isPlaybackAuthorized(url, playbackProfileId, videoId, season, episode, contentType)
        if (!isCurrent()) return false
        if (!allowed) showDirectDebridPlaybackError(com.nuvio.tv.core.streams.SyclopPlaybackPolicy.BLOCKED_MESSAGE, false)
        return allowed
    }

    private data class SelectedPlayback(
        val source: Stream,
        val playback: StreamPlaybackInfo,
        val inspectionVersion: Long,
        val freshNativeFile: Boolean
    )

    private suspend fun prepareSelectedSource(stream: Stream, playback: StreamPlaybackInfo, isCurrent: () -> Boolean,
        freshNativeFile: Boolean = false): SelectedPlayback? {
        val url = playback.url ?: return null
        if (!isCurrent() || !syncBitrateMetadataScope() || !authorizeSelectedPlayback(url, isCurrent)) return null
        return SelectedPlayback(stream, playback, selectedSourceFactsVersion, freshNativeFile)
    }

    /** Only the authorized winner can replace the displayed file and discard its predecessor's tracks. */
    private fun commitSelectedFile(winner: SelectedPlayback, isCurrent: () -> Boolean): Stream? {
        val stream = winner.source
        val key = stream.stableKey(0)
        val previous = nativeMetadataStreams[key]
        if (!winner.freshNativeFile) return previous
        bitrateJob?.cancel()
        bitrateRequestKey = null
        val selected = stream.copy(nativeFileMetadata = com.nuvio.tv.core.debrid.freshNativeResolvedFileMetadata(
            previous?.nativeFileMetadata ?: stream.nativeFileMetadata, winner.playback.videoSize,
            key.substringBeforeLast('|')))
        nativeMetadataStreams[key] = selected
        trimNativeMetadata(key)
        publishSelectedSourceMetadata(key, selected) { isCurrent() && nativeMetadataStreams[key] === selected }
        return selected
    }

    private fun trimNativeMetadata(selectedKey: String) {
        while (nativeMetadataStreams.size > 128) {
            val oldest = nativeMetadataStreams.keys.firstOrNull { it != selectedKey } ?: break
            nativeMetadataStreams.remove(oldest)
        }
    }

    /** Update the selected row in place. Sorting is coalesced until the picker resumes. */
    private fun publishSelectedSourceMetadata(key: String, selected: Stream, isCurrent: () -> Boolean) {
        fun update(rows: List<Stream>) = rows.map { row ->
            if (row.stableKey(0) != key) row else row.copy(nativeFileMetadata = selected.nativeFileMetadata,
                nativeResolvedProviderId = selected.nativeResolvedProviderId ?: row.nativeResolvedProviderId)
        }
        updateUiStateIfChanged { state ->
            if (!isCurrent() || state.allStreams.none { it.stableKey(0) == key }) return@updateUiStateIfChanged state
            val all = update(state.allStreams)
            val filtered = update(state.filteredStreams)
            if (!isCurrent()) return@updateUiStateIfChanged state
            streamFilterFullList = update(streamFilterFullList)
            selectedSourceRankingPending = true
            state.copy(allStreams = all, filteredStreams = filtered)
        }
    }

    private fun scheduleSelectedSourceFacts(stream: Stream, url: String, expectedEntry: Stream?,
        ticket: Long, selection: Long, credentials: Long) {
        cancelSelectedSourceFacts(invalidatePending = false)
        val settings = bitrateSettings ?: return
        val key = stream.stableKey(0)
        val selected = expectedEntry ?: stream
        val initialGrantRevision = com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants.registry.invalidations.value
        lateinit var job: Job
        fun current() = job.isActive && selectedSourceFactsJob === job && selectedSourceSelection.value == ticket &&
            credentials >= 0L && bitrateSettingsStore.activeProfileId.value == playbackProfileId &&
            bitrateSettingsStore.activeProfileSelectionRevision == selection &&
            bitrateSettingsStore.activeCredentialRevision == credentials && bitrateSettings == settings
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val invalidations = launch {
                try {
                    combine(bitrateSettingsStore.activeProfileId,
                        com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants.registry.invalidations) { _, revision -> revision
                    }.collectLatest { revision ->
                        if (!current() ||
                            (revision != initialGrantRevision && !directDebridResolver.isPlaybackAuthorized(
                                url, playbackProfileId, videoId, season, episode, contentType))) job.cancel()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    job.cancel()
                }
            }
            try {
                withTimeoutOrNull(SELECTED_SOURCE_FACTS_TIMEOUT_MS) {
                    if (!current()) return@withTimeoutOrNull
                    val result = selectedSourceFacts.inspect(url, playbackProfileId, selectedSourceSelection, ticket)
                        ?: return@withTimeoutOrNull
                    ensureActive()
                    if (!current() || !directDebridResolver.isPlaybackAuthorized(
                            url, playbackProfileId, videoId, season, episode, contentType)) return@withTimeoutOrNull
                    ensureActive()
                    if (!current()) return@withTimeoutOrNull
                    val previous = selected.nativeFileMetadata
                    val tracks = result.tracks ?: previous?.verifiedTracks
                    val duration = tracks?.durationMillis
                    val metadata = (previous ?: com.nuvio.tv.domain.model.StreamFileMetadata()).copy(
                        selectedFileBytes = result.fileBytes ?: previous?.selectedFileBytes,
                        durationMillis = duration ?: previous?.durationMillis,
                        durationOrigin = if (duration != null) com.nuvio.tv.domain.model.StreamDurationOrigin.NATIVE_CONTAINER else previous?.durationOrigin,
                        sourceIdentity = key.substringBeforeLast('|'), verifiedTracks = tracks)
                    val enriched = selected.copy(nativeFileMetadata = metadata)
                    var published = false
                    nativeMetadataStreams.compute(key) { _, existing ->
                        if (existing !== expectedEntry || !current()) existing
                        else enriched.also { published = true }
                    }
                    if (!published || !current()) return@withTimeoutOrNull
                    bitrateJob?.cancel()
                    bitrateRequestKey = null
                    trimNativeMetadata(key)
                    // Metadata-only publication never synchronizes scope or clears UI errors.
                    publishSelectedSourceMetadata(key, enriched) { current() && nativeMetadataStreams[key] === enriched }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional selected-file facts cannot change playback or user-facing errors.
            } finally {
                invalidations.cancel()
                if (selectedSourceFactsJob === job) selectedSourceFactsJob = null
            }
        }
        selectedSourceFactsJob = job
        job.start()
    }

    private suspend fun prepareServerStream(stream: Stream, target: ServerPlaybackTarget): StreamPlaybackInfo? {
        val session = try {
            serverPlayback.prepare(target)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null,
                    playbackErrorMessage = context.getString(error.serverPlaybackMessageRes())
                )
            }
            return null
        }
        StreamSidecarSubtitles.set(session.url, session.subtitles + stream.subtitles)
        return getStreamForPlayback(stream).copy(
            url = session.url,
            headers = session.headers.takeIf { it.isNotEmpty() },
            isServerStream = true
        )
    }

    private suspend fun resolveYouTubeStreamForPlayback(stream: Stream): StreamPlaybackInfo? {
        Log.d(TAG, "resolveStreamForPlayback: resolving YouTube stream=${stream.name} addon=${stream.addonName}")
        val showLoadingStatus = playerSettingsDataStore.playerSettings.first().showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.youtube_resolving_stream)
                } else {
                    null
                },
                playbackErrorMessage = null
            )
        }

        val resolved = youTubeStreamResolver.resolve(stream)
        if (resolved == null) {
            showDirectDebridPlaybackError(context.getString(R.string.youtube_resolution_failed), refreshStreams = false)
            return null
        }
        if (!_uiState.value.isDirectAutoPlayFlow) {
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    directAutoPlayMessage = null
                )
            }
        } else {
            updateUiStateIfChanged {
                it.copy(directAutoPlayMessage = null)
            }
        }
        // The resolved URL stops working after a few hours, so it isn't kept for reusing the last link.
        return getStreamForPlayback(resolved)
    }

    fun onPlaybackErrorShown() {
        updateUiStateIfChanged { if (it.sourceResolutionFailure == null) it.copy(playbackErrorMessage = null) else it }
    }

    fun dismissSourceResolutionFailure() {
        updateUiStateIfChanged { it.copy(playbackErrorMessage = null, sourceResolutionFailure = null,
            sourceFailedStreamKey = null, sourceAttemptedStreamKeys = emptySet()) }
    }

    fun onInternalPlayerLaunching() {
        streamRepository.setLocalPluginSearchPaused(true)
        updateUiStateIfChanged {
            it.copy(showDirectAutoPlayOverlay = false, directAutoPlayMessage = null)
        }
    }

    /**
     * Returns true if an external player is currently active (launched but not yet returned).
     * Used to keep the overlay visible while external player is on screen.
     */
    fun isExternalPlayerActive(): Boolean = externalPlaybackTracker.isTracking

    fun isExternalPlayerAutoLaunch(): Boolean = externalPlaybackTracker.isAutoLaunch

    /** True when this screen was reached by an auto-next that the user has since aborted, so its
     *  pending auto-launch should be skipped (fall back to the source list). */
    fun isAutoNextContinuationAborted(): Boolean = externalPlaybackTracker.isAutoNextContinuationAborted()

    fun consumeAbortedAutoNextContinuation() = externalPlaybackTracker.consumeAbortedAutoNextContinuation()

    /** Release the MainActivity auto-next loader once this Stream screen has settled. Hides the
     *  overlay only; it must not abort the chain, or a fast settle would suppress the next advance. */
    fun dismissExternalAutoNextOverlay(forceRelease: Boolean = false) {
        externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = forceRelease)
    }

    /** Set to true when external player is launched, reset on stop. */
    private var externalPlayerLaunched = false
    private var externalPlayerLaunchTimeMs = 0L

    // Foreground gate for the stuck-loader timeout; healthy external playback
    // backgrounds us (ON_STOP). True at init since the screen starts visible.
    private val hostInForeground = MutableStateFlow(true)

    fun onHostStopped() {
        hostInForeground.value = false
    }
    private var externalOverlayHideJob: kotlinx.coroutines.Job? = null

    fun stopExternalPlayerTracking() {
        if (!externalPlayerLaunched) return
        // Ignore if called during subtitle fetch (MAX_VALUE) or within 500ms of
        // actual player launch — this is a spurious ON_RESUME from DisposableEffect
        // registration, not a real return from external player.
        if (externalPlayerLaunchTimeMs == Long.MAX_VALUE) return
        if (System.currentTimeMillis() - externalPlayerLaunchTimeMs < 500L) return
        externalPlayerLaunched = false
        externalPlayerLaunchTimeMs = 0L
        if (isTorrentStreamStarted) {
            torrentService.stopStream()
            isTorrentStreamStarted = false
        }
        if (com.nuvio.tv.core.player.ZidooPlayerMonitor.isZidooDevice()) {
            externalPlaybackTracker.dismissOverlayOnly()
        } else {
            externalPlaybackTracker.stopTracking()
        }
        streamRepository.setLocalPluginSearchPaused(false)
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                directAutoPlayProgress = null
            )
        }
        // Secondary cover. The primary flash fix is the tracker's auto-next loader (raised in
        // MainActivity.onStart on return); this just keeps the stream-screen loader up ~0.7s so
        // the episode list can't paint underneath during the handoff. On auto-next, navigation
        // replaces this screen first; on a plain exit the cover lingers ~0.7s then the list shows.
        externalOverlayHideJob?.cancel()
        externalOverlayHideJob = viewModelScope.launch {
            kotlinx.coroutines.delay(700L)
            updateUiStateIfChanged { it.copy(externalPlayerOverlayVisible = false) }
        }
    }

    private fun showDirectDebridPlaybackError(message: String, refreshStreams: Boolean,
        failure: DirectDebridFailure? = null) {
        directAutoPlayFlowEnabledForSession = false
        updateUiStateIfChanged {
            it.copy(
                isDirectAutoPlayFlow = false,
                showDirectAutoPlayOverlay = false,
                directAutoPlayMessage = null,
                autoPlayStream = null,
                playbackErrorMessage = message,
                sourceResolutionFailure = failure,
                sourceFailedStreamKey = if (failure == null) null else it.sourceFailedStreamKey,
                sourceAttemptedStreamKeys = if (failure == null) emptySet() else it.sourceAttemptedStreamKeys
            )
        }
        if (refreshStreams) {
            loadStreams(forceRefresh = true)
        }
    }

    /**
     * Gets the selected stream for playback
     */
    private fun getStreamForPlayback(stream: Stream, registerSidecars: Boolean = true): StreamPlaybackInfo {
        cancelStreamsLoad()
        val playbackInfo = StreamPlaybackInfo(
            url = stream.getStreamUrl(),
            title = _uiState.value.title,
            streamName = stream.name ?: stream.addonName,
            year = year,
            isExternal = stream.isExternal(),
            isTorrent = stream.isTorrent(),
            infoHash = stream.getEffectiveInfoHash(),
            ytId = stream.ytId,
            headers = stream.behaviorHints?.proxyHeaders?.request,
            contentId = contentId ?: videoId.substringBefore(":"),  // Use explicit contentId or extract from videoId
            contentType = contentType,
            contentName = contentName ?: title,
            poster = poster,
            backdrop = backdrop,
            logo = logo,
            videoId = videoId,
            season = season,
            episode = episode,
            episodeTitle = episodeName,
            bingeGroup = stream.behaviorHints?.bingeGroup,
            profileId = playbackProfileId,
            filename = stream.behaviorHints?.filename,
            videoHash = stream.behaviorHints?.videoHash,
            videoSize = stream.behaviorHints?.videoSize,
            addonName = stream.addonName,
            addonLogo = stream.addonLogo,
            streamDescription = stream.description,
            fileIdx = stream.getEffectiveFileIdx(),
            sources = stream.sources,
            contentLanguage = contentLanguage,
            audioDelayMs = stream.behaviorHints?.audioDelayMs,
            audioDelayLanguage = stream.behaviorHints?.audioDelayLanguage
        )
        if (registerSidecars) StreamSidecarSubtitles.set(playbackUrlFor(playbackInfo), stream.subtitles)

        return playbackInfo
    }

    private suspend fun saveSelectedPlayback(playback: StreamPlaybackInfo, isCurrent: () -> Boolean) {
        val url = playback.url?.takeIf { it.isNotBlank() && !playback.isExternal } ?: return
        if (!isCurrent()) return
        streamLinkCacheDataStore.save(contentKey = streamCacheKey, url = url,
            streamName = playback.streamName, headers = playback.headers, filename = playback.filename,
            videoHash = playback.videoHash, videoSize = playback.videoSize, infoHash = playback.infoHash,
            fileIdx = playback.fileIdx, sources = playback.sources, bingeGroup = playback.bingeGroup,
            contentLanguage = contentLanguage, year = year, audioDelayMs = playback.audioDelayMs,
            audioDelayLanguage = playback.audioDelayLanguage, profileId = playback.profileId, isCurrent = isCurrent)
    }

    private suspend fun persistBingeGroupForPlayback(playbackInfo: StreamPlaybackInfo, isCurrent: () -> Boolean = { true }) {
        val cid = playbackInfo.contentId?.takeIf { it.isNotBlank() } ?: return
        bingeGroupCacheDataStore.replace(cid, playbackInfo.bingeGroup, playbackInfo.filename, playbackInfo.infoHash,
            profileId = playbackInfo.profileId, isCurrent = isCurrent)
    }

    override fun onCleared() {
        super.onCleared()
        cancelSelectedSourceFacts()
        if (isTorrentStreamStarted) {
            torrentService.stopStream()
            isTorrentStreamStarted = false
        }
        externalOverlayHideJob?.cancel()
        streamLoadScope?.cancel()
        streamLoadScope = null
        streamLoadJob = null
        sourceChipErrorDismissJob?.cancel()
    }

    /**
     * Get the resume position (in ms) for the given playback info.
     * Returns 0 if no progress is saved.
     */
    suspend fun getResumePositionMs(playbackInfo: StreamPlaybackInfo): Long {
        val contentId = playbackInfo.contentId ?: return 0L
        val progress = if (playbackInfo.season != null && playbackInfo.episode != null) {
            watchProgressRepository.getEpisodeProgress(
                contentId,
                playbackInfo.season,
                playbackInfo.episode,
                playbackInfo.profileId
            )
        } else {
            watchProgressRepository.getProgress(contentId, playbackInfo.profileId)
        }
        val wp = progress.first() ?: return 0L
        // Don't resume if completed
        if (wp.isCompleted()) return 0L
        return wp.position
    }

    /**
     * Launch external player via the centralized [ExternalPlaybackTracker].
     * Handles metadata, keep-alive service, Zidoo polling, and ActivityResult - all
     * independently of composable lifecycle.
     *
     * If "Forward subtitles to external player" is enabled, fetches subtitles in
     * preferred language before launching (with overlay feedback).
     */
    suspend fun launchExternalPlayer(
        playbackInfo: StreamPlaybackInfo,
        url: String,
        resumePositionMs: Long = 0L,
        startFromBeginning: Boolean = false,
        autoLaunch: Boolean = false,
        context: android.content.Context
    ): Boolean {
        if (playbackInfo.isTorrent || !authorizePlaybackUrl(url)) return false
        val launched = try {
            prepareExternalPlayer(playbackInfo, url, resumePositionMs, startFromBeginning, autoLaunch, context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            updateUiStateIfChanged {
                it.copy(playbackErrorMessage = context.getString(R.string.player_stream_error_open_external_link_failed))
            }
            false
        }
        if (!launched) {
            streamRepository.setLocalPluginSearchPaused(false)
            externalPlayerLaunched = false
            externalPlayerLaunchTimeMs = 0L
            updateUiStateIfChanged {
                it.copy(
                    showDirectAutoPlayOverlay = false,
                    externalPlayerOverlayVisible = false,
                    directAutoPlayMessage = null,
                    directAutoPlayProgress = null
                )
            }
            externalPlaybackTracker.releaseAutoNextOverlay(forceRelease = true)
        }
        return launched
    }

    private suspend fun prepareExternalPlayer(
        playbackInfo: StreamPlaybackInfo,
        url: String,
        resumePositionMs: Long,
        startFromBeginning: Boolean,
        autoLaunch: Boolean,
        context: android.content.Context
    ): Boolean {
        streamRepository.setLocalPluginSearchPaused(true)
        externalOverlayHideJob?.cancel()
        // Preserve the current message; blanking it made the card's Crossfade flash
        // empty before the subtitle/skip fetch set the next one.
        updateUiStateIfChanged {
            it.copy(
                showDirectAutoPlayOverlay = true,
                externalPlayerOverlayVisible = true
            )
        }

        // Persist only the stream that actually launches. A missing group clears stale reuse state.
        persistBingeGroupForPlayback(playbackInfo)

        var playUrl = url
        if (playbackInfo.isTorrent || url.startsWith("torrent:")) {
            val torrentSettingsData = torrentSettings.settings.first()
            val statsHidden = torrentSettingsData.hideTorrentStats

            updateUiStateIfChanged {
                it.copy(
                    directAutoPlayMessage = context.getString(R.string.player_torrent_starting_engine),
                    directAutoPlayProgress = null
                )
            }
            
            val fileLimit = playbackInfo.videoSize ?: Long.MAX_VALUE
            val preloadTarget = minOf(5_242_880L, fileLimit)

            val preloadCompleted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val statsJob = viewModelScope.launch {
                torrentService.state.collectLatest { torrentState ->
                    when (torrentState) {
                        is TorrentState.Idle -> { /* No-op */ }
                        is TorrentState.Connecting -> {
                            updateUiStateIfChanged {
                                it.copy(
                                    directAutoPlayMessage = context.getString(R.string.player_torrent_connecting_peers),
                                    directAutoPlayProgress = null
                                )
                            }
                        }
                        is TorrentState.Streaming -> {
                            val message = if (statsHidden) {
                                null
                            } else {
                                val speed = formatSpeed(context, torrentState.downloadSpeed)
                                val peerInfo = context.getString(R.string.player_torrent_peer_info, torrentState.seeds, torrentState.peers)
                                val mbLoaded = formatMB(context, torrentState.loadedBytes)
                                context.getString(R.string.player_torrent_loading_status, mbLoaded, peerInfo, speed)
                            }

                            val progress = (torrentState.deliveredBytes.toFloat() / preloadTarget).coerceIn(0f, 1f)

                            updateUiStateIfChanged {
                                it.copy(
                                    directAutoPlayMessage = message,
                                    directAutoPlayProgress = progress
                                )
                            }

                            if (torrentState.deliveredBytes >= preloadTarget) {
                                preloadCompleted.complete(Unit)
                            }
                        }
                        is TorrentState.Error -> {
                            preloadCompleted.completeExceptionally(Exception(torrentState.message))
                        }
                    }
                }
            }

            var call: okhttp3.Call? = null
            var fetchJob: kotlinx.coroutines.Job? = null
            try {
                val trackers = playbackInfo.sources
                    ?.filter { it.startsWith("tracker:") }
                    ?.map { it.removePrefix("tracker:") }
                    ?: emptyList()
                val localUrl = torrentService.startStream(
                    infoHash = playbackInfo.infoHash ?: "",
                    fileIdx = playbackInfo.fileIdx,
                    filename = playbackInfo.filename,
                    trackers = trackers
                )
                playUrl = localUrl
                isTorrentStreamStarted = true

                val client = okhttp3.OkHttpClient.Builder()
                    .dns(com.nuvio.tv.core.network.IPv4FirstDns())
                    .socketFactory(com.nuvio.tv.core.network.NoDelaySocketFactory)
                    .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                    .build()
                val request = okhttp3.Request.Builder()
                    .url(localUrl)
                    .build()
                val activeCall = client.newCall(request)
                call = activeCall

                fetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    try {
                        activeCall.execute().use { response ->
                            if (response.isSuccessful) {
                                val byteStream = response.body?.byteStream()
                                val buffer = ByteArray(16384)
                                while (this@launch.isActive) {
                                    val read = byteStream?.read(buffer) ?: -1
                                    if (read == -1) break
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Preload background HTTP request cancelled or failed: ${e.message}")
                    }
                }

                val preloaded = kotlinx.coroutines.withTimeoutOrNull(60_000L) {
                    preloadCompleted.await()
                    true
                } ?: false

                if (!preloaded) {
                    throw Exception(context.getString(R.string.torrent_error_start_timeout, 60))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                updateUiStateIfChanged {
                    it.copy(
                        playbackErrorMessage = context.getString(
                            R.string.player_error_failed_start_torrent,
                            e.message ?: context.getString(R.string.error_unknown)
                        )
                    )
                }
                return false
            } finally {
                call?.cancel()
                fetchJob?.cancel()
                statsJob.cancel()
                if (!externalPlayerLaunched && isTorrentStreamStarted) {
                    torrentService.stopStream()
                    isTorrentStreamStarted = false
                }
            }
        }

        externalPlayerLaunched = true
        // Block stopExternalPlayerTracking during subtitle fetch and player launch.
        // Will be set to real timestamp right before the player intent is sent.
        externalPlayerLaunchTimeMs = Long.MAX_VALUE

        val contentId = playbackInfo.contentId ?: videoId.substringBefore(":")
        val metadata = com.nuvio.tv.core.player.ExternalPlaybackMetadata(
            contentId = contentId,
            contentType = playbackInfo.contentType ?: "movie",
            contentName = playbackInfo.contentName ?: playbackInfo.title,
            poster = playbackInfo.poster,
            backdrop = playbackInfo.backdrop,
            logo = playbackInfo.logo,
            videoId = playbackInfo.videoId ?: contentId,
            season = playbackInfo.season,
            episode = playbackInfo.episode,
            episodeTitle = playbackInfo.episodeTitle,
            year = playbackInfo.year,
            profileId = playbackInfo.profileId
        )

        val settings = playerSettingsDataStore.playerSettings.first()
        val subtitleInputs = if (settings.externalPlayerForwardSubtitles) {
            fetchSubtitlesForExternalPlayer(metadata, playbackInfo, settings)
        } else {
            null
        }
        if (settings.externalPlayerSendSkipSegments) {
            updateUiStateIfChanged {
                it.copy(
                    directAutoPlayMessage = if (settings.showPlayerLoadingStatus) {
                        context.getString(R.string.external_player_loading_skip_segments)
                    } else {
                        null
                    },
                    directAutoPlayProgress = null
                )
            }
        }

        // Set timestamp right before actual launch so the 500ms guard
        // protects against spurious ON_RESUME after the player intent is sent.
        externalPlayerLaunchTimeMs = System.currentTimeMillis()

        return externalPlaybackTracker.launchPlayer(
            metadata = metadata,
            url = playUrl,
            title = metadata.buildPlayerTitle(),
            headers = playbackInfo.headers,
            resumePositionMs = resumePositionMs,
            startFromBeginning = startFromBeginning,
            subtitles = subtitleInputs,
            autoLaunch = autoLaunch,
            nextEpisodeSnapshot = playbackMetaVideos?.let { videos ->
                externalPlaybackTracker.resolveNextEpisodeSnapshot(metadata, videos)
            },
            context = context
        )
    }

    /**
     * Fetch subtitles in preferred language for external player.
     * Shows "Loading subtitles..." on overlay during fetch.
     * Returns null on failure (player launches without subtitles).
     */
    private suspend fun fetchSubtitlesForExternalPlayer(
        metadata: com.nuvio.tv.core.player.ExternalPlaybackMetadata,
        playbackInfo: StreamPlaybackInfo,
        settings: PlayerSettings
    ): List<com.nuvio.tv.core.player.SubtitleInput>? {
        val preferred = settings.subtitleStyle.preferredLanguage.trim().lowercase()
        if (preferred == "none") return null

        val preferredLanguages = listOfNotNull(
            preferred,
            settings.subtitleStyle.secondaryPreferredLanguage?.trim()?.lowercase()
                ?.takeIf { it != "none" && it.isNotBlank() }
        ).distinct()

        if (preferredLanguages.isEmpty()) return null

        val showLoadingStatus = settings.showPlayerLoadingStatus
        updateUiStateIfChanged {
            it.copy(
                directAutoPlayMessage = if (showLoadingStatus) {
                    context.getString(R.string.subtitle_loading_addon)
                } else {
                    null
                }
            )
        }

        return try {
            val addonSubtitles = subtitleRepository.getSubtitles(
                type = metadata.contentType,
                id = metadata.contentId,
                videoId = metadata.videoId,
                videoHash = playbackInfo.videoHash,
                videoSize = playbackInfo.videoSize,
                filename = playbackInfo.filename,
                onProgress = { completed, total, addonName ->
                    val msg = if (completed == 0) {
                        context.getString(R.string.player_loading_subtitles_from, total)
                    } else if (addonName != null) {
                        context.getString(R.string.player_loading_subtitles_addon, addonName, completed, total)
                    } else {
                        context.getString(R.string.player_loading_subtitles_progress, completed, total)
                    }
                    if (showLoadingStatus) {
                        updateUiStateIfChanged { it.copy(directAutoPlayMessage = msg) }
                    }
                }
            )
            val allSubtitles = (
                StreamSidecarSubtitles.forUrl(playbackUrlFor(playbackInfo).orEmpty()) + addonSubtitles
            ).distinctBy { "${it.id}|${it.url}" }

            // Filter to preferred languages only
            val filtered = allSubtitles.filter { subtitle ->
                preferredLanguages.any { lang ->
                    com.nuvio.tv.ui.screens.player.PlayerSubtitleUtils.matchesLanguageCode(
                        subtitle.lang, lang
                    )
                }
            }

            if (filtered.isEmpty()) {
                Log.d(TAG, "No subtitles found for preferred languages: $preferredLanguages")
                null
            } else {
                Log.d(TAG, "Found ${filtered.size} subtitles for external player, downloading to cache...")
                val inputs = filtered.map { subtitle ->
                    com.nuvio.tv.core.player.SubtitleInput(
                        url = subtitle.url,
                        name = "${subtitle.getDisplayLanguage()} - ${subtitle.addonName}",
                        lang = subtitle.lang
                    )
                }
                // Download subtitle files to local cache and convert to content:// URIs
                subtitleFileCache.cacheSubtitles(inputs)
            }
        } catch (e: Exception) {
            Log.w(TAG, "External subtitle lookup failed (${e.javaClass.simpleName}).")
            null
        }
    }

    /**
     * Save watch progress returned by an external player.
     * Called when the external player returns position/duration data via ActivityResult.
     *
     * Sends both scrobbleStart + scrobbleStop to Trakt so the playback session is properly
     * recorded (Trakt requires an active session before stop will persist progress).
     */
    fun saveExternalPlayerProgress(
        playbackInfo: StreamPlaybackInfo,
        positionMs: Long,
        durationMs: Long?
    ) {
        val contentId = playbackInfo.contentId ?: return
        val videoId = playbackInfo.videoId ?: contentId
        val effectiveDuration = durationMs ?: 0L

        viewModelScope.launch {
            val progress = WatchProgress(
                contentId = contentId,
                contentType = playbackInfo.contentType ?: "movie",
                name = playbackInfo.contentName ?: playbackInfo.title,
                poster = playbackInfo.poster,
                backdrop = playbackInfo.backdrop,
                logo = playbackInfo.logo,
                videoId = videoId,
                season = playbackInfo.season,
                episode = playbackInfo.episode,
                episodeTitle = playbackInfo.episodeTitle,
                position = positionMs,
                duration = effectiveDuration,
                lastWatched = System.currentTimeMillis()
            )
            Log.d(TAG, "Saving external player progress: pos=${positionMs}ms, dur=${effectiveDuration}ms, " +
                "content=$contentId, video=$videoId")
            watchProgressRepository.saveProgress(progress, playbackInfo.profileId)

            val progressPercent = if (effectiveDuration > 0L) {
                (positionMs.toFloat() / effectiveDuration.toFloat() * 100f).coerceIn(0f, 100f)
            } else {
                0f
            }
            if (progressPercent > 0f) {
                val scrobbleItem = buildScrobbleItem(playbackInfo)
                if (scrobbleItem != null) {
                    trackingScrobbleCoordinator.scrobble(
                        TrackingScrobbleAction.START,
                        TrackingScrobbleEvent(scrobbleItem, 0.0)
                    )
                    trackingScrobbleCoordinator.scrobble(
                        TrackingScrobbleAction.STOP,
                        TrackingScrobbleEvent(scrobbleItem, progressPercent.toDouble())
                    )
                }
            }
        }
    }

    private fun buildScrobbleItem(playbackInfo: StreamPlaybackInfo): TrackingMediaReference? {
        val rawContentId = playbackInfo.contentId ?: return null
        val reference = buildTrackingMediaReference(
            contentType = playbackInfo.contentType ?: "movie",
            parentMetaId = rawContentId,
            videoId = playbackInfo.videoId,
            title = playbackInfo.contentName ?: playbackInfo.title,
            releaseInfo = playbackInfo.year,
            seasonNumber = playbackInfo.season,
            episodeNumber = playbackInfo.episode,
            episodeTitle = playbackInfo.episodeTitle
        )
        return reference.takeIf { media ->
            media.hasResolvableIdentity &&
                (media.kind == TrackingMediaKind.MOVIE ||
                    media.kind == TrackingMediaKind.ANIME ||
                    media.episode != null)
        }
    }

}

data class StreamPlaybackInfo(
    val url: String?,
    val title: String,
    val streamName: String,
    val year: String?,
    val isExternal: Boolean,
    val isTorrent: Boolean,
    val infoHash: String?,
    val ytId: String?,
    val headers: Map<String, String>?,
    // Watch progress metadata
    val contentId: String?,
    val contentType: String?,
    val contentName: String?,
    val poster: String?,
    val backdrop: String?,
    val logo: String?,
    val videoId: String?,
    val season: Int?,
    val episode: Int?,
    val episodeTitle: String?,
    val bingeGroup: String?,
    val profileId: Int,
    val filename: String? = null,
    val videoHash: String? = null,
    val videoSize: Long? = null,
    val addonName: String? = null,
    val addonLogo: String? = null,
    val streamDescription: String? = null,
    val fileIdx: Int? = null,
    val sources: List<String>? = null,
    val contentLanguage: String? = null,
    val audioDelayMs: Int? = null,
    val audioDelayLanguage: String? = null,
    val isServerStream: Boolean = false
)

private fun playbackUrlFor(playbackInfo: StreamPlaybackInfo): String? =
    playbackInfo.url?.takeIf { it.isNotBlank() }
        ?: if (playbackInfo.isTorrent) playbackInfo.infoHash?.let { "torrent://$it" } else null

private fun Stream.isReadyForDebridPreparation(): Boolean =
    getStreamUrl() == null &&
        (isDirectDebrid() || (needsLocalDebridResolve() && debridCacheStatus?.state == StreamDebridCacheState.CACHED))

private fun formatSpeed(context: android.content.Context, bytesPerSec: Long): String {
    return when {
        bytesPerSec >= 1_048_576 -> context.getString(R.string.unit_speed_mb_s, String.format("%.1f", bytesPerSec / 1_048_576.0))
        bytesPerSec >= 1_024 -> context.getString(R.string.unit_speed_kb_s, String.format("%.0f", bytesPerSec / 1_024.0))
        else -> context.getString(R.string.unit_speed_b_s, bytesPerSec)
    }
}

private fun formatMB(context: android.content.Context, bytes: Long): String =
    context.getString(R.string.unit_size_mb, String.format("%.1f", bytes / 1_048_576.0))
