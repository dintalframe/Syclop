package com.nuvio.tv.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import com.nuvio.tv.domain.model.Stream

@Composable
internal fun rememberSourceRowKeys(streams: List<Stream>): List<String> = remember(streams) {
    val seen = HashMap<String, Int>()
    streams.map { stream ->
        val base = stream.stableKey()
        val occurrence = seen.getOrDefault(base, 0)
        seen[base] = occurrence + 1
        if (occurrence == 0) base else stream.stableKey(occurrence)
    }
}

/** Only mounted rows need a requester. An offscreen target is scrolled into view first. */
@Composable
internal fun rememberSourceRowRequester(
    key: String,
    requesters: MutableMap<String, FocusRequester>
): FocusRequester {
    val requester = remember(key) { FocusRequester() }
    DisposableEffect(key, requester) {
        requesters[key] = requester
        onDispose {
            if (requesters[key] === requester) requesters.remove(key)
        }
    }
    return requester
}

/**
 * Preserve the row being browsed through a provider update. If that row disappears, prefer
 * the next surviving neighbor, then the previous one. Never transfer focus on a filter change.
 */
@Composable
internal fun RetainSourceRowFocus(
    keys: List<String>,
    provider: String?,
    focusedKey: String?,
    listHadFocus: Boolean,
    enabled: Boolean,
    list: LazyListState,
    requesters: Map<String, FocusRequester>,
    leadingRows: Int = 0
) {
    val previous = remember(provider) { mutableStateOf(keys) }
    val latestKey = rememberUpdatedState(focusedKey)
    val canRestore = rememberUpdatedState(enabled)
    // Key only on data changes. Disposing the focused row clears the list's focus while
    // its neighbor is being mounted, which must not cancel the in-flight request.
    LaunchedEffect(keys, provider) {
        val before = previous.value
        previous.value = keys
        if (!listHadFocus || !enabled || focusedKey == null || keys.isEmpty()) return@LaunchedEffect
        val oldIndex = before.indexOf(focusedKey)
        if (oldIndex < 0) return@LaunchedEffect
        val newIndex = keys.indexOf(focusedKey)
        if (newIndex == oldIndex) return@LaunchedEffect
        val targetIndex = newIndex.takeIf { it >= 0 }
            ?: before.getOrNull(oldIndex + 1)?.let(keys::indexOf)?.takeIf { it >= 0 }
            ?: before.getOrNull(oldIndex - 1)?.let(keys::indexOf)?.takeIf { it >= 0 }
            ?: oldIndex.coerceAtMost(keys.lastIndex)
        val target = keys[targetIndex]
        val item = targetIndex + leadingRows
        if (list.layoutInfo.visibleItemsInfo.none { it.index == item }) list.scrollToItem(item)
        repeat(12) { attempt ->
            withFrameNanos { }
            // Removing a focused child can send focus to the header during the same layout.
            // Honor the pre-removal focus for that one frame, then defer to the viewer.
            val replacingRemovedRow = newIndex < 0 && attempt == 0
            if (latestKey.value != focusedKey || (!canRestore.value && !replacingRemovedRow)) return@LaunchedEffect
            if (runCatching { requesters[target]?.requestFocus() }.getOrNull() == true) return@LaunchedEffect
        }
    }
}

/** The player panels only claim initial focus while the viewer hasn't chosen another control. */
@Composable
internal fun InitialSourceFocus(
    enabled: Boolean,
    firstKey: String?,
    list: LazyListState,
    requesters: Map<String, FocusRequester>,
    onAssigned: () -> Unit
) {
    LaunchedEffect(enabled, firstKey) {
        if (!enabled || firstKey == null) return@LaunchedEffect
        list.scrollToItem(0)
        repeat(30) {
            withFrameNanos { }
            if (runCatching { requesters[firstKey]?.requestFocus() }.getOrNull() == true) {
                onAssigned()
                return@LaunchedEffect
            }
        }
    }
}
