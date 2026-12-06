package com.nuvio.tv.ui.components

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun EmptyScreenState(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
    height: Dp = 400.dp,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .height(height),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (icon != null) {
            Box(Modifier.size(64.dp).background(NuvioTheme.colors.BackgroundCard,
                RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                Icon(imageVector = icon, contentDescription = null,
                    modifier = Modifier.size(32.dp), tint = NuvioTheme.colors.TextSecondary)
            }
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))
        }

        Text(
            text = title,
            style = NuvioTheme.textStyles.sectionTitle,
            modifier = Modifier.widthIn(max = 620.dp),
            textAlign = TextAlign.Center,
            color = NuvioTheme.colors.TextPrimary
        )

        if (subtitle != null) {
            Spacer(modifier = Modifier.height(NuvioTheme.spacing.sm))
            Text(
                text = subtitle,
                modifier = Modifier.widthIn(max = 620.dp),
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextSecondary
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(NuvioTheme.spacing.lg))
            Button(onClick = onAction, colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.Secondary,
                contentColor = NuvioTheme.colors.OnSecondary,
                focusedContainerColor = NuvioTheme.colors.FocusRing,
                focusedContentColor = NuvioTheme.colors.OnSecondary
            ), shape = ButtonDefaults.shape(RoundedCornerShape(10.dp))) {
                Text(actionLabel, style = NuvioTheme.textStyles.button)
            }
        }
    }
}
