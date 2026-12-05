package com.nuvio.tv.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DirectDebridFailure
import com.nuvio.tv.core.debrid.DirectDebridFailureReason
import com.nuvio.tv.ui.theme.NuvioTheme

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun SourceResolutionRecovery(
    failure: DirectDebridFailure,
    failedSourceIdentity: String?,
    hasAlternative: Boolean,
    onChooseAlternative: () -> Unit,
    onReload: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primaryFocusRequester = remember { FocusRequester() }
    val needsSettings = failure.reason == DirectDebridFailureReason.AUTH_EXPIRED ||
        failure.reason == DirectDebridFailureReason.ACCOUNT_REQUIRED
    LaunchedEffect(failure, failedSourceIdentity) {
        withFrameNanos { }
        runCatching { primaryFocusRequester.requestFocus() }
    }
    Column(modifier.fillMaxWidth().padding(NuvioTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
        Text(failure.localizedMessage(LocalResources.current), style = MaterialTheme.typography.bodyMedium,
            color = NuvioTheme.colors.TextPrimary)
        if (!needsSettings && !hasAlternative) {
            Text(stringResource(R.string.source_repair_no_alternative), style = MaterialTheme.typography.labelMedium,
                color = NuvioTheme.colors.TextSecondary)
        }
        Button(modifier = Modifier.focusRequester(primaryFocusRequester), onClick = {
            when {
                needsSettings -> onOpenSettings()
                hasAlternative -> onChooseAlternative()
                else -> onReload()
            }
        }) {
            Text(stringResource(when {
                needsSettings -> R.string.update_open_settings
                hasAlternative -> R.string.source_repair_choose_another
                else -> R.string.source_repair_find_sources
            }))
        }
        if (needsSettings && hasAlternative) Button(onClick = onChooseAlternative) {
            Text(stringResource(R.string.source_repair_choose_another))
        }
    }
}
