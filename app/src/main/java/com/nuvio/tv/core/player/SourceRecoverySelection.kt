package com.nuvio.tv.core.player

import com.nuvio.tv.core.debrid.EpisodeSourcePolicy
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.core.debrid.canonicalAvailabilityHash
import com.nuvio.tv.core.streams.ConnectedServicePlaybackGrants
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState

/** Focus only: callers supply their already projected, addon-filtered display rows. */
internal fun sourceRecoveryTargetIndex(
    streams: List<Stream>,
    failedSourceIdentity: String?,
    episodeRequest: Boolean = false,
    eligible: (Stream) -> Boolean = { true },
    attemptedSourceIdentities: Set<String> = emptySet(),
    hasPlaybackGrant: (String) -> Boolean = { ConnectedServicePlaybackGrants.registry.permits(it) }
): Int? {
    if (failedSourceIdentity == null || streams.isEmpty()) return null
    val identities = streams.map { it.automaticSourceIdentity() }
    val failedIndex = identities.indexOf(failedSourceIdentity)
    for (offset in 1..streams.size) {
        val index = if (failedIndex < 0) offset - 1 else (failedIndex + offset) % streams.size
        val stream = streams[index]
        if (identities[index] == failedSourceIdentity || identities[index] in attemptedSourceIdentities ||
            !eligible(stream) || stream.isExternal() ||
            (episodeRequest && EpisodeSourcePolicy.isReportedPack(stream))) continue
        val url = stream.getStreamUrl()
        val resolvable = when {
            stream.serverTarget != null -> true
            url != null -> hasPlaybackGrant(url) || stream.hasPinnedHosterContract()
            stream.debridCacheStatus?.state in setOf(StreamDebridCacheState.CHECKING,
                StreamDebridCacheState.NOT_CACHED, StreamDebridCacheState.UNKNOWN) -> false
            else -> canonicalAvailabilityHash(stream.getEffectiveInfoHash()) != null &&
                (stream.isTorrent() || stream.isDirectDebrid())
        }
        if (resolvable) return index
    }
    return null
}

internal fun Stream.hasPinnedHosterContract(): Boolean {
    val url = getStreamUrl() ?: return false
    val contract = clientResolve ?: return false
    val provider = DebridProviders.byId(contract.service)?.id
    if (provider !in setOf(DebridProviders.REAL_DEBRID_ID, DebridProviders.ALL_DEBRID_ID) ||
        !(contract.type.equals("hoster", true) || contract.type.equals("http", true))) return false
    return runCatching {
        val uri = java.net.URI(url)
        uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
    }.getOrDefault(false)
}
