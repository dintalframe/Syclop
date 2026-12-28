package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DirectDebridFailure
import com.nuvio.tv.core.debrid.DirectDebridFailureReason
import com.nuvio.tv.core.player.automaticSourceIdentity
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real panel actions with synthetic resolver outcomes and no account or player work. */
@RunWith(AndroidJUnit4::class)
class PlayerSourceRecoveryTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun currentSourcesChooseDifferentFileWithoutLaunchingItAndKeepFocusAfterReranking() = chooseAlternative(false)
    @Test fun episodeSourcesChooseDifferentFileWithoutLaunchingItAndKeepFocusAfterReranking() = chooseAlternative(true)
    @Test fun currentSourcesOfferDiscoveryThenAnUnseenProgressiveAlternate() = progressiveAlternative(false)
    @Test fun episodeSourcesExcludeExhaustedAttemptsAndOfferAnUnseenProgressiveAlternate() = progressiveAlternative(true)
    @Test fun currentSourcesRejectedAccountOffersSettingsWithoutChangingPlaybackOrRows() = openSettings(false)
    @Test fun episodeSourcesMissingAccountOffersSettingsWithoutChangingPlaybackOrRows() = openSettings(true)
    @Test fun currentSourcesArePlayableAndRetryIsOnePressUpAfterAnInterruptedSearch() = interrupted(false)
    @Test fun episodeSourcesArePlayableAndRetryIsOnePressUpAfterAnInterruptedSearch() = interrupted(true)
    @Test fun currentSourceKeepsFocusAfterLargeBatchArrives() = updateRows(episode = false, remove = false)
    @Test fun episodeSourceKeepsFocusAfterLargeBatchArrives() = updateRows(episode = true, remove = false)
    @Test fun currentSourceRemovalFocusesTheNeighborWithoutStartingIt() = updateRows(episode = false, remove = true)
    @Test fun episodeSourceRemovalFocusesTheNeighborWithoutStartingIt() = updateRows(episode = true, remove = true)
    @Test fun currentSourceRemovalLeavesFocusOnTheChosenFilter() = removeWhileFiltering(false)
    @Test fun episodeSourceRemovalLeavesFocusOnTheChosenFilter() = removeWhileFiltering(true)

    private fun removeWhileFiltering(episode: Boolean) {
        val first = source("First result", 'a')
        val next = source("Next result", 'b')
        fun loaded(rows: List<Stream>) = state(rows, first, episode).copy(
            sourceResolutionFailure = null, episodeResolutionFailure = null,
            sourceFailedStreamKey = null, episodeFailedStreamKey = null)
        val ui = mutableStateOf(loaded(listOf(first, next)))
        show(ui, episode)
        compose.onNodeWithText("First result").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        val filter = compose.onNodeWithText(label(R.string.stream_filter_all))
        filter.assertIsFocused()
        compose.runOnIdle { ui.value = loaded(listOf(next)) }
        compose.onNodeWithText("Next result").assertIsDisplayed()
        filter.assertIsFocused()
    }

    private fun updateRows(episode: Boolean, remove: Boolean) {
        val first = source("First result", 'a')
        val chosen = source("Chosen source", 'b')
        val next = source("Next result", 'c')
        val initial = listOf(first, chosen, next)
        fun loaded(rows: List<Stream>) = state(rows, first, episode).copy(
            sourceResolutionFailure = null, episodeResolutionFailure = null,
            sourceFailedStreamKey = null, episodeFailedStreamKey = null)
        val ui = mutableStateOf(loaded(initial))
        val selections = mutableListOf<Stream>()
        show(ui, episode, onSelected = { selections += it })
        compose.onNodeWithText("First result").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Chosen source").assertIsFocused()
        compose.runOnIdle {
            val rows = if (remove) listOf(first, next) else List(25) { index ->
                source("Later result $index", 'd').copy(fileIdx = index)
            } + initial
            ui.value = loaded(rows)
        }
        val expected = if (remove) next else chosen
        compose.onNodeWithText(expected.name!!).assertIsDisplayed().assertIsFocused()
        compose.runOnIdle { assertEquals(emptyList<Stream>(), selections) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(expected), selections) }
        if (remove) {
            compose.runOnIdle { ui.value = loaded(listOf(first)) }
            compose.onNodeWithText("First result").assertIsDisplayed().assertIsFocused()
            compose.runOnIdle { assertEquals(listOf(next), selections) }
        }
    }

    private fun interrupted(episode: Boolean) {
        val first = source("Available result", 'a')
        val diagnostic = "Fixture provider request failed with internal code 42"
        val state = mutableStateOf(state(listOf(first), first, episode).copy(
            episodeResolutionFailure = null, sourceResolutionFailure = null,
            sourceStreamsError = diagnostic.takeUnless { episode },
            episodeStreamsError = diagnostic.takeIf { episode }
        ))
        val selections = mutableListOf<Stream>()
        var retries = 0
        show(state, episode, onSelected = { selections += it }, onReload = { retries++ })
        compose.onNodeWithText("Available result").assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText(diagnostic).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.source_search_interrupted)).assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(first), selections) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText(label(R.string.source_refresh_all)).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun arrivingEpisodeSourcesLeaveFocusOnTheBackButton() {
        val first = source("New episode source", 'a')
        val state = mutableStateOf(state(emptyList(), first, episode = true).copy(
            episodeResolutionFailure = null, isLoadingEpisodeStreams = true))
        // The loading indicator keeps animating until the provider completes.
        compose.mainClock.autoAdvance = false
        show(state, episode = true)
        compose.mainClock.advanceTimeBy(400)
        val back = compose.onNodeWithText(label(R.string.episodes_panel_back))
        back.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.mainClock.advanceTimeByFrame()
        back.assertIsFocused()
        compose.runOnIdle {
            state.value = state.value.copy(episodeAllStreams = listOf(first),
                episodeFilteredStreams = listOf(first), isLoadingEpisodeStreams = false)
        }
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("New episode source").assertIsDisplayed()
        back.assertIsFocused()
    }

    private fun chooseAlternative(episode: Boolean) {
        val failed = source("Failed source", 'a')
        val alias = source("Same failed file", 'a')
        val blocked = source("Untrusted URL", 'c').copy(infoHash = null, url = "https://fixture.invalid/untrusted.mp4")
        val pack = source("Show S01 Complete", 'd')
        val alternate = source("Different source", 'b')
        val rows = listOf(failed, alias, blocked, pack, alternate)
        val state = mutableStateOf(state(rows, failed, episode))
        val selections = mutableListOf<Stream>()
        show(state, episode, onSelected = { selections += it })
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertIsFocused()
        compose.onNodeWithText("Failed source").assertIsDisplayed()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

        compose.onNodeWithText("Different source").assertIsFocused()
        compose.runOnIdle {
            assertEquals(emptyList<Stream>(), selections)
            assertEquals(CURRENT_URL, state.value.currentStreamUrl)
            state.value = state(listOf(source("Later source", 'e')) + rows, failed, episode)
        }
        compose.onNodeWithText("Different source").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(alternate), selections) }
    }

    private fun progressiveAlternative(episode: Boolean) {
        val first = source("First refused source", 'a')
        val failed = if (episode) source("Last refused source", 'b') else first
        val initial = if (episode) listOf(first, failed) else listOf(first, source("Same refused file", 'a'))
        val state = mutableStateOf(state(initial, failed, episode).copy(
            episodeAttemptedSourceKeys = if (episode) initial.mapTo(hashSetOf()) { it.automaticSourceIdentity() } else emptySet()))
        var reloads = 0
        show(state, episode, onReload = { reloads++ })
        compose.onNodeWithText(label(R.string.source_repair_find_sources)).assertIsFocused()
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertDoesNotExist()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, reloads) }

        val alternate = source("New different source", 'f')
        compose.runOnIdle {
            state.value = if (episode) state.value.copy(episodeFilteredStreams = listOf(alternate) + initial)
                else state.value.copy(sourceFilteredStreams = listOf(alternate) + initial)
        }
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

        compose.onNodeWithText("New different source").assertIsFocused()
        compose.runOnIdle { assertEquals(CURRENT_URL, state.value.currentStreamUrl) }
    }

    private fun openSettings(episode: Boolean) {
        val failed = source("Failed source", 'a')
        val reason = if (episode) DirectDebridFailureReason.ACCOUNT_REQUIRED else DirectDebridFailureReason.AUTH_EXPIRED
        val state = mutableStateOf(state(listOf(failed), failed, episode, reason))
        var settings = 0
        show(state, episode, onSettings = { settings++ })
        compose.onNodeWithText(label(R.string.update_open_settings)).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Failed source").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(1, settings)
            assertEquals(CURRENT_URL, state.value.currentStreamUrl)
        }
    }

    private fun show(state: MutableState<PlayerUiState>, episode: Boolean, onSelected: (Stream) -> Unit = {},
        onReload: () -> Unit = {}, onSettings: () -> Unit = {}) {
        compose.setContent {
            NuvioTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                    if (episode) EpisodesSidePanel(state.value, remember { FocusRequester() }, remember { FocusRequester() },
                        onClose = {}, onBackToEpisodes = {}, onReloadEpisodeStreams = onReload, onSeasonSelected = {},
                        onAddonFilterSelected = {}, onEpisodeSelected = {}, onStreamSelected = onSelected,
                        onOpenSettings = onSettings)
                    else StreamSourcesSidePanel(state.value, remember { FocusRequester() }, onClose = {},
                        onReload = onReload, onAddonFilterSelected = {}, onStreamSelected = onSelected,
                        onOpenSettings = onSettings)
                }
            }
        }
    }

    private fun state(rows: List<Stream>, failed: Stream, episode: Boolean,
        reason: DirectDebridFailureReason = DirectDebridFailureReason.WRONG_EPISODE): PlayerUiState {
        val chips = listOf(SourceChipItem("Fixture", SourceChipStatus.SUCCESS))
        return PlayerUiState(contentType = "series", currentEpisode = 2, currentStreamUrl = CURRENT_URL,
            showEpisodeStreams = episode, episodeStreamsEpisode = 2,
            sourceAllStreams = rows, sourceFilteredStreams = rows, sourceAvailableAddons = listOf("Fixture"), sourceChips = chips,
            episodeAllStreams = rows, episodeFilteredStreams = rows, episodeAvailableAddons = listOf("Fixture"), episodeSourceChips = chips,
            sourceResolutionFailure = DirectDebridFailure(reason, "realdebrid").takeUnless { episode },
            sourceFailedStreamKey = failed.automaticSourceIdentity().takeUnless { episode },
            episodeResolutionFailure = DirectDebridFailure(reason, "realdebrid").takeIf { episode },
            episodeFailedStreamKey = failed.automaticSourceIdentity().takeIf { episode },
            showFileSizeBadges = false, showAddonLogo = false)
    }

    private fun source(name: String, hash: Char) = Stream(name, "Show.S01E02.mkv", null, null, null,
        hash.toString().repeat(40), null, null, null, "Fixture", null)
    private fun label(id: Int) = instrumentation.targetContext.getString(id)
    private companion object { const val CURRENT_URL = "https://fixture.invalid/current.mp4" }
}
