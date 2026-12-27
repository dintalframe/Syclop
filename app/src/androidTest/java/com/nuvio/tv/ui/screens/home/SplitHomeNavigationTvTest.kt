package com.nuvio.tv.ui.screens.home

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SplitHomeNavigationTvTest {
    @get:Rule val compose = createComposeRule()

    @Test fun freshEntryAlreadyFocusesResumeAndSelectKeepsExactEpisode() {
        val fixture = Fixture()
        render(fixture)
        compose.onNodeWithTag("split_resume_cw_inprogress_resume_one_1_3").assertIsFocused()
        compose.onNodeWithTag("split_gallery_caption").assertTextContains("Gallery first")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf(fixture.progress[0]), fixture.played) }
    }

    @Test fun oneRightEntersGalleryAndLeftRestoresTheLastResumeItem() {
        val fixture = Fixture()
        render(fixture)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("split_resume_cw_inprogress_resume_two_1_3").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        gallery("Gallery first").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.onNodeWithTag("split_resume_cw_inprogress_resume_two_1_3").assertIsFocused()
        compose.onNodeWithTag("split_gallery_caption").assertTextContains("Gallery first")
    }

    @Test fun rtlUsesLeftIntoTheGalleryAndRightBackToResume() {
        val fixture = Fixture().apply { rtl = true }
        render(fixture)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        gallery("Gallery first").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithTag("split_resume_cw_inprogress_resume_one_1_3").assertIsFocused()
    }

    @Test fun returningHeaderOwnershipDoesNotBecomeFreshResumeEntry() {
        val fixture = Fixture()
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Content(fixture) }
        compose.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Home", substring = false).assertIsFocused()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithText("Home", substring = false).assertIsFocused()
    }

    @Test fun automaticStartupHeaderFocusYieldsToResumeOnceRealContentArrives() {
        val fixture = Fixture().apply { mounted = false }
        render(fixture)
        // Simulate Android's default focus during the real HomeScreen startup gate, with no input.
        compose.onNodeWithText("Home", substring = false)
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.runOnIdle { fixture.mounted = true }
        compose.waitForIdle()
        compose.onNodeWithTag("split_resume_cw_inprogress_resume_one_1_3").assertIsFocused()
    }

    @Test fun automaticStartupHeaderFocusYieldsToTheFirstRealTileWithoutHistory() {
        val fixture = Fixture().apply { mounted = false; progress = emptyList() }
        render(fixture)
        compose.onNodeWithText("Home", substring = false)
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.runOnIdle { fixture.mounted = true }
        compose.waitForIdle()
        gallery("Gallery first").assertIsFocused()
    }

    @Test fun bareEmptyHomeFocusesSearchAndSelectOpensIt() {
        val selected = mutableListOf<String>()
        var mounted by mutableStateOf(false)
        compose.setContent {
            NuvioTheme {
                HomeBrowseScaffold(HomeBrowseSection.HOME, onSelect = {}) { tab, _ ->
                    if (mounted) HomeSourceEmptyState(message = "No catalogs", tabFocus = tab,
                        onSetupSources = null, onNavigateToSearch = { selected += "search" }, claimFreshFocus = true)
                }
            }
        }
        compose.onNodeWithText("Home", substring = false)
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        compose.runOnIdle { mounted = true }
        compose.waitForIdle()
        compose.onNodeWithTag("home_empty_search").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf("search"), selected) }
    }

    @Test fun emptyHomeKeepsSetupPrimaryAndSearchWithinReach() {
        val selected = mutableListOf<String>()
        compose.setContent {
            NuvioTheme {
                HomeBrowseScaffold(HomeBrowseSection.HOME, onSelect = {}) { tab, _ ->
                    HomeSourceEmptyState(message = "No providers", tabFocus = tab,
                        onSetupSources = { selected += "setup" },
                        onNavigateToSearch = { selected += "search" }, claimFreshFocus = true)
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("home_empty_setup").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf("setup"), selected) }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("home_empty_search").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf("setup", "search"), selected) }
    }

    @Test fun headerInteractionBeforeContentArrivesPreventsEntryAndRefreshFromStealingFocus() {
        val fixture = Fixture().apply { mounted = false }
        render(fixture)
        val home = compose.onNodeWithText("Home", substring = false)
        home.performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        compose.runOnIdle { fixture.mounted = true }
        compose.waitForIdle()
        home.assertIsFocused()
        compose.runOnIdle { fixture.titles = listOf(card("new", "Arrived later")) + fixture.titles }
        compose.waitForIdle()
        home.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithTag("split_resume_cw_inprogress_resume_one_1_3").assertIsFocused()
    }

    @Test fun disabledContinueWatchingEntersARealGalleryTile() {
        val fixture = Fixture().apply { progressEnabled = false }
        render(fixture)
        gallery("Gallery first").assertIsFocused()
    }

    @Test fun anEmptyWatchHistoryEntersARealGalleryTile() {
        val fixture = Fixture().apply { progress = emptyList() }
        render(fixture)
        gallery("Gallery first").assertIsFocused()
    }

    @Test fun delayedHistoryLeavesTheSelectedGalleryTitleAndItsActionInPlace() {
        val fixture = Fixture()
        val history = fixture.progress
        fixture.progress = emptyList()
        fixture.loading = true
        render(fixture)
        gallery("Gallery first").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        gallery("Gallery second").assertIsFocused()

        compose.runOnIdle {
            fixture.progress = history
            fixture.loading = false
        }
        compose.waitForIdle()
        gallery("Gallery second").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf("second"), fixture.opened) }
    }

    @Test fun returnFromDetailsRestoresTheSameGalleryTitleAfterAnInsertion() {
        val fixture = Fixture()
        render(fixture)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        gallery("Gallery second").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(listOf("second"), fixture.opened)
            assertTrue(fixture.saved.hasSavedFocus)
            fixture.titles = listOf(card("new", "Arrived later")) + fixture.titles
            fixture.visible = true
        }
        compose.waitForIdle()
        gallery("Gallery second").assertIsFocused()
    }

    @Test fun returnWaitsForTheSavedSecondCatalogToReload() {
        val fixture = Fixture().apply { secondCatalog = listOf(card("third", "Gallery third")) }
        render(fixture)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        gallery("Gallery third").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertTrue(fixture.saved.hasSavedFocus)
            fixture.secondCatalog = emptyList()
            fixture.loading = true
            fixture.visible = true
        }
        compose.waitForIdle()
        gallery("Gallery first").assertIsNotFocused()
        compose.runOnIdle {
            fixture.secondCatalog = listOf(card("third", "Gallery third"))
            fixture.loading = false
        }
        compose.waitForIdle()
        gallery("Gallery third").assertIsFocused()
    }

    private fun render(fixture: Fixture) {
        compose.setContent { Content(fixture) }
        compose.waitForIdle()
    }

    @Composable
    private fun Content(fixture: Fixture) {
        CompositionLocalProvider(LocalLayoutDirection provides if (fixture.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            NuvioTheme {
                if (fixture.visible) HomeBrowseScaffold(HomeBrowseSection.HOME, onSelect = {}) { _, _ ->
                    if (fixture.mounted) {
                        val context = LocalContext.current
                        val rows = listOf(CatalogRow("split-fixture", "Split fixture", "https://example.invalid",
                            "gallery", "Your gallery", ContentType.MOVIE, items = fixture.titles,
                            supportsSkip = false, hasMore = false)) +
                            if (fixture.secondCatalog.isNotEmpty()) listOf(CatalogRow("split-fixture", "Split fixture",
                                "https://example.invalid", "second-gallery", "Second gallery", ContentType.MOVIE,
                                items = fixture.secondCatalog, supportsSkip = false, hasMore = false)) else emptyList()
                        val state = HomeUiState(catalogRows = rows, homeRows = rows.map(HomeRow::Catalog),
                            continueWatchingItems = fixture.progress, continueWatchingEnabled = fixture.progressEnabled,
                            isLoading = fixture.loading, layoutPreferencesReady = true, catalogTypeSuffixEnabled = false)
                        val presentation = remember(fixture.titles, fixture.secondCatalog, fixture.progressEnabled, fixture.progress) {
                            buildModernHomePresentation(ModernHomePresentationInput(state.homeRows, rows,
                                if (fixture.progressEnabled) fixture.progress else emptyList(), emptyList(), false,
                                false, false, false, localeTag = "en"), ModernCarouselRowBuildCache(), context)
                        }
                        ModernHomeContent(uiState = state, modernPresentation = presentation, focusState = fixture.saved,
                            splitHomeEnabled = true,
                            onNavigateToDetail = { id, _, _ -> fixture.opened += id; fixture.visible = false },
                            onContinueWatchingClick = { fixture.played += it },
                            onRequestTrailerPreview = { _, _, _, _ -> }, onLoadMoreCatalog = { _, _, _ -> },
                            onRemoveContinueWatching = { _, _, _, _ -> },
                            onSaveFocusState = { vi, vo, rk, ik, rs, ra, ri, ii ->
                                fixture.saved = HomeScreenFocusState(vi, vo, rk, ik, ri, ii, rs, ra, hasSavedFocus = true)
                            })
                    }
                }
            }
        }
    }

    private fun gallery(title: String) = compose.onNode(hasContentDescription(title) and isFocusable())
    private fun press(key: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(key)
        compose.waitForIdle()
    }

    private class Fixture {
        var visible by mutableStateOf(true)
        var mounted by mutableStateOf(true)
        var progressEnabled by mutableStateOf(true)
        var rtl = false
        var loading by mutableStateOf(false)
        var secondCatalog by mutableStateOf<List<MetaPreview>>(emptyList())
        var titles by mutableStateOf(listOf(card("first", "Gallery first"), card("second", "Gallery second")))
        var saved = HomeScreenFocusState()
        val opened = mutableListOf<String>()
        val played = mutableListOf<ContinueWatchingItem>()
        var progress by mutableStateOf<List<ContinueWatchingItem>>(listOf("one", "two").map { suffix ->
            ContinueWatchingItem.InProgress(WatchProgress("resume_$suffix", "series", "Resume $suffix",
                null, null, null, "resume_$suffix:1:3", 1, 3, "The Other Side", 90_000, 240_000, 1L))
        })
    }

    companion object {
        private fun card(id: String, title: String) = MetaPreview(id = id, type = ContentType.MOVIE,
            name = title, poster = null, posterShape = PosterShape.POSTER, background = null, logo = null,
            description = "A real fixture title.", releaseInfo = "2026", imdbRating = null, genres = emptyList())
    }
}
