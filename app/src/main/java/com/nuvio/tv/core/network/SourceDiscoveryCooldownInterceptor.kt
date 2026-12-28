package com.nuvio.tv.core.network

import androidx.annotation.Keep
import java.io.IOException
import okhttp3.Interceptor
import okhttp3.Response
import retrofit2.Invocation

/** Runtime marker survives renamed Retrofit methods and is carried across OkHttp redirect hops. */
@Keep
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class SourceDiscoveryRequest

internal class SourceDiscoveryRateLimited(val retryAtEpochMs: Long) : IOException("Provider is rate limited.")

/** Network interceptor: applies only to marked stream and inline-meta requests, on every hop. */
internal class SourceDiscoveryCooldownInterceptor(private val cooldowns: OriginCooldown) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.tag(Invocation::class.java)?.method()?.isAnnotationPresent(SourceDiscoveryRequest::class.java) != true)
            return chain.proceed(request)
        cooldowns.deadlineMs(request.url)?.let { throw SourceDiscoveryRateLimited(it) }
        val response = chain.proceed(request)
        if (response.code == 429 || response.code == 503 && response.header("Retry-After") != null) {
            cooldowns.record(response.request.url, response.header("Retry-After"), response.receivedResponseAtMillis)
        }
        return response
    }
}
