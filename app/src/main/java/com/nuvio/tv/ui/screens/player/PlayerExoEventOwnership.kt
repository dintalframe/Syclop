package com.nuvio.tv.ui.screens.player

import androidx.media3.exoplayer.ExoPlayer
import com.nuvio.tv.core.streams.ServicePlaybackOrigin

/** Shared dispatch boundary for the runtime listener's playback and recovery events. */
internal fun PlayerRuntimeController.shouldHandleExoPlayerEvent(player: ExoPlayer): Boolean =
    !isReleasingPlayer && _exoPlayer === player

/** An unchanged video URL can outlive the account that authorized it. */
internal fun PlayerRuntimeController.currentServiceOrigin() = debridSettingsDataStore?.let {
    ServicePlaybackOrigin(it.activeProfileId.value, it.activeProfileSelectionRevision, it.activeCredentialRevision)
}

internal fun PlayerRuntimeController.ownsServiceOrigin(origin: ServicePlaybackOrigin?): Boolean =
    origin == null || origin.accountRevision >= 0L && origin.profileId == profileId && origin == currentServiceOrigin()
