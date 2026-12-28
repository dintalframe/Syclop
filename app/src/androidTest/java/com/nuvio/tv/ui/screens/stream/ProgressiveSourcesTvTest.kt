package com.nuvio.tv.ui.screens.stream

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.theme.NuvioTheme
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Production picker and stable source focus, using only synthetic rows and reason counts. */
@RunWith(AndroidJUnit4::class)
class ProgressiveSourcesTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun filteredEmptyOffersRemoteReviewWithTheCurrentHiddenCount() {
        val hidden = mutableStateOf(2)
        val reviewLabel = instrumentation.targetContext.getString(R.string.stream_review_filters)
        var reviews = 0
        show(streams = { emptyList() }, hiddenByPreferencesCount = { hidden.value },
            onReviewFilters = { reviews++ })

        compose.onNodeWithText(reviewLabel).assertIsDisplayed().assertIsFocused()
        compose.onNodeWithText(hiddenHint(2)).assertIsDisplayed()
        compose.runOnIdle { hidden.value = 7 }
        compose.onNodeWithText(hiddenHint(7)).assertIsDisplayed()
        compose.onNodeWithText(reviewLabel).assertIsFocused()
        capture("source-filters-empty-review")

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

        compose.runOnIdle { assertEquals(1, reviews) }
    }

    @Test fun genuineEmptyDoesNotOfferFilterReview() {
        show(streams = { emptyList() })

        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_no_streams)).assertIsDisplayed()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_review_filters)).assertDoesNotExist()
    }

    @Test fun completedEmptySearchFocusesRefreshAllAndRemoteSelectStartsAFreshSearch() {
        var retries = 0
        show(streams = { emptyList() }, onRetry = { retries++ })
        val retry = instrumentation.targetContext.getString(R.string.source_refresh_all)
        compose.onNodeWithText(retry).assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun terminalErrorFocusesRefreshAllWithoutAFirstResult() {
        show(streams = { emptyList() }, error = "Synthetic terminal failure")
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.source_refresh_all))
            .assertIsDisplayed().assertIsFocused()
    }

    @Test fun interruptedSearchKeepsAvailableRowsPlayableAndOffersRefreshAll() {
        val source = source("Playable result", 'b')
        val chosen = mutableListOf<Stream>()
        var retries = 0
        show(streams = { listOf(source) }, error = "Interrupted provider",
            onRetry = { retries++ }, onSelected = { row, _, _ -> chosen += row })
        compose.onNodeWithText("Playable result").assertIsDisplayed().assertIsFocused()
        compose.mainClock.advanceTimeBy(600)
        capture("source-interrupted-playable")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(source), chosen) }

        val retry = compose.onNodeWithText(instrumentation.targetContext.getString(R.string.source_refresh_all))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP)
        retry.assertIsDisplayed().assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun explicitSearchErrorDoesNotOfferFilterReviewForAnOldHiddenCount() {
        show(streams = { emptyList() }, error = "Synthetic search failure", hiddenByPreferencesCount = { 3 })

        compose.onNodeWithText("Synthetic search failure").assertIsDisplayed()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.source_refresh_all)).assertIsDisplayed()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_review_filters)).assertDoesNotExist()
    }

    @Test fun terminalErrorWithIncompleteDiagnosticsOffersRemoteRefreshAll() {
        val diagnostic = SourceSearchDiagnostics(providers = 2, completed = 1, complete = false)
        val retryLabel = instrumentation.targetContext.getString(R.string.source_refresh_all)
        var retries = 0
        show(streams = { emptyList() }, error = "Synthetic interrupted search",
            diagnostics = listOf(diagnostic), onRetry = { retries++ })

        compose.onNodeWithText("Synthetic interrupted search").assertIsDisplayed()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_finding_source)).assertDoesNotExist()
        compose.onNodeWithText(retryLabel).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(retryLabel).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)

        compose.runOnIdle { assertEquals(1, retries) }
    }

    @Test fun discoveryDoesNotOfferFilterReviewBeforeTheSelectedSourceFinishes() {
        compose.mainClock.autoAdvance = false
        show(streams = { emptyList() }, hiddenByPreferencesCount = { 3 },
            sourceChips = { listOf(SourceChipItem("Synthetic sources", SourceChipStatus.LOADING)) })
        compose.mainClock.advanceTimeBy(350)

        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_finding_source)).assertIsDisplayed()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_review_filters)).assertDoesNotExist()
    }

    @Test fun filteredEmptyDoesNotStealFocusFromTheSourceFilterBeingBrowsed() {
        val hidden = mutableStateOf(0)
        val status = mutableStateOf(SourceChipStatus.LOADING)
        val selectedAddon = mutableStateOf<String?>(null)
        compose.mainClock.autoAdvance = false
        show(streams = { emptyList() }, hiddenByPreferencesCount = { hidden.value },
            sourceChips = { listOf(SourceChipItem("Synthetic sources", status.value)) },
            selectedAddonFilter = { selectedAddon.value }, onAddonFilterSelected = { selectedAddon.value = it })
        compose.mainClock.advanceTimeBy(350)
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_filter_all))
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Synthetic sources").assertIsFocused()

        compose.runOnIdle {
            hidden.value = 2
            status.value = SourceChipStatus.SUCCESS
        }
        compose.mainClock.autoAdvance = true

        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_review_filters)).assertIsDisplayed()
        compose.onNodeWithText("Synthetic sources").assertIsFocused()
    }

    @Test fun firstVisibleSourceReceivesFocusWhenTheAutoFocusedFilterActionDisappears() {
        val hidden = mutableStateOf(2)
        val streams = mutableStateOf(emptyList<Stream>())
        show(streams = { streams.value }, hiddenByPreferencesCount = { hidden.value })
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_review_filters)).assertIsFocused()

        compose.runOnIdle {
            hidden.value = 0
            streams.value = listOf(source("Newly visible source", 'e'))
        }

        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.stream_review_filters)).assertDoesNotExist()
        compose.onNodeWithText("Newly visible source").assertIsFocused()
    }

    @Test fun unchangedFilteredEmptyRegainsReviewFocusAfterAResumedSearch() {
        val status = mutableStateOf(SourceChipStatus.SUCCESS)
        val reviewLabel = instrumentation.targetContext.getString(R.string.stream_review_filters)
        show(streams = { emptyList() }, hiddenByPreferencesCount = { 2 },
            sourceChips = { listOf(SourceChipItem("Synthetic sources", status.value)) })
        compose.onNodeWithText(reviewLabel).assertIsFocused()

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { status.value = SourceChipStatus.LOADING }
        compose.mainClock.advanceTimeBy(350)
        compose.onNodeWithText(reviewLabel).assertDoesNotExist()
        compose.runOnIdle { status.value = SourceChipStatus.SUCCESS }
        compose.mainClock.autoAdvance = true

        compose.onNodeWithText(reviewLabel).assertIsFocused()
    }

    @Test fun firstResultDoesNotStealFocusFromTheSourceFilterBeingBrowsed() {
        val streams = mutableStateOf(emptyList<Stream>())
        val status = mutableStateOf(SourceChipStatus.LOADING)
        val selectedAddon = mutableStateOf<String?>(null)
        val allLabel = instrumentation.targetContext.getString(R.string.stream_filter_all)
        compose.mainClock.autoAdvance = false
        show(
            streams = { streams.value },
            sourceChips = { listOf(SourceChipItem("Synthetic sources", status.value)) },
            selectedAddonFilter = { selectedAddon.value },
            onAddonFilterSelected = { selectedAddon.value = it }
        )
        compose.mainClock.advanceTimeBy(350)
        compose.onNodeWithText(allLabel).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Synthetic sources").assertIsFocused()
        compose.runOnIdle {
            assertEquals("Synthetic sources", selectedAddon.value)
            streams.value = listOf(source("First discovered source", 'c'))
            status.value = SourceChipStatus.SUCCESS
        }
        compose.mainClock.autoAdvance = true

        compose.onNodeWithText("First discovered source").assertIsDisplayed()
        compose.onNodeWithText("Synthetic sources").assertIsFocused()
    }

    @Test fun firstResultDoesNotStealFocusFromSearchDetails() {
        val streams = mutableStateOf(emptyList<Stream>())
        val status = mutableStateOf(SourceChipStatus.LOADING)
        val allLabel = instrumentation.targetContext.getString(R.string.stream_filter_all)
        val detailsLabel = instrumentation.targetContext.getString(R.string.source_search_details)
        compose.mainClock.autoAdvance = false
        show(streams = { streams.value },
            sourceChips = { listOf(SourceChipItem("Synthetic sources", status.value)) })
        compose.mainClock.advanceTimeBy(350)
        compose.onNodeWithText(allLabel).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText(detailsLabel).assertIsFocused()
        compose.runOnIdle {
            streams.value = listOf(source("First discovered source", 'c'))
            status.value = SourceChipStatus.SUCCESS
        }
        compose.mainClock.autoAdvance = true

        compose.onNodeWithText("First discovered source").assertIsDisplayed()
        compose.onNodeWithText(detailsLabel).assertIsFocused()
    }

    @Test fun firstResultReceivesFocusWhenTheUserHasNotNavigated() {
        val streams = mutableStateOf(emptyList<Stream>())
        val status = mutableStateOf(SourceChipStatus.LOADING)
        compose.mainClock.autoAdvance = false
        show(streams = { streams.value },
            sourceChips = { listOf(SourceChipItem("Synthetic sources", status.value)) })
        compose.mainClock.advanceTimeBy(350)
        compose.runOnIdle {
            streams.value = listOf(source("First discovered source", 'c'))
            status.value = SourceChipStatus.SUCCESS
        }
        compose.mainClock.autoAdvance = true

        compose.onNodeWithText("First discovered source").assertIsFocused()
    }

    @Test fun largeBatchKeepsTheRemoteOnTheSourceBeingBrowsed() = updateRows(remove = false)
    @Test fun sourceRemovalFocusesTheNeighborWithoutStartingIt() = updateRows(remove = true)

    private fun updateRows(remove: Boolean) {
        val first = source("First result", 'a')
        val chosen = source("Chosen source", 'b')
        val next = source("Next result", 'c')
        val rows = mutableStateOf(listOf(first, chosen, next))
        val selections = mutableListOf<Stream>()
        show(streams = { rows.value }, onSelected = { row, _, _ -> selections += row })
        compose.onNodeWithText("First result").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Chosen source").assertIsFocused()
        compose.runOnIdle {
            rows.value = if (remove) listOf(first, next) else List(25) { index ->
                source("Later result $index", 'd').copy(fileIdx = index)
            } + rows.value
        }
        val expected = if (remove) next else chosen
        compose.onNodeWithText(expected.name!!).assertIsDisplayed().assertIsFocused()
        compose.runOnIdle { assertEquals(emptyList<Stream>(), selections) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(expected), selections) }
        if (remove) {
            compose.runOnIdle { rows.value = listOf(first) }
            compose.onNodeWithText("First result").assertIsDisplayed().assertIsFocused()
            compose.runOnIdle { assertEquals(listOf(next), selections) }
        }
    }

    @Test fun arrivingPartySourceKeepsTheRemoteOnTheRowBeingBrowsed() {
        val rows = listOf(source("First result", 'a'), source("My selected source", 'b'))
        val shared = mutableStateOf<SharedStream?>(null)
        val chosen = mutableListOf<Stream>()
        show(streams = { rows }, sharedStream = { shared.value }, onSelected = { row, _, _ -> chosen += row })
        compose.onNodeWithText("First result").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("My selected source").assertIsFocused()

        compose.runOnIdle {
            shared.value = SharedStream("Host", source("New party source", 'c')
                .copy(url = "https://fixture.invalid/party.mp4", infoHash = null))
        }
        compose.onNodeWithText("My selected source").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(rows[1]), chosen) }
    }

    @Test fun partySourceCanReceiveInitialFocusBeforeOtherRowsAreReady() {
        val party = source("First party source", 'c').copy(url = "https://fixture.invalid/party.mp4", infoHash = null)
        show(streams = { emptyList() }, sharedStream = { SharedStream("Host", party) })
        compose.onNodeWithText("First party source").assertIsFocused()
    }

    @Test fun remoteRefreshFocusesTheFirstRecoveredSource() {
        val streams = mutableStateOf(emptyList<Stream>())
        val diagnostic = SourceSearchDiagnostics(providers = 1, failed = 1, complete = true,
            counts = mapOf(SourceSearchReason.TIMEOUT to 1))
        val retryLabel = instrumentation.targetContext.getString(R.string.source_refresh_all)
        var retries = 0
        show(streams = { streams.value }, diagnostics = listOf(diagnostic), onRetry = { retries++ })
        compose.onNodeWithText(retryLabel)
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(retryLabel).assertIsFocused()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(1, retries)
            streams.value = listOf(source("Recovered source", 'd'))
        }

        compose.onNodeWithText(retryLabel).assertIsDisplayed()
        compose.onNodeWithText("Recovered source").assertIsFocused()
    }

    @Test fun laterBetterResultDoesNotStealTheSelectedSourceFocus() {
        val first = source("Selected source", 'a')
        val later = source("Later higher bitrate source", 'b')
        val streams = mutableStateOf(listOf(first))
        val returning = mutableStateOf(false)
        val restoreHandled = AtomicBoolean(false)
        val selections = mutableListOf<Stream>()
        var selectedIndex = 0
        var selectedKey: String? = null
        show(
            streams = { streams.value },
            focusedStreamIndex = { selectedIndex },
            selectedStreamKey = { selectedKey },
            shouldRestoreFocusedStream = { returning.value },
            onRestoreFocusedStreamHandled = { restoreHandled.set(true) },
            onSelected = { selected, key, index ->
                selections += selected
                selectedKey = key
                selectedIndex = index
            }
        )
        compose.onNodeWithText("Selected source").performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText("Selected source").assertIsFocused()
        compose.runOnIdle { streams.value = listOf(later, first) }
        compose.waitForIdle()
        compose.onNodeWithText("Selected source").assertIsFocused()
        compose.onNodeWithText("Later higher bitrate source").assertIsDisplayed()
        capture("progressive-sources-stable-focus")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(listOf(first), selections)
            streams.value = listOf(first, later)
            returning.value = true
        }

        compose.waitUntil(timeoutMillis = 5_000) { restoreHandled.get() }
        compose.onNodeWithText("Selected source").assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(first, first), selections) }
    }

    @Test fun emptySearchDisplaysStructuredReasonsWithoutMediaOrAccountData() {
        val diagnostic = SourceSearchDiagnostics(providers = 4, completed = 2, failed = 2,
            complete = true, counts = mapOf(SourceSearchReason.SEASON_PACK_HIDDEN to 12,
                SourceSearchReason.RATE_LIMITED to 1, SourceSearchReason.TIMEOUT to 1))
        val detailsLabel = instrumentation.targetContext.getString(R.string.source_search_details)
        val hideDetailsLabel = instrumentation.targetContext.getString(R.string.source_hide_search_details)
        val retryLabel = instrumentation.targetContext.getString(R.string.source_refresh_all)
        val noSourcesLabel = instrumentation.targetContext.getString(R.string.stream_no_streams)
        val findingLabel = instrumentation.targetContext.getString(R.string.stream_finding_source)
        val summary = "2/4 providers completed · 1 timed out · 1 rate limited · 12 season packs hidden"
        var retries = 0
        val otherSourceStatus = mutableStateOf(SourceChipStatus.LOADING)
        // The loading chip shimmers indefinitely. Keep control of its frames until it settles.
        compose.mainClock.autoAdvance = false
        show(
            streams = { emptyList() },
            diagnostics = listOf(diagnostic),
            sourceChips = {
                listOf(SourceChipItem("Synthetic sources", SourceChipStatus.SUCCESS),
                    SourceChipItem("Other source", otherSourceStatus.value))
            },
            onRetry = { retries++ }
        )
        compose.mainClock.advanceTimeBy(350)
        compose.onNodeWithText(findingLabel).assertIsDisplayed()
        compose.onNodeWithText(retryLabel).assertDoesNotExist()
        compose.runOnIdle { otherSourceStatus.value = SourceChipStatus.ERROR }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText(summary).assertDoesNotExist()
        compose.onNodeWithText(detailsLabel).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(detailsLabel).assertIsFocused()

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(hideDetailsLabel).assertIsFocused()
        compose.onNodeWithText(summary).assertIsDisplayed()
        capture("progressive-sources-empty-diagnostics")

        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(detailsLabel).assertIsFocused()
        compose.onNodeWithText(summary).assertDoesNotExist()

        compose.onNodeWithText(noSourcesLabel).assertDoesNotExist()
        compose.onNodeWithText(retryLabel).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(retryLabel).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, retries) }
    }

    private fun show(
        streams: () -> List<Stream>,
        error: String? = null,
        sharedStream: () -> SharedStream? = { null },
        diagnostics: List<SourceSearchDiagnostics> = emptyList(),
        hiddenByPreferencesCount: () -> Int = { 0 },
        sourceChips: () -> List<SourceChipItem> = { listOf(SourceChipItem("Synthetic sources", SourceChipStatus.SUCCESS)) },
        selectedAddonFilter: () -> String? = { null },
        onAddonFilterSelected: (String?) -> Unit = {},
        focusedStreamIndex: () -> Int = { 0 },
        selectedStreamKey: () -> String? = { null },
        shouldRestoreFocusedStream: () -> Boolean = { false },
        onRestoreFocusedStreamHandled: () -> Unit = {},
        onRetry: () -> Unit = {},
        onReviewFilters: () -> Unit = {},
        onSelected: (Stream, String, Int) -> Unit = { _, _, _ -> }
    ) {
        compose.setContent {
            NuvioTheme {
                val restoring = shouldRestoreFocusedStream()
                key(restoring) {
                    RightStreamSection(isLoading = false, error = error,
                        searchDiagnostics = diagnostics, streams = streams(), availableAddons = listOf("Synthetic sources"),
                        sourceChips = sourceChips(),
                        selectedAddonFilter = selectedAddonFilter(), showFileSizeBadges = false, showAddonLogo = false,
                        badgePlacement = StreamBadgePlacement.BOTTOM, onAddonFilterSelected = onAddonFilterSelected, onRefresh = onRetry,
                        sharedStream = sharedStream(), partySource = null, onSharedStreamSelected = {}, onStreamSelected = onSelected,
                        focusedStreamIndex = focusedStreamIndex(), selectedStreamKey = selectedStreamKey(),
                        shouldRestoreFocusedStream = restoring,
                        onRestoreFocusedStreamHandled = onRestoreFocusedStreamHandled, onRetry = onRetry, hazeState = null,
                        hiddenByPreferencesCount = hiddenByPreferencesCount(), onReviewFilters = onReviewFilters,
                        modifier = Modifier.fillMaxSize().background(NuvioTheme.colors.Background))
                }
            }
        }
    }

    private fun source(name: String, hash: Char) = Stream(name, "Show.S01E04.mkv", null, null, null,
        hash.toString().repeat(40), null, null, null, "Synthetic sources", null)

    private fun hiddenHint(count: Int) = instrumentation.targetContext.resources.getQuantityString(
        R.plurals.stream_hidden_by_filters_hint, count, count)

    private fun capture(name: String) {
        compose.waitForIdle()
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.getExternalFilesDir(null)!!, "$name.png").outputStream().use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        screenshot.recycle()
    }
}
