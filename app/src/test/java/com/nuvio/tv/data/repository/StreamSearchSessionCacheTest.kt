package com.nuvio.tv.data.repository

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.Stream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamSearchSessionCacheTest {
    @Test fun `failed or unfinished diagnostics are delivered without caching a successful empty search`() = runTest {
        val reports = listOf(
            SourceSearchDiagnostics(providers = 1, failed = 1, complete = true),
            SourceSearchDiagnostics(providers = 1, complete = true,
                counts = mapOf(SourceSearchReason.TIMEOUT to 1)),
            SourceSearchDiagnostics(providers = 2, completed = 1, complete = false)
        )
        for (report in reports) {
            val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
            val diagnosticOnly = listOf(AddonStreams("Fixture", null, emptyList(), report))
            val recovered = listOf(AddonStreams("Fixture", null, listOf(source())))
            var searches = 0
            fun observe() = cache.observe(key, forceRefresh = false) {
                searches++
                flowOf(NetworkResult.Success(if (searches == 1) diagnosticOnly else recovered))
            }

            assertEquals(NetworkResult.Success(diagnosticOnly), observe().toList().last())
            assertEquals(1, searches)
            assertNull(cache.peek(key))
            assertEquals(NetworkResult.Success(recovered), observe().toList().last())
            assertEquals(2, searches)
        }
    }

    @Test fun `clean completed diagnostic no matches are cached`() = runTest {
        val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
        val noMatches = listOf(AddonStreams("Fixture", null, emptyList(),
            SourceSearchDiagnostics(providers = 2, completed = 2, complete = true,
                counts = mapOf(SourceSearchReason.TITLE_MISMATCH to 2))),
            AddonStreams("Admission filtered", null, emptyList()))
        var searches = 0
        fun observe() = cache.observe(key, forceRefresh = false) {
            searches++
            flowOf(NetworkResult.Success(noMatches))
        }

        assertEquals(NetworkResult.Success(noMatches), observe().toList().last())
        assertEquals(noMatches, cache.peek(key))
        assertEquals(NetworkResult.Success(noMatches), observe().toList().last())
        assertEquals(1, searches)
    }

    @Test fun `real candidates remain cached beside a failing provider in any group`() = runTest {
        val failure = SourceSearchDiagnostics(providers = 2, completed = 1, failed = 1,
            sourceCount = 1, complete = true, counts = mapOf(SourceSearchReason.TIMEOUT to 1))
        val partialResults = listOf(
            listOf(AddonStreams("Fixture", null, listOf(source()), failure)),
            listOf(AddonStreams("Fixture", null, listOf(source())),
                AddonStreams("Failed provider", null, emptyList(), failure.copy(sourceCount = 0)))
        )
        for (groups in partialResults) {
            val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
            var searches = 0
            fun observe() = cache.observe(key, forceRefresh = false) {
                searches++
                flowOf(NetworkResult.Success(groups))
            }

            assertEquals(NetworkResult.Success(groups), observe().toList().last())
            assertEquals(groups, cache.peek(key))
            assertEquals(NetworkResult.Success(groups), observe().toList().last())
            assertEquals(1, searches)
        }
    }

    @Test fun `diagnostics only progress cannot replace a terminal error with a successful empty result`() = runTest {
        val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
        val finishSearch = CompletableDeferred<Unit>()
        val progress = listOf(AddonStreams("Fixture", null, emptyList(),
            SourceSearchDiagnostics(providers = 2, completed = 1, complete = false)))
        val terminalError = NetworkResult.Error("Synthetic interrupted search")
        val updates = mutableListOf<NetworkResult<List<AddonStreams>>>()
        val observation = async {
            cache.observe(key, forceRefresh = false) {
                flow {
                    emit(NetworkResult.Success(progress))
                    finishSearch.await()
                    emit(terminalError)
                }
            }.toList(updates)
        }
        runCurrent()
        assertEquals(NetworkResult.Success(progress), updates.last())
        finishSearch.complete(Unit)
        observation.await()

        assertEquals(terminalError, updates.last())
        assertNull(cache.peek(key))
    }

    @Test fun `cancelled producer cannot retain partial candidates as a completed reusable search`() = runTest {
        for (throwsCancellation in listOf(true, false)) {
            val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
            val interruptSearch = CompletableDeferred<Unit>()
            val partial = listOf(AddonStreams("Fixture", null, listOf(source())))
            val updates = mutableListOf<NetworkResult<List<AddonStreams>>>()
            val observation = async {
                cache.observe(key, forceRefresh = false) {
                    flow {
                        emit(NetworkResult.Success(partial))
                        interruptSearch.await()
                        if (throwsCancellation) throw CancellationException("Synthetic interrupted producer")
                        currentCoroutineContext().cancel()
                    }
                }.toList(updates)
            }
            runCurrent()
            assertEquals(NetworkResult.Success(partial), updates.last())
            interruptSearch.complete(Unit)
            observation.await()

            assertNull(cache.peek(key))
            val recovered = listOf(AddonStreams("Recovered", null, listOf(source().copy(name = "Fresh source"))))
            assertEquals(NetworkResult.Success(recovered), cache.observe(key, forceRefresh = false) {
                flowOf(NetworkResult.Success(recovered))
            }.toList().last())
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    @Test fun `late invalidated producer cannot reopen its completed observer or replace the new session`() = runTest {
        val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
        val releaseCollector = CompletableDeferred<Unit>()
        val releaseLateResult = CompletableDeferred<Unit>()
        val finishReplacement = CompletableDeferred<Unit>()
        val initial = NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(source()))))
        val stale = NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(source().copy(name = "Stale source")))))
        val fresh = NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(source().copy(name = "Fresh source")))))
        val originalResults = mutableListOf<NetworkResult<List<AddonStreams>>>()
        val original = async {
            cache.observe(key, forceRefresh = false) {
                // Model a callback producer that delivers after cancellation.
                object : Flow<NetworkResult<List<AddonStreams>>> {
                    override suspend fun collect(collector: FlowCollector<NetworkResult<List<AddonStreams>>>) {
                        collector.emit(initial)
                        withContext(NonCancellable) {
                            releaseLateResult.await()
                            collector.emit(stale)
                        }
                    }
                }
            }.collect { result ->
                originalResults += result
                if (result == initial) releaseCollector.await()
            }
        }
        runCurrent()
        assertEquals(initial, originalResults.last())
        val replacement = async {
            cache.observe(key, forceRefresh = true) {
                flow {
                    finishReplacement.await()
                    emit(fresh)
                }
            }.toList()
        }
        runCurrent()
        releaseLateResult.complete(Unit)
        runCurrent()
        assertNull(cache.peek(key))
        releaseCollector.complete(Unit)
        runCurrent()
        assertTrue("The invalidated observer must finish after its blocked collector resumes", original.isCompleted)
        assertEquals(initial, originalResults.last())
        finishReplacement.complete(Unit)
        assertEquals(fresh, replacement.await().last())
        assertEquals(fresh.data, cache.peek(key))
    }

    private val key = StreamSearchRequestKey(1, "movie", "fixture", null, null, "fixture")

    private fun source() = Stream("Recovered source", null, null, "https://fixture.invalid/video.mkv",
        null, null, null, null, null, "Fixture", null)
}
