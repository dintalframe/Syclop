@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.tv

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.core.debrid.DirectDebridPlayableResult
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Manual, bounded repository -> autoplay -> native resolution -> Media3 surface benchmark.
 * Identical sources compile on v0.1.12. Only the optional new retry entry point is reflected.
 * No Activity, screen-navigation, native MAL mapping or live service timing is claimed.
 */
@RunWith(AndroidJUnit4::class)
class SourceDiscoveryBenchmark {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun repositorySelectionResolutionAndFirstFrame() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Explicit source_discovery_benchmark=1 is required.",
            args.getString("source_discovery_benchmark") == "1")
        val revision = requireNotNull(args.getString("source_discovery_revision"))
        val retry = requireNotNull(args.getString("source_discovery_retry"))
        require(revision == "baseline" && retry in setOf("full", "selective") ||
            revision == "candidate" && retry == "selective") {
            "Choose a full or selective baseline, or a selective candidate."
        }
        fun bounded(name: String, default: Int, range: IntRange) =
            (args.getString(name)?.toIntOrNull() ?: default).also { require(it in range) }
        val repeats = bounded("source_discovery_repeats", 20, 1..50)
        val warmups = bounded("source_discovery_warmups", 2, 0..5)
        val timeoutMs = bounded("source_discovery_timeout_ms", 10_000, 1_000..30_000).toLong()
        val controls = when (args.getString("source_discovery_controls")) {
            null, "1" -> true
            "0" -> false
            else -> error("source_discovery_controls must be 0 or 1.")
        }
        val context = instrumentation.targetContext
        SourceDiscoveryFixture.requireOwnedGuest(context)
        val mediaRoot = File(context.cacheDir, "source-discovery-fixture").canonicalFile
        val mediaFile = File(mediaRoot, "fixture.mp4").canonicalFile
        require(mediaRoot.parentFile == context.cacheDir.canonicalFile && mediaFile.parentFile == mediaRoot)
        require(mediaFile.isFile && mediaFile.length() in 1L..(16L * 1024 * 1024)) {
            "Supply the bounded silent owned AVC MP4 in cache/source-discovery-fixture/fixture.mp4."
        }
        val expectedHash = args.getString("source_discovery_media_sha256").orEmpty()
        require(expectedHash.matches(Regex("[a-f0-9]{64}"))) { "Supply the fixture SHA256." }
        val bytes = mediaFile.readBytes()
        val actualHash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        require(actualHash == expectedHash) { "Fixture media hash mismatch." }
        val directory = File(requireNotNull(context.getExternalFilesDir(null)), "source-discovery-benchmark")
        check(directory.isDirectory || directory.mkdirs())
        val destination = File(directory, "results.jsonl")
        val failures = AtomicInteger()
        var samples = 0
        destination.bufferedWriter().use { writer ->
            fun write(row: JSONObject) { writer.write(row.toString()); writer.newLine(); writer.flush() }
            write(JSONObject().put("record", "header").put("schema", 2).put("revision", revision)
                .put("scope", "repository-autoplay-native-resolver-media3-image-surface")
                .put("selection_scope", "first-result-once-recovery-on-arrival-stop-after-launch")
                .put("retry", retry).put("repeats", repeats).put("warmups", warmups)
                .put("controls", controls)
                .put("sample_timeout_ms", timeoutMs).put("media_bytes", bytes.size).put("media_sha256", actualHash)
                .put("provider_delay_ms", JSONArray(SourceDiscoveryFixture.PROVIDER_DELAYS_MS))
                .put("native_delay_ms", SourceDiscoveryFixture.NATIVE_DELAY_MS)
                .put("warm_scope", "completed-search-resolver-reuse-fresh-decoder")
                .put("profile_scope", "read-only-primary-id-fixture-service-storage")
                .put("guest_scope", "debug-local-qemu-android-tv-no-accounts")
                .put("anime_scope", "anime-request-imdb-episode-no-native-mapping"))
            SourceDiscoveryFixture(context, bytes).use { fixture ->
                runBlocking {
                    fixture.initialize()
                    val retryMethod = fixture.repository.javaClass.methods.singleOrNull {
                        it.name == "retryFailedProviders" && it.parameterTypes.size == 4
                    }
                    check((retryMethod != null) == (retry == "selective")) {
                        "Build capability does not match the explicit retry expectation."
                    }
                    var serial = 0
                    fun request(label: String): SourceDiscoveryFixture.Request {
                        serial++
                        val movie = label == "movie"
                        return SourceDiscoveryFixture.Request(label, if (movie) "movie" else if (label == "anime") "anime" else "series",
                            "tt999${serial.toString().padStart(7, '0')}" + if (movie) "" else ":1:1",
                            if (movie) null else 1, if (movie) null else 1,
                            if (movie) "Fixture.Movie.1080p.mp4" else "Fixture.${label}.S01E01.1080p.mp4")
                    }
                    suspend fun record(request: SourceDiscoveryFixture.Request, phase: String, iteration: Int,
                        warmup: Boolean, flow: Flow<NetworkResult<List<AddonStreams>>>,
                        retained: Set<String> = emptySet(), expected: String = "ok") {
                        val row = sample(fixture, request, phase, iteration, warmup, flow, timeoutMs,
                            retained, retry, expected)
                        if (!row.getBoolean("validated")) failures.incrementAndGet()
                        samples++
                        write(row)
                    }
                    for (label in listOf("movie", "episode", "anime")) {
                        repeat(warmups + repeats) { index ->
                            val warmup = index < warmups
                            val iteration = if (warmup) index else index - warmups
                            val item = request(label)
                            fixture.plan(item, SourceDiscoveryFixture.Outcome.RESULTS)
                            record(item, "fresh", iteration, warmup,
                                fixture.repository.getStreamsFromAllAddons(item.type, item.videoId, item.season, item.episode, true))
                            // sample() collects the entire flow before warm reuse starts.
                            record(item, "warm", iteration, warmup,
                                fixture.repository.getStreamsFromAllAddons(item.type, item.videoId, item.season, item.episode, false))
                            fixture.forget(item)

                            val recovery = request(label)
                            fixture.plan(recovery, SourceDiscoveryFixture.Outcome.RECOVERY)
                            var initial = emptyList<AddonStreams>()
                            withTimeout(timeoutMs) {
                                fixture.repository.getStreamsFromAllAddons(recovery.type, recovery.videoId,
                                    recovery.season, recovery.episode, true).collect {
                                    if (it is NetworkResult.Success) initial = it.data
                                }
                            }
                            val retained = initial.flatMap { it.streams }.mapTo(hashSetOf(), ::identity)
                            check(retained.size == 2) { "Recovery setup must hold two successful sources." }
                            @Suppress("UNCHECKED_CAST")
                            val recoveryFlow = if (retry == "selective") {
                                requireNotNull(retryMethod).invoke(fixture.repository, recovery.type, recovery.videoId,
                                    recovery.season, recovery.episode) as Flow<NetworkResult<List<AddonStreams>>>
                            } else fixture.repository.getStreamsFromAllAddons(recovery.type, recovery.videoId,
                                recovery.season, recovery.episode, true)
                            record(recovery, "recovery", iteration, warmup, recoveryFlow, retained)
                            fixture.forget(recovery)
                        }
                    }
                    if (controls) for ((outcome, expected) in listOf(
                        SourceDiscoveryFixture.Outcome.EMPTY to "no_matches",
                        SourceDiscoveryFixture.Outcome.HIDDEN to "hidden_results",
                        SourceDiscoveryFixture.Outcome.ERROR to "provider_error")) {
                        repeat(warmups + repeats) { index ->
                            val item = request("movie")
                            fixture.plan(item, outcome)
                            record(item, "control_$expected", if (index < warmups) index else index - warmups,
                                index < warmups, fixture.repository.getStreamsFromAllAddons(item.type,
                                    item.videoId, item.season, item.episode, true), expected = expected)
                            fixture.forget(item)
                        }
                    }
                    check(fixture.unexpectedCalls.get() == 0) { "A fixture boundary was crossed." }
                }
            }
            write(JSONObject().put("record", "summary").put("samples", samples)
                .put("invalid_samples", failures.get()).put("validated", failures.get() == 0))
        }
        assertTrue("Discovery benchmark exported invalid samples; inspect its numeric report.", failures.get() == 0)
    }

    private class SampleState {
        val firstSelectable = AtomicLong(-1)
        val resolved = AtomicLong(-1)
        val firstFrame = AtomicLong(-1)
        val recovered = AtomicLong(-1)
        var searchComplete = -1L
        var surfaceImages = 0
        var renderedFrames = 0
        var firstSelectorCalls = 0
        var recoverySelectorCalls = 0
        var searchErrorEvents = 0
        var resolution = "not_attempted"
        var playback = "not_attempted"
    }

    private suspend fun sample(fixture: SourceDiscoveryFixture, request: SourceDiscoveryFixture.Request,
        phase: String, iteration: Int, warmup: Boolean, flow: Flow<NetworkResult<List<AddonStreams>>>,
        timeoutMs: Long, retained: Set<String>, retry: String, expected: String): JSONObject {
        val before = fixture.counts()
        val state = SampleState()
        val origin = SystemClock.elapsedRealtimeNanos()
        var groups = emptyList<AddonStreams>()
        var retainedMinimum = retained.size
        var failure: String? = null
        try {
            withTimeout(timeoutMs) {
                coroutineScope {
                    var startup: Deferred<Unit>? = null
                    suspend fun select(recoveryOnly: Boolean = false): Stream? {
                        check(startup == null) { "Selection must stop after playback startup launches." }
                        if (recoveryOnly) {
                            check(state.recovered.get() >= origin) { "Recovery selection requires an arrived provider." }
                            state.recoverySelectorCalls++
                        } else {
                            check(state.firstSelectable.get() < 0) { "First-result selection was already captured." }
                            state.firstSelectorCalls++
                        }
                        return fixture.selectable(groups, request, recoveredOnly = recoveryOnly)
                    }
                    flow.collect { result ->
                        when (result) {
                            NetworkResult.Loading -> if (retained.isNotEmpty()) retainedMinimum = 0
                            is NetworkResult.Error -> {
                                state.searchErrorEvents++
                                if (retained.isNotEmpty()) retainedMinimum = 0
                            }
                            is NetworkResult.Success -> {
                                groups = result.data
                                val streams = groups.flatMap { it.streams }
                                if (retained.isNotEmpty()) retainedMinimum = minOf(retainedMinimum,
                                    streams.mapTo(hashSetOf(), ::identity).intersect(retained).size)
                                val selectable = if (startup == null && state.firstSelectable.get() < 0 && streams.isNotEmpty()) select() else null
                                if (selectable != null) state.firstSelectable.compareAndSet(-1, SystemClock.elapsedRealtimeNanos())
                                val recoveredArrived = phase == "recovery" && startup == null &&
                                    streams.any { it.addonName == fixture.recoveredProviderName }
                                if (recoveredArrived) {
                                    check(state.firstSelectable.get() >= origin)
                                    state.recovered.compareAndSet(-1, SystemClock.elapsedRealtimeNanos())
                                }
                                val selected = when {
                                    startup != null -> null
                                    phase != "recovery" -> selectable
                                    recoveredArrived -> select(recoveryOnly = true)
                                    else -> null
                                }
                                if (startup == null && selected != null) startup = async {
                                    state.resolution = "resolving"
                                    val result = fixture.resolver.resolveToPlayableStream(selected, request.season,
                                        request.episode, allowFallback = false, nativeVideoId = request.videoId,
                                        nativeMediaType = request.type)
                                    if (result !is DirectDebridPlayableResult.Success) throw StageFailure("resolution_failed")
                                    val url = requireNotNull(result.stream.getStreamUrl())
                                    check(fixture.resolver.isPlaybackAuthorized(url, nativeVideoId = request.videoId,
                                        season = request.season, episode = request.episode, nativeMediaType = request.type))
                                    state.resolution = "ok"
                                    state.resolved.set(SystemClock.elapsedRealtimeNanos())
                                    decode(fixture, url, state)
                                }
                            }
                        }
                    }
                    state.searchComplete = SystemClock.elapsedRealtimeNanos()
                    startup?.await()
                }
            }
        } catch (_: TimeoutCancellationException) { failure = "timeout" }
        catch (error: StageFailure) { failure = error.status }
        catch (_: Exception) { failure = "fixture_error" }
        catch (_: AssertionError) { failure = "fixture_assertion" }
        if (failure != null) {
            if (state.resolution == "resolving") state.resolution = "failed"
            if (state.playback == "preparing") state.playback = "failed"
        }
        val counts = fixture.counts() - before
        val streams = groups.flatMap { it.streams }
        val sourceCount = streams.size
        val duplicates = sourceCount - streams.map(::identity).distinct().size
        val searchStatus = if (sourceCount > 0) "sources"
            else if (counts.errors > 0) "provider_error"
            else if (counts.returned > 0) "hidden_results" else "no_matches"
        val status = failure ?: if (state.firstSelectable.get() >= 0) "ok" else searchStatus
        val expectedCalls = when (phase) {
            "warm" -> listOf(0, 0, 0, 0)
            "recovery" -> if (retry == "selective") listOf(0, 0, 0, 1) else listOf(1, 1, 1, 1)
            else -> listOf(1, 1, 1, 1)
        }
        // v0.1.12 tries inline meta after every empty stream success, even when the
        // manifest declares stream only. Candidate correctly skips that endpoint.
        val expectedMetaCalls = when {
            retry == "selective" || phase == "warm" || phase == "control_provider_error" -> listOf(0, 0, 0, 0)
            phase == "control_no_matches" -> listOf(1, 1, 1, 1)
            else -> listOf(0, 0, 1, 0)
        }
        val successfulTiming = state.firstSelectable.get() >= origin && state.resolved.get() >= state.firstSelectable.get() &&
            state.firstFrame.get() >= state.resolved.get() && state.searchComplete >= state.firstSelectable.get() &&
            state.surfaceImages > 0 && state.renderedFrames > 0 && state.searchErrorEvents == 0 &&
            state.firstSelectorCalls == 1 && state.recoverySelectorCalls == (if (phase == "recovery") 1 else 0)
        val validated = status == expected && counts.streams == expectedCalls && counts.meta == expectedMetaCalls && duplicates == 0 &&
            fixture.unexpectedCalls.get() == 0 && (expected != "ok" || successfulTiming && sourceCount == 3 &&
                counts.native == (if (phase == "warm") 0 else 1)) &&
            (phase != "recovery" || state.recovered.get() >= state.firstSelectable.get() &&
                state.recovered.get() <= minOf(state.resolved.get(), state.searchComplete) &&
                (retry != "selective" || retainedMinimum == retained.size))
        fun millis(timestamp: Long) = if (timestamp < origin) -1.0 else (timestamp - origin) / 1_000_000.0
        return JSONObject().put("record", "sample").put("fixture", request.label).put("phase", phase)
            .put("iteration", iteration).put("warmup", warmup).put("status", status).put("validated", validated)
            .put("search_status", searchStatus)
            .put("resolution_status", state.resolution).put("playback_status", state.playback)
            .put("first_selectable_ms", millis(state.firstSelectable.get())).put("resolution_ms", millis(state.resolved.get()))
            .put("first_frame_ms", millis(state.firstFrame.get())).put("first_recovered_ms", millis(state.recovered.get()))
            .put("search_complete_ms", millis(state.searchComplete))
            .put("stream_calls", JSONArray(counts.streams)).put("meta_calls", JSONArray(counts.meta))
            .put("native_calls", counts.native).put("provider_error_responses", counts.errors)
            .put("provider_empty_responses", counts.empty).put("raw_streams_returned", counts.returned)
            .put("source_count", sourceCount).put("duplicates", duplicates).put("retained_initial_count", retained.size)
            .put("retained_min_count", retainedMinimum).put("byte_transport_opens", counts.opens)
            .put("byte_transport_bytes", counts.bytes).put("surface_images", state.surfaceImages)
            .put("rendered_frames", state.renderedFrames).put("first_selector_calls", state.firstSelectorCalls)
            .put("recovery_selector_calls", state.recoverySelectorCalls).put("search_error_events", state.searchErrorEvents)
    }

    private class StageFailure(val status: String) : Exception()

    private suspend fun decode(fixture: SourceDiscoveryFixture, url: String, state: SampleState) {
        state.playback = "preparing"
        val outputThread = HandlerThread("source-discovery-output").apply { start() }
        val reader = ImageReader.newInstance(640, 360, ImageFormat.PRIVATE, 4)
        val frame = CompletableDeferred<Unit>()
        val image = CompletableDeferred<Unit>()
        val images = AtomicInteger()
        reader.setOnImageAvailableListener({ available ->
            try {
                while (true) {
                    val output = available.acquireNextImage() ?: break
                    output.close()
                    images.incrementAndGet()
                    image.complete(Unit)
                }
            } catch (_: Exception) { image.completeExceptionally(StageFailure("surface_failed")) }
        }, Handler(outputThread.looper))
        var player: ExoPlayer? = null
        try {
            onMain {
                ExoPlayer.Builder(instrumentation.targetContext).build().also { created ->
                    player = created
                    created.volume = 0f
                    created.setVideoSurface(reader.surface)
                    created.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() {
                            state.firstFrame.compareAndSet(-1, SystemClock.elapsedRealtimeNanos())
                            frame.complete(Unit)
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            frame.completeExceptionally(StageFailure("decode_failed"))
                        }
                    })
                    created.setMediaSource(ProgressiveMediaSource.Factory(fixture.byteTransport(url))
                        .createMediaSource(MediaItem.fromUri(url)))
                    created.playWhenReady = true
                    created.prepare()
                }
            }
            frame.await()
            image.await()
            while (onMain {
                val counters = requireNotNull(player).videoDecoderCounters
                counters?.ensureUpdated()
                (counters?.renderedOutputBufferCount ?: 0) <= 0
            }) delay(5)
            onMain {
                val target = requireNotNull(player)
                check(target.videoFormat?.sampleMimeType == MimeTypes.VIDEO_H264)
                check(target.audioFormat == null) { "Fixture media must be silent." }
                state.renderedFrames = requireNotNull(target.videoDecoderCounters).renderedOutputBufferCount
            }
            state.surfaceImages = images.get()
            state.playback = "first_frame"
        } finally {
            onMain { player?.release() }
            reader.setOnImageAvailableListener(null, null)
            reader.close()
            outputThread.quitSafely()
            outputThread.join(1_000)
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    companion object {
        private fun identity(stream: Stream) = "${stream.addonName}:${stream.getStreamUrl()}"
    }
}
