package com.nuvio.tv.domain.model

/** Fixed reason codes only: never retains provider URLs, account tokens or response payloads. */
enum class SourceSearchReason(val label: String) {
    MISSING_MAPPING("missing anime mapping"),
    ANIME_METADATA_FAILED("anime catalog lookup failures"),
    MISSING_COORDINATES("providers missing search data"),
    TIMEOUT("timed out"),
    RATE_LIMITED("rate limited"),
    PARSER_ERROR("parser failures"),
    TITLE_MISMATCH("unrelated titles"),
    SEASON_PACK_HIDDEN("season packs hidden"),
    INVALID_HASH("invalid source hashes"),
    DUPLICATE("duplicates removed"),
    REQUEST_FAILED("request failures"),
    UNSUPPORTED("unsupported definitions"),
    REQUEST_BUDGET("request limit reached")
}

enum class SourceProviderStatus {
    RUNNING, SUCCEEDED, EMPTY, TEMPORARY_FAILURE, RATE_LIMITED, ACCOUNT_ERROR, PERMANENT_FAILURE
}

/** Request-scoped opaque identity only; never contains a URL, title, credential or response text. */
data class SourceProviderOutcome(
    val providerId: String,
    val status: SourceProviderStatus,
    val retryAfterEpochMs: Long? = null,
    val counts: Map<SourceSearchReason, Int> = emptyMap()
) {
    fun canRetry(nowMs: Long = System.currentTimeMillis()): Boolean =
        status == SourceProviderStatus.TEMPORARY_FAILURE ||
            (status == SourceProviderStatus.RATE_LIMITED && retryAfterEpochMs != null && nowMs >= retryAfterEpochMs)
}

data class SourceSearchDiagnostics(
    val providers: Int = 0,
    val completed: Int = 0,
    val failed: Int = 0,
    val sourceCount: Int = 0,
    val complete: Boolean = false,
    val counts: Map<SourceSearchReason, Int> = emptyMap(),
    val providerOutcomes: List<SourceProviderOutcome> = emptyList(),
    val unidentifiedFailure: Boolean = false
) {
    fun retryableProviderCount(nowMs: Long = System.currentTimeMillis()): Int =
        providerOutcomes.count { it.canRetry(nowMs) }

    val hasAccountError: Boolean get() = providerOutcomes.any { it.status == SourceProviderStatus.ACCOUNT_ERROR }
    val hasUnidentifiedFailure: Boolean get() = unidentifiedFailure || (hasSearchFailure && providerOutcomes.isEmpty())

    val hasProviderSearchIssue: Boolean
        get() = failed > 0 || counts.any { (reason, count) ->
            count > 0 && when (reason) {
                SourceSearchReason.MISSING_COORDINATES,
                SourceSearchReason.TIMEOUT,
                SourceSearchReason.RATE_LIMITED,
                SourceSearchReason.PARSER_ERROR,
                SourceSearchReason.REQUEST_FAILED,
                SourceSearchReason.UNSUPPORTED,
                SourceSearchReason.REQUEST_BUDGET -> true
                else -> false
            }
        }

    val hasSearchFailure: Boolean
        get() = hasProviderSearchIssue ||
            counts.getOrDefault(SourceSearchReason.MISSING_MAPPING, 0) > 0 ||
            counts.getOrDefault(SourceSearchReason.ANIME_METADATA_FAILED, 0) > 0

    fun summary(): String = buildString {
        append(completed).append('/').append(providers).append(" providers completed")
        counts.entries.filter { it.value > 0 }.forEach { (reason, count) ->
            append(" · ").append(count).append(' ').append(reason.label)
        }
    }

    companion object {
        fun combine(reports: List<SourceSearchDiagnostics>): SourceSearchDiagnostics = SourceSearchDiagnostics(
            providers = reports.sumOf { it.providers }, completed = reports.sumOf { it.completed },
            failed = reports.sumOf { it.failed }, sourceCount = reports.sumOf { it.sourceCount },
            complete = reports.all { it.complete },
            counts = SourceSearchReason.entries.mapNotNull { reason ->
                reports.sumOf { it.counts[reason] ?: 0 }.takeIf { it > 0 }?.let { reason to it }
            }.toMap(),
            providerOutcomes = reports.flatMap { it.providerOutcomes }.distinctBy { it.providerId },
            unidentifiedFailure = reports.any { it.hasUnidentifiedFailure }
        )
    }
}
