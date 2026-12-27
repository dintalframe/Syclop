package com.nuvio.tv.ui.screens.home

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.tv.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.LocalContentFocusRequester
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.HomeImdbRatingsVisibility
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.theme.NuvioTheme
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real category presentation, entry, header and card focus with synthetic metadata only.
 * No ViewModel, account, repository, image URL, source search or player is created.
 */
@RunWith(AndroidJUnit4::class)
class HomeCategoryNavigationTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test
    fun explicitFullScreenBackdropPreferenceKeepsItsCategoryPresentation() {
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(HomeBrowseSection.MOVIES to listOf(
            row("fullscreen", card("fullscreen", "Full screen movie", ContentType.MOVIE))
        )))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("fullscreen"))
        compose.onNodeWithTag("category_spotlight").assertIsDisplayed()
        compose.runOnIdle { fixture.fullScreenBackdrop.value = true }
        compose.onNodeWithTag("category_spotlight").assertDoesNotExist()
        // The preexisting full-screen scene has separate image and gradient layers.
        compose.onAllNodes(hasTestTag("category_fullscreen_artwork")).assertCountEquals(2)
        focusHeader(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Full screen movie")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.MOVIES)
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun artlessSpotlightNeverBorrowsAnotherTitleArtworkAndUsesItsOwnPoster() {
        val illustrated = card("illustrated", "Illustrated movie", ContentType.MOVIE)
            .copy(background = localArtwork(R.drawable.syclop_primary_head_512))
        val artless = card("artless", "Artless movie", ContentType.MOVIE)
        val poster = card("poster", "Own poster movie", ContentType.MOVIE)
            .copy(poster = localArtwork(R.drawable.syclop_app_icon_512))
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(HomeBrowseSection.MOVIES to listOf(
            row("artwork", illustrated, artless, poster)
        )))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("artwork"))
        compose.waitUntil(10_000) { artworkHasContent() }
        focusHeader(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertCardFocused("Artless movie")
        compose.onNodeWithTag("category_spotlight_title").assertTextEquals("Artless movie")
        compose.waitUntil(10_000) { !artworkHasContent() }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertCardFocused("Own poster movie")
        compose.waitUntil(10_000) { artworkHasContent() }
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun sameTitleArtworkArrivingLaterUpdatesTheSpotlightPane() {
        val initial = card("late-artwork", "Late artwork movie", ContentType.MOVIE)
        val initialRow = row("late-artwork", initial)
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(HomeBrowseSection.MOVIES to listOf(initialRow)))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("late-artwork"))
        assertTrue(!artworkHasContent())
        compose.runOnIdle {
            fixture.rows.value = mapOf(HomeBrowseSection.MOVIES to listOf(initialRow.copy(
                items = listOf(initial.copy(background = localArtwork(R.drawable.syclop_primary_head_512))))))
        }
        compose.waitUntil(10_000) { artworkHasContent() }
        compose.onNodeWithTag("category_spotlight_title").assertTextEquals("Late artwork movie")
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun spotlightPreservesHeroRatingPreferenceAndConfiguredProviderOrder() {
        val rated = card("rated", "Rated movie", ContentType.MOVIE).copy(imdbRating = 8.4f,
            mdbListRatings = MDBListRatings(imdb = 8.4, tmdb = 7.1, trakt = 92.0))
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(HomeBrowseSection.MOVIES to listOf(row("rated", rated))))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("rated"))
        val rating = hasAnyAncestor(hasTestTag("category_spotlight_ratings"))
        compose.onNode(hasText("8.4") and rating).assertIsDisplayed()
        compose.runOnIdle { fixture.mdbListHero.value = true }
        val tmdb = compose.onNode(hasText("7.1") and rating).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val imdb = compose.onNode(hasText("8.4") and rating).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val trakt = compose.onNode(hasText("92") and rating).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(tmdb.left < imdb.left && imdb.left < trakt.left)
        compose.runOnIdle { fixture.ratingsVisibility.value = HomeImdbRatingsVisibility.HIDE_ALL }
        compose.onNodeWithTag("category_spotlight_ratings").assertDoesNotExist()
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun categorySpotlightIsFramedAndFollowsRemoteSelectionWithoutTakingFocus() {
        val movies = row("spotlight", card("first", "First spotlight movie", ContentType.MOVIE),
            card("second", "Second spotlight movie", ContentType.MOVIE))
            .copy(addonName = "Trakt", catalogName = "Trending this week")
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(HomeBrowseSection.MOVIES to listOf(movies)))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("spotlight"))
        focusHeader(HomeBrowseSection.MOVIES)
        compose.onNodeWithTag("category_spotlight").assertIsDisplayed()
        compose.onNodeWithTag("category_spotlight_artwork").assertIsDisplayed()
        compose.onNodeWithTag("category_spotlight_title").assertTextEquals("First spotlight movie")
        compose.onNodeWithText("Trakt · Trending this week").assertIsDisplayed()
        compose.onNodeWithTag("category_spotlight_synopsis").assertIsDisplayed()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("First spotlight movie")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertCardFocused("Second spotlight movie")
        compose.onNodeWithTag("category_spotlight_title").assertTextEquals("Second spotlight movie")
        capture("category-framed-spotlight")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Second spotlight movie")
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun categoryDetailBackRestoresExactPosterWithoutExtraDown() {
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(HomeBrowseSection.MOVIES to listOf(
            row("return", card("first", "First return movie", ContentType.MOVIE),
                card("remembered", "Remembered return movie", ContentType.MOVIE))
        )))
        lateinit var owner: FixtureLifecycle
        instrumentation.runOnMainSync {
            owner = FixtureLifecycle().also { it.registry.currentState = Lifecycle.State.RESUMED }
        }
        fixture.lifecycleOwner = owner
        fixture.navigateToDetail = true
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("return"))
        focusHeader(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertCardFocused("Remembered return movie")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Details for fixture:remembered").assertIsDisplayed()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        press(KeyEvent.KEYCODE_BACK)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("return"))
        compose.onNode(hasText("Remembered return movie") and isFocusable()).assertIsNotFocused()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        assertCardFocused("Remembered return movie")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Remembered return movie")
    }

    @Test
    fun headerInputWhileReturnCatalogIsDelayedCancelsOnlyThatReturn() {
        val returningRow = row("delayed-return", card("first", "First delayed movie", ContentType.MOVIE),
            card("remembered", "Remembered delayed movie", ContentType.MOVIE))
        val fixture = Fixture(HomeBrowseSection.MOVIES,
            mapOf(HomeBrowseSection.MOVIES to listOf(returningRow)))
        fixture.navigateToDetail = true
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("delayed-return"))
        focusHeader(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Details for fixture:remembered").assertIsDisplayed()
        compose.runOnIdle { fixture.rows.value = emptyMap() }
        press(KeyEvent.KEYCODE_BACK)
        waitForRows(fixture, HomeBrowseSection.MOVIES, emptyList())
        focusHeader(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.runOnIdle { fixture.rows.value = mapOf(HomeBrowseSection.MOVIES to listOf(returningRow)) }
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("delayed-return"))
        assertHeaderFocused(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Remembered delayed movie")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText("Details for fixture:remembered").assertIsDisplayed()
        press(KeyEvent.KEYCODE_BACK)
        assertCardFocused("Remembered delayed movie")
    }

    @Test
    fun framedSpotlightMirrorsArtworkAndKeepsLargeTextRemoteNavigation() {
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(HomeBrowseSection.MOVIES to listOf(
            row("rtl", card("first", "First large text movie", ContentType.MOVIE),
                card("second", "Second large text movie", ContentType.MOVIE))
        )))
        show(fixture, direction = LayoutDirection.Rtl, fontScale = 1.3f)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("rtl"))
        val frame = compose.onNodeWithTag("category_spotlight").fetchSemanticsNode().boundsInRoot
        val artwork = compose.onNodeWithTag("category_spotlight_artwork").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithTag("category_spotlight_title").fetchSemanticsNode().boundsInRoot
        assertTrue(artwork.width < frame.width * 0.5f)
        assertTrue(artwork.left < title.left)
        assertTrue(title.top >= frame.top && title.bottom <= frame.bottom)
        focusHeader(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("First large text movie")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertCardFocused("Second large text movie")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.MOVIES)
        capture("category-framed-spotlight-rtl-large-text")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertHeaderFocused(HomeBrowseSection.TV)
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun emptyHomeSetupIsReachedAndActivatedWithRemote() {
        val canManageSources = mutableStateOf(true)
        val requests = AtomicInteger()
        val openSources: () -> Unit = { requests.incrementAndGet() }
        val label = instrumentation.targetContext.getString(R.string.essential_addon_setup_title)
        compose.setContent {
            NuvioTheme {
                HomeBrowseScaffold(HomeBrowseSection.HOME, onSelect = {}) { tabFocus, _ ->
                    HomeSourceEmptyState(
                        message = "No content sources",
                        tabFocus = tabFocus,
                        onSetupSources = openSources.takeIf { canManageSources.value }
                    )
                }
            }
        }

        focusHeader(HomeBrowseSection.HOME)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused(label)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.HOME)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, requests.get())

        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.runOnIdle { canManageSources.value = false }
        compose.onNodeWithText(label).assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertHeaderFocused(HomeBrowseSection.HOME)
        assertEquals(1, requests.get())
    }

    @Test
    fun lateHomeBodyCannotStealHeaderAndDownRestoresRememberedCard() {
        val mounted = mutableStateOf(false)
        val ready = AtomicReference(false)
        val requests = AtomicInteger()
        val homeRows = listOf(row("late-home", card("home-first", "First Home fixture card"),
            card("home-second", "Remembered Home fixture card")))
        compose.setContent {
            NuvioTheme {
                HomeBrowseScaffold(HomeBrowseSection.HOME, onSelect = {}) { _, _ ->
                    if (mounted.value) {
                        val state = HomeUiState(catalogRows = homeRows, homeRows = homeRows.map(HomeRow::Catalog),
                            isLoading = false, layoutPreferencesReady = true,
                            modernLandscapePostersEnabled = true, continueWatchingEnabled = false,
                            heroEnrichmentEnabled = false, catalogTypeSuffixEnabled = false,
                            focusedPosterBackdropTrailerEnabled = false, focusedPosterBackdropExpandEnabled = false)
                        val prepared = rememberHomeCategoryPresentation(HomeBrowseSection.HOME, 1L, 1L, homeRows, state)
                        SideEffect { ready.set(prepared.current && prepared.presentation.rows.list.isNotEmpty()) }
                        if (prepared.presentation.rows.list.isNotEmpty()) ModernHomeContent(
                            uiState = state, modernPresentation = prepared.presentation,
                            focusState = HomeScreenFocusState(), // Keep Home's real default automatic entry enabled.
                            onNavigateToDetail = { _, _, _ -> requests.incrementAndGet() },
                            onContinueWatchingClick = { requests.incrementAndGet() },
                            onRequestTrailerPreview = { _, _, _, _ -> requests.incrementAndGet() },
                            onLoadMoreCatalog = { _, _, _ -> requests.incrementAndGet() },
                            onRemoveContinueWatching = { _, _, _, _ -> requests.incrementAndGet() },
                            onSaveFocusState = { _, _, _, _, _, _, _, _ -> }
                        )
                    }
                }
            }
        }
        focusHeader(HomeBrowseSection.HOME)
        // Home's real body appears only after catalog preparation, later than its header.
        compose.runOnIdle { mounted.value = true }
        compose.waitUntil(timeoutMillis = 15_000) { ready.get() }
        compose.waitForIdle()
        assertHeaderFocused(HomeBrowseSection.HOME)
        capture("category-home-late-header")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("First Home fixture card")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertCardFocused("Remembered Home fixture card")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.HOME)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Remembered Home fixture card")
        capture("category-home-remembered-entry")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.HOME)
        assertEquals(0, requests.get())
    }

    @Test
    fun lateAnimeCatalogKeepsFocusedCardAndOneUpReturnsToHeader() {
        val ready = row("anime-ready", card("anime-ready", "Ready anime card", anime = true))
        val late = row("anime-late", card("anime-late", "Late anime card", anime = true))
        val fixture = Fixture(HomeBrowseSection.ANIME, mapOf(HomeBrowseSection.ANIME to listOf(ready)))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.ANIME, listOf("anime-ready"))
        focusHeader(HomeBrowseSection.ANIME)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Ready anime card")

        // The earlier request finishes only after a later request's card is already focused.
        compose.runOnIdle { fixture.rows.value = mapOf(HomeBrowseSection.ANIME to listOf(late, ready)) }
        waitForRows(fixture, HomeBrowseSection.ANIME, listOf("anime-ready", "anime-late"))
        assertCardFocused("Ready anime card")
        capture("category-anime-late-arrival")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.ANIME)
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun lateKidsGroupKeepsSafeEntryAndOneUpReturnsToHeader() {
        val family = card("kids-family", "Safe family card", rating = "TV-Y")
        val science = card("kids-science", "Safe science card", rating = "TV-G", genres = listOf("Science", "Documentary"))
        val original = row("kids", family)
        assertEquals(KidsBrowseGroup.SHOWS, HomeBrowseRules.kidsGroup(family, original))
        assertEquals(KidsBrowseGroup.SCIENCE, HomeBrowseRules.kidsGroup(science, original))
        val fixture = Fixture(HomeBrowseSection.KIDS, mapOf(HomeBrowseSection.KIDS to listOf(original)))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.KIDS, listOf(groupedRow("kids", KidsBrowseGroup.SHOWS)))
        focusHeader(HomeBrowseSection.KIDS)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Safe family card")

        compose.runOnIdle {
            fixture.rows.value = mapOf(HomeBrowseSection.KIDS to listOf(original.copy(items = listOf(science, family))))
        }
        waitForRows(fixture, HomeBrowseSection.KIDS, listOf(groupedRow("kids", KidsBrowseGroup.SHOWS), groupedRow("kids", KidsBrowseGroup.SCIENCE)))
        assertCardFocused("Safe family card")
        capture("category-kids-late-group")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.KIDS)
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun filteredCatalogMoreActionIsReachableBelowPopulatedCategory() {
        val ready = row("kids", card("kids-family", "Safe family card", rating = "TV-Y"))
        val filtered = row("filtered").copy(supportsSkip = true, hasMore = true, nextSkip = 10)
        val fixture = Fixture(HomeBrowseSection.KIDS, mapOf(HomeBrowseSection.KIDS to listOf(ready)))
        fixture.pageRows.value = listOf(HomeBrowseRow("filtered", filtered.catalogName, filtered, loading = false))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.KIDS, listOf(groupedRow("kids", KidsBrowseGroup.SHOWS)))
        focusHeader(HomeBrowseSection.KIDS)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Safe family card")

        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val more = instrumentation.targetContext.getString(R.string.discover_load_more)
        assertCardFocused("${filtered.catalogName} · $more")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("filtered", fixture.pagedCatalog.get())

        press(KeyEvent.KEYCODE_DPAD_UP)
        assertCardFocused("Safe family card")
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun changingCategoriesKeepsHeaderFocusAndUsesNewCategoryRows() {
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(
            HomeBrowseSection.MOVIES to listOf(row("movies", card("movie", "Movie fixture card", type = ContentType.MOVIE))),
            HomeBrowseSection.TV to listOf(row("tv", card("tv", "TV fixture card"))),
            HomeBrowseSection.ANIME to listOf(row("anime", card("anime", "Anime fixture card", anime = true))),
            HomeBrowseSection.DOCUMENTARY to listOf(row("documentary", card("documentary", "Documentary fixture card", genres = listOf("Documentary")))),
            HomeBrowseSection.KIDS to listOf(row("kids", card("kids", "Kids fixture card", rating = "TV-Y")))
        ))
        show(fixture, withSidebarEntry = true)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("movies"))
        focusHeader(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Movie fixture card")
        compose.onNodeWithText(HomeBrowseSection.MOVIES.label).assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.MOVIES)

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitForRows(fixture, HomeBrowseSection.TV, listOf("tv"))
        assertHeaderFocused(HomeBrowseSection.TV)
        compose.onNodeWithText(HomeBrowseSection.TV.label).assertIsSelected()
        compose.onNodeWithText(HomeBrowseSection.MOVIES.label).assertIsNotSelected()
        compose.onNodeWithText("Movie fixture card").assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("TV fixture card")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.TV)

        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitForRows(fixture, HomeBrowseSection.ANIME, listOf("anime"))
        assertHeaderFocused(HomeBrowseSection.ANIME)
        compose.onNodeWithText("TV fixture card").assertDoesNotExist()
        capture("category-change-anime-header")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitForRows(fixture, HomeBrowseSection.DOCUMENTARY, listOf("documentary"))
        assertHeaderFocused(HomeBrowseSection.DOCUMENTARY)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitForRows(fixture, HomeBrowseSection.KIDS, listOf(groupedRow("kids", KidsBrowseGroup.SHOWS)))
        assertHeaderFocused(HomeBrowseSection.KIDS)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertHeaderFocused(HomeBrowseSection.KIDS)
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun newRequestRevisionRestoresConfiguredOrderWithoutOldFocus() {
        val ready = row("ready", card("ready", "Original request card", anime = true))
        val configuredFirst = row("configured-first", card("configured-first", "Configured first card", anime = true))
        val fixture = Fixture(HomeBrowseSection.ANIME, mapOf(HomeBrowseSection.ANIME to listOf(ready)))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.ANIME, listOf("ready"))
        focusHeader(HomeBrowseSection.ANIME)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Original request card")
        compose.runOnIdle { fixture.rows.value = mapOf(HomeBrowseSection.ANIME to listOf(configuredFirst, ready)) }
        waitForRows(fixture, HomeBrowseSection.ANIME, listOf("ready", "configured-first"))
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.ANIME)

        // An intentional catalog configuration change begins a fresh presentation order.
        compose.runOnIdle { fixture.requestRevision.longValue = 2L }
        waitForRows(fixture, HomeBrowseSection.ANIME, listOf("configured-first", "ready"), revision = 2L)
        assertHeaderFocused(HomeBrowseSection.ANIME)
        compose.onAllNodes(hasText("Original request card") and isFocused()).assertCountEquals(0)
        capture("category-request-order-reset")
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    @Test
    fun repeatedUpAndLeftDoNotActivateHomeUntilExplicitCenter() {
        val fixture = Fixture(HomeBrowseSection.MOVIES, mapOf(
            HomeBrowseSection.MOVIES to listOf(row("movies", card("movie", "Movie boundary fixture", type = ContentType.MOVIE))),
            HomeBrowseSection.HOME to listOf(row("home", card("home", "Explicit Home fixture", type = ContentType.MOVIE)))
        ))
        show(fixture)
        waitForRows(fixture, HomeBrowseSection.MOVIES, listOf("movies"))
        focusHeader(HomeBrowseSection.MOVIES)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertCardFocused("Movie boundary fixture")
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertHeaderFocused(HomeBrowseSection.MOVIES)
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_UP) }
        assertEquals(HomeBrowseSection.MOVIES, fixture.section.value)
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertHeaderFocused(HomeBrowseSection.HOME)
        repeat(3) {
            press(KeyEvent.KEYCODE_DPAD_UP)
            press(KeyEvent.KEYCODE_DPAD_LEFT)
        }
        assertHeaderFocused(HomeBrowseSection.HOME)
        assertEquals(HomeBrowseSection.MOVIES, fixture.section.value)
        compose.onNodeWithText(HomeBrowseSection.HOME.label).assertIsNotSelected()
        compose.onNodeWithText(HomeBrowseSection.MOVIES.label).assertIsSelected()
        compose.onNode(hasText("Movie boundary fixture") and isFocusable()).assertIsDisplayed()
        compose.onNodeWithText("Explicit Home fixture").assertDoesNotExist()
        capture("category-boundary-home-unselected")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitForRows(fixture, HomeBrowseSection.HOME, listOf("home"))
        assertEquals(HomeBrowseSection.HOME, fixture.section.value)
        assertHeaderFocused(HomeBrowseSection.HOME)
        compose.onNodeWithText(HomeBrowseSection.HOME.label).assertIsSelected()
        compose.onNodeWithText(HomeBrowseSection.MOVIES.label).assertIsNotSelected()
        fixture.assertNoNavigationOrPlaybackRequests()
    }

    private data class PreparedRows(
        val section: HomeBrowseSection,
        val revision: Long,
        val current: Boolean,
        val catalogOrder: List<String>
    )

    private class FixtureLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class Fixture(initialSection: HomeBrowseSection, initialRows: Map<HomeBrowseSection, List<CatalogRow>>) {
        val section = mutableStateOf(initialSection)
        val rows = mutableStateOf(initialRows)
        val pageRows = mutableStateOf(emptyList<HomeBrowseRow>())
        val pagedCatalog = AtomicReference<String?>(null)
        val requestRevision = mutableLongStateOf(1L)
        val prepared = AtomicReference<PreparedRows?>(null)
        val navigationRequests = AtomicInteger()
        val trailerRequests = AtomicInteger()
        var navigateToDetail = false
        val detail = mutableStateOf<String?>(null)
        var returning = false
        val focusStates = mutableMapOf<HomeBrowseSection, HomeScreenFocusState>()
        val ratingsVisibility = mutableStateOf(HomeImdbRatingsVisibility.SHOW_ALL)
        val mdbListHero = mutableStateOf(false)
        val fullScreenBackdrop = mutableStateOf(false)
        var lifecycleOwner: LifecycleOwner? = null

        fun assertNoNavigationOrPlaybackRequests() {
            assertEquals(0, navigationRequests.get())
            assertEquals(0, trailerRequests.get())
        }
    }

    private fun show(fixture: Fixture, withSidebarEntry: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr, fontScale: Float = 1f) {
        val sidebarEntry = if (withSidebarEntry) FocusRequester() else FocusRequester.Default
        compose.setContent {
            NuvioTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalLayoutDirection provides direction,
                    LocalDensity provides Density(density.density, fontScale),
                    LocalLifecycleOwner provides (fixture.lifecycleOwner ?: LocalLifecycleOwner.current)) {
                    val saved = rememberSaveableStateHolder()
                    val detail = fixture.detail.value
                    if (detail != null) {
                        BackHandler { fixture.detail.value = null }
                        Text("Details for $detail")
                    } else saved.SaveableStateProvider("browse") {
                        Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background)) {
                            CompositionLocalProvider(LocalContentFocusRequester provides sidebarEntry) {
                                HomeBrowseScaffold(fixture.section.value, onSelect = { fixture.section.value = it }) { _, entry ->
                                    val section = fixture.section.value
                                    val revision = fixture.requestRevision.longValue
                                    key(section, 1L, revision) { CategoryFixtureBody(fixture, section, revision, entry) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun CategoryFixtureBody(fixture: Fixture, section: HomeBrowseSection, revision: Long, entry: HomeBrowseEntry) {
        val rows = fixture.rows.value[section].orEmpty()
        val uiState = HomeUiState(
            catalogRows = rows, homeRows = rows.map(HomeRow::Catalog),
            isLoading = false, layoutPreferencesReady = true,
            modernLandscapePostersEnabled = true, continueWatchingEnabled = false,
            heroEnrichmentEnabled = false, catalogTypeSuffixEnabled = false,
            homeImdbRatingsVisibility = fixture.ratingsVisibility.value,
            mdbListShowOnHero = fixture.mdbListHero.value,
            modernHeroFullScreenBackdropEnabled = fixture.fullScreenBackdrop.value,
            mdbListRatingOrder = listOf("tmdb", "imdb", "trakt"),
            focusedPosterBackdropTrailerEnabled = false, focusedPosterBackdropExpandEnabled = false
        )
        val prepared = rememberHomeCategoryPresentation(section, 1L, revision, rows, uiState)
        val request = rememberHomeCategoryEntryRequest(entry, prepared.presentation.rows.list.isNotEmpty(),
            isCurrent = { true }, consumeReturn = { fixture.returning.also { fixture.returning = false } })
        SideEffect {
            fixture.prepared.set(PreparedRows(section, revision, prepared.current,
                prepared.presentation.rows.list.map { row ->
                    val group = row.key.substringAfter("::kids:", "")
                    if (group.isEmpty()) row.catalogId.orEmpty() else "${row.catalogId}::kids:$group"
                }))
        }
        if (prepared.presentation.rows.list.isNotEmpty()) {
            ModernHomeContent(
                uiState = uiState, modernPresentation = prepared.presentation,
                focusState = fixture.focusStates[section] ?: HomeScreenFocusState(), autoFocusOnEntry = false,
                contentEntryRequest = request, inheritPreviousHeroBackdrop = false,
                categorySection = section.takeUnless { it == HomeBrowseSection.HOME },
                onNavigateToDetail = { id, _, _ ->
                    fixture.navigationRequests.incrementAndGet()
                    if (fixture.navigateToDetail) { fixture.returning = true; fixture.detail.value = id }
                },
                onContinueWatchingClick = { fixture.navigationRequests.incrementAndGet() },
                onRequestTrailerPreview = { _, _, _, _ -> fixture.trailerRequests.incrementAndGet() },
                onLoadMoreCatalog = { _, _, _ -> fixture.navigationRequests.incrementAndGet() },
                onRemoveContinueWatching = { _, _, _, _ -> fixture.navigationRequests.incrementAndGet() },
                onSaveFocusState = { vi, vo, row, items, scrolls, anchors, ri, ii ->
                    fixture.focusStates[section] = HomeScreenFocusState(vi, vo, row, items, ri, ii,
                        scrolls, anchors, hasSavedFocus = true)
                },
                catalogFooter = if (fixture.pageRows.value.isEmpty()) null else {
                    { HomeCategoryEmptyCatalogFooter(fixture.pageRows.value, fixture.pagedCatalog::set) }
                }
            )
        }
    }

    private fun waitForRows(fixture: Fixture, section: HomeBrowseSection, expected: List<String>, revision: Long = 1L) {
        compose.waitUntil(timeoutMillis = 15_000) {
            fixture.prepared.get()?.let { it.section == section && it.revision == revision && it.current && it.catalogOrder == expected } == true
        }
        compose.waitForIdle()
    }

    private fun focusHeader(section: HomeBrowseSection) {
        compose.onNodeWithText(section.label).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus) { it() }
        assertHeaderFocused(section)
    }

    private fun assertHeaderFocused(section: HomeBrowseSection) {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(hasText(section.label) and isFocused()).fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText(section.label).assertIsFocused()
    }

    private fun assertCardFocused(title: String) {
        val target = hasText(title) and isFocusable()
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(target and isFocused()).fetchSemanticsNodes().size == 1
        }
        compose.onNode(target).assertIsDisplayed().assertIsFocused()
    }

    private fun press(code: Int) {
        assertTrue(code in setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK))
        instrumentation.sendKeyDownUpSync(code)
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

    private fun groupedRow(catalogId: String, group: KidsBrowseGroup) = "$catalogId::kids:${group.name}"

    private fun localArtwork(@androidx.annotation.DrawableRes resource: Int) =
        "android.resource://${instrumentation.targetContext.packageName}/$resource"

    private fun artworkHasContent(): Boolean {
        val bitmap = compose.onNodeWithTag("category_spotlight_artwork").captureToImage().asAndroidBitmap()
        val samples = buildSet {
            for (x in 1..7) for (y in 1..7) add(bitmap.getPixel(bitmap.width * x / 8, bitmap.height * y / 8))
        }
        return samples.size > 1
    }

    private fun row(id: String, vararg cards: MetaPreview) = CatalogRow(
        addonId = "category-fixture", addonName = "Category fixture", addonBaseUrl = "https://category.example.invalid",
        catalogId = id, catalogName = "Fixture catalog $id", type = cards.firstOrNull()?.type ?: ContentType.SERIES,
        items = cards.toList(), supportsSkip = false, hasMore = false
    )

    private fun card(
        id: String,
        title: String,
        type: ContentType = ContentType.SERIES,
        anime: Boolean = false,
        rating: String? = null,
        genres: List<String> = emptyList()
    ) = MetaPreview(
        id = "fixture:$id", type = type, name = title,
        poster = null, posterShape = PosterShape.LANDSCAPE, background = null, logo = null,
        description = "Synthetic category navigation fixture.", releaseInfo = "2020", imdbRating = null,
        genres = genres + if (anime) listOf("Anime") else emptyList(), ageRating = rating
    )
}
