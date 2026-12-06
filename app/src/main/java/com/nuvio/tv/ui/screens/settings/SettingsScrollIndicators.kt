@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon

private const val INDICATOR_FADE_MS = 150
private val IndicatorIconSize = NuvioTheme.spacing.xxl
private val IndicatorEdgeInset = NuvioTheme.spacing.xxs
internal val SettingsScrollIndicatorGutter = 28.dp

@Composable
internal fun BoxScope.SettingsVerticalScrollIndicators(
    state: ScrollableState,
    modifier: Modifier = Modifier,
    trailingGutter: Boolean = false
) {
    AnimatedVisibility(
        visible = state.canScrollBackward,
        modifier = modifier
            .align(if (trailingGutter) Alignment.TopEnd else Alignment.TopCenter)
            .padding(top = IndicatorEdgeInset, end = if (trailingGutter) 2.dp else 0.dp),
        enter = fadeIn(animationSpec = tween(INDICATOR_FADE_MS)),
        exit = fadeOut(animationSpec = tween(INDICATOR_FADE_MS))
    ) {
        Icon(
            imageVector = Icons.Default.KeyboardArrowUp,
            contentDescription = null,
            tint = if (trailingGutter) NuvioTheme.colors.FocusRing else NuvioTheme.colors.TextSecondary.copy(alpha = 0.55f),
            modifier = Modifier.settingsScrollCue(trailingGutter)
        )
    }
    AnimatedVisibility(
        visible = state.canScrollForward,
        modifier = modifier
            .align(if (trailingGutter) Alignment.BottomEnd else Alignment.BottomCenter)
            .padding(bottom = IndicatorEdgeInset, end = if (trailingGutter) 2.dp else 0.dp),
        enter = fadeIn(animationSpec = tween(INDICATOR_FADE_MS)),
        exit = fadeOut(animationSpec = tween(INDICATOR_FADE_MS))
    ) {
        Icon(
            imageVector = Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = if (trailingGutter) NuvioTheme.colors.FocusRing else NuvioTheme.colors.TextSecondary.copy(alpha = 0.55f),
            modifier = Modifier.settingsScrollCue(trailingGutter)
        )
    }
}

@Composable
private fun Modifier.settingsScrollCue(trailingGutter: Boolean): Modifier = if (trailingGutter) {
    this.size(24.dp)
        .background(NuvioTheme.colors.BackgroundCard, CircleShape)
        .border(1.dp, NuvioTheme.colors.FocusRing.copy(alpha = 0.45f), CircleShape)
        .padding(2.dp)
} else {
    this.size(IndicatorIconSize)
}

@Composable
internal fun BoxScope.SettingsHorizontalScrollIndicators(
    state: ScrollableState,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = state.canScrollBackward,
        modifier = modifier
            .align(Alignment.CenterStart)
            .padding(start = IndicatorEdgeInset),
        enter = fadeIn(animationSpec = tween(INDICATOR_FADE_MS)),
        exit = fadeOut(animationSpec = tween(INDICATOR_FADE_MS))
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = null,
            tint = NuvioTheme.colors.TextSecondary.copy(alpha = 0.55f),
            modifier = Modifier.size(IndicatorIconSize)
        )
    }
    AnimatedVisibility(
        visible = state.canScrollForward,
        modifier = modifier
            .align(Alignment.CenterEnd)
            .padding(end = IndicatorEdgeInset),
        enter = fadeIn(animationSpec = tween(INDICATOR_FADE_MS)),
        exit = fadeOut(animationSpec = tween(INDICATOR_FADE_MS))
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = NuvioTheme.colors.TextSecondary.copy(alpha = 0.55f),
            modifier = Modifier.size(IndicatorIconSize)
        )
    }
}
