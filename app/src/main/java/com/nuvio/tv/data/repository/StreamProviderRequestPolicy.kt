package com.nuvio.tv.data.repository

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.network.OriginCooldown
import com.nuvio.tv.core.network.SourceDiscoveryRateLimited
import com.nuvio.tv.domain.model.SourceProviderOutcome
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceSearchReason
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.Response

internal data class StreamProviderResponse<T>(
    val result: NetworkResult<T>,
    val outcome: SourceProviderOutcome
)

/** Origin cooldowns cover stream and inline-meta requests, including deliberate full refreshes. */
internal class StreamProviderRequestPolicy(
    private val clock: () -> Long = System::currentTimeMillis,
    private val cooldowns: OriginCooldown = OriginCooldown(clock)
) {

    suspend fun <T> execute(url: String, providerId: String,
        request: suspend () -> Response<T>): StreamProviderResponse<T> {
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null) return failure(providerId, SourceProviderStatus.PERMANENT_FAILURE, "Invalid provider URL.")
        // Admission is immediate. Work admitted before another response establishes a cooldown
        // may finish, while later requests observe the largest origin deadline.
        return run {
            cooldowns.deadlineMs(parsed)?.let { until ->
                return@run failure(providerId, SourceProviderStatus.RATE_LIMITED,
                    "Provider is rate limited.", 429, until, SourceSearchReason.RATE_LIMITED)
            }
            try {
                val response = request()
                val code = response.code()
                if (code == 429 || code == 503 && response.headers()["Retry-After"] != null) {
                    val raw = response.raw()
                    // Retrofit's synthetic success/error fixtures use a dummy localhost request.
                    // Real responses, including redirects to a root path, carry a network/cache response.
                    val synthetic = raw.request.url.toString() == "http://localhost/" &&
                        raw.networkResponse == null && raw.cacheResponse == null && raw.priorResponse == null
                    val respondingUrl = if (synthetic) parsed else raw.request.url
                    val until = cooldowns.record(respondingUrl, response.headers()["Retry-After"], raw.receivedResponseAtMillis)
                    failure(providerId, SourceProviderStatus.RATE_LIMITED, "Provider is rate limited.", code,
                        until, SourceSearchReason.RATE_LIMITED)
                } else if (response.isSuccessful) {
                    response.body()?.let {
                        StreamProviderResponse(NetworkResult.Success(it), SourceProviderOutcome(providerId, SourceProviderStatus.SUCCEEDED))
                    } ?: failure(providerId, SourceProviderStatus.PERMANENT_FAILURE, "Provider returned an empty response.")
                } else when (code) {
                    404 -> StreamProviderResponse(NetworkResult.Error("Not Found", code), SourceProviderOutcome(providerId, SourceProviderStatus.EMPTY))
                    401, 403 -> failure(providerId, SourceProviderStatus.ACCOUNT_ERROR, "Provider account authorization is required.", code)
                    408 -> failure(providerId, SourceProviderStatus.TEMPORARY_FAILURE, "Provider request timed out.", code,
                        reason = SourceSearchReason.TIMEOUT)
                    425, 500, 502, 503, 504 -> failure(providerId, SourceProviderStatus.TEMPORARY_FAILURE, "Provider request failed.", code)
                    else -> failure(providerId, SourceProviderStatus.PERMANENT_FAILURE, "Provider request is unavailable.", code)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (error is SourceDiscoveryRateLimited) return@run failure(providerId, SourceProviderStatus.RATE_LIMITED,
                    "Provider is rate limited.", 429, error.retryAtEpochMs, SourceSearchReason.RATE_LIMITED)
                val transient = error is IOException && error !is SSLException && error !is ProtocolException
                failure(providerId, if (transient) SourceProviderStatus.TEMPORARY_FAILURE else SourceProviderStatus.PERMANENT_FAILURE,
                    if (error is InterruptedIOException) "Provider request timed out." else "Provider request failed.",
                    reason = if (error is InterruptedIOException) SourceSearchReason.TIMEOUT else SourceSearchReason.REQUEST_FAILED)
            }
        }
    }

    private fun <T> failure(providerId: String, status: SourceProviderStatus, message: String, code: Int? = null,
        retryAt: Long? = null, reason: SourceSearchReason = SourceSearchReason.REQUEST_FAILED) =
        StreamProviderResponse<T>(NetworkResult.Error(message, code),
            SourceProviderOutcome(providerId, status, retryAt, mapOf(reason to 1)))

    internal fun retryAfterMillis(value: String?, now: Long): Long = OriginCooldown.retryAfterMillis(value, now)
}
