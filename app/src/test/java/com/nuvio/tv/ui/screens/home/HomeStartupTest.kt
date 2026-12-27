package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.HomeLayout
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.util.StableList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeStartupTest {
    private val movie = MetaPreview(id = "movie", type = ContentType.MOVIE, name = "Ready",
        poster = null, posterShape = PosterShape.POSTER, background = null, logo = null,
        description = null, releaseInfo = null, imdbRating = null, genres = emptyList())
    private val catalog = CatalogRow("fixture", "Fixture", "https://fixture.invalid",
        "movies", "Films", ContentType.MOVIE, items = listOf(movie))
    private val loading = HomeUiState(isLoading = true, layoutPreferencesReady = true,
        catalogRows = listOf(catalog), homeRows = listOf(HomeRow.Catalog(catalog)))

    @Test fun `first stored layout arrives immediately and a burst of edits still settles once`() = runTest {
        val prefs = MutableSharedFlow<HomeLayout>()
        val seen = mutableListOf<HomeLayout>()
        backgroundScope.launch { prefs.homeLayoutChanges().collect { seen += it } }
        runCurrent()
        prefs.emit(HomeLayout.MODERN)
        runCurrent()
        assertEquals(listOf(HomeLayout.MODERN), seen)
        prefs.emit(HomeLayout.GRID)
        advanceTimeBy(100)
        prefs.emit(HomeLayout.CLASSIC)
        advanceTimeBy(299)
        runCurrent()
        assertEquals(listOf(HomeLayout.MODERN), seen)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(HomeLayout.MODERN, HomeLayout.CLASSIC), seen)
    }

    @Test fun `modern home only unblocks early when its actual presentation contains a playable card`() {
        assertFalse(loading.hasBrowsableHomeContent(emptyList()))
        assertFalse(loading.hasBrowsableHomeContent(listOf(row("__placeholder_0"))))
        assertFalse(loading.copy(layoutPreferencesReady = false).hasBrowsableHomeContent(listOf(row("movie"))))
        assertTrue(loading.hasBrowsableHomeContent(listOf(row("__placeholder_0"), row("movie"))))
    }

    @Test fun `classic and grid readiness use the controls their respective layouts actually display`() {
        assertTrue(loading.copy(homeLayout = HomeLayout.CLASSIC).hasBrowsableHomeContent(emptyList()))
        val grid = loading.copy(homeLayout = HomeLayout.GRID)
        assertFalse(grid.hasBrowsableHomeContent(listOf(row("movie"))))
        assertTrue(grid.copy(gridItems = listOf(GridItem.Content(movie, catalog.addonBaseUrl,
            catalog.catalogId, catalog.catalogName))).hasBrowsableHomeContent(emptyList()))
    }

    @Test fun `classic shows a pinned folder without waiting for catalogs and ignores skeleton rows`() {
        val empty = Collection("mine", "My collection")
        val folder = CollectionFolder("saved", "Saved")
        val classic = loading.copy(homeLayout = HomeLayout.CLASSIC, catalogRows = emptyList(),
            homeRows = listOf(HomeRow.CollectionRow(empty)))
        assertFalse(classic.hasBrowsableHomeContent(emptyList()))
        val pinned = HomeRow.CollectionRow(empty.copy(folders = listOf(folder), pinToTop = true))
        assertTrue(classic.copy(homeRows = listOf(pinned)).hasBrowsableHomeContent(emptyList()))

        val pending = catalog.copy(items = listOf(movie.copy(id = "__placeholder_0")), isLoading = true)
        // Classic uses homeRows when available, falling back to catalogRows only when empty.
        assertFalse(loading.copy(homeLayout = HomeLayout.CLASSIC, homeRows = listOf(HomeRow.Catalog(pending)))
            .hasBrowsableHomeContent(emptyList()))
        assertTrue(loading.copy(homeLayout = HomeLayout.CLASSIC, homeRows = emptyList())
            .hasBrowsableHomeContent(emptyList()))
    }

    @Test fun `a provisional empty snapshot never claims a browsable target`() {
        for (layout in HomeLayout.entries) {
            assertFalse(HomeUiState(homeLayout = layout, layoutPreferencesReady = true,
                isLoading = false).hasBrowsableHomeContent(emptyList()))
        }
    }

    private fun row(id: String): HeroCarouselRow {
        val item = ModernCarouselItem(id, id, null, null, HeroPreview(id, null, null, null,
            yearText = null, imdbText = null, genres = StableList(), poster = null, backdrop = null,
            imageUrl = null), ModernPayload.Catalog(id, id, "movie", "", id, null, "movie"))
        return HeroCarouselRow(id, id, 0, StableList(listOf(item)))
    }
}
