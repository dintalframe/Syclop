package com.nuvio.tv.core.network

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.HttpUrl

/** Memory-only HTTP origin deadlines; paths, query configuration and credentials are never retained. */
@Singleton
class OriginCooldown internal constructor(private val clock: () -> Long) {
    @Inject constructor() : this(System::currentTimeMillis)

    private data class Origin(val scheme: String, val host: String, val port: Int)
    private val deadlines = mutableMapOf<Origin, Long>()

    @Synchronized fun deadlineMs(url: HttpUrl): Long? {
        removeExpired()
        return deadlines[url.origin()]
    }

    @Synchronized fun record(url: HttpUrl, retryAfter: String?, receivedAtMs: Long? = null): Long {
        removeExpired()
        val now = clock()
        val observedAt = receivedAtMs?.takeIf { it > 0L && it <= now } ?: now
        val delay = retryAfterMillis(retryAfter, observedAt)
        val until = if (Long.MAX_VALUE - observedAt < delay) Long.MAX_VALUE else observedAt + delay
        val origin = url.origin()
        return maxOf(deadlines[origin] ?: Long.MIN_VALUE, until).also { deadlines[origin] = it }
    }

    fun remainingMs(url: HttpUrl): Long = deadlineMs(url)?.let { (it - clock()).coerceAtLeast(0L) } ?: 0L

    private fun removeExpired() { val now = clock(); deadlines.entries.removeAll { it.value <= now } }
    private fun HttpUrl.origin() = Origin(scheme, host, port)

    companion object {
        internal fun retryAfterMillis(value: String?, now: Long): Long {
            value?.trim()?.toLongOrNull()?.takeIf { it >= 0L }?.let {
                return if (it > Long.MAX_VALUE / 1_000L) Long.MAX_VALUE else it * 1_000L
            }
            val date = value?.let { runCatching {
                SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT"); isLenient = false
                }.parse(it)?.time
            }.getOrNull() }
            return date?.let { (it - now).coerceAtLeast(0L) } ?: 60_000L
        }
    }
}
