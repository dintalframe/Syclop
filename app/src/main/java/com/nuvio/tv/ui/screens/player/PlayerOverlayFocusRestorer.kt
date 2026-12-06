package com.nuvio.tv.ui.screens.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.ui.focus.FocusRequester
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames

internal enum class PlayerControlTarget {
    PLAY_PAUSE, SOURCES, AUDIO, SUBTITLES, CHAPTERS, EPISODES, PARTY, MORE, SPEED
}

/** Owns control identities above AnimatedVisibility so a panel can return to its opener. */
@Stable
internal class PlayerControlsFocusState {
    private val requesters = PlayerControlTarget.entries.associateWith { FocusRequester() }
    private var pendingTarget: PlayerControlTarget? = null
    private var speedRequestedFromMore = false
    private var speedWasVisible = false

    fun requester(target: PlayerControlTarget): FocusRequester = requesters.getValue(target)

    fun recordOpener(target: PlayerControlTarget) {
        pendingTarget = target
        speedRequestedFromMore = target == PlayerControlTarget.SPEED
        speedWasVisible = false
    }

    internal fun observeSpeedVisibility(visible: Boolean): Boolean {
        if (visible && speedRequestedFromMore) speedWasVisible = true
        if (visible || !speedWasVisible) return false
        speedWasVisible = false
        speedRequestedFromMore = false
        return true
    }

    suspend fun restore() {
        val target = pendingTarget ?: PlayerControlTarget.PLAY_PAUSE
        pendingTarget = null
        val restored = requester(target).requestFocusAfterFrames(frames = 0)
        if (!restored && target != PlayerControlTarget.PLAY_PAUSE) {
            requester(PlayerControlTarget.PLAY_PAUSE).requestFocusAfterFrames(frames = 0)
        }
    }
}

@Composable
internal fun PlayerOverlayFocusRestorer(
    uiState: PlayerUiState,
    focusState: PlayerControlsFocusState,
    suppressRestore: Boolean = false,
    onReopenMore: () -> Unit
) {
    // ViewModel.uiState is asynchronous: confirm that Speed was actually visible before
    // reopening More. A rejected request (for example tunneling) must not open a layer.
    LaunchedEffect(uiState.showSpeedDialog) {
        if (focusState.observeSpeedVisibility(uiState.showSpeedDialog)) onReopenMore()
    }
    val controlsReady = !suppressRestore && uiState.error == null && uiState.showControls &&
        !uiState.showLoadingOverlay && !uiState.showPauseOverlay && !uiState.showStreamInfoOverlay &&
        !uiState.showEpisodesPanel && !uiState.showSourcesPanel && !uiState.showChaptersPanel &&
        !uiState.showPartyPanel && !uiState.showAudioOverlay && !uiState.showSubtitleOverlay &&
        !uiState.showSubtitleStylePanel && !uiState.showSubtitleDelayOverlay &&
        !uiState.showSubtitleTimingDialog && !uiState.showSpeedDialog &&
        uiState.postPlayMode !is PostPlayMode.StillWatching
    LaunchedEffect(controlsReady) {
        if (controlsReady) {
            // Request as soon as the actual control is attached. The shared helper only
            // retries missing nodes across frames, without a delayed default reset.
            focusState.restore()
        }
    }
}
