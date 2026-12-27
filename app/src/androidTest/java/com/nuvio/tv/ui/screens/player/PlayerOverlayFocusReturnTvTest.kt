package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Toc
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Exercises the same focus owner/restorer as PlayerScreen with its real controls and panels.
 * Fixture callbacks only apply open/close flags; no focus restoration is copied into the test.
 * No account, media, codec, player runtime, or network request is created.
 */
@RunWith(AndroidJUnit4::class)
class PlayerOverlayFocusReturnTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val chapters = listOf(PlayerChapter(0L, "Arrival"), PlayerChapter(60_000L, "The signal"))

    @Test
    fun backFromSpeedRecreatesMoreAndRestoresTheSpeedOpener() {
        val fixture = show()
        openMoreAndSelectSpeed()
        compose.onNodeWithText(label(R.string.player_speed_title)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.cd_playback_speed)).assertDoesNotExist()

        press(KeyEvent.KEYCODE_BACK)

        compose.onNodeWithText(label(R.string.player_speed_title)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.cd_playback_speed)).assertIsFocused()
        compose.runOnIdle {
            assertEquals(1, fixture.moreReopens)
            assertEquals(true, fixture.uiState.showMoreDialog)
            assertEquals(false, fixture.uiState.showSpeedDialog)
        }
    }

    @Test
    fun backFromMoreReturnsOnceAndRespectsTheNextDpadMove() {
        show()
        focusControl(R.string.cd_more_actions)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithContentDescription(label(R.string.cd_playback_speed)).assertIsFocused()
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithContentDescription(label(R.string.cd_more_actions)).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithContentDescription(label(R.string.player_chapters)).assertIsFocused()
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithContentDescription(label(R.string.player_chapters)).assertIsFocused()
    }

    @Test
    fun returningFromStreamInfoRestoresItsButtonAndKeepsTheNextDpadMove() {
        val fixture = show()
        focusControl(R.string.cd_more_actions)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription(label(R.string.cd_stream_info)).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(true, fixture.uiState.showStreamInfoOverlay) }
        press(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithContentDescription(label(R.string.cd_stream_info)).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.mainClock.advanceTimeBy(400)
        compose.onNodeWithContentDescription(label(R.string.cd_playback_speed)).assertIsFocused()
    }

    @Test
    fun backFromConditionalChaptersRestoresTheChaptersOpener() {
        val fixture = show()
        focusControl(R.string.player_chapters)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Arrival").assertIsFocused()
        compose.onNodeWithContentDescription(label(R.string.player_chapters)).assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("The signal").assertIsFocused()

        press(KeyEvent.KEYCODE_BACK)

        compose.onNodeWithText("Arrival").assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.player_chapters)).assertIsFocused()
        compose.runOnIdle { assertEquals(false, fixture.uiState.showChaptersPanel) }
    }

    @Test
    fun disappearingConditionalOpenerFallsBackToPlayAndDoesNotRemainPending() {
        val fixture = show()
        focusControl(R.string.player_chapters)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Arrival").assertIsFocused()
        compose.runOnIdle { fixture.uiState = fixture.uiState.copy(chapters = emptyList()) }
        compose.onNodeWithText(label(R.string.episodes_panel_close)).assertIsFocused()

        press(KeyEvent.KEYCODE_BACK)

        compose.onNodeWithContentDescription(label(R.string.cd_play)).assertIsFocused()
        compose.runOnIdle {
            fixture.uiState = fixture.uiState.copy(chapters = chapters, showControls = false)
        }
        compose.waitForIdle()
        compose.runOnIdle { fixture.uiState = fixture.uiState.copy(showControls = true) }
        compose.onNodeWithContentDescription(label(R.string.cd_play)).assertIsFocused()
    }

    @Test
    fun aRejectedSpeedRequestDoesNotReopenAnUnacceptedLayer() {
        val fixture = show(rejectSpeed = true)
        openMoreAndSelectSpeed()

        compose.onNodeWithText(label(R.string.player_speed_title)).assertDoesNotExist()
        compose.onNodeWithContentDescription(label(R.string.cd_playback_speed)).assertIsFocused()
        compose.runOnIdle { assertEquals(0, fixture.moreReopens) }
    }

    @Test
    fun anEarlyDpadMoveIsNotOverwrittenByALaterDefaultFocusRequest() {
        compose.mainClock.autoAdvance = false
        show(assertEntryFocus = false)
        compose.mainClock.advanceTimeByFrame()
        focusControl(R.string.cd_play)

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription(label(R.string.player_chapters)).assertIsFocused()
        compose.mainClock.advanceTimeBy(400)

        compose.onNodeWithContentDescription(label(R.string.player_chapters)).assertIsFocused()
    }

    private fun show(rejectSpeed: Boolean = false, assertEntryFocus: Boolean = true): Fixture {
        val fixture = Fixture(chapters, rejectSpeed)
        compose.setContent {
            NuvioTheme {
                val focusedLabel = remember { mutableStateOf<State<String>?>(null) }
                val chapterFocusRequester = remember { FocusRequester() }
                val state = fixture.uiState
                PlayerOverlayFocusRestorer(
                    uiState = state,
                    focusState = fixture.focusState,
                    onReopenMore = {
                        fixture.moreReopens++
                        fixture.uiState = fixture.uiState.copy(showMoreDialog = true)
                    }
                )
                // A frame of projection latency matches ViewModel.uiState's asynchronous combine.
                LaunchedEffect(fixture.speedOpenQueued) {
                    if (fixture.speedOpenQueued) {
                        withFrameNanos { }
                        if (!fixture.rejectSpeed) {
                            fixture.uiState = fixture.uiState.copy(showSpeedDialog = true, showMoreDialog = false)
                        }
                        fixture.speedOpenQueued = false
                    }
                }
                BackHandler(enabled = state.showChaptersPanel) {
                    fixture.uiState = fixture.uiState.copy(showChaptersPanel = false)
                }
                BackHandler(enabled = state.showMoreDialog) {
                    fixture.focusState.recordOpener(PlayerControlTarget.MORE)
                    fixture.uiState = fixture.uiState.copy(showMoreDialog = false)
                }
                BackHandler(enabled = state.showStreamInfoOverlay) {
                    fixture.uiState = fixture.uiState.copy(showStreamInfoOverlay = false)
                }
                Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background).padding(32.dp)) {
                    if (state.showControls && !state.showChaptersPanel && !state.showSpeedDialog && !state.showStreamInfoOverlay) {
                        Column(
                            modifier = Modifier.align(Alignment.BottomStart),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (state.showMoreDialog) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                ControlButton(
                                    icon = Icons.Default.Speed,
                                    contentDescription = label(R.string.cd_playback_speed),
                                    focusedLabel = focusedLabel,
                                    focusRequester = fixture.focusState.requester(PlayerControlTarget.SPEED),
                                    onClick = {
                                        fixture.focusState.recordOpener(PlayerControlTarget.SPEED)
                                        fixture.speedOpenQueued = true
                                    }
                                )
                                ControlButton(
                                    icon = Icons.Default.Info,
                                    contentDescription = label(R.string.cd_stream_info),
                                    focusedLabel = focusedLabel,
                                    focusRequester = fixture.focusState.requester(PlayerControlTarget.STREAM_INFO),
                                    onClick = {
                                        fixture.focusState.recordOpener(PlayerControlTarget.STREAM_INFO)
                                        fixture.uiState = fixture.uiState.copy(showStreamInfoOverlay = true)
                                    }
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                ControlButton(
                                    icon = Icons.Default.PlayArrow,
                                    contentDescription = label(R.string.cd_play),
                                    focusedLabel = focusedLabel,
                                    focusRequester = fixture.focusState.requester(PlayerControlTarget.PLAY_PAUSE),
                                    onClick = {}
                                )
                                if (state.chapters.isNotEmpty()) {
                                    ControlButton(
                                        icon = Icons.AutoMirrored.Filled.Toc,
                                        contentDescription = label(R.string.player_chapters),
                                        focusedLabel = focusedLabel,
                                        focusRequester = fixture.focusState.requester(PlayerControlTarget.CHAPTERS),
                                        onClick = {
                                            fixture.focusState.recordOpener(PlayerControlTarget.CHAPTERS)
                                            fixture.uiState = fixture.uiState.copy(showChaptersPanel = true)
                                        }
                                    )
                                }
                                ControlButton(
                                    icon = Icons.Default.MoreHoriz,
                                    contentDescription = label(R.string.cd_more_actions),
                                    focusedLabel = focusedLabel,
                                    focusRequester = fixture.focusState.requester(PlayerControlTarget.MORE),
                                    onClick = {
                                        fixture.uiState = fixture.uiState.copy(showMoreDialog = !state.showMoreDialog)
                                    }
                                )
                            }
                        }
                    }
                    if (state.showChaptersPanel) {
                        ChaptersSidePanel(
                            chapters = state.chapters,
                            positionMs = 10_000L,
                            durationMs = 120_000L,
                            focusRequester = chapterFocusRequester,
                            onChapterSelected = {},
                            onClose = { fixture.uiState = fixture.uiState.copy(showChaptersPanel = false) },
                            modifier = Modifier.align(Alignment.CenterEnd)
                        )
                    }
                    if (state.showSpeedDialog) {
                        SpeedSelectionDialog(
                            currentSpeed = 1f,
                            onSpeedSelected = { fixture.uiState = fixture.uiState.copy(showSpeedDialog = false) },
                            onDismiss = { fixture.uiState = fixture.uiState.copy(showSpeedDialog = false) }
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        if (assertEntryFocus) {
            compose.onNodeWithContentDescription(label(R.string.cd_play)).assertIsFocused()
        }
        return fixture
    }

    private fun openMoreAndSelectSpeed() {
        focusControl(R.string.cd_more_actions)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithContentDescription(label(R.string.cd_playback_speed)).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    private fun focusControl(id: Int) {
        compose.onNodeWithContentDescription(label(id))
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithContentDescription(label(id)).assertIsFocused()
    }

    private fun press(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
        compose.waitForIdle()
    }

    private fun label(id: Int) = instrumentation.targetContext.getString(id)

    private class Fixture(chapters: List<PlayerChapter>, val rejectSpeed: Boolean) {
        val focusState = PlayerControlsFocusState()
        var uiState by mutableStateOf(PlayerUiState(showControls = true, showLoadingOverlay = false,
            isBuffering = false, chapters = chapters))
        var speedOpenQueued by mutableStateOf(false)
        var moreReopens = 0
    }
}
