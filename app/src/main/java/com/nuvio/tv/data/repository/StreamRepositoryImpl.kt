package com.nuvio.tv.data.repository

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.nuvio.tv.core.logging.urlForLog
import com.nuvio.tv.R
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.network.safeApiCall
import com.nuvio.tv.core.express.ExpressAddonAdapter
import com.nuvio.tv.core.express.ExpressMediaRequest
import com.nuvio.tv.core.debrid.NativeDebridLibraryRequest
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.LocalDebridAvailabilityService
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.plugin.resolvePluginSeasonEpisode
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.mapper.toDomain
import com.nuvio.tv.data.mediaserver.ServerStreamSource
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.data.mediaserver.messageRes
import com.nuvio.tv.data.mediaserver.serverFailure
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.LocalScraperResult
import com.nuvio.tv.domain.model.PluginRepository
import com.nuvio.tv.domain.model.ProxyHeaders
import com.nuvio.tv.domain.model.ScraperInfo
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.core.streams.supportsStreamResource
import com.nuvio.tv.domain.model.enabledAddons
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.StreamRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.net.URLEncoder
import java.security.MessageDigest
import javax.inject.Inject

private const val TAG = "StreamRepositoryImpl"

class StreamRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: AddonApi,
    private val addonRepository: AddonRepository,
    private val pluginManager: PluginManager,
    private val profileManager: ProfileManager,
    private val debridSettingsDataStore: DebridSettingsDataStore,
    private val tmdbService: TmdbService,
    private val debridStreamPresentation: DebridStreamPresentation,
    private val localDebridAvailabilityService: LocalDebridAvailabilityService,
    private val serverStreams: ServerStreams,
    private val expressAdapter: ExpressAddonAdapter? = null
) : StreamRepository {
    private val streamSearchSessions = StreamSearchSessionCache()
    private val localPluginSearchPaused = MutableStateFlow(false)
    private val availabilityPermits = Semaphore(2)

    override fun setLocalPluginSearchPaused(paused: Boolean) {
        localPluginSearchPaused.value = paused
    }

    private enum class StreamFailureKind {
        MISSING,
        REQUEST_FAILED
    }

    private data class StreamAttemptFailure(
        val addonName: String,
        val kind: StreamFailureKind,
        val detail: String
    )

    // A CancellationException inside enrichment only cancels that child.
    // Propagate stale ownership as a failure until it reaches the observed search boundary.
    private class StaleSourceConfiguration : IllegalStateException("The active viewer or connected service changed.")

    private data class StreamSourceConfigurationSnapshot(
        val profileId: Int,
        val profileSelectionRevision: Long,
        val credentialRevision: Long,
        val addons: List<Addon>,
        val pluginsEnabled: Boolean,
        val enabledScrapers: List<ScraperInfo>,
        val groupPluginsByRepository: Boolean,
        val pluginRepositories: List<PluginRepository>,
        val debridSettings: DebridSettings,
        val discoverySettings: DebridSettings
    )

    override fun getStreamsFromAllAddons(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        forceRefresh: Boolean
    ): Flow<NetworkResult<List<AddonStreams>>> = flow {
        try {
            val sourceConfiguration = captureSourceConfiguration()
            val libraryRequest = NativeDebridLibraryRequest(type, videoId, season, episode)
            val isNativeServerRequest = serverStreams.isNativeRequest(videoId)
            val requestKey = buildStreamSearchRequestKey(sourceConfiguration, type, videoId, season, episode)

            val rawResults = streamSearchSessions.observe(
                key = requestKey,
                forceRefresh = forceRefresh
            ) {
                fetchStreamsFromAllSources(
                    type = type,
                    videoId = videoId,
                    season = season,
                    episode = episode,
                    sourceConfiguration = sourceConfiguration,
                    addons = if (isNativeServerRequest) emptyList() else sourceConfiguration.addons,
                    hasCompatiblePlugins = !isNativeServerRequest &&
                        sourceConfiguration.pluginsEnabled &&
                        sourceConfiguration.enabledScrapers.any { scraper -> scraper.supportsType(type) },
                    serverSources = serverStreams.sources(type, videoId, season, episode, forceRefresh)
                )
            }
            val episodeRequest = com.nuvio.tv.core.debrid.EpisodeSourcePolicy.isEpisodeRequest(type, episode)
            emitAll(channelFlow {
                val snapshotMutex = Mutex()
                var candidateGroups: List<AddonStreams>? = null
                var latestRaw = emptyList<AddonStreams>()
                var latestAnnotated = emptyList<AddonStreams>()
                var availabilityJob: Job? = null
                var hasAvailabilityResult = false

                // Called under snapshotMutex so callbacks cannot restore older diagnostics.
                suspend fun publish(groups: List<AddonStreams>) {
                    requireCurrentSourceConfiguration(sourceConfiguration)
                    val fresh = if (localDebridAvailabilityService.hasExpiredNativeAvailability(groups)) {
                        scopedAvailability {
                            localDebridAvailabilityService.refreshRetainedAvailability(groups,
                                sourceConfiguration.debridSettings, libraryRequest, checking = !hasAvailabilityResult)
                        }
                    } else groups
                    latestAnnotated = fresh
                    val byAddon = fresh.associateBy { it.addonName }
                    val current = latestRaw.map { raw ->
                        raw.copy(streams = byAddon[raw.addonName]?.streams ?: raw.streams)
                    }
                    val presented = presentStreams(current, sourceConfiguration.debridSettings, episodeRequest)
                    requireCurrentSourceConfiguration(sourceConfiguration)
                    send(NetworkResult.Success(presented))
                }

                rawResults.collect { result ->
                    requireCurrentSourceConfiguration(sourceConfiguration)
                    when (result) {
                        is NetworkResult.Success -> {
                            // Compare raw content, including verification inputs, never presented rows.
                            // A source with only diagnostics does not change the availability work.
                            val candidates = result.data.filter { it.streams.isNotEmpty() }
                                .map { it.copy(searchDiagnostics = null) }
                            if (candidateGroups == candidates) {
                                snapshotMutex.withLock {
                                    latestRaw = result.data
                                    publish(latestAnnotated)
                                }
                            } else {
                                availabilityJob?.cancelAndJoin()
                                candidateGroups = candidates
                                val checking = snapshotMutex.withLock {
                                    latestRaw = result.data
                                    hasAvailabilityResult = false
                                    scopedAvailability {
                                        localDebridAvailabilityService.markChecking(latestRaw,
                                            sourceConfiguration.debridSettings, libraryRequest)
                                    }.also { publish(it) }
                                }
                                availabilityJob = if (candidates.isEmpty()) null else launch {
                                    val annotated = availabilityPermits.withPermit {
                                        scopedAvailability {
                                            localDebridAvailabilityService.annotateCachedAvailability(checking,
                                                sourceConfiguration.debridSettings, libraryRequest) { partial ->
                                                snapshotMutex.withLock {
                                                    hasAvailabilityResult = true
                                                    publish(partial)
                                                }
                                            }
                                        }
                                    }
                                    snapshotMutex.withLock {
                                        hasAvailabilityResult = true
                                        publish(annotated)
                                    }
                                }
                            }
                        }
                        else -> {
                            availabilityJob?.cancelAndJoin()
                            candidateGroups = null
                            send(result)
                        }
                    }
                }
            })
            requireCurrentSourceConfiguration(sourceConfiguration)
        } catch (_: StaleSourceConfiguration) {
            throw CancellationException("The active viewer or connected service changed.")
        }
    }

    override suspend fun getCachedStreamsFromAllAddons(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?
    ): List<AddonStreams>? {
        try {
            val sourceConfiguration = captureSourceConfiguration()
            val raw = streamSearchSessions.peek(buildStreamSearchRequestKey(sourceConfiguration, type, videoId, season, episode))
                ?: return null
            requireCurrentSourceConfiguration(sourceConfiguration)
            val annotated = scopedAvailability {
                localDebridAvailabilityService.annotateFromMemory(raw, sourceConfiguration.debridSettings,
                    NativeDebridLibraryRequest(type, videoId, season, episode))
            }
            val presented = presentStreams(annotated, sourceConfiguration.debridSettings,
                com.nuvio.tv.core.debrid.EpisodeSourcePolicy.isEpisodeRequest(type, episode))
            requireCurrentSourceConfiguration(sourceConfiguration)
            return presented
        } catch (_: StaleSourceConfiguration) {
            throw CancellationException("The active viewer or connected service changed.")
        }
    }

    private suspend fun <T> scopedAvailability(operation: suspend () -> T): T = try {
        operation()
    } catch (_: CancellationException) {
        // Superseding a snapshot cancels its coroutine. A service rejecting a stale captured
        // account throws while this coroutine is still active; that must stop the whole search.
        currentCoroutineContext().ensureActive()
        throw StaleSourceConfiguration()
    }

    private suspend fun requireCurrentDiscoveryConfiguration(snapshot: StreamSourceConfigurationSnapshot) =
        requireCurrentSourceConfiguration(snapshot, discoveryOnly = true)

    private suspend fun requireCurrentSourceConfiguration(
        snapshot: StreamSourceConfigurationSnapshot,
        discoveryOnly: Boolean = false
    ) {
        if (profileManager.activeProfileId.value != snapshot.profileId ||
            debridSettingsDataStore.activeProfileId.value != snapshot.profileId ||
            debridSettingsDataStore.activeProfileSelectionRevision != snapshot.profileSelectionRevision ||
            debridSettingsDataStore.activeCredentialRevision != snapshot.credentialRevision ||
            debridSettingsDataStore.settings.first().let { current ->
                current != snapshot.debridSettings &&
                    (!discoveryOnly || current.forStreamDiscovery() != snapshot.discoverySettings)
            } ||
            debridSettingsDataStore.activeProfileSelectionRevision != snapshot.profileSelectionRevision ||
            debridSettingsDataStore.activeCredentialRevision != snapshot.credentialRevision) {
            throw StaleSourceConfiguration()
        }
    }

    private fun buildStreamSearchRequestKey(
        sourceConfiguration: StreamSourceConfigurationSnapshot,
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?
    ): StreamSearchRequestKey = StreamSearchRequestKey(
        profileId = sourceConfiguration.profileId,
        type = type.lowercase(),
        videoId = videoId,
        season = season,
        episode = episode,
        sourceConfiguration = buildSourceConfigurationKey(
            addons = sourceConfiguration.addons,
            pluginsEnabled = sourceConfiguration.pluginsEnabled,
            enabledScrapers = sourceConfiguration.enabledScrapers,
            groupPluginsByRepository = sourceConfiguration.groupPluginsByRepository,
            pluginRepositories = sourceConfiguration.pluginRepositories,
            debridDiscoveryConfiguration = Gson().toJson(
                sourceConfiguration.discoverySettings.withoutRawCredentials()
            ),
            serverRevision = serverStreams.revision,
            nativeScopeRevision = "${sourceConfiguration.profileSelectionRevision}:${sourceConfiguration.credentialRevision}"
        )
    )

    private suspend fun captureSourceConfiguration(): StreamSourceConfigurationSnapshot {
        while (true) {
            val profileId = profileManager.activeProfileId.value
            val selectionRevision = debridSettingsDataStore.activeProfileSelectionRevision
            val credentialRevision = debridSettingsDataStore.activeCredentialRevision
            if (credentialRevision < 0L) throw CancellationException("The connected service is changing.")
            val addons = addonRepository.getInstalledAddons().first().enabledAddons()
            val pluginsEnabled = pluginManager.pluginsEnabled.first()
            val enabledScrapers = if (pluginsEnabled) pluginManager.enabledScrapers.first() else emptyList()
            val groupPluginsByRepository = pluginsEnabled && pluginManager.groupStreamsByRepository.first()
            val pluginRepositories = if (groupPluginsByRepository) pluginManager.repositories.first() else emptyList()
            val debridSettings = debridSettingsDataStore.settings.first()

            if (profileManager.activeProfileId.value != profileId ||
                debridSettingsDataStore.activeProfileId.value != profileId ||
                debridSettingsDataStore.activeProfileSelectionRevision != selectionRevision ||
                debridSettingsDataStore.activeCredentialRevision != credentialRevision) continue

            return StreamSourceConfigurationSnapshot(
                profileId = profileId,
                profileSelectionRevision = selectionRevision,
                credentialRevision = credentialRevision,
                addons = addons,
                pluginsEnabled = pluginsEnabled,
                enabledScrapers = enabledScrapers,
                groupPluginsByRepository = groupPluginsByRepository,
                pluginRepositories = pluginRepositories,
                debridSettings = debridSettings,
                discoverySettings = debridSettings.forStreamDiscovery()
            )
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun fetchStreamsFromAllSources(
        type: String,
        videoId: String,
        season: Int?,
        episode: Int?,
        sourceConfiguration: StreamSourceConfigurationSnapshot,
        addons: List<Addon>,
        hasCompatiblePlugins: Boolean,
        serverSources: List<ServerStreamSource>
    ): Flow<NetworkResult<List<AddonStreams>>> = flow {
        emit(NetworkResult.Loading)

        try {
            requireCurrentDiscoveryConfiguration(sourceConfiguration)
            // Filter addons that support streams for this type and id
            val streamAddons = addons.filter { addon ->
                addon.supportsStreamResource(type, videoId)
            }

            val attemptedAddonNames = streamAddons.map { it.displayName } + serverSources.map { it.name }
            val attemptedFailures = java.util.Collections.synchronizedList(
                mutableListOf<StreamAttemptFailure>()
            )

            // Accumulate results as they arrive
            val accumulatedResults = mutableListOf<AddonStreams>()

            coroutineScope {
                // Channel to receive results as they complete
                val resultChannel = Channel<AddonStreams>(Channel.UNLIMITED)
                
                // Track number of pending jobs
                val totalJobs = streamAddons.size + 1 + serverSources.size
                val completedJobs = java.util.concurrent.atomic.AtomicInteger(0)

                // Launch addon jobs
                streamAddons.forEach { addon ->
                    launch {
                        try {
                            requireCurrentDiscoveryConfiguration(sourceConfiguration)
                            if (expressAdapter?.isExpress(addon) == true) {
                                val seen = mutableSetOf<Pair<String, String?>>()
                                expressAdapter.searchProgressively(addon, ExpressMediaRequest(type, videoId, season, episode))
                                    .collect { update ->
                                        requireCurrentDiscoveryConfiguration(sourceConfiguration)
                                        val fresh = update.streams.filter { seen.add(it.dedupKey()) }.map {
                                            it.copy(addonName = addon.displayName, addonLogo = addon.logo)
                                        }
                                        resultChannel.send(AddonStreams(addon.displayName, addon.logo, fresh,
                                            searchDiagnostics = update.report.diagnostics()))
                                        if (update.report.complete && update.error != null) {
                                            attemptedFailures += StreamAttemptFailure(addon.displayName,
                                                StreamFailureKind.REQUEST_FAILED, update.error)
                                        }
                                    }
                                return@launch
                            }
                            val streamsResult = getStreamsFromAddon(addon, type, videoId)
                            when (streamsResult) {
                                is NetworkResult.Success -> {
                                    if (streamsResult.data.isNotEmpty()) {
                                        val namedStreams = streamsResult.data.map {
                                            it.copy(addonName = addon.displayName, addonLogo = addon.logo)
                                        }
                                        resultChannel.send(
                                            AddonStreams(
                                                addonName = addon.displayName,
                                                addonLogo = addon.logo,
                                                streams = namedStreams
                                            )
                                        )
                                    } else {
                                        // Stream endpoint returned empty - try inline
                                        // streams from meta response as fallback.
                                        val inlineStreams = fetchInlineStreamsFromMeta(
                                            addon, type, videoId
                                        )
                                        if (inlineStreams.isNotEmpty()) {
                                            resultChannel.send(
                                                AddonStreams(
                                                    addonName = addon.displayName,
                                                    addonLogo = addon.logo,
                                                    streams = inlineStreams
                                                )
                                            )
                                        } else {
                                            attemptedFailures += buildMissingStreamFailure(addon)
                                        }
                                    }
                                }
                                is NetworkResult.Error -> {
                                    attemptedFailures += buildAddonFailure(addon, streamsResult)
                                }
                                NetworkResult.Loading -> Unit
                            }
                        } catch (e: Exception) {
                            if (e is StaleSourceConfiguration) throw e
                            if (e is CancellationException) throw e
                            Log.e(TAG, "Addon ${addon.name} failed: ${e.javaClass.simpleName}")
                            attemptedFailures += StreamAttemptFailure(
                                addonName = addon.displayName,
                                kind = StreamFailureKind.REQUEST_FAILED,
                                detail = e.message ?: context.getString(com.nuvio.tv.R.string.stream_error_detail_addon_request_failed)
                            )
                        } finally {
                            if (completedJobs.incrementAndGet() >= totalJobs) {
                                resultChannel.close()
                            }
                        }
                    }
                }

                serverSources.forEach { source ->
                    launch {
                        try {
                            requireCurrentDiscoveryConfiguration(sourceConfiguration)
                            val streams = source.load()
                            requireCurrentDiscoveryConfiguration(sourceConfiguration)
                            if (streams.isNotEmpty()) {
                                resultChannel.send(AddonStreams(addonName = source.name, addonLogo = null, streams = streams))
                            } else {
                                attemptedFailures += StreamAttemptFailure(
                                    addonName = source.name,
                                    kind = StreamFailureKind.MISSING,
                                    detail = context.getString(R.string.stream_error_detail_no_streams_for_id)
                                )
                            }
                        } catch (e: Exception) {
                            if (e is StaleSourceConfiguration) throw e
                            if (e is CancellationException) throw e
                            attemptedFailures += StreamAttemptFailure(
                                addonName = source.name,
                                kind = StreamFailureKind.REQUEST_FAILED,
                                detail = context.getString(e.serverFailure().messageRes())
                            )
                        } finally {
                            if (completedJobs.incrementAndGet() >= totalJobs) {
                                resultChannel.close()
                            }
                        }
                    }
                }

                launch {
                    try {
                        requireCurrentDiscoveryConfiguration(sourceConfiguration)
                        if (!hasCompatiblePlugins) return@launch

                        val tmdbId = tmdbService.ensureTmdbId(videoId, type)
                        Log.d(TAG, "Video ID: $videoId -> TMDB ID: $tmdbId (type: $type)")
                        val pluginRequest = buildPluginRequest(tmdbId, type, videoId)
                            ?: return@launch
                        val (pluginSeason, pluginEpisode) = resolvePluginSeasonEpisode(
                            videoId = videoId,
                            season = season,
                            episode = episode
                        )
                        localPluginSearchPaused
                            .transformLatest { paused ->
                                if (!paused) {
                                    streamLocalPlugins(
                                        pluginId = pluginRequest.id,
                                        mediaType = pluginRequest.mediaType,
                                        pluginSource = pluginRequest.source,
                                        season = pluginSeason,
                                        episode = pluginEpisode,
                                        resultChannel = resultChannel
                                    )
                                    emit(Unit)
                                }
                            }
                            .first()
                    } catch (e: Exception) {
                        if (e is StaleSourceConfiguration) throw e
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Plugin execution failed: ${e.javaClass.simpleName}")
                    } finally {
                        if (completedJobs.incrementAndGet() >= totalJobs) {
                            resultChannel.close()
                        }
                    }
                }

                val episodeRequest = com.nuvio.tv.core.debrid.EpisodeSourcePolicy.isEpisodeRequest(type, episode)
                for (result in resultChannel) {
                    requireCurrentDiscoveryConfiguration(sourceConfiguration)
                    val admitted = result.copy(streams = com.nuvio.tv.core.debrid.EpisodeSourcePolicy.filter(result.streams, episodeRequest))
                    mergeCandidateResult(accumulatedResults, admitted)
                    emit(NetworkResult.Success(accumulatedResults.toList()))
                }
            }

            // Emit final result (even if empty)
            val failures = attemptedFailures.toList()
            val hasCandidates = accumulatedResults.any { it.streams.isNotEmpty() }
            val hasStructuredFailure = accumulatedResults.any { it.searchDiagnostics?.hasSearchFailure == true }
            if (accumulatedResults.isEmpty() || (!hasCandidates && !hasStructuredFailure &&
                    failures.any { it.kind == StreamFailureKind.REQUEST_FAILED })) {
                val errorMessage = buildAggregateFailureMessage(
                    type = type,
                    id = videoId,
                    attemptedAddonNames = attemptedAddonNames,
                    failures = failures
                )
                if (errorMessage != null) {
                    emit(NetworkResult.Error(errorMessage))
                } else {
                    emit(NetworkResult.Success(emptyList()))
                }
            }
        } catch (e: Exception) {
            if (e is StaleSourceConfiguration) throw CancellationException("The active viewer or connected service changed.")
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to fetch streams: ${e.javaClass.simpleName}")
            emit(NetworkResult.Error(e.message ?: context.getString(com.nuvio.tv.R.string.stream_error_fetch_failed)))
        }
    }

    private fun buildSourceConfigurationKey(
        addons: List<Addon>,
        pluginsEnabled: Boolean,
        enabledScrapers: List<ScraperInfo>,
        groupPluginsByRepository: Boolean,
        pluginRepositories: List<PluginRepository>,
        debridDiscoveryConfiguration: String,
        serverRevision: Int,
        nativeScopeRevision: String
    ): String = buildString {
        append("addons:")
        addons.forEach { addon ->
            append("|addon:").append(addon)
        }
        append("plugins:").append(pluginsEnabled)
        append("|grouped:").append(groupPluginsByRepository)
        enabledScrapers.forEach { scraper ->
            append("|scraper:").append(scraper)
        }
        if (groupPluginsByRepository) {
            pluginRepositories.forEach { repository ->
                append("|repo:").append(repository)
            }
        }
        append("|debrid:").append(debridDiscoveryConfiguration)
        append("|servers:").append(serverRevision)
        append("|native-scope:").append(nativeScopeRevision)
    }.sha256()

    // Raw producers do not read these fields; every observer applies its own current presentation.
    private fun DebridSettings.forStreamDiscovery(): DebridSettings {
        val defaults = DebridSettings()
        return copy(
            streamMaxResults = defaults.streamMaxResults,
            streamSortMode = defaults.streamSortMode,
            streamMinimumQuality = defaults.streamMinimumQuality,
            streamDolbyVisionFilter = defaults.streamDolbyVisionFilter,
            streamHdrFilter = defaults.streamHdrFilter,
            streamCodecFilter = defaults.streamCodecFilter,
            streamPreferences = defaults.streamPreferences,
            streamNameTemplate = defaults.streamNameTemplate,
            streamDescriptionTemplate = defaults.streamDescriptionTemplate
        )
    }

    private fun DebridSettings.withoutRawCredentials(): DebridSettings = copy(
        torboxApiKey = torboxApiKey.sha256(),
        premiumizeApiKey = premiumizeApiKey.sha256(),
        realDebridApiKey = realDebridApiKey.sha256(),
        allDebridApiKey = allDebridApiKey.sha256()
    )

    private fun String.sha256(): String =
        MessageDigest.getInstance("SHA-256")
            .digest(toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private data class PluginRequest(
        val id: String,
        val mediaType: String,
        val source: String
    )

    private fun buildPluginRequest(tmdbId: String?, type: String, videoId: String): PluginRequest? {
        if (tmdbId != null) {
            return PluginRequest(
                id = tmdbId,
                mediaType = normalizeTmdbPluginType(type),
                source = "TMDB"
            )
        }

        if (!videoId.canRunLocalPlugins()) return null

        return PluginRequest(
            id = if (videoId.startsWith("kitsu:", ignoreCase = true)) {
                cleanKitsuPluginId(videoId)
            } else {
                videoId
            },
            mediaType = type.lowercase(),
            source = videoId.substringBefore(":").uppercase()
        )
    }

    private fun normalizeTmdbPluginType(type: String): String {
        return when (type.lowercase()) {
            "series", "tv", "show" -> "tv"
            else -> type.lowercase()
        }
    }

    private fun cleanKitsuPluginId(videoId: String): String {
        val parts = videoId.split(":")
        return if (parts.size > 2 && parts.last().toIntOrNull() != null) {
            parts.dropLast(1).joinToString(":")
        } else {
            videoId
        }
    }

    private fun mergeCandidateResult(accumulatedResults: MutableList<AddonStreams>, result: AddonStreams) {
        val existingIndex = accumulatedResults.indexOfFirst { it.addonName == result.addonName }
        if (existingIndex >= 0) {
            val existing = accumulatedResults[existingIndex]
            accumulatedResults[existingIndex] = existing.copy(
                streams = mergeStreams(existing.streams, result.streams),
                searchDiagnostics = result.searchDiagnostics ?: existing.searchDiagnostics
            )
        } else accumulatedResults.add(result)
    }

    private fun presentStreams(groups: List<AddonStreams>, debridSettings: DebridSettings,
        episodeRequest: Boolean): List<AddonStreams> = debridStreamPresentation.apply(
            groups = groups, settings = debridSettings, includeBadgeMatches = false,
            episodeRequest = episodeRequest)

    private fun mergeStreams(existing: List<Stream>, incoming: List<Stream>): List<Stream> {
        val streamsByKey = LinkedHashMap<Pair<String, String?>, Stream>()
        existing.forEach { stream -> streamsByKey[stream.dedupKey()] = stream }
        incoming.forEach { stream -> streamsByKey[stream.dedupKey()] = stream }
        return streamsByKey.values.toList()
    }

    /**
     * Stream local plugin results - each scraper sends results individually
     */
    private fun String.canRunLocalPlugins(): Boolean {
        return startsWith("kitsu:", ignoreCase = true) ||
            startsWith("anilist:", ignoreCase = true) ||
            startsWith("mal:", ignoreCase = true)
    }

    private suspend fun streamLocalPlugins(
        pluginId: String,
        mediaType: String,
        pluginSource: String,
        season: Int?,
        episode: Int?,
        resultChannel: Channel<AddonStreams>
    ) {
        // Check if plugins are enabled
        if (!pluginManager.pluginsEnabled.first()) {
            Log.d(TAG, "Plugins are disabled")
            return
        }

        Log.d(TAG, "Streaming plugins for $pluginSource: $pluginId, type: $mediaType")

        try {
            val groupByRepository = pluginManager.groupStreamsByRepository.first()
            val repositoriesById = if (groupByRepository) {
                pluginManager.repositories.first().associateBy { it.id }
            } else {
                emptyMap()
            }

            // Collect streaming results from each scraper
            pluginManager.executeScrapersStreaming(
                tmdbId = pluginId,
                mediaType = mediaType,
                season = season,
                episode = episode
            ).collect { (scraper, results) ->
                if (results.isNotEmpty()) {
                    val addonName = scraper.pluginAddonName(groupByRepository, repositoriesById)
                    val addonStreams = AddonStreams(
                        addonName = addonName,
                        addonLogo = null,
                        streams = results.map { result -> result.toPluginStream(scraper, addonName) }
                    )
                    resultChannel.send(addonStreams)
                    Log.d(TAG, "Streamed ${results.size} results from ${scraper.name}")
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to stream plugins: ${e.javaClass.simpleName}")
        }
    }

    private fun ScraperInfo.pluginAddonName(
        groupByRepository: Boolean,
        repositoriesById: Map<String, PluginRepository>
    ): String {
        if (!groupByRepository) return name
        return repositoriesById[repositoryId]?.name?.takeIf { it.isNotBlank() } ?: name
    }

    private fun LocalScraperResult.toPluginStream(scraper: ScraperInfo, addonName: String): Stream {
        val baseTitle = title.takeIf { it.isNotBlank() }
        val baseName = name?.takeIf { it.isNotBlank() }
        val quality = quality?.takeIf { it.isNotBlank() }
        val qualityLabel = quality ?: context.getString(com.nuvio.tv.R.string.stream_quality_unknown)
        val displayName = buildString {
            append(baseName ?: baseTitle ?: scraper.name)
            if (!toString().contains(qualityLabel)) {
                append(" - ").append(qualityLabel)
            }
        }.takeIf { it.isNotBlank() }
        val displayTitle = (baseTitle ?: baseName ?: scraper.name).takeIf { it.isNotBlank() }

        return Stream(
            name = displayName,
            title = displayTitle,
            url = url,
            addonName = addonName,
            pluginSourceName = scraper.name,
            addonLogo = null,
            description = buildDescription(this),
            behaviorHints = if (headers != null || audioDelayMs != null || audioDelayLanguage != null) {
                StreamBehaviorHints(
                    notWebReady = null,
                    bingeGroup = null,
                    countryWhitelist = null,
                    proxyHeaders = headers?.let { ProxyHeaders(request = it, response = null) },
                    audioDelayMs = audioDelayMs,
                    audioDelayLanguage = audioDelayLanguage
                )
            } else {
                null
            },
            infoHash = infoHash,
            fileIdx = null,
            ytId = null,
            externalUrl = null,
            quality = quality,
            qualityValue = parseQualityValue(quality),
            subtitles = subtitles
        )
    }

    private fun Stream.dedupKey(): Pair<String, String?> {
        val base = infoHash?.lowercase()?.let { hash -> "$hash:${fileIdx ?: ""}" }
            ?: clientResolve?.infoHash?.lowercase()?.let { hash -> "$hash:${clientResolve.fileIdx}" }
            ?: url
            ?: externalUrl
            ?: ytId
            ?: serverTarget?.key()
            ?: "${addonName}:${name}:${title}"
        val nameSuffix = if (base == url) {
            val discriminator = name?.takeIf { it.isNotBlank() }
            if (discriminator != null) "|$discriminator" else ""
        } else ""
        return "$base$nameSuffix" to nativeSourceProofKey
    }

    /**
     * Build a description string from scraper result
     */
    private fun buildDescription(result: com.nuvio.tv.domain.model.LocalScraperResult): String? {
        // Quality is shown in the stream name — only show size/language in description
        val parts = mutableListOf<String>()
        result.size?.let { parts.add(it) }
        result.language?.let { parts.add(it) }
        return if (parts.isNotEmpty()) parts.joinToString(" • ") else null
    }

    private fun parseQualityValue(quality: String?): Int {
        if (quality == null) return -1
        val lower = quality.lowercase()
        return when {
            lower.contains("4k") || lower.contains("2160") -> 2160
            lower.contains("1080") -> 1080
            lower.contains("800") -> 800
            lower.contains("720") -> 720
            lower.contains("480") -> 480
            lower.contains("360") -> 360
            else -> -1
        }
    }

    override suspend fun getStreamsFromAddon(
        addon: Addon,
        type: String,
        videoId: String
    ): NetworkResult<List<Stream>> {
        if (expressAdapter?.isExpress(addon) == true) return getExpressStreams(addon, type, videoId)
        val cleanBaseUrl = addon.baseUrl.trimEnd('/')
        val queryStart = cleanBaseUrl.indexOf('?')
        val basePath = if (queryStart >= 0) cleanBaseUrl.substring(0, queryStart).trimEnd('/') else cleanBaseUrl
        val baseQuery = if (queryStart >= 0) cleanBaseUrl.substring(queryStart) else ""
        val encodedType = encodePathSegment(type)
        val encodedVideoId = encodePathSegment(videoId)
        val streamUrl = "$basePath/stream/$encodedType/$encodedVideoId.json$baseQuery"
        Log.d(TAG, "Fetching streams type=$type videoId=$videoId host=${streamUrl.urlForLog()}")

        // Display info comes from the installed addon the caller already holds. Calling
        // addonRepository.fetchAddon() here caused an unconditional manifest GET ahead of every
        // queried addon's stream request: fetchAddon is the low-level fetch that does not consult
        // the cache, so this sidestepped the manifest-cache policy in AddonRepositoryImpl.
        val addonName = addon.displayName
        val addonLogo = addon.logo

        return when (val result = safeApiCall(context) { api.getStreams(streamUrl) }) {
            is NetworkResult.Success -> {
                val streams = result.data.streams?.map { 
                    it.toDomain(addonName, addonLogo) 
                } ?: emptyList()
                Log.d(TAG, "Streams success addon=$addonName count=${streams.size} host=${streamUrl.urlForLog()}")
                NetworkResult.Success(streams)
            }
            is NetworkResult.Error -> {
                Log.w(
                    TAG,
                    "Streams failed addon=$addonName code=${result.code} host=${streamUrl.urlForLog()}"
                )
                result
            }
            NetworkResult.Loading -> NetworkResult.Loading
        }
    }

    private suspend fun getExpressStreams(addon: Addon, type: String, videoId: String, season: Int? = null, episode: Int? = null): NetworkResult<List<Stream>> {
        val adapter = expressAdapter ?: return NetworkResult.Error("Express source support is unavailable.")
        return adapter.search(addon, ExpressMediaRequest(type, videoId, season, episode))
    }

    /**
     * Fetch meta for the given content and extract inline streams from the
     * matching video entry.  Returns an empty list when the addon doesn't
     * support meta or the video has no inline streams.
     */
    private suspend fun fetchInlineStreamsFromMeta(
        addon: Addon,
        type: String,
        videoId: String
    ): List<Stream> {
        // For inline streams the meta is fetched using the content-level ID
        // (everything before the video-specific suffix).  For "other" type
        // the videoId IS the content ID; for series it is contentId:S:E.
        // Video ID formats:
        //   tt1234567:1:5      → metaId = tt1234567
        //   mal:63375:1:5      → metaId = mal:63375
        //   kitsu:12345:2      → metaId = kitsu:12345
        // Strategy: drop up to 2 trailing numeric segments (season, episode)
        // but never reduce below 2 segments for prefixed IDs (mal:X, kitsu:X).
        val metaId = run {
            val parts = videoId.split(":")
            if (parts.size <= 1) return@run videoId
            // Count trailing numeric segments
            val trailingNumericCount = parts.reversed().takeWhile { it.toIntOrNull() != null }.size
            // Keep at least 2 segments for prefixed IDs (e.g. "mal:63375"),
            // or 1 segment for IMDB-style IDs (e.g. "tt1234567")
            val firstSegment = parts.first()
            val minSegments = if (firstSegment.startsWith("tt") || firstSegment.toIntOrNull() != null) 1 else 2
            val segmentsToDrop = trailingNumericCount.coerceAtMost((parts.size - minSegments).coerceAtLeast(0))
            if (segmentsToDrop > 0) {
                parts.dropLast(segmentsToDrop).joinToString(":")
            } else {
                videoId
            }
        }
        val cleanBaseUrl = addon.baseUrl.trimEnd('/')
        val queryStart = cleanBaseUrl.indexOf('?')
        val basePath = if (queryStart >= 0) cleanBaseUrl.substring(0, queryStart).trimEnd('/') else cleanBaseUrl
        val baseQuery = if (queryStart >= 0) cleanBaseUrl.substring(queryStart) else ""
        val encodedType = encodePathSegment(type)
        val encodedMetaId = encodePathSegment(metaId)
        val metaUrl = "$basePath/meta/$encodedType/$encodedMetaId.json$baseQuery"
        Log.d(TAG, "Fetching inline streams via meta type=$type metaId=$metaId videoId=$videoId host=${metaUrl.urlForLog()}")
        return try {
            when (val result = safeApiCall(context) { api.getMeta(metaUrl) }) {
                is NetworkResult.Success -> {
                    val metaDto = result.data.meta ?: return emptyList()
                    val matchingVideo = metaDto.videos?.firstOrNull { it.id == videoId }
                    val streams = matchingVideo?.streams
                        ?.mapNotNull { it.toDomain(addon.displayName, addon.logo) }
                        ?: emptyList()
                    Log.d(TAG, "Inline streams from meta: addon=${addon.displayName} videoId=$videoId found=${streams.size}")
                    streams
                }
                else -> emptyList()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "Failed to fetch inline streams from meta for ${addon.displayName}: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    private fun buildMissingStreamFailure(addon: Addon): StreamAttemptFailure {
        return StreamAttemptFailure(
            addonName = addon.displayName,
            kind = StreamFailureKind.MISSING,
            detail = context.getString(com.nuvio.tv.R.string.stream_error_detail_no_streams_for_id)
        )
    }

    private fun buildAddonFailure(addon: Addon, error: NetworkResult.Error): StreamAttemptFailure {
        if (error.code == 404 || error.message.equals("Not Found", ignoreCase = true)) {
            return buildMissingStreamFailure(addon)
        }
        val normalizedReason = when {
            error.message.contains("Unable to resolve host", ignoreCase = true) ->
                context.getString(com.nuvio.tv.R.string.stream_error_detail_addon_unreachable)
            error.message.contains("Failed to connect", ignoreCase = true) ->
                context.getString(com.nuvio.tv.R.string.stream_error_detail_addon_connection_failed)
            error.message.contains("timeout", ignoreCase = true) ->
                context.getString(com.nuvio.tv.R.string.stream_error_detail_addon_timeout)
            error.message.contains("CLEARTEXT communication", ignoreCase = true) ->
                context.getString(com.nuvio.tv.R.string.stream_error_detail_addon_cleartext_blocked)
            error.message.isBlank() ->
                context.getString(com.nuvio.tv.R.string.stream_error_detail_addon_request_failed)
            else -> error.message.replaceFirstChar { char ->
                if (char.isLowerCase()) char.titlecase() else char.toString()
            }
        }
        val httpSuffix = error.code?.let { " (HTTP $it)" } ?: ""
        return StreamAttemptFailure(
            addonName = addon.displayName,
            kind = StreamFailureKind.REQUEST_FAILED,
            detail = "$normalizedReason$httpSuffix"
        )
    }

    private fun buildAggregateFailureMessage(
        type: String,
        id: String,
        attemptedAddonNames: List<String>,
        failures: List<StreamAttemptFailure>
    ): String? {
        if (attemptedAddonNames.isEmpty()) {
            return context.getString(R.string.error_stream_no_supported_addon, type)
        }

        val triedAddons = attemptedAddonNames.joinToString(", ")
        val missingOnly = failures.isNotEmpty() && failures.all { it.kind == StreamFailureKind.MISSING }
        if (failures.isEmpty() || missingOnly) {
            return context.getString(R.string.error_stream_tried_none, triedAddons, id, type)
        }

        val issueSummary = failures
            .filter { it.kind == StreamFailureKind.REQUEST_FAILED }
            .distinctBy { it.addonName to it.detail }
            .take(3)
            .joinToString("; ") { "${it.addonName}: ${it.detail}" }

        return if (issueSummary.isBlank()) {
            context.getString(R.string.error_stream_tried_generic, triedAddons, id, type)
        } else {
            context.getString(R.string.error_stream_tried_issues, triedAddons, id, type, issueSummary)
        }
    }

    private fun encodePathSegment(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }
}
