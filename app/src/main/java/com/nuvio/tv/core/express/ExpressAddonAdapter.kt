package com.nuvio.tv.core.express

import android.util.Log

import com.google.gson.JsonObject
import com.google.gson.JsonArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.debrid.EpisodeSourcePolicy
import com.nuvio.tv.core.debrid.matchesBroadcastLabel
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceSearchReason
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import java.util.ArrayDeque
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jsoup.Jsoup

data class ExpressSearchReport(
    val providers: Int, val completed: Int, val failed: Int, val unsupported: Int,
    val missingMetadata: Int, val sourceCount: Int, val timedOut: Boolean,
    val reasons: Map<SourceSearchReason, Int> = emptyMap(),
    val complete: Boolean = true
) {
    fun diagnostics() = SourceSearchDiagnostics(providers, completed, failed, sourceCount, complete, reasons)
    fun summary(): String = "Express sources: " + diagnostics().summary() +
        if (timedOut) "; search time limit reached" else ""
}

data class ExpressSearchUpdate(
    val streams: List<Stream>,
    val report: ExpressSearchReport,
    val error: String? = null
)

private class ExpressBudgetExceeded : ExpressException("Provider request limit reached.")
private class ExpressParserFailure : ExpressException("Provider response did not match its declarative parser.")

/** User-selected immutable declarative configuration, with an atomic last-valid disk snapshot. */
@Singleton
class ExpressAddonAdapter internal constructor(
    private val http: ExpressHttpClient,
    private val metadata: ExpressMetadataSource,
    private val clock: () -> Long,
    private val snapshots: ExpressConfigurationStore? = null,
    private val searchTimeoutMs: Long = SEARCH_TIMEOUT_MS
) {
    @Inject constructor(http: ExpressHttpClient, metadata: ExpressMetadataResolver, snapshots: AndroidExpressConfigurationStore) : this(http, metadata, System::currentTimeMillis, snapshots)

    private data class Package(val name: String, val version: String, val providers: List<Pair<String, JsonObject>>)
    private data class Configuration(val addon: Addon, val packages: List<Package>, val loadedAt: Long)
    private val configurations = ConcurrentHashMap<String, Configuration>()
    private val configurationMutex = Mutex()
    private val reports = ConcurrentHashMap<String, ExpressSearchReport>()

    fun isExpress(addon: Addon): Boolean = addon.id.startsWith(ID_PREFIX)
    fun lastReport(addon: Addon): ExpressSearchReport? = reports[addon.id]

    suspend fun discover(enteredUrl: String, forceRefresh: Boolean = false): NetworkResult<Addon> = try {
        NetworkResult.Success(configuration(enteredUrl, forceRefresh).addon)
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        NetworkResult.Error((error as? ExpressException)?.message ?: "Express provider configuration is unavailable.")
    }

    suspend fun search(addon: Addon, request: ExpressMediaRequest): NetworkResult<List<Stream>> {
        val result = searchProgressively(addon, request).last()
        return result.error?.let { NetworkResult.Error(it) } ?: NetworkResult.Success(result.streams)
    }

    /**
     * Request-local immutable snapshots. The caller owns cancellation; no singleton mutable report
     * is used to associate a result with a title, profile or source configuration.
     */
    fun searchProgressively(addon: Addon, request: ExpressMediaRequest): Flow<ExpressSearchUpdate> = channelFlow {
        var stage = "configuration"
        val counts = ConcurrentHashMap<SourceSearchReason, AtomicInteger>()
        fun count(reason: SourceSearchReason, amount: Int = 1) {
            if (amount > 0) counts.getOrPut(reason) { AtomicInteger() }.addAndGet(amount)
        }
        var providerCount = 0
        try {
            // A configuration replacement cannot mutate this in-flight search snapshot.
            val config = configuration(addon.baseUrl)
            providerCount = config.packages.sumOf { it.providers.size }
            stage = "metadata"
            val media = metadata.resolve(request)
            val episodeRequest = EpisodeSourcePolicy.isEpisodeRequest(media.type, media.catalogEpisode)
            if ((request.videoId.startsWith("mal:") || request.videoId.startsWith("kitsu:")) && media.nativeAnimeIdentity == null)
                throw ExpressException("A confirmed anime title identity is unavailable.")
            val kitsuProofKey = media.nativeAnimeEpisode?.takeIf {
                request.videoId.startsWith("kitsu:") && !it.catalogOnly
            }?.cacheKey
            stage = "provider search"
            val all = config.packages.flatMap { it.providers }
            providerCount = all.size
            val unsupported = AtomicInteger()
            val missing = AtomicInteger()
            val completed = AtomicInteger()
            val failed = AtomicInteger()
            val streams = LinkedHashMap<String, Stream>()
            val resultMutex = Mutex()
            fun report(complete: Boolean = false, timedOut: Boolean = false) = ExpressSearchReport(
                all.size, completed.get(), failed.get(), unsupported.get(), missing.get(), streams.size,
                timedOut, SourceSearchReason.entries.mapNotNull { reason ->
                    counts[reason]?.get()?.takeIf { it > 0 }?.let { reason to it }
                }.toMap(), complete)
            suspend fun publish() = resultMutex.withLock {
                send(ExpressSearchUpdate(streams.values.toList(), report()))
            }
            suspend fun admit(row: ExpressRow, providerName: String): Boolean {
                val stream = row.toStream(providerName)
                if (stream == null) { count(SourceSearchReason.INVALID_HASH); return false }
                val broadcast = media.turkishBroadcastEpisode?.takeIf { proof ->
                    listOfNotNull(row.filename, row.title).any(proof::matchesBroadcastLabel)
                }
                return resultMutex.withLock {
                    val key = listOf(stream.infoHash, stream.fileIdx, stream.behaviorHints?.filename, broadcast?.cacheKey)
                        .joinToString("|")
                    if (streams.containsKey(key)) { count(SourceSearchReason.DUPLICATE); false }
                    else if (streams.size < MAX_RESULTS) {
                        streams[key] = stream.copy(nativeKitsuProofCacheKey = kitsuProofKey,
                            nativeTurkishBroadcastEpisode = broadcast)
                        true
                    } else false
                }
            }
            data class Task(val url: String, val row: ExpressRow? = null)
            fun HttpUrl.origin() = "$scheme://$host:$port"
            class Provider(val id: String, val definition: JsonObject, urls: List<String>) {
                val origin = http.validatedUrl(urls.first()).origin()
                val queries = ArrayDeque(urls.map { Task(it) })
                val subpages = ArrayDeque<Task>()
                var requests = 0
                var succeeded = false
                var finalized = false
                fun next(): Task? = subpages.peekFirst() ?: queries.peekFirst()
                fun removeNext(): Task = if (subpages.isNotEmpty()) subpages.removeFirst() else queries.removeFirst()
            }
            val providers = all.mapNotNull { (id, definition) ->
                try {
                    if (!ExpressParser.supported(definition)) {
                        unsupported.incrementAndGet(); count(SourceSearchReason.UNSUPPORTED); null
                    } else {
                        val urls = providerQueries(definition, media)
                        if (urls.isEmpty()) {
                            missing.incrementAndGet(); count(SourceSearchReason.MISSING_COORDINATES); null
                        } else Provider(id, definition, urls)
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    failed.incrementAndGet(); count(SourceSearchReason.REQUEST_FAILED); null
                }
            }
            var requests = 0
            val hostRequests = mutableMapOf<String, Int>()
            val budgetLock = Any()
            val budgetVersion = MutableStateFlow(0)
            fun finish(provider: Provider) = synchronized(budgetLock) {
                if (!provider.finalized && provider.next() == null) {
                    provider.finalized = true
                    if (provider.succeeded) completed.incrementAndGet() else failed.incrementAndGet()
                    budgetVersion.value++
                }
            }
            suspend fun reserve(provider: Provider, url: HttpUrl): Boolean {
                val origin = url.origin()
                while (true) {
                    val observed = budgetVersion.value
                    synchronized(budgetLock) {
                        val hostUsed = hostRequests.getOrDefault(origin, 0)
                        if (requests >= MAX_REQUESTS || provider.requests >= MAX_REQUESTS_PER_PROVIDER ||
                            hostUsed >= MAX_REQUESTS_PER_HOST) return false
                        // Leave enough budget for active peers to reach the turns this provider already received.
                        val peers = providers.filter { !it.finalized && it.requests < provider.requests }
                        val earlierTurns = peers.sumOf { provider.requests - it.requests }
                        val earlierOriginTurns = peers.filter { it.origin == origin }.sumOf { provider.requests - it.requests }
                        if (MAX_REQUESTS - requests > earlierTurns && MAX_REQUESTS_PER_HOST - hostUsed > earlierOriginTurns) {
                            requests++
                            provider.requests++
                            hostRequests[origin] = hostUsed + 1
                            budgetVersion.value++
                            return true
                        }
                    }
                    budgetVersion.first { it != observed }
                }
            }
            suspend fun schedule(provider: Provider): Task? {
                val task = provider.next() ?: return null
                if (reserve(provider, http.validatedUrl(task.url))) return provider.removeNext()
                count(SourceSearchReason.REQUEST_BUDGET)
                provider.queries.clear(); provider.subpages.clear(); finish(provider)
                return null
            }
            suspend fun runTurn(provider: Provider, task: Task) {
                try {
                    val document = http.get(task.url, beforeRedirect = { destination ->
                        if (!reserve(provider, destination)) throw ExpressBudgetExceeded()
                    })
                    if (task.row != null) {
                        val magnets = Jsoup.parse(document.text).select("a[href]")
                            .map { it.attr("href") }.filter { it.startsWith("magnet:", true) }
                            .distinctBy { it.substringAfter("urn:btih:", "").substringBefore('&').lowercase() }
                        if (magnets.size == 1) admit(task.row.copy(url = magnets.single()), provider.definition.string("name") ?: provider.id)
                        else count(SourceSearchReason.INVALID_HASH)
                    } else {
                        val rows = try { ExpressParser.parse(provider.definition, document.text) }
                        catch (error: Exception) {
                            if (error is CancellationException) throw error
                            count(SourceSearchReason.PARSER_ERROR)
                            throw ExpressParserFailure()
                        }
                        var admittedRows = 0
                        for (row in rows) {
                            if (!media.acceptsNativeAnimeRow(row) || !media.acceptsMovieReleaseTitles(row) ||
                                !media.acceptsInternationalYearHints(row)) {
                                count(SourceSearchReason.TITLE_MISMATCH); continue
                            }
                            if (episodeRequest && EpisodeSourcePolicy.hasReportedPackText(row.title, row.filename,
                                    turkishBroadcastEpisode = media.turkishBroadcastEpisode)) {
                                count(SourceSearchReason.SEASON_PACK_HIDDEN); continue
                            }
                            if (admittedRows >= MAX_ROWS) break
                            if (row.hash == null && row.url?.startsWith("magnet:", true) != true &&
                                provider.definition.get("source_is_in_sub_page")?.asBoolean == true) {
                                val link = row.url?.let { document.url.toHttpUrl().resolve(it) }
                                val validated = try { link?.let { http.validatedUrl(it.toString()) } }
                                    catch (_: ExpressException) { null }
                                if (validated == null) { count(SourceSearchReason.INVALID_HASH); continue }
                                provider.subpages.addLast(Task(validated.toString(), row))
                                admittedRows++
                            } else if (admit(row, provider.definition.string("name") ?: provider.id) ||
                                resultMutex.withLock { streams.size >= MAX_RESULTS }) {
                                // Keep the row cap once full so later detail links cannot add requests.
                                admittedRows++
                            }
                        }
                    }
                    provider.succeeded = true
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    when {
                        error is ExpressBudgetExceeded -> {
                            count(SourceSearchReason.REQUEST_BUDGET)
                            provider.queries.clear(); provider.subpages.clear()
                        }
                        error is ExpressParserFailure -> Unit // Already counted at the parser boundary.
                        error is ExpressHttpException && error.failure == ExpressHttpFailure.RATE_LIMITED -> {
                            count(SourceSearchReason.RATE_LIMITED)
                            // The host cooldown persists in HTTP; don't repeatedly spend
                            // this search's budget on aliases known to be blocked.
                            provider.queries.clear(); provider.subpages.clear()
                        }
                        error is ExpressHttpException && error.failure == ExpressHttpFailure.TIMEOUT -> count(SourceSearchReason.TIMEOUT)
                        else -> count(SourceSearchReason.REQUEST_FAILED)
                    }
                }
                finish(provider)
                publish()
            }
            val finished = withTimeoutOrNull(searchTimeoutMs) {
                // Reserve every eligible provider's first turn before allowing any aliases or details.
                val pendingByOrigin = providers.groupBy { it.origin }.values.map { ArrayDeque(it) }
                val firstRound = buildList {
                    while (pendingByOrigin.any { it.isNotEmpty() }) pendingByOrigin.forEach { queue ->
                        if (queue.isNotEmpty()) {
                            val provider = queue.removeFirst()
                            schedule(provider)?.let { add(provider to it) }
                        }
                    }
                }
                val firstTurnsStarted = CompletableDeferred<Unit>()
                val workers = firstRound.map { (provider, firstTurn) ->
                    async(start = CoroutineStart.UNDISPATCHED) {
                        runTurn(provider, firstTurn)
                        firstTurnsStarted.await()
                        while (true) {
                            val task = schedule(provider) ?: break
                            runTurn(provider, task)
                        }
                    }
                }
                firstTurnsStarted.complete(Unit)
                workers.awaitAll()
                true
            } ?: false
            if (!finished) count(SourceSearchReason.TIMEOUT, providers.count { !it.finalized }.coerceAtLeast(1))
            resultMutex.withLock {
                val finalReport = report(complete = true, timedOut = !finished)
                reports[addon.id] = finalReport // Compatibility diagnostics only, never consumed by the repository.
                val error = if (streams.isEmpty() && finalReport.diagnostics().hasProviderSearchIssue) {
                    finalReport.summary()
                } else null
                send(ExpressSearchUpdate(streams.values.toList(), finalReport, error))
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            val reason = when {
                stage == "metadata" && error is ExpressAnimeMappingUnavailable -> SourceSearchReason.MISSING_MAPPING
                stage == "metadata" && request.videoId.startsWith("mal:") -> SourceSearchReason.ANIME_METADATA_FAILED
                else -> SourceSearchReason.REQUEST_FAILED
            }
            count(reason)
            Log.w("SyclopExpress", "Source search failed stage=$stage class=${error.javaClass.simpleName}")
            val report = ExpressSearchReport(providerCount, 0, 0, 0, 0, 0, false,
                counts.mapValues { it.value.get() }, complete = true)
            reports[addon.id] = report
            val message = if (reason == SourceSearchReason.ANIME_METADATA_FAILED) {
                "MyAnimeList details could not be verified."
            } else (error as? ExpressException)?.message ?: "Express source search failed."
            send(ExpressSearchUpdate(emptyList(), report, message))
        }
    }

    private suspend fun configuration(enteredUrl: String, forceRefresh: Boolean = false): Configuration =
        withContext(Dispatchers.IO) { loadConfiguration(enteredUrl, forceRefresh) }

    private suspend fun loadConfiguration(enteredUrl: String, forceRefresh: Boolean): Configuration {
        val parsed = http.validatedUrl(enteredUrl)
        val normalized = parsed.newBuilder().encodedPath(parsed.encodedPath.trimEnd('/').ifEmpty { "/" }).build()
        val url = if (normalized.encodedQuery == null) normalized.toString().trimEnd('/') else normalized.toString()
        if (!forceRefresh) configurations[url]?.let { return it }
        return configurationMutex.withLock {
            if (!forceRefresh) {
                configurations[url]?.let { return@withLock it }
                val saved = snapshots?.read(url)
                if (saved != null) runCatching { buildConfiguration(url, restorePackages(saved)) }.getOrNull()?.let { config ->
                    configurations[url] = config
                    return@withLock config
                }
            }
            val packages = discoverPackages(url)
            val config = buildConfiguration(url, packages)
            // Validation/persistence complete before replacement; a failed refresh keeps last good.
            snapshots?.write(url, snapshot(packages))
            if (configurations.size >= 30) configurations.clear()
            configurations[url] = config
            config
        }
    }

    private fun buildConfiguration(url: String, packages: List<Package>): Configuration {
        if (packages.isEmpty()) throw ExpressException("No supported Express package was found at this URL.")
        val definitions = packages.flatMap { it.providers }
        definitions.forEach { validateProviderConfiguration(it.second) }
        if (definitions.size > MAX_PROVIDERS || definitions.none { ExpressParser.supported(it.second) })
            throw ExpressException("The package has no supported declarative providers or exceeds the definition limit.")
        val types = listOf("movie", "series", "anime")
        val unsupported = definitions.count { !ExpressParser.supported(it.second) }
        val addon = Addon(
            id = ID_PREFIX + fingerprint(url), name = packages.joinToString(" + ") { it.name }.take(120),
            version = packages.joinToString("+") { it.version }.take(120),
            description = "User-selected Express source package. ${definitions.size} definitions; $unsupported unsupported.",
            logo = null, baseUrl = url, catalogs = emptyList(),
            types = listOf(ContentType.MOVIE, ContentType.SERIES, ContentType.UNKNOWN), rawTypes = types,
            resources = listOf(AddonResource("stream", types, null)))
        return Configuration(addon, packages, clock())
    }

    private fun validateProviderConfiguration(provider: JsonObject) {
        val scopes = listOf("movie", "episode", "season", "anime").mapNotNull { name ->
            val scope = provider.get(name) ?: return@mapNotNull null
            if (!scope.isJsonObject) throw ExpressException("Provider media scope is invalid.")
            scope.asJsonObject
        }
        if (scopes.isEmpty()) throw ExpressException("Provider media scope is missing.")
        scopes.forEach { scope ->
            val query = scope.get("query")
            if (query == null || !query.isJsonPrimitive || !query.asJsonPrimitive.isString ||
                query.asString.length !in 1..4_096) throw ExpressException("Provider query configuration is invalid.")
            val raw = scope.get("keywords") ?: throw ExpressException("Provider query configuration is invalid.")
            val keywords = if (raw.isJsonArray) raw.asJsonArray.toList() else listOf(raw)
            if (keywords.size !in 1..30 || keywords.any { !it.isJsonPrimitive || !it.asJsonPrimitive.isString ||
                    it.asString.length !in 1..2_048 }) throw ExpressException("Provider query configuration is invalid.")
        }
        provider.get("source_is_in_sub_page")?.let {
            if (!it.isJsonPrimitive || !it.asJsonPrimitive.isBoolean) throw ExpressException("Provider page configuration is invalid.")
        }
    }

    private fun snapshot(packages: List<Package>): String = JsonObject().apply {
        add("packages", JsonArray().apply { packages.forEach { pkg -> add(JsonObject().apply {
            addProperty("name", pkg.name);addProperty("version", pkg.version)
            add("providers", JsonObject().apply { pkg.providers.forEach { (name, config) -> add(name, config.deepCopy()) } })
        }) } })
    }.toString().also(::validateExpressJsonBounds)

    private fun restorePackages(json: String): List<Package> {
        validateExpressJsonBounds(json)
        val root = parseExpressObject(json)
        val values = root.get("packages")?.takeIf { it.isJsonArray }?.asJsonArray ?: throw ExpressException("Saved provider configuration is invalid.")
        if (values.size() !in 1..5) throw ExpressException("Saved provider package limit exceeded.")
        return values.map { element ->
            val item = element.asJsonObject
            val definitions = item.getAsJsonObject("providers").entrySet().map { it.key to it.value.asJsonObject.deepCopy() }
            if (definitions.size !in 1..MAX_PROVIDERS) throw ExpressException("Saved provider definition limit exceeded.")
            definitions.forEach { http.validatedUrl(it.second.string("base_url") ?: throw ExpressException("Provider base URL is missing.")) }
            Package(item.string("name")?.take(120) ?: "Express sources", item.string("version")?.take(120) ?: "1", definitions)
        }
    }

    private suspend fun discoverPackages(url: String): List<Package> {
        val candidates = expressDiscoveryUrls(url)
        for (candidate in candidates) {
            val document = try { http.get(candidate, CONFIG_MAX_BYTES) } catch (error: Exception) {
                if (error is CancellationException) throw error
                continue
            }
            if (!document.text.trimStart().startsWith('{')) continue
            validateExpressJsonBounds(document.text)
            return resolvePackage(document.url, parseExpressObject(document.text), linkedSetOf(), 0)
        }
        throw ExpressException("No Express manifest was found. Enter the package manifest or vendor URL.")
    }

    private suspend fun resolvePackage(url: String, root: JsonObject, visited: MutableSet<String>, depth: Int): List<Package> {
        if (depth > 4 || !visited.add(url)) throw ExpressException("Express manifest references form a cycle or exceed the limit.")
        if (root.get("packages")?.isJsonArray == true) {
            val listed = root.getAsJsonArray("packages").mapNotNull { element ->
                element.takeIf { it.isJsonObject }?.asJsonObject?.string("manifest")
            }
            val defaults = root.get("defaults")?.takeIf { it.isJsonObject }?.asJsonObject?.get("packages")
                ?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.scalarString() }.orEmpty()
            val selected = defaults.ifEmpty { listed.singleOrNull()?.let(::listOf).orEmpty() }
            if (selected.isEmpty()) throw ExpressException("This vendor has several packages. Enter the manifest URL of the package you want.")
            if (selected.size > 5) throw ExpressException("Vendor package selection exceeds the limit.")
            return selected.distinct().flatMap { reference ->
                val destination = url.toHttpUrl().resolve(reference)?.toString() ?: throw ExpressException("Vendor package URL is invalid.")
                val document = http.get(destination, CONFIG_MAX_BYTES)
                validateExpressJsonBounds(document.text)
                resolvePackage(document.url, parseExpressObject(document.text), visited, depth + 1)
            }
        }
        val type = root.string("type")
        if (type != null) {
            if (type != "express") throw ExpressException("This package requires unsupported downloaded JavaScript. Only declarative Express packages are supported.")
            val reference = root.string("url") ?: root.string("permaUrl") ?: throw ExpressException("Express manifest has no package URL.")
            val destination = url.toHttpUrl().resolve(reference)?.toString() ?: throw ExpressException("Express package URL is invalid.")
            val document = http.get(destination, CONFIG_MAX_BYTES)
            validateExpressJsonBounds(document.text)
            return resolvePackage(document.url, parseExpressObject(document.text), visited, depth + 1)
        }
        val providers = root.entrySet().filter { (key, value) -> !key.startsWith('_') && value.isJsonObject && value.asJsonObject.string("base_url") != null }
            .take(MAX_PROVIDERS + 1).map { it.key to it.value.asJsonObject }
        if (providers.isEmpty()) throw ExpressException("The response contains no Express provider definitions.")
        if (providers.size > MAX_PROVIDERS) throw ExpressException("The package exceeds the provider definition limit.")
        providers.forEach { http.validatedUrl(it.second.string("base_url")!!) }
        val manifest = root.get("_manifest")?.takeIf { it.isJsonObject }?.asJsonObject
        return listOf(Package(manifest?.string("name") ?: "Express sources", manifest?.string("version") ?: "1", providers))
    }

    internal fun providerQueries(provider: JsonObject, media: ExpressMedia): List<String> {
        val scopes = when {
            media.type == "movie" -> listOf("movie")
            media.anime && media.hasMappedEpisodeCoordinates -> listOf("episode", "anime")
            media.anime -> listOf("anime")
            else -> listOf("episode")
        }
        val scopeQueries = scopes.map { scope ->
            val config = provider.get(scope)?.takeIf { it.isJsonObject }?.asJsonObject ?: return@map emptyList<String>()
            val queryValue = config.get("query")
            if (queryValue == null || !queryValue.isJsonPrimitive || !queryValue.asJsonPrimitive.isString) {
                throw ExpressException("Provider query configuration is invalid.")
            }
            val query = queryValue.asString
            val raw = config.get("keywords")
                ?: throw ExpressException("Provider query configuration is invalid.")
            val keywordValues = if (raw.isJsonArray) raw.asJsonArray.toList() else listOf(raw)
            if (keywordValues.any { !it.isJsonPrimitive || !it.asJsonPrimitive.isString }) {
                throw ExpressException("Provider query configuration is invalid.")
            }
            val keywords = keywordValues.take(3).map { it.asString }
            val titles = media.queryTitles()
            fun render(keyword: String, title: String): String? {
                val variables = media.variables(title)
                // A verified catalog ordinal can narrow a text query. Provider URLs still
                // require the exact coordinates they declare.
                val textKeyword = if (scope == "anime" && media.nativeAnimeEpisode?.usesCatalogOrdinalForSearch == true &&
                    "{title}" in keyword && "{query}" in query) keyword.replace("{absoluteNumber}", "{catalogEpisode}")
                else keyword
                val searchVariables = if (media.nativeAnimeEpisode?.needsCatalogYear == true && media.year != null)
                    variables + ("title" to "$title ${media.year}") else variables
                val search = expressTemplate(textKeyword, searchVariables) ?: return null
                val path = expressTemplate(query, variables.mapValues { expressEncode(it.value) } + ("query" to expressEncode(search)))
                    ?: return null
                val base = provider.string("base_url") ?: return null
                // Query fragments are relative to the provider's configured path, not the host root.
                return http.validatedUrl(base.trimEnd('/') + "/" + path.trimStart('/')).toString()
            }
            val standard = keywords.flatMap { keyword -> titles.mapNotNull { render(keyword, it) } }
            if (scope != "episode" || !media.preferOriginalTitle || "{query}" !in query ||
                media.season == null || media.episode == null) return@map standard
            val title = titles.firstOrNull() ?: return@map standard
            val keyword = keywords.firstOrNull { "{title}" in it && "{episodeCode}" in it } ?: return@map standard
            val localizedLabel = media.turkishBroadcastEpisode?.let { "${it.number}. Bölüm" }
                ?: "${media.season}. Sezon ${media.episode}. Bölüm"
            val localized = render(keyword.replace("{episodeCode}", localizedLabel), title) ?: return@map standard
            standard.take(1) + localized + standard.drop(1)
        }
        // Verified S/E runs in the first provider round. Shared origins may exhaust their
        // request cap before a second round, so broad absolute searches must not take
        // that only turn. Alternate remaining strategies within the existing bound.
        return buildList {
            repeat(scopeQueries.maxOfOrNull { it.size } ?: 0) { index ->
                scopeQueries.forEach { queries -> queries.getOrNull(index)?.let(::add) }
            }
        }.distinct().take(if (media.anime) 6 else MAX_REQUESTS_PER_PROVIDER)
    }

    private fun fingerprint(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it.toInt() and 255) }.take(24)

    companion object {
        const val ID_PREFIX = "syclop.express:"
        private const val CONFIG_MAX_BYTES = 2 * 1024 * 1024
        // Periodic ProviderUpdateCoordinator explicitly refreshes validated snapshots every24h.
        private const val MAX_PROVIDERS = 80
        private const val MAX_REQUESTS = 90
        private const val MAX_REQUESTS_PER_PROVIDER = 9
        private const val MAX_REQUESTS_PER_HOST = 30
        private const val MAX_ROWS = 20
        private const val MAX_RESULTS = 300
        private const val SEARCH_TIMEOUT_MS = 30_000L
    }
}
