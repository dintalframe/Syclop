@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv.ui.screens.player

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.SourceProviderOutcome
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.repository.StreamRepository
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONObject

/** The controller test's sole discovery seam; no live repository or transport delegation. */
internal class OwnedSourceRetryRepository(private val contentId: String,
    val current: Stream, private val recovered: Stream) : StreamRepository {
    val initialCalls = AtomicInteger()
    val fullRefreshCalls = AtomicInteger()
    val retryCalls = AtomicInteger()
    val unexpectedCalls = AtomicInteger()
    private val retryRelease = CompletableDeferred<Unit>()
    private val retryEntered = AtomicBoolean()
    val retryHeld: Boolean get() = retryEntered.get() && !retryRelease.isCompleted
    @Volatile private var latest: List<AddonStreams>? = null

    private fun groups(status: SourceProviderStatus): List<AddonStreams> {
        val complete = status != SourceProviderStatus.RUNNING
        val failed = status == SourceProviderStatus.TEMPORARY_FAILURE
        val recoveredRows = if (status == SourceProviderStatus.SUCCEEDED) listOf(recovered) else emptyList()
        return listOf(
            AddonStreams(current.addonName, null, listOf(current), searchDiagnostics = SourceSearchDiagnostics(
                providers = 1, completed = 1, sourceCount = 1, complete = true,
                providerOutcomes = listOf(SourceProviderOutcome("owned-ready-provider", SourceProviderStatus.SUCCEEDED)))),
            AddonStreams(recovered.addonName, null, recoveredRows, searchDiagnostics = SourceSearchDiagnostics(
                providers = 1, completed = if (complete) 1 else 0, failed = if (failed) 1 else 0,
                sourceCount = recoveredRows.size, complete = complete,
                counts = if (failed) mapOf(SourceSearchReason.REQUEST_FAILED to 1) else emptyMap(),
                providerOutcomes = listOf(SourceProviderOutcome("owned-retry-provider", status))))
        )
    }

    private fun requireRequest(type: String, videoId: String, season: Int?, episode: Int?) {
        if (type != "movie" || videoId != contentId || season != null || episode != null) unexpected()
    }
    override fun setLocalPluginSearchPaused(paused: Boolean) = Unit
    override fun getStreamsFromAllAddons(type: String, videoId: String, season: Int?, episode: Int?,
        forceRefresh: Boolean): Flow<NetworkResult<List<AddonStreams>>> = flow {
        requireRequest(type, videoId, season, episode)
        if (forceRefresh) fullRefreshCalls.incrementAndGet()
        check(initialCalls.incrementAndGet() == 1 && !forceRefresh) { "Unexpected owned full discovery." }
        val result = groups(SourceProviderStatus.TEMPORARY_FAILURE)
        latest = result
        emit(NetworkResult.Success(result))
    }
    override fun retryFailedProviders(type: String, videoId: String, season: Int?, episode: Int?) = flow {
        requireRequest(type, videoId, season, episode)
        check(initialCalls.get() == 1 && retryCalls.incrementAndGet() == 1)
        retryEntered.set(true)
        emit(NetworkResult.Success(groups(SourceProviderStatus.RUNNING)))
        retryRelease.await()
        val result = groups(SourceProviderStatus.SUCCEEDED)
        latest = result
        emit(NetworkResult.Success(result))
    }
    override suspend fun getCachedStreamsFromAllAddons(type: String, videoId: String,
        season: Int?, episode: Int?): List<AddonStreams>? {
        requireRequest(type, videoId, season, episode)
        return latest
    }
    override suspend fun getStreamsFromAddon(addon: Addon, type: String,
        videoId: String): NetworkResult<List<Stream>> = unexpected()
    fun releaseRetry() { retryRelease.complete(Unit) }
    private fun unexpected(): Nothing {
        unexpectedCalls.incrementAndGet()
        error("Unexpected owned source request; no live delegation exists.")
    }
}

/** Real running ExoPlayer and real controller events; reports only fixed labels and counts. */
internal object OwnedSourceRetryPlaybackChecks {
    private data class Observation(val elapsed: Long, val position: Long, val video: Int,
        val audio: Int, val images: Int) {
        fun json() = JSONObject().put("elapsedMs", elapsed).put("positionMs", position)
            .put("videoRenderedBuffers", video).put("audioRenderedBuffers", audio).put("surfaceImages", images)
    }

    fun run(target: PlayerRuntimeController, repository: OwnedSourceRetryRepository,
        profiles: ProfileManager, profile: Int, images: AtomicInteger, nativeCalls: AtomicInteger,
        sourceBOpens: AtomicInteger, phase: JSONObject) {
        phase.put("passed", false).put("scope", "real-playing-controller-selective-provider-retry").put("stage", "baseline-output")
        val player = onMain { requireNotNull(target.exoPlayer) }
        val item = onMain { requireNotNull(player.currentMediaItem) }
        val owner = onMain { requireNotNull(target.currentProgressWriteOwner()) }
        val origin = onMain { target.playbackOrigin }
        val store = requireNotNull(target.debridSettingsDataStore)
        val account = Triple(store.activeProfileId.value, store.activeProfileSelectionRevision, store.activeCredentialRevision)
        val nativeBefore = nativeCalls.get()
        val bOpensBefore = sourceBOpens.get()
        val interruptions = AtomicInteger()
        val transitions = AtomicInteger()
        val discontinuities = AtomicInteger()
        val newFirstFrames = AtomicInteger()
        val playerErrors = AtomicInteger()
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState != Player.STATE_READY) interruptions.incrementAndGet()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) interruptions.incrementAndGet() }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) interruptions.incrementAndGet()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { transitions.incrementAndGet() }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo, reason: Int) { discontinuities.incrementAndGet() }
            override fun onRenderedFirstFrame() { newFirstFrames.incrementAndGet() }
            override fun onPlayerError(error: PlaybackException) { playerErrors.incrementAndGet() }
        }
        fun invariant() {
            check(target.exoPlayer === player && !player.isReleased && player.isPlaying &&
                player.playWhenReady && player.playbackState == Player.STATE_READY && !target.userPausedManually)
            check(player.currentMediaItem == item && target.currentProgressWriteOwner() == owner && target.playbackOrigin === origin)
            check(target.getCurrentStreamUrl() == repository.current.getStreamUrl() && target.streamResolutionOwner == null)
            check(profiles.activeProfileId.value == profile && account == Triple(store.activeProfileId.value,
                store.activeProfileSelectionRevision, store.activeCredentialRevision))
            check(ConnectedServicePlaybackGrants.registry.permits(requireNotNull(repository.current.getStreamUrl())))
            check(target.uiState.value.error == null && !target.uiState.value.showLoadingOverlay)
            check(interruptions.get() == 0 && transitions.get() == 0 && discontinuities.get() == 0 &&
                newFirstFrames.get() == 0 && playerErrors.get() == 0)
            check(nativeCalls.get() == nativeBefore && sourceBOpens.get() == bOpensBefore)
            check(repository.fullRefreshCalls.get() == 0 && repository.unexpectedCalls.get() == 0)
        }
        fun retained() {
            val state = target.uiState.value
            check(state.showSourcesPanel && state.sourceSelectedAddonFilter == null && state.sourceStreamsError == null)
            check(state.sourceAllStreams.any { sameSource(it, repository.current) } &&
                state.sourceFilteredStreams.any { sameSource(it, repository.current) })
            check(state.sourceAllStreams.map { it.addonName to it.getStreamUrl() }.distinct().size == state.sourceAllStreams.size)
        }
        fun observe(): Observation = onMain {
            invariant(); retained()
            player.videoDecoderCounters?.ensureUpdated()
            player.audioDecoderCounters?.ensureUpdated()
            Observation(SystemClock.elapsedRealtime(), player.currentPosition,
                requireNotNull(player.videoDecoderCounters).renderedOutputBufferCount,
                requireNotNull(player.audioDecoderCounters).renderedOutputBufferCount, images.get())
        }
        fun window(durationMs: Long, pending: Boolean): Pair<Observation, Observation> {
            val start = observe()
            var end = start
            while (end.elapsed - start.elapsed < durationMs) {
                SystemClock.sleep(50L)
                end = observe()
                onMain {
                    check(target.uiState.value.sourceIsRetryingFailedProviders == pending)
                    check(repository.retryHeld == pending)
                    check(target.uiState.value.sourceAllStreams.size == (if (pending) 1 else 2))
                }
            }
            check(end.position - start.position >= durationMs / 2 && end.video > start.video &&
                end.audio > start.audio && end.images > start.images)
            return start to end
        }
        // Observe fresh decoded output from the existing seek before watching retry
        // callbacks; this is an output precondition, not a fixed settling delay.
        val baseline = onMain {
            invariant()
            player.videoDecoderCounters?.ensureUpdated()
            Triple(player.currentPosition, requireNotNull(player.videoDecoderCounters).renderedOutputBufferCount, images.get())
        }
        await {
            invariant()
            player.videoDecoderCounters?.ensureUpdated()
            player.currentPosition > baseline.first &&
                requireNotNull(player.videoDecoderCounters).renderedOutputBufferCount > baseline.second && images.get() > baseline.third
        }
        onMain { invariant(); player.addListener(listener) }
        try {
            phase.put("stage", "initial-source-menu")
            onMain { target.onEvent(PlayerEvent.OnShowSourcesPanel) }
            await {
                invariant()
                val state = target.uiState.value
                state.sourceSearchSettled && !state.isLoadingSourceStreams && state.sourceAllStreams.size == 1 &&
                    SourceSearchDiagnostics.combine(state.sourceSearchDiagnostics).retryableProviderCount() == 1
            }
            check(repository.initialCalls.get() == 1)
            phase.put("stage", "selective-retry-pending")
            onMain { retained(); target.onEvent(PlayerEvent.OnRetryFailedSourceProviders) }
            await { invariant(); repository.retryHeld && target.uiState.value.sourceIsRetryingFailedProviders }
            val held = window(1_500L, pending = true)
            phase.put("pendingStart", held.first.json()).put("pendingEnd", held.second.json())
                .put("heldRetryMs", held.second.elapsed - held.first.elapsed)
            repository.releaseRetry()
            phase.put("stage", "selective-retry-merged")
            await {
                invariant(); retained()
                val state = target.uiState.value
                state.sourceSearchSettled && !state.sourceIsRetryingFailedProviders && state.sourceAllStreams.size == 2 &&
                    SourceSearchDiagnostics.combine(state.sourceSearchDiagnostics).retryableProviderCount() == 0
            }
            val merged = window(1_000L, pending = false)
            check(repository.retryCalls.get() == 1 && repository.initialCalls.get() == 1)
            phase.put("mergedStart", merged.first.json()).put("mergedEnd", merged.second.json())
                .put("samePlayer", true).put("sameMediaItem", true).put("sameProgressOwner", true)
                .put("retainedOriginalRow", true).put("mergedRowCount", 2).put("stage", "verified").put("passed", true)
        } finally {
            repository.releaseRetry()
            onMain { player.removeListener(listener) }
            phase.put("initialDiscoveryCalls", repository.initialCalls.get()).put("selectiveRetryCalls", repository.retryCalls.get())
                .put("fullRefreshCalls", repository.fullRefreshCalls.get()).put("unexpectedRepositoryCalls", repository.unexpectedCalls.get())
                .put("additionalNativeResolveCalls", nativeCalls.get() - nativeBefore).put("additionalSourceBOpens", sourceBOpens.get() - bOpensBefore)
                .put("playbackInterruptions", interruptions.get()).put("mediaItemTransitions", transitions.get())
                .put("positionDiscontinuities", discontinuities.get()).put("newFirstFrameCallbacks", newFirstFrames.get())
                .put("playerErrors", playerErrors.get())
        }
    }

    private fun sameSource(a: Stream, b: Stream) = a.addonName == b.addonName && a.getStreamUrl() == b.getStreamUrl()
    private fun await(condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 15_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(20L)
        }
        error("Owned selective provider retry did not reach its bounded state.")
    }
    private fun <T> onMain(block: () -> T): T {
        val value = AtomicReference<Result<T>>()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { value.set(runCatching(block)) }
        return value.get().getOrThrow()
    }
}
