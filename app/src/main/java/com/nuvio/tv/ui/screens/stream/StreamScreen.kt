@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.stream

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import android.view.KeyEvent
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import coil3.request.ImageRequest
import coil3.request.crossfade
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.nuvio.tv.ui.components.SyclopBrandAnimation
import com.nuvio.tv.ui.components.SyclopBrandState
import com.nuvio.tv.core.party.PartySource
import com.nuvio.tv.core.party.matches
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.formatHeroRuntime
import com.nuvio.tv.ui.util.localizeEpisodeTitle
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.core.player.ExternalPlayerLauncher
import com.nuvio.tv.core.debrid.DirectDebridFailure
import com.nuvio.tv.core.player.automaticSourceIdentity
import com.nuvio.tv.core.player.sourceRecoveryTargetIndex
import com.nuvio.tv.ui.components.SourceResolutionRecovery
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.RetainSourceRowFocus
import com.nuvio.tv.ui.components.rememberSourceRowKeys
import com.nuvio.tv.ui.components.rememberSourceRowRequester
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.SourceSearchRecoveryActions
import com.nuvio.tv.ui.components.StreamBadgeChips
import com.nuvio.tv.ui.screens.player.LoadingOverlay
import com.nuvio.tv.ui.screens.player.AddonFilterChips
import com.nuvio.tv.ui.screens.player.SourceProvidersHeading
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.navigation.sourceSelectionRestoreTarget
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay as coroutineDelay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch as coroutineLaunch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource


@Composable
internal fun StreamLoadingOverlay(uiState: StreamScreenUiState, onCancel: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    val recovering = uiState.sourceRecoveryAttempt > 0
    BackHandler(enabled = recovering, onBack = onCancel)
    Box(Modifier.fillMaxSize()) {
        LoadingOverlay(visible = true, backdropUrl = uiState.backdrop ?: uiState.poster,
            logoUrl = uiState.logo, title = uiState.title, message = uiState.directAutoPlayMessage,
            progress = uiState.directAutoPlayProgress, modifier = Modifier.fillMaxSize())
        if (recovering) {
            Text(stringResource(R.string.source_recovery_attempt, uiState.sourceRecoveryAttempt,
                uiState.sourceRecoveryTotal), color = Color.White,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 40.dp))
            androidx.tv.material3.Button(onClick = onCancel,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 40.dp).focusRequester(cancelFocus)) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    }
    LaunchedEffect(recovering) {
        if (recovering) {
            withFrameNanos { }
            cancelFocus.requestFocus()
        }
    }
}

@Composable
internal fun StreamAutoPlayEffect(
    uiState: StreamScreenUiState,
    playerPreference: PlayerPreference?,
    onReady: suspend (PlayerPreference) -> Unit
) {
    // A cached target can predate the settings collector. Start on readiness, but never
    // restart an in-flight handoff just because the saved preference changes again.
    LaunchedEffect(uiState.autoPlayStream, uiState.autoPlayPlaybackInfo, playerPreference != null) {
        if (uiState.autoPlayStream == null && uiState.autoPlayPlaybackInfo == null) return@LaunchedEffect
        onReady(playerPreference ?: return@LaunchedEffect)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun StreamScreen(
    viewModel: StreamScreenViewModel = hiltViewModel(),
    startFromBeginning: Boolean = false,
    restoreSourceSelection: Boolean = false,
    onSourceSelectionRestoreHandled: () -> Unit = {},
    onBackPress: () -> Unit,
    onOpenSettings: () -> Unit,
    onReviewFilters: () -> Unit = onOpenSettings,
    onStreamSelected: (StreamPlaybackInfo) -> Unit,
    onAutoPlayResolved: (StreamPlaybackInfo) -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val watchProgress by viewModel.watchProgress.collectAsStateWithLifecycle()
    val resumeProgress = streamResumeProgress(watchProgress, startFromBeginning)
    val resumePositionMs = resumeProgress?.position?.takeIf { it > 0L }
    val resumePercent = resumeProgress?.progressPercentage?.takeIf { it > 0f }
    val resumeText = when {
        resumePositionMs != null -> stringResource(
            R.string.stream_resume_from_time,
            com.nuvio.tv.ui.screens.detail.formatPlaybackTime(resumePositionMs)
        )
        resumePercent != null -> stringResource(R.string.stream_resume_from_percent, (resumePercent * 100).toInt())
        else -> null
    }
    val sharedStream by viewModel.sharedStream.collectAsStateWithLifecycle()
    val partySource by viewModel.partySource.collectAsStateWithLifecycle()
    val playerPreference by viewModel.playerPreference.collectAsStateWithLifecycle(
        initialValue = null
    )
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    var focusedStreamIndex by rememberSaveable { mutableStateOf(0) }
    var selectedStreamKey by rememberSaveable { mutableStateOf<String?>(null) }
    var restoreFocusedStream by rememberSaveable { mutableStateOf(false) }
    var pendingRestoreOnResume by rememberSaveable { mutableStateOf(false) }
    var showPlayerChoiceDialog by remember { mutableStateOf(false) }
    var pendingPlaybackInfo by remember { mutableStateOf<StreamPlaybackInfo?>(null) }
    val streamBadgeSettings by viewModel.streamBadgeSettings.collectAsStateWithLifecycle(
        initialValue = StreamBadgeSettings()
    )
    val scope = rememberCoroutineScope()
    val streamHazeState = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) HazeState() else null
    }

    LaunchedEffect(restoreSourceSelection) {
        if (restoreSourceSelection) {
            pendingRestoreOnResume = false
            restoreFocusedStream = true
        }
    }

    suspend fun launchExternalPlayer(playbackInfo: StreamPlaybackInfo, automatic: Boolean = false): Boolean {
        val url = playbackInfo.url ?: return false
        return viewModel.launchExternalPlayer(
            playbackInfo = playbackInfo,
            url = url,
            startFromBeginning = startFromBeginning,
            autoLaunch = automatic,
            context = context
        )
    }

    fun openExternalInBrowser(playbackInfo: StreamPlaybackInfo): Boolean {
        if (!playbackInfo.isExternal) return false
        val url = playbackInfo.url?.takeIf { it.isNotBlank() } ?: return false
        scope.coroutineLaunch {
        if (!viewModel.authorizePlaybackUrl(url)) return@coroutineLaunch
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        runCatching {
            context.startActivity(browserIntent)
        }.onFailure {
            ExternalPlayerLauncher.launch(
                context = context,
                url = url,
                title = playbackInfo.title,
                headers = playbackInfo.headers,
                startFromBeginning = startFromBeginning
            )
        }
        }
        return true
    }

    fun launchInternalPlayer(playbackInfo: StreamPlaybackInfo) {
        viewModel.onInternalPlayerLaunching()
        onStreamSelected(playbackInfo)
    }

    suspend fun routePlayback(
        playbackInfo: StreamPlaybackInfo,
        directAutoPlay: Boolean = false,
        preference: PlayerPreference? = playerPreference
    ) {
        if (openExternalInBrowser(playbackInfo)) return
        if (playbackInfo.isTorrent) {
            // Both cached and newly resolved torrents must pass the same playback policy.
            viewModel.authorizePlaybackUrl("")
            return
        }
        val player = if (playbackInfo.isServerStream) PlayerPreference.INTERNAL
            else preference ?: viewModel.playerPreference.first()
        when (player) {
            PlayerPreference.INTERNAL -> {
                if (directAutoPlay) {
                    viewModel.onInternalPlayerLaunching()
                    onAutoPlayResolved(playbackInfo)
                } else {
                    launchInternalPlayer(playbackInfo)
                }
            }
            PlayerPreference.EXTERNAL -> {
                val launched = launchExternalPlayer(playbackInfo, automatic = directAutoPlay)
                if (!launched) pendingRestoreOnResume = false
                if (launched && directAutoPlay) {
                    // Only pop after an accepted intent has had time to appear above the picker.
                    coroutineDelay(1_000)
                    onBackPress()
                }
            }
            PlayerPreference.ASK_EVERY_TIME -> {
                pendingPlaybackInfo = playbackInfo
                showPlayerChoiceDialog = true
            }
        }
    }

    BackHandler {
        if (!viewModel.cancelSourceRecovery()) onBackPress()
    }

    StreamAutoPlayEffect(uiState, playerPreference) { preference ->
        if (viewModel.isAutoNextContinuationAborted()) {
            viewModel.consumeAbortedAutoNextContinuation()
        } else {
            val cached = uiState.autoPlayPlaybackInfo
            val info = cached ?: uiState.autoPlayStream?.let { viewModel.resolveAutomaticStreamForPlayback(it) }
            if (info != null && (info.url != null || info.isTorrent)) {
                val direct = cached != null || uiState.isDirectAutoPlayFlow
                if (!direct) pendingRestoreOnResume = true
                routePlayback(info, direct, preference)
            }
        }
        viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
    }

    LaunchedEffect(uiState.playbackErrorMessage, uiState.sourceResolutionFailure) {
        if (uiState.sourceResolutionFailure != null) return@LaunchedEffect
        val message = uiState.playbackErrorMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        viewModel.onPlaybackErrorShown()
    }

    // Once streams are resolved, release the MainActivity auto-next loader so it doesn't
    // mask this screen (whether it auto-launches a player or shows the manual list).
    LaunchedEffect(uiState.isLoading, uiState.isDirectAutoPlayFlow, playerPreference) {
        if (!uiState.isLoading && (!uiState.isDirectAutoPlayFlow || playerPreference != null)) {
            viewModel.dismissExternalAutoNextOverlay(
                forceRelease = !uiState.isDirectAutoPlayFlow || playerPreference != PlayerPreference.EXTERNAL
            )
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // Always dismiss overlay and stop tracking on resume
                // covers both ActivityResult path and fire-and-forget path.
                viewModel.stopExternalPlayerTracking()
                viewModel.onEvent(StreamScreenEvent.OnResume)
                if (pendingRestoreOnResume) {
                    restoreFocusedStream = true
                    pendingRestoreOnResume = false
                }
            } else if (event == Lifecycle.Event.ON_STOP) {
                // Backgrounded by the external player: playback behind it is healthy,
                // so the stuck-loader timeout must not treat it as stuck.
                viewModel.onHostStopped()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val showOverlay = uiState.showDirectAutoPlayOverlay || uiState.externalPlayerOverlayVisible

    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        // Full screen backdrop
        StreamBackdrop(
            backdrop = uiState.backdrop ?: uiState.poster,
            isLoading = uiState.isLoading,
            modifier = if (streamHazeState != null && uiState.autoPlayDecided && !showOverlay) {
                Modifier.hazeSource(state = streamHazeState)
            } else {
                Modifier
            }
        )

        if (!uiState.autoPlayDecided) {
            // Don't render overlay or stream list until ViewModel decides
            // whether direct autoplay is active — prevents single-frame flash.
        } else if (showOverlay) {
            StreamLoadingOverlay(uiState, onCancel = { viewModel.cancelSourceRecovery() })
        } else {
            // Content overlay
            Row(
                modifier = Modifier.fillMaxSize()
            ) {
                // Left side - Title/Logo (centered vertically)
                LeftContentSection(
                    title = uiState.title,
                    logo = uiState.logo,
                    isEpisode = uiState.isEpisode,
                    season = uiState.season,
                    episode = uiState.episode,
                    episodeName = uiState.episodeName,
                    runtime = uiState.runtime,
                    genres = uiState.genres,
                    year = uiState.year,
                    resumeText = resumeText,
                    modifier = Modifier
                        .weight(0.34f)
                        .fillMaxHeight()
                )

                val (searchDiagnostics, hiddenCount) = remember(uiState.addonStreams, uiState.selectedAddonFilter) {
                    val selected = uiState.selectedAddonFilter
                    val groups = if (selected == null) uiState.addonStreams
                        else uiState.addonStreams.filter { it.addonName == selected }
                    groups.mapNotNull { it.searchDiagnostics } to groups.sumOf { it.hiddenByPreferencesCount }
                }
                RightStreamSection(
                    isLoading = uiState.isLoading,
                    error = uiState.error,
                    sourceResolutionFailure = uiState.sourceResolutionFailure,
                    failedSourceIdentity = uiState.sourceFailedStreamKey,
                    attemptedSourceIdentities = uiState.sourceAttemptedStreamKeys,
                    recoveryEpisodeRequest = uiState.isEpisode,
                    recoveryEligible = viewModel::isNativeSourceDisplayEligible,
                    onChooseAnotherSource = viewModel::dismissSourceResolutionFailure,
                    onOpenSettings = onOpenSettings,
                    onReviewFilters = {
                        viewModel.onReviewFilters()
                        onReviewFilters()
                    },
                    searchDiagnostics = searchDiagnostics,
                    retryDiagnostics = uiState.addonStreams.mapNotNull { it.searchDiagnostics },
                    isRetryingFailedProviders = uiState.isRetryingFailedProviders,
                    searchSettled = uiState.searchSettled,
                    retrySessionUnavailable = uiState.retrySessionUnavailable,
                    hiddenByPreferencesCount = hiddenCount,
                    streams = uiState.filteredStreams,
                    availableAddons = uiState.availableAddons,
                    sourceChips = uiState.sourceChips,
                    selectedAddonFilter = uiState.selectedAddonFilter,
                    showFileSizeBadges = streamBadgeSettings.showFileSizeBadges,
                    showAddonLogo = streamBadgeSettings.showAddonLogo,
                    badgePlacement = streamBadgeSettings.badgePlacement,
                    hasBadgeRules = streamBadgeSettings.rules.hasImport,
                    onAddonFilterSelected = { viewModel.onEvent(StreamScreenEvent.OnAddonFilterSelected(it)) },
                    onRefresh = { viewModel.onEvent(StreamScreenEvent.OnRefresh) },
                    sharedStream = sharedStream?.takeIf { viewModel.isNativeSourceDisplayEligible(it.stream) },
                    partySource = partySource,
                    onSharedStreamSelected = { stream ->
                        scope.coroutineLaunch {
                            val playbackInfo = viewModel.resolveStreamForPlayback(stream, saveLastLink = false)
                            if (playbackInfo != null) {
                                pendingRestoreOnResume = true
                                routePlayback(playbackInfo)
                                viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                            }
                        }
                    },
                    onStreamSelected = { stream, key, index ->
                        focusedStreamIndex = index
                        selectedStreamKey = key
                        scope.coroutineLaunch {
                            val playbackInfo = viewModel.resolveAutomaticStreamForPlayback(stream)
                            if (playbackInfo != null) {
                                pendingRestoreOnResume = true
                                routePlayback(playbackInfo)
                                viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                            }
                        }
                    },
                    focusedStreamIndex = focusedStreamIndex,
                    selectedStreamKey = selectedStreamKey,
                    shouldRestoreFocusedStream = restoreFocusedStream,
                    onRestoreFocusedStreamHandled = {
                        restoreFocusedStream = false
                        if (restoreSourceSelection) {
                            onSourceSelectionRestoreHandled()
                        }
                    },
                    onRetry = { viewModel.onEvent(StreamScreenEvent.OnRetry) },
                    onExpandStreams = { viewModel.expandFilteredStreamsIfNeeded() },
                    hazeState = streamHazeState,
                    modifier = Modifier
                        .weight(0.66f)
                        .fillMaxHeight()
                )
            }
        }

        // Player choice dialog for "Ask every time" preference
        if (showPlayerChoiceDialog && pendingPlaybackInfo != null) {
            PlayerChoiceDialog(
                onInternalSelected = {
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo?.let { launchInternalPlayer(it) }
                    pendingPlaybackInfo = null
                },
                onExternalSelected = {
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo?.let { info ->
                        scope.coroutineLaunch {
                            if (!launchExternalPlayer(info)) pendingRestoreOnResume = false
                        }
                    }
                    pendingPlaybackInfo = null
                },
                onDismiss = {
                    showPlayerChoiceDialog = false
                    pendingPlaybackInfo = null
                }
            )
        }

    }
}

@Composable
internal fun StreamBackdrop(
    backdrop: String?,
    isLoading: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val backgroundColor = NuvioTheme.colors.Background
    val backdropModel = remember(context, backdrop) {
        backdrop?.let { image ->
            ImageRequest.Builder(context)
                .data(image)
                .crossfade(false)
                .build()
        }
    }
    val imageAlpha by animateFloatAsState(
        targetValue = if (isLoading) 0.7f else 0.5f,
        animationSpec = tween(500),
        label = "backdrop_image_alpha"
    )

    Box(modifier = modifier
        .fillMaxSize()
        .background(backgroundColor)
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    ) {
        // Backdrop image
        if (backdropModel != null) {
            AsyncImage(
                model = backdropModel,
                contentDescription = null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlpha },
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopEnd
            )
        }

        StreamGradientLayer(
            bgColor = backgroundColor,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun StreamGradientLayer(
    bgColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .drawWithCache {
                val combinedGradient = Brush.horizontalGradient(
                    colorStops = arrayOf(
                        0.0f to bgColor,
                        0.15f to bgColor.copy(alpha = 0.85f),
                        0.30f to bgColor.copy(alpha = 0.40f),
                        0.50f to bgColor.copy(alpha = 0.15f),
                        0.70f to bgColor.copy(alpha = 0.40f),
                        0.85f to bgColor.copy(alpha = 0.85f),
                        1.0f to bgColor
                    ),
                    startX = 0f,
                    endX = size.width
                )
                onDrawBehind {
                    drawRect(brush = combinedGradient)
                }
            }
    )
}

@Composable
internal fun LeftContentSection(
    title: String,
    logo: String?,
    isEpisode: Boolean,
    season: Int?,
    episode: Int?,
    episodeName: String?,
    runtime: Int?,
    genres: String?,
    year: String?,
    resumeText: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var logoLoadFailed by remember(logo) { mutableStateOf(false) }
    var logoLoaded by remember(logo) { mutableStateOf(false) }
    val logoModel = remember(context, logo) {
        logo?.let { image ->
            ImageRequest.Builder(context)
                .data(image)
                .crossfade(false)
                .build()
        }
    }
    val timing = remember(isEpisode, year, runtime) {
        val duration = runtime?.takeIf { it > 0 }?.let { formatHeroRuntime(it.toString()) }
        listOfNotNull(year?.takeIf { !isEpisode && it.isNotBlank() }, duration).joinToString(" · ")
    }
    Box(
        modifier = modifier.padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xl),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start,
            modifier = Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(NuvioTheme.colors.BackgroundElevated.copy(alpha = 0.94f))
                .border(1.dp, NuvioTheme.colors.BorderMuted, RoundedCornerShape(18.dp))
                .padding(NuvioTheme.spacing.xl)
        ) {
            Text(stringResource(R.string.source_picker_context),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = NuvioTheme.colors.Secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(NuvioTheme.spacing.lg))
            if (logoModel != null && !logoLoadFailed) {
                Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.CenterStart) {
                AsyncImage(
                    model = logoModel,
                    contentDescription = title.takeIf { logoLoaded },
                    onError = { logoLoadFailed = true },
                    onSuccess = { logoLoaded = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp),
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart
                )
                if (!logoLoaded) Text(title,
                    style = MaterialTheme.typography.headlineMedium.copy(textDirection = title.contentTextDirection()),
                    color = NuvioTheme.colors.TextPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium.copy(textDirection = title.contentTextDirection()),
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start
                )
            }

            // Show episode info or movie info
            if (isEpisode && season != null && episode != null) {
                // Episode info
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                Text(
                    text = stringResource(R.string.stream_episode_label, season, episode),
                    style = MaterialTheme.typography.titleLarge,
                    color = NuvioTheme.extendedColors.textSecondary,
                    textAlign = TextAlign.Start
                )
                if (episodeName != null) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    Text(
                        text = episodeName.localizeEpisodeTitle(LocalContext.current),
                        style = MaterialTheme.typography.bodyLarge,
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Start
                    )
                }
            } else if (!genres.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                Text(
                    text = genres,
                    style = MaterialTheme.typography.bodyLarge,
                    color = NuvioTheme.extendedColors.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Start
                )
            }
            if (timing.isNotEmpty()) {
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                Text(
                    text = timing,
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.extendedColors.textSecondary,
                    textAlign = TextAlign.Start
                )
            }
            if (resumeText != null) {
                Spacer(Modifier.height(NuvioTheme.spacing.lg))
                Text(
                    text = resumeText,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = NuvioTheme.colors.Secondary
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun RightStreamSection(
    isLoading: Boolean,
    error: String?,
    searchDiagnostics: List<com.nuvio.tv.domain.model.SourceSearchDiagnostics>,
    streams: List<Stream>,
    availableAddons: List<String>,
    sourceChips: List<SourceChipItem>,
    selectedAddonFilter: String?,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    hasBadgeRules: Boolean = false,
    onAddonFilterSelected: (String?) -> Unit,
    onRefresh: () -> Unit,
    sharedStream: SharedStream?,
    partySource: PartySource?,
    onSharedStreamSelected: (Stream) -> Unit,
    onStreamSelected: (stream: Stream, key: String, index: Int) -> Unit,
    focusedStreamIndex: Int,
    selectedStreamKey: String? = null,
    shouldRestoreFocusedStream: Boolean,
    onRestoreFocusedStreamHandled: () -> Unit,
    onRetry: () -> Unit,
    onExpandStreams: () -> Unit = {},
    hazeState: HazeState?,
    hiddenByPreferencesCount: Int = 0,
    retryDiagnostics: List<com.nuvio.tv.domain.model.SourceSearchDiagnostics> = searchDiagnostics,
    isRetryingFailedProviders: Boolean = false,
    searchSettled: Boolean = true,
    retrySessionUnavailable: Boolean = false,
    sourceResolutionFailure: DirectDebridFailure? = null,
    failedSourceIdentity: String? = null,
    attemptedSourceIdentities: Set<String> = emptySet(),
    recoveryEpisodeRequest: Boolean = false,
    recoveryEligible: (Stream) -> Boolean = { true },
    onChooseAnotherSource: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onReviewFilters: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    var enter by remember { mutableStateOf(false) }
    var firstStreamFocusRequestId by remember { mutableStateOf(0) }
    var requestedRecoveryStreamKey by remember { mutableStateOf<String?>(null) }
    var browsedStreamKey by remember { mutableStateOf<String?>(null) }
    val retryRestoreKeys = rememberSourceRowKeys(streams)
    var retryActionPending by remember { mutableStateOf(false) }
    var searchActionsHaveFocus by remember { mutableStateOf(false) }
    var userMovedFromFirstResult by remember { mutableStateOf(shouldRestoreFocusedStream) }
    var firstResultFocusAssigned by remember { mutableStateOf(shouldRestoreFocusedStream) }
    val scope = rememberCoroutineScope()
    var focusJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var showSearchDetails by rememberSaveable { mutableStateOf(false) }
    val displayAddons = remember(availableAddons) { availableAddons.filter {
        com.nuvio.tv.core.debrid.NativeDebridSourceCards.visibleAddonName(it) } }
    val displaySourceChips = remember(sourceChips) { sourceChips.filter {
        com.nuvio.tv.core.debrid.NativeDebridSourceCards.visibleAddonName(it.name) } }
    val orderedAddonNames = remember(displayAddons, displaySourceChips) {
        buildList {
            addAll(displayAddons)
            displaySourceChips.forEach { if (it.name !in this) add(it.name) }
        }
    }
    val hasVisibleSource = sharedStream != null || streams.isNotEmpty()
    val searchDiagnosticSummary = remember(searchDiagnostics) {
        com.nuvio.tv.domain.model.SourceSearchDiagnostics.combine(searchDiagnostics)
    }
    val isWaitingForSources = error == null && streams.isEmpty() && (searchDiagnostics.any { !it.complete } ||
        sourceChips.any { chip ->
            chip.status == SourceChipStatus.LOADING && (selectedAddonFilter == null || chip.name == selectedAddonFilter)
        })
    val searchReasons = searchDiagnosticSummary.counts
    val sourceListError = when {
        hasVisibleSource -> null
        error != null -> error
        hiddenByPreferencesCount > 0 || !searchDiagnosticSummary.complete ||
            sourceResolutionFailure != null -> null
        searchReasons.getOrDefault(SourceSearchReason.MISSING_MAPPING, 0) > 0 ->
            stringResource(R.string.source_anime_mapping_missing)
        searchReasons.getOrDefault(SourceSearchReason.ANIME_METADATA_FAILED, 0) > 0 ->
            stringResource(R.string.source_anime_catalog_failed)
        searchReasons.getOrDefault(SourceSearchReason.REQUEST_BUDGET, 0) > 0 ->
            stringResource(R.string.source_search_request_limit)
        searchDiagnosticSummary.hasProviderSearchIssue -> stringResource(R.string.source_search_providers_incomplete)
        else -> null
    }
    val refreshFocusRequester = remember { FocusRequester() }
    val searchDetailsFocusRequester = remember { FocusRequester() }
    val retryDiagnosticSummary = remember(retryDiagnostics) {
        com.nuvio.tv.domain.model.SourceSearchDiagnostics.combine(retryDiagnostics)
    }
    val showPartialRetry = hasVisibleSource && !isLoading && sourceResolutionFailure == null &&
        (error != null || retryDiagnosticSummary.hasSearchFailure || isRetryingFailedProviders || retrySessionUnavailable)
    val reviewFiltersFocusRequester = remember { FocusRequester() }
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

    LaunchedEffect(Unit) {
        enter = true
    }
    LaunchedEffect(shouldRestoreFocusedStream) {
        if (shouldRestoreFocusedStream) {
            userMovedFromFirstResult = true
        }
    }
    val showFilterRecovery = !isLoading && !isWaitingForSources && sourceListError == null &&
        sourceResolutionFailure == null && sharedStream == null && streams.isEmpty() && hiddenByPreferencesCount > 0
    val showTerminalRecovery = !isLoading && !isWaitingForSources &&
        sourceResolutionFailure == null && sharedStream == null && streams.isEmpty()
    LaunchedEffect(showTerminalRecovery, showFilterRecovery, sourceListError, userMovedFromFirstResult, shouldRestoreFocusedStream) {
        if (showTerminalRecovery && (!userMovedFromFirstResult || shouldRestoreFocusedStream)) {
            repeat(12) {
                withFrameNanos { }
                if (runCatching { reviewFiltersFocusRequester.requestFocus() }.getOrDefault(false)) {
                    if (shouldRestoreFocusedStream) onRestoreFocusedStreamHandled()
                    return@LaunchedEffect
                }
            }
        }
    }
    LaunchedEffect(hasVisibleSource, userMovedFromFirstResult, firstResultFocusAssigned, sourceResolutionFailure) {
        if (sourceResolutionFailure == null && hasVisibleSource && !userMovedFromFirstResult && !firstResultFocusAssigned) {
            firstResultFocusAssigned = true
            firstStreamFocusRequestId += 1
        }
    }
    // Later discoveries/metadata can re-rank rows. StreamsList restores the focused stable
    // source key; never follow a newly ranked first item while the user is choosing a source.
    fun requestChipFocus(index: Int) {
        if (index !in chipFocusRequesters.indices) return
        userMovedFromFirstResult = true
        focusJob?.cancel()
        focusJob = scope.coroutineLaunch {
            withFrameNanos { }
            runCatching {
                if (showPartialRetry) reviewFiltersFocusRequester.requestFocus()
                else if (orderedAddonNames.isEmpty()) searchDetailsFocusRequester.requestFocus()
                else chipFocusRequesters[index].requestFocus()
            }
        }
    }

    val recoveryIdentity = remember(sourceResolutionFailure, failedSourceIdentity, selectedStreamKey, streams) {
        if (sourceResolutionFailure == null) null else failedSourceIdentity ?: streams.firstOrNull {
            it.stableKey(0) == selectedStreamKey
        }?.automaticSourceIdentity()
    }
    val recoveryTarget = remember(sourceResolutionFailure, streams, recoveryIdentity, recoveryEpisodeRequest,
        recoveryEligible, attemptedSourceIdentities) {
        if (sourceResolutionFailure == null) null else sourceRecoveryTargetIndex(streams, recoveryIdentity,
            recoveryEpisodeRequest, recoveryEligible, attemptedSourceIdentities)
    }
    fun reloadRecoverySources() {
        focusJob?.cancel()
        if (shouldRestoreFocusedStream) onRestoreFocusedStreamHandled()
        requestedRecoveryStreamKey = null
        userMovedFromFirstResult = false
        firstResultFocusAssigned = false
        onRefresh()
    }
    fun retrySearch() {
        focusJob?.cancel()
        userMovedFromFirstResult = true
        firstResultFocusAssigned = true
        retryActionPending = true
        onRetry()
    }

    Column(
        modifier = modifier
            .onPreviewKeyEvent { event ->
                if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                    when (event.key) {
                        Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight,
                        Key.DirectionCenter, Key.Enter -> userMovedFromFirstResult = true
                        else -> Unit
                    }
                }
                false
            }
            .padding(top = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xxxl, bottom = NuvioTheme.spacing.xxxl)
    ) {
        androidx.compose.animation.AnimatedVisibility(
            visible = enter,
            enter = fadeIn(animationSpec = tween(260)) +
                slideInHorizontally(
                    animationSpec = tween(260),
                    initialOffsetX = { fullWidth -> (fullWidth * 0.06f).toInt() }
                ),
            exit = fadeOut(animationSpec = tween(120))
        ) {
            // Content area – resume pill, addon chips and streams all inside one card
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(18.dp))
                    .then(
                        if (hazeState != null) {
                            Modifier.hazeEffect(state = hazeState) {
                                blurRadius = NuvioTheme.effects.blurPanel
                                noiseFactor = 0.04f
                                inputScale = HazeInputScale.Fixed(0.66f)
                            }
                        } else {
                            Modifier
                        }
                    )
                    .background(
                        if (hazeState != null) {
                            NuvioTheme.colors.BackgroundElevated.copy(alpha = 0.92f)
                        } else {
                            NuvioTheme.colors.BackgroundElevated
                        }
                    )
                    .border(1.dp, NuvioTheme.colors.BorderMuted, RoundedCornerShape(18.dp))
                    .padding(NuvioTheme.spacing.xl)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = NuvioTheme.spacing.md),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.split_watch_choose_source),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineSmall,
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (streams.isNotEmpty()) {
                        Text(
                            text = androidx.compose.ui.res.pluralStringResource(
                                R.plurals.split_watch_source_count, streams.size, streams.size),
                            style = MaterialTheme.typography.labelLarge,
                            color = NuvioTheme.extendedColors.textSecondary
                        )
                    }
                }

                if (sourceResolutionFailure != null) {
                    SourceResolutionRecovery(sourceResolutionFailure, recoveryIdentity, recoveryTarget != null,
                        onChooseAlternative = {
                            val target = recoveryTarget ?: return@SourceResolutionRecovery
                            focusJob?.cancel()
                            if (shouldRestoreFocusedStream) onRestoreFocusedStreamHandled()
                            val targetStream = streams[target]
                            val baseKey = targetStream.stableKey(0)
                            val occurrence = streams.take(target).count { it.stableKey(0) == baseKey }
                            requestedRecoveryStreamKey = targetStream.stableKey(occurrence)
                            userMovedFromFirstResult = true
                            firstResultFocusAssigned = true
                            firstStreamFocusRequestId += 1
                            onChooseAnotherSource()
                        }, onReload = ::reloadRecoverySources, onOpenSettings = onOpenSettings,
                        modifier = Modifier.background(NuvioTheme.colors.BackgroundCard,
                            RoundedCornerShape(NuvioTheme.radii.sm)))
                }

                // Addon filter chips
                Box {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = displaySourceChips.isNotEmpty() || (!isLoading && displayAddons.isNotEmpty()),
                        enter = fadeIn(animationSpec = tween(300)),
                        exit = fadeOut(animationSpec = tween(300))
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
                        SourceProvidersHeading(displaySourceChips)
                        AddonFilterChips(
                            addons = displayAddons,
                            sourceChips = displaySourceChips,
                            selectedAddon = selectedAddonFilter?.takeIf { it in orderedAddonNames },
                            isStillFetching = sourceChips.any { it.status == SourceChipStatus.LOADING },
                            onRefresh = {
                                requestedRecoveryStreamKey = null
                                userMovedFromFirstResult = false
                                firstResultFocusAssigned = false
                                onRefresh()
                            },
                            onAddonSelected = { onAddonFilterSelectedGuarded(it) },
                            externalFocusRequesters = chipFocusRequesters,
                            externalOrderedNames = orderedAddonNames,
                            debugTag = "StreamScreen"
                        )
                        }
                    }
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
                    androidx.tv.material3.Button(
                        onClick = {
                            userMovedFromFirstResult = true
                            showSearchDetails = !showSearchDetails
                        },
                        modifier = Modifier.focusRequester(searchDetailsFocusRequester)
                            .padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs),
                        colors = androidx.tv.material3.ButtonDefaults.colors(
                            containerColor = Color.Transparent, contentColor = NuvioTheme.extendedColors.textSecondary,
                            focusedContainerColor = NuvioTheme.colors.Secondary, focusedContentColor = NuvioTheme.colors.OnSecondary)
                    ) {
                        Text(stringResource(if (showSearchDetails) R.string.source_hide_search_details else R.string.source_search_details),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
                    }

                }
                if (showSearchDetails) {
                    Text(text = stringResource(R.string.syclop_debrid_playback_path),
                        style = MaterialTheme.typography.labelMedium, color = NuvioTheme.colors.TextSecondary,
                        modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm))
                    Text(text = stringResource(R.string.source_bitrate_confidence),
                        style = MaterialTheme.typography.labelMedium, color = NuvioTheme.colors.TextSecondary,
                        modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm))
                    if (searchDiagnostics.isNotEmpty()) {
                        Text(text = searchDiagnosticSummary.summary(), style = MaterialTheme.typography.labelMedium,
                            color = NuvioTheme.colors.TextSecondary, modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm,
                                vertical = NuvioTheme.spacing.xs))
                    }
                }

                if ((!isLoading || isRetryingFailedProviders) &&
                    (!isWaitingForSources || isRetryingFailedProviders || retryActionPending) && sourceResolutionFailure == null &&
                    (showPartialRetry || showTerminalRecovery || isRetryingFailedProviders || retryActionPending)) {
                    SourceSearchRecoveryActions(
                        diagnostics = retryDiagnosticSummary,
                        isRetrying = isRetryingFailedProviders,
                        searchSettled = searchSettled,
                        hasSources = hasVisibleSource,
                        retrySessionUnavailable = retrySessionUnavailable,
                        interrupted = error != null,
                        primaryFocusRequester = reviewFiltersFocusRequester,
                        onRetryFailedProviders = ::retrySearch,
                        onRefreshAll = ::reloadRecoverySources,
                        onOpenSettings = onOpenSettings,
                        hiddenByPreferencesCount = if (showFilterRecovery) hiddenByPreferencesCount else 0,
                        onReviewFilters = onReviewFilters,
                        onRetryActionFinished = { restoreFocus ->
                            retryActionPending = searchActionsHaveFocus && !restoreFocus
                            val key = browsedStreamKey?.takeIf { it in retryRestoreKeys } ?: retryRestoreKeys.firstOrNull()
                            if (restoreFocus && key != null) {
                                requestedRecoveryStreamKey = key
                                userMovedFromFirstResult = true
                                firstResultFocusAssigned = true
                                firstStreamFocusRequestId += 1
                            }
                        },
                        modifier = Modifier.padding(bottom = NuvioTheme.spacing.sm).onFocusChanged {
                            searchActionsHaveFocus = it.hasFocus
                            if (!it.hasFocus && !isRetryingFailedProviders) retryActionPending = false
                        }
                    )
                }

                // Streams / loading / error / empty
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        !hasVisibleSource && isRetryingFailedProviders -> Unit
                        !hasVisibleSource && (isLoading || isWaitingForSources) -> {
                            LoadingState()
                        }
                        sourceListError != null -> {
                            ErrorState(message = sourceListError)
                        }
                        sharedStream == null && streams.isEmpty() -> {
                            EmptyState(hiddenByPreferencesCount = hiddenByPreferencesCount)
                        }
                        else -> {
                            StreamsList(
                                streams = streams,
                                showTechnicalDetails = showSearchDetails,
                                sharedStream = sharedStream,
                                partySource = partySource,
                                onSharedStreamSelected = onSharedStreamSelected,
                                onStreamSelected = onStreamSelected,
                                focusedStreamIndex = focusedStreamIndex,
                                selectedStreamKey = selectedStreamKey,
                                shouldRestoreFocusedStream = shouldRestoreFocusedStream,
                                onRestoreFocusedStreamHandled = onRestoreFocusedStreamHandled,
                                firstStreamFocusRequestId = firstStreamFocusRequestId,
                                allowInitialFocus = !userMovedFromFirstResult && !shouldRestoreFocusedStream,
                                requestedRecoveryStreamKey = requestedRecoveryStreamKey,
                                sourceRecoveryActive = sourceResolutionFailure != null,
                                availableAddons = availableAddons,
                                selectedAddonFilter = selectedAddonFilter,
                                showFileSizeBadges = showFileSizeBadges,
                                showAddonLogo = showAddonLogo,
                                badgePlacement = badgePlacement,
                                hasBadgeRules = hasBadgeRules,
                                onAddonFilterSelected = { onAddonFilterSelectedGuarded(it) },
                                orderedAddonNames = orderedAddonNames,
                                onRequestChipFocus = { requestChipFocus(it) },
                                onUserNavigatedFromFirstResult = {
                                    userMovedFromFirstResult = true
                                },
                                onExpandStreams = onExpandStreams,
                                onStreamFocused = { browsedStreamKey = it }
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LoadingState() {
    Column(
        modifier = Modifier.fillMaxSize().padding(NuvioTheme.spacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        SyclopBrandAnimation(SyclopBrandState.Loading, size = 64.dp)
        Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))
        Text(
            text = stringResource(R.string.stream_finding_source),
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ErrorState(message: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(NuvioTheme.spacing.md)
    ) {
        SyclopBrandAnimation(SyclopBrandState.Error, size = 56.dp)

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))

        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun EmptyState(hiddenByPreferencesCount: Int = 0) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(NuvioTheme.spacing.md)
    ) {
        Text(
            text = stringResource(if (hiddenByPreferencesCount > 0) R.string.stream_hidden_by_filters else R.string.stream_no_streams),
            style = MaterialTheme.typography.bodyLarge,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))

        Text(
            text = if (hiddenByPreferencesCount > 0) {
                androidx.compose.ui.res.pluralStringResource(R.plurals.stream_hidden_by_filters_hint,
                    hiddenByPreferencesCount, hiddenByPreferencesCount)
            } else stringResource(R.string.stream_no_streams_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = NuvioTheme.extendedColors.textSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun StreamsList(
    streams: List<Stream>,
    sharedStream: SharedStream?,
    partySource: PartySource?,
    onSharedStreamSelected: (Stream) -> Unit,
    onStreamSelected: (stream: Stream, key: String, index: Int) -> Unit,
    focusedStreamIndex: Int = 0,
    selectedStreamKey: String? = null,
    shouldRestoreFocusedStream: Boolean = false,
    onRestoreFocusedStreamHandled: () -> Unit = {},
    firstStreamFocusRequestId: Int = 0,
    allowInitialFocus: Boolean = true,
    requestedRecoveryStreamKey: String? = null,
    sourceRecoveryActive: Boolean = false,
    showTechnicalDetails: Boolean = false,
    availableAddons: List<String> = emptyList(),
    selectedAddonFilter: String? = null,
    showFileSizeBadges: Boolean = true,
    showAddonLogo: Boolean = true,
    badgePlacement: StreamBadgePlacement = StreamBadgePlacement.BOTTOM,
    hasBadgeRules: Boolean = false,
    onAddonFilterSelected: (String?) -> Unit = {},
    orderedAddonNames: List<String> = emptyList(),
    onRequestChipFocus: (Int) -> Unit = {},
    onUserNavigatedFromFirstResult: () -> Unit = {},
    onExpandStreams: () -> Unit = {},
    onStreamFocused: (String) -> Unit = {}
) {
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val lastKeyRepeatDispatchRef = remember { java.util.concurrent.atomic.AtomicLong(0L) }
    val streamListState = rememberLazyListState()
    val streamKeys = rememberSourceRowKeys(streams)
    val firstStreamKey = streamKeys.firstOrNull()
    val latestStreamKeys = rememberUpdatedState(streamKeys)
    val streamFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    var firstCardHasFocus by remember(firstStreamKey) { mutableStateOf(false) }
    val sharedFocusRequester = remember { FocusRequester() }
    var sharedCardHasFocus by remember { mutableStateOf(false) }
    val partySourceLabel = stringResource(R.string.party_source)

    var focusedStreamKey by remember { mutableStateOf<String?>(null) }
    var listHasFocus by remember { mutableStateOf(false) }
    RetainSourceRowFocus(
        keys = streamKeys,
        provider = selectedAddonFilter,
        focusedKey = focusedStreamKey,
        listHadFocus = listHasFocus,
        enabled = !shouldRestoreFocusedStream && !sharedCardHasFocus,
        list = streamListState,
        requesters = streamFocusRequesters,
        leadingRows = if (sharedStream != null) 1 else 0
    )

    // Reset scroll position to the top when the addon filter changes (#2538).
    LaunchedEffect(selectedAddonFilter) {
        streamListState.scrollToItem(0)
    }

    // Shared and provider rows share one initial request. A party update must never
    // scroll back to the top once the viewer has started choosing a source.
    val hasSharedRow = sharedStream != null
    LaunchedEffect(firstStreamFocusRequestId, sourceRecoveryActive, allowInitialFocus) {
        if (firstStreamFocusRequestId <= 0 || sourceRecoveryActive ||
            (!allowInitialFocus && requestedRecoveryStreamKey == null)) return@LaunchedEffect
        val requestShared = hasSharedRow && requestedRecoveryStreamKey == null
        val requestedKey = requestedRecoveryStreamKey ?: firstStreamKey
        repeat(30) {
            val listIndex = if (requestShared) 0 else {
                val index = latestStreamKeys.value.indexOf(requestedKey ?: return@LaunchedEffect)
                if (index < 0) return@LaunchedEffect
                index + if (hasSharedRow) 1 else 0
            }
            streamListState.scrollToItem(listIndex)
            withFrameNanos { }
            if (requestedRecoveryStreamKey == null && (firstCardHasFocus || sharedCardHasFocus)) return@LaunchedEffect
            if (runCatching {
                if (requestShared) sharedFocusRequester.requestFocus()
                else streamFocusRequesters[requestedKey]?.requestFocus() == true
            }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    LaunchedEffect(shouldRestoreFocusedStream, focusedStreamIndex, selectedStreamKey, streamKeys, hasSharedRow, sourceRecoveryActive) {
        if (!shouldRestoreFocusedStream || sourceRecoveryActive) return@LaunchedEffect
        val targetIndex = sourceSelectionRestoreTarget(focusedStreamIndex, selectedStreamKey, streamKeys)
        if (targetIndex == null) {
            onRestoreFocusedStreamHandled()
            return@LaunchedEffect
        }
        val targetKey = streamKeys[targetIndex]
        val listIndex = if (hasSharedRow) targetIndex + 1 else targetIndex
        repeat(2) { withFrameNanos { } }
        streamListState.scrollToItem(listIndex)
        for (attempt in 1..3) {
            withFrameNanos { }
            if (runCatching { streamFocusRequesters[targetKey]?.requestFocus() }.getOrNull() == true) break
        }
        onRestoreFocusedStreamHandled()
    }

    // Load more streams when scrolling near the bottom of the current page.
    val lastVisibleIndex = remember(streamListState) {
        androidx.compose.runtime.derivedStateOf {
            streamListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        }
    }
    LaunchedEffect(lastVisibleIndex.value, streams.size) {
        if (lastVisibleIndex.value >= streams.size - 20) {
            onExpandStreams()
        }
    }

    LazyColumn(
        state = streamListState,
        modifier = Modifier
            .fillMaxSize()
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
                    onUserNavigatedFromFirstResult()
                }
                if (orderedAddonNames.isEmpty()) return@onKeyEvent false
                val allOptions = listOf<String?>(null) + orderedAddonNames
                val currentIdx = allOptions.indexOf(selectedAddonFilter)
                when (event.key) {
                    Key.DirectionLeft -> {
                        if (isRtl) {
                            if (currentIdx < allOptions.lastIndex) { onAddonFilterSelected(allOptions[currentIdx + 1]); true } else true
                        } else {
                            if (currentIdx > 0) { onAddonFilterSelected(allOptions[currentIdx - 1]); true }
                            else { true }
                        }
                    }
                    Key.DirectionRight -> {
                        if (isRtl) {
                            if (currentIdx > 0) { onAddonFilterSelected(allOptions[currentIdx - 1]); true }
                            else { true }
                        } else {
                            if (currentIdx < allOptions.lastIndex) { onAddonFilterSelected(allOptions[currentIdx + 1]); true } else true
                        }
                    }
                    else -> false
                }
            },
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
        contentPadding = PaddingValues(start = NuvioTheme.spacing.sm, end = NuvioTheme.spacing.sm, top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.xxl)
    ) {
        sharedStream?.let { shared ->
            item(key = "party_shared_stream") {
                Column(
                    modifier = Modifier.padding(vertical = NuvioTheme.spacing.xs),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                ) {
                    Text(
                        text = stringResource(R.string.party_shared_by, shared.hostName),
                        style = MaterialTheme.typography.labelLarge,
                        color = NuvioTheme.colors.TextSecondary,
                        modifier = Modifier.padding(start = NuvioTheme.spacing.xs)
                    )
                    StreamCard(
                        showTechnicalDetails = showTechnicalDetails,
                        stream = shared.stream,
                        showFileSizeBadges = showFileSizeBadges,
                        showAddonLogo = showAddonLogo,
                        badgePlacement = badgePlacement,
                        onClick = { onSharedStreamSelected(shared.stream) },
                        focusRequester = sharedFocusRequester,
                        onFocusChanged = { focused -> sharedCardHasFocus = focused },
                        onUpKey = {
                            val idx = if (selectedAddonFilter == null) 1
                                      else orderedAddonNames.indexOf(selectedAddonFilter) + 2
                            onRequestChipFocus(idx)
                        },
                        outlined = true
                    )
                }
            }
        }
        itemsIndexed(streams, key = { index, _ ->
            streamKeys[index]
        }) { index, stream ->
            Box(modifier = Modifier.padding(vertical = NuvioTheme.spacing.xs)) {
                val isPartySource = partySource?.matches(stream) == true
                StreamCard(
                    showTechnicalDetails = showTechnicalDetails,
                    stream = stream,
                    showFileSizeBadges = showFileSizeBadges,
                    showAddonLogo = showAddonLogo,
                    badgePlacement = badgePlacement,
                    reserveBadgeSpace = hasBadgeRules && stream.badges.isEmpty(),
                    label = partySourceLabel.takeIf { isPartySource },
                    onClick = { onStreamSelected(stream, streamKeys[index], index) },
                    focusRequester = rememberSourceRowRequester(streamKeys[index], streamFocusRequesters),
                    onFocusChanged = { focused ->
                        if (focused) {
                            focusedStreamKey = streamKeys.getOrNull(index)
                            streamKeys.getOrNull(index)?.let(onStreamFocused)
                        }
                        if (index == 0) {
                            firstCardHasFocus = focused
                        }
                    },
                    onUpKey = if (index == 0 && sharedStream == null) {{
                        val idx = if (selectedAddonFilter == null) 1
                                  else orderedAddonNames.indexOf(selectedAddonFilter) + 2
                        onRequestChipFocus(idx)
                    }} else null
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun StreamCard(
    stream: Stream,
    showTechnicalDetails: Boolean = false,
    showFileSizeBadges: Boolean,
    showAddonLogo: Boolean,
    badgePlacement: StreamBadgePlacement,
    reserveBadgeSpace: Boolean = false,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    onFocusChanged: ((Boolean) -> Unit)? = null,
    onUpKey: (() -> Unit)? = null,
    outlined: Boolean = false,
    label: String? = null,
    isCurrentStream: Boolean = false
) {
    val context = LocalContext.current
    val compactDisplay = remember(stream, showFileSizeBadges) {
        com.nuvio.tv.core.debrid.NativeDebridSourceCards.compactDisplay(stream,
            fileSizeShownInBadges = showFileSizeBadges && stream.behaviorHints?.videoSize != null)
    }
    val unknownStreamLabel = stringResource(R.string.stream_unknown)
    val streamName = if (showTechnicalDetails) {
        com.nuvio.tv.core.debrid.NativeDebridSourceCards.displayText(stream.getDisplayNameOrNull())
            ?: compactDisplay.title ?: unknownStreamLabel
    } else compactDisplay.title ?: unknownStreamLabel
    val visibleBadges = compactDisplay.badges
    val hasBadges = visibleBadges.isNotEmpty() || (showFileSizeBadges && stream.behaviorHints?.videoSize != null)
    val providerName = remember(stream.addonName, stream.pluginSourceName) {
        listOfNotNull(stream.addonName, stream.pluginSourceName)
            .mapNotNull(com.nuvio.tv.core.debrid.NativeDebridSourceCards::displayText)
            .filter { com.nuvio.tv.core.debrid.NativeDebridSourceCards.visibleAddonName(it) }
            .distinct().joinToString(" · ")
    }
    val checkedQuality = remember(stream.nativeFileMetadata?.verifiedTracks) {
        stream.nativeFileMetadata?.verifiedTracks?.let(com.nuvio.tv.core.mediafacts.SourceMediaFormatFacts::summary)
    }
    val reportedQuality = if (checkedQuality == null || showTechnicalDetails) {
        remember(stream) { com.nuvio.tv.core.debrid.ReportedStreamFacts.qualitySummary(stream) }
    } else null
    val streamDescription = remember(stream, showTechnicalDetails, compactDisplay, reportedQuality) {
        if (showTechnicalDetails) com.nuvio.tv.core.debrid.NativeDebridSourceCards.displayDescription(stream)
        else compactDisplay.descriptionBelow(reportedQuality)
    }
    val nativeBitrate = remember(stream.nativeFileMetadata) {
        com.nuvio.tv.core.debrid.StreamBitrateFacts.estimatedBitsPerSecond(stream)
    }
    val reportedBitrate = if (nativeBitrate == null || showTechnicalDetails) {
        remember(stream) { com.nuvio.tv.core.debrid.ReportedStreamFacts.bitrateLabel(stream) }
    } else null
    val cardShape = RoundedCornerShape(18.dp)
    val status = if (isCurrentStream) stringResource(R.string.sources_playing) else label
    var isFocused by remember { mutableStateOf(false) }
    val hadBadgesOnFirstComposition = remember { visibleBadges.isNotEmpty() }
    val density = LocalDensity.current
    val logoDecodeSize = with(density) { 24.dp.roundToPx() } * 2
    val addonLogoModel = remember(context, stream.addonLogo, logoDecodeSize) {
        stream.addonLogo?.let { logo ->
            ImageRequest.Builder(context).data(logo).size(logoDecodeSize).crossfade(false).build()
        }
    }

    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
            .semantics { selected = isCurrentStream }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                isFocused = it.isFocused
                onFocusChanged?.invoke(it.isFocused)
            }
            .then(if (onUpKey != null) Modifier.onKeyEvent { event ->
                if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN && event.key == Key.DirectionUp) {
                    onUpKey(); true
                } else false
            } else Modifier),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.BackgroundElevated,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        shape = CardDefaults.shape(shape = cardShape),
        border = CardDefaults.border(
            border = Border(border = BorderStroke(1.dp,
                if (outlined || isCurrentStream) NuvioTheme.colors.Secondary.copy(alpha = 0.65f)
                else NuvioTheme.colors.BorderMuted), shape = cardShape),
            focusedBorder = Border(border = NuvioTheme.focusRing.border(NuvioTheme.strokes.heavy), shape = cardShape)
        ),
        scale = CardDefaults.scale(focusedScale = 1f)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(NuvioTheme.spacing.lg),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
        ) {
            // Status has its own space so long release names cannot push it off screen.
            if (providerName.isNotBlank() || status != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                if (showAddonLogo && addonLogoModel != null && providerName.isNotBlank()) {
                    AsyncImage(model = addonLogoModel, contentDescription = null,
                        modifier = Modifier.size(24.dp).clip(RoundedCornerShape(NuvioTheme.radii.xs)),
                        contentScale = ContentScale.Fit)
                }
                if (providerName.isNotBlank()) Text(stringResource(R.string.source_provider_name, providerName),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold,
                        textDirection = providerName.contentTextDirection()),
                    color = NuvioTheme.colors.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                else Spacer(Modifier.weight(1f))
                if (status != null) {
                    Text(status, modifier = Modifier.clip(RoundedCornerShape(NuvioTheme.radii.full))
                        .background(NuvioTheme.colors.Secondary.copy(alpha = 0.14f))
                        .padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = NuvioTheme.colors.Secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            }
            if (hasBadges && badgePlacement == StreamBadgePlacement.TOP) {
                StreamBadgeChips(badges = visibleBadges, fileSizeBytes = stream.behaviorHints?.videoSize,
                    showFileSizeBadge = showFileSizeBadges, focused = isFocused,
                    animate = !hadBadgesOnFirstComposition, maxRows = if (showTechnicalDetails) Int.MAX_VALUE else 2)
            } else if (reserveBadgeSpace && badgePlacement == StreamBadgePlacement.TOP) {
                Spacer(Modifier.height(20.dp))
            }
            Text(streamName, modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold,
                    textDirection = streamName.contentTextDirection()),
                color = NuvioTheme.colors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (checkedQuality != null) {
                Text(stringResource(R.string.source_checked_file, checkedQuality),
                    style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextPrimary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (reportedQuality != null) {
                Text(stringResource(R.string.source_reported_quality, reportedQuality),
                    style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (showTechnicalDetails && nativeBitrate != null && reportedBitrate != null) {
                Text(reportedBitrate, style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (nativeBitrate != null || reportedBitrate != null || showTechnicalDetails) {
                Text(if (nativeBitrate != null) com.nuvio.tv.core.debrid.StreamBitrateFacts.label(stream)
                    else reportedBitrate ?: com.nuvio.tv.core.debrid.StreamBitrateFacts.label(stream),
                    style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            stream.nativeFileMetadata?.selectedFileBytes?.takeIf { it > 0L }?.let { bytes ->
                Text(stringResource(R.string.source_selected_file,
                    android.text.format.Formatter.formatShortFileSize(context, bytes)),
                    style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            streamDescription?.takeIf { it.isNotBlank() && it != streamName }?.let { description ->
                Text(description, modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall.copy(textDirection = description.contentTextDirection()),
                    color = NuvioTheme.colors.TextSecondary, maxLines = if (showTechnicalDetails) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis)
            }
            if (hasBadges && badgePlacement == StreamBadgePlacement.BOTTOM) {
                StreamBadgeChips(badges = visibleBadges, fileSizeBytes = stream.behaviorHints?.videoSize,
                    showFileSizeBadge = showFileSizeBadges, focused = isFocused,
                    animate = !hadBadgesOnFirstComposition, maxRows = if (showTechnicalDetails) Int.MAX_VALUE else 2)
            } else if (reserveBadgeSpace && badgePlacement == StreamBadgePlacement.BOTTOM) {
                Spacer(Modifier.height(22.dp))
            }
        }
    }
}

@Composable
internal fun PlayerChoiceDialog(
    onInternalSelected: () -> Unit,
    onExternalSelected: () -> Unit,
    onDismiss: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(NuvioTheme.radii.md))
                .background(NuvioTheme.colors.BackgroundCard)
        ) {
            Column(
                modifier = Modifier
                    .width(400.dp)
                    .padding(NuvioTheme.spacing.xl),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.stream_player_picker_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = NuvioTheme.colors.TextPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    var internalFocused by remember { mutableStateOf(false) }
                    Card(
                        onClick = onInternalSelected,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .onFocusChanged { internalFocused = it.isFocused },
                        colors = CardDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundElevated,
                            focusedContainerColor = NuvioTheme.colors.Secondary
                        ),
                        border = CardDefaults.border(
                            focusedBorder = Border(
                                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                                shape = RoundedCornerShape(NuvioTheme.radii.md)
                            )
                        ),
                        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
                        scale = CardDefaults.scale(focusedScale = 1.05f)
                    ) {
                        Text(
                            text = stringResource(R.string.stream_player_internal),
                            style = MaterialTheme.typography.titleMedium,
                            color = if (internalFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                            modifier = Modifier
                                .padding(horizontal = NuvioTheme.spacing.lg, vertical = 14.dp)
                                .fillMaxWidth(),
                            textAlign = TextAlign.Center
                        )
                    }

                    var externalFocused by remember { mutableStateOf(false) }
                    Card(
                        onClick = onExternalSelected,
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { externalFocused = it.isFocused },
                        colors = CardDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundElevated,
                            focusedContainerColor = NuvioTheme.colors.Secondary
                        ),
                        border = CardDefaults.border(
                            focusedBorder = Border(
                                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                                shape = RoundedCornerShape(NuvioTheme.radii.md)
                            )
                        ),
                        shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.md)),
                        scale = CardDefaults.scale(focusedScale = 1.05f)
                    ) {
                        Text(
                            text = stringResource(R.string.stream_player_external),
                            style = MaterialTheme.typography.titleMedium,
                            color = if (externalFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                            modifier = Modifier
                                .padding(horizontal = NuvioTheme.spacing.lg, vertical = 14.dp)
                                .fillMaxWidth(),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
