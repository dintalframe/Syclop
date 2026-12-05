package com.nuvio.tv.ui.screens.settings

import android.os.Build
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.printToString
import androidx.lifecycle.ViewModelProvider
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
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.navigation.Screen
import com.nuvio.tv.ui.screens.player.PlayerViewModel
import com.nuvio.tv.ui.screens.stream.RightStreamSection
import com.nuvio.tv.ui.theme.NuvioTheme
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real Settings entry/focus/Back with an account-free source caller retained on the navigation stack. */
@RunWith(AndroidJUnit4::class)
class SourceRepairSettingsTvTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun reviewFiltersOpensEditablePreferencesAndBackRestoresTheSameEpisode() {
        require(BuildConfig.LOCAL_ONLY_BUILD && Build.HARDWARE in setOf("ranchu", "goldfish")) {
            "Source filter fixture requires an owned account-free local-build emulator."
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var activity: MainActivity
            lateinit var settings: DebridSettingsDataStore
            scenario.onActivity { owner ->
                activity = owner
                settings = requireNotNull(ViewModelProvider(owner)[PlayerViewModel::class.java]
                    .controller.debridSettingsDataStore)
            }
            runBlocking { withTimeout(10_000) { activity.profileManager.activeProfileReady.first { it } } }
            require(!activity.authManager.isAuthenticated && activity.authManager.currentUserId == null)
            require(activity.profileManager.profiles.value.map { it.id } == listOf(1) &&
                activity.profileManager.activeProfileId.value == 1)
            val original = runBlocking { settings.settings.first() }
            require(!original.hasAnyApiKey) { "Source filter fixture requires no saved service credentials." }
            val returns = AtomicInteger()
            val backCallbacks = AtomicInteger()
            val sourceEntries = AtomicInteger()
            val returnedMaxResults = mutableStateOf<Int?>(null)
            val sourceContext = "Source picker: fixture:2:3 / Fixture episode / Fixture sources"
            val context = instrumentation.targetContext
            val review = context.getString(R.string.stream_review_filters)
            val maxResults = context.getString(R.string.debrid_stream_max_results_title)
            val allStreams = context.getString(R.string.debrid_stream_max_results_all)
            val fiveStreams = context.getString(R.string.debrid_stream_max_results_count, 5)
            val tenStreams = context.getString(R.string.debrid_stream_max_results_count, 10)
            try {
                runBlocking {
                    settings.setStreamPreferences(original.streamPreferences.copy(maxResults = 0))
                    withTimeout(5_000) { settings.settings.first { it.streamPreferences.maxResults == 0 } }
                }
                scenario.onActivity { owner ->
                    owner.setContent {
                        NuvioTheme {
                            val navController = rememberNavController()
                            NavHost(navController, startDestination = "source-filter-fixture") {
                                composable("source-filter-fixture") {
                                    LaunchedEffect(Unit) {
                                        sourceEntries.incrementAndGet()
                                        if (returns.get() > 0) returnedMaxResults.value =
                                            settings.settings.first().streamPreferences.maxResults
                                    }
                                    Column(Modifier.fillMaxSize()) {
                                        Text(sourceContext)
                                        returnedMaxResults.value?.let { Text("Returned max results: $it") }
                                        RightStreamSection(isLoading = false, resumeText = null, error = null,
                                            searchDiagnostics = emptyList(), streams = emptyList(),
                                            availableAddons = listOf("Fixture sources"),
                                            sourceChips = listOf(SourceChipItem("Fixture sources", SourceChipStatus.SUCCESS)),
                                            selectedAddonFilter = "Fixture sources", showFileSizeBadges = false,
                                            showAddonLogo = false, badgePlacement = StreamBadgePlacement.BOTTOM,
                                            onAddonFilterSelected = {}, onRefresh = {}, sharedStream = null,
                                            partySource = null, onSharedStreamSelected = {}, onStreamSelected = { _, _, _ -> },
                                            focusedStreamIndex = 0, shouldRestoreFocusedStream = false,
                                            onRestoreFocusedStreamHandled = {}, onRetry = {}, hazeState = null,
                                            hiddenByPreferencesCount = 3, onReviewFilters = {
                                                navController.navigate(Screen.StreamFilterSettings.route)
                                            }, modifier = Modifier.weight(1f))
                                    }
                                }
                                composable(Screen.StreamFilterSettings.route) {
                                    StreamFilterSettingsScreen(onBackPress = {
                                        backCallbacks.incrementAndGet()
                                        if (navController.popBackStack()) returns.incrementAndGet()
                                    })
                                }
                            }
                        }
                    }
                }
                compose.onNodeWithText(review).assertIsDisplayed().assertIsFocused()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                compose.onNodeWithText(maxResults).assertIsDisplayed().assertIsFocused()

                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                waitForPickerFocus(allStreams)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.onNodeWithText(maxResults).assertIsFocused()
                assertEquals(0, returns.get())

                // Applying normally closes only the picker, even after its write has completed.
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                waitForPickerFocus(allStreams)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                waitForPickerFocus(fiveStreams)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                runBlocking { withTimeout(5_000) { settings.settings.first { it.streamPreferences.maxResults == 5 } } }
                compose.waitForIdle()
                compose.onNode(isDialog()).assertDoesNotExist()
                compose.onNodeWithText(maxResults).assertIsDisplayed().assertIsFocused()
                assertEquals(0, backCallbacks.get())
                assertEquals(0, returns.get())
                assertEquals(1, sourceEntries.get())

                // Reopening must focus the saved choice, then leave D-pad navigation in control.
                val savedRow = hasText(maxResults) and hasText(fiveStreams)
                compose.waitUntil(timeoutMillis = 5_000) {
                    compose.onAllNodes(savedRow).fetchSemanticsNodes().size == 1
                }
                compose.onNode(isDialog()).assertDoesNotExist()
                compose.onNode(savedRow).assertIsDisplayed().assertIsFocused()
                assertEquals(0, backCallbacks.get())
                assertEquals(0, returns.get())

                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                waitForPickerFocus(fiveStreams)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                waitForPickerFocus(tenStreams)
                compose.waitForIdle()
                compose.onNode(hasText(tenStreams) and hasAnyAncestor(isDialog())).assertIsFocused()
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                runBlocking { withTimeout(5_000) { settings.settings.first { it.streamPreferences.maxResults == 10 } } }
                compose.waitForIdle()
                compose.onNode(isDialog()).assertDoesNotExist()
                compose.onNode(hasText(maxResults) and hasText(tenStreams)).assertIsFocused()
                assertEquals(0, backCallbacks.get())
                assertEquals(0, returns.get())

                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                waitForPickerFocus(tenStreams)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
                waitForPickerFocus(fiveStreams)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)

                try {
                    compose.waitUntil(timeoutMillis = 5_000) {
                        returns.get() == 1 && returnedMaxResults.value != null && runCatching {
                            compose.onNodeWithText(sourceContext).assertIsDisplayed()
                        }.isSuccess
                    }
                } catch (failure: Throwable) {
                    val dialogs = runCatching { compose.onAllNodes(isDialog()).fetchSemanticsNodes().size }
                    val tree = runCatching {
                        val roots = compose.onAllNodes(isRoot(), useUnmergedTree = true)
                        roots.fetchSemanticsNodes().indices.joinToString("\n") { index ->
                            "ROOT $index\n" + roots[index].printToString(maxDepth = 30)
                        }
                    }.getOrElse { "Unable to read semantics: $it" }
                    throw AssertionError("Rapid Apply/Back did not return: callbacks=${backCallbacks.get()}, " +
                        "returns=${returns.get()}, sourceEntries=${sourceEntries.get()}, " +
                        "firstReturnMaxResults=${returnedMaxResults.value}, dialogs=$dialogs\n$tree", failure)
                }
                compose.onNodeWithText(sourceContext).assertIsDisplayed()
                compose.onNodeWithText("Returned max results: 5").assertIsDisplayed()
                compose.onNodeWithText(review).assertIsFocused()
                assertEquals(1, returns.get())
                assertEquals(5, runBlocking { settings.settings.first().streamPreferences.maxResults })
            } finally {
                runBlocking { settings.setStreamPreferences(original.streamPreferences) }
            }
        }
    }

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

    private fun waitForPickerFocus(label: String) {
        val option = hasText(label) and hasAnyAncestor(isDialog())
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(option and isFocused()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(option).assertIsFocused()
    }
}
