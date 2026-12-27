package com.nuvio.tv.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import kotlin.math.abs

/**
 * The old focusRestorer lambda runs during composition. Reading layoutInfo there can
 * repeatedly invalidate a shelf as it measures. Only publish changes to the target card.
 */
@Composable
internal fun rememberVisibleRowFocusIndex(
    listState: LazyListState,
    itemCount: Int,
    lastFocused: IntState,
    savedIndex: Int = -1,
    nearestIfHidden: Boolean = false
): Int? {
    val index by remember(listState, itemCount, lastFocused, savedIndex, nearestIfHidden) {
        derivedStateOf(structuralEqualityPolicy<Int?>()) {
            val preferred = lastFocused.intValue.takeIf { it >= 0 } ?: savedIndex
            var fallback: Int? = null
            for (card in listState.layoutInfo.visibleItemsInfo) {
                val candidate = card.index
                if (candidate !in 0 until itemCount) continue // Loading and See All are separate.
                if (candidate == preferred) return@derivedStateOf candidate
                if (fallback == null || (nearestIfHidden && abs(candidate - preferred) < abs(fallback - preferred))) {
                    fallback = candidate
                }
            }
            fallback
        }
    }
    return index
}
