package com.nuvio.tv.core.express

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import com.nuvio.tv.core.network.OriginCooldown
import java.net.ProtocolException
import javax.net.ssl.SSLException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

open class ExpressException(message: String) : IOException(message)
internal class ExpressRedirectLimitExceeded : ExpressException("Provider returned too many redirects.")
enum class ExpressHttpFailure { REQUEST_FAILED, TIMEOUT, RATE_LIMITED, ACCOUNT_ERROR, PERMANENT_FAILURE }
class ExpressHttpException(
    val failure: ExpressHttpFailure,
    val retryAfterMillis: Long? = null
) : ExpressException(when (failure) {
    ExpressHttpFailure.REQUEST_FAILED -> "Provider network request failed."
    ExpressHttpFailure.TIMEOUT -> "Provider request timed out."
    ExpressHttpFailure.RATE_LIMITED -> "Provider is rate limited; its retry period has not elapsed."
    ExpressHttpFailure.ACCOUNT_ERROR -> "Provider account authorization is required."
    ExpressHttpFailure.PERMANENT_FAILURE -> "Provider request is unavailable."
})
data class ExpressDocument(val url: String, val text: String)

/** An isolated public-provider client: no shared auth, cookies, diagnostics or debrid headers. */
@Singleton
class ExpressHttpClient internal constructor(
    client: OkHttpClient,
    private val allowHttpForTests: Boolean = false,
    private val clock: () -> Long = System::currentTimeMillis,
    private val originCooldown: OriginCooldown = OriginCooldown(clock)
) {
    @Inject constructor(originCooldown: OriginCooldown = OriginCooldown()) : this(OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build(), originCooldown = originCooldown)

    // Redirects must pass through validated destinations, origin limits and the search budget,
    // including when an internally supplied client has OkHttp's automatic redirects enabled.
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    private val permits = Semaphore(3)
    // A busy host cannot occupy all global HTTP slots. Cooldowns also apply across searches.
    private val hostPermits = ConcurrentHashMap<String, Semaphore>()

    fun validatedUrl(value: String): HttpUrl {
        val url = value.toHttpUrlOrNull() ?: throw ExpressException("Enter a valid HTTPS provider URL.")
        if ((!url.isHttps && !allowHttpForTests) || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            throw ExpressException("Provider URLs must use HTTPS without embedded credentials.")
        }
        return url
    }

    suspend fun get(
        value: String,
        maxBytes: Int = 4 * 1024 * 1024,
        beforeRedirect: (suspend (HttpUrl) -> Unit)? = null
    ): ExpressDocument {
        var target = validatedUrl(value)
        repeat(4) { redirectIndex ->
            if (redirectIndex > 0) beforeRedirect?.invoke(target)
            val host = target.originKey()
            val result = hostPermits.getOrPut(host) { Semaphore(2) }.withPermit {
                checkCooldown(target)
                permits.withPermit {
                    // Another request may have received Retry-After while this one waited.
                    checkCooldown(target)
                    fetch(target, maxBytes)
                }
            }
            if (result.redirect == null) return ExpressDocument(target.toString(), result.text.orEmpty())
            target = validatedUrl(target.resolve(result.redirect)?.toString()
                ?: throw ExpressException("Provider returned an invalid redirect."))
        }
        throw ExpressRedirectLimitExceeded()
    }

    private fun checkCooldown(url: HttpUrl) {
        val remaining = originCooldown.remainingMs(url)
        if (remaining > 0L) throw ExpressHttpException(ExpressHttpFailure.RATE_LIMITED, remaining)
    }

    private data class Fetch(val text: String? = null, val redirect: String? = null)

    private suspend fun fetch(url: HttpUrl, maxBytes: Int): Fetch = suspendCancellableCoroutine { continuation ->
        val wikidata = url.host == "www.wikidata.org"
        val call = client.newCall(Request.Builder().url(url)
            .header("User-Agent", if (wikidata) "Syclop/Express (https://github.com/dintalframe/Syclop/issues)" else "Syclop/Express")
            .header("Accept", "application/json,text/html,application/xml;q=0.9,*/*;q=0.5").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(ExpressHttpException(
                    when (e) {
                        is InterruptedIOException -> ExpressHttpFailure.TIMEOUT
                        is SSLException, is ProtocolException -> ExpressHttpFailure.PERMANENT_FAILURE
                        else -> ExpressHttpFailure.REQUEST_FAILED
                    }))
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use {
                        if (response.code == 429 || response.code == 503 && response.header("Retry-After") != null) {
                            originCooldown.record(url, response.header("Retry-After"))
                            throw ExpressHttpException(ExpressHttpFailure.RATE_LIMITED, originCooldown.remainingMs(url))
                        }
                        if (response.code in 300..399) {
                            val location = response.header("Location") ?: throw ExpressException("Provider redirect has no destination.")
                            if (continuation.isActive) continuation.resume(Fetch(redirect = location))
                            return
                        }
                        if (!response.isSuccessful) throw ExpressHttpException(when (response.code) {
                            401, 403 -> ExpressHttpFailure.ACCOUNT_ERROR
                            408 -> ExpressHttpFailure.TIMEOUT
                            425, 500, 502, 503, 504 -> ExpressHttpFailure.REQUEST_FAILED
                            else -> ExpressHttpFailure.PERMANENT_FAILURE
                        })
                        val body = response.body ?: throw ExpressException("Provider returned an empty response.")
                        if (body.contentLength() > maxBytes) throw ExpressException("Provider response exceeds the size limit.")
                        val output = ByteArrayOutputStream()
                        val input = body.byteStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            if (output.size() + count > maxBytes) throw ExpressException("Provider response exceeds the size limit.")
                            output.write(buffer, 0, count)
                        }
                        if (continuation.isActive) continuation.resume(Fetch(text = output.toString("UTF-8")))
                    }
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(when (error) {
                        is ExpressException -> error // Declarative parser and response safety failures stay permanent.
                        is InterruptedIOException -> ExpressHttpException(ExpressHttpFailure.TIMEOUT)
                        is SSLException, is ProtocolException -> ExpressHttpException(ExpressHttpFailure.PERMANENT_FAILURE)
                        is IOException -> ExpressHttpException(ExpressHttpFailure.REQUEST_FAILED)
                        else -> ExpressException("Provider response could not be read safely.")
                    })
                }
            }
        })
    }

    private fun HttpUrl.originKey(): String = "$scheme://$host:$port"

    internal fun retryAfterMillis(value: String?, now: Long): Long = OriginCooldown.retryAfterMillis(value, now)
}
