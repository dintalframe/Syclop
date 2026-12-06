package com.nuvio.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.nuvio.tv.ui.util.contentTextDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.nuvio.tv.ui.theme.NuvioTheme

/** A route heading with optional explanatory copy and source or count information. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: @Composable (() -> Unit)? = null
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, modifier = Modifier.semantics { heading() },
                style = NuvioTheme.textStyles.headline.copy(fontWeight = FontWeight.SemiBold,
                    textDirection = title.contentTextDirection()),
                color = NuvioTheme.colors.TextPrimary, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = NuvioTheme.textStyles.bodyCompact,
                    color = NuvioTheme.colors.TextSecondary, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(24.dp))
            trailing()
        }
    }
}

/** Palette-derived so custom themes and AMOLED keep their own canvas. */
@Composable
fun Modifier.browseBackground(): Modifier = background(
    Brush.verticalGradient(listOf(NuvioTheme.colors.BackgroundElevated, NuvioTheme.colors.Background,
        NuvioTheme.colors.Background))
)
