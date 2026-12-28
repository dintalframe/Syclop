package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.google.gson.Gson
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.core.debrid.RealDebridOAuthState
import com.nuvio.tv.core.debrid.DebridAccountCheck
import com.nuvio.tv.core.setup.FirstWatchObservations
import com.nuvio.tv.core.setup.FirstWatchPlaybackObservation
import com.nuvio.tv.core.setup.FirstWatchWriteScope
import com.nuvio.tv.core.setup.FirstWatchAccountObservation
import com.nuvio.tv.core.setup.FirstWatchAccountOutcome
import com.nuvio.tv.core.setup.firstWatchAccountBinding
import com.nuvio.tv.core.backup.PortableBackupPolicy
import com.nuvio.tv.core.debrid.DebridStreamFormatterDefaults
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.DebridStreamCodecFilter
import com.nuvio.tv.domain.model.DebridStreamEncode
import com.nuvio.tv.domain.model.DebridStreamFeatureFilter
import com.nuvio.tv.domain.model.DebridStreamMinimumQuality
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.DebridStreamSortCriterion
import com.nuvio.tv.domain.model.DebridStreamSortDirection
import com.nuvio.tv.domain.model.DebridStreamSortKey
import com.nuvio.tv.domain.model.DebridStreamSortMode
import com.nuvio.tv.domain.model.DebridStreamVisualTag
import com.nuvio.tv.domain.model.normalizeDebridInstantPlaybackPreparationLimit
import com.nuvio.tv.domain.model.normalizeDebridStreamMaxResults
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DebridSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager,
    private val credentialCipher: DebridCredentialCipher
) {
    private val gson = Gson()

    companion object {
        private const val FEATURE = "debrid_settings"
    }

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    private val cloudLibraryEnabledKey = booleanPreferencesKey("cloud_library_enabled")
    private val cloudDeleteAfterPlaybackKey = booleanPreferencesKey("cloud_delete_after_playback")
    private val torboxApiKeyKey = stringPreferencesKey("torbox_api_key")
    private val premiumizeApiKeyKey = stringPreferencesKey("premiumize_api_key")
    private val realDebridApiKeyKey = stringPreferencesKey("real_debrid_api_key")
    private val allDebridApiKeyKey = stringPreferencesKey("all_debrid_api_key")
    private val realDebridOAuthKey = stringPreferencesKey("real_debrid_oauth_state")
    private val preferredResolverProviderIdKey = stringPreferencesKey("preferred_resolver_provider_id")
    private val connectedServiceFallbackEnabledKey = booleanPreferencesKey("connected_service_fallback_enabled")
    private val instantPlaybackPreparationLimitKey = intPreferencesKey("instant_playback_preparation_limit")
    private val streamMaxResultsKey = intPreferencesKey("stream_max_results")
    private val streamSortModeKey = stringPreferencesKey("stream_sort_mode")
    private val streamMinimumQualityKey = stringPreferencesKey("stream_minimum_quality")
    private val streamDolbyVisionFilterKey = stringPreferencesKey("stream_dolby_vision_filter")
    private val streamHdrFilterKey = stringPreferencesKey("stream_hdr_filter")
    private val streamCodecFilterKey = stringPreferencesKey("stream_codec_filter")
    private val bitrateOrderMigrationKey = booleanPreferencesKey("stream_bitrate_order_v1")
    private val selectedSizeOrderMigrationKey = booleanPreferencesKey("stream_size_order_v2")
    private val streamPreferencesKey = stringPreferencesKey("stream_preferences")
    private val streamNameTemplateKey = stringPreferencesKey("debrid_stream_name_template")
    private val streamDescriptionTemplateKey = stringPreferencesKey("debrid_stream_description_template")
    private val firstWatchEvidenceKey = stringPreferencesKey("first_watch_evidence")
    private val firstWatchResolverRevisionKey = stringPreferencesKey("first_watch_resolver_revision")

    val settings: Flow<DebridSettings> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { original ->
            val prefs = migrateBitrateOrder(pid, original)
            migrateLegacyCredentials(pid, prefs)
            val keys = DebridProviders.all().associate { provider ->
                provider.id to readCredential(prefs, pid, provider.id)
            }
            val storedStreamSortMode = enumValueOrDefault(
                prefs[streamSortModeKey],
                DebridStreamSortMode.DEFAULT
            )
            val streamPreferences = parseStreamPreferences(prefs[streamPreferencesKey])
                ?: legacyStreamPreferences(
                    maxResults = prefs[streamMaxResultsKey] ?: 0,
                    sortMode = storedStreamSortMode,
                    minimumQuality = enumValueOrDefault(prefs[streamMinimumQualityKey], DebridStreamMinimumQuality.ANY),
                    dolbyVisionFilter = enumValueOrDefault(prefs[streamDolbyVisionFilterKey], DebridStreamFeatureFilter.ANY),
                    hdrFilter = enumValueOrDefault(prefs[streamHdrFilterKey], DebridStreamFeatureFilter.ANY),
                    codecFilter = enumValueOrDefault(prefs[streamCodecFilterKey], DebridStreamCodecFilter.ANY)
                )
            val streamSortMode = legacyModeForSortCriteria(streamPreferences.sortCriteria)
            DebridSettings(
                enabled = true,
                cloudLibraryEnabled = prefs[cloudLibraryEnabledKey] ?: true,
                cloudDeleteAfterPlayback = prefs[cloudDeleteAfterPlaybackKey] == true,
                torboxApiKey = keys[DebridProviders.TORBOX_ID].orEmpty(),
                premiumizeApiKey = keys[DebridProviders.PREMIUMIZE_ID].orEmpty(),
                realDebridApiKey = keys[DebridProviders.REAL_DEBRID_ID].orEmpty(),
                allDebridApiKey = keys[DebridProviders.ALL_DEBRID_ID].orEmpty(),
                preferredResolverProviderId = preferredResolverProviderId(
                    stored = prefs[preferredResolverProviderIdKey],
                    torboxApiKey = keys[DebridProviders.TORBOX_ID].orEmpty(),
                    premiumizeApiKey = keys[DebridProviders.PREMIUMIZE_ID].orEmpty(),
                    realDebridApiKey = keys[DebridProviders.REAL_DEBRID_ID].orEmpty(),
                    allDebridApiKey = keys[DebridProviders.ALL_DEBRID_ID].orEmpty()
                ),
                connectedServiceFallbackEnabled = prefs[connectedServiceFallbackEnabledKey] ?: true,
                instantPlaybackPreparationLimit = normalizeDebridInstantPlaybackPreparationLimit(
                    prefs[instantPlaybackPreparationLimitKey] ?: 0
                ),
                streamMaxResults = normalizeDebridStreamMaxResults(prefs[streamMaxResultsKey] ?: 0),
                streamSortMode = streamSortMode,
                streamMinimumQuality = enumValueOrDefault(
                    prefs[streamMinimumQualityKey],
                    DebridStreamMinimumQuality.ANY
                ),
                streamDolbyVisionFilter = enumValueOrDefault(
                    prefs[streamDolbyVisionFilterKey],
                    DebridStreamFeatureFilter.ANY
                ),
                streamHdrFilter = enumValueOrDefault(
                    prefs[streamHdrFilterKey],
                    DebridStreamFeatureFilter.ANY
                ),
                streamCodecFilter = enumValueOrDefault(
                    prefs[streamCodecFilterKey],
                    DebridStreamCodecFilter.ANY
                ),
                streamPreferences = streamPreferences,
                streamNameTemplate = prefs[streamNameTemplateKey]
                    ?: DebridStreamFormatterDefaults.NAME_TEMPLATE,
                streamDescriptionTemplate = prefs[streamDescriptionTemplateKey]
                    ?: DebridStreamFormatterDefaults.DESCRIPTION_TEMPLATE
            )
        }
    }

    suspend fun setCloudLibraryEnabled(enabled: Boolean) {
        editPlaybackSourceSettings { it[cloudLibraryEnabledKey] = enabled }
    }

    suspend fun setCloudDeleteAfterPlayback(profileId: Int, enabled: Boolean) {
        store(profileId).edit { it[cloudDeleteAfterPlaybackKey] = enabled }
    }

    suspend fun cloudDeleteAfterPlaybackEnabledForProfile(profileId: Int): Boolean =
        store(profileId).data.first()[cloudDeleteAfterPlaybackKey] == true

    internal suspend fun isCloudCleanupAuthorizedForProfile(profileId: Int, providerId: String, apiKey: String): Boolean {
        val preferences = store(profileId).data.first()
        return preferences[cloudDeleteAfterPlaybackKey] == true &&
            readCredential(preferences, profileId, providerId).trim() == apiKey
    }

    suspend fun setPreferredResolverProviderId(providerId: String) {
        val normalized = DebridProviders.byId(providerId)?.id.orEmpty()
        editPlaybackSourceSettings { it[preferredResolverProviderIdKey] = normalized }
    }

    suspend fun setConnectedServiceFallbackEnabled(enabled: Boolean) {
        editPlaybackSourceSettings { it[connectedServiceFallbackEnabledKey] = enabled }
    }

    suspend fun setProviderApiKey(providerId: String, apiKey: String) {
        setProviderApiKeyForProfile(profileManager.activeProfileId.value, providerId, apiKey)
    }

    val activeProfileId get() = profileManager.activeProfileId
    val firstWatchResolverRevision: Flow<String> = activeProfileId.flatMapLatest { pid ->
        store(pid).data.map { it[firstWatchResolverRevisionKey].orEmpty() }
    }
    val firstWatchObservations: Flow<FirstWatchObservations> = activeProfileId.flatMapLatest { pid ->
        store(pid).data.map { firstWatchEvidence(it) }
    }

    suspend fun recordFirstWatchAccount(scope: FirstWatchWriteScope, providerId: String, binding: String,
        result: DebridAccountCheck, checkedAtMs: Long, isCurrent: () -> Boolean): Boolean {
        if (DebridProviders.byId(providerId) == null || checkedAtMs <= 0L) return false
        var saved = false
        store(scope.profileId).edit { prefs ->
            currentCoroutineContext().ensureActive()
            if (!firstWatchScopeCurrent(scope) || !isCurrent()) return@edit
            val credential = readCredential(prefs, scope.profileId, providerId)
            if (credential.isBlank() || binding != firstWatchAccountBinding(scope.profileId, providerId, credential)) return@edit
            val evidence = firstWatchEvidence(prefs)
            prefs[firstWatchEvidenceKey] = gson.toJson(evidence.copy(accounts = evidence.accounts +
                (providerId to FirstWatchAccountObservation(binding, checkedAtMs, result.outcome, result.entitlementExpiresAtMs))))
            saved = true
        }
        return saved
    }

    suspend fun recordFirstWatchPlayback(scope: FirstWatchWriteScope, observation: FirstWatchPlaybackObservation,
        isCurrent: () -> Boolean): Boolean {
        if (observation.checkedAtMs <= 0L || observation.engine !in setOf("exo", "mpv") ||
            observation.title.length > 512 || observation.videoId.length > 512 ||
            !PortableBackupPolicy.safeText(observation.title) || !PortableBackupPolicy.safeText(observation.videoId)) return false
        var saved = false
        store(scope.profileId).edit { prefs ->
            currentCoroutineContext().ensureActive()
            if (!firstWatchScopeCurrent(scope) || !isCurrent()) return@edit
            if (prefs[firstWatchResolverRevisionKey].orEmpty() != scope.resolverRevision) return@edit
            prefs[firstWatchEvidenceKey] = gson.toJson(firstWatchEvidence(prefs).copy(playback = observation))
            saved = true
        }
        return saved
    }

    private fun firstWatchScopeCurrent(scope: FirstWatchWriteScope): Boolean = scope.credentialRevision >= 0L &&
        activeProfileId.value == scope.profileId && activeProfileSelectionRevision == scope.selectionRevision &&
        activeCredentialRevision == scope.credentialRevision

    private fun firstWatchEvidence(prefs: Preferences): FirstWatchObservations = runCatching {
        gson.fromJson(prefs[firstWatchEvidenceKey], FirstWatchObservations::class.java)?.let { evidence ->
            evidence.copy(accounts = evidence.accounts.filter { (id, item) ->
                DebridProviders.byId(id) != null && item.binding.matches(Regex("[a-f0-9]{64}")) && item.checkedAtMs > 0L
            })
        }
    }.getOrNull() ?: FirstWatchObservations()


    val activeProfileSelectionRevision get() = profileManager.activeProfileSelectionRevision
    private val credentialRevision = java.util.concurrent.atomic.AtomicLong()
    private val credentialMutations = java.util.concurrent.atomic.AtomicInteger()
    val activeCredentialRevision: Long get() = if (credentialMutations.get() > 0) -1L else credentialRevision.get()
    init {
        com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants.registry.bindLiveOrigin {
            com.nuvio.tv.core.streams.ServicePlaybackOrigin(activeProfileId.value, activeProfileSelectionRevision, activeCredentialRevision)
        }
    }

    val localProfileIds get() = profileManager.profiles.value.map { it.id }

    suspend fun credentialForProfile(profileId: Int, providerId: String): String =
        readCredential(store(profileId).data.first(), profileId, providerId)

    /** One playback decision's complete account values; never retained across calls. */
    internal suspend fun playbackCredentialsForProfile(profileId: Int): Map<String, String> = withContext(Dispatchers.IO) {
        val preferences = store(profileId).data.first()
        DebridProviders.all().associate { it.id to readCredential(preferences, profileId, it.id) }
    }

    suspend fun realDebridOAuth(profileId: Int): RealDebridOAuthState? {
        val prefs = store(profileId).data.first()
        val json = credentialCipher.decrypt(prefs[realDebridOAuthKey].orEmpty(), profileId, "realdebrid.oauth")
        return runCatching {
            gson.fromJson(json, RealDebridOAuthState::class.java)?.takeIf {
                it.clientId.isNotBlank() && it.clientSecret.isNotBlank() && it.refreshToken.isNotBlank() &&
                    it.accessToken.isNotBlank() && it.accessToken == readCredential(prefs, profileId, DebridProviders.REAL_DEBRID_ID)
            }
        }.getOrNull()
    }

    /** Check the originating viewer again inside the atomic edit, after any network validation. */
    suspend fun setProviderApiKeyForProfile(
        profileId: Int, providerId: String, apiKey: String, expectedApiKey: String? = null,
        realDebridOAuth: RealDebridOAuthState? = null,
        acceptedCheck: DebridAccountCheck? = null, checkedAtMs: Long = 0L
    ): Boolean {
        val provider = DebridProviders.byId(providerId) ?: return false
        val normalized = apiKey.trim()
        val pid = profileId
        val selection = activeProfileSelectionRevision
        if (profileManager.activeProfileId.value != pid) return false
        credentialMutations.incrementAndGet()
        credentialRevision.incrementAndGet()
        com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants.registry.clear()
        try {
        // Encryption must succeed before anything is committed. Never fall back to plaintext.
        val encrypted = credentialCipher.encrypt(normalized, pid, provider.id)
        val encryptedOAuth = realDebridOAuth?.let {
            require(provider.id == DebridProviders.REAL_DEBRID_ID && it.accessToken == normalized)
            credentialCipher.encrypt(gson.toJson(it), pid, "realdebrid.oauth")
        }
        var saved = false
        store(pid).edit { prefs ->
            currentCoroutineContext().ensureActive()
            if (profileManager.activeProfileId.value != pid || activeProfileSelectionRevision != selection ||
                (expectedApiKey != null && readCredential(prefs, pid, provider.id) != expectedApiKey)) return@edit
            providerKey(provider.id)?.let { key -> prefs[key] = encrypted }
            if (provider.id == DebridProviders.REAL_DEBRID_ID) {
                if (encryptedOAuth == null) prefs.remove(realDebridOAuthKey) else prefs[realDebridOAuthKey] = encryptedOAuth
            }
            val evidence = firstWatchEvidence(prefs)
            val accepted = acceptedCheck?.takeIf { it.outcome == FirstWatchAccountOutcome.ACCEPTED && normalized.isNotBlank() && checkedAtMs > 0L }
            val observations = evidence.accounts - provider.id
            prefs[firstWatchEvidenceKey] = gson.toJson(evidence.copy(playback = null, accounts =
                if (accepted == null) observations else observations + (provider.id to FirstWatchAccountObservation(
                    firstWatchAccountBinding(pid, provider.id, normalized), checkedAtMs, accepted.outcome, accepted.entitlementExpiresAtMs))))
            val keys = DebridProviders.all().associate { it.id to readCredential(prefs, pid, it.id) }
            prefs[preferredResolverProviderIdKey] = preferredResolverProviderId(
                stored = prefs[preferredResolverProviderIdKey],
                torboxApiKey = keys[DebridProviders.TORBOX_ID].orEmpty(),
                premiumizeApiKey = keys[DebridProviders.PREMIUMIZE_ID].orEmpty(),
                realDebridApiKey = keys[DebridProviders.REAL_DEBRID_ID].orEmpty(),
                allDebridApiKey = keys[DebridProviders.ALL_DEBRID_ID].orEmpty()
            )
            saved = true
        }
        return saved
        } finally { credentialMutations.decrementAndGet() }
    }

    private fun readCredential(prefs: androidx.datastore.preferences.core.Preferences, pid: Int, id: String): String =
        providerKey(id)?.let { credentialCipher.decrypt(prefs[it].orEmpty(), pid, id) }.orEmpty()

    private suspend fun migrateLegacyCredentials(pid: Int, prefs: androidx.datastore.preferences.core.Preferences) {
        val legacy = DebridProviders.all().mapNotNull { provider ->
            val key = providerKey(provider.id) ?: return@mapNotNull null
            val value = prefs[key].orEmpty()
            if (value.isBlank() || credentialCipher.isEncrypted(value)) return@mapNotNull null
            Triple(key, value, credentialCipher.encrypt(value, pid, provider.id))
        }
        if (legacy.isEmpty()) return
        store(pid).edit { current ->
            legacy.forEach { (key, original, encrypted) ->
                if (current[key] == original) current[key] = encrypted
            }
        }
    }

    suspend fun setTorboxApiKey(apiKey: String) {
        setProviderApiKey(DebridProviders.TORBOX_ID, apiKey)
    }

    suspend fun setPremiumizeApiKey(apiKey: String) {
        setProviderApiKey(DebridProviders.PREMIUMIZE_ID, apiKey)
    }

    suspend fun setRealDebridApiKey(apiKey: String) {
        setProviderApiKey(DebridProviders.REAL_DEBRID_ID, apiKey)
    }

    suspend fun setInstantPlaybackPreparationLimit(limit: Int) {
        editPlaybackSourceSettings {
            it[instantPlaybackPreparationLimitKey] = normalizeDebridInstantPlaybackPreparationLimit(limit)
        }
    }

    suspend fun setStreamMaxResults(maxResults: Int) {
        editPlaybackSourceSettings {
            val normalized = normalizeDebridStreamMaxResults(maxResults)
            it[streamMaxResultsKey] = normalized
            it[streamPreferencesKey] = gson.toJson(currentStreamPreferences(it[streamPreferencesKey]).copy(maxResults = normalized))
        }
    }

    suspend fun setStreamSortMode(mode: DebridStreamSortMode) {
        editPlaybackSourceSettings {
            it[streamSortModeKey] = mode.name
            it[streamPreferencesKey] = gson.toJson(
                currentStreamPreferences(it[streamPreferencesKey]).copy(sortCriteria = sortCriteriaForLegacyMode(mode))
            )
        }
    }

    suspend fun setStreamMinimumQuality(quality: DebridStreamMinimumQuality) {
        editPlaybackSourceSettings {
            it[streamMinimumQualityKey] = quality.name
            it[streamPreferencesKey] = gson.toJson(
                currentStreamPreferences(it[streamPreferencesKey]).copy(requiredResolutions = resolutionsForMinimumQuality(quality))
            )
        }
    }

    suspend fun setStreamDolbyVisionFilter(filter: DebridStreamFeatureFilter) {
        editPlaybackSourceSettings {
            it[streamDolbyVisionFilterKey] = filter.name
            val current = currentStreamPreferences(it[streamPreferencesKey])
            it[streamPreferencesKey] = gson.toJson(
                when (filter) {
                    DebridStreamFeatureFilter.ANY -> current.copy(
                        requiredVisualTags = current.requiredVisualTags - DebridStreamVisualTag.DV - DebridStreamVisualTag.DV_ONLY - DebridStreamVisualTag.HDR_DV,
                        excludedVisualTags = current.excludedVisualTags - DebridStreamVisualTag.DV - DebridStreamVisualTag.DV_ONLY - DebridStreamVisualTag.HDR_DV
                    )
                    DebridStreamFeatureFilter.EXCLUDE -> current.copy(
                        requiredVisualTags = current.requiredVisualTags - DebridStreamVisualTag.DV - DebridStreamVisualTag.DV_ONLY - DebridStreamVisualTag.HDR_DV,
                        excludedVisualTags = (current.excludedVisualTags + listOf(DebridStreamVisualTag.DV, DebridStreamVisualTag.DV_ONLY, DebridStreamVisualTag.HDR_DV)).distinct()
                    )
                    DebridStreamFeatureFilter.ONLY -> current.copy(
                        requiredVisualTags = (current.requiredVisualTags + listOf(DebridStreamVisualTag.DV, DebridStreamVisualTag.DV_ONLY, DebridStreamVisualTag.HDR_DV)).distinct(),
                        excludedVisualTags = current.excludedVisualTags - DebridStreamVisualTag.DV - DebridStreamVisualTag.DV_ONLY - DebridStreamVisualTag.HDR_DV
                    )
                }
            )
        }
    }

    suspend fun setStreamHdrFilter(filter: DebridStreamFeatureFilter) {
        editPlaybackSourceSettings {
            it[streamHdrFilterKey] = filter.name
            val hdrTags = listOf(DebridStreamVisualTag.HDR, DebridStreamVisualTag.HDR10, DebridStreamVisualTag.HDR10_PLUS, DebridStreamVisualTag.HLG, DebridStreamVisualTag.HDR_ONLY, DebridStreamVisualTag.HDR_DV)
            val current = currentStreamPreferences(it[streamPreferencesKey])
            it[streamPreferencesKey] = gson.toJson(
                when (filter) {
                    DebridStreamFeatureFilter.ANY -> current.copy(
                        requiredVisualTags = current.requiredVisualTags - hdrTags.toSet(),
                        excludedVisualTags = current.excludedVisualTags - hdrTags.toSet()
                    )
                    DebridStreamFeatureFilter.EXCLUDE -> current.copy(
                        requiredVisualTags = current.requiredVisualTags - hdrTags.toSet(),
                        excludedVisualTags = (current.excludedVisualTags + hdrTags).distinct()
                    )
                    DebridStreamFeatureFilter.ONLY -> current.copy(
                        requiredVisualTags = (current.requiredVisualTags + hdrTags).distinct(),
                        excludedVisualTags = current.excludedVisualTags - hdrTags.toSet()
                    )
                }
            )
        }
    }

    suspend fun setStreamCodecFilter(filter: DebridStreamCodecFilter) {
        editPlaybackSourceSettings {
            it[streamCodecFilterKey] = filter.name
            it[streamPreferencesKey] = gson.toJson(
                currentStreamPreferences(it[streamPreferencesKey]).copy(
                    requiredEncodes = when (filter) {
                        DebridStreamCodecFilter.ANY -> emptyList()
                        DebridStreamCodecFilter.H264 -> listOf(DebridStreamEncode.AVC)
                        DebridStreamCodecFilter.HEVC -> listOf(DebridStreamEncode.HEVC)
                        DebridStreamCodecFilter.AV1 -> listOf(DebridStreamEncode.AV1)
                    }
                )
            )
        }
    }

    suspend fun setStreamPreferences(preferences: DebridStreamPreferences) {
        editPlaybackSourceSettings {
            val normalized = preferences.normalized()
            it[streamPreferencesKey] = gson.toJson(normalized)
            it[streamMaxResultsKey] = normalizeDebridStreamMaxResults(normalized.maxResults)
            it[streamSortModeKey] = legacyModeForSortCriteria(normalized.sortCriteria).name
        }
    }

    private fun playbackSourceConfiguration(prefs: Preferences): List<Any> = listOf(
        prefs[cloudLibraryEnabledKey] ?: true, prefs[preferredResolverProviderIdKey].orEmpty(),
        prefs[connectedServiceFallbackEnabledKey] ?: true,
        normalizeDebridInstantPlaybackPreparationLimit(prefs[instantPlaybackPreparationLimitKey] ?: 0),
        parseStreamPreferences(prefs[streamPreferencesKey]) ?: legacyStreamPreferences(
            prefs[streamMaxResultsKey] ?: 0,
            enumValueOrDefault(prefs[streamSortModeKey], DebridStreamSortMode.DEFAULT),
            enumValueOrDefault(prefs[streamMinimumQualityKey], DebridStreamMinimumQuality.ANY),
            enumValueOrDefault(prefs[streamDolbyVisionFilterKey], DebridStreamFeatureFilter.ANY),
            enumValueOrDefault(prefs[streamHdrFilterKey], DebridStreamFeatureFilter.ANY),
            enumValueOrDefault(prefs[streamCodecFilterKey], DebridStreamCodecFilter.ANY)))

    private suspend fun editPlaybackSourceSettings(change: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        store().edit { prefs ->
            val before = playbackSourceConfiguration(prefs)
            change(prefs)
            if (before != playbackSourceConfiguration(prefs)) {
                // A persisted generation also rejects an in-flight capture after values return to A.
                prefs[firstWatchResolverRevisionKey] = java.util.UUID.randomUUID().toString()
                prefs[firstWatchEvidenceKey] = gson.toJson(firstWatchEvidence(prefs).copy(playback = null))
            }
        }
    }

    suspend fun setStreamTemplates(nameTemplate: String, descriptionTemplate: String) {
        store().edit {
            it[streamNameTemplateKey] = nameTemplate
            it[streamDescriptionTemplateKey] = descriptionTemplate
        }
    }

    suspend fun resetStreamTemplates() {
        setStreamTemplates(
            nameTemplate = DebridStreamFormatterDefaults.NAME_TEMPLATE,
            descriptionTemplate = DebridStreamFormatterDefaults.DESCRIPTION_TEMPLATE
        )
    }

    private inline fun <reified T : Enum<T>> enumValueOrDefault(value: String?, default: T): T {
        return runCatching { enumValueOf<T>(value.orEmpty()) }.getOrDefault(default)
    }

    private fun providerKey(providerId: String) = when (providerId) {
        DebridProviders.TORBOX_ID -> torboxApiKeyKey
        DebridProviders.PREMIUMIZE_ID -> premiumizeApiKeyKey
        DebridProviders.REAL_DEBRID_ID -> realDebridApiKeyKey
        DebridProviders.ALL_DEBRID_ID -> allDebridApiKeyKey
        else -> null
    }

    private fun preferredResolverProviderId(
        stored: String?,
        torboxApiKey: String,
        premiumizeApiKey: String,
        realDebridApiKey: String,
        allDebridApiKey: String
    ): String {
        val connected = listOf(
            DebridProviders.TORBOX_ID to torboxApiKey,
            DebridProviders.PREMIUMIZE_ID to premiumizeApiKey,
            DebridProviders.REAL_DEBRID_ID to realDebridApiKey,
            DebridProviders.ALL_DEBRID_ID to allDebridApiKey
        ).mapNotNull { (id, key) ->
            DebridProviders.byId(id)
                ?.takeIf { provider -> provider.visibleInUi && key.isNotBlank() }
                ?.id
        }
        val normalizedStored = DebridProviders.byId(stored)?.id
        return connected.firstOrNull { it == normalizedStored } ?: connected.firstOrNull().orEmpty()
    }

    /** The approved default changes only sort order, once per viewer; later choices remain. */
    private suspend fun migrateBitrateOrder(profileId: Int, snapshot: Preferences): Preferences {
        if (snapshot[bitrateOrderMigrationKey] == true && snapshot[selectedSizeOrderMigrationKey] == true) return snapshot
        var result = snapshot
        store(profileId).edit { current ->
            if (current[bitrateOrderMigrationKey] != true || current[selectedSizeOrderMigrationKey] != true) {
                val existing = parseStreamPreferences(current[streamPreferencesKey]) ?: legacyStreamPreferences(
                    current[streamMaxResultsKey] ?: 0,
                    enumValueOrDefault(current[streamSortModeKey], DebridStreamSortMode.DEFAULT),
                    enumValueOrDefault(current[streamMinimumQualityKey], DebridStreamMinimumQuality.ANY),
                    enumValueOrDefault(current[streamDolbyVisionFilterKey], DebridStreamFeatureFilter.ANY),
                    enumValueOrDefault(current[streamHdrFilterKey], DebridStreamFeatureFilter.ANY),
                    enumValueOrDefault(current[streamCodecFilterKey], DebridStreamCodecFilter.ANY))
                val criteria = if (current[bitrateOrderMigrationKey] != true) {
                    DebridStreamSortCriterion.bitrateFirstOrder(existing.sortCriteria.ifEmpty { DebridStreamSortCriterion.defaultOrder })
                } else DebridStreamSortCriterion.upgradeLegacySizeTie(existing.sortCriteria)
                if (criteria != existing.sortCriteria) current[streamPreferencesKey] = gson.toJson(existing.copy(sortCriteria = criteria))
                current[bitrateOrderMigrationKey] = true
                current[selectedSizeOrderMigrationKey] = true
            }
            result = current.toPreferences()
        }
        return result
    }

    private fun parseStreamPreferences(value: String?): DebridStreamPreferences? {
        return runCatching {
            gson.fromJson(value, DebridStreamPreferences::class.java)?.normalized()
        }.getOrNull()
    }

    private fun currentStreamPreferences(value: String?): DebridStreamPreferences {
        return parseStreamPreferences(value) ?: DebridStreamPreferences()
    }

    private fun legacyStreamPreferences(
        maxResults: Int,
        sortMode: DebridStreamSortMode,
        minimumQuality: DebridStreamMinimumQuality,
        dolbyVisionFilter: DebridStreamFeatureFilter,
        hdrFilter: DebridStreamFeatureFilter,
        codecFilter: DebridStreamCodecFilter
    ): DebridStreamPreferences {
        var preferences = DebridStreamPreferences(
            maxResults = normalizeDebridStreamMaxResults(maxResults),
            sortCriteria = sortCriteriaForLegacyMode(sortMode),
            requiredResolutions = resolutionsForMinimumQuality(minimumQuality)
        )
        preferences = when (dolbyVisionFilter) {
            DebridStreamFeatureFilter.ANY -> preferences
            DebridStreamFeatureFilter.EXCLUDE -> preferences.copy(excludedVisualTags = preferences.excludedVisualTags + listOf(DebridStreamVisualTag.DV, DebridStreamVisualTag.DV_ONLY, DebridStreamVisualTag.HDR_DV))
            DebridStreamFeatureFilter.ONLY -> preferences.copy(requiredVisualTags = preferences.requiredVisualTags + listOf(DebridStreamVisualTag.DV, DebridStreamVisualTag.DV_ONLY, DebridStreamVisualTag.HDR_DV))
        }
        preferences = when (hdrFilter) {
            DebridStreamFeatureFilter.ANY -> preferences
            DebridStreamFeatureFilter.EXCLUDE -> preferences.copy(excludedVisualTags = preferences.excludedVisualTags + listOf(DebridStreamVisualTag.HDR, DebridStreamVisualTag.HDR10, DebridStreamVisualTag.HDR10_PLUS, DebridStreamVisualTag.HLG, DebridStreamVisualTag.HDR_ONLY, DebridStreamVisualTag.HDR_DV))
            DebridStreamFeatureFilter.ONLY -> preferences.copy(requiredVisualTags = preferences.requiredVisualTags + listOf(DebridStreamVisualTag.HDR, DebridStreamVisualTag.HDR10, DebridStreamVisualTag.HDR10_PLUS, DebridStreamVisualTag.HLG, DebridStreamVisualTag.HDR_ONLY, DebridStreamVisualTag.HDR_DV))
        }
        preferences = when (codecFilter) {
            DebridStreamCodecFilter.ANY -> preferences
            DebridStreamCodecFilter.H264 -> preferences.copy(requiredEncodes = listOf(DebridStreamEncode.AVC))
            DebridStreamCodecFilter.HEVC -> preferences.copy(requiredEncodes = listOf(DebridStreamEncode.HEVC))
            DebridStreamCodecFilter.AV1 -> preferences.copy(requiredEncodes = listOf(DebridStreamEncode.AV1))
        }
        return preferences.normalized()
    }

    private fun resolutionsForMinimumQuality(quality: DebridStreamMinimumQuality): List<DebridStreamResolution> {
        return DebridStreamResolution.defaultOrder.filter { it.value >= quality.minResolution && it != DebridStreamResolution.UNKNOWN }
    }

    private fun sortCriteriaForLegacyMode(mode: DebridStreamSortMode): List<DebridStreamSortCriterion> {
        return when (mode) {
            DebridStreamSortMode.DEFAULT -> DebridStreamSortCriterion.originalOrder
            DebridStreamSortMode.QUALITY_DESC -> listOf(
                DebridStreamSortCriterion(DebridStreamSortKey.RESOLUTION, DebridStreamSortDirection.DESC),
                DebridStreamSortCriterion(DebridStreamSortKey.QUALITY, DebridStreamSortDirection.DESC),
                DebridStreamSortCriterion(DebridStreamSortKey.SIZE, DebridStreamSortDirection.DESC)
            )
            DebridStreamSortMode.SIZE_DESC -> listOf(DebridStreamSortCriterion(DebridStreamSortKey.SIZE, DebridStreamSortDirection.DESC))
            DebridStreamSortMode.SIZE_ASC -> listOf(DebridStreamSortCriterion(DebridStreamSortKey.SIZE, DebridStreamSortDirection.ASC))
        }
    }

    private fun legacyModeForSortCriteria(criteria: List<DebridStreamSortCriterion>): DebridStreamSortMode {
        val normalized = criteria.map { it.key to it.direction }
        val bestQuality = DebridStreamSortCriterion.defaultOrder.map { it.key to it.direction }
        fun legacySignature(mode: DebridStreamSortMode) = sortCriteriaForLegacyMode(mode).map { it.key to it.direction }
        return when {
            normalized.isEmpty() -> DebridStreamSortMode.DEFAULT
            normalized == bestQuality -> DebridStreamSortMode.QUALITY_DESC
            normalized == legacySignature(DebridStreamSortMode.QUALITY_DESC) -> DebridStreamSortMode.QUALITY_DESC
            normalized == legacySignature(DebridStreamSortMode.SIZE_DESC) -> DebridStreamSortMode.SIZE_DESC
            normalized == legacySignature(DebridStreamSortMode.SIZE_ASC) -> DebridStreamSortMode.SIZE_ASC
            else -> DebridStreamSortMode.DEFAULT
        }
    }

    private fun DebridStreamPreferences.normalized(): DebridStreamPreferences {
        val preferredResolutionsValue: List<DebridStreamResolution>? = preferredResolutions
        val requiredResolutionsValue: List<DebridStreamResolution>? = requiredResolutions
        val excludedResolutionsValue: List<DebridStreamResolution>? = excludedResolutions
        val preferredQualitiesValue: List<com.nuvio.tv.domain.model.DebridStreamQuality>? = preferredQualities
        val requiredQualitiesValue: List<com.nuvio.tv.domain.model.DebridStreamQuality>? = requiredQualities
        val excludedQualitiesValue: List<com.nuvio.tv.domain.model.DebridStreamQuality>? = excludedQualities
        val preferredVisualTagsValue: List<DebridStreamVisualTag>? = preferredVisualTags
        val requiredVisualTagsValue: List<DebridStreamVisualTag>? = requiredVisualTags
        val excludedVisualTagsValue: List<DebridStreamVisualTag>? = excludedVisualTags
        val preferredAudioTagsValue: List<com.nuvio.tv.domain.model.DebridStreamAudioTag>? = preferredAudioTags
        val requiredAudioTagsValue: List<com.nuvio.tv.domain.model.DebridStreamAudioTag>? = requiredAudioTags
        val excludedAudioTagsValue: List<com.nuvio.tv.domain.model.DebridStreamAudioTag>? = excludedAudioTags
        val preferredAudioChannelsValue: List<com.nuvio.tv.domain.model.DebridStreamAudioChannel>? = preferredAudioChannels
        val requiredAudioChannelsValue: List<com.nuvio.tv.domain.model.DebridStreamAudioChannel>? = requiredAudioChannels
        val excludedAudioChannelsValue: List<com.nuvio.tv.domain.model.DebridStreamAudioChannel>? = excludedAudioChannels
        val preferredEncodesValue: List<DebridStreamEncode>? = preferredEncodes
        val requiredEncodesValue: List<DebridStreamEncode>? = requiredEncodes
        val excludedEncodesValue: List<DebridStreamEncode>? = excludedEncodes
        val preferredLanguagesValue: List<com.nuvio.tv.domain.model.DebridStreamLanguage>? = preferredLanguages
        val requiredLanguagesValue: List<com.nuvio.tv.domain.model.DebridStreamLanguage>? = requiredLanguages
        val excludedLanguagesValue: List<com.nuvio.tv.domain.model.DebridStreamLanguage>? = excludedLanguages
        val requiredReleaseGroupsValue: List<String>? = requiredReleaseGroups
        val excludedReleaseGroupsValue: List<String>? = excludedReleaseGroups
        val sortCriteriaValue: List<DebridStreamSortCriterion>? = sortCriteria
        return copy(
            maxResults = normalizeDebridStreamMaxResults(maxResults),
            maxPerResolution = maxPerResolution.coerceIn(0, 100),
            maxPerQuality = maxPerQuality.coerceIn(0, 100),
            sizeMinGb = sizeMinGb.coerceIn(0, 100),
            sizeMaxGb = sizeMaxGb.coerceIn(0, 100),
            preferredResolutions = preferredResolutionsValue?.ifEmpty { DebridStreamResolution.defaultOrder } ?: DebridStreamResolution.defaultOrder,
            requiredResolutions = requiredResolutionsValue.orEmpty(),
            excludedResolutions = excludedResolutionsValue.orEmpty(),
            preferredQualities = preferredQualitiesValue?.ifEmpty { com.nuvio.tv.domain.model.DebridStreamQuality.defaultOrder } ?: com.nuvio.tv.domain.model.DebridStreamQuality.defaultOrder,
            requiredQualities = requiredQualitiesValue.orEmpty(),
            excludedQualities = excludedQualitiesValue.orEmpty(),
            preferredVisualTags = preferredVisualTagsValue?.ifEmpty { DebridStreamVisualTag.defaultOrder } ?: DebridStreamVisualTag.defaultOrder,
            requiredVisualTags = requiredVisualTagsValue.orEmpty(),
            excludedVisualTags = excludedVisualTagsValue.orEmpty(),
            preferredAudioTags = preferredAudioTagsValue?.ifEmpty { com.nuvio.tv.domain.model.DebridStreamAudioTag.defaultOrder } ?: com.nuvio.tv.domain.model.DebridStreamAudioTag.defaultOrder,
            requiredAudioTags = requiredAudioTagsValue.orEmpty(),
            excludedAudioTags = excludedAudioTagsValue.orEmpty(),
            preferredAudioChannels = preferredAudioChannelsValue?.ifEmpty { com.nuvio.tv.domain.model.DebridStreamAudioChannel.defaultOrder } ?: com.nuvio.tv.domain.model.DebridStreamAudioChannel.defaultOrder,
            requiredAudioChannels = requiredAudioChannelsValue.orEmpty(),
            excludedAudioChannels = excludedAudioChannelsValue.orEmpty(),
            preferredEncodes = preferredEncodesValue?.ifEmpty { DebridStreamEncode.defaultOrder } ?: DebridStreamEncode.defaultOrder,
            requiredEncodes = requiredEncodesValue.orEmpty(),
            excludedEncodes = excludedEncodesValue.orEmpty(),
            preferredLanguages = preferredLanguagesValue.orEmpty(),
            requiredLanguages = requiredLanguagesValue.orEmpty(),
            excludedLanguages = excludedLanguagesValue.orEmpty(),
            requiredReleaseGroups = requiredReleaseGroupsValue.orEmpty().map { it.trim() }.filter { it.isNotBlank() }.distinct(),
            excludedReleaseGroups = excludedReleaseGroupsValue.orEmpty().map { it.trim() }.filter { it.isNotBlank() }.distinct(),
            sortCriteria = sortCriteriaValue ?: DebridStreamSortCriterion.originalOrder
        )
    }
}
