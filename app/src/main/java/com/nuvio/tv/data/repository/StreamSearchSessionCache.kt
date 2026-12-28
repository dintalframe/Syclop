package com.nuvio.tv.data.repository

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.SourceConfigurationChangedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class StreamSearchRequestKey(
    val profileId: Int,
    val type: String,
    val videoId: String,
    val season: Int?,
    val episode: Int?,
    val sourceConfiguration: String
)

/**
 * Keeps a small set of source searches alive independently of UI collectors.
 * Completed results are memory-only and short-lived because addon URLs may expire.
 */
internal class StreamSearchSessionCache(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val completedTtlMs: Long = DEFAULT_COMPLETED_TTL_MS,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private data class Snapshot(
        val result: NetworkResult<List<AddonStreams>>,
        val version: Long,
        val isComplete: Boolean,
        val invalidation: SourceConfigurationChangedException? = null
    )

    private class Session(
        val state: MutableStateFlow<Snapshot>
    ) {
        lateinit var job: Job
        @Volatile var invalidated: Boolean = false
        var completedAtMs: Long? = null
        var reusableByNormalSearch = true
        var lastSuccessfulResult: NetworkResult.Success<List<AddonStreams>>? = null
    }

    private val mutex = Mutex()
    private val sessions = LinkedHashMap<StreamSearchRequestKey, Session>(16, 0.75f, true)

    fun observe(
        key: StreamSearchRequestKey,
        forceRefresh: Boolean,
        producer: () -> Flow<NetworkResult<List<AddonStreams>>>
    ): Flow<NetworkResult<List<AddonStreams>>> = flow {
        val session = acquireSession(key, forceRefresh, producer)
        emitAll(observeSession(session))
    }

    /** Atomically coalesces retries and keeps the existing snapshot while selected providers run. */
    fun retry(
        key: StreamSearchRequestKey,
        canRetry: (List<AddonStreams>) -> Boolean,
        producer: (List<AddonStreams>) -> Flow<NetworkResult<List<AddonStreams>>>
    ): Flow<NetworkResult<List<AddonStreams>>> = flow {
        var created: Session? = null
        val session = mutex.withLock {
            val obsoleteSearch = removeObsoleteSessionsLocked(key)
            removeExpiredLocked()
            val previous = sessions[key] ?: if (obsoleteSearch) throw SourceConfigurationChangedException() else return@withLock null
            if (!previous.state.value.isComplete) return@withLock previous
            val result = previous.state.value.result as? NetworkResult.Success ?: return@withLock previous
            if (!canRetry(result.data)) return@withLock previous
            createSession(key, { producer(result.data) }, result).also {
                // Earlier signed URLs keep their original search lifetime during repeated retries.
                it.completedAtMs = previous.completedAtMs
                sessions[key] = it
                created = it
            }
        }
        withContext(NonCancellable) { created?.job?.start() }
        if (session == null) emit(NetworkResult.Error("This source search expired. Refresh all to search again.",
            NetworkResult.SOURCE_SEARCH_SESSION_EXPIRED_CODE)) else emitAll(observeSession(session))
    }

    private fun observeSession(session: Session): Flow<NetworkResult<List<AddonStreams>>> = flow {
        var emittedVersion = -1L
        emitAll(
            session.state.transformWhile { snapshot ->
                snapshot.invalidation?.let { throw it }
                if (snapshot.version != emittedVersion) {
                    emittedVersion = snapshot.version
                    emit(snapshot.result)
                }
                !snapshot.isComplete
            }
        )
    }

    /** The streams a search for [key] already holds, without starting one or touching its lifetime. */
    suspend fun peek(key: StreamSearchRequestKey): List<AddonStreams>? = mutex.withLock {
        removeExpiredLocked()
        val session = sessions[key] ?: return@withLock null
        if (session.state.value.isComplete && !session.reusableByNormalSearch) return@withLock null
        (session.state.value.result as? NetworkResult.Success)?.data
            ?: session.lastSuccessfulResult?.data
    }

    private suspend fun acquireSession(
        key: StreamSearchRequestKey,
        forceRefresh: Boolean,
        producer: () -> Flow<NetworkResult<List<AddonStreams>>>
    ): Session {
        var created: Session? = null
        val selected = mutex.withLock {
            removeExpiredLocked()
            removeObsoleteSessionsLocked(key)

            if (forceRefresh) {
                sessions.remove(key)?.cancelAndComplete()
            } else {
                sessions[key]?.let { if (!it.state.value.isComplete || it.reusableByNormalSearch) return@withLock it }
                sessions.remove(key)?.cancelAndComplete()
            }

            createSession(key, producer).also { session ->
                sessions[key] = session
                trimToSizeLocked()
                created = session
            }
        }
        withContext(NonCancellable) {
            created?.job?.start()
        }
        return selected
    }

    private fun createSession(
        key: StreamSearchRequestKey,
        producer: () -> Flow<NetworkResult<List<AddonStreams>>>,
        initialResult: NetworkResult<List<AddonStreams>> = NetworkResult.Loading
    ): Session {
        val session = Session(
            MutableStateFlow(
                Snapshot(
                    result = initialResult,
                    version = 0L,
                    isComplete = false
                )
            )
        )
        session.lastSuccessfulResult = initialResult as? NetworkResult.Success
        session.job = scope.launch(start = CoroutineStart.LAZY) {
            var producerCancelled = false
            var invalidation: SourceConfigurationChangedException? = null
            try {
                producer().collect { result ->
                    if (result is NetworkResult.Success && result.data.any { it.streams.isNotEmpty() }) {
                        session.lastSuccessfulResult = result
                    }
                    session.state.update { current ->
                        if (current.isComplete) current else Snapshot(
                            result = result,
                            version = current.version + 1,
                            isComplete = false
                        )
                    }
                }
            } catch (error: CancellationException) {
                producerCancelled = true
                invalidation = error as? SourceConfigurationChangedException
                throw error
            } catch (error: Throwable) {
                session.state.update { current ->
                    if (current.isComplete) current else Snapshot(
                        result = NetworkResult.Error(error.message ?: "Failed to fetch streams"),
                        version = current.version + 1,
                        isComplete = false
                    )
                }
            } finally {
                completeSession(key, session, producerCancelled || session.job.isCancelled, invalidation)
            }
        }
        return session
    }

    private suspend fun completeSession(key: StreamSearchRequestKey, session: Session, producerCancelled: Boolean,
        invalidation: SourceConfigurationChangedException?) = withContext(NonCancellable) {
        mutex.withLock {
            if (session.invalidated) return@withLock
            val current = session.state.value
            val lastSuccess = session.lastSuccessfulResult
            val completed = if (!producerCancelled && lastSuccess != null && current.result is NetworkResult.Error) {
                Snapshot(lastSuccess, current.version + 1, isComplete = true)
            } else current.copy(isComplete = true, invalidation = invalidation)
            if (sessions[key] === session) {
                val result = completed.result
                val reusable = !producerCancelled && result is NetworkResult.Success &&
                    (result.data.any { it.streams.isNotEmpty() } ||
                        (result.data.isNotEmpty() && result.data.all { group ->
                            group.searchDiagnostics?.let { it.complete && !it.hasSearchFailure } != false
                        }))
                session.reusableByNormalSearch = reusable
                val hasRetryState = !producerCancelled && result is NetworkResult.Success &&
                    result.data.any { it.searchDiagnostics?.let { report -> report.complete && report.providerOutcomes.isNotEmpty() } == true }
                if (reusable || hasRetryState) {
                    if (session.completedAtMs == null) session.completedAtMs = nowMs()
                } else sessions.remove(key)
            }
            // Retire failures before completion can wake a newly arriving observer.
            session.state.value = completed
        }
    }

    private fun removeObsoleteSessionsLocked(requestedKey: StreamSearchRequestKey): Boolean {
        var obsoleteRequestedSearch = false
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val (existingKey, session) = iterator.next()
            val belongsToAnotherProfile = existingKey.profileId != requestedKey.profileId
            val sourceConfigurationChanged = existingKey.matchesMediaRequest(requestedKey) &&
                existingKey.sourceConfiguration != requestedKey.sourceConfiguration
            if (belongsToAnotherProfile || sourceConfigurationChanged) {
                if (existingKey.type == requestedKey.type && existingKey.videoId == requestedKey.videoId &&
                    existingKey.season == requestedKey.season && existingKey.episode == requestedKey.episode) obsoleteRequestedSearch = true
                iterator.remove()
                session.cancelAndComplete(SourceConfigurationChangedException())
            }
        }
        return obsoleteRequestedSearch
    }

    private fun removeExpiredLocked() {
        val now = nowMs()
        val iterator = sessions.entries.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next().value
            val completedAt = session.completedAtMs ?: continue
            if (now - completedAt >= completedTtlMs) {
                iterator.remove()
                session.cancelAndComplete()
            }
        }
    }

    private fun trimToSizeLocked() {
        while (sessions.size > maxEntries) {
            val iterator = sessions.entries.iterator()
            if (!iterator.hasNext()) return
            val session = iterator.next().value
            iterator.remove()
            session.cancelAndComplete()
        }
    }

    private fun Session.cancelAndComplete(invalidation: SourceConfigurationChangedException? = null) {
        invalidated = true
        state.update { current -> current.copy(isComplete = true, invalidation = invalidation,
            version = current.version + if (invalidation == null) 0 else 1) }
        job.cancel()
    }

    private fun StreamSearchRequestKey.matchesMediaRequest(other: StreamSearchRequestKey): Boolean =
        profileId == other.profileId &&
            type == other.type &&
            videoId == other.videoId &&
            season == other.season &&
            episode == other.episode

    private companion object {
        const val DEFAULT_COMPLETED_TTL_MS = 15 * 60 * 1_000L
        const val DEFAULT_MAX_ENTRIES = 12
    }
}
