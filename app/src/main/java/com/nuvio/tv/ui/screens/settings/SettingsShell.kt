@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme

internal object SettingsShellTestTags {
    const val HIERARCHY = "settings_shell_hierarchy"
    fun destination(category: SettingsCategory) = "settings_destination_${category.name.lowercase()}"
}

@Composable
internal fun settingsShellSectionDescription(category: SettingsCategory): String = stringResource(when (category) {
    SettingsCategory.PLAYBACK -> R.string.settings_shell_playback_summary
    SettingsCategory.APPEARANCE_GROUP -> R.string.settings_shell_appearance_summary
    SettingsCategory.ACCOUNTS -> R.string.settings_shell_sources_summary
    else -> R.string.settings_shell_app_summary
})

@Composable
internal fun SettingsShellRailSurface(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    SettingsPaneSurface(rail = true, modifier = modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SettingsPaneHeader(title = stringResource(R.string.nav_settings), description = null)
            Box(Modifier.weight(1f).fillMaxWidth(), content = content)
        }
    }
}

@Composable
internal fun SettingsShellDetailSurface(
    groupTitle: String,
    pageTitle: String?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    SettingsPaneSurface(modifier = modifier) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)) {
            if (pageTitle != null) Row(
                modifier = Modifier.testTag(SettingsShellTestTags.HIERARCHY),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
            ) {
                Box(Modifier.width(3.dp).height(14.dp).clip(RoundedCornerShape(2.dp)).background(NuvioTheme.colors.Secondary))
                Text(groupTitle, style = MaterialTheme.typography.labelMedium,
                    color = NuvioTheme.colors.FocusRing, fontWeight = FontWeight.SemiBold)
                Text("/", style = MaterialTheme.typography.labelMedium, color = NuvioTheme.colors.TextTertiary)
                Text(pageTitle, style = MaterialTheme.typography.labelMedium,
                    color = NuvioTheme.colors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.weight(1f).fillMaxWidth(), content = content)
        }
    }
}

/** The active destination stays visible when focus moves into its controls. */
@Composable
internal fun SettingsShellNavigationItem(
    category: SettingsCategory,
    title: String,
    description: String,
    icon: ImageVector?,
    isSelected: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    suppressSelectedVisual: Boolean = false
) {
    var focused by remember { mutableStateOf(false) }
    val selected = isSelected && !suppressSelectedVisual
    val shape = RoundedCornerShape(if (isFlatSettingsStyle()) 12.dp else 18.dp)
    Card(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 80.dp)
            .testTag(SettingsShellTestTags.destination(category))
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            },
        colors = CardDefaults.colors(
            containerColor = if (selected) NuvioTheme.colors.Secondary.copy(alpha = 0.11f) else Color.Transparent,
            focusedContainerColor = NuvioTheme.colors.FocusBackground
        ),
        border = CardDefaults.border(
            border = Border.None,
            focusedBorder = Border(NuvioTheme.focusRing.border(2.dp), shape = shape)
        ),
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 13.dp)
                .clearAndSetSemantics {
                    contentDescription = title
                    role = Role.Tab
                    this.selected = isSelected
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(Modifier.width(3.dp).height(30.dp).clip(RoundedCornerShape(2.dp))
                .background(if (selected || focused) NuvioTheme.colors.Secondary else Color.Transparent))
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(23.dp),
                    tint = if (selected || focused) NuvioTheme.colors.FocusRing else NuvioTheme.colors.TextSecondary)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    color = NuvioTheme.colors.TextPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(description, style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
