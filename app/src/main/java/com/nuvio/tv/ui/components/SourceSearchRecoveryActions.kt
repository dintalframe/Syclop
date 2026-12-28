package com.nuvio.tv.ui.components

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Border
import androidx.tv.material3.Text as TvText
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay

/** Recovery actions never turn an unavailable selective retry into a full search. */
@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SourceSearchRecoveryActions(
    diagnostics: SourceSearchDiagnostics,
    isRetrying: Boolean,
    searchSettled: Boolean = true,
    hasSources: Boolean = true,
    retrySessionUnavailable: Boolean = false,
    interrupted: Boolean,
    primaryFocusRequester: FocusRequester,
    onRetryFailedProviders: () -> Unit,
    onRefreshAll: () -> Unit,
    onOpenSettings: () -> Unit,
    hiddenByPreferencesCount: Int = 0,
    onReviewFilters: (() -> Unit)? = null,
    onRetryActionFinished: (restoreFocus: Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(diagnostics.providerOutcomes) {
        now = System.currentTimeMillis()
        while (diagnostics.providerOutcomes.any {
            it.status == SourceProviderStatus.RATE_LIMITED && it.retryAfterEpochMs?.let { deadline -> deadline > now } == true
        }) {
            delay(1_000L)
            now = System.currentTimeMillis()
        }
    }
    val canRetry = searchSettled && diagnostics.complete && !retrySessionUnavailable && diagnostics.retryableProviderCount(now) > 0
    // Keep the action's identity and focus after success. A second OK cannot start Refresh all.
    var retryWasOffered by remember { mutableStateOf(false) }
    LaunchedEffect(canRetry, isRetrying) { if (canRetry || isRetrying) retryWasOffered = true }
    val showRetry = retryWasOffered || canRetry || isRetrying
    val reviewFilters = hiddenByPreferencesCount > 0 && onReviewFilters != null
    val hasCooldown = diagnostics.providerOutcomes.any { it.status == SourceProviderStatus.RATE_LIMITED && !it.canRetry(now) }
    val message = when {
        retrySessionUnavailable -> R.string.source_retry_session_unavailable
        isRetrying -> if (hasSources) R.string.source_retry_keeps_results else R.string.source_retry_finding_source
        !searchSettled && diagnostics.retryableProviderCount(now) > 0 ->
            if (hasSources) R.string.source_retry_wait_for_search else R.string.source_retry_wait_without_sources
        diagnostics.hasAccountError -> R.string.source_provider_account_required
        hasCooldown -> R.string.source_provider_cooldown
        diagnostics.hasUnidentifiedFailure || (interrupted && diagnostics.providerOutcomes.isEmpty()) -> R.string.source_provider_unidentified
        diagnostics.hasSearchFailure -> R.string.source_providers_unavailable
        else -> null
    }
    val actionShape = RoundedCornerShape(NuvioTheme.radii.md)
    val actionColors = ButtonDefaults.colors(containerColor = NuvioTheme.colors.BackgroundCard,
        contentColor = NuvioTheme.colors.TextSecondary, focusedContainerColor = NuvioTheme.colors.FocusBackground,
        focusedContentColor = NuvioTheme.colors.TextPrimary)
    val actionBorder = ButtonDefaults.border(focusedBorder = Border(
        border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs), shape = actionShape))
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)) {
        if (interrupted) Text(stringResource(R.string.source_search_interrupted), style = MaterialTheme.typography.bodySmall,
            color = NuvioTheme.colors.TextSecondary)
        message?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall,
            color = NuvioTheme.colors.TextSecondary) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (reviewFilters) Button(onClick = onReviewFilters, colors = actionColors, border = actionBorder,
                shape = ButtonDefaults.shape(actionShape), scale = ButtonDefaults.scale(focusedScale = 1f),
                modifier = Modifier.focusRequester(primaryFocusRequester)) {
                TvText(stringResource(R.string.stream_review_filters), style = MaterialTheme.typography.labelLarge)
            }
            if (showRetry) {
                val retryFocusRequester = remember { FocusRequester() }
                var retryFocused by remember { mutableStateOf(false) }
                var wasRetrying by remember { mutableStateOf(false) }
                var wasRetryable by remember { mutableStateOf(canRetry) }
                LaunchedEffect(isRetrying, canRetry, retrySessionUnavailable) {
                    if (!isRetrying && (wasRetrying || (wasRetryable && !canRetry))) onRetryActionFinished(retryFocused)
                    wasRetrying = isRetrying
                    wasRetryable = canRetry
                }
                val active = canRetry && !isRetrying
                val label = stringResource(when {
                    retrySessionUnavailable -> R.string.source_retry_session_expired
                    isRetrying -> R.string.source_retrying_failed_providers
                    (!searchSettled || !diagnostics.complete) && diagnostics.retryableProviderCount(now) > 0 -> R.string.source_retry_waiting_providers
                    canRetry -> R.string.source_retry_failed_providers
                    hasCooldown -> R.string.source_provider_retry_wait
                    else -> R.string.source_no_failed_providers
                })
                // A stable focus node survives the button becoming a disabled status. It
                // consumes OK without changing the action to the neighbouring full refresh.
                Box(Modifier.focusRequester(retryFocusRequester)
                    .then(if (!reviewFilters) Modifier.focusRequester(primaryFocusRequester) else Modifier)
                    .onFocusChanged { retryFocused = it.isFocused }
                    .onKeyEvent { event ->
                        if (event.key != Key.DirectionCenter && event.key != Key.Enter && event.key != Key.NumPadEnter) false
                        else {
                            if (active && event.nativeKeyEvent.action == KeyEvent.ACTION_UP && event.nativeKeyEvent.repeatCount == 0)
                                onRetryFailedProviders()
                            true
                        }
                    }
                    .semantics(mergeDescendants = true) {
                        if (active) {
                            role = Role.Button
                            onClick { onRetryFailedProviders(); true }
                        } else disabled()
                    }
                    .focusable()
                    .background(if (retryFocused) NuvioTheme.colors.FocusBackground else NuvioTheme.colors.BackgroundCard,
                        actionShape)
                    .then(if (retryFocused) Modifier.border(NuvioTheme.spacing.xxs, NuvioTheme.colors.FocusRing, actionShape) else Modifier)
                    .padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(label, style = MaterialTheme.typography.labelLarge,
                        color = if (retryFocused) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary)
                }
            }
            if (diagnostics.hasAccountError) Button(onClick = onOpenSettings, colors = actionColors, border = actionBorder,
                shape = ButtonDefaults.shape(actionShape), scale = ButtonDefaults.scale(focusedScale = 1f),
                modifier = if (!reviewFilters && !showRetry) Modifier.focusRequester(primaryFocusRequester) else Modifier) {
                TvText(stringResource(R.string.update_open_settings), style = MaterialTheme.typography.labelLarge)
            }
            Button(onClick = onRefreshAll, colors = actionColors, border = actionBorder,
                shape = ButtonDefaults.shape(actionShape), scale = ButtonDefaults.scale(focusedScale = 1f),
                modifier = if (!reviewFilters && !showRetry && !diagnostics.hasAccountError)
                    Modifier.focusRequester(primaryFocusRequester) else Modifier) {
                TvText(stringResource(R.string.source_refresh_all), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
