package com.nuvio.tv.ui.screens.stream

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.domain.model.SourceProviderOutcome
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.screens.player.EpisodesSidePanel
import com.nuvio.tv.ui.screens.player.PlayerUiState
import com.nuvio.tv.ui.screens.player.StreamSourcesSidePanel
import com.nuvio.tv.ui.theme.NuvioTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real TV menus, synthetic provider states, ordinary D-pad activation, no account or playback. */
@RunWith(AndroidJUnit4::class)
class SelectiveProviderRetryTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private enum class Menu { TITLE, CURRENT, EPISODE }
    private data class Ui(val rows: List<Stream>, val diagnostic: SourceSearchDiagnostics,
        val retrying: Boolean = false, val expired: Boolean = false, val hidden: Int = 0, val settled: Boolean = true, val providerStatus: SourceChipStatus = SourceChipStatus.SUCCESS)
    private class Actions { var retries = 0; var refreshes = 0; var settings = 0; val selected = mutableListOf<Stream>() }

    @Test fun titleSelectiveRetryRetainsRowsFocusAndFilterWithoutAutoplay() = retryFlow(Menu.TITLE)
    @Test fun currentPlayerSelectiveRetryRetainsRowsFocusAndPlayback() = retryFlow(Menu.CURRENT)
    @Test fun nextEpisodeSelectiveRetryRetainsRowsFocusAndPlayback() = retryFlow(Menu.EPISODE)

    @Test fun titleSourceRemainsSelectableWhileRetryIsPending() = chooseSourceDuringRetry(Menu.TITLE)
    @Test fun currentPlayerSourceRemainsSelectableWhileRetryIsPending() = chooseSourceDuringRetry(Menu.CURRENT)
    @Test fun nextEpisodeSourceRemainsSelectableWhileRetryIsPending() = chooseSourceDuringRetry(Menu.EPISODE)

    @Test fun emptyTitleRetryFocusesTheFirstRecoveredSource() = emptyRetryFlow(Menu.TITLE)
    @Test fun emptyCurrentPlayerRetryFocusesTheFirstRecoveredSource() = emptyRetryFlow(Menu.CURRENT)
    @Test fun emptyNextEpisodeRetryFocusesTheFirstRecoveredSource() = emptyRetryFlow(Menu.EPISODE)
    @Test fun emptyRetryDoesNotTakeFocusFromAnIntentionallyChosenControl() = emptyRetryFlow(Menu.CURRENT, moveToRefresh = true)

    private fun retryFlow(menu: Menu) {
        val chosenName = "Choisi – 選んだソース"
        val targetEpisode = if (menu == Menu.EPISODE) 3 else 2
        val chosen = source(chosenName, 'a', episode = targetEpisode)
        val ui = mutableStateOf(Ui(listOf(chosen), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE)))
        val actions = show(menu, ui)
        compose.onNodeWithText(chosenName).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        val retryLabel = label(R.string.source_retry_failed_providers)
        compose.onNodeWithText(retryLabel).assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText(label(R.string.source_refresh_all)).assertIsDisplayed()
        if (menu == Menu.CURRENT) capture("selective-current-ready")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(1, actions.retries)
            assertEquals(listOf(chosen), ui.value.rows)
            ui.value = ui.value.copy(retrying = true, diagnostic = diagnostic(SourceProviderStatus.RUNNING))
        }
        val retrying = compose.onNodeWithText(label(R.string.source_retrying_failed_providers))
        retrying.assertIsDisplayed().assertIsFocused().assertIsNotEnabled()
        compose.onNodeWithText(chosenName).assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, actions.retries); assertEquals(0, actions.refreshes) }
        capture("selective-${menu.name.lowercase()}-retry")
        compose.runOnIdle {
            val arrivals = List(12) { index -> source("Arriving source $index", 'b', episode = targetEpisode).copy(fileIdx = index) }
            ui.value = ui.value.copy(rows = arrivals + chosen, retrying = false,
                diagnostic = diagnostic(SourceProviderStatus.SUCCEEDED))
        }
        compose.onNodeWithText(chosenName).assertIsDisplayed().assertIsFocused()
        compose.runOnIdle {
            assertEquals(emptyList<Stream>(), actions.selected)
            assertEquals(0, actions.refreshes)
        }
        capture("selective-${menu.name.lowercase()}-recovered")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(chosen), actions.selected); assertEquals(0, actions.refreshes) }
    }

    private fun chooseSourceDuringRetry(menu: Menu) {
        val rowName = "Available during pending retry"
        val original = source(rowName, 'c', episode = if (menu == Menu.EPISODE) 3 else 2)
        val ui = mutableStateOf(Ui(listOf(original), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE)))
        val actions = show(menu, ui)
        compose.onNodeWithText(rowName).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(1, actions.retries)
            assertEquals(emptyList<Stream>(), actions.selected)
            ui.value = ui.value.copy(retrying = true, diagnostic = diagnostic(SourceProviderStatus.RUNNING))
        }
        compose.onNodeWithText(label(R.string.source_retrying_failed_providers))
            .assertIsDisplayed().assertIsFocused().assertIsNotEnabled()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(rowName).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(listOf(original), actions.selected)
            assertEquals(1, actions.retries)
            assertEquals(0, actions.refreshes)
            assertEquals(true, ui.value.retrying)
        }
    }

    private fun emptyRetryFlow(menu: Menu, moveToRefresh: Boolean = false) {
        val ui = mutableStateOf(Ui(emptyList(), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE),
            providerStatus = SourceChipStatus.ERROR))
        val actions = show(menu, ui)
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            assertEquals(1, actions.retries)
            ui.value = ui.value.copy(retrying = true, settled = false,
                diagnostic = diagnostic(SourceProviderStatus.RUNNING), providerStatus = SourceChipStatus.LOADING)
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(label(R.string.source_retrying_failed_providers))
            .assertIsDisplayed().assertIsFocused().assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.stream_finding_source)).assertDoesNotExist()
        if (moveToRefresh) {
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithText(label(R.string.source_refresh_all)).assertIsFocused()
        }
        val recoveredName = "First recovered source"
        val recovered = source(recoveredName, 'd', episode = if (menu == Menu.EPISODE) 3 else 2)
        compose.runOnIdle {
            ui.value = ui.value.copy(rows = listOf(recovered), retrying = false, settled = true,
                diagnostic = diagnostic(SourceProviderStatus.SUCCEEDED), providerStatus = SourceChipStatus.SUCCESS)
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(recoveredName).assertIsDisplayed()
        if (moveToRefresh) {
            compose.onNodeWithText(label(R.string.source_refresh_all)).assertIsFocused()
        } else {
            compose.onNodeWithText(recoveredName).assertIsFocused()
            compose.runOnIdle { assertEquals(emptyList<Stream>(), actions.selected) }
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        }
        compose.runOnIdle {
            assertEquals(if (moveToRefresh) emptyList<Stream>() else listOf(recovered), actions.selected)
            assertEquals(1, actions.retries)
            assertEquals(0, actions.refreshes)
        }
    }

    @Test fun pendingSlowProviderKeepsRowsUsableAndDefersRetryUntilDiscoverySettles() {
        val rowName = "Available while another provider searches"
        val row = source(rowName, 'a')
        val ui = mutableStateOf(Ui(listOf(row), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE), settled = false))
        val actions = show(Menu.CURRENT, ui)
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.source_retry_wait_for_search)).assertIsDisplayed()
        compose.onNodeWithText(rowName).assertIsFocused()
        compose.runOnIdle { assertEquals(0, actions.retries); ui.value = ui.value.copy(settled = true) }
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertIsDisplayed()
        compose.onNodeWithText(rowName).assertIsFocused()
    }

    @Test fun unidentifiedTitleFailureOffersExplicitRefreshAllAndKeepsRowsUsable() {
        val row = source("Available source", 'a')
        val ui = mutableStateOf(Ui(listOf(row), SourceSearchDiagnostics(providers = 1, failed = 1, complete = true)))
        val actions = show(Menu.TITLE, ui)
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.source_provider_unidentified)).assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText(label(R.string.source_refresh_all)).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, actions.refreshes); assertEquals(0, actions.retries) }
    }

    @Test fun cooldownPlayerFailureHasNoRetryRequestAndKeepsTheAvailableSourceSelectable() {
        val rowName = "Available during cooldown"
        val row = source(rowName, 'a')
        val limited = diagnostic(SourceProviderStatus.RATE_LIMITED).copy(providerOutcomes = listOf(
            SourceProviderOutcome("fixture", SourceProviderStatus.RATE_LIMITED, System.currentTimeMillis() + 60_000)))
        val ui = mutableStateOf(Ui(listOf(row), limited))
        val actions = show(Menu.CURRENT, ui)
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.source_provider_cooldown)).assertIsDisplayed()
        compose.onNodeWithText(rowName).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(row), actions.selected); assertEquals(0, actions.retries) }
        capture("selective-current-cooldown")
    }

    @Test fun accountFailureInEpisodeMenuOpensSetupWithoutRefreshingOrChangingPlayback() {
        val rowName = "Available episode source"
        val row = source(rowName, 'a', episode = 3)
        val ui = mutableStateOf(Ui(listOf(row), diagnostic(SourceProviderStatus.ACCOUNT_ERROR)))
        val actions = show(Menu.EPISODE, ui)
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.update_open_settings))
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, actions.settings); assertEquals(0, actions.retries); assertEquals(0, actions.refreshes) }
        compose.onNodeWithText(rowName).assertIsDisplayed()
    }

    @Test fun hiddenEpisodeSourcesOfferReviewFiltersBeforeAnotherRequest() {
        val ui = mutableStateOf(Ui(emptyList(), diagnostic(SourceProviderStatus.SUCCEEDED), hidden = 3))
        val actions = show(Menu.EPISODE, ui)
        compose.onNodeWithText(label(R.string.stream_review_filters)).assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertDoesNotExist()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, actions.settings); assertEquals(0, actions.retries); assertEquals(0, actions.refreshes) }
    }

    @Test fun expiredRetryExplainsRefreshAllWithoutAnEnabledDeadRetry() {
        val rowName = "Retained source"
        val row = source(rowName, 'a')
        val ui = mutableStateOf(Ui(listOf(row), diagnostic(SourceProviderStatus.TEMPORARY_FAILURE)))
        val actions = show(Menu.TITLE, ui)
        compose.onNodeWithText(rowName).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, actions.retries); ui.value = ui.value.copy(retrying = true) }
        compose.onNodeWithText(label(R.string.source_retrying_failed_providers)).assertIsFocused().assertIsNotEnabled()
        compose.runOnIdle { ui.value = ui.value.copy(retrying = false, expired = true) }
        compose.onNodeWithText(rowName).assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText(label(R.string.source_retry_session_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.source_retry_failed_providers)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, actions.retries); assertEquals(0, actions.refreshes) }
    }

    private fun show(menu: Menu, ui: MutableState<Ui>): Actions {
        val actions = Actions()
        compose.setContent {
            NuvioTheme {
                val state = ui.value
                val chips = listOf(SourceChipItem("Fixture", state.providerStatus))
                val availableAddons = if (state.rows.isEmpty()) emptyList() else listOf("Fixture")
                if (menu == Menu.TITLE) {
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(0.34f))
                        RightStreamSection(
                            isLoading = false, error = null, searchDiagnostics = listOf(state.diagnostic),
                            streams = state.rows, availableAddons = availableAddons, sourceChips = chips,
                            selectedAddonFilter = "Fixture", showFileSizeBadges = false, showAddonLogo = false,
                            badgePlacement = StreamBadgePlacement.BOTTOM, onAddonFilterSelected = {},
                            onRefresh = { actions.refreshes++ }, sharedStream = null, partySource = null,
                            onSharedStreamSelected = {}, onStreamSelected = { row, _, _ -> actions.selected += row },
                            focusedStreamIndex = 0, shouldRestoreFocusedStream = false,
                            onRestoreFocusedStreamHandled = {}, onRetry = { actions.retries++ }, hazeState = null,
                            isRetryingFailedProviders = state.retrying, searchSettled = state.settled,
                            retrySessionUnavailable = state.expired, hiddenByPreferencesCount = state.hidden,
                            onReviewFilters = { actions.settings++ }, onOpenSettings = { actions.settings++ },
                            modifier = Modifier.weight(0.66f).fillMaxHeight()
                        )
                    }
                } else {
                    val player = PlayerUiState(title = "Fixture – 冬の物語", contentName = "Fixture – 冬の物語", contentType = "series",
                        currentSeason = 1, currentEpisode = 2, currentStreamUrl = "https://fixture.invalid/playing.mp4",
                        showEpisodeStreams = menu == Menu.EPISODE, episodeStreamsSeason = 1, episodeStreamsEpisode = 3,
                        episodeStreamsTitle = "次のエピソード", sourceAllStreams = state.rows, sourceFilteredStreams = state.rows,
                        sourceAvailableAddons = availableAddons, sourceSelectedAddonFilter = "Fixture", sourceChips = chips,
                        sourceSearchDiagnostics = listOf(state.diagnostic), sourceIsRetryingFailedProviders = state.retrying, sourceSearchSettled = state.settled,
                        sourceRetrySessionUnavailable = state.expired, sourceHiddenByPreferencesCount = state.hidden,
                        episodeAllStreams = state.rows, episodeFilteredStreams = state.rows, episodeAvailableAddons = availableAddons,
                        episodeSelectedAddonFilter = "Fixture", episodeSourceChips = chips,
                        episodeSearchDiagnostics = listOf(state.diagnostic), episodeIsRetryingFailedProviders = state.retrying, episodeSearchSettled = state.settled,
                        episodeRetrySessionUnavailable = state.expired, episodeHiddenByPreferencesCount = state.hidden,
                        showFileSizeBadges = false, showAddonLogo = false)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                        if (menu == Menu.EPISODE) EpisodesSidePanel(player, remember { FocusRequester() }, remember { FocusRequester() },
                            onClose = {}, onBackToEpisodes = {}, onReloadEpisodeStreams = { actions.refreshes++ },
                            onRetryFailedProviders = { actions.retries++ }, onSeasonSelected = {}, onAddonFilterSelected = {},
                            onEpisodeSelected = {}, onStreamSelected = { actions.selected += it }, onOpenSettings = { actions.settings++ },
                            onReviewFilters = { actions.settings++ })
                        else StreamSourcesSidePanel(player, remember { FocusRequester() }, onClose = {}, onReload = { actions.refreshes++ },
                            onRetryFailedProviders = { actions.retries++ }, onAddonFilterSelected = {},
                            onStreamSelected = { actions.selected += it }, onOpenSettings = { actions.settings++ },
                            onReviewFilters = { actions.settings++ })
                    }
                }
            }
        }
        return actions
    }

    private fun diagnostic(status: SourceProviderStatus) = SourceSearchDiagnostics(providers = 1,
        completed = if (status == SourceProviderStatus.RUNNING) 0 else 1,
        failed = if (status in listOf(SourceProviderStatus.TEMPORARY_FAILURE, SourceProviderStatus.RATE_LIMITED,
            SourceProviderStatus.ACCOUNT_ERROR)) 1 else 0, complete = status != SourceProviderStatus.RUNNING,
        providerOutcomes = listOf(SourceProviderOutcome("fixture", status)))
    private fun source(name: String, hash: Char, episode: Int = 2) = Stream(name,
        "Fixture.Show.S01E${episode.toString().padStart(2, '0')}.mkv", null, null, null,
        hash.toString().repeat(40), null, null, null, "Fixture", null)
    private fun label(id: Int) = instrumentation.targetContext.getString(id)
    private fun capture(name: String) {
        compose.waitForIdle()
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.getExternalFilesDir(null)!!, "$name.png").outputStream().use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        screenshot.recycle()
    }
}
