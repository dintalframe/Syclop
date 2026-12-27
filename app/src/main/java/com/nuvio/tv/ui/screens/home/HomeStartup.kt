package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.HomeLayout
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/** The first complete snapshot is ready to draw. Coalesce subsequent edits per collector. */
@OptIn(FlowPreview::class)
internal fun <T> Flow<T>.homeLayoutChanges(): Flow<T> = flow {
    var first = true
    emitAll(this@homeLayoutChanges.distinctUntilChanged().debounce {
        if (first) {
            first = false
            0L
        } else 300L
    })
}

/** Only release startup early when the selected layout has a real remote target. */
internal fun HomeUiState.hasBrowsableHomeContent(modernRows: List<HeroCarouselRow>): Boolean =
    layoutPreferencesReady && when (homeLayout) {
        HomeLayout.MODERN -> firstSplitHomeUsableItem(modernRows) != null
        HomeLayout.CLASSIC -> hasClassicHomeTarget() ||
            (continueWatchingEnabled && continueWatchingItems.any(::isSplitHomeResumeItem))
        HomeLayout.GRID -> gridItems.any { it is GridItem.Content || it is GridItem.CollectionFolder }
    }

private fun HomeUiState.hasClassicHomeTarget(): Boolean {
    fun CatalogRow.hasTitle() = items.firstOrNull()?.id?.startsWith("__placeholder_") == false
    if (homeRows.isEmpty()) return catalogRows.any { it.hasTitle() }
    return homeRows.any { row ->
        when (row) {
            is HomeRow.Catalog -> row.row.hasTitle()
            is HomeRow.CollectionRow -> row.collection.folders.isNotEmpty()
            is HomeRow.PlaceholderCatalog -> false
        }
    }
}
