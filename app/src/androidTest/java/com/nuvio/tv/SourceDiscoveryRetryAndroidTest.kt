package com.nuvio.tv

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.Stream
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Candidate-only repository qualification. No media, player, service auth or live transport. */
@RunWith(AndroidJUnit4::class)
class SourceDiscoveryRetryAndroidTest {
    @Test fun thrownTimeoutRetriesOneProviderAndRetainsResults() = withFixture("timeout") { fixture, report ->
        val request = request("tt9997771001")
        fixture.plan(request, SourceDiscoveryFixture.Outcome.TIMEOUT_RECOVERY)
        val actions = JSONArray().also { report.put("actions", it) }
        report.put("stage", "initial-timeout")
        val before = fixture.counts()
        val initial = collect(fixture, request, discovery(fixture, request))
        val initialDelta = fixture.counts() - before
        check(initialDelta.streams == listOf(1, 1, 1, 1) && initialDelta.errors == 1 && initialDelta.empty == 1)
        val firstDiagnostics = diagnostics(initial)
        check(firstDiagnostics.complete && firstDiagnostics.providerOutcomes.size == 4)
        check(firstDiagnostics.providerOutcomes.count { it.status == SourceProviderStatus.SUCCEEDED } == 2 &&
            firstDiagnostics.providerOutcomes.count { it.status == SourceProviderStatus.EMPTY } == 1 &&
            firstDiagnostics.providerOutcomes.count { it.status == SourceProviderStatus.TEMPORARY_FAILURE } == 1)
        check(firstDiagnostics.counts[SourceSearchReason.TIMEOUT] == 1 && firstDiagnostics.retryableProviderCount() == 1)
        val originals = identities(initial)
        check(originals.size == 2 && fixture.selectable(initial, request) != null)
        actions.put(action("initial-timeout", initialDelta, initial, originals.size))

        report.put("stage", "selective-timeout-retry")
        val retryBefore = fixture.counts()
        val recovered = collect(fixture, request, retry(fixture, request), originals)
        val retryDelta = fixture.counts() - retryBefore
        check(retryDelta.streams == listOf(0, 0, 0, 1) && retryDelta.errors == 0 && retryDelta.empty == 0)
        check(identities(recovered).size == 3 && identities(recovered).containsAll(originals))
        val finalDiagnostics = diagnostics(recovered)
        check(finalDiagnostics.complete && finalDiagnostics.retryableProviderCount() == 0)
        check(finalDiagnostics.providerOutcomes.count { it.status == SourceProviderStatus.SUCCEEDED } == 3 &&
            finalDiagnostics.providerOutcomes.count { it.status == SourceProviderStatus.EMPTY } == 1)
        check(firstDiagnostics.providerOutcomes.map { it.providerId }.toSet() ==
            finalDiagnostics.providerOutcomes.map { it.providerId }.toSet())
        actions.put(action("selective-timeout-retry", retryDelta, recovered, originals.size))
        report.put("originalsRetainedThroughoutRetry", true).put("successfulEmptyProviderNotRetried", true)
        noPlaybackOrAuthRequests(fixture)
    }

    @Test fun rateLimitedOriginStaysQuietAcrossRetryAndRefresh() = withFixture("cooldown") { fixture, report ->
        val request = request("tt9997771002")
        fixture.plan(request, SourceDiscoveryFixture.Outcome.RATE_LIMITED)
        val actions = JSONArray().also { report.put("actions", it) }
        report.put("stage", "initial-rate-limit")
        val before = fixture.counts()
        var current = collect(fixture, request, discovery(fixture, request))
        val initialDelta = fixture.counts() - before
        check(initialDelta.streams == listOf(1, 1, 1, 1) && initialDelta.errors == 1)
        val originals = identities(current)
        check(originals.size == 2)
        val rateLimit = diagnostics(current).providerOutcomes.single { it.status == SourceProviderStatus.RATE_LIMITED }
        val deadline = requireNotNull(rateLimit.retryAfterEpochMs)
        check(deadline > System.currentTimeMillis() && diagnostics(current).retryableProviderCount() == 0)
        actions.put(action("initial-rate-limit", initialDelta, current, originals.size))

        repeat(2) { index ->
            report.put("stage", "cooling-selective-retry")
            val retryBefore = fixture.counts()
            current = collect(fixture, request, retry(fixture, request), originals)
            val delta = fixture.counts() - retryBefore
            check(delta.streams == listOf(0, 0, 0, 0) && identities(current) == originals)
            check(diagnostics(current).providerOutcomes.single { it.status == SourceProviderStatus.RATE_LIMITED }.retryAfterEpochMs == deadline)
            actions.put(action("cooling-selective-retry-${index + 1}", delta, current, originals.size))
        }
        repeat(2) { index ->
            report.put("stage", "cooling-forced-refresh")
            val refreshBefore = fixture.counts()
            // A deliberate refresh has a new loading phase. The original immutable
            // payload remains selectable while the replacement search completes.
            current = collect(fixture, request, discovery(fixture, request), usableSnapshot = current)
            val refreshDelta = fixture.counts() - refreshBefore
            check(refreshDelta.streams == listOf(1, 1, 1, 0) && refreshDelta.errors == 0 && identities(current) == originals)
            check(diagnostics(current).providerOutcomes.single { it.status == SourceProviderStatus.RATE_LIMITED }.retryAfterEpochMs == deadline)
            actions.put(action("cooling-forced-refresh-${index + 1}", refreshDelta, current, originals.size))
            val retryBefore = fixture.counts()
            current = collect(fixture, request, retry(fixture, request), originals)
            val retryDelta = fixture.counts() - retryBefore
            check(retryDelta.streams == listOf(0, 0, 0, 0))
            actions.put(action("cooling-retry-after-refresh-${index + 1}", retryDelta, current, originals.size))
        }
        check(System.currentTimeMillis() < deadline && fixture.counts().streams[3] == 1)
        report.put("coolingOriginCallsAfter429", 0).put("forcedRefreshes", 2).put("selectiveRetries", 4)
            .put("originalsRetainedThroughoutSelectiveRetries", true).put("otherProvidersStillSelectable", true)
            .put("retryAfterSeconds", SourceDiscoveryFixture.COOLDOWN_SECONDS)
        noPlaybackOrAuthRequests(fixture)
    }

    private fun withFixture(label: String, block: suspend (SourceDiscoveryFixture, JSONObject) -> Unit) {
        assumeTrue("Explicit source_discovery_recovery_fixture=1 is required.",
            InstrumentationRegistry.getArguments().getString("source_discovery_recovery_fixture") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        SourceDiscoveryFixture.requireOwnedGuest(context)
        val destination = File(requireNotNull(context.getExternalFilesDir(null)), "source-discovery-recovery-fixture/$label.json")
        val report = JSONObject().put("schema", 1).put("fixture", label).put("passed", false)
            .put("scope", "real-stream-repository-owned-api-no-player").put("stage", "initializing")
        val began = SystemClock.elapsedRealtime()
        try {
            SourceDiscoveryFixture(context, byteArrayOf(0)).use { fixture ->
                runBlocking { withTimeout(20_000L) { fixture.initialize(); block(fixture, report) } }
            }
            SourceDiscoveryFixture.requireOwnedGuest(context)
            report.put("guestAccountsUnchanged", true).put("passed", true).put("stage", "verified")
        } finally {
            report.put("elapsedMs", SystemClock.elapsedRealtime() - began)
            check(destination.parentFile!!.isDirectory || destination.parentFile!!.mkdirs())
            destination.writeText(report.toString(2) + "\n")
        }
    }

    private suspend fun collect(fixture: SourceDiscoveryFixture, request: SourceDiscoveryFixture.Request,
        flow: Flow<NetworkResult<List<AddonStreams>>>, retained: Set<Pair<String, String?>> = emptySet(),
        usableSnapshot: List<AddonStreams> = emptyList()): List<AddonStreams> = withTimeout(5_000L) {
        var latest: List<AddonStreams>? = null
        var snapshots = 0
        flow.collect { result ->
            noPlaybackOrAuthRequests(fixture)
            if (usableSnapshot.isNotEmpty()) check(fixture.selectable(usableSnapshot, request) != null)
            when (result) {
                is NetworkResult.Success -> {
                    val ids = identities(result.data)
                    check(ids.size == result.data.sumOf { it.streams.size })
                    check(ids.containsAll(retained)) { "Selective retry lost an owned usable source." }
                    check(diagnostics(result.data).providerOutcomes.none { it.status == SourceProviderStatus.ACCOUNT_ERROR })
                    if (retained.isNotEmpty()) check(fixture.selectable(result.data, request) != null)
                    latest = result.data
                    snapshots++
                }
                NetworkResult.Loading -> check(retained.isEmpty()) { "Selective retry cleared its owned payload." }
                is NetworkResult.Error -> error("Unexpected owned recovery search error.")
            }
        }
        check(snapshots > 0)
        requireNotNull(latest).also { check(diagnostics(it).complete) }
    }

    private fun discovery(fixture: SourceDiscoveryFixture, item: SourceDiscoveryFixture.Request) =
        fixture.repository.getStreamsFromAllAddons(item.type, item.videoId, item.season, item.episode, true)
    private fun retry(fixture: SourceDiscoveryFixture, item: SourceDiscoveryFixture.Request) =
        fixture.repository.retryFailedProviders(item.type, item.videoId, item.season, item.episode)
    private fun request(id: String) = SourceDiscoveryFixture.Request("movie", "movie", id, null, null, "Fixture.Movie.1080p.mp4")
    private fun identities(groups: List<AddonStreams>) = groups.flatMap { it.streams }.mapTo(linkedSetOf(), ::identity)
    private fun identity(stream: Stream) = stream.addonName to stream.getStreamUrl()
    private fun diagnostics(groups: List<AddonStreams>) = SourceSearchDiagnostics.combine(groups.mapNotNull { it.searchDiagnostics })
    private fun noPlaybackOrAuthRequests(fixture: SourceDiscoveryFixture) {
        val counts = fixture.counts()
        check(counts.native == 0 && counts.opens == 0 && counts.bytes == 0L && counts.meta == listOf(0, 0, 0, 0) &&
            fixture.unexpectedCalls.get() == 0) { "Owned recovery crossed its discovery-only boundary." }
    }
    private fun action(label: String, counts: SourceDiscoveryFixture.Counts, groups: List<AddonStreams>, retained: Int) =
        JSONObject().put("action", label).put("streamCalls", JSONArray(counts.streams)).put("metaCalls", JSONArray(counts.meta))
            .put("errorResponses", counts.errors).put("emptyResponses", counts.empty).put("sourceCount", identities(groups).size)
            .put("retainedOriginals", retained).put("nativeCalls", counts.native).put("byteTransportOpens", counts.opens)
}
