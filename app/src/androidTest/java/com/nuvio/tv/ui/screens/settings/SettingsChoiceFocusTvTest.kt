package com.nuvio.tv.ui.screens.settings

import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Native D-pad input against the shared picker and its actual focus nodes. */
@OptIn(ExperimentalTvMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class SettingsChoiceFocusTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun multiChoiceFocusesFirstSavedOffscreenOptionAndKeepsFocusAfterTogglingAnotherRow() {
        val open = mutableStateOf(false)
        compose.setContent {
            NuvioTheme {
                Box(Modifier.fillMaxSize()) {
                    Button(onClick = { open.value = true }) { Text("Open choices") }
                    if (open.value) {
                        SettingsMultiChoiceDialog(
                            title = "Choices",
                            options = (0..15).map { SettingsPickerOption(it, "Option $it") },
                            selectedValues = listOf(14, 10),
                            onValuesSelected = { open.value = false },
                            onDismiss = { open.value = false },
                            maxHeight = 260.dp
                        )
                    }
                }
            }
        }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Open choices").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)

        // Display order wins over saved-value order, even beyond the first viewport.
        waitForPickerFocus("Option 10")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        waitForPickerFocus("Option 11")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitForIdle()
        val toggledRow = hasText("Option 11") and hasAnyAncestor(isDialog())
        compose.onNode(toggledRow).assertIsDisplayed().assertIsFocused()
            .assert(hasContentDescription(instrumentation.targetContext.getString(R.string.cd_selected)))

        press(KeyEvent.KEYCODE_DPAD_UP)
        waitForPickerFocus("Option 10")
        press(KeyEvent.KEYCODE_BACK)
        compose.onNode(isDialog()).assertDoesNotExist()
        compose.onNodeWithText("Open choices").assertIsFocused()
    }

    private fun waitForPickerFocus(label: String) {
        val option = hasText(label) and hasAnyAncestor(isDialog())
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(option and isFocused()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(option).assertIsDisplayed().assertIsFocused()
    }

    private fun press(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
        compose.waitForIdle()
    }
}
