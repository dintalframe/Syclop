package com.nuvio.tv.ui.screens.settings

import android.os.Build
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.MainActivity
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.ui.navigation.Screen
import com.nuvio.tv.ui.theme.NuvioTheme
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Settings entry/focus/Back with an account-free source caller retained on the navigation stack. */
@RunWith(AndroidJUnit4::class)
class SourceRepairSettingsTvTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun repairOpensStreamingServicesAndOneBackRestoresTheSourceContext() {
        require(BuildConfig.LOCAL_ONLY_BUILD && Build.HARDWARE in setOf("ranchu", "goldfish")) {
            "Source repair fixture requires an owned account-free local-build emulator."
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val returns = AtomicInteger()
            val sourceContext = "Source picker: fixture:1:2 / selected source a"
            scenario.onActivity { owner ->
                require(!owner.authManager.isAuthenticated && owner.authManager.currentUserId == null)
                owner.setContent {
                    NuvioTheme {
                        val navController = rememberNavController()
                        val opened = remember { mutableStateOf(false) }
                        NavHost(navController, startDestination = "source-repair-fixture") {
                            composable("source-repair-fixture") {
                                Text(sourceContext)
                                LaunchedEffect(Unit) {
                                    if (!opened.value) {
                                        opened.value = true
                                        navController.navigate(Screen.SourceSettings.route)
                                    }
                                }
                            }
                            composable(Screen.SourceSettings.route) {
                                SettingsScreen(initialStreamingServices = true, onSourceRepairBack = {
                                    if (navController.popBackStack()) returns.incrementAndGet()
                                })
                            }
                        }
                    }
                }
            }
            val firstService = DebridProviders.visible().first().displayName
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodes(androidx.compose.ui.test.hasText(firstService)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(firstService).assertIsDisplayed().assertIsFocused()

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()

            compose.onNodeWithText(sourceContext).assertIsDisplayed()
            assertEquals(1, returns.get())
        }
    }
}
