package com.nuvio.tv.core.streams

internal const val SOURCE_STREAM_PAGE_SIZE = 100

/** Keep the user's visible window as progressive discovery or enrichment replaces the list. */
internal fun <T> List<T>.sourceStreamPage(previousVisibleCount: Int): List<T> {
    val end = previousVisibleCount.coerceAtLeast(SOURCE_STREAM_PAGE_SIZE).coerceAtMost(size)
    return if (end == size) this else subList(0, end)
}
