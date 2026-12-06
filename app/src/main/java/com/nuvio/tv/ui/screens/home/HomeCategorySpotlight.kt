package com.nuvio.tv.ui.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.MDBListSettings
import com.nuvio.tv.ui.components.ImdbRatingSourceLabel
import com.nuvio.tv.ui.components.MDBListRatingsRow
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.contentTextDirection

/** A passive preview: the shelves remain the only content focus and playback destinations. */
@Composable
internal fun HomeCategorySpotlight(
    section: HomeBrowseSection,
    scene: ModernHeroSceneState,
    fallbackPreview: HeroPreview?,
    showImdbRatings: Boolean,
    mdbListShowOnHero: Boolean,
    mdbListRatingOrder: List<String> = MDBListSettings.DEFAULT_RATING_ORDER,
    requestWidthPx: Int,
    requestHeightPx: Int,
    onTrailerEnded: () -> Unit,
    onFirstFrameRendered: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = NuvioTheme.colors
    val latestScene by rememberUpdatedState(scene)
    val preview = scene.preview ?: fallbackPreview
    val shape = RoundedCornerShape(18.dp)
    BoxWithConstraints(modifier.testTag("category_spotlight")
        .clip(shape).background(colors.BackgroundElevated)
        .border(1.dp, colors.BorderMuted, shape)) {
        val largerText = LocalDensity.current.fontScale > 1.15f
        val compact = maxHeight < 220.dp || largerText
        val mdbRatings = preview?.mdbListRatings?.takeIf { mdbListShowOnHero && !it.isEmpty() }
        val hasRatings = showImdbRatings && (mdbRatings != null || !preview?.imdbText.isNullOrBlank())
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f).padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)
            ) {
                Text(
                    stringResource(R.string.category_spotlight_heading, section.label),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.Secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (preview != null) {
                    Text(
                        preview.title,
                        modifier = Modifier.testTag("category_spotlight_title"),
                        style = (if (compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium)
                            .copy(fontWeight = FontWeight.Bold, textDirection = preview.title.contentTextDirection()),
                        color = colors.TextPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val details = listOfNotNull(preview.yearText, preview.contentTypeText,
                        preview.runtimeText, preview.ageRatingText).filter(String::isNotBlank).joinToString(" · ")
                    if (details.isNotEmpty()) Text(
                        details,
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = details.contentTextDirection()),
                        color = colors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (hasRatings) Row(
                        Modifier.testTag("category_spotlight_ratings"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (mdbRatings != null) MDBListRatingsRow(
                            ratings = mdbRatings, maxItems = 3, order = mdbListRatingOrder, iconSize = 18.dp
                        ) else {
                            ImdbRatingSourceLabel(
                                logoModifier = Modifier.size(18.dp),
                                textStyle = MaterialTheme.typography.labelMedium,
                                textColor = colors.TextSecondary
                            )
                            Text(preview.imdbText.orEmpty(), style = MaterialTheme.typography.labelMedium,
                                color = colors.TextSecondary, maxLines = 1)
                        }
                    }
                    if (!largerText && !preview.description.isNullOrBlank()) Text(
                        preview.description,
                        modifier = Modifier.testTag("category_spotlight_synopsis"),
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = preview.description.contentTextDirection()),
                        color = colors.TextSecondary,
                        maxLines = if (compact && hasRatings) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box(Modifier.fillMaxWidth(0.46f).fillMaxHeight()
                .testTag("category_spotlight_artwork").background(colors.BackgroundCard)) {
                key(scene.itemKey) {
                    ModernHeroMediaLayer(
                        heroBackdrop = { latestScene.heroBackdrop },
                        inheritPreviousHeroBackdrop = false,
                        enrichmentActive = { latestScene.enrichmentActive },
                        shouldPlayHeroTrailer = { latestScene.shouldPlayTrailer },
                        heroTrailerFirstFrameRendered = { latestScene.trailerFirstFrameRendered },
                        heroTrailerUrl = { latestScene.trailerUrl },
                        heroTrailerAudioUrl = { latestScene.trailerAudioUrl },
                        heroTrailerPlaybackKey = { latestScene.trailerPlaybackKey },
                        muted = { latestScene.trailerMuted },
                        onTrailerEnded = onTrailerEnded,
                        onFirstFrameRendered = onFirstFrameRendered,
                        modifier = Modifier.fillMaxSize(),
                        requestWidthPx = requestWidthPx,
                        requestHeightPx = requestHeightPx
                    )
                }
            }
        }
    }
}

/** Grid keeps its density and selected-card summary, with a clear category and provider heading. */
@Composable
internal fun HomeCategoryGridHeading(section: HomeBrowseSection, providers: List<String>) {
    Row(Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 12.dp, bottom = 8.dp)
        .testTag("category_grid_heading"),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.category_grid_heading, section.label),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = NuvioTheme.colors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sourceText = providers.filter(String::isNotBlank).distinct().joinToString(" · ")
        Text(sourceText, Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall.copy(textDirection = sourceText.contentTextDirection()),
            color = NuvioTheme.colors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Loading, empty and retry keep their established focus actions inside the same category frame. */
@Composable
internal fun HomeCategoryStatusFrame(section: HomeBrowseSection, content: @Composable () -> Unit) {
    val colors = NuvioTheme.colors
    val shape = RoundedCornerShape(18.dp)
    Column(Modifier.fillMaxSize().padding(start = 52.dp, end = 52.dp, top = 12.dp, bottom = 20.dp)
        .testTag("category_status_frame"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.category_grid_heading, section.label),
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            color = colors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.weight(1f).fillMaxWidth().clip(shape).background(colors.BackgroundElevated)
            .border(1.dp, colors.BorderMuted, shape)) { content() }
    }
}
