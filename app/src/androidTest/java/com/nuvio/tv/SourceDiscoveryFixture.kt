@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv

import android.app.UiModeManager
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Xml
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.core.backup.BackupRestoreBootstrap
import com.nuvio.tv.core.debrid.*
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.streams.ServicePlaybackGrantRegistry
import com.nuvio.tv.core.streams.SyclopPlaybackPolicy
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.*
import com.nuvio.tv.data.mediaserver.*
import com.nuvio.tv.data.remote.api.*
import com.nuvio.tv.data.remote.dto.*
import com.nuvio.tv.data.repository.StreamRepositoryImpl
import com.nuvio.tv.domain.model.*
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.squareup.moshi.Moshi
import java.io.File
import java.lang.reflect.Proxy
import java.net.URI
import java.net.URLDecoder
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request as HttpRequest
import okhttp3.Response as HttpResponse
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import retrofit2.Response
import org.xmlpull.v1.XmlPullParser

/** APIs and connected-service preferences are fixture owned; no live transport is delegated to. */
internal class SourceDiscoveryFixture(context: Context, val media: ByteArray) : AutoCloseable {
    enum class Outcome { RESULTS, RECOVERY, EMPTY, HIDDEN, ERROR, TIMEOUT_RECOVERY, RATE_LIMITED }

    data class Request(val label: String, val type: String, val videoId: String,
        val season: Int?, val episode: Int?, val filename: String)

    data class Counts(val streams: List<Int>, val meta: List<Int>, val errors: Int,
        val empty: Int, val returned: Int, val native: Int, val opens: Int, val bytes: Long) {
        operator fun minus(before: Counts) = Counts(
            streams.zip(before.streams) { a, b -> a - b }, meta.zip(before.meta) { a, b -> a - b },
            errors - before.errors, empty - before.empty, returned - before.returned,
            native - before.native, opens - before.opens, bytes - before.bytes)
    }

    private class FixtureContext(base: Context) : ContextWrapper(base) {
        private val root = File(base.cacheDir, "source-discovery-fixture/state-${SystemClock.elapsedRealtimeNanos()}")
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }
        override fun getNoBackupFilesDir(): File = File(root, "no-backup").apply { mkdirs() }
        fun removeFixtureState() { check(root.parentFile?.name == "source-discovery-fixture"); root.deleteRecursively() }
    }

    private val isolatedContext = FixtureContext(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val factory = ProfileDataStoreFactory(isolatedContext)
    private val profiles = ProfileManager(ProfileDataStore(isolatedContext, Moshi.Builder().build()),
        factory, emptySet(), ProfileLockStateDataStore(isolatedContext), isolatedContext)
    private val fixtureCipher = DebridCredentialCipher { SecretKeySpec(ByteArray(32) { 23 }, "AES") }
    private val settings = DebridSettingsDataStore(factory, profiles, fixtureCipher)
    private val grants = ServicePlaybackGrantRegistry({ SystemClock.elapsedRealtime() })
    private val plans = ConcurrentHashMap<String, Pair<Request, Outcome>>()
    private val inputs = ConcurrentHashMap<String, Request>()
    private val attempts = ConcurrentHashMap<String, AtomicInteger>()
    private val streamCalls = List(4) { AtomicInteger() }
    private val metaCalls = List(4) { AtomicInteger() }
    private val errorResponses = AtomicInteger()
    private val emptyResponses = AtomicInteger()
    private val returnedStreams = AtomicInteger()
    private val nativeCalls = AtomicInteger()
    private val opens = AtomicInteger()
    private val bytesRead = AtomicLong()
    private val issuedUrls = ConcurrentHashMap.newKeySet<String>()
    val unexpectedCalls = AtomicInteger()

    // Distinct reserved origins avoid any shared-origin retry/cooldown interactions.
    val addons = (0..3).map { index -> Addon(id = "discovery-fixture-$index", name = "fixture-p$index",
        version = "1", description = null, logo = null,
        baseUrl = "https://discovery-provider-$index.invalid", catalogs = emptyList(), types = emptyList(),
        resources = listOf(AddonResource("stream", listOf("movie", "series", "anime"), listOf("tt")))) }
    val recoveredProviderName: String get() = addons[3].displayName
    val installedNames: Set<String> = addons.mapTo(linkedSetOf()) { it.displayName }
    private val addonRepository = object : AddonRepository {
        override fun getInstalledAddons() = flowOf(addons)
        override suspend fun fetchAddon(baseUrl: String): NetworkResult<Addon> = unexpected()
        override suspend fun addAddon(url: String): Unit = unexpected()
        override suspend fun removeAddon(url: String): Unit = unexpected()
        override suspend fun setAddonOrder(urls: List<String>): Unit = unexpected()
        override suspend fun setAddonEnabled(url: String, enabled: Boolean): Unit = unexpected()
    }
    // Interface delegation also implements future endpoints without mentioning them in
    // this baseline-compatible source. Only these explicit suspend fakes are allowed;
    // e.g. stream-only manifests must never request a new inline-meta endpoint.
    private val addonApi = object : AddonApi by forbiddenApi<AddonApi>() {
        override suspend fun getStreams(streamUrl: String): Response<StreamResponseDto> {
            val uri = URI(streamUrl)
            val index = addons.indexOfFirst { URI(it.baseUrl).host == uri.host }
            check(index >= 0) { "Unexpected fixture provider." }
            val id = URLDecoder.decode(uri.rawPath.substringAfterLast('/').removeSuffix(".json"), "UTF-8")
            val (request, outcome) = requireNotNull(plans[id])
            val attempt = attempts.getOrPut("$id:$index") { AtomicInteger() }.incrementAndGet()
            streamCalls[index].incrementAndGet()
            delay(PROVIDER_DELAYS_MS[index])
            if (outcome == Outcome.TIMEOUT_RECOVERY && index == 3 && attempt == 1) {
                errorResponses.incrementAndGet()
                throw SocketTimeoutException("Owned provider timeout fixture.")
            }
            if (outcome == Outcome.RATE_LIMITED && index == 3) {
                errorResponses.incrementAndGet()
                val now = System.currentTimeMillis()
                val raw = HttpResponse.Builder().request(HttpRequest.Builder().url(streamUrl).build())
                    .protocol(Protocol.HTTP_1_1).code(429).message("Owned rate limit fixture")
                    .header("Retry-After", COOLDOWN_SECONDS.toString())
                    .sentRequestAtMillis(now).receivedResponseAtMillis(now).build()
                return Response.error("fixture rate limited".toResponseBody("text/plain".toMediaType()), raw)
            }
            if (outcome == Outcome.ERROR || outcome == Outcome.RECOVERY && index == 3 && attempt == 1) {
                errorResponses.incrementAndGet()
                return Response.error(503, "fixture unavailable".toResponseBody("text/plain".toMediaType()))
            }
            if (outcome == Outcome.EMPTY || index == 2) {
                emptyResponses.incrementAndGet()
                return Response.success(StreamResponseDto(emptyList()))
            }
            val input = inputUrl(request, index)
            val dto = if (outcome == Outcome.HIDDEN) StreamDto(name = "fixture hidden", url = input)
                else StreamDto(name = "fixture source", title = request.filename, url = input,
                    behaviorHints = BehaviorHintsDto(filename = request.filename, videoSize = media.size.toLong()),
                    clientResolve = StreamClientResolveDto(type = "hoster", filename = request.filename,
                        mediaType = request.type, mediaId = request.videoId, season = request.season,
                        episode = request.episode, service = DebridProviders.REAL_DEBRID_ID, isCached = true))
            returnedStreams.incrementAndGet()
            return Response.success(StreamResponseDto(listOf(dto)))
        }
        override suspend fun getMeta(metaUrl: String): Response<MetaResponseDto> {
            val index = addons.indexOfFirst { URI(it.baseUrl).host == URI(metaUrl).host }
            check(index >= 0)
            metaCalls[index].incrementAndGet()
            return Response.success(MetaResponseDto())
        }
        override suspend fun getManifest(manifestUrl: String): Response<AddonManifestDto> = unexpected()
        override suspend fun getCatalog(catalogUrl: String): Response<CatalogResponseDto> = unexpected()
        override suspend fun getSubtitles(subtitleUrl: String): Response<SubtitleResponseDto> = unexpected()
    }
    private val nativeApi = object : RealDebridApi {
        override suspend fun unrestrictLink(authorization: String, link: String): Response<RealDebridUnrestrictLinkDto> {
            check(authorization == "Bearer $FIXTURE_CREDENTIAL")
            val matched = inputs[link] ?: unexpected()
            val index = URI(link).path.substringAfterLast('/').removeSuffix(".mp4").toInt()
            nativeCalls.incrementAndGet()
            delay(NATIVE_DELAY_MS)
            val output = "https://discovery-output.invalid/${matched.videoId.replace(':', '-')}/$index.mp4"
            issuedUrls += output
            return Response.success(RealDebridUnrestrictLinkDto(filename = matched.filename,
                filesize = media.size.toLong(), download = output))
        }
        override suspend fun getUser(authorization: String): Response<ResponseBody> = unexpected()
        override suspend fun listTorrents(authorization: String, page: Int, limit: Int): Response<List<RealDebridTorrentInfoDto>> = unexpected()
        override suspend fun addMagnet(authorization: String, magnet: String): Response<RealDebridAddTorrentDto> = unexpected()
        override suspend fun getTorrentInfo(authorization: String, id: String): Response<RealDebridTorrentInfoDto> = unexpected()
        override suspend fun selectFiles(authorization: String, id: String, files: String): Response<ResponseBody> = unexpected()
        override suspend fun deleteTorrent(authorization: String, id: String): Response<ResponseBody> = unexpected()
    }

    private val torboxApi: TorboxApi = forbiddenApi()
    private val premiumizeApi: PremiumizeApi = forbiddenApi()
    private val localService = LocalDebridService(torboxApi, premiumizeApi)
    private val tmdb = TmdbService(forbiddenApi<TmdbApi>(), "")
    private val servers = ServerRepository(object : ServerPersistence {
        override fun read(profileId: Int): String? = null
        override fun write(profileId: Int, value: String?): Unit = unexpected()
        override fun clear(): Unit = unexpected()
    }, emptyList(), scope)
    private val metaRepository = object : MetaRepository {
        override fun getCachedMeta(type: String, id: String): Meta? = null
        override fun clearCache() = Unit
        override fun getMeta(addonBaseUrl: String, type: String, id: String): Flow<NetworkResult<Meta>> = unexpected()
        override fun getMetaFromAllAddons(type: String, id: String, sourceAddonBaseUrl: String?): Flow<NetworkResult<Meta>> = unexpected()
        override fun getMetaFromPrimaryAddon(type: String, id: String): Flow<NetworkResult<Meta>> = unexpected()
    }
    val presentation = DebridStreamPresentation(settings, StreamBadgeSettingsDataStore(factory, profiles),
        DebridStreamFormatter(DebridStreamTemplateEngine()), { grants.permits(it) })
    val repository = StreamRepositoryImpl(isolatedContext, addonApi, addonRepository, PluginManager(), profiles,
        settings, tmdb, presentation, LocalDebridAvailabilityService(settings, localService, System::currentTimeMillis),
        ServerStreams(servers, ServerMatcher(servers, tmdb, metaRepository)))
    val resolver = DirectDebridResolver(settings,
        TorboxDirectDebridResolver(settings, torboxApi, TorboxFileSelector()),
        RealDebridDirectDebridResolver(settings, nativeApi, RealDebridFileSelector()),
        AllDebridDirectDebridResolver(settings, AllDebridService(forbiddenApi<AllDebridApi>())),
        PremiumizeDirectDebridResolver(settings, premiumizeApi, PremiumizeDirectDownloadFileSelector()),
        localService, scope, grants = grants)

    suspend fun initialize() = withTimeout(10_000L) {
        // Real guest startup has loaded server configuration before a source action.
        // Keep its revision stable across the first completed-search warm observation.
        servers.ensureLoaded()
        profiles.activeProfileReady.first { it }
        check(profiles.activeProfileId.value == 1) { "Benchmark requires the read-only primary profile context." }
        // Configure only the owned storage. The ordinary account setter also invalidates the
        // process-global live grant registry, which this fixture deliberately never touches.
        factory.get(1, "debrid_settings").edit {
            it[stringPreferencesKey("real_debrid_api_key")] =
                fixtureCipher.encrypt(FIXTURE_CREDENTIAL, 1, DebridProviders.REAL_DEBRID_ID)
        }
        settings.settings.first { it.realDebridApiKey == FIXTURE_CREDENTIAL }
    }

    fun plan(request: Request, outcome: Outcome) {
        check(plans.putIfAbsent(request.videoId, request to outcome) == null)
        (0..3).forEach { inputs[inputUrl(request, it)] = request }
    }
    fun forget(request: Request) {
        plans.remove(request.videoId)
        (0..3).forEach { index ->
            inputs.remove(inputUrl(request, index))
            attempts.remove("${request.videoId}:$index")
            issuedUrls.remove("https://discovery-output.invalid/${request.videoId.replace(':', '-')}/$index.mp4")
        }
    }
    fun counts() = Counts(streamCalls.map { it.get() }, metaCalls.map { it.get() }, errorResponses.get(),
        emptyResponses.get(), returnedStreams.get(), nativeCalls.get(), opens.get(), bytesRead.get())
    suspend fun selectable(groups: List<AddonStreams>, request: Request, recoveredOnly: Boolean = false): Stream? {
        val ordered = StreamAutoPlaySelector.orderAddonStreams(groups, addons.map { it.displayName })
        val ranked = presentation.rankAll(ordered.flatMap { it.streams }, settings.settings.first(),
            episodeRequest = EpisodeSourcePolicy.isEpisodeRequest(request.type, request.episode))
        return StreamAutoPlaySelector.selectAutoPlayStream(
            if (recoveredOnly) ranked.filter { it.addonName == recoveredProviderName } else ranked,
            StreamAutoPlayMode.FIRST_STREAM, "", StreamAutoPlaySource.ALL_SOURCES,
            installedNames, emptySet(), emptySet())
    }

    fun byteTransport(url: String): DataSource.Factory {
        check(url in issuedUrls && SyclopPlaybackPolicy.isHttps(url) && grants.permits(url))
        return DataSource.Factory {
            object : DataSource {
                private val source = ByteArrayDataSource(media)
                override fun addTransferListener(listener: TransferListener) = source.addTransferListener(listener)
                override fun open(dataSpec: DataSpec): Long {
                    check(dataSpec.uri.toString() == url && grants.permits(url))
                    opens.incrementAndGet()
                    return source.open(dataSpec)
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    source.read(buffer, offset, length).also { if (it > 0) bytesRead.addAndGet(it.toLong()) }
                override fun getUri() = source.uri
                override fun getResponseHeaders() = source.responseHeaders
                override fun close() = source.close()
            }
        }
    }

    private fun inputUrl(request: Request, index: Int) =
        "https://discovery-input.invalid/${request.videoId.replace(':', '-')}/$index.mp4"
    private fun unexpected(): Nothing {
        unexpectedCalls.incrementAndGet()
        throw AssertionError("Unexpected fixture call; no live delegation exists.")
    }
    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T> forbiddenApi(): T = Proxy.newProxyInstance(T::class.java.classLoader,
        arrayOf(T::class.java)) { proxy, method, args ->
        when (method.name) {
            "toString" -> "discovery-fixture-forbidden-api"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.firstOrNull()
            else -> unexpected()
        }
    } as T
    override fun close() { scope.cancel(); isolatedContext.removeFixtureState() }

    companion object {
        val PROVIDER_DELAYS_MS = listOf(60L, 180L, 120L, 240L)
        const val NATIVE_DELAY_MS = 30L
        const val COOLDOWN_SECONDS = 60L
        private const val FIXTURE_CREDENTIAL = "source-discovery-fixture-not-a-real-account"

        fun requireOwnedGuest(context: Context) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            fun property(name: String) = ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand("getprop $name")
            ).bufferedReader().use { it.readText().take(64).trim() }
            val qemu = Build.HARDWARE in setOf("ranchu", "goldfish") &&
                (property("ro.kernel.qemu") == "1" || property("ro.boot.qemu") == "1")
            require(BuildConfig.DEBUG && BuildConfig.LOCAL_ONLY_BUILD && qemu &&
                context.getSystemService(UiModeManager::class.java).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) {
                "Discovery benchmark requires a debug local-only QEMU Android TV guest."
            }
            val accountKey = Regex("(?i).*(token|api_key|oauth_state|credentials|password|session).*")
            File(context.filesDir, "datastore").listFiles()?.filter { it.name.endsWith(".preferences_pb") }?.forEach { file ->
                require(BackupRestoreBootstrap.readPreferences(file).asMap().none { (key, value) ->
                    accountKey.matches(key.name) && value.toString().isNotBlank()
                }) { "Account-bearing guest preferences found; discovery benchmark refused." }
            }
            File(context.applicationInfo.dataDir, "shared_prefs").listFiles()?.filter { it.extension == "xml" }?.forEach { file ->
                file.inputStream().use { input ->
                    val parser = Xml.newPullParser().apply { setInput(input, "UTF-8") }
                    while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                        if (parser.eventType == XmlPullParser.START_TAG) {
                            val name = parser.getAttributeValue(null, "name").orEmpty()
                            require(!name.startsWith("account.p") && !name.matches(Regex("profile\\.[1-6]")) && !accountKey.matches(name)) {
                                "Persisted guest account record found; discovery benchmark refused."
                            }
                        }
                        parser.next()
                    }
                }
            }
        }
    }
}
