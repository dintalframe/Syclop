@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.ui.screens.party.PartySettingsContent
import com.nuvio.tv.ui.screens.party.PartyViewModel
import com.nuvio.tv.ui.components.browseBackground
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.activity.compose.BackHandler
import androidx.annotation.RawRes
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.domain.model.ExperienceMode
import com.nuvio.tv.domain.model.SettingsUiStyle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

internal enum class IntegrationSettingsSection {
    Hub,
    Debrid,
    Tmdb,
    MdbList,
    AnimeSkip
}

internal enum class SettingsSectionDestination {
    Inline,
    External
}

internal data class SettingsSectionSpec(
    val category: SettingsCategory,
    val title: String,
    val icon: ImageVector? = null,
    @param:RawRes val rawIconRes: Int? = null,
    val destination: SettingsSectionDestination
)

private const val SETTINGS_DETAIL_FOCUS_DELAY_MS = 120L
// The rail gets the same treatment as the options pane: bring the item into view, then keep
// asking for a short while as it settles.
private const val SETTINGS_RAIL_FOCUS_RETRY_WINDOW_MS = 200L

/**
 * Stands for "no attempt handed focus to the rail container". Attempts are numbered from one, so
 * this has to sit outside that range: at zero it matches the number the counter starts on, and the
 * first time the rail takes focus the mark reads as set and the restoration is skipped.
 */
private const val NO_RAIL_FALLBACK = -1L
private const val SETTINGS_TAB_FOCUS_SELECT_DELAY_MS = 140L
// Keep the existing focus retry window independent of the shorter pane animation.
private const val SETTINGS_DETAIL_FOCUS_RETRY_WINDOW_MS = 200L

private sealed interface ExperienceModeLoadState {
    data object Loading : ExperienceModeLoadState
    data class Loaded(val mode: ExperienceMode?) : ExperienceModeLoadState
}

@Composable
private fun settingsSectionSpec(category: SettingsCategory): SettingsSectionSpec = when (category) {
    SettingsCategory.ACCOUNTS -> SettingsSectionSpec(category, stringResource(R.string.settings_menu_connected_services), Icons.Default.Link, destination = SettingsSectionDestination.Inline)
    SettingsCategory.APP -> SettingsSectionSpec(category, stringResource(R.string.settings_menu_app), Icons.Default.Settings, destination = SettingsSectionDestination.Inline)
    SettingsCategory.SOURCES -> SettingsSectionSpec(category, stringResource(R.string.settings_menu_sources), Icons.Default.Explore, destination = SettingsSectionDestination.Inline)
    SettingsCategory.APPEARANCE_GROUP -> SettingsSectionSpec(category, stringResource(R.string.settings_menu_appearance), Icons.Default.Palette, destination = SettingsSectionDestination.Inline)
    SettingsCategory.LIBRARY -> SettingsSectionSpec(category, stringResource(R.string.settings_menu_library), Icons.Default.Sync, destination = SettingsSectionDestination.Inline)
    SettingsCategory.ADVANCED_GROUP -> SettingsSectionSpec(category, stringResource(R.string.settings_advanced), Icons.Default.Build, destination = SettingsSectionDestination.Inline)
    SettingsCategory.ACCOUNT -> SettingsSectionSpec(category, stringResource(R.string.settings_account), Icons.Default.Person, destination = SettingsSectionDestination.Inline)
    SettingsCategory.PROFILES -> SettingsSectionSpec(category, stringResource(R.string.settings_profiles), Icons.Default.People, destination = SettingsSectionDestination.Inline)
    SettingsCategory.WATCH_PARTY -> SettingsSectionSpec(category, stringResource(R.string.party_title), Icons.Rounded.Groups, destination = SettingsSectionDestination.Inline)
    SettingsCategory.APPEARANCE -> SettingsSectionSpec(category, stringResource(R.string.appearance_title), Icons.Default.Palette, destination = SettingsSectionDestination.Inline)
    SettingsCategory.LAYOUT -> SettingsSectionSpec(category, stringResource(R.string.settings_layout), Icons.Default.GridView, destination = SettingsSectionDestination.Inline)
    SettingsCategory.CONTENT_DISCOVERY -> SettingsSectionSpec(category, stringResource(R.string.settings_content_discovery), Icons.Default.Explore, destination = SettingsSectionDestination.Inline)
    SettingsCategory.PLAYBACK -> SettingsSectionSpec(category, stringResource(R.string.settings_playback), Icons.Rounded.PlayArrow, destination = SettingsSectionDestination.Inline)
    SettingsCategory.INTEGRATION -> SettingsSectionSpec(category, stringResource(R.string.settings_integration), Icons.Default.Link, destination = SettingsSectionDestination.Inline)
    SettingsCategory.STREAMING_SERVICES -> SettingsSectionSpec(category, stringResource(R.string.settings_menu_streaming_services), Icons.Default.CloudDownload, destination = SettingsSectionDestination.Inline)
    SettingsCategory.PLUGINS -> SettingsSectionSpec(category, stringResource(R.string.plugin_title), Icons.Default.Build, destination = SettingsSectionDestination.External)
    SettingsCategory.TRACKING -> SettingsSectionSpec(category, stringResource(R.string.settings_tracking_title), Icons.Default.Sync, destination = SettingsSectionDestination.Inline)
    SettingsCategory.ADVANCED -> SettingsSectionSpec(category, stringResource(R.string.settings_advanced), Icons.Default.Build, destination = SettingsSectionDestination.Inline)
    SettingsCategory.ABOUT -> SettingsSectionSpec(category, stringResource(R.string.about_title), Icons.Default.Info, destination = SettingsSectionDestination.Inline)
    SettingsCategory.DEBUG -> SettingsSectionSpec(category, stringResource(R.string.settings_debug), Icons.Default.BugReport, destination = SettingsSectionDestination.Inline)
    SettingsCategory.EXPERIENCE -> SettingsSectionSpec(category, stringResource(R.string.settings_experience), Icons.Default.Tune, destination = SettingsSectionDestination.Inline)
}

@Composable
fun SettingsScreen(
    showBuiltInHeader: Boolean = true,
    initialStreamingServices: Boolean = false,
    onSourceRepairBack: () -> Unit = {},
    onNavigateToAddons: () -> Unit = {},
    onNavigateToPlugins: () -> Unit = {},
    onNavigateToAuthQrSignIn: () -> Unit = {},
    onNavigateToManageProfiles: () -> Unit = {},
    onNavigateToSupportersContributors: () -> Unit = {},
    onNavigateToLicensesAttributions: () -> Unit = {},
    onNavigateToWatchParty: () -> Unit = {},
    onChooseTitle: () -> Unit = {},
    profileViewModel: ProfileSettingsViewModel = hiltViewModel(),
    experienceModeViewModel: ExperienceModeSettingsViewModel = hiltViewModel(),
    partyViewModel: PartyViewModel = hiltViewModel()
) {
    val isPrimaryProfileActive by profileViewModel.isPrimaryProfileActive.collectAsStateWithLifecycle()
    val isWatchPartyAvailable by partyViewModel.party.available.collectAsStateWithLifecycle()
    val experienceModeState by remember(experienceModeViewModel) {
        experienceModeViewModel.mode.map<ExperienceMode?, ExperienceModeLoadState> {
            ExperienceModeLoadState.Loaded(it)
        }
    }.collectAsStateWithLifecycle(initialValue = ExperienceModeLoadState.Loading)
    val loadedExperienceMode = (experienceModeState as? ExperienceModeLoadState.Loaded)?.mode
    val experienceModeLoaded = experienceModeState is ExperienceModeLoadState.Loaded

    if (!experienceModeLoaded) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .browseBackground()
        )
        return
    }

    val isEssentialMode = loadedExperienceMode == ExperienceMode.ESSENTIAL

    val visibleCategories = remember { visibleSettingsCategories() }
    val visibleSections = visibleCategories.map { category -> settingsSectionSpec(category) }
    val availableCategories = remember(isPrimaryProfileActive, isEssentialMode, isWatchPartyAvailable) {
        availableSettingsCategories(isPrimaryProfileActive, isEssentialMode, BuildConfig.IS_DEBUG_BUILD, isWatchPartyAvailable,
            AppFeaturePolicy.pluginsEnabled, BuildConfig.LOCAL_ONLY_BUILD)
    }

    val isRtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val isHorizonStyle = NuvioTheme.settingsUiStyle == SettingsUiStyle.HORIZON
    var selectedCategory by rememberSaveable {
        mutableStateOf(
            if (initialStreamingServices && SettingsCategory.STREAMING_SERVICES in availableCategories)
                SettingsCategory.STREAMING_SERVICES else visibleCategories.first()
        )
    }
    var sourceRepairEntry by rememberSaveable { mutableStateOf(initialStreamingServices) }
    LaunchedEffect(selectedCategory) {
        if (selectedCategory != SettingsCategory.STREAMING_SERVICES) sourceRepairEntry = false
    }
    val selectedRailCategory = settingsRailCategory(selectedCategory)
    var menuReturnCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    val menuReturnCategory = SettingsCategory.entries.firstOrNull { it.name == menuReturnCategoryName }
    val railFocusRequesters = remember(visibleSections) {
        visibleSections.associate { it.category to FocusRequester() }
    }
    val contentFocusRequesters = remember {
        SettingsCategory.entries.associateWith { FocusRequester() }
    }
    val railContainerFocusRequester = remember { FocusRequester() }
    val integrationHubFocusRequester = remember { FocusRequester() }
    val integrationDebridFocusRequester = remember { FocusRequester() }
    val integrationTmdbFocusRequester = remember { FocusRequester() }
    val integrationMdbListFocusRequester = remember { FocusRequester() }
    val integrationAnimeSkipFocusRequester = remember { FocusRequester() }
    var integrationSection by remember { mutableStateOf(IntegrationSettingsSection.Hub) }
    var pendingContentFocusCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    var pendingContentFocusRequestId by remember { mutableLongStateOf(0L) }
    // Saveable so it survives a trip out to one of the screens a category opens. The pane bounces
    // focus back to the rail whenever it gains focus while this is false, so a plain remember made
    // every return from those screens land on the rail rather than where the user had been.
    var allowDetailAutofocus by rememberSaveable {
        mutableStateOf(initialStreamingServices && SettingsCategory.STREAMING_SERVICES in availableCategories)
    }
    var detailHasFocus by remember { mutableStateOf(false) }
    // The rail item that last had focus. Not the same as the selected category: an external
    // category such as tracking never becomes the selected one, and moving along the rail without
    // opening anything does not change it either. Saveable so returning from the sidebar, or from
    // a screen a category opened, comes back to the item the user left from.
    var railFocusCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    val railFocusCategory = railFocusCategoryName
        ?.let { name -> SettingsCategory.entries.firstOrNull { it.name == name } }
        ?.let(::settingsRailCategory)
        // The name surviving is not enough. Which categories the rail shows depends on the profile
        // and on essential mode, so the one that was left can be gone by the time it is returned
        // to. Restoring to it would spend the whole retry window on an item that is not there.
        ?.takeIf { category -> visibleSections.any { it.category == category } }
        ?: selectedRailCategory
    val railListState = rememberLazyListState()
    val railScope = rememberCoroutineScope()

    // The rail is a lazy list, so an item that has scrolled out of view has no attached requester
    // and cannot take focus. Bring it back into view first, then ask, retrying while it composes.
    // Without this, restoring to a scrolled out item silently failed and focus was left to the
    // geometric search, which is how coming back from the sidebar landed on the wrong item.
    var railHadFocus by remember { mutableStateOf(false) }
    var railFocusJob by remember { mutableStateOf<Job?>(null) }
    // The attempt whose fallback handed focus to the rail container, or 0. The container gaining
    // focus is what triggers a restoration, so without this the fallback asks for the same
    // unavailable item again instead of ending the attempt. Numbered rather than a flag so a
    // newer attempt cannot inherit an older one's mark.
    var railFallbackAttempt by remember { mutableLongStateOf(NO_RAIL_FALLBACK) }
    // The category an attempt is currently working towards, so that item can end the attempt when
    // it takes focus by any route. Only that item: cancelling on any other is how an earlier
    // version let the rail's own choice of child kill a restoration and drift away from the user.
    var railRestoringCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    // Identifies an attempt. Cancellation is cooperative, so a stopped attempt can still run as
    // far as its next suspension point, and without this its cleanup would clear state belonging
    // to the attempt that replaced it.
    var railFocusAttempt by remember { mutableLongStateOf(0L) }
    val focusRailCategory: (SettingsCategory) -> Unit = { category ->
        railFocusJob?.cancel()
        railFocusJob = null
        // Cleared here, not only by the attempt that set it. A cancelled attempt is forbidden from
        // clearing it once the number has moved on, and an attempt that lands straight away never
        // sets one, so without this a target could outlive every attempt behind it.
        railRestoringCategory = null
        railFocusAttempt += 1L
        val attempt = railFocusAttempt
        // Try straight away first, without a coroutine: a suspension point before the request
        // leaves a gap for the rail to settle on a child of its own, and that child then records
        // itself as the item to come back to.
        //
        // The rail's own focusRestorer covers the ordinary case, where the item being returned to
        // is still composed and is the one the rail last had focus on. This is for what it cannot
        // do: a target that is off screen and so has no node to restore to, and a target that is
        // not the child the rail last held, such as the category a Back press names. Only those
        // reach the scroll and retry below.
        val landed = railFocusRequesters[category]
            ?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
        if (!landed) {
            // Set before launching, so the attempt advertises its target from the start.
            railRestoringCategory = category
            railFocusJob = railScope.launch {
                try {
                    val index = visibleSections.indexOfFirst { it.category == category }
                    // Only when it is not on screen at all. An item that is even partly on screen
                    // can usually take focus as it is, and scrollToItem would drag it to the start
                    // of the viewport and move the whole rail under the user for nothing.
                    // Visibility is not the same as having an attached requester, which is what
                    // the retry below is for.
                    if (index >= 0 && !railListState.isItemVisible(index)) {
                        runCatching { railListState.scrollToItem(index) }
                    }
                    val deadline =
                        System.nanoTime() + SETTINGS_RAIL_FOCUS_RETRY_WINDOW_MS * 1_000_000L
                    var focused = false
                    while (!focused && attempt == railFocusAttempt && System.nanoTime() < deadline) {
                        focused = railFocusRequesters[category]
                            ?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
                        if (!focused) withFrameNanos { }
                    }
                    // Only when the rail does not already hold focus. If it does, focus is
                    // somewhere sensible in it already, and asking the container again would
                    // neither move anything nor produce the transition that clears the mark.
                    if (!focused && !railHadFocus && attempt == railFocusAttempt) {
                        val handedOver = runCatching {
                            railContainerFocusRequester.requestFocus()
                        }.getOrDefault(false)
                        if (handedOver) railFallbackAttempt = attempt
                    }
                } finally {
                    // Also on cancellation, so a stopped attempt does not leave its target or its
                    // job behind, and only if this is still the current attempt.
                    if (attempt == railFocusAttempt) {
                        railRestoringCategory = null
                        railFocusJob = null
                    }
                }
            }
        }
    }

    val openSettingsCategory: (SettingsCategory) -> Unit = { category ->
        if (category in availableCategories) {
            if (category != SettingsCategory.STREAMING_SERVICES) sourceRepairEntry = false
            railFocusCategoryName = settingsRailCategory(category).name
            if (settingsBackTarget(category) != null) menuReturnCategoryName = category.name
            if (category == SettingsCategory.PLUGINS) {
                allowDetailAutofocus = true
                selectedCategory = SettingsCategory.ADVANCED_GROUP
                onNavigateToPlugins()
            } else {
                if (category == SettingsCategory.INTEGRATION && selectedCategory != category)
                    integrationSection = IntegrationSettingsSection.Hub
                allowDetailAutofocus = true
                selectedCategory = category
                pendingContentFocusCategory = category
                pendingContentFocusRequestId += 1L
            }
        }
    }

    // Back inside the options pane returns to its menu before the rail and then Settings, the
    // way back inside a row returns to the start of that row. Anything the pane declares itself,
    // such as the integrations sub sections, composes later and so is asked first.
    BackHandler(enabled = detailHasFocus || (allowDetailAutofocus && pendingContentFocusCategory != null)) {
        val parent = settingsBackTarget(selectedCategory)
        if (parent != null) {
            menuReturnCategoryName = selectedCategory.name
            openSettingsCategory(parent)
            return@BackHandler
        }
        // Cleared up front rather than after the request. The rail reports its own focus a frame
        // later, and until it does a second quick press would be consumed here again instead of
        // leaving settings. The result of the request is deliberately not read: either way this
        // press was the step back, and with the flag already cleared the next one carries on out.
        detailHasFocus = false
        allowDetailAutofocus = false
        pendingContentFocusCategory = null
        focusRailCategory(railFocusCategory)
    }

    BackHandler(enabled = sourceRepairEntry) { onSourceRepairBack() }

    val focusManager = LocalFocusManager.current

    LaunchedEffect(availableCategories) {
        if (selectedCategory !in availableCategories) {
            selectedCategory = selectedRailCategory.takeIf { it in visibleCategories }
                ?: visibleCategories.first()
        }
    }

    LaunchedEffect(Unit) {
        // Categories such as plugins and addons open a destination of their own, so Settings leaves
        // composition and comes back with nothing asking for the options pane: the rail is simply
        // the first thing able to take focus. Landing there loses the user's place for a trip they
        // did not take through the rail. The saved flag says the pane was where they were, so aim
        // for it and leave the rail to the case where it really was the last thing focused.
        if (allowDetailAutofocus) {
            pendingContentFocusCategory = selectedCategory
            pendingContentFocusRequestId += 1L
        } else {
            runCatching { railContainerFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(pendingContentFocusRequestId, selectedCategory, integrationSection, allowDetailAutofocus) {
        val category = pendingContentFocusCategory ?: return@LaunchedEffect
        if (category != selectedCategory || !allowDetailAutofocus) {
            pendingContentFocusCategory = null
            return@LaunchedEffect
        }
        delay(SETTINGS_DETAIL_FOCUS_DELAY_MS)
        // Asked once per frame until the pane takes focus or the window closes, rather than
        // betting on one fixed delay. The pane is not always laid out when the delay expires,
        // and the fallback below moves by direction, which lands wherever is nearest the rail
        // row the user came from, usually the middle of the options.
        val requester = if (category == SettingsCategory.INTEGRATION) {
            when (integrationSection) {
                IntegrationSettingsSection.Hub -> contentFocusRequesters[category]
                IntegrationSettingsSection.Debrid -> integrationDebridFocusRequester
                IntegrationSettingsSection.Tmdb -> integrationTmdbFocusRequester
                IntegrationSettingsSection.MdbList -> integrationMdbListFocusRequester
                IntegrationSettingsSection.AnimeSkip -> integrationAnimeSkipFocusRequester
            }
        } else contentFocusRequesters[category]
        var requested = false
        val deadline = System.nanoTime() + SETTINGS_DETAIL_FOCUS_RETRY_WINDOW_MS * 1_000_000L
        while (!requested && System.nanoTime() < deadline) {
            requested = requester?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false
            if (!requested) withFrameNanos { }
        }
        if (!requested) {
            focusManager.moveFocus(if (isHorizonStyle) FocusDirection.Down else FocusDirection.Right)
        }
        pendingContentFocusCategory = null
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .browseBackground()
            .padding(
                start = NuvioTheme.spacing.xxl,
                end = NuvioTheme.spacing.xxl,
                top = if (showBuiltInHeader) NuvioTheme.spacing.xl else 68.dp,
                bottom = NuvioTheme.spacing.xl
            )
    ) {
        SettingsWorkspaceSurface(
            modifier = Modifier
                .fillMaxSize()
        ) {

            val onSectionClick: (SettingsSectionSpec) -> Unit = { section ->
                if (section.destination == SettingsSectionDestination.External) {
                    // These have no options of their own to come back to: the rail row is the
                    // whole category, and it is the rail the user is leaving from. Without this
                    // the flag keeps whatever an earlier visit to the pane left in it, and the
                    // return aims at the options of a category that was never opened.
                    allowDetailAutofocus = false
                    when (section.category) {
                        SettingsCategory.ACCOUNT -> onNavigateToAuthQrSignIn()
                        else -> Unit
                    }
                } else {
                    openSettingsCategory(section.category)
                }
            }

            var focusedTabCategory by remember { mutableStateOf<SettingsCategory?>(null) }
            var lastRailFocusChangeMs by remember { mutableLongStateOf(0L) }
            val selectFocusedTab: (SettingsCategory) -> Unit = { category ->
                val destination = settingsCategoryOnRailFocus(selectedCategory, category)
                if (selectedCategory != destination) {
                    if (category == SettingsCategory.INTEGRATION) {
                        integrationSection = IntegrationSettingsSection.Hub
                    }
                    allowDetailAutofocus = false
                    selectedCategory = destination
                }
            }

            LaunchedEffect(focusedTabCategory) {
                val category = focusedTabCategory ?: return@LaunchedEffect
                val now = android.os.SystemClock.uptimeMillis()
                val msSinceLast = now - lastRailFocusChangeMs
                lastRailFocusChangeMs = now
                if (msSinceLast > SETTINGS_TAB_FOCUS_SELECT_DELAY_MS) {
                    selectFocusedTab(category)
                } else {
                    delay(SETTINGS_TAB_FOCUS_SELECT_DELAY_MS)
                    selectFocusedTab(category)
                }
            }

            if (isHorizonStyle) {
                var topBarCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
                var focusedTabBounds by remember { mutableStateOf<Rect?>(null) }
                val density = LocalDensity.current

                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { topBarCoordinates = it }
                    ) {
                        focusedTabBounds?.let { bounds ->
                            val glideSpec = tween<Float>(durationMillis = 250, easing = FastOutSlowInEasing)
                            val pillLeft by animateFloatAsState(bounds.left, glideSpec, label = "pillLeft")
                            val pillTop by animateFloatAsState(bounds.top, glideSpec, label = "pillTop")
                            val pillWidth by animateFloatAsState(bounds.width, glideSpec, label = "pillWidth")
                            val pillHeight by animateFloatAsState(bounds.height, glideSpec, label = "pillHeight")
                            val pillAlpha by animateFloatAsState(
                                targetValue = if (railHadFocus) 1f else 0f,
                                animationSpec = tween(durationMillis = 200),
                                label = "pillAlpha"
                            )
                            Box(
                                modifier = Modifier
                                    .align(AbsoluteAlignment.TopLeft)
                                    .absoluteOffset { IntOffset(pillLeft.roundToInt(), pillTop.roundToInt()) }
                                    .size(
                                        width = with(density) { pillWidth.toDp() },
                                        height = with(density) { pillHeight.toDp() }
                                    )
                                    .graphicsLayer { alpha = pillAlpha }
                                    .clip(RoundedCornerShape(SettingsPillRadius))
                                    .background(NuvioTheme.colors.Secondary)
                            )
                        }
                        LazyRow(
                            state = railListState,
                            modifier = Modifier
                                .focusRequester(railContainerFocusRequester)
                                // Lets the rail resolve its own focus enter to the item that was on it when
                                // it last lost focus. Without this the enter is resolved by stepping on from
                                // whatever holds focus, which lands an item further along and drags the rail
                                // with it. It agrees with focusRailCategory rather than competing with it:
                                // both name the item the rail was left on. It cannot restore an item that is
                                // no longer composed, which is what the retry there is for.
                                .focusRestorer()
                                .fillMaxWidth()
                                .onFocusChanged { state ->
                                    val justGainedFocus = !railHadFocus && state.hasFocus
                                    railHadFocus = state.hasFocus
                                    if (justGainedFocus) {
                                        if (railFallbackAttempt == railFocusAttempt) {
                                            railFallbackAttempt = NO_RAIL_FALLBACK
                                        } else {
                                            focusRailCategory(railFocusCategory)
                                        }
                                    }
                                }
                                .onPreviewKeyEvent { event ->
                                    // The user moving is the one signal that is unambiguously
                                    // theirs, unlike a focus change, which the rail also produces
                                    // on its own. Stop a restoration still retrying.
                                    if (event.type == KeyEventType.KeyDown && event.key.isDirection()) {
                                        // Retired by number as well as cancelled. The loops check the
                                        // attempt number rather than isActive, so bumping it is what
                                        // actually stops them; the cancel is just the quicker of the
                                        // two.
                                        railFocusAttempt += 1L
                                        railFocusJob?.cancel()
                                        railFocusJob = null
                                        railRestoringCategory = null
                                    }
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                        focusedTabCategory?.let(selectFocusedTab)
                                        allowDetailAutofocus = true
                                    }
                                    false
                                },
                            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm, Alignment.CenterHorizontally),
                            contentPadding = PaddingValues(horizontal = NuvioTheme.spacing.md, vertical = NuvioTheme.spacing.xs)
                        ) {
                            itemsIndexed(
                                items = visibleSections,
                                key = { _, section -> section.category }
                            ) { index, section ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (visibleCategories.startsNewGroup(index)) {
                                        SettingsTopBarDivider()
                                    }
                                    SettingsTopBarTab(
                                        title = section.title,
                                        icon = section.icon,
                                        rawIconRes = section.rawIconRes,
                                        isSelected = selectedRailCategory == section.category,
                                        focusRequester = railFocusRequesters[section.category],
                                        onClick = { onSectionClick(section) },
                                        onFocused = {
                                            val restoringTo = railRestoringCategory
                                            if (section.category == restoringTo) {
                                                // Cleared here rather than waiting for the attempt to
                                                // reach its next suspension point. The attempt is left
                                                // running: it ends on its own once the request lands, and
                                                // a directional press stops it early.
                                                railRestoringCategory = null
                                                railFocusCategoryName = section.category.name
                                            } else if (restoringTo == null) {
                                                railFocusCategoryName = section.category.name
                                            }
                                            if (section.destination == SettingsSectionDestination.Inline) {
                                                focusedTabCategory = section.category
                                            }
                                        },
                                        onFocusedTabPositioned = { tabCoordinates ->
                                            topBarCoordinates?.let { container ->
                                                focusedTabBounds = container.localBoundingBoxOf(tabCoordinates, clipBounds = false)
                                            }
                                        },
                                        suppressSelectedVisual = railHadFocus
                                            && focusedTabCategory != null
                                            && focusedTabCategory != section.category
                                    )
                                }
                            }
                        }
                        SettingsHorizontalScrollIndicators(state = railListState)
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .onFocusChanged { state ->
                                detailHasFocus = state.hasFocus
                                if (state.hasFocus && !allowDetailAutofocus) {
                                    focusRailCategory(railFocusCategory)
                                }
                            }
                    ) {
                        SettingsPaneTransition(
                            targetState = SettingsPane(selectedCategory, integrationSection),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxHeight()
                                .widthIn(max = 880.dp)
                                .fillMaxWidth()
                        ) { animatedPane, active ->
                            SettingsDetailPane(
                                selectedCategory = animatedPane.category,
                                activePane = active,
                                onOpenSettingsCategory = openSettingsCategory,
                                isPrimaryProfile = isPrimaryProfileActive,
                                isWatchPartyAvailable = isWatchPartyAvailable,
                                menuReturnCategory = menuReturnCategory,
                                isEssentialMode = isEssentialMode,
                                allowDetailAutofocus = allowDetailAutofocus && active,
                                contentFocusRequesters = contentFocusRequesters,
                                experienceModeViewModel = experienceModeViewModel,
                                integrationSection = animatedPane.integrationSection,
                                onSelectIntegrationSection = { integrationSection = it },
                                integrationHubFocusRequester = integrationHubFocusRequester,
                                integrationDebridFocusRequester = integrationDebridFocusRequester,
                                integrationTmdbFocusRequester = integrationTmdbFocusRequester,
                                integrationMdbListFocusRequester = integrationMdbListFocusRequester,
                                integrationAnimeSkipFocusRequester = integrationAnimeSkipFocusRequester,
                                onNavigateToManageProfiles = onNavigateToManageProfiles,
                                onNavigateToAddons = onNavigateToAddons,
                                onNavigateToPlugins = onNavigateToPlugins,
                                onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
                                onNavigateToSupportersContributors = onNavigateToSupportersContributors,
                                onNavigateToLicensesAttributions = onNavigateToLicensesAttributions,
                                onNavigateToWatchParty = onNavigateToWatchParty,
                                onChooseTitle = onChooseTitle
                            )
                        }
                    }
                }
            } else {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
            ) {
                Box(
                    modifier = Modifier
                        .width(244.dp)
                        .fillMaxHeight()
                ) {
                    LazyColumn(
                        state = railListState,
                        modifier = Modifier
                            .focusRequester(railContainerFocusRequester)
                            // Lets the rail resolve its own focus enter to the item that was on it when
                            // it last lost focus. Without this the enter is resolved by stepping on from
                            // whatever holds focus, which lands an item further along and drags the rail
                            // with it. It agrees with focusRailCategory rather than competing with it:
                            // both name the item the rail was left on. It cannot restore an item that is
                            // no longer composed, which is what the retry there is for.
                            .focusRestorer()
                            .fillMaxSize()
                            .onFocusChanged { state ->
                                val justGainedFocus = !railHadFocus && state.hasFocus
                                railHadFocus = state.hasFocus
                                if (justGainedFocus) {
                                    if (railFallbackAttempt == railFocusAttempt) {
                                        railFallbackAttempt = NO_RAIL_FALLBACK
                                    } else {
                                        focusRailCategory(railFocusCategory)
                                    }
                                }
                            }
                            .onPreviewKeyEvent { event ->
                                // The user moving is the one signal that is unambiguously theirs,
                                // unlike a focus change, which the rail also produces on its own.
                                // Stop a restoration still retrying.
                                if (event.type == KeyEventType.KeyDown && event.key.isDirection()) {
                                    // Retired by number as well as cancelled. The loops check the
                                    // attempt number rather than isActive, so bumping it is what
                                    // actually stops them; the cancel is just the quicker of the
                                    // two.
                                    railFocusAttempt += 1L
                                    railFocusJob?.cancel()
                                    railFocusJob = null
                                    railRestoringCategory = null
                                }
                                val toDetailKey = if (isRtl) Key.DirectionLeft else Key.DirectionRight
                                if (event.type == KeyEventType.KeyDown && event.key == toDetailKey) {
                                    val target = focusedTabCategory?.let {
                                        settingsCategoryOnRailFocus(selectedCategory, it)
                                    }
                                    if (target != null) {
                                        openSettingsCategory(target)
                                        true
                                    } else {
                                        allowDetailAutofocus = true
                                        false
                                    }
                                } else {
                                    false
                                }
                            },
                        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
                    ) {
                        itemsIndexed(
                            items = visibleSections,
                            key = { _, section -> section.category }
                        ) { index, section ->
                            Column {
                                if (visibleCategories.startsNewGroup(index)) {
                                    SettingsRailDivider()
                                }
                                SettingsRailButton(
                                    onFocused = {
                                        val restoringTo = railRestoringCategory
                                        if (section.category == restoringTo) {
                                            // Cleared here rather than waiting for the attempt to
                                            // reach its next suspension point. The attempt is left
                                            // running: it ends on its own once the request lands, and
                                            // a directional press stops it early.
                                            railRestoringCategory = null
                                            railFocusCategoryName = section.category.name
                                        } else if (restoringTo == null) {
                                            railFocusCategoryName = section.category.name
                                        }
                                        if (section.destination == SettingsSectionDestination.Inline) {
                                            focusedTabCategory = section.category
                                        }
                                    },
                                    title = section.title,
                                    icon = section.icon,
                                    rawIconRes = section.rawIconRes,
                                    isSelected = selectedRailCategory == section.category,
                                    focusRequester = railFocusRequesters[section.category],
                                    onClick = { onSectionClick(section) },
                                    suppressSelectedVisual = railHadFocus
                                        && focusedTabCategory != null
                                        && focusedTabCategory != section.category
                                )
                            }
                        }
                    }
                    SettingsVerticalScrollIndicators(state = railListState)
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .onKeyEvent { event ->
                            val toRailKey = if (isRtl) Key.DirectionRight else Key.DirectionLeft
                            if (event.type == KeyEventType.KeyDown && event.key == toRailKey) {
                                val movedLeft = focusManager.moveFocus(if (isRtl) FocusDirection.Right else FocusDirection.Left)
                                if (!movedLeft) {
                                    allowDetailAutofocus = false
                                    focusRailCategory(railFocusCategory)
                                }
                                true
                            } else {
                                false
                            }
                        }
                        .onFocusChanged { state ->
                            detailHasFocus = state.hasFocus
                            if (state.hasFocus && !allowDetailAutofocus) {
                                focusRailCategory(railFocusCategory)
                            }
                        }
                ) {
                    SettingsPaneTransition(
                        targetState = SettingsPane(selectedCategory, integrationSection),
                        modifier = Modifier.fillMaxSize()
                    ) { animatedPane, active ->
                        SettingsDetailPane(
                            selectedCategory = animatedPane.category,
                            activePane = active,
                            onOpenSettingsCategory = openSettingsCategory,
                            isPrimaryProfile = isPrimaryProfileActive,
                            isWatchPartyAvailable = isWatchPartyAvailable,
                            menuReturnCategory = menuReturnCategory,
                            isEssentialMode = isEssentialMode,
                            allowDetailAutofocus = allowDetailAutofocus && active,
                            contentFocusRequesters = contentFocusRequesters,
                            experienceModeViewModel = experienceModeViewModel,
                            integrationSection = animatedPane.integrationSection,
                            onSelectIntegrationSection = { integrationSection = it },
                            integrationHubFocusRequester = integrationHubFocusRequester,
                            integrationDebridFocusRequester = integrationDebridFocusRequester,
                            integrationTmdbFocusRequester = integrationTmdbFocusRequester,
                            integrationMdbListFocusRequester = integrationMdbListFocusRequester,
                            integrationAnimeSkipFocusRequester = integrationAnimeSkipFocusRequester,
                            onNavigateToManageProfiles = onNavigateToManageProfiles,
                            onNavigateToAddons = onNavigateToAddons,
                            onNavigateToPlugins = onNavigateToPlugins,
                            onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
                            onNavigateToSupportersContributors = onNavigateToSupportersContributors,
                            onNavigateToLicensesAttributions = onNavigateToLicensesAttributions,
                            onNavigateToWatchParty = onNavigateToWatchParty,
                            onChooseTitle = onChooseTitle
                        )
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun SettingsDetailPane(
    selectedCategory: SettingsCategory,
    activePane: Boolean,
    onOpenSettingsCategory: (SettingsCategory) -> Unit,
    isPrimaryProfile: Boolean,
    isWatchPartyAvailable: Boolean,
    menuReturnCategory: SettingsCategory?,
    isEssentialMode: Boolean,
    allowDetailAutofocus: Boolean,
    contentFocusRequesters: Map<SettingsCategory, FocusRequester>,
    experienceModeViewModel: ExperienceModeSettingsViewModel,
    integrationSection: IntegrationSettingsSection,
    onSelectIntegrationSection: (IntegrationSettingsSection) -> Unit,
    integrationHubFocusRequester: FocusRequester,
    integrationDebridFocusRequester: FocusRequester,
    integrationTmdbFocusRequester: FocusRequester,
    integrationMdbListFocusRequester: FocusRequester,
    integrationAnimeSkipFocusRequester: FocusRequester,
    onNavigateToManageProfiles: () -> Unit,
    onNavigateToAddons: () -> Unit,
    onNavigateToPlugins: () -> Unit,
    onNavigateToAuthQrSignIn: () -> Unit,
    onNavigateToSupportersContributors: () -> Unit,
    onNavigateToLicensesAttributions: () -> Unit,
    onNavigateToWatchParty: () -> Unit,
    onChooseTitle: () -> Unit
) {
    if (selectedCategory !in availableSettingsCategories(isPrimaryProfile, isEssentialMode,
            BuildConfig.IS_DEBUG_BUILD, isWatchPartyAvailable, AppFeaturePolicy.pluginsEnabled, BuildConfig.LOCAL_ONLY_BUILD)) return
    when (selectedCategory) {
        SettingsCategory.ACCOUNTS, SettingsCategory.APP, SettingsCategory.ADVANCED_GROUP -> SettingsMenuContent(
            category = selectedCategory,
            entries = settingsSubcategories(selectedCategory, isPrimaryProfile, isEssentialMode,
                BuildConfig.IS_DEBUG_BUILD, isWatchPartyAvailable, AppFeaturePolicy.pluginsEnabled, BuildConfig.LOCAL_ONLY_BUILD),
            preferredFocusCategory = menuReturnCategory,
            initialFocusRequester = contentFocusRequesters[selectedCategory].takeIf { allowDetailAutofocus },
            onOpen = onOpenSettingsCategory,
            onChooseTitle = onChooseTitle
        )
        SettingsCategory.LIBRARY -> TrackingSettingsContent(
            initialFocusRequester = contentFocusRequesters[SettingsCategory.LIBRARY].takeIf { allowDetailAutofocus }
        )
        SettingsCategory.STREAMING_SERVICES -> DebridSettingsContent(
            initialFocusRequester = contentFocusRequesters[SettingsCategory.STREAMING_SERVICES].takeIf { allowDetailAutofocus },
            showAdvancedOptions = false
        )
        SettingsCategory.PLUGINS, SettingsCategory.SOURCES, SettingsCategory.APPEARANCE_GROUP,
        SettingsCategory.EXPERIENCE -> Unit
        SettingsCategory.PROFILES -> ProfileSettingsContent(
            onManageProfiles = onNavigateToManageProfiles,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.PROFILES]
            } else {
                null
            }
        )
        SettingsCategory.WATCH_PARTY -> PartySettingsContent(
            onOpen = onNavigateToWatchParty,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.WATCH_PARTY]
            } else {
                null
            }
        )
        SettingsCategory.APPEARANCE -> ThemeSettingsContent(
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.APPEARANCE]
            } else {
                null
            }
        )
        SettingsCategory.LAYOUT -> LayoutSettingsContent(
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.LAYOUT]
            } else {
                null
            }
        )
        SettingsCategory.PLAYBACK -> PlaybackSettingsContent(
            initialFocusRequester = contentFocusRequesters[SettingsCategory.PLAYBACK].takeIf { allowDetailAutofocus }
        )
        SettingsCategory.ADVANCED -> AdvancedSettingsContent(
            initialFocusRequester = contentFocusRequesters[SettingsCategory.ADVANCED].takeIf { allowDetailAutofocus },
            experienceModeViewModel = experienceModeViewModel,
            isEssentialMode = isEssentialMode
        )
        SettingsCategory.INTEGRATION -> IntegrationSettingsContent(
            selectedSection = integrationSection,
            activePane = activePane,
            onSelectSection = onSelectIntegrationSection,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.INTEGRATION]
            } else {
                null
            },
            hubFocusRequester = integrationHubFocusRequester,
            debridFocusRequester = integrationDebridFocusRequester,
            tmdbFocusRequester = integrationTmdbFocusRequester,
            mdbListFocusRequester = integrationMdbListFocusRequester,
            animeSkipFocusRequester = integrationAnimeSkipFocusRequester,
            autoFocusEnabled = allowDetailAutofocus
        )
        SettingsCategory.ABOUT -> AboutSettingsContent(
            onNavigateToSupportersContributors = onNavigateToSupportersContributors,
            onNavigateToLicensesAttributions = onNavigateToLicensesAttributions,
            showAppControls = false,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.ABOUT]
            } else {
                null
            }
        )
        SettingsCategory.CONTENT_DISCOVERY -> ContentDiscoverySettingsContent(
            activePane = activePane,
            onNavigateToAddons = onNavigateToAddons,
            onNavigateToPlugins = onNavigateToPlugins,
            showPlugins = false,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.CONTENT_DISCOVERY]
            } else {
                null
            }
        )
        SettingsCategory.ACCOUNT -> AccountSettingsInline(
            onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
            onManageProfiles = onNavigateToManageProfiles,
            onOpenTracking = { onOpenSettingsCategory(SettingsCategory.TRACKING) },
            onOpenIntegrations = { onOpenSettingsCategory(SettingsCategory.INTEGRATION) },
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.ACCOUNT]
            } else {
                null
            }
        )
        SettingsCategory.TRACKING -> TrackingSettingsContent(
            showAdvancedOptions = false,
            initialFocusRequester = if (allowDetailAutofocus) {
                contentFocusRequesters[SettingsCategory.TRACKING]
            } else {
                null
            }
        )
        SettingsCategory.DEBUG -> DebugSettingsContent()
    }
}

@Composable
private fun AccountSettingsInline(
    onNavigateToAuthQrSignIn: () -> Unit,
    onManageProfiles: () -> Unit,
    onOpenTracking: () -> Unit,
    onOpenIntegrations: () -> Unit,
    initialFocusRequester: FocusRequester?
) {

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        SettingsDetailHeader(
            title = stringResource(if (BuildConfig.LOCAL_ONLY_BUILD) R.string.syclop_local_profile_title else R.string.settings_account),
            subtitle = stringResource(if (BuildConfig.LOCAL_ONLY_BUILD) R.string.syclop_local_account_subtitle else R.string.settings_account_section_subtitle)
        )
        SettingsGroupCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (BuildConfig.LOCAL_ONLY_BUILD) {
                com.nuvio.tv.ui.screens.account.SyclopLocalAccountSettingsContent(
                    initialFocusRequester, onManageProfiles, onOpenTracking, onOpenIntegrations
                )
            } else {
                val accountViewModel: com.nuvio.tv.ui.screens.account.AccountViewModel = hiltViewModel()
                val accountUiState by accountViewModel.uiState.collectAsStateWithLifecycle()
                com.nuvio.tv.ui.screens.account.AccountSettingsContent(
                    uiState = accountUiState,
                    viewModel = accountViewModel,
                    onNavigateToAuthQrSignIn = onNavigateToAuthQrSignIn,
                    initialFocusRequester = initialFocusRequester
                )
            }
        }
    }
}

@Composable
private fun IntegrationSettingsContent(
    selectedSection: IntegrationSettingsSection,
    activePane: Boolean,
    onSelectSection: (IntegrationSettingsSection) -> Unit,
    initialFocusRequester: FocusRequester?,
    hubFocusRequester: FocusRequester,
    debridFocusRequester: FocusRequester,
    tmdbFocusRequester: FocusRequester,
    mdbListFocusRequester: FocusRequester,
    animeSkipFocusRequester: FocusRequester,
    autoFocusEnabled: Boolean
) {
    BackHandler(enabled = activePane && selectedSection != IntegrationSettingsSection.Hub) {
        onSelectSection(IntegrationSettingsSection.Hub)
    }
    val hubEntryFocusRequester = initialFocusRequester ?: hubFocusRequester

    LaunchedEffect(selectedSection, autoFocusEnabled) {
        if (!autoFocusEnabled) return@LaunchedEffect
        val requester = when (selectedSection) {
            IntegrationSettingsSection.Hub -> hubEntryFocusRequester
            IntegrationSettingsSection.Debrid -> debridFocusRequester
            IntegrationSettingsSection.Tmdb -> tmdbFocusRequester
            IntegrationSettingsSection.MdbList -> mdbListFocusRequester
            IntegrationSettingsSection.AnimeSkip -> animeSkipFocusRequester
        }
        runCatching { requester.requestFocus() }
    }

    when (selectedSection) {
        IntegrationSettingsSection.Hub -> {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                SettingsDetailHeader(
                    title = stringResource(R.string.settings_integrations_section),
                    subtitle = stringResource(R.string.settings_integrations_section_subtitle)
                )

                SettingsGroupCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    val integrationHubState = rememberLazyListState()
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = integrationHubState,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            item(key = "integration_hub_debrid") {
                                SettingsActionRow(
                                    title = stringResource(R.string.settings_menu_debrid_preferences),
                                    subtitle = stringResource(R.string.settings_debrid_subtitle),
                                    leadingIcon = Icons.Default.CloudDownload,
                                    onClick = { onSelectSection(IntegrationSettingsSection.Debrid) },
                                    modifier = Modifier.focusRequester(hubEntryFocusRequester)
                                )
                            }
                            item(key = "integration_hub_tmdb") {
                                SettingsActionRow(
                                    title = "TMDB",
                                    subtitle = stringResource(R.string.settings_tmdb_subtitle),
                                    leadingRawIconRes = R.raw.mdblist_tmdb,
                                    onClick = { onSelectSection(IntegrationSettingsSection.Tmdb) }
                                )
                            }
                            item(key = "integration_hub_mdblist") {
                                SettingsActionRow(
                                    title = stringResource(R.string.mdblist_title),
                                    subtitle = stringResource(R.string.settings_mdblist_subtitle),
                                    leadingRawIconRes = R.raw.mdblist_logo,
                                    onClick = { onSelectSection(IntegrationSettingsSection.MdbList) }
                                )
                            }
                            item(key = "integration_hub_animeskip") {
                                SettingsActionRow(
                                    title = "Anime-Skip",
                                    subtitle = stringResource(R.string.settings_animeskip_subtitle),
                                    leadingIcon = Icons.Default.FastForward,
                                    onClick = { onSelectSection(IntegrationSettingsSection.AnimeSkip) }
                                )
                            }
                        }
                        SettingsVerticalScrollIndicators(state = integrationHubState)
                    }
                }
            }
        }

        IntegrationSettingsSection.Debrid -> {
            DebridSettingsContent(
                initialFocusRequester = debridFocusRequester.takeIf { autoFocusEnabled }
            )
        }

        IntegrationSettingsSection.Tmdb -> {
            TmdbSettingsContent(
                initialFocusRequester = tmdbFocusRequester.takeIf { autoFocusEnabled }
            )
        }

        IntegrationSettingsSection.MdbList -> {
            MDBListSettingsContent(
                initialFocusRequester = mdbListFocusRequester.takeIf { autoFocusEnabled }
            )
        }

        IntegrationSettingsSection.AnimeSkip -> {
            AnimeSkipSettingsContent(
                initialFocusRequester = animeSkipFocusRequester.takeIf { autoFocusEnabled }
            )
        }
    }
}

/**
 * Whether the item at [index] is on screen at all. Used to decide whether the rail has to be
 * scrolled before an item can be reached, not whether the item can take focus: being listed here
 * does not promise an attached requester, which is what the retry after the scroll is for.
 */
private fun LazyListState.isItemVisible(index: Int): Boolean =
    layoutInfo.visibleItemsInfo.any { it.index == index }

/** Whether [this] is one of the directional keys, so a press of it means the user is moving. */
private fun Key.isDirection(): Boolean =
    this == Key.DirectionUp ||
        this == Key.DirectionDown ||
        this == Key.DirectionLeft ||
        this == Key.DirectionRight
