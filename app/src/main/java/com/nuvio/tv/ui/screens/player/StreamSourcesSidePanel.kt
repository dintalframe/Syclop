@file:OptIn(
    androidx.tv.material3.ExperimentalTvMaterial3Api::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

package com.nuvio.tv.ui.screens.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch as coroutineLaunch
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.RetainSourceRowFocus
import com.nuvio.tv.ui.components.rememberSourceRowKeys
import com.nuvio.tv.ui.components.rememberSourceRowRequester
import com.nuvio.tv.ui.components.InitialSourceFocus
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.SourceSearchRecoveryActions
import com.nuvio.tv.ui.components.SourceResolutionRecovery
import com.nuvio.tv.core.debrid.EpisodeSourcePolicy
import com.nuvio.tv.core.player.sourceRecoveryTargetIndex
import com.nuvio.tv.ui.theme.NuvioTheme
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.ui.util.localizeEpisodeTitle
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun StreamSourcesSidePanel(
    uiState: PlayerUiState,
    streamsFocusRequester: FocusRequester,
    onClose: () -> Unit,
    onReload: () -> Unit,
    onAddonFilterSelected: (String?) -> Unit,
    onStreamSelected: (Stream) -> Unit,
    onRetryFailedProviders: () -> Unit = {},
    onExpandStreams: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onReviewFilters: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    resumePositionMs: Long? = null,
    positionContent: (@Composable () -> Unit)? = null
) {
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val streamListState = rememberLazyListState()
    var userMovedFromFirstResult by remember { mutableStateOf(false) }
    var firstResultFocusAssigned by remember { mutableStateOf(false) }
    var listHasFocus by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var focusJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val closeButtonFocusRequester = remember { FocusRequester() }

    val orderedAddonNames = remember(uiState.sourceAvailableAddons, uiState.sourceChips) {
        buildList {
            addAll(uiState.sourceAvailableAddons)
            uiState.sourceChips.forEach { if (it.name !in this) add(it.name) }
        }
    }
    val refreshFocusRequester = remember { FocusRequester() }
    val allFocusRequester = remember { FocusRequester() }
    val addonFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val chipFocusRequesters = remember(orderedAddonNames) {
        // Remove stale entries for addons that no longer exist
        addonFocusRequesters.keys.retainAll(orderedAddonNames.toSet())
        buildList {
            add(refreshFocusRequester)
            add(allFocusRequester)
            orderedAddonNames.forEach { addon ->
                add(addonFocusRequesters.getOrPut(addon) { FocusRequester() })
            }
        }
    }

    val streamKeys = rememberSourceRowKeys(uiState.sourceFilteredStreams)
    val firstStreamKey = streamKeys.firstOrNull()
    val latestStreamKeys = rememberUpdatedState(streamKeys)
    val streamFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var focusedStreamKey by remember { mutableStateOf<String?>(null) }
    var closeButtonHasFocus by remember { mutableStateOf(false) }
    var chipsHasFocus by remember { mutableStateOf(false) }
    var recoveryActionsHaveFocus by remember { mutableStateOf(false) }
    var searchActionsHaveFocus by remember { mutableStateOf(false) }
    var retryActionPending by remember { mutableStateOf(false) }
    var focusIntentRevision by remember { mutableStateOf(0) }
    val diagnostics = remember(uiState.sourceSearchDiagnostics) {
        com.nuvio.tv.domain.model.SourceSearchDiagnostics.combine(uiState.sourceSearchDiagnostics)
    }
    val retryFocusRequester = remember { FocusRequester() }
    val showPartialRetry = uiState.sourceFilteredStreams.isNotEmpty() && !uiState.isLoadingSourceStreams &&
        (uiState.sourceStreamsError != null || diagnostics.hasSearchFailure || uiState.sourceIsRetryingFailedProviders || uiState.sourceRetrySessionUnavailable)
    fun retrySearch() {
        focusJob?.cancel()
        userMovedFromFirstResult = true
        firstResultFocusAssigned = true
        retryActionPending = true
        onRetryFailedProviders()
    }
    fun refreshSearch() {
        focusJob?.cancel()
        userMovedFromFirstResult = false
        firstResultFocusAssigned = false
        onReload()
    }
    val waitingForProviders = uiState.sourceStreamsError == null && uiState.sourceChips.any { chip ->
        chip.status == SourceChipStatus.LOADING &&
            (uiState.sourceSelectedAddonFilter == null || chip.name == uiState.sourceSelectedAddonFilter)
    }
    val terminalEmpty = !uiState.isLoadingSourceStreams && uiState.sourceFilteredStreams.isEmpty() &&
        uiState.sourceResolutionFailure == null && (uiState.sourceStreamsError != null ||
        uiState.sourceChips.none { chip -> chip.status == SourceChipStatus.LOADING &&
            (uiState.sourceSelectedAddonFilter == null || chip.name == uiState.sourceSelectedAddonFilter) })
    LaunchedEffect(terminalEmpty, userMovedFromFirstResult, closeButtonHasFocus, chipsHasFocus) {
        if (!terminalEmpty || userMovedFromFirstResult || closeButtonHasFocus || chipsHasFocus) return@LaunchedEffect
        repeat(12) {
            withFrameNanos { }
            if (userMovedFromFirstResult || closeButtonHasFocus || chipsHasFocus) return@LaunchedEffect
            if (runCatching { retryFocusRequester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }

    RetainSourceRowFocus(
        keys = streamKeys,
        provider = uiState.sourceSelectedAddonFilter,
        focusedKey = focusedStreamKey,
        listHadFocus = listHasFocus,
        enabled = !closeButtonHasFocus && !chipsHasFocus && !recoveryActionsHaveFocus && !searchActionsHaveFocus,
        list = streamListState,
        requesters = streamFocusRequesters
    )

    InitialSourceFocus(
        enabled = !uiState.isLoadingSourceStreams && uiState.sourceResolutionFailure == null &&
            !userMovedFromFirstResult && !firstResultFocusAssigned && !closeButtonHasFocus && !chipsHasFocus,
        firstKey = firstStreamKey,
        list = streamListState,
        requesters = streamFocusRequesters,
        onAssigned = { firstResultFocusAssigned = true }
    )

    fun requestChipFocus(index: Int) {
        if (index !in chipFocusRequesters.indices) return
        userMovedFromFirstResult = true
        focusJob?.cancel()
        focusJob = scope.coroutineLaunch {
            withFrameNanos { }
            runCatching { chipFocusRequesters[index].requestFocus() }
        }
    }

    fun focusBelowHeader(): Boolean {
        if (orderedAddonNames.isNotEmpty()) {
            val index = if (uiState.sourceSelectedAddonFilter == null) 1
                else (orderedAddonNames.indexOf(uiState.sourceSelectedAddonFilter) + 2).coerceAtLeast(1)
            requestChipFocus(index)
            return true
        }
        val firstKey = streamKeys.firstOrNull()
        if (firstKey == null && !terminalEmpty) return false
        userMovedFromFirstResult = true
        focusJob?.cancel()
        focusJob = scope.coroutineLaunch {
            if (firstKey != null) streamListState.scrollToItem(0)
            withFrameNanos { }
            runCatching {
                if (firstKey != null) streamFocusRequesters[firstKey]?.requestFocus()
                else retryFocusRequester.requestFocus()
            }
        }
        return true
    }

    // Called when navigating tabs horizontally from within the stream list
    fun onAddonFilterSelectedGuarded(addon: String?) {
        userMovedFromFirstResult = true
        onAddonFilterSelected(addon)
        focusJob?.cancel()
        focusJob = scope.coroutineLaunch {
            withFrameNanos {}
            val targetRequester = if (addon == null) {
                chipFocusRequesters.getOrNull(1)
            } else {
                addonFocusRequesters[addon]
            }
            runCatching { targetRequester?.requestFocus() }
        }
    }

    // Reset scroll position to top when addon filter changes
    LaunchedEffect(uiState.sourceSelectedAddonFilter) {
        streamListState.scrollToItem(0)
    }

    Box(
        modifier = modifier
            .onPreviewKeyEvent { event ->
                if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN && event.key in listOf(
                    Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)) focusIntentRevision++
                false
            }
            .fillMaxHeight()
            .width(520.dp)
            .clip(RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp))
            .background(NuvioTheme.colors.BackgroundElevated)
            .border(1.dp, NuvioTheme.colors.BorderMuted, RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp))
    ) {
        Column(modifier = Modifier.padding(NuvioTheme.spacing.xl)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.sources_title),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                DialogButton(
                    text = stringResource(R.string.sources_close),
                    onClick = onClose,
                    isPrimary = false,
                    modifier = Modifier
                        .focusRequester(closeButtonFocusRequester)
                        .onFocusChanged {
                            closeButtonHasFocus = it.isFocused
                            if (it.isFocused) userMovedFromFirstResult = true
                        }
                        .onKeyEvent { event ->
                            if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                                event.key == Key.DirectionDown
                            ) {
                                focusBelowHeader()
                            } else false
                        }
                )
            }

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

            // Current content info
            val context = LocalContext.current
            val seasonEpisodeCode = if (uiState.currentSeason != null && uiState.currentEpisode != null) {
                stringResource(
                    R.string.season_episode_format,
                    uiState.currentSeason,
                    uiState.currentEpisode
                )
            } else {
                null
            }
            val localizedEpisodeTitle = uiState.currentEpisodeTitle
                ?.takeIf { it.isNotBlank() }
                ?.localizeEpisodeTitle(context)
            val contentInfoText = when {
                seasonEpisodeCode != null && localizedEpisodeTitle != null -> "$seasonEpisodeCode • $localizedEpisodeTitle"
                seasonEpisodeCode != null -> seasonEpisodeCode
                else -> uiState.title
            }
            SourceContentContext(
                uiState.contentName ?: uiState.title,
                contentInfoText.takeIf { seasonEpisodeCode != null }
            )
            if (positionContent != null) positionContent()
            else resumePositionMs?.takeIf { !uiState.isLive }?.let { PlayerSourcePosition(it) }

            AnimatedVisibility(
                visible = uiState.sourceChips.isNotEmpty() || uiState.sourceAvailableAddons.isNotEmpty(),
                enter = fadeIn(animationSpec = tween(200)),
                exit = fadeOut(animationSpec = tween(120))
            ) {
                Box(modifier = Modifier.onFocusChanged {
                    chipsHasFocus = it.hasFocus
                    if (it.hasFocus) userMovedFromFirstResult = true
                }) {
                    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
                    SourceProvidersHeading(uiState.sourceChips)
                    AddonFilterChips(
                        addons = uiState.sourceAvailableAddons,
                        sourceChips = uiState.sourceChips,
                        selectedAddon = uiState.sourceSelectedAddonFilter,
                        isStillFetching = uiState.isLoadingSourceStreams ||
                            uiState.sourceChips.any { it.status == SourceChipStatus.LOADING },
                        onRefresh = ::refreshSearch,
                        onAddonSelected = { onAddonFilterSelectedGuarded(it) },
                        externalFocusRequesters = chipFocusRequesters,
                        externalOrderedNames = orderedAddonNames,
                        onUpKey = {
                            try { closeButtonFocusRequester.requestFocus() } catch (_: Exception) {}
                        },
                        debugTag = "SourcesSidePanel"
                    )
                    }
                }
            }

            Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

            uiState.sourceResolutionFailure?.let { failure ->
                val target = remember(uiState.sourceFilteredStreams, uiState.sourceFailedStreamKey,
                    uiState.contentType, uiState.currentEpisode) {
                    sourceRecoveryTargetIndex(uiState.sourceFilteredStreams, uiState.sourceFailedStreamKey,
                        EpisodeSourcePolicy.isEpisodeRequest(uiState.contentType, uiState.currentEpisode))
                }
                SourceResolutionRecovery(failure, uiState.sourceFailedStreamKey, target != null,
                    onChooseAlternative = {
                        val key = target?.let { streamKeys[it] } ?: return@SourceResolutionRecovery
                        userMovedFromFirstResult = true
                        firstResultFocusAssigned = true
                        focusJob?.cancel()
                        focusJob = scope.coroutineLaunch {
                            repeat(3) {
                                val index = latestStreamKeys.value.indexOf(key)
                                if (index < 0 || closeButtonHasFocus || chipsHasFocus) return@coroutineLaunch
                                streamListState.scrollToItem(index)
                                withFrameNanos { }
                                if (closeButtonHasFocus || chipsHasFocus) return@coroutineLaunch
                                if (runCatching { streamFocusRequesters[key]?.requestFocus() }.getOrNull() == true) return@coroutineLaunch
                            }
                        }
                    }, onReload = ::refreshSearch, onOpenSettings = onOpenSettings,
                    modifier = Modifier.onFocusChanged { recoveryActionsHaveFocus = it.hasFocus })
            }

            if ((!uiState.isLoadingSourceStreams || uiState.sourceIsRetryingFailedProviders) &&
                (uiState.sourceResolutionFailure == null || diagnostics.hasSearchFailure) &&
                (showPartialRetry || terminalEmpty || uiState.sourceIsRetryingFailedProviders || retryActionPending)) {
                SourceSearchRecoveryActions(
                    diagnostics = diagnostics,
                    isRetrying = uiState.sourceIsRetryingFailedProviders,
                    searchSettled = uiState.sourceSearchSettled,
                    hasSources = uiState.sourceFilteredStreams.isNotEmpty(),
                    retrySessionUnavailable = uiState.sourceRetrySessionUnavailable,
                    interrupted = uiState.sourceStreamsError != null,
                    primaryFocusRequester = retryFocusRequester,
                    onRetryFailedProviders = ::retrySearch,
                    onRefreshAll = ::refreshSearch,
                    onOpenSettings = onOpenSettings,
                    hiddenByPreferencesCount = if (terminalEmpty && uiState.sourceStreamsError == null) uiState.sourceHiddenByPreferencesCount else 0,
                    onReviewFilters = onReviewFilters,
                    onRetryActionFinished = restore@{ restoreFocus ->
                        retryActionPending = searchActionsHaveFocus && !restoreFocus
                        if (!restoreFocus) return@restore
                        val key = focusedStreamKey?.takeIf { it in latestStreamKeys.value }
                            ?: latestStreamKeys.value.firstOrNull() ?: return@restore
                        val restoreIntent = focusIntentRevision
                        focusJob?.cancel()
                        focusJob = scope.coroutineLaunch {
                            repeat(12) {
                                val index = latestStreamKeys.value.indexOf(key)
                                if (index < 0 || focusIntentRevision != restoreIntent) return@coroutineLaunch
                                streamListState.scrollToItem(index)
                                withFrameNanos { }
                                if (focusIntentRevision != restoreIntent) return@coroutineLaunch
                                if (runCatching { streamFocusRequesters[key]?.requestFocus() }.getOrNull() == true) return@coroutineLaunch
                            }
                        }
                    },
                    modifier = Modifier.padding(bottom = NuvioTheme.spacing.sm).onFocusChanged {
                        searchActionsHaveFocus = it.hasFocus
                        if (!it.hasFocus && !uiState.sourceIsRetryingFailedProviders) retryActionPending = false
                        if (it.hasFocus) userMovedFromFirstResult = true
                    }
                )
            }
            when {
                uiState.sourceIsRetryingFailedProviders && uiState.sourceFilteredStreams.isEmpty() -> Unit
                (uiState.isLoadingSourceStreams || waitingForProviders) && uiState.sourceFilteredStreams.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = NuvioTheme.spacing.xl),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
                            LoadingIndicator()
                            Text(stringResource(R.string.stream_finding_source),
                                style = MaterialTheme.typography.bodyMedium, color = NuvioTheme.colors.TextSecondary)
                        }
                    }
                }

                uiState.sourceStreamsError != null && uiState.sourceFilteredStreams.isEmpty() -> {
                    Text(
                        text = uiState.sourceStreamsError,
                        style = MaterialTheme.typography.bodyLarge,
                        color = NuvioTheme.colors.TextSecondary
                    )
                }

                uiState.sourceFilteredStreams.isEmpty() -> {
                    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                    Text(
                        text = stringResource(R.string.sources_no_streams),
                        style = MaterialTheme.typography.bodyLarge,
                        color = NuvioTheme.colors.TextPrimary
                    )
                    Text(stringResource(R.string.stream_no_streams_hint), style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.colors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }

                else -> {
                    val currentStreamIndex = findCurrentStreamIndex(
                        streams = uiState.sourceFilteredStreams,
                        currentStreamInfoHash = uiState.currentStreamInfoHash,
                        currentStreamFileIdx = uiState.currentStreamFileIdx,
                        currentStreamAddonName = uiState.currentStreamAddonName,
                        currentStreamUrl = uiState.currentStreamUrl,
                        currentStreamName = uiState.currentStreamName
                    )

                    val lastKeyRepeatDispatchRef = remember { java.util.concurrent.atomic.AtomicLong(0L) }

                    val lastVisibleIndex = remember(streamListState) {
                        androidx.compose.runtime.derivedStateOf {
                            streamListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        }
                    }
                    LaunchedEffect(lastVisibleIndex.value, uiState.sourceFilteredStreams.size) {
                        if (lastVisibleIndex.value >= uiState.sourceFilteredStreams.size - 20) {
                            onExpandStreams()
                        }
                    }

                    LazyColumn(
                        state = streamListState,
                        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                        contentPadding = PaddingValues(
                            start = NuvioTheme.spacing.sm,
                            top = 14.dp,
                            end = NuvioTheme.spacing.sm,
                            bottom = NuvioTheme.spacing.sm
                        ),
                        modifier = Modifier
                            .fillMaxHeight()
                            .onFocusChanged { listHasFocus = it.hasFocus }
                            .onKeyEvent { event ->
                                if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onKeyEvent false

                                // Throttle rapid key repeats (long-press)
                                if (event.nativeKeyEvent.repeatCount > 0) {
                                    val now = android.os.SystemClock.uptimeMillis()
                                    if (now - lastKeyRepeatDispatchRef.get() < 112L) return@onKeyEvent true
                                    lastKeyRepeatDispatchRef.set(now)
                                }

                                if (event.key == Key.DirectionDown) {
                                    userMovedFromFirstResult = true
                                }

                                if (orderedAddonNames.isEmpty()) return@onKeyEvent false
                                val allOptions = listOf<String?>(null) + orderedAddonNames
                                val currentIdx = allOptions.indexOf(uiState.sourceSelectedAddonFilter)
                                when (event.key) {
                                    Key.DirectionLeft -> {
                                        if (isRtl) {
                                            if (currentIdx < allOptions.lastIndex) {
                                                onAddonFilterSelectedGuarded(allOptions[currentIdx + 1])
                                                true
                                            } else {
                                                // Boundary hit on rightmost tab in RTL
                                                true
                                            }
                                        } else {
                                            if (currentIdx > 0) {
                                                onAddonFilterSelectedGuarded(allOptions[currentIdx - 1])
                                                true
                                            } else {
                                                true
                                            }
                                        }
                                    }
                                    Key.DirectionRight -> {
                                        if (isRtl) {
                                            if (currentIdx > 0) {
                                                onAddonFilterSelectedGuarded(allOptions[currentIdx - 1])
                                                true
                                            } else {
                                                true
                                            }
                                        } else {
                                            if (currentIdx < allOptions.lastIndex) {
                                                onAddonFilterSelectedGuarded(allOptions[currentIdx + 1])
                                                true
                                            } else {
                                                // Boundary hit on rightmost tab in LTR: consume so focus doesn't escape overlay
                                                true
                                            }
                                        }
                                    }
                                    else -> false
                                }
                            }
                    ) {
                        itemsIndexed(uiState.sourceFilteredStreams, key = { index, _ ->
                            streamKeys[index]
                        }) { index, stream ->
                            StreamItem(
                                stream = stream,
                                focusRequester = rememberSourceRowRequester(streamKeys[index], streamFocusRequesters),
                                isCurrentStream = index == currentStreamIndex,
                                showFileSizeBadges = uiState.showFileSizeBadges,
                                showAddonLogo = uiState.showAddonLogo,
                                badgePlacement = uiState.streamBadgePlacement,
                                onClick = { onStreamSelected(stream) },
                                onFocusChanged = { focused ->
                                    if (focused) {
                                        focusedStreamKey = streamKeys[index]
                                    }
                                },
                                onUpKey = if (index == 0) {{
                                    val idx = if (uiState.sourceSelectedAddonFilter == null) 1
                                              else orderedAddonNames.indexOf(uiState.sourceSelectedAddonFilter) + 2
                                    if (showPartialRetry) runCatching { retryFocusRequester.requestFocus() }
                                    else if (orderedAddonNames.isNotEmpty()) requestChipFocus(idx)
                                    else runCatching { closeButtonFocusRequester.requestFocus() }
                                }} else null
                            )
                        }
                    }
                }
            }

        }
    }
}

private fun findCurrentStreamIndex(
    streams: List<Stream>,
    currentStreamInfoHash: String?,
    currentStreamFileIdx: Int?,
    currentStreamAddonName: String?,
    currentStreamUrl: String?,
    currentStreamName: String?
): Int {
    if (streams.isEmpty()) return -1

    // Strategy 1: match by infoHash + fileIdx + addonName (most precise for debrid streams)
    if (!currentStreamInfoHash.isNullOrBlank()) {
        val hashMatch = streams.indexOfFirst { stream ->
            val streamInfoHash = stream.infoHash ?: stream.clientResolve?.infoHash
            val streamFileIdx = stream.fileIdx ?: stream.clientResolve?.fileIdx
            streamInfoHash.equals(currentStreamInfoHash, ignoreCase = true) &&
                (currentStreamFileIdx == null || streamFileIdx == currentStreamFileIdx) &&
                (currentStreamAddonName == null || stream.addonName == currentStreamAddonName)
        }
        if (hashMatch >= 0) return hashMatch
    }

    // Strategy 2: match by addon + URL (works for non-debrid HTTP streams)
    if (!currentStreamUrl.isNullOrBlank() && !currentStreamAddonName.isNullOrBlank()) {
        val urlMatch = streams.indexOfFirst { stream ->
            stream.addonName == currentStreamAddonName &&
                stream.getStreamUrl() == currentStreamUrl
        }
        if (urlMatch >= 0) return urlMatch
    }

    // Fallback: match by URL only (without addon filter)
    if (!currentStreamUrl.isNullOrBlank()) {
        val urlMatch = streams.indexOfFirst { stream ->
            stream.getStreamUrl() == currentStreamUrl
        }
        if (urlMatch >= 0) return urlMatch
    }

    return -1
}
