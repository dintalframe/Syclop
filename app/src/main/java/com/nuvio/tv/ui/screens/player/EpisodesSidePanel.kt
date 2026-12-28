@file:OptIn(
    androidx.tv.material3.ExperimentalTvMaterial3Api::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.tv.material3.Border
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.RetainSourceRowFocus
import com.nuvio.tv.ui.components.rememberSourceRowKeys
import com.nuvio.tv.ui.components.rememberSourceRowRequester
import com.nuvio.tv.ui.components.InitialSourceFocus
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.ui.theme.NuvioPrimitives
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.components.FocusScrollingText
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.SourceSearchRecoveryActions
import com.nuvio.tv.ui.screens.detail.EpisodeOptionsOverlay
import com.nuvio.tv.ui.screens.detail.adjacentEpisode
import com.nuvio.tv.ui.screens.detail.formatReleaseDate
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Visibility
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.transformations
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.localizeEpisodeTitle
import kotlinx.coroutines.delay
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.launch as coroutineLaunch
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.EpisodeSourcePolicy
import com.nuvio.tv.core.player.sourceRecoveryTargetIndex
import com.nuvio.tv.ui.components.SourceResolutionRecovery

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun EpisodesSidePanel(
    uiState: PlayerUiState,
    episodesFocusRequester: FocusRequester,
    streamsFocusRequester: FocusRequester,
    onClose: () -> Unit,
    onBackToEpisodes: () -> Unit,
    onReloadEpisodeStreams: () -> Unit,
    onSeasonSelected: (Int) -> Unit,
    onAddonFilterSelected: (String?) -> Unit,
    onEpisodeSelected: (Video) -> Unit,
    onStreamSelected: (Stream) -> Unit,
    onOpenSettings: () -> Unit = {},
    onReviewFilters: (() -> Unit)? = null,
    onRetryFailedProviders: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var closeButtonHasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(
        uiState.showEpisodeStreams
    ) {
        try {
            if (!uiState.showEpisodeStreams) {
                episodesFocusRequester.requestFocus()
            }
        } catch (_: Exception) {
            // Focus requester may not be ready yet
        }
    }

    // Right panel only (scrim is handled in PlayerScreen)
    Box(
        modifier = modifier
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
                        text = if (uiState.showEpisodeStreams) stringResource(R.string.episodes_panel_streams_title) else stringResource(R.string.episodes_panel_title),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineSmall,
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    DialogButton(
                        text = stringResource(R.string.episodes_panel_close),
                        modifier = Modifier.onFocusChanged { closeButtonHasFocus = it.isFocused },
                        onClick = onClose,
                        isPrimary = false
                    )
                }

                Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

                if (uiState.showEpisodeStreams) {
                    EpisodeStreamsView(
                        uiState = uiState,
                        closeButtonHasFocus = closeButtonHasFocus,
                        onBackToEpisodes = onBackToEpisodes,
                        onReload = onReloadEpisodeStreams,
                        onRetryFailedProviders = onRetryFailedProviders,
                        onAddonFilterSelected = onAddonFilterSelected,
                        onStreamSelected = onStreamSelected,
                        onOpenSettings = onOpenSettings,
                        onReviewFilters = onReviewFilters
                    )
                } else {
                    EpisodesListView(
                        uiState = uiState,
                        episodesFocusRequester = episodesFocusRequester,
                        onSeasonSelected = onSeasonSelected,
                        onEpisodeSelected = onEpisodeSelected
                    )
                }
            }
        }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodeStreamsView(
    uiState: PlayerUiState,
    closeButtonHasFocus: Boolean,
    onBackToEpisodes: () -> Unit,
    onReload: () -> Unit,
    onRetryFailedProviders: () -> Unit,
    onAddonFilterSelected: (String?) -> Unit,
    onStreamSelected: (Stream) -> Unit,
    onOpenSettings: () -> Unit,
    onReviewFilters: (() -> Unit)?
) {
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val streamListState = rememberLazyListState()
    var userMovedFromFirstResult by remember { mutableStateOf(false) }
    var firstResultFocusAssigned by remember { mutableStateOf(false) }
    var listHasFocus by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var focusJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val backButtonFocusRequester = remember { FocusRequester() }

    val orderedAddonNames = remember(uiState.episodeAvailableAddons, uiState.episodeSourceChips) {
        buildList {
            addAll(uiState.episodeAvailableAddons)
            uiState.episodeSourceChips.forEach { if (it.name !in this) add(it.name) }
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

    val streamKeys = rememberSourceRowKeys(uiState.episodeFilteredStreams)
    val firstStreamKey = streamKeys.firstOrNull()
    val latestStreamKeys = rememberUpdatedState(streamKeys)
    val streamFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var focusedStreamKey by remember { mutableStateOf<String?>(null) }
    var backButtonHasFocus by remember { mutableStateOf(false) }
    val headerHasFocus = backButtonHasFocus || closeButtonHasFocus
    var chipsHasFocus by remember { mutableStateOf(false) }
    var recoveryActionsHaveFocus by remember { mutableStateOf(false) }
    var searchActionsHaveFocus by remember { mutableStateOf(false) }
    var retryActionPending by remember { mutableStateOf(false) }
    var focusIntentRevision by remember { mutableStateOf(0) }
    val diagnostics = remember(uiState.episodeSearchDiagnostics) {
        com.nuvio.tv.domain.model.SourceSearchDiagnostics.combine(uiState.episodeSearchDiagnostics)
    }
    val retryFocusRequester = remember { FocusRequester() }
    val showPartialRetry = uiState.episodeFilteredStreams.isNotEmpty() && !uiState.isLoadingEpisodeStreams &&
        (uiState.episodeStreamsError != null || diagnostics.hasSearchFailure || uiState.episodeIsRetryingFailedProviders || uiState.episodeRetrySessionUnavailable)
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
    val waitingForProviders = uiState.episodeStreamsError == null && uiState.episodeSourceChips.any { chip ->
        chip.status == SourceChipStatus.LOADING &&
            (uiState.episodeSelectedAddonFilter == null || chip.name == uiState.episodeSelectedAddonFilter)
    }
    val terminalEmpty = !uiState.isLoadingEpisodeStreams && !waitingForProviders &&
        uiState.episodeFilteredStreams.isEmpty() && uiState.episodeResolutionFailure == null
    LaunchedEffect(terminalEmpty, userMovedFromFirstResult, headerHasFocus, chipsHasFocus) {
        if (!terminalEmpty || userMovedFromFirstResult || headerHasFocus || chipsHasFocus) return@LaunchedEffect
        repeat(12) {
            withFrameNanos { }
            if (userMovedFromFirstResult || headerHasFocus || chipsHasFocus) return@LaunchedEffect
            if (runCatching { retryFocusRequester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }

    RetainSourceRowFocus(
        keys = streamKeys,
        provider = uiState.episodeSelectedAddonFilter,
        focusedKey = focusedStreamKey,
        listHadFocus = listHasFocus,
        enabled = !headerHasFocus && !chipsHasFocus && !recoveryActionsHaveFocus && !searchActionsHaveFocus,
        list = streamListState,
        requesters = streamFocusRequesters
    )

    InitialSourceFocus(
        enabled = !uiState.isLoadingEpisodeStreams && uiState.episodeResolutionFailure == null &&
            !userMovedFromFirstResult && !firstResultFocusAssigned && !headerHasFocus && !chipsHasFocus,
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

    fun focusBelowBack(): Boolean {
        if (orderedAddonNames.isNotEmpty()) {
            val index = if (uiState.episodeSelectedAddonFilter == null) 1
                else (orderedAddonNames.indexOf(uiState.episodeSelectedAddonFilter) + 2).coerceAtLeast(1)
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

    LaunchedEffect(uiState.episodeSelectedAddonFilter) {
        streamListState.scrollToItem(0)
    }

    // --- Header ---
    Row(
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically
    ) {
        DialogButton(
            text = stringResource(R.string.episodes_panel_back),
            onClick = onBackToEpisodes,
            isPrimary = false,
            modifier = Modifier
                .focusRequester(backButtonFocusRequester)
                .onFocusChanged { backButtonHasFocus = it.isFocused }
                .onKeyEvent { event ->
                    if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                        event.key == androidx.compose.ui.input.key.Key.DirectionDown
                    ) {
                        focusBelowBack()
                    } else false
                }
        )

    }
    Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))
    val season = uiState.episodeStreamsSeason
    val episode = uiState.episodeStreamsEpisode
    val episodeCode = if (season != null && episode != null) {
        stringResource(R.string.season_episode_format, season, episode)
    } else null
    val episodeTitle = uiState.episodeStreamsTitle?.localizeEpisodeTitle(LocalContext.current)
    SourceContentContext(uiState.contentName ?: uiState.title,
        listOfNotNull(episodeCode, episodeTitle?.takeIf(String::isNotBlank)).joinToString(" · "))

    // --- Filter chips ---
    AnimatedVisibility(
        visible = uiState.episodeSourceChips.isNotEmpty() || uiState.episodeAvailableAddons.isNotEmpty(),
        enter = fadeIn(animationSpec = tween(200)),
        exit = fadeOut(animationSpec = tween(120))
    ) {
        Box(modifier = Modifier.onFocusChanged { chipsHasFocus = it.hasFocus }) {
            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
            SourceProvidersHeading(uiState.episodeSourceChips)
            AddonFilterChips(
                addons = uiState.episodeAvailableAddons,
                sourceChips = uiState.episodeSourceChips,
                selectedAddon = uiState.episodeSelectedAddonFilter,
                isStillFetching = uiState.isLoadingEpisodeStreams ||
                    uiState.episodeSourceChips.any { it.status == SourceChipStatus.LOADING },
                onRefresh = ::refreshSearch,
                onAddonSelected = { onAddonFilterSelectedGuarded(it) },
                externalFocusRequesters = chipFocusRequesters,
                externalOrderedNames = orderedAddonNames,
                onUpKey = {
                    try { backButtonFocusRequester.requestFocus() } catch (_: Exception) {}
                },
                debugTag = "EpisodeSidePanel"
            )
            }
        }
    }

    Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

    uiState.episodeResolutionFailure?.let { failure ->
        val target = remember(uiState.episodeFilteredStreams, uiState.episodeFailedStreamKey,
            uiState.contentType, uiState.episodeStreamsEpisode, uiState.episodeAttemptedSourceKeys) {
            sourceRecoveryTargetIndex(uiState.episodeFilteredStreams, uiState.episodeFailedStreamKey,
                EpisodeSourcePolicy.isEpisodeRequest(uiState.contentType, uiState.episodeStreamsEpisode),
                attemptedSourceIdentities = uiState.episodeAttemptedSourceKeys)
        }
        SourceResolutionRecovery(failure, uiState.episodeFailedStreamKey, target != null,
            onChooseAlternative = {
                val key = target?.let { streamKeys[it] } ?: return@SourceResolutionRecovery
                userMovedFromFirstResult = true
                firstResultFocusAssigned = true
                focusJob?.cancel()
                focusJob = scope.coroutineLaunch {
                    repeat(3) {
                        val index = latestStreamKeys.value.indexOf(key)
                        if (index < 0 || headerHasFocus || chipsHasFocus) return@coroutineLaunch
                        streamListState.scrollToItem(index)
                        withFrameNanos { }
                        if (headerHasFocus || chipsHasFocus) return@coroutineLaunch
                        if (runCatching { streamFocusRequesters[key]?.requestFocus() }.getOrNull() == true) return@coroutineLaunch
                    }
                }
            }, onReload = ::refreshSearch, onOpenSettings = onOpenSettings,
            modifier = Modifier.onFocusChanged { recoveryActionsHaveFocus = it.hasFocus })
    }

    if ((!uiState.isLoadingEpisodeStreams || uiState.episodeIsRetryingFailedProviders) &&
        (uiState.episodeResolutionFailure == null || diagnostics.hasSearchFailure) &&
                (showPartialRetry || terminalEmpty || uiState.episodeIsRetryingFailedProviders || retryActionPending)) {
        SourceSearchRecoveryActions(
            diagnostics = diagnostics,
            isRetrying = uiState.episodeIsRetryingFailedProviders,
            searchSettled = uiState.episodeSearchSettled,
            hasSources = uiState.episodeFilteredStreams.isNotEmpty(),
            retrySessionUnavailable = uiState.episodeRetrySessionUnavailable,
            interrupted = uiState.episodeStreamsError != null,
            primaryFocusRequester = retryFocusRequester,
            onRetryFailedProviders = ::retrySearch,
            onRefreshAll = ::refreshSearch,
            onOpenSettings = onOpenSettings,
            hiddenByPreferencesCount = if (terminalEmpty && uiState.episodeStreamsError == null) uiState.episodeHiddenByPreferencesCount else 0,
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
            modifier = Modifier.padding(bottom = NuvioTheme.spacing.sm).onPreviewKeyEvent { event ->
                if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN && event.key in listOf(
                    androidx.compose.ui.input.key.Key.DirectionUp, androidx.compose.ui.input.key.Key.DirectionDown,
                    androidx.compose.ui.input.key.Key.DirectionLeft, androidx.compose.ui.input.key.Key.DirectionRight)) focusIntentRevision++
                false
            }.onFocusChanged {
                searchActionsHaveFocus = it.hasFocus
                if (!it.hasFocus && !uiState.episodeIsRetryingFailedProviders) retryActionPending = false
                if (it.hasFocus) userMovedFromFirstResult = true
            }
        )
    }
    when {
        uiState.episodeIsRetryingFailedProviders && uiState.episodeFilteredStreams.isEmpty() -> Unit
        (uiState.isLoadingEpisodeStreams || waitingForProviders) && uiState.episodeFilteredStreams.isEmpty() -> {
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

        uiState.episodeStreamsError != null && uiState.episodeFilteredStreams.isEmpty() -> {
            Text(
                text = uiState.episodeStreamsError,
                style = MaterialTheme.typography.bodyLarge,
                color = NuvioTheme.colors.TextSecondary
            )
        }

        uiState.episodeFilteredStreams.isEmpty() -> {
            Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            Text(
                text = stringResource(R.string.episodes_panel_no_streams),
                style = MaterialTheme.typography.bodyLarge,
                color = NuvioTheme.colors.TextPrimary
            )
            Text(stringResource(R.string.stream_no_streams_hint), style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }

        else -> {
            val lastKeyRepeatDispatchRef = remember { java.util.concurrent.atomic.AtomicLong(0L) }

            LazyColumn(
                state = streamListState,
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                contentPadding = PaddingValues(top = NuvioTheme.spacing.xs),
                modifier = Modifier
                    .fillMaxHeight()
                    .onFocusChanged { listHasFocus = it.hasFocus }
                    .onKeyEvent { event ->
                        if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onKeyEvent false

                        if (event.nativeKeyEvent.repeatCount > 0) {
                            val now = android.os.SystemClock.uptimeMillis()
                            if (now - lastKeyRepeatDispatchRef.get() < 112L) return@onKeyEvent true
                            lastKeyRepeatDispatchRef.set(now)
                        }

                        if (event.key == androidx.compose.ui.input.key.Key.DirectionDown) {
                            userMovedFromFirstResult = true
                        }

                        if (orderedAddonNames.isEmpty()) return@onKeyEvent false
                        val allOptions = listOf<String?>(null) + orderedAddonNames
                        val currentIdx = allOptions.indexOf(uiState.episodeSelectedAddonFilter)
                        when (event.key) {
                            androidx.compose.ui.input.key.Key.DirectionLeft -> {
                                if (isRtl) {
                                    if (currentIdx < allOptions.lastIndex) {
                                        onAddonFilterSelectedGuarded(allOptions[currentIdx + 1])
                                        true
                                    } else { true }
                                } else {
                                    if (currentIdx > 0) {
                                        onAddonFilterSelectedGuarded(allOptions[currentIdx - 1])
                                        true
                                    } else {
                                        true
                                    }
                                }
                            }
                            androidx.compose.ui.input.key.Key.DirectionRight -> {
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
                                    } else { true }
                                }
                            }
                            else -> false
                        }
                    }
            ) {
                itemsIndexed(uiState.episodeFilteredStreams, key = { index, _ ->
                    streamKeys[index]
                }) { index, stream ->
                    StreamItem(
                        stream = stream,
                        focusRequester = rememberSourceRowRequester(streamKeys[index], streamFocusRequesters),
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
                            val idx = if (uiState.episodeSelectedAddonFilter == null) 1
                                      else orderedAddonNames.indexOf(uiState.episodeSelectedAddonFilter) + 2
                            if (showPartialRetry) runCatching { retryFocusRequester.requestFocus() }
                            else if (orderedAddonNames.isNotEmpty()) requestChipFocus(idx)
                            else runCatching { backButtonFocusRequester.requestFocus() }
                        }} else null
                    )
                }
            }
        }
    }

}

@Composable
private fun EpisodesListView(
    uiState: PlayerUiState,
    episodesFocusRequester: FocusRequester,
    onSeasonSelected: (Int) -> Unit,
    onEpisodeSelected: (Video) -> Unit
) {
    val seasonTabFocusRequester = remember { FocusRequester() }
    val episodesListState = rememberLazyListState()
    var seasonTabsFocused by remember { mutableStateOf(false) }
    var detailsEpisode by remember { mutableStateOf<Video?>(null) }
    val isEpisodeWatched: (Video) -> Boolean = { episode ->
        val episodeKey = episode.season?.let { s -> episode.episode?.let { e -> s to e } }
        episodeKey != null && (
            uiState.episodeWatchProgressMap[episodeKey]?.isCompleted() == true ||
                uiState.watchedEpisodeKeys.contains(episodeKey)
            )
    }
    val lastOpenedEpisodeIndex = remember(
        uiState.episodes,
        uiState.episodeStreamsForVideoId
    ) {
        val targetId = uiState.episodeStreamsForVideoId
        if (targetId.isNullOrBlank()) -1
        else uiState.episodes.indexOfFirst { it.id == targetId }
    }
    val currentEpisodeIndex = remember(uiState.episodes, uiState.currentSeason, uiState.currentEpisode) {
        uiState.episodes.indexOfFirst { episode ->
            episode.season == uiState.currentSeason && episode.episode == uiState.currentEpisode
        }
    }

    LaunchedEffect(uiState.showEpisodeStreams, uiState.episodes, currentEpisodeIndex) {
        if (uiState.showEpisodeStreams || uiState.episodes.isEmpty()) return@LaunchedEffect

        val targetIndex = when {
            lastOpenedEpisodeIndex >= 0 -> lastOpenedEpisodeIndex
            currentEpisodeIndex >= 0 -> currentEpisodeIndex
            else -> 0
        }
        runCatching {
            episodesListState.scrollToItem(targetIndex)
            // Focusing a tab loads its season and re-runs this effect, so pulling focus down here would drag the user off the tab row while browsing.
            if (seasonTabsFocused) return@runCatching
            delay(32)
            episodesFocusRequester.requestFocus()
        }
    }

    when {
        uiState.isLoadingEpisodes -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = NuvioTheme.spacing.xl),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator()
            }
        }

        uiState.episodesError != null -> {
            Text(
                text = uiState.episodesError,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.85f)
            )
        }

        uiState.episodes.isEmpty() -> {
            Text(
                text = stringResource(R.string.episodes_panel_no_episodes),
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.7f)
            )
        }

        else -> {
            val sortedSeasons = remember(uiState.episodesAvailableSeasons) {
                val regular = uiState.episodesAvailableSeasons.filter { it > 0 }.sorted()
                val specials = uiState.episodesAvailableSeasons.filter { it == 0 }
                regular + specials
            }

            Column(modifier = Modifier.fillMaxHeight()) {
                if (sortedSeasons.isNotEmpty()) {
                    // hasFocus covers the whole row, so this stays true while moving between tabs and clears only once focus leaves for the list.
                    Box(modifier = Modifier.onFocusChanged { seasonTabsFocused = it.hasFocus }) {
                        EpisodesSeasonTabs(
                            seasons = sortedSeasons,
                            selectedSeason = uiState.episodesSelectedSeason,
                            selectedTabFocusRequester = seasonTabFocusRequester,
                            onSeasonSelected = onSeasonSelected
                        )
                    }

                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))
                }

                LazyColumn(
                    state = episodesListState,
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                    contentPadding = PaddingValues(top = NuvioTheme.spacing.xs),
                    modifier = Modifier
                        .fillMaxHeight()
                        .focusProperties { up = seasonTabFocusRequester }
                ) {
                    itemsIndexed(uiState.episodes) { index, episode ->
                        val isCurrent = episode.season == uiState.currentSeason &&
                            episode.episode == uiState.currentEpisode
                        val requestInitialFocus = when {
                            lastOpenedEpisodeIndex >= 0 -> index == lastOpenedEpisodeIndex
                            currentEpisodeIndex >= 0 -> isCurrent
                            else -> index == 0
                        }
                        EpisodeItem(
                            episode = episode,
                            isCurrent = isCurrent,
                            isWatched = isEpisodeWatched(episode),
                            blurUnwatched = uiState.blurUnwatchedEpisodes,
                            focusRequester = episodesFocusRequester,
                            requestInitialFocus = requestInitialFocus,
                            availableSeasons = sortedSeasons,
                            currentSeason = uiState.episodesSelectedSeason,
                            onSeasonNavigate = onSeasonSelected,
                            onPreviousFromFirstSeason = {
                                runCatching { seasonTabFocusRequester.requestFocus() }.isSuccess
                            },
                            onClick = { onEpisodeSelected(episode) },
                            onLongClick = { detailsEpisode = episode }
                        )
                    }
                }
            }
        }
    }

    detailsEpisode?.let { episode ->
        EpisodeOptionsOverlay(
            episode = episode,
            isWatched = isEpisodeWatched(episode),
            blurUnwatchedEpisodes = uiState.blurUnwatchedEpisodes,
            style = uiState.episodeOptionsOverlayStyle,
            isPending = false,
            showWatchedActions = false,
            isCurrentlyPlaying = episode.season == uiState.currentSeason &&
                episode.episode == uiState.currentEpisode,
            onDismiss = { detailsEpisode = null },
            onNavigateEpisode = { step ->
                adjacentEpisode(uiState.episodes, episode, step)?.let { detailsEpisode = it }
            },
            onPlay = {
                detailsEpisode = null
                onEpisodeSelected(episode)
            },
            onToggleWatched = {}
        )
    }
}

// The panel clips descriptions to two lines, so it starts revealing the rest a little sooner than the default.
private const val EpisodeDescriptionScrollDelayMillis = 5000L

// Matches the debounce the details screen uses for the same focus-driven season switch.
private const val SeasonFocusSelectDelayMillis = 150L

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpisodesSeasonTabs(
    seasons: List<Int>,
    selectedSeason: Int?,
    selectedTabFocusRequester: FocusRequester,
    onSeasonSelected: (Int) -> Unit
) {
    val seasonTabsListState = rememberLazyListState()
    // Falls back to the first tab for an unknown season, so the focus requester always has a tab to attach to.
    val focusEntryIndex = remember(seasons, selectedSeason) {
        seasons.indexOf(selectedSeason).coerceAtLeast(0)
    }

    LaunchedEffect(selectedSeason, seasons) {
        val targetIndex = seasons.indexOf(selectedSeason)
        if (seasonTabsListState.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }) return@LaunchedEffect
        if (targetIndex >= 0) {
            runCatching { seasonTabsListState.animateScrollToItem(targetIndex) }
        }
    }

    // Debounced so holding the D-pad across the row does not load every season it passes through.
    var pendingSeason by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(pendingSeason) {
        val target = pendingSeason ?: return@LaunchedEffect
        delay(SeasonFocusSelectDelayMillis)
        onSeasonSelected(target)
        pendingSeason = null
    }

    LazyRow(
        state = seasonTabsListState,
        modifier = Modifier
            .fillMaxWidth()
            .focusRestorer(selectedTabFocusRequester),
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
        contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.xs, vertical = NuvioTheme.spacing.xs)
    ) {
        itemsIndexed(seasons, key = { _, season -> season }) { index, season ->
            val isSelected = selectedSeason == season
            var isFocused by remember { mutableStateOf(false) }

            Card(
                onClick = { onSeasonSelected(season) },
                modifier = Modifier
                    .then(if (index == focusEntryIndex) Modifier.focusRequester(selectedTabFocusRequester) else Modifier)
                    .onFocusChanged {
                        isFocused = it.isFocused
                        if (it.isFocused && season != selectedSeason) pendingSeason = season
                    },
                shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.spacing.xl)),
                colors = CardDefaults.colors(
                    containerColor = if (isSelected) NuvioPrimitives.neutral100 else NuvioTheme.colors.BackgroundCard,
                    focusedContainerColor = if (isSelected) Color.White else NuvioTheme.colors.Secondary
                ),
                border = CardDefaults.border(
                    border = Border(
                        border = BorderStroke(NuvioTheme.spacing.hairline, if (isSelected) Color.Transparent else NuvioTheme.colors.Border),
                        shape = RoundedCornerShape(NuvioTheme.spacing.xl)
                    ),
                    focusedBorder = Border(
                        border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                        shape = RoundedCornerShape(NuvioTheme.spacing.xl)
                    )
                ),
                scale = CardDefaults.scale(focusedScale = 1.0f)
            ) {
                Text(
                    text = if (season == 0) stringResource(R.string.episodes_specials) else stringResource(R.string.episodes_season, season),
                    style = MaterialTheme.typography.labelLarge,
                    color = when {
                        isSelected -> Color.Black
                        isFocused -> NuvioTheme.colors.OnSecondary
                        else -> NuvioTheme.extendedColors.textSecondary
                    },
                    modifier = Modifier.padding(vertical = 10.dp, horizontal = 20.dp)
                )
            }
        }
    }
}

@Composable
private fun EpisodeItem(
    episode: Video,
    isCurrent: Boolean,
    isWatched: Boolean = false,
    blurUnwatched: Boolean = false,
    focusRequester: FocusRequester,
    requestInitialFocus: Boolean,
    availableSeasons: List<Int> = emptyList(),
    currentSeason: Int? = null,
    onSeasonNavigate: (Int) -> Unit = {},
    onPreviousFromFirstSeason: () -> Boolean = { false },
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    val shouldBlur = blurUnwatched && !isWatched
    var isFocused by remember { mutableStateOf(false) }
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val context = LocalContext.current
    val resources = LocalResources.current
    val episodeTitle = episode.title.localizeEpisodeTitle(context).ifBlank { resources.getString(R.string.episodes_episode) }
    val formattedDate = remember(episode.released) {
        episode.released?.let { formatReleaseDate(it) }?.takeIf { it.isNotBlank() }
    }
    val episodeCode = remember(episode.season, episode.episode, resources.configuration.locales[0]) {
        val s = episode.season
        val e = episode.episode
        if (s != null && e != null) {
            resources.getString(R.string.season_episode_format, s, e)
        } else {
            null
        }
    }

    Card(
        onClick = onClick,
        onLongClick = onLongClick,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (requestInitialFocus) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                    // In RTL, DPAD_LEFT visually moves toward later items and
                    // DPAD_RIGHT toward earlier items (mirrors the season tabs row).
                    val isPreviousKey = if (isRtl) {
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    } else {
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    }
                    val isNextKey = if (isRtl) {
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    } else {
                        keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    }

                    if (isPreviousKey) {
                        // Navigate to previous season
                        if (currentSeason != null && availableSeasons.isNotEmpty()) {
                            val currentIndex = availableSeasons.indexOf(currentSeason)
                            if (currentIndex > 0) {
                                val previousSeason = availableSeasons[currentIndex - 1]
                                onSeasonNavigate(previousSeason)
                                return@onPreviewKeyEvent true
                            }
                            if (onPreviousFromFirstSeason()) return@onPreviewKeyEvent true
                        }
                    } else if (isNextKey) {
                        // Navigate to next season
                        if (currentSeason != null && availableSeasons.isNotEmpty()) {
                            val currentIndex = availableSeasons.indexOf(currentSeason)
                            if (currentIndex < availableSeasons.size - 1) {
                                val nextSeason = availableSeasons[currentIndex + 1]
                                onSeasonNavigate(nextSeason)
                                return@onPreviewKeyEvent true
                            }
                        }
                    }
                }
                false
            },
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.radii.xl)
            )
        ),
        scale = CardDefaults.scale(focusedScale = 1.01f),
        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.xl))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            // Thumbnail with episode badge
            Box(
                modifier = Modifier
                    .width(130.dp)
                    .height(90.dp)
                    .clip(RoundedCornerShape(NuvioTheme.radii.md))
                    .background(NuvioTheme.colors.SurfaceVariant)
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(episode.thumbnail)
                        .crossfade(true)
                        .apply {
                            if (shouldBlur) {
                                transformations(com.nuvio.tv.ui.util.BlurTransformation())
                            }
                        }
                        .build(),
                    contentDescription = episodeTitle,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )

                if (episodeCode != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(NuvioTheme.spacing.sm)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.75f))
                            .padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs)
                    ) {
                        Text(
                            text = episodeCode,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White
                        )
                    }
                }

                if (isCurrent) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(22.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(Color.Black.copy(alpha = 0.7f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Visibility,
                            contentDescription = stringResource(R.string.cd_current),
                            tint = NuvioTheme.colors.Primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                } else if (isWatched) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(22.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(Color.Black.copy(alpha = 0.7f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = NuvioTheme.colors.Primary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            // Episode info
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
            ) {
                Text(
                    text = episodeTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (formattedDate != null) {
                    Text(
                        text = formattedDate,
                        style = MaterialTheme.typography.bodySmall,
                        color = NuvioTheme.extendedColors.textTertiary
                    )
                }

                episode.overview?.takeIf { it.isNotBlank() }?.let {
                    FocusScrollingText(
                        text = it,
                        focused = isFocused,
                        style = MaterialTheme.typography.bodySmall.copy(
                            textDirection = it.contentTextDirection()
                        ),
                        maxLines = 2,
                        color = NuvioTheme.extendedColors.textSecondary,
                        startDelayMillis = EpisodeDescriptionScrollDelayMillis
                    )
                }
            }
        }
    }
}
