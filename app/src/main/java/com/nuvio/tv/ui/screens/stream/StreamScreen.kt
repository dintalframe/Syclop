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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import com.nuvio.tv.ui.util.toAbsoluteAlignment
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
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.P2pConsentDialog
import com.nuvio.tv.ui.components.StreamBadgeChips
import com.nuvio.tv.ui.screens.player.LoadingOverlay
import com.nuvio.tv.ui.screens.player.AddonFilterChips
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.navigation.sourceSelectionRestoreTarget
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.delay as coroutineDelay
import kotlinx.coroutines.launch as coroutineLaunch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import android.util.Log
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
    var showP2pConsentDialog by remember { mutableStateOf(false) }
    var pendingTorrentPlaybackInfo by remember { mutableStateOf<StreamPlaybackInfo?>(null) }
    val p2pEnabled by viewModel.p2pEnabled.collectAsStateWithLifecycle(initialValue = false)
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

    fun launchExternalPlayer(playbackInfo: StreamPlaybackInfo) {
        val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else return
        scope.coroutineLaunch {
            viewModel.launchExternalPlayer(
                playbackInfo = playbackInfo,
                url = url,
                startFromBeginning = startFromBeginning,
                context = context
            )
        }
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

    fun routePlayback(playbackInfo: StreamPlaybackInfo) {
        if (openExternalInBrowser(playbackInfo)) {
            return
        }
        val preference = if (playbackInfo.isServerStream) PlayerPreference.INTERNAL else playerPreference ?: return
        if (playbackInfo.isTorrent) {
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            scope.coroutineLaunch { viewModel.authorizePlaybackUrl("") }
            return
        }
        when (preference) {
            PlayerPreference.INTERNAL -> {
                launchInternalPlayer(playbackInfo)
            }
            PlayerPreference.EXTERNAL -> {
                if (playbackInfo.url != null || playbackInfo.isTorrent) {
                    launchExternalPlayer(playbackInfo)
                }
            }
            PlayerPreference.ASK_EVERY_TIME -> {
                pendingPlaybackInfo = playbackInfo
                showPlayerChoiceDialog = true
            }
        }
    }

    fun routeAutoPlay(playbackInfo: StreamPlaybackInfo) {
        if (openExternalInBrowser(playbackInfo)) {
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return
        }
        // Always check P2P consent for torrents, even in direct auto-play flow
        if (playbackInfo.isTorrent) {
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            scope.coroutineLaunch { viewModel.authorizePlaybackUrl("") }
            return
        }
        val preference = if (playbackInfo.isServerStream) PlayerPreference.INTERNAL else playerPreference ?: return
        if (uiState.isDirectAutoPlayFlow) {
            // Respect player preference even in direct autoplay flow
            when (preference) {
                PlayerPreference.EXTERNAL -> {
                    val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else null
                    url?.let { urlString ->
                        scope.coroutineLaunch {
                            viewModel.launchExternalPlayer(
                                playbackInfo = playbackInfo,
                                url = urlString,
                                startFromBeginning = startFromBeginning,
                                autoLaunch = true,
                                context = context
                            )
                            // Delay pop so external player appears on top
                            coroutineDelay(1000)
                            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                            onBackPress()
                        }
                    }
                }
                PlayerPreference.ASK_EVERY_TIME -> {
                    pendingPlaybackInfo = playbackInfo
                    showPlayerChoiceDialog = true
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
                else -> {
                    viewModel.onInternalPlayerLaunching()
                    onAutoPlayResolved(playbackInfo)
                }
            }
            return
        } else {
            pendingRestoreOnResume = true
            routePlayback(playbackInfo)
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
        }
    }

    BackHandler {
        if (!viewModel.cancelSourceRecovery()) onBackPress()
    }

    LaunchedEffect(uiState.autoPlayStream) {
        val stream = uiState.autoPlayStream ?: return@LaunchedEffect
        // User aborted the auto-next chain that navigated here — don't auto-launch; show the list.
        if (viewModel.isAutoNextContinuationAborted()) {
            viewModel.consumeAbortedAutoNextContinuation()
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        val playbackInfo = viewModel.resolveAutomaticStreamForPlayback(stream)
        if (playbackInfo == null) {
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        // Torrent streams have url == null but carry an infoHash; navigation
        // builds a torrent:// sentinel URL downstream.
        if (playbackInfo.url != null || (playbackInfo.isTorrent && playbackInfo.infoHash != null)) {
            routeAutoPlay(playbackInfo)
        }
    }

    LaunchedEffect(uiState.playbackErrorMessage, uiState.sourceResolutionFailure) {
        if (uiState.sourceResolutionFailure != null) return@LaunchedEffect
        val message = uiState.playbackErrorMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        viewModel.onPlaybackErrorShown()
    }

    // Once streams are resolved, release the MainActivity auto-next loader so it doesn't
    // mask this screen (whether it auto-launches a player or shows the manual list).
    LaunchedEffect(uiState.isLoading) {
        if (!uiState.isLoading) {
            viewModel.dismissExternalAutoNextOverlay(
                forceRelease = !uiState.isDirectAutoPlayFlow ||
                    playerPreference != PlayerPreference.EXTERNAL
            )
        }
    }

    LaunchedEffect(uiState.autoPlayPlaybackInfo) {
        val playbackInfo = uiState.autoPlayPlaybackInfo ?: return@LaunchedEffect
        // User aborted the auto-next chain that navigated here — don't auto-launch; show the list.
        if (viewModel.isAutoNextContinuationAborted()) {
            viewModel.consumeAbortedAutoNextContinuation()
            viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            return@LaunchedEffect
        }
        if (playbackInfo.url != null || (playbackInfo.isTorrent && playbackInfo.infoHash != null)) {
            // Torrent cached links still need P2P consent
            if (playbackInfo.isTorrent) {
                viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                viewModel.authorizePlaybackUrl("")
                return@LaunchedEffect
            }
            // Respect player preference for cached links too
            when (playerPreference ?: return@LaunchedEffect) {
                PlayerPreference.EXTERNAL -> {
                    val url = playbackInfo.url ?: if (playbackInfo.isTorrent) "torrent://${playbackInfo.infoHash}" else null
                    url?.let { urlString ->
                        Log.d("StreamScreen", "autoPlayPlaybackInfo EXTERNAL: launching player, will pop after 800ms")
                        viewModel.launchExternalPlayer(
                            playbackInfo = playbackInfo,
                            url = urlString,
                            startFromBeginning = startFromBeginning,
                            autoLaunch = true,
                            context = context
                        )
                    }
                    // Delay pop so external player appears on top, keep overlay visible
                    coroutineDelay(1000)
                    Log.d("StreamScreen", "autoPlayPlaybackInfo EXTERNAL: popping now")
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                    onBackPress()
                }
                PlayerPreference.ASK_EVERY_TIME -> {
                    pendingPlaybackInfo = playbackInfo
                    showPlayerChoiceDialog = true
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
                else -> {
                    viewModel.onInternalPlayerLaunching()
                    onAutoPlayResolved(playbackInfo)
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
                }
            }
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
                    modifier = Modifier
                        .weight(0.34f)
                        .fillMaxHeight()
                )

                // Right side - Streams container
                RightStreamSection(
                    isLoading = uiState.isLoading,
                    resumeText = resumeText,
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
                    searchDiagnostics = uiState.addonStreams.filter {
                        uiState.selectedAddonFilter == null || it.addonName == uiState.selectedAddonFilter
                    }.mapNotNull { it.searchDiagnostics },
                    hiddenByPreferencesCount = uiState.addonStreams.filter {
                        uiState.selectedAddonFilter == null || it.addonName == uiState.selectedAddonFilter
                    }.sumOf { it.hiddenByPreferencesCount },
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
                        if (info.url != null || info.isTorrent) {
                            launchExternalPlayer(info)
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

        if (showP2pConsentDialog && pendingTorrentPlaybackInfo != null) {
            P2pConsentDialog(
                onEnableP2p = {
                    viewModel.enableP2p()
                    showP2pConsentDialog = false
                    val info = pendingTorrentPlaybackInfo!!
                    pendingTorrentPlaybackInfo = null
                    routePlayback(info)
                },
                onDismiss = {
                    showP2pConsentDialog = false
                    pendingTorrentPlaybackInfo = null
                    // Cancelled P2P consent — fall back to manual stream selection
                    viewModel.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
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
private fun LeftContentSection(
    title: String,
    logo: String?,
    isEpisode: Boolean,
    season: Int?,
    episode: Int?,
    episodeName: String?,
    runtime: Int?,
    genres: String?,
    year: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var logoLoadFailed by remember(logo) { mutableStateOf(false) }
    val density = LocalDensity.current
    val logoModel = remember(context, logo) {
        logo?.let { image ->
            ImageRequest.Builder(context)
                .data(image)
                .crossfade(false)
                .build()
        }
    }
    val infoText = remember(genres, year) {
        listOfNotNull(genres, year).joinToString(" • ")
    }
    Box(
        modifier = modifier.padding(start = NuvioTheme.spacing.xxxl, end = NuvioTheme.spacing.xl),
        contentAlignment = Alignment.CenterStart
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (logoModel != null && !logoLoadFailed) {
                AsyncImage(
                    model = logoModel,
                    contentDescription = title,
                    onError = { logoLoadFailed = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp),
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart
                )
            } else {
                Text(
                    text = title,
                    style = MaterialTheme.typography.displaySmall,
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
                if (runtime != null) {
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))
                    val runtimeText = if (runtime >= 60) {
                        val hours = runtime / 60
                        val mins = runtime % 60
                        if (mins > 0) "${hours}h ${mins}m" else "${hours}h"
                    } else {
                        "${runtime}m"
                    }
                    Text(
                        text = runtimeText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.extendedColors.textSecondary,
                        textAlign = TextAlign.Start
                    )
                }
            } else {
                // Movie info - genres and year
                Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
                if (infoText.isNotEmpty()) {
                    Text(
                        text = infoText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = NuvioTheme.extendedColors.textSecondary,
                        textAlign = TextAlign.Start
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun RightStreamSection(
    isLoading: Boolean,
    resumeText: String?,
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
    val firstStreamKey = streams.firstOrNull()?.stableKey(0)
    val searchDiagnosticSummary = remember(searchDiagnostics) {
        com.nuvio.tv.domain.model.SourceSearchDiagnostics.combine(searchDiagnostics)
    }
    val isWaitingForSources = error == null && streams.isEmpty() && (searchDiagnostics.any { !it.complete } ||
        sourceChips.any { chip ->
            chip.status == SourceChipStatus.LOADING && (selectedAddonFilter == null || chip.name == selectedAddonFilter)
        })
    val searchReasons = searchDiagnosticSummary.counts
    val sourceListError = when {
        error != null -> error
        streams.isNotEmpty() || hiddenByPreferencesCount > 0 || !searchDiagnosticSummary.complete ||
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
    LaunchedEffect(isLoading, firstStreamKey, userMovedFromFirstResult, firstResultFocusAssigned, sourceResolutionFailure) {
        if (sourceResolutionFailure == null && !isLoading && firstStreamKey != null && !userMovedFromFirstResult && !firstResultFocusAssigned) {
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
            runCatching { chipFocusRequesters[index].requestFocus() }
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
                    .clip(RoundedCornerShape(NuvioTheme.radii.md))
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
                            Color(0xFF1C1C1E).copy(alpha = 0.65f)
                        } else {
                            NuvioTheme.colors.BackgroundCard.copy(alpha = 0.92f)
                        }
                    )
                    .padding(NuvioTheme.spacing.lg)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = NuvioTheme.spacing.md),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.split_watch_choose_source),
                        style = MaterialTheme.typography.headlineSmall,
                        color = NuvioTheme.colors.TextPrimary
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
                resumeText?.let { text ->
                    Box(
                        modifier = Modifier
                            .padding(bottom = NuvioTheme.spacing.sm)
                            .height(36.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(NuvioTheme.colors.BackgroundCard)
                            .border(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border, RoundedCornerShape(20.dp))
                            .padding(horizontal = NuvioTheme.spacing.lg),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = NuvioTheme.colors.TextPrimary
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
                Box(modifier = Modifier.height(NuvioTheme.spacing.huge)) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = displaySourceChips.isNotEmpty() || (!isLoading && displayAddons.isNotEmpty()),
                        enter = fadeIn(animationSpec = tween(300)),
                        exit = fadeOut(animationSpec = tween(300))
                    ) {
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

                androidx.tv.material3.Button(
                    onClick = {
                        userMovedFromFirstResult = true
                        showSearchDetails = !showSearchDetails
                    },
                    modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs),
                    colors = androidx.tv.material3.ButtonDefaults.colors(
                        containerColor = Color.Transparent, contentColor = NuvioTheme.extendedColors.textSecondary,
                        focusedContainerColor = NuvioTheme.colors.Secondary, focusedContentColor = NuvioTheme.colors.OnSecondary)
                ) {
                    Text(stringResource(if (showSearchDetails) R.string.source_hide_search_details else R.string.source_search_details),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
                }
                if (showSearchDetails) {
                    Text(text = stringResource(R.string.syclop_debrid_playback_path),
                        style = MaterialTheme.typography.labelMedium, color = Color.White,
                        modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm))
                    Text(text = stringResource(R.string.source_bitrate_confidence),
                        style = MaterialTheme.typography.labelMedium, color = Color.White,
                        modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm))
                    if (searchDiagnostics.isNotEmpty()) {
                        Text(text = searchDiagnosticSummary.summary(), style = MaterialTheme.typography.labelMedium,
                            color = Color.White, modifier = Modifier.padding(horizontal = NuvioTheme.spacing.sm,
                                vertical = NuvioTheme.spacing.xs))
                    }
                }

                // Streams / loading / error / empty
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    when {
                        sharedStream == null && (isLoading || isWaitingForSources) -> {
                            LoadingState()
                        }
                        sharedStream == null && sourceListError != null -> {
                            ErrorState(
                                message = sourceListError,
                                focusRequester = reviewFiltersFocusRequester,
                                onRetry = {
                                    focusJob?.cancel()
                                    requestedRecoveryStreamKey = null
                                    userMovedFromFirstResult = false
                                    firstResultFocusAssigned = false
                                    onRetry()
                                }
                            )
                        }
                        sharedStream == null && streams.isEmpty() -> {
                            EmptyState(
                                hiddenByPreferencesCount = hiddenByPreferencesCount,
                                onReviewFilters = onReviewFilters.takeIf { sourceResolutionFailure == null },
                                reviewFiltersFocusRequester = reviewFiltersFocusRequester,
                                onRetry = ({
                                    focusJob?.cancel()
                                    requestedRecoveryStreamKey = null
                                    userMovedFromFirstResult = false
                                    firstResultFocusAssigned = false
                                    onRetry()
                                }).takeIf { sourceResolutionFailure == null }
                            )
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
                                onFocusedStreamKeyChanged = {},
                                onFocusChanged = {},
                                onExpandStreams = onExpandStreams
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
private fun ErrorState(
    message: String,
    onRetry: () -> Unit,
    focusRequester: FocusRequester
) {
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

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))

        var isFocused by remember { mutableStateOf(false) }
        Card(
            onClick = onRetry,
            modifier = Modifier.focusRequester(focusRequester).onFocusChanged { isFocused = it.isFocused },
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                focusedContainerColor = NuvioTheme.colors.Secondary
            ),
            border = CardDefaults.border(
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = RoundedCornerShape(NuvioTheme.radii.sm)
                )
            ),
            shape = CardDefaults.shape(shape = RoundedCornerShape(NuvioTheme.radii.sm)),
            scale = CardDefaults.scale(focusedScale = 1.02f)
        ) {
            Text(
                text = stringResource(R.string.stream_retry),
                style = MaterialTheme.typography.labelLarge,
                color = if (isFocused) NuvioTheme.colors.OnSecondary else NuvioTheme.colors.TextPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun EmptyState(
    hiddenByPreferencesCount: Int = 0,
    onReviewFilters: (() -> Unit)? = null,
    reviewFiltersFocusRequester: FocusRequester,
    onRetry: (() -> Unit)?
) {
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
        if (hiddenByPreferencesCount > 0 && onReviewFilters != null) {
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))
            androidx.tv.material3.Button(
                onClick = onReviewFilters,
                modifier = Modifier.focusRequester(reviewFiltersFocusRequester)
            ) {
                Text(stringResource(R.string.stream_review_filters))
            }
        } else if (onRetry != null) {
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))
            androidx.tv.material3.Button(
                onClick = onRetry,
                modifier = Modifier.focusRequester(reviewFiltersFocusRequester)
            ) {
                Text(stringResource(R.string.stream_retry))
            }
        }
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
    onFocusedStreamKeyChanged: (String?) -> Unit = {},
    onFocusChanged: (Boolean) -> Unit = {},
    onExpandStreams: () -> Unit = {}
) {
    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val lastKeyRepeatDispatchRef = remember { java.util.concurrent.atomic.AtomicLong(0L) }
    val streamListState = rememberLazyListState()
    val streamKeys = remember(streams) {
        val seen = mutableMapOf<String, Int>()
        streams.map { stream ->
            val base = stream.stableKey(0)
            val occurrence = seen.getOrDefault(base, 0)
            seen[base] = occurrence + 1
            stream.stableKey(occurrence)
        }
    }
    val firstStreamKey = streamKeys.firstOrNull()
    val latestStreamKeys = rememberUpdatedState(streamKeys)
    val streamFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    remember(streamKeys) {
        val validKeys = streamKeys.toHashSet()
        streamFocusRequesters.keys.retainAll(validKeys)
    }
    var firstCardHasFocus by remember(firstStreamKey) { mutableStateOf(false) }
    val sharedFocusRequester = remember { FocusRequester() }
    var sharedCardHasFocus by remember { mutableStateOf(false) }
    val partySourceLabel = stringResource(R.string.party_source)

    var focusedStreamKey by remember { mutableStateOf<String?>(null) }
    var listHasFocus by remember { mutableStateOf(false) }
    val prevStreamKeysRef = remember { mutableStateOf(streamKeys) }

    LaunchedEffect(streamKeys, shouldRestoreFocusedStream, listHasFocus) {
        val prevKeys = prevStreamKeysRef.value
        prevStreamKeysRef.value = streamKeys
        if (shouldRestoreFocusedStream || !listHasFocus) return@LaunchedEffect
        val key = focusedStreamKey
        if (key != null && prevKeys !== streamKeys) {
            val oldIndex = prevKeys.indexOf(key)
            val newIndex = streamKeys.indexOf(key)
            if (oldIndex >= 0 && newIndex >= 0 && oldIndex != newIndex) {
                val shift = newIndex - oldIndex
                val correctedFirst = (streamListState.firstVisibleItemIndex + shift)
                    .coerceIn(0, (streamKeys.size - 1).coerceAtLeast(0))
                try {
                    streamListState.scrollToItem(correctedFirst, streamListState.firstVisibleItemScrollOffset)
                } catch (_: Exception) { }
                withFrameNanos { }
                runCatching { streamFocusRequesters[key]?.requestFocus() }
            }
        }
    }

    // Reset scroll position to the top when the addon filter changes (#2538).
    LaunchedEffect(selectedAddonFilter) {
        streamListState.scrollToItem(0)
    }

    LaunchedEffect(firstStreamFocusRequestId, sourceRecoveryActive) {
        val requestedKey = requestedRecoveryStreamKey ?: firstStreamKey
        if (firstStreamFocusRequestId <= 0 || requestedKey == null || sourceRecoveryActive) return@LaunchedEffect
        repeat(30) {
            val targetIndex = latestStreamKeys.value.indexOf(requestedKey)
            if (targetIndex < 0) return@LaunchedEffect
            val listIndex = if (sharedStream != null && requestedRecoveryStreamKey == null) 0
                else targetIndex + if (sharedStream != null) 1 else 0
            streamListState.scrollToItem(listIndex)
            withFrameNanos { }
            if (requestedRecoveryStreamKey == null && (firstCardHasFocus || sharedCardHasFocus)) return@LaunchedEffect
            if (runCatching {
                if (sharedStream != null && requestedRecoveryStreamKey == null) sharedFocusRequester.requestFocus()
                else streamFocusRequesters.getValue(requestedKey).requestFocus()
            }.getOrDefault(false)) return@LaunchedEffect
        }
    }

    val sharedStreamUrl = sharedStream?.stream?.url
    LaunchedEffect(sharedStreamUrl, sourceRecoveryActive) {
        if (sharedStreamUrl == null || shouldRestoreFocusedStream || sourceRecoveryActive ||
            requestedRecoveryStreamKey != null) return@LaunchedEffect
        streamListState.scrollToItem(0)
        repeat(30) {
            withFrameNanos { }
            if (sharedCardHasFocus) return@LaunchedEffect
            runCatching { sharedFocusRequester.requestFocus() }
        }
    }

    val hasSharedRow = sharedStream != null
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
            .onFocusChanged {
                listHasFocus = it.hasFocus
                onFocusChanged(it.hasFocus)
            }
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
                    focusRequester = streamFocusRequesters.getOrPut(streamKeys[index]) {
                        /* The remembered map preserves identity. */ @Suppress("RememberInComposition") FocusRequester()
                    },
                    onFocusChanged = { focused ->
                        if (focused) {
                            focusedStreamKey = streamKeys.getOrNull(index)
                            onFocusedStreamKeyChanged(focusedStreamKey)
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
    label: String? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val unknownStreamLabel = stringResource(R.string.stream_unknown)
    val compactDisplay = remember(stream, showFileSizeBadges) {
        com.nuvio.tv.core.debrid.NativeDebridSourceCards.compactDisplay(stream,
            fileSizeShownInBadges = showFileSizeBadges && stream.behaviorHints?.videoSize != null)
    }
    val fullStreamName = remember(stream, unknownStreamLabel) {
        com.nuvio.tv.core.debrid.NativeDebridSourceCards.displayText(stream.getDisplayNameOrNull())
            ?: com.nuvio.tv.core.debrid.NativeDebridSourceCards.displayText(stream.title) ?: unknownStreamLabel
    }
    val streamName = if (showTechnicalDetails) fullStreamName else compactDisplay.title ?: unknownStreamLabel
    val streamDescription = if (showTechnicalDetails) {
        remember(stream) { com.nuvio.tv.core.debrid.NativeDebridSourceCards.displayDescription(stream) }
    } else compactDisplay.description
    val visibleBadges = remember(stream.badges) { com.nuvio.tv.core.debrid.NativeDebridSourceCards.compactBadges(stream.badges) }
    val hasBadges = visibleBadges.isNotEmpty() || (showFileSizeBadges && stream.behaviorHints?.videoSize != null) || reserveBadgeSpace
    val cardShape = RoundedCornerShape(NuvioTheme.radii.md)
    val hasGradientFocusRing = NuvioTheme.palette.focusRingGradient.size > 1

    var isFocused by remember { mutableStateOf(false) }

    // Track whether badges transitioned from empty to non-empty while this
    // card was composed. If they did, we animate. If the card enters
    // composition with badges already present (tab switch), no animation.
    val hadBadgesOnFirstComposition = remember { visibleBadges.isNotEmpty() }
    val shouldAnimateBadges = visibleBadges.isNotEmpty() && !hadBadgesOnFirstComposition
    // Pre-upscale: decode at 2× target pixels so the hardware compositor
    // has enough pixel data for smooth edges inside Card RenderNodes.
    val logoDecodeSize = remember(density) {
        with(density) { NuvioTheme.spacing.xxl.roundToPx() } * 2
    }
    val addonLogoModel = remember(context, stream.addonLogo, logoDecodeSize) {
        stream.addonLogo?.let { logo ->
            ImageRequest.Builder(context)
                .data(logo)
                .size(width = logoDecodeSize, height = logoDecodeSize)
                .memoryCacheKey("${logo}_${logoDecodeSize}x${logoDecodeSize}")
                .crossfade(false)
                .build()
        }
    }

    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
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
            focusedContainerColor = NuvioTheme.colors.BackgroundElevated
        ),
        shape = CardDefaults.shape(shape = cardShape),
        border = if (hasGradientFocusRing) {
            CardDefaults.border(
                border = outlineBorder(outlined, cardShape),
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = cardShape
                )
            )
        } else {
            CardDefaults.border(
                border = outlineBorder(outlined, cardShape),
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = cardShape
                )
            )
        },
        scale = CardDefaults.scale(focusedScale = 1f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = NuvioTheme.spacing.lg, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
            ) {
                if (hasBadges && badgePlacement == StreamBadgePlacement.TOP) {
                    if (visibleBadges.isNotEmpty() || (showFileSizeBadges && stream.behaviorHints?.videoSize != null)) {
                        StreamBadgeChips(
                            badges = visibleBadges,
                            fileSizeBytes = stream.behaviorHints?.videoSize,
                            showFileSizeBadge = showFileSizeBadges,
                            animate = shouldAnimateBadges,
                            focused = isFocused,
                            maxRows = if (showTechnicalDetails) Int.MAX_VALUE else 2
                        )
                    } else {
                        Spacer(modifier = Modifier.height(20.dp))
                    }
                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xxs))
                }

                Row(
                    modifier = Modifier.align(streamName.contentTextDirection().toAbsoluteAlignment()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
                ) {
                    Text(
                        text = streamName,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium.copy(
                            textDirection = streamName.contentTextDirection()
                        ),
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (label != null) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = NuvioTheme.colors.Secondary,
                            maxLines = 1
                        )
                    }
                }

                if (showTechnicalDetails) {
                stream.nativeFileMetadata?.verifiedTracks?.let { facts ->
                    com.nuvio.tv.core.mediafacts.SourceMediaFormatFacts.summary(facts)?.let { summary ->
                        Text(text = "Checked source file: $summary", style = MaterialTheme.typography.labelMedium,
                            color = NuvioTheme.colors.TextPrimary)
                    }
                }
                stream.nativeFileMetadata?.selectedFileBytes?.takeIf { it > 0L }?.let { bytes ->
                    Text(text = "Selected file: ${android.text.format.Formatter.formatShortFileSize(context, bytes)}",
                        style = MaterialTheme.typography.labelMedium, color = NuvioTheme.extendedColors.textSecondary)
                }
                val reportedQuality = remember(stream) { com.nuvio.tv.core.debrid.ReportedStreamFacts.qualitySummary(stream) }
                reportedQuality?.let { summary ->
                    Text(text = "Reported quality (unverified): $summary", style = MaterialTheme.typography.labelMedium,
                        color = NuvioTheme.extendedColors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val nativeBitrate = com.nuvio.tv.core.debrid.StreamBitrateFacts.estimatedBitsPerSecond(stream)
                val reportedBitrate = remember(stream) { com.nuvio.tv.core.debrid.ReportedStreamFacts.bitrateLabel(stream) }
                if (nativeBitrate != null || reportedBitrate == null) {
                    Text(text = com.nuvio.tv.core.debrid.StreamBitrateFacts.label(stream),
                        style = MaterialTheme.typography.labelMedium, color = NuvioTheme.extendedColors.textSecondary)
                }
                reportedBitrate?.let { reported ->
                    Text(text = reported, style = MaterialTheme.typography.labelMedium,
                        color = NuvioTheme.extendedColors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }

                }

                com.nuvio.tv.core.debrid.NativeDebridSourceCards.displayText(stream.pluginSourceName)
                    ?.takeIf { it.isNotBlank() && it != stream.addonName &&
                        com.nuvio.tv.core.debrid.NativeDebridSourceCards.visibleAddonName(it) }?.let { sourceName ->
                    Text(
                        text = sourceName,
                        style = MaterialTheme.typography.labelMedium.copy(
                            textDirection = sourceName.contentTextDirection()
                        ),
                        color = NuvioTheme.extendedColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                streamDescription?.let { description ->
                    if (description.isNotBlank() && description != streamName) {
                        Text(
                            text = description,
                            modifier = Modifier.align(description.contentTextDirection().toAbsoluteAlignment()),
                            style = MaterialTheme.typography.bodyMedium.copy(
                                textDirection = description.contentTextDirection()
                            ),
                            color = NuvioTheme.extendedColors.textSecondary,
                            maxLines = if (showTechnicalDetails) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (hasBadges && badgePlacement == StreamBadgePlacement.BOTTOM) {
                    if (visibleBadges.isNotEmpty() || (showFileSizeBadges && stream.behaviorHints?.videoSize != null)) {
                        StreamBadgeChips(
                            badges = visibleBadges,
                            fileSizeBytes = stream.behaviorHints?.videoSize,
                            showFileSizeBadge = showFileSizeBadges,
                            animate = shouldAnimateBadges,
                            focused = isFocused,
                            maxRows = if (showTechnicalDetails) Int.MAX_VALUE else 2,
                            modifier = Modifier.padding(top = NuvioTheme.spacing.xxs)
                        )
                    } else {
                        Spacer(modifier = Modifier.height(22.dp))
                    }
                }
            }

            if (showAddonLogo && com.nuvio.tv.core.debrid.NativeDebridSourceCards.visibleAddonName(stream.addonName)) {
                Column(
                    horizontalAlignment = Alignment.End
                ) {
                    if (addonLogoModel != null) {
                        AsyncImage(
                            model = addonLogoModel,
                            contentDescription = stream.addonName,
                            modifier = Modifier
                                .size(NuvioTheme.spacing.xxl)
                                .clip(RoundedCornerShape(NuvioTheme.radii.xs)),
                            contentScale = ContentScale.Fit
                        )
                    }

                    Spacer(modifier = Modifier.height(NuvioTheme.spacing.xs))

                    Text(
                        text = stream.addonName,
                        style = MaterialTheme.typography.labelMedium.copy(
                            textDirection = stream.addonName.contentTextDirection()
                        ),
                        color = NuvioTheme.extendedColors.textTertiary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun outlineBorder(outlined: Boolean, shape: RoundedCornerShape): Border =
    if (outlined) {
        Border(
            border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Primary.copy(alpha = 0.65f)),
            shape = shape
        )
    } else {
        Border.None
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
