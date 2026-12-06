package com.nuvio.tv.ui.screens.player

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the production labelled controls without an account, media URL or active player. */
@RunWith(AndroidJUnit4::class)
class PlaybackActionButtonsTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val startLabel get() = instrumentation.targetContext.getString(R.string.cw_action_start_from_beginning)
    private val nextLabel get() = instrumentation.targetContext.getString(R.string.next_episode_label)
    private val next = NextEpisodeInfo("fixture:1:2", 1, 2, "Episode 2", null, null,
        "2020-01-01", hasAired = true, available = true, unairedMessage = null)

    @Test
    fun ordinaryRemotePressSelectsEachLabelledActionOnce() {
        var beginningRequests = 0
        var nextRequests = 0
        setActions(PlayerUiState(nextEpisode = next),
            onBeginning = { beginningRequests++ }, onNext = { nextRequests++ })
        compose.onNodeWithText(startLabel).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(startLabel).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(1, beginningRequests)
            assertEquals(0, nextRequests)
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText(nextLabel).assertIsDisplayed().assertIsFocused()
        capture("playback-labelled-start-and-next")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(1, beginningRequests)
            assertEquals(1, nextRequests)
        }
    }

    @Test
    fun finalEpisodeKeepsStartFromBeginningWithoutANextAction() {
        setActions(PlayerUiState(nextEpisode = null))
        compose.onNodeWithText(startLabel).assertIsDisplayed()
        compose.onNodeWithText(nextLabel).assertDoesNotExist()
        capture("playback-final-episode-actions")
    }

    @Test
    fun unairedEpisodeDoesNotOfferNext() {
        setActions(PlayerUiState(nextEpisode = next.copy(hasAired = false)))
        compose.onNodeWithText(nextLabel).assertDoesNotExist()
        compose.onNodeWithText(startLabel).assertIsDisplayed()
    }

    @Test
    fun inFlightNextSearchDoesNotOfferAnotherNextAction() {
        setActions(PlayerUiState(nextEpisode = next,
            postPlayMode = PostPlayMode.AutoPlay(next, searching = true)))
        compose.onNodeWithText(nextLabel).assertDoesNotExist()
        compose.onNodeWithText(startLabel).assertIsDisplayed()
    }

    @Test
    fun nextActionIdentifiesTheEpisodeBeforeRemoteSelect() {
        setActions(PlayerUiState(nextEpisode = next))
        compose.onNodeWithText("Episode 2", substring = true).assertIsDisplayed()
        compose.onNodeWithText(nextLabel).assertIsDisplayed()
    }

    @Test
    fun coreSourceLabelIsVisibleBeforeItReceivesFocus() {
        val sources = instrumentation.targetContext.getString(R.string.cd_sources)
        var requests = 0
        setContent {
            val focusedLabel = remember { mutableStateOf<State<String>?>(null) }
            ControlButton(icon = Icons.Default.MoreHoriz, contentDescription = sources,
                label = sources, focusedLabel = focusedLabel, onClick = { requests++ })
        }
        compose.onNodeWithText(sources).assertIsDisplayed()
        compose.onNodeWithContentDescription(sources)
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, requests) }
    }

    @Test
    fun iconCaptionFollowsRemoteFocusAndUpdatesWhenPlaybackToggles() {
        val context = instrumentation.targetContext
        val play = context.getString(R.string.cd_play)
        val pause = context.getString(R.string.cd_pause)
        val more = context.getString(R.string.cd_more_actions)
        val playing = mutableStateOf(false)
        setContent {
            val focusedLabel = remember { mutableStateOf<State<String>?>(null) }
            Column {
                Row {
                    ControlButton(
                        icon = Icons.Default.PlayArrow,
                        contentDescription = if (playing.value) pause else play,
                        focusedLabel = focusedLabel,
                        onClick = { playing.value = !playing.value }
                    )
                    ControlButton(
                        icon = Icons.Default.MoreHoriz,
                        contentDescription = more,
                        focusedLabel = focusedLabel,
                        onClick = {}
                    )
                }
                PlayerControlCaption(focusedLabel.value?.value)
            }
        }
        compose.onNodeWithContentDescription(play)
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(play).assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(pause).assertIsDisplayed()
        compose.onNodeWithText(play).assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithContentDescription(more).assertIsFocused()
        compose.onNodeWithText(more).assertIsDisplayed()
        compose.onNodeWithText(pause).assertDoesNotExist()
        capture("playback-focused-control-caption")
    }

    private fun setActions(
        state: PlayerUiState,
        onBeginning: () -> Unit = {},
        onNext: () -> Unit = {}
    ) {
        setContent {
            PlaybackActionButtons(
                showStartFromBeginning = true,
                showNextEpisode = state.canManuallyPlayNextEpisode(),
                nextEpisodeDescription = state.nextEpisode?.let { nextEpisodeDisplayLabel(it) },
                onStartFromBeginning = onBeginning,
                onNextEpisode = onNext
            )
        }
    }

    private fun setContent(content: @Composable () -> Unit) {
        compose.setContent {
            NuvioTheme {
                Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background).padding(40.dp),
                    contentAlignment = Alignment.BottomStart) { content() }
            }
        }
    }

    private fun press(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.getExternalFilesDir(null)!!, "$name.png").outputStream().use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        screenshot.recycle()
    }
}
