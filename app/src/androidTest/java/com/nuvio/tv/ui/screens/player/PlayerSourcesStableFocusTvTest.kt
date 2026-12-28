package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import androidx.compose.foundation.background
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
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The production in-player picker, using synthetic rows and ordinary remote activation. */
@RunWith(AndroidJUnit4::class)
class PlayerSourcesStableFocusTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun laterFirstResultKeepsFocusAndActivationOnThePreviouslyFocusedSource() {
        val first = source("Selected source", 'a')
        val later = source("Later better source", 'b')
        val state = mutableStateOf(state(listOf(first)))
        val selections = mutableListOf<Stream>()
        show(state) { selections += it }
        focus("Selected source")

        compose.runOnIdle { state.value = state(listOf(later, first)) }
        compose.waitForIdle()

        compose.onNodeWithText("Selected source").assertIsFocused()
        compose.onNodeWithText("Later better source").assertIsDisplayed()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(first), selections) }
    }

    @Test fun lateResultsDoNotTakeFocusFromCloseOrTheSourceChip() {
        val first = source("Selected source", 'a')
        val later = source("Later better source", 'b')
        val latest = source("Latest better source", 'c')
        val state = mutableStateOf(state(listOf(first)))
        show(state)
        focus("Selected source")
        val close = instrumentation.targetContext.getString(R.string.sources_close)
        focus(close)

        compose.runOnIdle { state.value = state(listOf(later, first)) }
        compose.onNodeWithText(close).assertIsFocused()
        focus("Synthetic sources")
        compose.runOnIdle { state.value = state(listOf(latest, later, first)) }
        compose.onNodeWithText("Synthetic sources").assertIsFocused()
    }

    @Test fun firstDiscoveredResultDoesNotTakeFocusFromTheSourceChip() {
        val state = mutableStateOf(state(emptyList()).copy(isLoadingSourceStreams = true))
        compose.mainClock.autoAdvance = false
        show(state)
        compose.mainClock.advanceTimeBy(350)
        focus("Synthetic sources")

        compose.runOnIdle { state.value = state(listOf(source("First result", 'a'))) }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true

        compose.onNodeWithText("Synthetic sources").assertIsFocused()
        compose.onNodeWithText("First result").assertIsDisplayed()
    }

    @Test fun sourcePanelKeepsTheTitleEpisodeAndExactResumePositionVisible() {
        val state = mutableStateOf(state(listOf(source("Selected source", 'a'))).copy(
            title = "Episode stream", contentName = "Orbit", currentSeason = 1,
            currentEpisode = 3, currentEpisodeTitle = "The Other Side"))
        show(state, resumePositionMs = 1_934_000L)

        compose.onNodeWithText("Orbit", substring = true).assertIsDisplayed()
        compose.onNodeWithText("The Other Side", substring = true).assertIsDisplayed()
        compose.onNodeWithText(instrumentation.targetContext.getString(
            R.string.split_watch_current_position, "32:14")).assertIsDisplayed()
        focus("Selected source")
    }

    @Test fun completedEmptyPlayerSearchFocusesARemoteRetryAction() {
        var reloads = 0
        show(mutableStateOf(state(emptyList())), onReload = { reloads++ })
        val retry = instrumentation.targetContext.getString(R.string.source_refresh_all)
        compose.onNodeWithText(retry).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, reloads) }
    }

    private fun show(state: MutableState<PlayerUiState>, resumePositionMs: Long? = null,
        onReload: () -> Unit = {},
        onSelected: (Stream) -> Unit = {}) {
        compose.setContent {
            NuvioTheme {
                Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background), contentAlignment = Alignment.CenterEnd) {
                    StreamSourcesSidePanel(state.value, remember { FocusRequester() }, onClose = {},
                        onReload = onReload, onAddonFilterSelected = {}, onStreamSelected = onSelected,
                        resumePositionMs = resumePositionMs)
                }
            }
        }
    }

    private fun focus(text: String) {
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(text).assertIsFocused()
    }

    private fun source(name: String, hash: Char) = Stream(name, null, null, null, null,
        hash.toString().repeat(40), null, null, null, "Synthetic sources", null)

    private fun state(streams: List<Stream>) = PlayerUiState(sourceAllStreams = streams,
        sourceFilteredStreams = streams, sourceAvailableAddons = listOf("Synthetic sources"),
        sourceChips = listOf(SourceChipItem("Synthetic sources", SourceChipStatus.SUCCESS)),
        showFileSizeBadges = false, showAddonLogo = false)
}
