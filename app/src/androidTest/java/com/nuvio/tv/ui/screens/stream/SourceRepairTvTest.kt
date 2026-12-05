package com.nuvio.tv.ui.screens.stream

import android.view.KeyEvent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DirectDebridFailure
import com.nuvio.tv.core.debrid.DirectDebridFailureReason
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.core.player.automaticSourceIdentity
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Production source section with a synthetic terminal resolver failure; no account or media work. */
@RunWith(AndroidJUnit4::class)
class SourceRepairTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun sourceFailureOffersDiscoveryWhenTheRetainedListHasNoDifferentSource() {
        val failure = mutableStateOf<DirectDebridFailure?>(DirectDebridFailure(
            DirectDebridFailureReason.WRONG_EPISODE, "realdebrid"))
        var choices = 0
        var settings = 0
        var selected = 0
        var refreshes = 0
        show(failure = { failure.value }, onChoose = { choices++; failure.value = null },
            onSettings = { settings++ }, onSelected = { selected++ }, onRefresh = { refreshes++ })
        val message = label(R.string.syclop_resolver_wrong_episode)
        val choose = label(R.string.source_repair_choose_another)
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithText(choose).assertDoesNotExist()
        compose.onNodeWithText("Find sources again").assertIsFocused()
        compose.onNodeWithText(label(R.string.update_open_settings)).assertDoesNotExist()
        compose.onNodeWithText("Synthetic source").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(5_000L)
        compose.onNodeWithText(message).assertIsDisplayed()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitForIdle()

        compose.runOnIdle {
            assertEquals(1, refreshes)
            assertEquals(0, choices)
            assertEquals(0, settings)
            assertEquals(0, selected)
        }
    }

    @Test fun chooseAnotherSkipsTheFailedFirstSourceAndItsAliasesWithoutStartingPlayback() {
        val failed = source("Failed source", 'a')
        val alias = source("Same failed file", 'a')
        val alternate = source("Different source", 'b')
        val failure = mutableStateOf<DirectDebridFailure?>(DirectDebridFailure(DirectDebridFailureReason.WRONG_EPISODE))
        var selected = 0
        show(failure = { failure.value }, onChoose = { failure.value = null }, onSettings = {},
            sources = { listOf(failed, alias, alternate) }, selectedKey = failed.stableKey(),
            shared = SharedStream("Fixture", alias), onSelected = { selected++ })
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertIsFocused()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

        compose.onNodeWithText("Different source").assertIsFocused()
        compose.runOnIdle { assertEquals(0, selected) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, selected) }
    }

    @Test fun alternateArrivingLaterCanBeChosenAndTheLastFailedSourceWrapsToTheFirst() {
        val alternate = source("Different source", 'b')
        val failed = source("Failed source", 'a')
        val sources = mutableStateOf(listOf(failed))
        val failure = mutableStateOf<DirectDebridFailure?>(DirectDebridFailure(DirectDebridFailureReason.TIMED_OUT))
        show(failure = { failure.value }, onChoose = { failure.value = null }, onSettings = {},
            sources = { sources.value }, selectedKey = failed.stableKey())
        compose.onNodeWithText("Find sources again").assertIsFocused()

        compose.runOnIdle { sources.value = listOf(alternate, failed) }
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

        compose.onNodeWithText("Different source").assertIsFocused()
    }

    @Test fun exhaustedRecoveryOffersOnlyAnUntouchedProgressiveSource() {
        val first = source("First refused source", 'a')
        val failed = source("Last refused source", 'b')
        val rows = mutableStateOf(listOf(first, source("First refused alias", 'a'), failed))
        val failure = mutableStateOf<DirectDebridFailure?>(DirectDebridFailure(DirectDebridFailureReason.SOURCE_REJECTED))
        show(failure = { failure.value }, onChoose = { failure.value = null }, onSettings = {},
            sources = { rows.value }, failedIdentity = failed.automaticSourceIdentity(),
            attemptedIdentities = setOf(first.automaticSourceIdentity(), failed.automaticSourceIdentity()))
        compose.onNodeWithText("Find sources again").assertIsFocused()
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertDoesNotExist()

        compose.runOnIdle { rows.value = rows.value + source("Untouched source", 'c') }
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

        compose.onNodeWithText("Untouched source").assertIsFocused()
    }

    @Test fun recoveryFocusesTheCachedOccurrenceInsteadOfItsIdenticalCheckingRow() {
        val failed = source("Failed source", 'a')
        val checking = source("Same candidate", 'b').copy(debridCacheStatus =
            StreamDebridCacheStatus("realdebrid", "Real-Debrid", StreamDebridCacheState.CHECKING))
        val cached = checking.copy(debridCacheStatus = checking.debridCacheStatus!!.copy(state = StreamDebridCacheState.CACHED))
        val failure = mutableStateOf<DirectDebridFailure?>(DirectDebridFailure(DirectDebridFailureReason.SOURCE_REJECTED))
        var selected: Stream? = null
        var selectedKey: String? = null
        var selectedIndex = -1
        show(failure = { failure.value }, onChoose = { failure.value = null }, onSettings = {},
            sources = { listOf(failed, checking, cached) }, selectedKey = failed.stableKey(),
            onStreamSelected = { stream, key, index -> selected = stream; selectedKey = key; selectedIndex = index })
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertIsFocused()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

        compose.onNode(hasText("Same candidate") and isFocused()).assertIsFocused()
        compose.runOnIdle { assertEquals(null, selected) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(cached, selected)
            assertEquals(cached.stableKey(1), selectedKey)
            assertEquals(2, selectedIndex)
        }
    }

    @Test fun onlyRejectedAuthorizationOffersTheActualSettingsDestination() {
        var settings = 0
        var choices = 0
        show(failure = { DirectDebridFailure(DirectDebridFailureReason.AUTH_EXPIRED, "realdebrid") },
            onChoose = { choices++ }, onSettings = { settings++ })
        compose.onNodeWithText(label(R.string.syclop_resolver_auth_expired)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.source_repair_choose_another)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.update_open_settings)).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(1, settings)
            assertEquals(0, choices)
        }
        compose.onNodeWithText("Synthetic source").assertIsDisplayed()
    }

    private fun show(failure: () -> DirectDebridFailure?, onChoose: () -> Unit,
        onSettings: () -> Unit, onSelected: () -> Unit = {}, onRefresh: () -> Unit = {},
        sources: () -> List<Stream> = { listOf(source("Synthetic source", 'a')) }, selectedKey: String? = null,
        shared: SharedStream? = null, failedIdentity: String? = null, attemptedIdentities: Set<String> = emptySet(),
        onStreamSelected: (Stream, String, Int) -> Unit = { _, _, _ -> }) {
        compose.setContent {
            NuvioTheme {
                RightStreamSection(isLoading = false, resumeText = null, error = null,
                    searchDiagnostics = emptyList(), streams = sources(), availableAddons = listOf("Fixture"),
                    sourceChips = listOf(SourceChipItem("Fixture", SourceChipStatus.SUCCESS)),
                    selectedAddonFilter = null, showFileSizeBadges = false, showAddonLogo = false,
                    badgePlacement = StreamBadgePlacement.BOTTOM, onAddonFilterSelected = {}, onRefresh = onRefresh,
                    sharedStream = shared, partySource = null, onSharedStreamSelected = { onSelected() },
                    onStreamSelected = { stream, key, index -> onSelected(); onStreamSelected(stream, key, index) }, focusedStreamIndex = 0,
                    selectedStreamKey = selectedKey, shouldRestoreFocusedStream = false,
                    onRestoreFocusedStreamHandled = {}, onRetry = {}, hazeState = null,
                    sourceResolutionFailure = failure(), failedSourceIdentity = failedIdentity,
                    attemptedSourceIdentities = attemptedIdentities,
                    onChooseAnotherSource = onChoose, onOpenSettings = onSettings,
                    modifier = Modifier.fillMaxSize())
            }
        }
    }

    private fun source(name: String, hash: Char) = Stream(name, null, null, null, null,
        hash.toString().repeat(40), null, null, null, "Fixture", null)

    private fun label(id: Int) = instrumentation.targetContext.getString(id)
}
