package com.nuvio.tv.ui.screens.settings

import android.os.Build
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.MainActivity
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.domain.model.SettingsUiStyle
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import java.io.File

/** Real Settings routing and remote Back; never changes a persisted preference or service. */
@RunWith(AndroidJUnit4::class)
class SettingsNavigationTvTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private var activeStyle = SettingsUiStyle.CLASSIC

    @Test fun directPlaybackAndEverydayGroupsRestoreTheirOwnFocusInEveryStyle() {
        assumeTrue("Settings navigation fixture requires an owned account-free local-build emulator.",
            BuildConfig.LOCAL_ONLY_BUILD && Build.HARDWARE in setOf("ranchu", "goldfish"))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            scenario.onActivity { activity = it }
            runBlocking { withTimeout(10_000) { activity.profileManager.activeProfileReady.first { it } } }
            assumeTrue("Settings navigation fixture requires an account-free guest.",
                !activity.authManager.isAuthenticated && activity.authManager.currentUserId == null)
            assumeTrue("Settings navigation fixture requires one primary profile.",
                activity.profileManager.profiles.value.map { it.id } == listOf(1) &&
                activity.profileManager.activeProfileId.value == 1)
            assumeTrue("Settings navigation fixture requires an empty add-on list.",
                runBlocking { activity.addonRepository.getInstalledAddons().first().isEmpty() })
            val style = mutableStateOf(SettingsUiStyle.CLASSIC)
            scenario.onActivity { owner ->
                owner.setContent {
                    key(style.value) {
                        NuvioTheme(settingsUiStyle = style.value) {
                            val navController = rememberNavController()
                            NavHost(navController, startDestination = "settings-navigation-fixture") {
                                composable("settings-navigation-fixture") { SettingsScreen() }
                            }
                        }
                    }
                }
            }

            for (nextStyle in SettingsUiStyle.entries) {
                activeStyle = nextStyle
                compose.runOnIdle { style.value = nextStyle }
                val forward = if (nextStyle == SettingsUiStyle.HORIZON) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_DOWN
                waitFocused(action(R.string.playback_section_player_title))
                compose.onNodeWithText(label(R.string.playback_internal_player_engine)).assertIsDisplayed()

                press(KeyEvent.KEYCODE_BACK)
                waitFocused(destination(R.string.settings_playback))
                press(forward)
                waitFocused(destination(R.string.settings_menu_appearance))
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFocused(action(R.string.settings_menu_theme))
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFocused(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and
                    isSelected() and hasClickAction())
                press(KeyEvent.KEYCODE_BACK)
                waitFocused(action(R.string.settings_menu_theme))
                press(KeyEvent.KEYCODE_BACK)
                waitFocused(destination(R.string.settings_menu_appearance))

                press(forward)
                waitFocused(destination(R.string.settings_shell_sources_title))
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFocused(action(R.string.settings_menu_sources_tools))
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                waitFocused(action(R.string.settings_menu_debrid_services))
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFocused(hasText(DebridProviders.visible().first().displayName) and hasClickAction())
                press(KeyEvent.KEYCODE_BACK)
                waitFocused(action(R.string.settings_menu_debrid_services))
                press(KeyEvent.KEYCODE_BACK)
                waitFocused(destination(R.string.settings_shell_sources_title))

                press(forward)
                waitFocused(destination(R.string.settings_menu_app))
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFocused(action(R.string.settings_menu_about_updates))
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                compose.waitUntil(timeoutMillis = 10_000) {
                    compose.onAllNodes(hasText(instrumentation.targetContext.getString(R.string.about_version, BuildConfig.VERSION_NAME)))
                        .fetchSemanticsNodes().size == 1
                }
                compose.onNodeWithText(instrumentation.targetContext.getString(R.string.about_version, BuildConfig.VERSION_NAME)).assertIsDisplayed()
                press(KeyEvent.KEYCODE_BACK)
                waitFocused(action(R.string.settings_menu_about_updates))
                press(KeyEvent.KEYCODE_BACK)
                waitFocused(destination(R.string.settings_menu_app))
            }
        }
    }

    private fun destination(id: Int) = (hasText(label(id)) or hasContentDescription(label(id))) and hasClickAction()
    private fun action(id: Int) = hasText(label(id)) and hasClickAction()
    private fun label(id: Int) = instrumentation.targetContext.getString(id)

    private fun waitFocused(matcher: SemanticsMatcher) {
        try {
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodes(matcher and isFocused()).fetchSemanticsNodes().size == 1
            }
            compose.onNode(matcher and isFocused()).assertIsDisplayed().assertIsFocused()
        } catch (failure: Throwable) {
            val details = "style=$activeStyle\nexpected=$matcher\n" + runCatching {
                "MERGED\n" + compose.onRoot().printToString(maxDepth = 35) +
                    "\nUNMERGED\n" + compose.onRoot(useUnmergedTree = true).printToString(maxDepth = 35)
            }.getOrElse { "Unable to read semantics: $it" }
            runCatching {
                File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)),
                    "settings-navigation-failure.txt").writeText(details)
            }.exceptionOrNull()?.let(failure::addSuppressed)
            throw AssertionError(details, failure)
        }
    }

    private fun press(keyCode: Int) {
        instrumentation.sendKeyDownUpSync(keyCode)
        compose.waitForIdle()
    }
}
