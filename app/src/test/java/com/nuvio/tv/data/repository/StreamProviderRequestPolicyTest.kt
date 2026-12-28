package com.nuvio.tv.data.repository

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceSearchReason
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.Headers
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import retrofit2.Response

class StreamProviderRequestPolicyTest {
    @Test fun `healthy same-origin requests stay parallel and later admissions honor cooldown`() = runTest {
        var now = 1_000L
        val policy = StreamProviderRequestPolicy(clock = { now })
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var requests = 0
        val slow = async {
            policy.execute("https://same.example/slow", "slow") {
                requests++; entered.complete(Unit); release.await(); Response.success("slow")
            }
        }
        entered.await()
        val fast = policy.execute("https://same.example/fast", "fast") { requests++; Response.success("fast") }
        assertEquals(NetworkResult.Success("fast"), fast.result)
        assertFalse(slow.isCompleted)
        val limited = policy.execute("https://same.example/limited", "limited") {
            requests++; errorResponse<String>(429, "60")
        }
        assertEquals(61_000L, limited.outcome.retryAfterEpochMs)
        val blocked = policy.execute("https://same.example/meta", "other-installation") {
            requests++; Response.success("unexpected")
        }
        assertEquals(SourceProviderStatus.RATE_LIMITED, blocked.outcome.status)
        assertFalse(blocked.outcome.canRetry(now))
        assertEquals(3, requests)
        release.complete(Unit)
        assertEquals(NetworkResult.Success("slow"), slow.await().result)
        now = 61_000L
        assertTrue(blocked.outcome.canRetry(now))
        assertEquals(NetworkResult.Success("recovered"), policy.execute("https://same.example/stream", "limited") {
            requests++; Response.success("recovered")
        }.result)
        assertEquals(4, requests)
    }

    @Test fun `simultaneous rate limits retain largest deadline and do not affect another origin`() = runTest {
        val policy = StreamProviderRequestPolicy(clock = { 1_000L })
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val short = async { policy.execute("https://same.example/short", "short") {
            entered.complete(Unit); release.await(); errorResponse<String>(429, "5")
        } }
        entered.await()
        policy.execute("https://same.example/long", "long") { errorResponse<String>(503, "60") }
        release.complete(Unit)
        short.await()
        var requests = 0
        val blocked = policy.execute("https://same.example/again", "again") { requests++; Response.success("bad") }
        assertEquals(61_000L, blocked.outcome.retryAfterEpochMs)
        assertEquals(NetworkResult.Success("ok"), policy.execute("https://other.example/stream", "other") {
            requests++; Response.success("ok")
        }.result)
        assertEquals(1, requests)
    }

    @Test fun `only transport timeouts and temporary HTTP failures are eligible`() = runTest {
        val policy = StreamProviderRequestPolicy(clock = { 0L })
        for ((code, expected) in mapOf(401 to SourceProviderStatus.ACCOUNT_ERROR, 403 to SourceProviderStatus.ACCOUNT_ERROR,
            404 to SourceProviderStatus.EMPTY, 400 to SourceProviderStatus.PERMANENT_FAILURE,
            408 to SourceProviderStatus.TEMPORARY_FAILURE, 500 to SourceProviderStatus.TEMPORARY_FAILURE,
            503 to SourceProviderStatus.TEMPORARY_FAILURE, 501 to SourceProviderStatus.PERMANENT_FAILURE)) {
            val result = policy.execute("https://$code.example/stream", "opaque-$code") { errorResponse<String>(code) }
            assertEquals(code.toString(), expected, result.outcome.status)
        }
        val timeout = policy.execute<String>("https://timeout.example/stream", "opaque") { throw SocketTimeoutException("secret URL") }
        assertEquals(mapOf(SourceSearchReason.TIMEOUT to 1), timeout.outcome.counts)
        assertTrue(timeout.outcome.canRetry(0L))
        val network = policy.execute<String>("https://network.example/stream", "opaque") { throw IOException("secret account") }
        assertTrue(network.outcome.canRetry(0L))
        val tls = policy.execute<String>("https://tls.example/stream", "opaque") { throw SSLHandshakeException("secret") }
        assertFalse(tls.outcome.canRetry(0L))
        val parser = policy.execute<String>("https://parser.example/stream", "opaque") { throw IllegalStateException("secret") }
        assertFalse(parser.outcome.canRetry(0L))
        assertFalse(listOf(timeout, network, tls, parser).toString().contains("secret"))
    }

    @Test fun `untrusted Retry-After values have fixed safe fallback and saturating bounds`() {
        val policy = StreamProviderRequestPolicy()
        assertEquals(60_000L, policy.retryAfterMillis(null, 0L))
        assertEquals(60_000L, policy.retryAfterMillis("credential-text", 0L))
        assertEquals(Long.MAX_VALUE, policy.retryAfterMillis(Long.MAX_VALUE.toString(), 0L))
        assertEquals(119_000L, policy.retryAfterMillis("Thu, 01 Jan 1970 00:02:00 GMT", 1_000L))
    }

    @Test fun `synthetic Retrofit errors establish requested origin without poisoning dummy localhost`() = runTest {
        val cooldowns = com.nuvio.tv.core.network.OriginCooldown { 1_000L }
        val policy = StreamProviderRequestPolicy(clock = { 1_000L }, cooldowns = cooldowns)
        policy.execute("https://actual.example/stream/movie/id.json?private=config", "opaque") {
            Response.error<String>(429, "limited".toResponseBody())
        }
        var requests = 0
        val blocked = policy.execute("https://actual.example/meta/movie/id.json", "opaque") { requests++; Response.success("bad") }
        assertEquals(SourceProviderStatus.RATE_LIMITED, blocked.outcome.status)
        val localhost = policy.execute("http://localhost/stream/movie/id.json", "opaque-local") { requests++; Response.success("local") }
        assertEquals(NetworkResult.Success("local"), localhost.result)
        assertEquals(1, requests)
    }

    private fun <T> errorResponse(code: Int, retryAfter: String? = null): Response<T> = Response.error(
        "synthetic".toResponseBody(), okhttp3.Response.Builder().request(Request.Builder().url("https://same.example").build())
            .protocol(Protocol.HTTP_1_1).code(code).message("Synthetic")
            .headers(Headers.Builder().apply { if (retryAfter != null) add("Retry-After", retryAfter) }.build()).build())
}
