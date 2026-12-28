package com.nuvio.tv.ui.screens.stream

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.core.streams.StreamBadgePlacement
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.player.PlayerUiState
import com.nuvio.tv.ui.screens.player.StreamSourcesSidePanel
import com.nuvio.tv.ui.screens.player.EpisodesSidePanel
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.theme.NuvioTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Real native source surfaces with synthetic data; no account, resolver or playback URL. */
@RunWith(AndroidJUnit4::class)
class SourceMenuPresentationTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun providerAndTechnicalFactsRemainVisibleWhenArtworkIsDisabled() {
        val stream = source("A very long release name that needs room to wrap across the source card", 'a')
            .copy(title = "Movie.2160p.HEVC.HDR10.35.Mbps.mkv", description = "35 Mbps")
        var selected: Stream? = null
        compose.setContent {
            NuvioTheme {
                Column(Modifier.fillMaxSize().background(NuvioTheme.colors.Background).padding(48.dp)) {
                    Box(Modifier.width(520.dp)) {
                        StreamCard(stream, showFileSizeBadges = false, showAddonLogo = false,
                            badgePlacement = StreamBadgePlacement.BOTTOM, onClick = { selected = stream })
                    }
                }
            }
        }
        compose.onNodeWithText("Fixture provider", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Reported quality (unverified):", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Reported bitrate: 35.0 Mbps (unverified)").assertIsDisplayed()
        focus(stream.name!!)
        capture("source-card-readable-facts")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(stream, selected) }
    }

    @Test fun browsingAnotherSourceKeepsPlayingStatusOnTheActualSourceWithLargeRtlText() {
        val playing = source("مصدر العرض الحالي طويل بما يكفي ليأخذ سطرين من النص", 'a')
        val alternative = source("Alternative release", 'b')
        val state = mutableStateOf(PlayerUiState(title = "Orbit", contentName = "Orbit",
            currentSeason = 2, currentEpisode = 3, currentEpisodeTitle = "The Other Side",
            currentStreamInfoHash = playing.infoHash, currentStreamAddonName = playing.addonName,
            sourceAllStreams = listOf(playing, alternative), sourceFilteredStreams = listOf(playing, alternative),
            showFileSizeBadges = false, showAddonLogo = false))
        var selected: Stream? = null
        compose.setContent {
            NuvioTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.25f),
                    LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background),
                        contentAlignment = Alignment.CenterEnd) {
                        StreamSourcesSidePanel(state.value, remember { FocusRequester() }, onClose = {},
                            onReload = {}, onAddonFilterSelected = {}, onStreamSelected = { selected = it },
                            resumePositionMs = 1_934_000L)
                    }
                }
            }
        }
        focus(alternative.name!!)
        compose.onNodeWithText(playing.name!!).assertIsSelected()
        compose.onNodeWithText(alternative.name!!).assertIsNotSelected()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.sources_playing)).assertIsDisplayed()
        compose.onNodeWithText("The Other Side", substring = true).assertIsDisplayed()
        capture("player-sources-large-rtl")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(alternative, selected) }
    }

    @Test fun fullMoviePickerKeepsContentAndProvidersVisibleWhileNavigatingRealSourceRows() {
        showFullPicker(isEpisode = false)
    }

    @Test fun fullEpisodePickerKeepsTheExactEpisodeContextWhileNavigatingRealSourceRows() {
        showFullPicker(isEpisode = true)
    }

    @Test fun artlessBackdropPaintsTheThemeBackgroundInsteadOfTheHostWindow() {
        var background = Color.Unspecified
        compose.setContent {
            NuvioTheme {
                background = NuvioTheme.colors.Background
                StreamBackdrop(backdrop = null, isLoading = false,
                    modifier = Modifier.testTag("artless_source_backdrop"))
            }
        }
        val pixels = compose.onNodeWithTag("artless_source_backdrop").captureToImage().toPixelMap()
        val center = pixels[pixels.width / 2, pixels.height / 2]
        assertEquals(background.red, center.red, 0.01f)
        assertEquals(background.green, center.green, 0.01f)
        assertEquals(background.blue, center.blue, 0.01f)
        assertTrue("The artless source backdrop stays opaque", center.alpha > 0.99f)
    }

    private fun showFullPicker(isEpisode: Boolean) {
        val first = source("4K cinema release", 'a').copy(description = "HEVC · HDR10 · 5.1")
        val second = source("1080p smaller download", 'b')
        var selected: Stream? = null
        compose.setContent {
            NuvioTheme {
                Box(Modifier.fillMaxSize()) {
                    StreamBackdrop(backdrop = null, isLoading = false)
                    Row(Modifier.fillMaxSize()) {
                        LeftContentSection(title = "The Midnight Signal", logo = null,
                            isEpisode = isEpisode, season = 2.takeIf { isEpisode }, episode = 3.takeIf { isEpisode },
                            episodeName = "The Other Side".takeIf { isEpisode }, runtime = if (isEpisode) 47 else 107,
                            genres = "Mystery · Science fiction", year = "2026", resumeText = "Continue at 32:14",
                            modifier = Modifier.weight(0.34f).fillMaxHeight())
                        RightStreamSection(isLoading = false, error = null,
                            searchDiagnostics = emptyList(), streams = listOf(first, second),
                            availableAddons = listOf("Fixture provider"),
                            sourceChips = listOf(SourceChipItem("Fixture provider", SourceChipStatus.SUCCESS)),
                            selectedAddonFilter = null, showFileSizeBadges = false, showAddonLogo = false,
                            badgePlacement = StreamBadgePlacement.BOTTOM, onAddonFilterSelected = {}, onRefresh = {},
                            sharedStream = null, partySource = null, onSharedStreamSelected = {},
                            onStreamSelected = { stream, _, _ -> selected = stream }, focusedStreamIndex = 0,
                            shouldRestoreFocusedStream = false, onRestoreFocusedStreamHandled = {}, onRetry = {},
                            hazeState = null, modifier = Modifier.weight(0.66f).fillMaxHeight())
                    }
                }
            }
        }
        compose.onNodeWithText("The Midnight Signal").assertIsDisplayed()
        compose.onNodeWithText("Fixture provider").assertIsDisplayed()
        if (isEpisode) {
            compose.onNodeWithText("The Other Side").assertIsDisplayed()
            compose.onNodeWithText("47m").assertIsDisplayed()
        } else {
            compose.onNodeWithText("Mystery · Science fiction").assertIsDisplayed()
            compose.onNodeWithText("2026 · 1h 47m").assertIsDisplayed()
        }
        focus(first.name!!)
        // Layout/semantics can be ready while AnimatedVisibility has not reached the display.
        compose.mainClock.advanceTimeBy(600)
        waitForRenderedText(instrumentation.targetContext.resources.getQuantityString(
            R.plurals.split_watch_source_count, 2, 2))
        waitForRenderedText(first.name!!)
        compose.onNodeWithText("HEVC · HDR10 · 5.1").assertDoesNotExist()
        compose.onNodeWithText("Reported quality (unverified): 4K (2160p) · HEVC · HDR10 · 5.1")
            .assertIsDisplayed()
        compose.onNodeWithText("Continue at 32:14").assertIsDisplayed()
        capture(if (isEpisode) "full-episode-source-picker" else "full-movie-source-picker")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(second.name!!).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(second, selected) }
    }

    @Test fun playerShowsTheCurrentSourceWhileRemoteFocusAndSelectionStayOnAnAlternative() {
        val playing = source("4K cinema release", 'a')
        val alternative = source("1080p smaller download", 'b')
        var selected: Stream? = null
        compose.setContent {
            NuvioTheme {
                Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background),
                    contentAlignment = Alignment.CenterEnd) {
                    StreamSourcesSidePanel(PlayerUiState(contentName = "The Midnight Signal",
                        currentSeason = 2, currentEpisode = 3, currentEpisodeTitle = "The Other Side",
                        sourceAllStreams = listOf(playing, alternative), sourceFilteredStreams = listOf(playing, alternative),
                        sourceAvailableAddons = listOf("Fixture provider"),
                        sourceChips = listOf(SourceChipItem("Fixture provider", SourceChipStatus.SUCCESS)),
                        currentStreamInfoHash = playing.infoHash, currentStreamAddonName = playing.addonName,
                        showAddonLogo = false, showFileSizeBadges = false), remember { FocusRequester() },
                        onClose = {}, onReload = {}, onAddonFilterSelected = {},
                        onStreamSelected = { selected = it }, resumePositionMs = 1_934_000L)
                }
            }
        }
        focus(alternative.name!!)
        compose.onNodeWithText(playing.name!!).assertIsSelected()
        compose.onNodeWithText(alternative.name!!).assertIsNotSelected()
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.sources_playing)).assertIsDisplayed()
        capture("player-sources-current-and-focused")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(alternative, selected) }
    }

    @Test fun laterEpisodeResultsKeepFocusedSourceAndTheBackActionReturnsToEpisodes() {
        val first = source("Selected episode source", 'a')
        val later = source("Later episode source", 'b')
        val state = mutableStateOf(PlayerUiState(showEpisodeStreams = true, contentName = "The Midnight Signal",
            episodeStreamsSeason = 2, episodeStreamsEpisode = 4, episodeStreamsTitle = "After the Signal",
            episodeAllStreams = listOf(first), episodeFilteredStreams = listOf(first),
            episodeAvailableAddons = listOf("Fixture provider"),
            episodeSourceChips = listOf(SourceChipItem("Fixture provider", SourceChipStatus.SUCCESS)),
            showAddonLogo = false, showFileSizeBadges = false))
        var selected: Stream? = null
        var backs = 0
        compose.setContent {
            NuvioTheme {
                Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background),
                    contentAlignment = Alignment.CenterEnd) {
                    EpisodesSidePanel(state.value, remember { FocusRequester() }, remember { FocusRequester() },
                        onClose = {}, onBackToEpisodes = { backs++; state.value = state.value.copy(showEpisodeStreams = false) },
                        onReloadEpisodeStreams = {}, onSeasonSelected = {}, onAddonFilterSelected = {},
                        onEpisodeSelected = {}, onStreamSelected = { selected = it })
                }
            }
        }
        focus(first.name!!)
        compose.runOnIdle { state.value = state.value.copy(episodeAllStreams = listOf(later, first),
            episodeFilteredStreams = listOf(later, first)) }
        compose.onNodeWithText(first.name!!).assertIsFocused()
        compose.onNodeWithText("The Midnight Signal").assertIsDisplayed()
        compose.onNodeWithText("After the Signal", substring = true).assertIsDisplayed()
        capture("player-other-episode-sources")
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(first, selected) }
        val back = instrumentation.targetContext.getString(R.string.episodes_panel_back)
        focus(back)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, backs) }
        compose.onNodeWithText(instrumentation.targetContext.getString(R.string.episodes_panel_title)).assertIsDisplayed()
    }

    @Test fun playerRetryRemainsReachableFromCloseWhenThereAreNoProviderChips() {
        var reloads = 0
        compose.setContent {
            NuvioTheme {
                StreamSourcesSidePanel(PlayerUiState(), remember { FocusRequester() }, onClose = {},
                    onReload = { reloads++ }, onAddonFilterSelected = {}, onStreamSelected = {})
            }
        }
        val retry = instrumentation.targetContext.getString(R.string.source_refresh_all)
        compose.onNodeWithText(retry).assertIsFocused()
        focus(instrumentation.targetContext.getString(R.string.sources_close))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(retry).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, reloads) }
    }

    @Test fun episodeRetryRemainsReachableFromBackWhenThereAreNoProviderChips() {
        var reloads = 0
        compose.setContent {
            NuvioTheme {
                EpisodesSidePanel(PlayerUiState(showEpisodeStreams = true),
                    remember { FocusRequester() }, remember { FocusRequester() }, onClose = {},
                    onBackToEpisodes = {}, onReloadEpisodeStreams = { reloads++ }, onSeasonSelected = {},
                    onAddonFilterSelected = {}, onEpisodeSelected = {}, onStreamSelected = {})
            }
        }
        val retry = instrumentation.targetContext.getString(R.string.source_refresh_all)
        compose.onNodeWithText(retry).assertIsDisplayed().assertIsFocused()
        focus(instrumentation.targetContext.getString(R.string.episodes_panel_back))
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText(retry).assertIsFocused()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, reloads) }
    }

    private fun focus(text: String) {
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.onNodeWithText(text).assertIsFocused()
    }

    private fun source(name: String, hash: Char) = Stream(name, null, null, null, null,
        hash.toString().repeat(40), null, null, null, "Fixture provider", null)

    private fun waitForRenderedText(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true)
        compose.waitUntil(timeoutMillis = 5_000) {
            val pixels = node.captureToImage().toPixelMap()
            var light = 0
            var dark = 0
            for (y in 0 until pixels.height step 2) {
                for (x in 0 until pixels.width step 2) {
                    // Both the menu surface and the tinted focus fill must have readable text.
                    val luminance = pixels[x, y].luminance()
                    if (luminance > 0.35f) light++
                    if (luminance < 0.045f) dark++
                }
            }
            light >= 10 && dark >= 10
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.getExternalFilesDir(null)!!, "$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }
}
