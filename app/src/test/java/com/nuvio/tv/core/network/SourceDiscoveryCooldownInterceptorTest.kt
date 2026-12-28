package com.nuvio.tv.core.network

import android.content.Context
import com.nuvio.tv.core.di.NetworkModule
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.data.repository.StreamProviderRequestPolicy
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.ui.screens.player.testTls
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.net.ProtocolException

class SourceDiscoveryCooldownInterceptorTest {
    @get:Rule val cache = TemporaryFolder()

    @Test fun `redirect origin cooldown gates direct meta and other aliases without cooling the entry origin`() = runBlocking {
        MockWebServer().use { entry -> MockWebServer().use { limited ->
            var now = 1_000L
            val cooldowns = OriginCooldown { now }
            val client = client(cooldowns)
            val api = api(client)
            val policy = StreamProviderRequestPolicy(clock = { now }, cooldowns = cooldowns)
            entry.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) = MockResponse().setResponseCode(302)
                    .setHeader("Location", limited.url("/destination?private=configuration"))
            }
            limited.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "60"))
            val first = policy.execute(entry.url("/stream/movie/id.json").toString(), "opaque") {
                api.getStreams(entry.url("/stream/movie/id.json").toString())
            }
            assertEquals(SourceProviderStatus.RATE_LIMITED, first.outcome.status)
            assertEquals(61_000L, first.outcome.retryAfterEpochMs)
            assertNull(cooldowns.deadlineMs(entry.url("/")))
            val direct = policy.execute(limited.url("/stream/movie/id.json").toString(), "direct") {
                api.getStreams(limited.url("/stream/movie/id.json").toString())
            }
            assertEquals(SourceProviderStatus.RATE_LIMITED, direct.outcome.status)
            val meta = policy.execute(limited.url("/meta/movie/id.json").toString(), "meta") {
                api.getInlineStreamMeta(limited.url("/meta/movie/id.json").toString())
            }
            assertEquals(SourceProviderStatus.RATE_LIMITED, meta.outcome.status)
            val alias = policy.execute(entry.url("/other/stream/movie/id.json").toString(), "alias") {
                api.getStreams(entry.url("/other/stream/movie/id.json").toString())
            }
            assertEquals(SourceProviderStatus.RATE_LIMITED, alias.outcome.status)
            assertEquals(2, entry.requestCount)
            assertEquals(1, limited.requestCount)
            assertFalse(alias.toString().contains("private"))
            now = 61_000L
            limited.enqueue(MockResponse().setBody("""{"streams":[]}"""))
            assertTrue(policy.execute(limited.url("/stream/movie/id.json").toString(), "recovered") {
                api.getStreams(limited.url("/stream/movie/id.json").toString())
            }.result is NetworkResult.Success)
            assertEquals(2, limited.requestCount)
        } }
    }

    @Test fun `unmarked manifest and raw requests retain their existing network behavior`() = runBlocking {
        MockWebServer().use { server ->
            val cooldowns = OriginCooldown { 1_000L }
            val client = client(cooldowns)
            val api = api(client)
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "60"))
            assertEquals(429, api.getManifest(server.url("/manifest.json").toString()).code())
            assertNull(cooldowns.deadlineMs(server.url("/")))
            server.enqueue(MockResponse().setBody("""{"streams":[]}"""))
            assertTrue(api.getStreams(server.url("/stream/movie/id.json").toString()).isSuccessful)
            cooldowns.record(server.url("/"), "60")
            server.enqueue(MockResponse().setBody("""{"meta":null}"""))
            assertTrue(api.getMeta(server.url("/meta/movie/id.json").toString()).isSuccessful)
            try { api.getInlineStreamMeta(server.url("/meta/movie/id.json").toString()); fail("Expected inline cooldown") }
            catch (_: SourceDiscoveryRateLimited) { }
            server.enqueue(MockResponse().setBody("raw"))
            client.newCall(Request.Builder().url(server.url("/subtitle.srt")).build()).execute().use { assertEquals(200, it.code) }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun `marked requests retain HTTPS downgrade rejection on every redirect`() = runBlocking {
        val tls = testTls()
        MockWebServer().use { clear -> MockWebServer().use { secure ->
            secure.useHttps(tls.serverContext.socketFactory, false)
            secure.start()
            val secureUrl = secure.url("/stream/movie/id.json").newBuilder().host("127.0.0.1").build()
            secure.enqueue(MockResponse().setResponseCode(302).setHeader("Location", clear.url("/blocked")))
            val trusted = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, tls.trustManager).build()
            val api = api(client(OriginCooldown(), trusted))
            try { api.getStreams(secureUrl.toString()); fail("Expected downgrade rejection") }
            catch (_: ProtocolException) { }
            assertEquals(1, secure.requestCount)
            assertEquals(0, clear.requestCount)
        } }
    }

    private fun client(cooldowns: OriginCooldown, base: OkHttpClient = OkHttpClient()): OkHttpClient {
        val context = mockk<Context>()
        every { context.cacheDir } returns cache.root
        return NetworkModule.provideAddonOkHttpClient(context, base, cooldowns)
    }

    private fun api(client: OkHttpClient): AddonApi = Retrofit.Builder().baseUrl("https://unused.invalid/")
        .client(client).addConverterFactory(MoshiConverterFactory.create(Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()))
        .build().create(AddonApi::class.java)
}
