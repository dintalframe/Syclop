package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.ui.util.StableList
import org.junit.Assert.*
import org.junit.Test

class SplitHomePresentationTest {
    @Test fun `resume lane only replaces an enabled leading continue watching row`() {
        val resume = row(MODERN_CONTINUE_WATCHING_ROW_KEY, item("resume", progress()))
        val catalog = row("catalog", item("catalog", catalog()))
        assertSame(resume, splitHomeResumeRow(listOf(resume, catalog), true))
        assertNull(splitHomeResumeRow(listOf(resume, catalog), false))
        assertNull(splitHomeResumeRow(listOf(catalog, resume), true))
        assertNull(splitHomeResumeRow(emptyList(), true))
    }

    @Test fun `gallery entry skips loading placeholders and preserves the real payload index`() {
        val rows = listOf(row("loading", item("pending", catalog("__placeholder_1"))),
            row("ready", item("pending", catalog("__placeholder_2")), item("actual", catalog("movie"))))
        assertEquals("ready" to 1, firstSplitHomeUsableItem(rows))
        assertNull(firstSplitHomeUsableItem(rows.take(1)))
    }

    @Test fun `upcoming and release alerts do not offer Resume`() {
        val upcoming = nextUp().copy(info = nextUp().info.copy(hasAired = false))
        val release = nextUp().copy(info = nextUp().info.copy(isReleaseAlert = true))
        assertFalse(isSplitHomeResumeItem(upcoming))
        assertFalse(isSplitHomeResumeItem(release))
        assertTrue(isSplitHomeResumeItem(nextUp()))
        assertTrue(isSplitHomeResumeItem(progress()))
        assertNull(splitHomeResumeRow(listOf(row(MODERN_CONTINUE_WATCHING_ROW_KEY,
            item("upcoming", ModernPayload.ContinueWatching(upcoming)))), true))
    }

    private fun progress() = ContinueWatchingItem.InProgress(WatchProgress(
        "resume", "series", "Resume fixture", null, null, null, "resume:1:3", 1, 3,
        "The Other Side", 90_000, 240_000, 1L))
    private fun nextUp() = ContinueWatchingItem.NextUp(NextUpInfo(
        "next", "series", "Next fixture", null, null, null, "next:1:4", 1, 4, null,
        thumbnail = null, lastWatched = 1L, sortTimestamp = 1L))
    private fun catalog(id: String = "movie") = ModernPayload.Catalog(id, id, "movie", "", id, null, "movie")
    private fun item(key: String, progress: ContinueWatchingItem) = item(key, ModernPayload.ContinueWatching(progress))
    private fun item(key: String, payload: ModernPayload) = ModernCarouselItem(key, key, null, null,
        HeroPreview(key, null, null, null, yearText = null, imdbText = null,
            genres = StableList(), poster = null, backdrop = null, imageUrl = null), payload)
    private fun row(key: String, vararg items: ModernCarouselItem) = HeroCarouselRow(key, key, 0, StableList(items.toList()))
}
