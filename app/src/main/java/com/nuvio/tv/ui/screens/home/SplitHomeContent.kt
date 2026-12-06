package com.nuvio.tv.ui.screens.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.ContinueWatchingCardStyle
import com.nuvio.tv.ui.components.continueWatchingImageModel
import com.nuvio.tv.ui.components.continueWatchingShouldBlur
import com.nuvio.tv.ui.components.continueWatchingUsesEpisodeThumbnails
import com.nuvio.tv.ui.components.formatContinueWatchingProgressLabel
import com.nuvio.tv.ui.theme.NuvioTheme

internal fun isSplitHomeResumeItem(item: ContinueWatchingItem): Boolean = when (item) {
    is ContinueWatchingItem.InProgress -> !item.progress.isCompleted()
    is ContinueWatchingItem.NextUp -> item.info.hasAired && !item.info.isReleaseAlert
}

internal fun splitHomeResumeRow(rows: List<HeroCarouselRow>, enabled: Boolean): HeroCarouselRow? =
    rows.firstOrNull()?.takeIf { row ->
        enabled && row.key == MODERN_CONTINUE_WATCHING_ROW_KEY && row.items.any { item ->
            (item.payload as? ModernPayload.ContinueWatching)?.item?.let(::isSplitHomeResumeItem) == true
        }
    }

internal fun firstSplitHomeUsableItem(rows: List<HeroCarouselRow>): Pair<String, Int>? {
    rows.forEach { row ->
        val index = row.items.list.indexOfFirst { item ->
            when (val payload = item.payload) {
                is ModernPayload.Catalog -> !payload.itemId.startsWith("__placeholder_")
                is ModernPayload.CollectionFolder -> true
                is ModernPayload.ContinueWatching -> isSplitHomeResumeItem(payload.item)
            }
        }
        if (index >= 0) return row.key to index
    }
    return null
}

/** A real playback action for each existing item, with the same long-press options as its card. */
@OptIn(ExperimentalTvMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun SplitHomeResumeLane(
    row: HeroCarouselRow,
    selectedIndex: Int,
    pendingIndex: Int?,
    pendingNonce: Int,
    entryRequester: FocusRequester,
    preferOnEntry: () -> Boolean,
    claimFreshEntry: Boolean,
    contentFocusEnabled: Boolean,
    cardStyle: ContinueWatchingCardStyle,
    useEpisodeThumbnails: Boolean,
    blurUnwatchedEpisodes: Boolean,
    onFocused: (Int) -> Unit,
    onPlay: (ContinueWatchingItem) -> Unit,
    onOptions: (ContinueWatchingItem) -> Unit,
    onGallery: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = NuvioTheme.colors
    val galleryKey = if (LocalLayoutDirection.current == LayoutDirection.Rtl) Key.DirectionLeft else Key.DirectionRight
    val list = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0))
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    val tabRequester = LocalHomeBrowseTabFocusRequester.current
    var laneHasFocus by remember { mutableStateOf(false) }
    val selectedKey = row.items.getOrNull(selectedIndex)?.key
    val selectedRequester = selectedKey?.let { requesters.getOrPut(it) { FocusRequester() } }
        ?: FocusRequester.Default

    ClaimFreshHomeContent(ready = claimFreshEntry, requester = entryRequester)

    BindInitialContinueWatchingEntry(
        isInitial = preferOnEntry,
        isAvailable = row.items.isNotEmpty(),
        prepare = { list.scrollToItem(selectedIndex.coerceIn(0, row.items.size - 1)) },
        isVisible = { list.layoutInfo.visibleItemsInfo.any { it.index == selectedIndex } },
        requester = entryRequester,
        hasFocus = { laneHasFocus }
    )

    LaunchedEffect(pendingNonce, row.items, contentFocusEnabled) {
        val target = pendingIndex?.takeIf { contentFocusEnabled } ?: return@LaunchedEffect
        val index = target.coerceIn(0, row.items.size - 1)
        val key = row.items[index].key
        list.scrollToItem(index)
        repeat(8) {
            withFrameNanos { }
            if (requesters[key]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true) {
                return@LaunchedEffect
            }
        }
    }

    Column(modifier) {
        Text(row.title, style = MaterialTheme.typography.labelLarge,
            color = colors.TextSecondary, modifier = Modifier.padding(bottom = 16.dp))
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxWidth()
                .focusRequester(entryRequester)
                .focusRestorer { selectedRequester }
                .onFocusChanged { laneHasFocus = it.hasFocus }
                .focusGroup()
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) false
                    else if (event.key == galleryKey) { onGallery(); true }
                    else if (event.key == Key.DirectionUp && selectedIndex == 0 && tabRequester != null) {
                        tabRequester.requestFocus(); true
                    } else false
                },
            contentPadding = PaddingValues(4.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            itemsIndexed(row.items.list, key = { _, item -> item.key }) { index, carousel ->
                val item = (carousel.payload as? ModernPayload.ContinueWatching)?.item ?: return@itemsIndexed
                val requester = requesters.getOrPut(carousel.key) { FocusRequester() }
                val playLabel = stringResource(if (item is ContinueWatchingItem.InProgress) R.string.cw_resume
                    else if (isSplitHomeResumeItem(item)) R.string.cw_next_up else R.string.cw_action_go_to_details)
                val thumbnails = continueWatchingUsesEpisodeThumbnails(cardStyle, useEpisodeThumbnails)
                val posterArtwork = cardStyle != ContinueWatchingCardStyle.CARD
                val art = continueWatchingImageModel(item, thumbnails, posterArtwork)
                val blur = continueWatchingShouldBlur(item, blurUnwatchedEpisodes, thumbnails, posterArtwork)
                val progress = (item as? ContinueWatchingItem.InProgress)?.progress
                val remaining = progress?.let {
                    formatContinueWatchingProgressLabel(it, stringResource(R.string.cw_resume),
                        stringResource(R.string.cw_percent_watched), stringResource(R.string.cw_hours_min_left),
                        stringResource(R.string.cw_min_left))
                }
                val shape = RoundedCornerShape(NuvioTheme.radii.md)
                Button(
                    onClick = { onPlay(item) },
                    onLongClick = { onOptions(item) },
                    modifier = Modifier.fillMaxWidth().testTag("split_resume_${carousel.key}")
                        .focusRequester(requester).onFocusChanged { if (it.isFocused) onFocused(index) },
                    shape = ButtonDefaults.shape(shape),
                    scale = ButtonDefaults.scale(focusedScale = 1f),
                    colors = ButtonDefaults.colors(containerColor = colors.BackgroundCard,
                        contentColor = colors.TextPrimary, focusedContainerColor = colors.FocusBackground,
                        focusedContentColor = colors.TextPrimary),
                    border = ButtonDefaults.border(focusedBorder = Border(BorderStroke(2.dp, colors.FocusRing), shape = shape)),
                    contentPadding = PaddingValues(0.dp)
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Box(Modifier.fillMaxWidth().height(132.dp).clip(shape).background(colors.SurfaceVariant)) {
                            if (!art.isNullOrBlank()) AsyncImage(model = art, contentDescription = null,
                                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(132.dp)
                                    .then(if (blur) Modifier.blur(12.dp) else Modifier))
                        }
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(carousel.title, style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            carousel.heroPreview.contentTypeText?.let { Text(it, style = MaterialTheme.typography.bodyMedium,
                                color = colors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            remaining?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.TextSecondary) }
                            if (progress != null) Box(Modifier.fillMaxWidth().height(3.dp).background(colors.SurfaceVariant)) {
                                Box(Modifier.fillMaxWidth(progress.progressPercentage).height(3.dp).background(colors.FocusRing))
                            }
                            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("▶  $playLabel", style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold, color = colors.FocusRing)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SplitHomeGalleryCaption(preview: HeroPreview?, modifier: Modifier = Modifier) {
    if (preview == null) return
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(preview.title, style = MaterialTheme.typography.titleLarge, color = NuvioTheme.colors.TextPrimary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        val metadata = listOfNotNull(preview.yearText, preview.contentTypeText, preview.runtimeText).joinToString(" · ")
        if (metadata.isNotBlank()) Text(metadata, style = MaterialTheme.typography.bodySmall,
            color = NuvioTheme.colors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
