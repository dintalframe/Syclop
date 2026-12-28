package com.nuvio.tv.core.debrid

import android.util.Log
import com.nuvio.tv.core.anime.NativeAnimeEpisodeMappings
import com.nuvio.tv.core.anime.NativeAnimeEpisodeProof
import com.nuvio.tv.core.cloud.CloudLibraryRepository
import com.nuvio.tv.core.cloud.CloudPlaybackCleanupScope

import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamClientResolve
import com.nuvio.tv.domain.model.StreamAvailabilityScope
import com.nuvio.tv.domain.model.StreamDebridCacheState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants
import com.nuvio.tv.core.streams.ServicePlaybackGrantRegistry
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DirectDebridResolver internal constructor(
    private val dataStore: DebridSettingsDataStore,
    private val torboxResolver: TorboxDirectDebridResolver,
    private val realDebridResolver: RealDebridDirectDebridResolver,
    private val allDebridResolver: AllDebridDirectDebridResolver,
    private val premiumizeResolver: PremiumizeDirectDebridResolver,
    private val localDebridService: LocalDebridService,
    private val scope: CoroutineScope,
    private val grants: ServicePlaybackGrantRegistry = ConnectedServicePlaybackGrants.registry,
    private val animeMappings: NativeAnimeEpisodeMappings? = null,
    private val overallBudgetMillis: Long = 30_000L,
    private val serviceBudgetMillis: Long = 12_000L,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val cleanupRepository: CloudLibraryRepository? = null,
    private val accountLibrary: NativeDebridAccountLibrary? = null
) {
    @Inject constructor(dataStore: DebridSettingsDataStore, torboxResolver: TorboxDirectDebridResolver,
        realDebridResolver: RealDebridDirectDebridResolver, allDebridResolver: AllDebridDirectDebridResolver,
        premiumizeResolver: PremiumizeDirectDebridResolver, localDebridService: LocalDebridService,
        cleanupRepository: CloudLibraryRepository, accountLibrary: NativeDebridAccountLibrary,
        animeMappings: NativeAnimeEpisodeMappings? = null) : this(
        dataStore, torboxResolver, realDebridResolver, allDebridResolver, premiumizeResolver, localDebridService,
        CoroutineScope(SupervisorJob() + Dispatchers.Default), animeMappings = animeMappings,
        cleanupRepository = cleanupRepository, accountLibrary = accountLibrary)
    private val mutex = Mutex()
    private val resolvedCache = mutableMapOf<String, CachedDirectDebridResolve>()
    private data class SharedResolve(val deferred: Deferred<NativeDebridAttempt>, var waiters: Int = 0)
    private val inFlightResolves = mutableMapOf<String, SharedResolve>()
    private val serviceCooldowns = LinkedHashMap<String, Long>()
    private data class AnimeOrigin(val binding: ServicePlaybackGrantRegistry.Scope, val proofKey: String, val videoId: String)
    private val animeOrigins = LinkedHashMap<String, AnimeOrigin>()
    private data class BroadcastOrigin(val binding: ServicePlaybackGrantRegistry.Scope, val proof: TurkishBroadcastEpisode)
    private val broadcastOrigins = LinkedHashMap<String, BroadcastOrigin>()

    init {
        scope.launch {
            combine(dataStore.activeProfileId, dataStore.settings) { profile, settings ->
                profile to DebridProviders.all().associate { it.id to settings.apiKeyFor(it.id).trim() }
            }.collect { (profile, credentials) -> grants.observe(profile, credentials, dataStore.activeProfileSelectionRevision, dataStore.activeCredentialRevision) }
        }
    }

    // Use the exact settings checked against the viewer's credentials for this decision.
    // Never retain this snapshot across requests. A grant still requires a fresh check.
    private class PlaybackSnapshot(val binding: ServicePlaybackGrantRegistry.Scope, val settings: DebridSettings)

    private suspend fun playbackScope() = playbackSnapshot()?.binding

    private suspend fun playbackSnapshot(): PlaybackSnapshot? {
        val profile = dataStore.activeProfileId.value
        val selectionRevision = dataStore.activeProfileSelectionRevision
        val accountRevision = dataStore.activeCredentialRevision
        if (accountRevision < 0L) return null
        val credentials = dataStore.playbackCredentialsForProfile(profile).mapValues { it.value.trim() }
        if (dataStore.activeProfileId.value != profile) return null
        val settings = dataStore.settings.first()
        if (credentials.any { (id, key) -> settings.apiKeyFor(id).trim() != key }) return null
        if (dataStore.activeProfileId.value != profile || dataStore.activeProfileSelectionRevision != selectionRevision ||
            dataStore.activeCredentialRevision != accountRevision) return null
        return PlaybackSnapshot(grants.observe(profile, credentials, selectionRevision, accountRevision), settings)
    }

    private fun bindingIsCurrent(binding: ServicePlaybackGrantRegistry.Scope): Boolean =
        binding.accountRevision >= 0L && dataStore.activeProfileId.value == binding.profileId &&
            dataStore.activeProfileSelectionRevision == binding.selectionRevision &&
            dataStore.activeCredentialRevision == binding.accountRevision && grants.scopeIsCurrent(binding)

    /** Recheck a previously authorized URL inside a queued preference edit. Playback still needs the episode check. */
    internal fun preparePlaybackPermitCheck(url: String): () -> Boolean = grants.preparePermitCheck(url)

    suspend fun isPlaybackAuthorized(url: String, expectedProfileId: Int? = null,
        nativeVideoId: String? = null, season: Int? = null, episode: Int? = null, nativeMediaType: String? = null): Boolean {
        val binding = playbackScope() ?: return false
        if (expectedProfileId != null && binding.profileId != expectedProfileId) return false
        return mutex.withLock {
            if (!grants.permits(url, binding)) return@withLock false
            val broadcast = broadcastOrigins[url]
            if (broadcast != null && (broadcast.binding != binding ||
                    !broadcast.proof.matchesContext(nativeVideoId, season, episode, nativeMediaType))) return@withLock false
            val origin = animeOrigins[url]
            if (!nativeVideoId.requiresNativeAnimeProof(nativeMediaType, season, episode) &&
                !origin.requiresKitsuOwner(nativeVideoId)) return@withLock true
            if (nativeVideoId == null || !validNativeAnimeContext(nativeVideoId, season, episode, nativeMediaType)) {
                return@withLock false
            }
            val proof = animeMappings?.cachedProof(nativeVideoId)?.takeIf { it.hasTrustedTitleIdentity }
                ?: return@withLock false
            origin == AnimeOrigin(binding, proof.cacheKey, nativeVideoId) && bindingIsCurrent(binding)
        }
    }

    suspend fun resolve(stream: Stream, season: Int?, episode: Int?, allowFallback: Boolean = true,
        nativeVideoId: String? = null, allowAnimeMappingFetch: Boolean = true,
        nativeMediaType: String? = null, onProviderAttempt: (String) -> Unit = {}): DirectDebridResolveResult =
        withTimeoutOrNull(overallBudgetMillis.coerceAtLeast(1L)) {
            resolveWithinBudget(stream, season, episode, allowFallback, nativeVideoId,
                allowAnimeMappingFetch, nativeMediaType, onProviderAttempt)
        } ?: DirectDebridResolveResult.Failure(DirectDebridFailure(DirectDebridFailureReason.TIMED_OUT))

    private suspend fun resolveWithinBudget(stream: Stream, season: Int?, episode: Int?, allowFallback: Boolean,
        nativeVideoId: String?, allowAnimeMappingFetch: Boolean,
        nativeMediaType: String?, onProviderAttempt: (String) -> Unit): DirectDebridResolveResult {
        val snapshot = playbackSnapshot() ?: return DirectDebridResolveResult.MissingApiKey
        val binding = snapshot.binding
        val settings = snapshot.settings
        if (!bindingIsCurrent(binding)) throw kotlinx.coroutines.CancellationException("The connected service changed.")
        val broadcast = stream.nativeTurkishBroadcastEpisode
        if (broadcast != null && (!broadcast.matchesContext(nativeVideoId, season, episode, nativeMediaType) ||
                !NativeDebridFallbackRouter.neutralHashSource(stream))) return DirectDebridResolveResult.Stale
        val animeProof = if (nativeVideoId.requiresNativeAnimeProof(nativeMediaType, season, episode) || stream.requiresKitsuEpisodeProof(nativeVideoId)) {
            val videoId = nativeVideoId ?: return DirectDebridResolveResult.Stale
            if (!validNativeAnimeContext(videoId, season, episode, nativeMediaType) || !canSelectNativeAnimeFile(stream))
                return DirectDebridResolveResult.Stale
            // An Express row was admitted using this exact cached mapping. A replacement
            // mapping requires a new search, even if the replacement also has trusted titles.
            (if (allowAnimeMappingFetch && stream.nativeKitsuProofCacheKey == null) {
                animeMappings?.proof(videoId) { bindingIsCurrent(binding) }
            } else animeMappings?.cachedProof(videoId))?.takeIf { stream.acceptsAnimeProof(videoId, it) }
                ?: return DirectDebridResolveResult.Stale
        } else null
        if (animeProof != null && !stream.matchesNativeAnimeSource(animeProof)) return wrongDebridFile(null)
        if (!bindingIsCurrent(binding)) throw kotlinx.coroutines.CancellationException("The selected viewer changed.")
        val eligibleAccounts = resolutionAccounts(stream, settings, allowFallback)
        val libraryOnly = stream.hasAccountLibraryEvidence()
        val accounts = if (libraryOnly) eligibleAccounts
            .filter { stream.accountLibraryFile(it.provider.id, binding.availabilityScope()) != null } else eligibleAccounts
        if (accounts.isEmpty()) return DirectDebridResolveResult.Stale
        val route = NativeDebridFallbackRouter.resolve(accounts,
            isCurrent = { bindingIsCurrent(binding) },
            onAttempt = onProviderAttempt, sequential = libraryOnly) { account ->
            resolveAttempt(stream, season, episode, binding, account, animeProof, nativeVideoId)
        }
        val result = route.result
        if (result is DirectDebridResolveResult.Success) {
            val provider = route.providerId ?: return DirectDebridResolveResult.Error
            if (playbackScope() != binding) {
                Log.w("DebridResolve", "stage=final_grant result=scope_changed")
                return DirectDebridResolveResult.Error
            }
            if (!issuePlaybackGrant(result.url, provider, binding, animeProof, nativeVideoId, broadcast)) {
                Log.w("DebridResolve", "stage=final_grant result=policy_rejected")
                return DirectDebridResolveResult.Error
            }
            rememberCreatedCleanup(result, provider, binding)
            return result.copy(providerId = provider)
        }
        return result
    }

    private fun resolutionAccounts(stream: Stream, settings: DebridSettings,
        allowFallback: Boolean): List<DebridServiceCredential> {
        if (!settings.canResolvePlayableLinks) return emptyList()
        if (NativeDebridFallbackRouter.neutralHashSource(stream)) return NativeDebridFallbackRouter.accounts(settings, allowFallback)
        // Provider-specific addon/hoster contracts and signed URLs are never rebound.
        if (stream.needsLocalDebridResolve()) return emptyList()
        val providerId = DebridProviders.byId(stream.clientResolve?.service)?.id ?: return emptyList()
        val account = settings.resolverServices.firstOrNull { it.provider.id == providerId } ?: return emptyList()
        val hoster = providerId in setOf(DebridProviders.REAL_DEBRID_ID, DebridProviders.ALL_DEBRID_ID) &&
            stream.clientResolve?.type.let { it.equals("hoster", true) || it.equals("http", true) }
        return if (hoster || (stream.isDirectDebrid() && stream.getStreamUrl() == null)) listOf(account) else emptyList()
    }

    private suspend fun resolveAttempt(stream: Stream, season: Int?, episode: Int?,
        binding: ServicePlaybackGrantRegistry.Scope, account: DebridServiceCredential,
        animeProof: NativeAnimeEpisodeProof?, nativeVideoId: String?): NativeDebridAttempt {
        val cooldownKey = "${binding.profileId}:${binding.revision}:${binding.selectionRevision}:${binding.accountRevision}:${account.provider.id}"
        val cacheKey = if (stream.hasAccountLibraryEvidence()) null else
            stream.directDebridResolveCacheKey(season, episode, account, animeProof, nativeVideoId)
                ?.let { "${binding.profileId}:${binding.revision}:$it" }
        if (cacheKey != null) getCachedResult(cacheKey, binding, account.provider.id)?.let { return NativeDebridAttempt(it) }
        mutex.withLock {
            val until = serviceCooldowns[cooldownKey]
            if (until != null && until > clock()) return NativeDebridAttempt(DirectDebridResolveResult.Failure(
                DirectDebridFailure(DirectDebridFailureReason.RATE_LIMITED, account.provider.id,
                    ((until - clock()).coerceAtLeast(1L) - 1L) / 1_000L + 1L)))
            serviceCooldowns.remove(cooldownKey)
        }
        if (cacheKey == null) return boundedResolveUncached(stream, season, episode, binding, account, animeProof)
        val newResolve = scope.async(start = CoroutineStart.LAZY) {
            boundedResolveUncached(stream, season, episode, binding, account, animeProof)
        }
        val activeResolve = try {
            mutex.withLock {
                getCachedResultLocked(cacheKey, binding, account.provider.id)?.let { return@withLock null to it }
                val entry = inFlightResolves.getOrPut(cacheKey) { SharedResolve(newResolve) }
                entry.waiters++
                entry to null
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            newResolve.cancel()
            throw cancelled
        }
        activeResolve.second?.let { newResolve.cancel(); return NativeDebridAttempt(it) }
        val entry = activeResolve.first ?: return NativeDebridAttempt(DirectDebridResolveResult.Error)
        val deferred = entry.deferred
        if (deferred !== newResolve) newResolve.cancel() else deferred.start()
        return try {
            val outcome = deferred.await()
            if (outcome.result is DirectDebridResolveResult.Success &&
                bindingIsCurrent(binding)) {
                mutex.withLock { resolvedCache[cacheKey] = CachedDirectDebridResolve(outcome.result, binding,
                    System.currentTimeMillis(), account.provider.id) }
            }
            outcome
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    entry.waiters--
                    if (entry.waiters == 0 && inFlightResolves[cacheKey] === entry) {
                        inFlightResolves.remove(cacheKey)
                        // A cancelled selection leaves no independent network operation behind;
                        // another waiting selection still owns the same bounded job.
                        if (deferred.isActive) deferred.cancel()
                    }
                }
            }
        }
    }

    private suspend fun boundedResolveUncached(stream: Stream, season: Int?, episode: Int?,
        binding: ServicePlaybackGrantRegistry.Scope, account: DebridServiceCredential,
        animeProof: NativeAnimeEpisodeProof?): NativeDebridAttempt {
        val outcome = withTimeoutOrNull(serviceBudgetMillis.coerceAtLeast(1L)) {
            try {
                resolveUncached(stream, season, episode, binding, account, animeProof)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                NativeDebridAttempt(directDebridExceptionFailure(error, account.provider.id))
            }
        } ?: NativeDebridAttempt(DirectDebridResolveResult.Failure(
            DirectDebridFailure(DirectDebridFailureReason.TIMED_OUT, account.provider.id)))
        val failure = outcome.result as? DirectDebridResolveResult.Failure
        if (failure?.detail?.reason == DirectDebridFailureReason.RATE_LIMITED && bindingIsCurrent(binding)) {
            val seconds = failure.detail.retryAfterSeconds?.coerceAtLeast(1L) ?: 60L
            val delay = if (seconds > Long.MAX_VALUE / 1_000L) Long.MAX_VALUE else seconds * 1_000L
            val now = clock()
            val deadline = if (now > Long.MAX_VALUE - delay) Long.MAX_VALUE else now + delay
            mutex.withLock {
                val key = "${binding.profileId}:${binding.revision}:${binding.selectionRevision}:${binding.accountRevision}:${account.provider.id}"
                serviceCooldowns[key] = maxOf(serviceCooldowns[key] ?: Long.MIN_VALUE, deadline)
                while (serviceCooldowns.size > 128) serviceCooldowns.remove(serviceCooldowns.keys.first())
            }
        }
        return outcome
    }

    suspend fun cachedPlayableStream(stream: Stream, season: Int?, episode: Int?, nativeVideoId: String? = null, nativeMediaType: String? = null): Stream? {
        if (stream.hasAccountLibraryEvidence()) return null
        val snapshot = playbackSnapshot() ?: return null
        val binding = snapshot.binding
        val settings = snapshot.settings
        if (!bindingIsCurrent(binding)) return null
        val broadcast = stream.nativeTurkishBroadcastEpisode
        if (broadcast != null && (!broadcast.matchesContext(nativeVideoId, season, episode, nativeMediaType) ||
                !NativeDebridFallbackRouter.neutralHashSource(stream))) return null
        val animeProof = if (nativeVideoId.requiresNativeAnimeProof(nativeMediaType, season, episode) || stream.requiresKitsuEpisodeProof(nativeVideoId)) {
            val videoId = nativeVideoId ?: return null
            if (!validNativeAnimeContext(videoId, season, episode, nativeMediaType) || !canSelectNativeAnimeFile(stream)) return null
            animeMappings?.cachedProof(videoId)?.takeIf { stream.acceptsAnimeProof(videoId, it) } ?: return null
        } else null
        if (animeProof != null && !stream.matchesNativeAnimeSource(animeProof)) return null
        for (account in resolutionAccounts(stream, settings, true)) {
            if (!bindingIsCurrent(binding)) return null
            val key = stream.directDebridResolveCacheKey(season, episode, account, animeProof, nativeVideoId)
                ?.let { "${binding.profileId}:${binding.revision}:$it" } ?: continue
            val result = getCachedResult(key, binding, account.provider.id) ?: continue
            if (playbackScope() != binding ||
                !issuePlaybackGrant(result.url, account.provider.id, binding, animeProof, nativeVideoId, broadcast)) {
                return null
            }
            rememberCreatedCleanup(result, account.provider.id, binding)
            return stream.withResolvedDebridUrl(result.copy(providerId = account.provider.id))
        }
        return null
    }

    suspend fun resolveToPlayableStream(stream: Stream, season: Int?, episode: Int?, allowFallback: Boolean = true,
        nativeVideoId: String? = null, allowAnimeMappingFetch: Boolean = true,
        nativeMediaType: String? = null, onProviderAttempt: (String) -> Unit = {}): DirectDebridPlayableResult {
        if (!shouldResolveToPlayableStream(stream)) {
            val url = stream.getStreamUrl()
            val binding = if (url != null) playbackScope() else null
            return mutex.withLock {
                val origin = url?.let(animeOrigins::get)
                val broadcast = stream.nativeTurkishBroadcastEpisode
                val broadcastOrigin = url?.let(broadcastOrigins::get)
                if (broadcast != null || broadcastOrigin != null) {
                    if (broadcastOrigin == null || broadcastOrigin.binding != binding ||
                        !broadcastOrigin.proof.matchesContext(nativeVideoId, season, episode, nativeMediaType) ||
                        (broadcast != null && broadcastOrigin.proof.cacheKey != broadcast.cacheKey))
                        return@withLock DirectDebridPlayableResult.Stale
                }
                if (!nativeVideoId.requiresNativeAnimeProof(nativeMediaType, season, episode) &&
                    stream.nativeKitsuProofCacheKey == null &&
                    !origin.requiresKitsuOwner(nativeVideoId)) {
                    return@withLock if (url != null && binding != null && grants.permits(url, binding)) {
                        DirectDebridPlayableResult.Success(stream)
                    } else DirectDebridPlayableResult.MissingApiKey
                }
                if (nativeVideoId == null || !validNativeAnimeContext(nativeVideoId, season, episode, nativeMediaType)) {
                    return@withLock DirectDebridPlayableResult.Stale
                }
                val proof = animeMappings?.cachedProof(nativeVideoId)?.takeIf { stream.acceptsAnimeProof(nativeVideoId, it) }
                    ?: return@withLock DirectDebridPlayableResult.Stale
                if (!stream.matchesNativeAnimeSource(proof)) return@withLock DirectDebridPlayableResult.Failure(
                    DirectDebridFailure(DirectDebridFailureReason.WRONG_EPISODE))
                if (url != null && binding != null && origin == AnimeOrigin(binding, proof.cacheKey, nativeVideoId) &&
                    grants.permits(url, binding)) DirectDebridPlayableResult.Success(stream)
                    else DirectDebridPlayableResult.Stale
            }
        }
        return when (val result = resolve(stream, season, episode, allowFallback, nativeVideoId, allowAnimeMappingFetch, nativeMediaType, onProviderAttempt)) {
            is DirectDebridResolveResult.Success -> DirectDebridPlayableResult.Success(stream.withResolvedDebridUrl(result))
            is DirectDebridResolveResult.Failure -> DirectDebridPlayableResult.Failure(result.detail)
            DirectDebridResolveResult.MissingApiKey -> DirectDebridPlayableResult.MissingApiKey
            DirectDebridResolveResult.NotCached -> DirectDebridPlayableResult.NotCached
            DirectDebridResolveResult.Stale -> DirectDebridPlayableResult.Stale
            DirectDebridResolveResult.Error -> DirectDebridPlayableResult.Error
        }
    }

    suspend fun shouldResolveToPlayableStream(stream: Stream): Boolean =
        resolutionAccounts(stream, dataStore.settings.first(), false).isNotEmpty()

    private suspend fun getCachedResult(key: String, binding: ServicePlaybackGrantRegistry.Scope, providerId: String) =
        mutex.withLock { getCachedResultLocked(key, binding, providerId) }

    private fun getCachedResultLocked(key: String, binding: ServicePlaybackGrantRegistry.Scope, providerId: String): DirectDebridResolveResult.Success? {
        val cached = resolvedCache[key] ?: return null
        val cloudItem = cached.result.createdCloudItem
        return if (cached.providerId == providerId && cached.isReusable(binding, System.currentTimeMillis()) &&
            (cloudItem == null || cleanupRepository?.wasDeleted(binding.cleanupScope(), cloudItem) != true)) cached.result
            else { resolvedCache.remove(key); null }
    }

    private suspend fun resolveUncached(stream: Stream, season: Int?, episode: Int?,
        binding: ServicePlaybackGrantRegistry.Scope, account: DebridServiceCredential,
        animeProof: NativeAnimeEpisodeProof?): NativeDebridAttempt {
        val broadcast = stream.nativeTurkishBroadcastEpisode
        val availabilityScope = binding.availabilityScope()
        val neutral = NativeDebridFallbackRouter.neutralHashSource(stream)
        val libraryOnly = stream.hasAccountLibraryEvidence()
        var operation = CapturedDebridOperation(account.provider.id, account.apiKey, availabilityScope.takeIf { neutral }) {
            bindingIsCurrent(binding)
        }.withEpisodeProofs(animeProof, broadcast)
        cleanupRepository?.takeUnless { libraryOnly }?.let { repository ->
            operation = operation.withTorrentInventory {
                repository.torrentIdsBeforeCreate(binding.cleanupScope(), account.provider.id, account.apiKey)
            }
        }
        val rawResult = when {
            libraryOnly -> {
                val hash = stream.localAvailabilityHash() ?: return NativeDebridAttempt(DirectDebridResolveResult.Stale)
                val file = stream.accountLibraryFile(account.provider.id, availabilityScope)
                    ?: return NativeDebridAttempt(DirectDebridResolveResult.Stale)
                accountLibrary?.resolve(account, availabilityScope, hash, file, stream, season, episode, operation)
                    ?: DirectDebridResolveResult.Stale
            }
            neutral -> resolveNeutralHash(stream, season, episode, account, operation, binding)
            else -> resolveProvider(stream, season, episode, account.provider.id, operation)
        }
        // A service response cannot authorize a URL that the final playback policy rejects.
        // Treat that service attempt as failed before caching; never upgrade HTTP to HTTPS.
        val result = if (rawResult is DirectDebridResolveResult.Success) {
            // A final service filename that contradicts the exact selected-file proof is terminal.
            if (animeProof != null && rawResult.filename?.let(animeProof::matchesFile) != true)
                return NativeDebridAttempt(wrongDebridFile(account.provider.id))
            if (broadcast != null && rawResult.filename?.let(broadcast::matchesFile) != true)
                return NativeDebridAttempt(wrongDebridFile(account.provider.id))
            if (com.nuvio.tv.core.streams.SyclopPlaybackPolicy.isHttps(rawResult.url))
                rawResult.copy(videoSize = rawResult.videoSize?.takeIf { it > 0L }) else DirectDebridResolveResult.Error
        } else rawResult
        return NativeDebridAttempt(result)
    }

    private suspend fun rememberCreatedCleanup(
        result: DirectDebridResolveResult.Success,
        providerId: String,
        binding: ServicePlaybackGrantRegistry.Scope
    ) {
        val item = result.createdCloudItem?.takeIf { it.providerId == providerId } ?: return
        cleanupRepository?.rememberCreatedPlaybackCleanup(result.url, item, binding.cleanupScope())
    }

    private fun ServicePlaybackGrantRegistry.Scope.availabilityScope() =
        StreamAvailabilityScope(profileId, selectionRevision, accountRevision)

    private fun ServicePlaybackGrantRegistry.Scope.cleanupScope() =
        CloudPlaybackCleanupScope(profileId, selectionRevision, accountRevision)

    private suspend fun resolveProvider(stream: Stream, season: Int?, episode: Int?, providerId: String,
        operation: CapturedDebridOperation): DirectDebridResolveResult = when (providerId) {
        DebridProviders.TORBOX_ID -> torboxResolver.resolve(stream, season, episode, operation)
        DebridProviders.PREMIUMIZE_ID -> premiumizeResolver.resolve(stream, season, episode, operation)
        DebridProviders.REAL_DEBRID_ID -> realDebridResolver.resolve(stream, season, episode, operation)
        DebridProviders.ALL_DEBRID_ID -> allDebridResolver.resolve(stream, season, episode, operation)
        else -> DirectDebridResolveResult.Error
    }

    private fun Stream.directDebridResolveCacheKey(season: Int?, episode: Int?, account: DebridServiceCredential,
        animeProof: NativeAnimeEpisodeProof?, nativeVideoId: String?): String? {
        val resolve = clientResolve
        val identity = if (NativeDebridFallbackRouter.neutralHashSource(this)) getEffectiveInfoHash()
            else resolve?.infoHash ?: resolve?.magnetUri ?: getStreamUrl() ?: resolve?.torrentName ?: resolve?.filename
        identity ?: return null
        val identityKey = if (NativeDebridFallbackRouter.neutralHashSource(this) || resolve?.infoHash != null)
            identity.trim().lowercase() else identity.trim()
        return listOf(account.provider.id, account.apiKey.trim().stableFingerprint(), identityKey,
            getEffectiveFileIdx()?.toString().orEmpty(), (resolve?.filename ?: behaviorHints?.filename).orEmpty().trim(),
            (season ?: resolve?.season)?.toString().orEmpty(), (episode ?: resolve?.episode)?.toString().orEmpty(),
            animeProof?.let { "$nativeVideoId:${it.cacheKey}:${nativeAnimeHintKey()}" } ?: "not-mal",
            nativeTurkishBroadcastEpisode?.cacheKey.orEmpty()).joinToString("|")
    }

    /** Every selector-relevant hint is bound, including absent versus present-empty values. */
    private fun Stream.nativeAnimeHintKey(): String {
        val resolve = clientResolve
        val hints = listOf(fileIdx?.toString(), resolve?.fileIdx?.toString(), title, behaviorHints?.filename,
            resolve?.filename, resolve?.torrentName, resolve?.stream?.raw?.filename, resolve?.stream?.raw?.torrentName)
        val encoded = hints.joinToString("") { value -> if (value == null) "-1:" else "${value.length}:$value" }
        // Preserve every UTF-16 code unit; a replacement encoder must not collapse malformed
        // provider strings into a different explicit filename's cache identity.
        val bytes = java.nio.ByteBuffer.allocate(encoded.length * 2)
        for (character in encoded) bytes.putChar(character)
        return java.security.MessageDigest.getInstance("SHA-256").digest(bytes.array()).toHexString()
    }

    private fun AnimeOrigin?.requiresKitsuOwner(videoId: String?): Boolean = this != null &&
        (this.videoId.startsWith("kitsu:") || videoId?.startsWith("kitsu:") == true)

    private suspend fun issuePlaybackGrant(url: String, provider: String, binding: ServicePlaybackGrantRegistry.Scope,
        proof: NativeAnimeEpisodeProof?, videoId: String?, broadcast: TurkishBroadcastEpisode?): Boolean = mutex.withLock {
        val staleOrigin = proof == null && animeOrigins[url]?.let { !grants.permits(url, it.binding) } == true
        val staleBroadcast = broadcast == null && broadcastOrigins[url]?.let { !grants.permits(url, it.binding) } == true
        if (!grants.issue(url, provider, binding)) return@withLock false
        if (proof != null && videoId != null) {
            animeOrigins[url] = AnimeOrigin(binding, proof.cacheKey, videoId)
        } else if (staleOrigin) {
            animeOrigins.remove(url)
        }
        if (animeOrigins.size > 256) {
            // Registry capacity is smaller. A recently reissued live grant must keep its proof.
            animeOrigins.entries.removeAll { (previousUrl, origin) -> !grants.permits(previousUrl, origin.binding) }
        }
        if (broadcast != null) broadcastOrigins[url] = BroadcastOrigin(binding, broadcast)
        else if (staleBroadcast) broadcastOrigins.remove(url)
        if (broadcastOrigins.size > 256) {
            broadcastOrigins.entries.removeAll { (previousUrl, origin) -> !grants.permits(previousUrl, origin.binding) }
        }
        true
    }

    private suspend fun resolveNeutralHash(stream: Stream, season: Int?, episode: Int?, account: DebridServiceCredential,
        operation: CapturedDebridOperation, binding: ServicePlaybackGrantRegistry.Scope): DirectDebridResolveResult {
        val hash = canonicalAvailabilityHash(stream.getEffectiveInfoHash()) ?: return DirectDebridResolveResult.Stale
        val availability = stream.nativeAvailabilityFor(account.provider.id,
            binding.availabilityScope())
        if (availability?.state == StreamDebridCacheState.NOT_CACHED) return DirectDebridResolveResult.NotCached
        if (availability?.state != StreamDebridCacheState.CACHED && account.provider.supports(DebridProviderCapability.LocalTorrentCacheCheck)) {
            if (scopedDebridRequest(operation) { localDebridService.isCached(account, hash) } == false) return DirectDebridResolveResult.NotCached
        }
        // Rebuild only the validated neutral hash. Do not forward addon headers, hoster URLs,
        // signed service URLs, tracker passkeys, serviceIndex or cached claims to another service.
        val resolveStream = stream.copy(url = null, externalUrl = null, sources = null, debridCacheStatus = availability,
            nativeDebridAvailability = emptyList(),
            behaviorHints = stream.behaviorHints?.copy(proxyHeaders = null),
            clientResolve = StreamClientResolve(type = "torrent", infoHash = hash, fileIdx = stream.getEffectiveFileIdx(),
                magnetUri = "magnet:?xt=urn:btih:$hash", sources = null, torrentName = null,
                filename = stream.behaviorHints?.filename, mediaType = null, mediaId = null, mediaOnlyId = null,
                title = stream.title ?: stream.name, season = season, episode = episode, service = account.provider.id,
                serviceIndex = null, serviceExtension = null, isCached = availability?.state == StreamDebridCacheState.CACHED))
        return resolveProvider(resolveStream, season, episode, account.provider.id, operation)
    }

}

internal fun String?.requiresNativeAnimeProof(mediaType: String?, season: Int?, episode: Int?): Boolean {
    if (this?.startsWith("mal:", ignoreCase = true) != true) return false
    // A native MAL movie has no episode identity. Never infer this exemption from addon fields.
    return !(mediaType == "movie" && season == null && episode == null && Regex("^mal:[1-9][0-9]{0,9}$").matches(this))
}

internal fun validNativeAnimeContext(videoId: String, season: Int?, episode: Int?, mediaType: String?): Boolean {
    if (mediaType == "movie") return false
    // The raw Kitsu video ID names the catalog ordinal. UI coordinates may be TVDB S/E.
    if (NativeAnimeEpisodeMappings.kitsuIdentity(videoId) != null) return true
    val identity = NativeAnimeEpisodeMappings.identity(videoId) ?: return false
    return (season == null || season == 1) && (episode == null || episode == identity.second)
}

internal fun Stream.acceptsAnimeProof(videoId: String, proof: NativeAnimeEpisodeProof): Boolean {
    if (!proof.hasTrustedTitleIdentity) return false
    val expected = nativeKitsuProofCacheKey ?: return true
    val (kitsuId, ordinal) = NativeAnimeEpisodeMappings.kitsuIdentity(videoId) ?: return false
    return proof.cacheKey == expected && proof.isKitsuEpisode(kitsuId, ordinal) &&
        proof.tvdbShowId != null && proof.tvdbSeason != null && proof.tvdbEpisode != null
}

/** Reject an unrelated declared release before its hash can reach any account API. */
internal fun Stream.matchesNativeAnimeSource(proof: NativeAnimeEpisodeProof): Boolean {
    if (!proof.hasTrustedTitleIdentity) return false
    val resolve = clientResolve
    if (fileIdx != null && resolve?.fileIdx != null && fileIdx != resolve.fileIdx) return false
    val filenameHints = listOfNotNull(behaviorHints?.filename, resolve?.filename, resolve?.stream?.raw?.filename)
    if (filenameHints.any { it.isBlank() || !proof.matchesFile(it) }) return false
    val basenames = filenameHints.map { it.trim().replace('\\', '/').substringAfterLast('/').lowercase(java.util.Locale.ROOT) }.distinct()
    if (basenames.size > 1) return false // One actual file cannot satisfy different explicit basenames.
    val names = listOfNotNull(title, behaviorHints?.filename, resolve?.filename, resolve?.torrentName,
        resolve?.stream?.raw?.filename, resolve?.stream?.raw?.torrentName).filter { it.isNotBlank() }
    return names.isNotEmpty() && names.all(proof::acceptsReleaseTitle)
}

internal fun canSelectNativeAnimeFile(stream: Stream): Boolean =
    stream.getEffectiveInfoHash()?.matches(Regex("[0-9a-fA-F]{40}|[a-zA-Z2-7]{32}")) == true &&
        stream.getStreamUrl().let { it == null || it.startsWith("magnet:", true) }

/** Native Express proof bindings and declared standalone episode labels require a Kitsu proof. */
internal fun Stream.requiresKitsuEpisodeProof(videoId: String?): Boolean {
    if (nativeKitsuProofCacheKey != null) return true
    if (videoId == null || NativeAnimeEpisodeMappings.kitsuIdentity(videoId) == null) return false
    val resolve = clientResolve
    val filenames = listOfNotNull(behaviorHints?.filename, resolve?.filename, resolve?.stream?.raw?.filename)
        .filter(String::isNotBlank)
    val hints = filenames.ifEmpty { listOfNotNull(title, resolve?.torrentName, resolve?.stream?.raw?.torrentName) }
    return hints.any(NativeAnimeEpisodeProof::hasStandaloneEpisodeHint)
}

private const val DIRECT_DEBRID_RESOLVE_CACHE_TTL_MS = 15L * 60L * 1000L

internal data class CachedDirectDebridResolve(
    val result: DirectDebridResolveResult.Success,
    val origin: ServicePlaybackGrantRegistry.Scope,
    val cachedAtMs: Long,
    val providerId: String? = null
) {
    fun isReusable(binding: ServicePlaybackGrantRegistry.Scope, nowMs: Long): Boolean =
        origin == binding && nowMs - cachedAtMs in 0..DIRECT_DEBRID_RESOLVE_CACHE_TTL_MS
}

sealed class DirectDebridPlayableResult {
    data class Success(val stream: Stream) : DirectDebridPlayableResult()
    data class Failure(val detail: DirectDebridFailure) : DirectDebridPlayableResult()
    data object MissingApiKey : DirectDebridPlayableResult()
    data object NotCached : DirectDebridPlayableResult()
    data object Stale : DirectDebridPlayableResult()
    data object Error : DirectDebridPlayableResult()
}

private fun String.stableFingerprint(): String {
    val hash = fold(1125899906842597L) { acc, char -> (acc * 31L) + char.code }
    return hash.toULong().toString(16)
}

private fun Stream.withResolvedDebridUrl(result: DirectDebridResolveResult.Success): Stream =
    copy(
        url = result.url,
        externalUrl = null,
        clientResolve = null,
        debridCacheStatus = null,
        nativeDebridAvailability = emptyList(),
        nativeResolvedProviderId = result.providerId,
        behaviorHints = behaviorHints.mergeResolvedDebridHints(result),
        nativeFileMetadata = com.nuvio.tv.domain.model.StreamFileMetadata(
            selectedFileBytes = result.videoSize?.takeIf { it > 0L } ?: nativeFileMetadata?.selectedFileBytes?.takeIf { url == result.url },
            durationMillis = nativeFileMetadata?.durationMillis?.takeIf { url == result.url },
            durationOrigin = nativeFileMetadata?.durationOrigin?.takeIf { url == result.url },
            sourceIdentity = nativeFileMetadata?.sourceIdentity ?: stableKey(0).substringBeforeLast('|')
        )
    )

private fun StreamBehaviorHints?.mergeResolvedDebridHints(
    result: DirectDebridResolveResult.Success
): StreamBehaviorHints {
    val current = this
    if (current != null) {
        return current.copy(
            proxyHeaders = null, // Authenticated service URLs do not inherit arbitrary addon proxy headers.
            filename = result.filename ?: current.filename,
            videoSize = result.videoSize
        )
    }
    return StreamBehaviorHints(
        notWebReady = null,
        bingeGroup = null,
        countryWhitelist = null,
        proxyHeaders = null,
        filename = result.filename,
        videoSize = result.videoSize
    )
}
