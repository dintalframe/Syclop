package com.nuvio.tv.ui.screens.library

import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTvMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class LibraryEmptySavedStateTvTest {
    @get:Rule val compose = createComposeRule()

    @Test fun titleCountUsesSingularAndPlural() {
        val resources = InstrumentationRegistry.getInstrumentation().targetContext.resources
        assertEquals("0 titles", resources.getQuantityString(R.plurals.split_library_count, 0, 0))
        assertEquals("1 title", resources.getQuantityString(R.plurals.split_library_count, 1, 1))
        assertEquals("2 titles", resources.getQuantityString(R.plurals.split_library_count, 2, 2))
    }

    @Test fun remoteCanReachSearchFromFiltersAndInvokeItOnce() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val searchLabel = instrumentation.targetContext.getString(R.string.nav_search)
        var searchRequests = 0
        compose.setContent {
            NuvioTheme {
                val filter = remember { FocusRequester() }
                LaunchedEffect(Unit) { filter.requestFocus() }
                Column {
                    Button(onClick = {}, modifier = Modifier.focusRequester(filter)) { Text("Filters") }
                    LibraryEmptySavedState("Nothing saved yet", "Find a title to start your collection") {
                        searchRequests++
                    }
                }
            }
        }
        compose.onNodeWithText("Filters").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(searchLabel).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, searchRequests) }
    }
}
