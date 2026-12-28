package com.nuvio.tv.ui.screens.stream

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.DebridStreamFormatter
import com.nuvio.tv.core.debrid.DebridStreamTemplateEngine
import com.nuvio.tv.core.debrid.DirectDebridStreamPreparer
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.party.PartyRepository
import com.nuvio.tv.core.party.PartyUiState
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.core.streams.StreamBadgePresentation
import com.nuvio.tv.core.streams.StreamBadgeRules
import com.nuvio.tv.core.streams.StreamBadgeImport
import com.nuvio.tv.core.streams.StreamBadgeFilter
import com.nuvio.tv.core.torrent.TorrentSettings
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.local.StreamLinkCacheDataStore
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.data.repository.StreamSearchRequestKey
import com.nuvio.tv.data.repository.StreamSearchSessionCache
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamVisualTag
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.SourceProviderOutcome
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceConfigurationChangedException
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.every
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class StreamSearchRetryViewModelTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    @Test fun `same provider progressive rows and changed badge metadata are matched once per input`() = runTest {
        val batches = MutableSharedFlow<NetworkResult<List<AddonStreams>>>(replay = 1)
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns batches
        }
        val matched = AtomicInteger()
        val badges = badgePresentation(matched)
        val first = source().copy(behaviorHints = StreamBehaviorHints(null, null, null, null, filename = "Alpha.mkv"))
        val second = first.copy(url = "https://fixture.invalid/second.mkv", behaviorHints =
            first.behaviorHints?.copy(filename = "Beta.mkv"))
        val fixture = Fixture(repository, badgePresentation = badges)
        try {
            runCurrent()
            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(first)))))
            runCurrent()
            awaitBadgeJob(fixture.vm)
            assertEquals(listOf("Alpha"), fixture.vm.uiState.value.allStreams.single().badges.map { it.name })

            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(first, second)))))
            runCurrent()
            awaitBadgeJob(fixture.vm)
            assertEquals(listOf(listOf("Alpha"), listOf("Beta")), fixture.vm.uiState.value.allStreams.map { it.badges.map { badge -> badge.name } })
            assertEquals(2, matched.get())

            val changed = second.copy(behaviorHints = second.behaviorHints?.copy(filename = "Gamma.mkv"))
            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(first, changed)))))
            runCurrent()
            awaitBadgeJob(fixture.vm)
            assertEquals(listOf("Gamma"), fixture.vm.uiState.value.allStreams.last().badges.map { it.name })
            assertEquals(3, matched.get())
        } finally { fixture.close() }
    }

    @Test fun `badge publication preserves distinct equal URL rows metadata and duplicate occurrences`() = runTest {
        val first = source().copy(title = "Alpha", behaviorHints = StreamBehaviorHints(null, "first", null, null, filename = "Alpha.mkv"))
        val second = first.copy(title = "Beta", behaviorHints = first.behaviorHints?.copy(bingeGroup = "second", filename = "Beta.mkv"))
        val raw = listOf(first, second, first)
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, raw))))
        }
        val matched = AtomicInteger()
        val fixture = Fixture(repository, badgePresentation = badgePresentation(matched))
        try {
            runCurrent()
            awaitBadgeJob(fixture.vm)
            val rows = fixture.vm.uiState.value.allStreams
            assertEquals(raw, rows.map { it.copy(badges = emptyList()) })
            assertEquals(listOf(listOf("Alpha"), listOf("Beta"), listOf("Alpha")), rows.map { it.badges.map { badge -> badge.name } })
            assertEquals("Identical duplicate rows can reuse matching without losing an occurrence", 2, matched.get())
        } finally { fixture.close() }
    }

    @Test fun `progressive results retain only matched labels when provider facts change`() = runTest {
        val batches = MutableSharedFlow<NetworkResult<List<AddonStreams>>>(replay = 1)
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns batches
        }
        val matched = AtomicInteger()
        val fixture = Fixture(repository, badgePresentation = badgePresentation(matched))
        val imported = StreamBadge("Matched", tagStyle = "fixture-import")
        val old = StreamBadge("Pending", tagStyle = "native")
        val fresh = StreamBadge("Available", tagStyle = "native")
        try {
            runCurrent()
            for (facts in listOf(listOf(old), listOf(fresh), emptyList())) {
                val row = source().copy(badges = facts)
                batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(row)))))
                runCurrent()
                awaitBadgeJob(fixture.vm)
                assertEquals(facts + imported, fixture.vm.uiState.value.allStreams.single().badges)
            }
            assertEquals(1, matched.get())
        } finally { fixture.close() }
    }

    @Test fun `250 badge matches patch the ranked page without reranking candidates per chunk`() = runTest {
        val releaseMatching = CountDownLatch(1)
        val settingsReads = AtomicInteger()
        val raw = (0 until 250).map { index -> source().copy(name = "Source $index",
            url = "https://fixture.invalid/$index.mkv") }
        val badgeRanks = AtomicInteger()
        val presentation = mockk<DebridStreamPresentation> {
            every { rankAll(any(), any(), any(), any()) } answers {
                firstArg<List<Stream>>().also { streams ->
                    if (streams.any { it.badges.any { badge -> badge.tagStyle == "fixture-import" } }) badgeRanks.incrementAndGet()
                }
            }
        }
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, raw))))
        }
        val matched = AtomicInteger()
        val fixture = Fixture(repository, presentationOverride = presentation,
            badgePresentation = badgePresentation(matched, releaseMatching),
            badgeSettingsFlow = flow {
                settingsReads.incrementAndGet()
                emit(StreamBadgeSettings(rules = fixtureBadgeRules))
            })
        try {
            runCurrent()
            releaseMatching.countDown()
            awaitBadgeJob(fixture.vm)
            assertEquals(250, matched.get())
            assertEquals(100, fixture.vm.uiState.value.filteredStreams.size)
            assertTrue(fixture.vm.uiState.value.allStreams.all { it.badges.isNotEmpty() })
            assertEquals("Badge-only changes cannot change preference ranking", 0, badgeRanks.get())
            assertEquals("Badge settings are observed once per worker, not once per chunk", 1, settingsReads.get())
        } finally {
            releaseMatching.countDown()
            fixture.close()
        }
    }

    @Test fun `cancelling the search cannot leave a badge callback on the picker scope`() = runTest {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(source())))))
        }
        val fixture = Fixture(repository, badgePresentation = badgePresentation(AtomicInteger(), release, started))
        try {
            runCurrent()
            withContext(Dispatchers.Default) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
            val owner = fixture.vm.viewModelScope.coroutineContext.job
            val existing = owner.children.toSet()
            checkNotNull(badgeJob(fixture.vm)).invokeOnCompletion { finished.countDown() }
            fixture.vm.cancelStreamsLoad()
            release.countDown()
            // The worker must finish cancellation without needing another UI turn.
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            assertTrue("A cancelled matcher left a UI callback", owner.children.none { it !in existing })
        } finally {
            release.countDown()
            fixture.close()
        }
    }

    @Test fun `cancelled or stale account badge work cannot publish after matching returns`() = runTest {
        for (accountChanged in listOf(false, true)) {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val revision = AtomicLong(1L)
            val candidate = source()
            val repository = mockk<StreamRepository>(relaxed = true) {
                every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns
                    flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(candidate)))))
            }
            val fixture = Fixture(repository, credentialRevision = revision,
                badgePresentation = badgePresentation(AtomicInteger(), release, started))
            try {
                runCurrent()
                withContext(Dispatchers.Default) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
                if (accountChanged) revision.incrementAndGet() else fixture.vm.cancelStreamsLoad()
                release.countDown()
                awaitBadgeJob(fixture.vm)
                assertEquals("An old matcher cannot change current row data or badges", listOf(candidate), fixture.vm.uiState.value.allStreams)
            } finally {
                release.countDown()
                fixture.close()
            }
        }
    }

    @Test fun `settings failure before source discovery reveals a terminal state and retry recovers`() = runTest {
        var settingsReads = 0
        var searches = 0
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(source())))))
            }
        }
        val settings = flow {
            if (++settingsReads == 1) throw IllegalStateException("Synthetic settings read failed")
            emit(PlayerSettings(streamAutoPlayTimeoutSeconds = 0))
        }
        val fixture = Fixture(repository, playerSettingsFlow = settings,
            arguments = mapOf("profileId" to "1", "videoId" to "fixture", "contentType" to "movie",
                "title" to "Fixture", "manualSelection" to "false"))
        try {
            runCurrent()
            val failed = fixture.vm.uiState.value
            assertFalse(failed.isLoading)
            assertTrue("A setup failure must reveal the retry screen", failed.autoPlayDecided)
            assertFalse(failed.showDirectAutoPlayOverlay)
            assertEquals("Unable to fetch sources", failed.error)
            assertEquals(0, searches)

            fixture.vm.onEvent(StreamScreenEvent.OnRefresh)
            runCurrent()
            assertEquals(1, searches)
            assertEquals(2, settingsReads)
            assertNull(fixture.vm.uiState.value.error)
            assertEquals(listOf(source()), fixture.vm.uiState.value.filteredStreams)
        } finally { fixture.close() }
    }

    @Test fun `credential mutation at entry settles visibly without requesting sources and resume recovers`() = runTest {
        val revision = AtomicLong(-1L)
        var searches = 0
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(source())))))
            }
        }
        val fixture = Fixture(repository, credentialRevision = revision,
            arguments = mapOf("profileId" to "1", "videoId" to "fixture", "contentType" to "movie",
                "title" to "Fixture", "manualSelection" to "false"))
        try {
            runCurrent()
            assertEquals(0, searches)
            assertFalse(fixture.vm.uiState.value.isLoading)
            assertTrue("Credential mutation must not leave an undecided blank screen", fixture.vm.uiState.value.autoPlayDecided)
            assertEquals("Unable to fetch sources", fixture.vm.uiState.value.error)
            assertNull(fixture.vm.uiState.value.autoPlayStream)

            revision.set(2L)
            fixture.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals(1, searches)
            assertNull(fixture.vm.uiState.value.error)
            assertEquals(listOf(source()), fixture.vm.uiState.value.filteredStreams)
        } finally { fixture.close() }
    }

    @Test fun `source configuration cancellation ends progress and resume searches again`() = runTest {
        val cancelFirstSearch = CompletableDeferred<Unit>()
        val recovered = source()
        var searches = 0
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                if (searches == 1) flow {
                    emit(NetworkResult.Loading)
                    cancelFirstSearch.await()
                    throw CancellationException("Synthetic source configuration changed")
                } else flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(recovered)))))
            }
        }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            assertTrue(fixture.vm.uiState.value.isLoading)

            cancelFirstSearch.complete(Unit)
            runCurrent()

            assertFalse("An interrupted discovery must stop visible progress", fixture.vm.uiState.value.isLoading)
            assertNull(fixture.vm.uiState.value.autoPlayStream)
            fixture.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals(2, searches)
            assertEquals(listOf(recovered), fixture.vm.uiState.value.filteredStreams)
        } finally { fixture.close() }
    }

    @OptIn(InternalCoroutinesApi::class)
    @Test fun `refresh rejects late old source rows while the new search remains in progress`() = runTest {
        val releaseOldResult = CompletableDeferred<Unit>()
        val finishNewSearch = CompletableDeferred<Unit>()
        val stale = source().copy(name = "Stale source")
        val fresh = source().copy(name = "Fresh source")
        var searches = 0
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                if (searches == 1) object : Flow<NetworkResult<List<AddonStreams>>> {
                    // Model an addon callback already in flight when refresh cancels its collector.
                    override suspend fun collect(collector: FlowCollector<NetworkResult<List<AddonStreams>>>) {
                        withContext(NonCancellable) {
                            releaseOldResult.await()
                            collector.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(stale)))))
                        }
                    }
                } else flow {
                    emit(NetworkResult.Loading)
                    finishNewSearch.await()
                    emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(fresh)))))
                }
            }
        }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            fixture.vm.onEvent(StreamScreenEvent.OnRefresh)
            runCurrent()
            assertEquals(2, searches)
            assertTrue(fixture.vm.uiState.value.isLoading)

            releaseOldResult.complete(Unit)
            runCurrent()

            assertTrue("A superseded request must not publish old rows", fixture.vm.uiState.value.allStreams.isEmpty())
            assertTrue("Old completion must not stop the current request's progress", fixture.vm.uiState.value.isLoading)
            finishNewSearch.complete(Unit)
            runCurrent()
            assertEquals(listOf(fresh), fixture.vm.uiState.value.filteredStreams)
        } finally {
            releaseOldResult.complete(Unit)
            finishNewSearch.complete(Unit)
            fixture.close()
        }
    }

    @Test fun `cancelled source search preserves admitted rows and resumes unfinished discovery`() = runTest {
        val cancelFirstSearch = CompletableDeferred<Unit>()
        val admitted = source()
        var searches = 0
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                flow {
                    emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(admitted)))))
                    if (searches == 1) {
                        cancelFirstSearch.await()
                        throw CancellationException("Synthetic provider stopped")
                    }
                }
            }
        }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            cancelFirstSearch.complete(Unit)
            runCurrent()

            assertEquals(listOf(admitted), fixture.vm.uiState.value.filteredStreams)
            assertFalse(fixture.vm.uiState.value.isLoading)
            assertNull(fixture.vm.uiState.value.autoPlayStream)
            fixture.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals(2, searches)
            assertEquals(listOf(admitted), fixture.vm.uiState.value.filteredStreams)
        } finally { fixture.close() }
    }

    @Test fun `source cancellation after credential changes removes the old account rows and playback target`() = runTest {
        val cancelSearch = CompletableDeferred<Unit>()
        val credentialRevision = AtomicLong(1L)
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns flow {
                emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(source())))))
                cancelSearch.await()
                throw CancellationException("Synthetic connected service changed")
            }
        }
        val fixture = Fixture(repository, credentialRevision = credentialRevision,
            arguments = mapOf("profileId" to "1", "videoId" to "fixture", "contentType" to "movie",
                "title" to "Fixture", "manualSelection" to "false"))
        try {
            runCurrent()
            assertEquals(1, fixture.vm.uiState.value.allStreams.size)
            assertEquals(source(), fixture.vm.uiState.value.autoPlayStream)
            fixture.vm.onEvent(StreamScreenEvent.OnAddonFilterSelected("Fixture"))
            assertEquals("Fixture", fixture.vm.uiState.value.selectedAddonFilter)
            assertEquals(listOf("Fixture"), fixture.vm.uiState.value.sourceChips.map { it.name })
            credentialRevision.incrementAndGet()
            cancelSearch.complete(Unit)
            runCurrent()

            val state = fixture.vm.uiState.value
            assertFalse(state.isLoading)
            assertTrue("Rows owned by the old account cannot remain selectable", state.allStreams.isEmpty())
            assertTrue(state.filteredStreams.isEmpty())
            assertTrue(state.addonStreams.isEmpty())
            assertTrue(state.availableAddons.isEmpty())
            assertTrue("An old account's provider chips cannot remain visible", state.sourceChips.isEmpty())
            assertNull(state.selectedAddonFilter)
            assertNull(state.autoPlayStream)
            assertNull(state.autoPlayPlaybackInfo)
        } finally { fixture.close() }
    }

    @Test fun `unexpected source failure keeps usable rows until an explicit full refresh`() = runTest {
        val failFirstSearch = CompletableDeferred<Unit>()
        val admitted = source()
        val recovered = admitted.copy(name = "Recovered after failure")
        var searches = 0
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                if (searches == 1) flow {
                    emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(admitted)))))
                    failFirstSearch.await()
                    throw IllegalStateException("Synthetic unexpected upstream failure")
                } else flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(recovered)))))
            }
        }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            failFirstSearch.complete(Unit)
            runCurrent()

            assertFalse(fixture.vm.uiState.value.isLoading)
            assertEquals(listOf(admitted), fixture.vm.uiState.value.filteredStreams)
            assertEquals("Unable to fetch sources", fixture.vm.uiState.value.error)
            assertNull(fixture.vm.uiState.value.autoPlayStream)
            fixture.vm.onEvent(StreamScreenEvent.OnRefresh)
            runCurrent()
            assertEquals(2, searches)
            assertNull(fixture.vm.uiState.value.error)
            assertEquals(listOf(recovered), fixture.vm.uiState.value.filteredStreams)
        } finally { fixture.close() }
    }

    @Test fun `progressive source batches retain the visible page and explicit filters reset it`() = runTest {
        val batches = MutableSharedFlow<NetworkResult<List<AddonStreams>>>(replay = 1)
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns batches
        }
        val all = (0 until 300).map { index -> source().copy(name = "Source $index",
            url = "https://fixture.invalid/$index.mkv") }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, all.take(120)))))
            runCurrent()
            assertEquals(all.take(100), fixture.vm.uiState.value.filteredStreams)

            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, all.take(250)))))
            runCurrent()
            assertEquals("A new batch must retain the initial page", all.take(100), fixture.vm.uiState.value.filteredStreams)
            fixture.vm.expandFilteredStreamsIfNeeded()
            assertEquals(all.take(200), fixture.vm.uiState.value.filteredStreams)

            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, all))))
            runCurrent()
            assertEquals("A new batch must preserve explicit expansion", all.take(200), fixture.vm.uiState.value.filteredStreams)
            batches.emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, all.take(150)))))
            runCurrent()
            assertEquals(all.take(150), fixture.vm.uiState.value.filteredStreams)

            fixture.vm.onEvent(StreamScreenEvent.OnAddonFilterSelected("Fixture"))
            assertEquals("Choosing a filter starts at the first page", all.take(100), fixture.vm.uiState.value.filteredStreams)
        } finally { fixture.close() }
    }

    @Test fun `refresh rejects a late background prepared link from the old search`() = runTest {
        val releaseOldPreparation = CompletableDeferred<Unit>()
        val candidate = source().copy(url = null, infoHash = "a".repeat(40),
            debridCacheStatus = StreamDebridCacheStatus("torbox", "TorBox", StreamDebridCacheState.CACHED))
        val prepared = candidate.copy(url = "https://fixture.invalid/old-prepared.mkv")
        var preparations = 0
        val preparer = mockk<DirectDebridStreamPreparer>(relaxed = true) {
            coEvery { prepare(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                if (++preparations == 1) {
                    val callback = arg<(Stream, Stream) -> Unit>(6)
                    withContext(NonCancellable) {
                        releaseOldPreparation.await()
                        callback(candidate, prepared)
                    }
                }
            }
            every { replacePreparedStream(any(), any(), any()) } answers {
                firstArg<List<AddonStreams>>().map { group -> group.copy(streams = group.streams.map {
                    if (it.infoHash == candidate.infoHash) prepared else it
                }) }
            }
        }
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(candidate)))))
        }
        val fixture = Fixture(repository, preparer = preparer)
        try {
            runCurrent()
            assertEquals(1, preparations)
            fixture.vm.onEvent(StreamScreenEvent.OnRefresh)
            runCurrent()
            assertEquals(2, preparations)
            releaseOldPreparation.complete(Unit)
            runCurrent()

            assertEquals("The old search cannot replace the current source with its prepared URL",
                listOf(candidate), fixture.vm.uiState.value.allStreams)
            assertNull(fixture.vm.uiState.value.autoPlayStream)
        } finally {
            releaseOldPreparation.complete(Unit)
            fixture.close()
        }
    }

    @Test fun `cancelled preparation resumes even after source discovery has completed`() = runTest {
        val candidate = source().copy(url = null, infoHash = "a".repeat(40),
            debridCacheStatus = StreamDebridCacheStatus("torbox", "TorBox", StreamDebridCacheState.CACHED))
        val prepared = candidate.copy(url = "https://fixture.invalid/current-prepared.mkv")
        var preparations = 0
        var searches = 0
        val preparer = mockk<DirectDebridStreamPreparer>(relaxed = true) {
            coEvery { prepare(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                if (++preparations == 1) awaitCancellation()
                arg<(Stream, Stream) -> Unit>(6)(candidate, prepared)
            }
            every { replacePreparedStream(any(), any(), any()) } answers {
                firstArg<List<AddonStreams>>().map { it.copy(streams = listOf(prepared)) }
            }
        }
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(candidate)))))
            }
        }
        val fixture = Fixture(repository, preparer = preparer)
        try {
            runCurrent()
            assertEquals(1, searches)
            assertEquals(1, preparations)
            assertEquals(listOf(candidate), fixture.vm.uiState.value.allStreams)
            fixture.vm.cancelStreamsLoad()
            runCurrent()
            fixture.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()

            assertEquals("Cancelled enrichment leaves the owning load unfinished", 2, searches)
            assertEquals(2, preparations)
            assertEquals(listOf(prepared), fixture.vm.uiState.value.allStreams)
            fixture.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals("Completed discovery and enrichment need no further reattachment", 2, searches)
        } finally { fixture.close() }
    }

    @Test fun `completed discovery retains ownership until its pending preparation publishes`() = runTest {
        val releasePreparation = CompletableDeferred<Unit>()
        val candidate = source().copy(url = null, infoHash = "a".repeat(40),
            debridCacheStatus = StreamDebridCacheStatus("torbox", "TorBox", StreamDebridCacheState.CACHED))
        val prepared = candidate.copy(url = "https://fixture.invalid/prepared-after-discovery.mkv")
        var searches = 0
        val preparer = mockk<DirectDebridStreamPreparer>(relaxed = true) {
            coEvery { prepare(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                releasePreparation.await()
                arg<(Stream, Stream) -> Unit>(6)(candidate, prepared)
            }
            every { replacePreparedStream(any(), any(), any()) } answers {
                firstArg<List<AddonStreams>>().map { it.copy(streams = listOf(prepared)) }
            }
        }
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(candidate)))))
            }
        }
        val fixture = Fixture(repository, preparer = preparer)
        try {
            runCurrent()
            fixture.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals(1, searches)
            releasePreparation.complete(Unit)
            runCurrent()
            assertEquals(listOf(prepared), fixture.vm.uiState.value.allStreams)
            fixture.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()
            assertEquals(1, searches)
        } finally {
            releasePreparation.complete(Unit)
            fixture.close()
        }
    }

    @Test fun `unidentified cached provider failure requires explicit full refresh`() = runTest {
        val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
        var searches = 0
        val source = source()
        val repository = repository(cache) {
            searches++
            if (searches == 1) listOf(AddonStreams("Fixture", null, emptyList(),
                SourceSearchDiagnostics(providers = 1, failed = 1, complete = true,
                    counts = mapOf(SourceSearchReason.TIMEOUT to 1))))
            else listOf(AddonStreams("Fixture", null, listOf(source)))
        }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            assertTrue(fixture.vm.uiState.value.allStreams.isEmpty())
            assertTrue(fixture.vm.uiState.value.addonStreams.single().searchDiagnostics!!.hasProviderSearchIssue)
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            runCurrent()
            assertEquals("An unidentified provider must never silently perform a full retry", 1, searches)

            fixture.vm.onEvent(StreamScreenEvent.OnRefresh)
            runCurrent()

            assertEquals(listOf(source), fixture.vm.uiState.value.filteredStreams)
            assertEquals(2, searches)
        } finally { fixture.close() }
    }

    @Test fun `returning to source selection reuses the completed search without provider requests`() = runTest {
        val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
        var searches = 0
        val source = source()
        val repository = repository(cache) {
            searches++
            listOf(AddonStreams("Fixture", null, listOf(source)))
        }
        val first = Fixture(repository)
        try {
            runCurrent()
            assertEquals(listOf(source), first.vm.uiState.value.filteredStreams)
        } finally { first.close() }

        val returning = Fixture(repository)
        try {
            runCurrent()
            assertEquals(listOf(source), returning.vm.uiState.value.filteredStreams)
            assertEquals(1, searches)
        } finally { returning.close() }
    }

    @Test fun `reopening source selection searches again after a diagnostic only provider failure`() = runTest {
        val cache = StreamSearchSessionCache(scope = backgroundScope, nowMs = { 0L })
        var searches = 0
        val source = source()
        val repository = repository(cache) {
            searches++
            if (searches == 1) listOf(AddonStreams("Fixture", null, emptyList(),
                SourceSearchDiagnostics(providers = 1, failed = 1, complete = true,
                    counts = mapOf(SourceSearchReason.TIMEOUT to 1))))
            else listOf(AddonStreams("Fixture", null, listOf(source)))
        }
        val first = Fixture(repository)
        try {
            runCurrent()
            assertFalse(first.vm.uiState.value.isLoading)
            assertTrue(first.vm.uiState.value.allStreams.isEmpty())
            assertTrue(first.vm.uiState.value.addonStreams.single().searchDiagnostics!!.hasProviderSearchIssue)
            assertEquals(1, searches)
        } finally { first.close() }

        val returning = Fixture(repository)
        try {
            runCurrent()
            assertEquals(listOf(source), returning.vm.uiState.value.filteredStreams)
            assertEquals(2, searches)
        } finally { returning.close() }
    }

    @Test fun `terminal error remains visible after diagnostics only search progress`() = runTest {
        val finishSearch = CompletableDeferred<Unit>()
        val progress = AddonStreams("Fixture", null, emptyList(),
            SourceSearchDiagnostics(providers = 2, completed = 1, complete = false))
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns flow {
                emit(NetworkResult.Success(listOf(progress)))
                finishSearch.await()
                emit(NetworkResult.Error("Synthetic interrupted search"))
            }
        }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            assertEquals(listOf(progress), fixture.vm.uiState.value.addonStreams)
            finishSearch.complete(Unit)
            runCurrent()

            val state = fixture.vm.uiState.value
            assertFalse(state.isLoading)
            assertTrue(state.allStreams.isEmpty())
            assertEquals("Synthetic interrupted search", state.error)
        } finally { fixture.close() }
    }

    @Test fun `reviewed preferences restore sources for the same episode and selected addon without autoplay`() = runTest {
        val settings = MutableStateFlow(DebridSettings(realDebridApiKey = "synthetic-rd",
            streamPreferences = DebridStreamPreferences(excludedVisualTags = listOf(DebridStreamVisualTag.UNKNOWN))))
        val presentation = DebridStreamPresentation(mockk(relaxed = true), mockk(relaxed = true),
            DebridStreamFormatter(DebridStreamTemplateEngine()), nativeGrant = { false })
        val candidate = Stream("Episode source", "Fixture.Show.S02E03.1080p.WEB-DL.mkv", null, null,
            null, "a".repeat(40), null, null, null, "Fixture", null)
        val requests = mutableListOf<String>()
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                requests += "${arg<String>(0)}|${arg<String>(1)}|${arg<Int?>(2)}|${arg<Int?>(3)}"
                flowOf(NetworkResult.Success(presentation.apply(listOf(AddonStreams("Fixture", null, listOf(candidate))),
                    settings.value, includeBadgeMatches = false, episodeRequest = true)))
            }
        }
        val fixture = Fixture(repository, debridSettings = settings, presentationOverride = presentation,
            arguments = mapOf("profileId" to "1", "videoId" to "fixture:2:3", "contentType" to "series",
                "title" to "Fixture episode", "season" to "2", "episode" to "3", "manualSelection" to "false"))
        try {
            runCurrent()
            assertTrue(fixture.vm.uiState.value.filteredStreams.isEmpty())
            assertEquals(1, fixture.vm.uiState.value.addonStreams.single().hiddenByPreferencesCount)
            fixture.vm.onEvent(StreamScreenEvent.OnAddonFilterSelected("Fixture"))
            fixture.vm.onReviewFilters()
            fixture.vm.onHostStopped()

            settings.value = settings.value.copy(streamPreferences = DebridStreamPreferences())
            runCurrent()
            fixture.vm.onEvent(StreamScreenEvent.OnResume)
            runCurrent()

            val state = fixture.vm.uiState.value
            assertEquals("Fixture episode", state.title)
            assertEquals(2, state.season)
            assertEquals(3, state.episode)
            assertEquals("Fixture", state.selectedAddonFilter)
            assertEquals(listOf("a".repeat(40)), state.filteredStreams.map { it.infoHash })
            assertEquals(0, state.addonStreams.single().hiddenByPreferencesCount)
            assertEquals(2, requests.size)
            requests.forEach { assertEquals("series|fixture:2:3|2|3", it) }
            assertNull(state.autoPlayStream)
            assertNull(state.autoPlayPlaybackInfo)
            assertFalse(state.showDirectAutoPlayOverlay)
        } finally { fixture.close() }
    }

    @Test fun `selective retry retains expanded rows filter and consumed autoplay without another full search`() = runTest {
        val finishRetry = CompletableDeferred<Unit>()
        val rows = (0 until 250).map { index -> source().copy(name = "Source $index", url = "https://fixture.invalid/$index.mkv") }
        val recovered = source().copy(name = "Recovered provider source", url = "https://fixture.invalid/recovered.mkv")
        var searches = 0
        var retries = 0
        val initial = AddonStreams("Fixture", null, rows, retryDiagnostics(SourceProviderStatus.TEMPORARY_FAILURE))
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                flowOf(NetworkResult.Success(listOf(initial)))
            }
            every { retryFailedProviders(any(), any(), any(), any()) } answers {
                retries++
                flow {
                    emit(NetworkResult.Success(listOf(initial.copy(searchDiagnostics = retryDiagnostics(SourceProviderStatus.RUNNING)))))
                    finishRetry.await()
                    emit(NetworkResult.Success(listOf(initial.copy(streams = rows + recovered,
                        searchDiagnostics = retryDiagnostics(SourceProviderStatus.SUCCEEDED)))))
                }
            }
        }
        val fixture = Fixture(repository,
            playerSettingsFlow = flowOf(PlayerSettings(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM, streamAutoPlayTimeoutSeconds = 0)),
            arguments = mapOf("profileId" to "1", "videoId" to "fixture", "contentType" to "movie",
                "title" to "Fixture", "manualSelection" to "false"))
        try {
            runCurrent()
            fixture.vm.onEvent(StreamScreenEvent.OnAutoPlayConsumed)
            fixture.vm.onEvent(StreamScreenEvent.OnAddonFilterSelected("Fixture"))
            fixture.vm.expandFilteredStreamsIfNeeded()
            assertEquals(rows.take(200), fixture.vm.uiState.value.filteredStreams)
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            runCurrent()
            assertEquals(1, retries)
            assertEquals(1, searches)
            assertTrue(fixture.vm.uiState.value.isRetryingFailedProviders)
            assertFalse(fixture.vm.uiState.value.isLoading)
            assertEquals("Fixture", fixture.vm.uiState.value.selectedAddonFilter)
            assertEquals(rows.take(200), fixture.vm.uiState.value.filteredStreams)
            finishRetry.complete(Unit)
            runCurrent()
            val state = fixture.vm.uiState.value
            assertEquals(rows + recovered, state.allStreams)
            assertEquals(rows.take(200), state.filteredStreams)
            assertEquals("Fixture", state.selectedAddonFilter)
            assertFalse(state.isRetryingFailedProviders)
            assertNull(state.autoPlayStream)
            assertNull(state.autoPlayPlaybackInfo)
            assertFalse(state.showDirectAutoPlayOverlay)
        } finally { finishRetry.complete(Unit); fixture.close() }
    }

    @Test fun `expired selective retry keeps rows and requires explicit refresh all`() = runTest {
        var searches = 0
        var retries = 0
        val row = source()
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                searches++
                flowOf(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(row),
                    retryDiagnostics(if (searches == 1) SourceProviderStatus.TEMPORARY_FAILURE else SourceProviderStatus.SUCCEEDED)))))
            }
            every { retryFailedProviders(any(), any(), any(), any()) } answers {
                retries++
                flowOf(NetworkResult.Error("expired fixture", NetworkResult.SOURCE_SEARCH_SESSION_EXPIRED_CODE))
            }
        }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            fixture.vm.onEvent(StreamScreenEvent.OnAddonFilterSelected("Fixture"))
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            runCurrent()
            val state = fixture.vm.uiState.value
            assertTrue(state.retrySessionUnavailable)
            assertFalse(state.isRetryingFailedProviders)
            assertEquals(listOf(row), state.filteredStreams)
            assertEquals("Fixture", state.selectedAddonFilter)
            assertNull(state.error)
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            runCurrent()
            assertEquals(1, retries)
            assertEquals(1, searches)
            fixture.vm.onEvent(StreamScreenEvent.OnRefresh)
            runCurrent()
            assertEquals(2, searches)
            assertFalse(fixture.vm.uiState.value.retrySessionUnavailable)
            assertNull(fixture.vm.uiState.value.autoPlayStream)
        } finally { fixture.close() }
    }

    @Test fun `interim failed or empty provider progress cannot consume initial instant autoplay`() = runTest {
        for (status in listOf(SourceProviderStatus.TEMPORARY_FAILURE, SourceProviderStatus.EMPTY)) {
            val finish = CompletableDeferred<Unit>()
            val row = source()
            val repository = mockk<StreamRepository>(relaxed = true) {
                every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns flow {
                    emit(NetworkResult.Success(listOf(
                        AddonStreams("Finished provider", null, emptyList(), retryDiagnostics(status)),
                        AddonStreams("Fixture", null, emptyList(), retryDiagnostics(SourceProviderStatus.RUNNING)))))
                    finish.await()
                    emit(NetworkResult.Success(listOf(AddonStreams("Fixture", null, listOf(row), retryDiagnostics(SourceProviderStatus.SUCCEEDED)))))
                }
            }
            val fixture = Fixture(repository,
                playerSettingsFlow = flowOf(PlayerSettings(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM, streamAutoPlayTimeoutSeconds = 0)),
                arguments = mapOf("profileId" to "1", "videoId" to "fixture", "contentType" to "movie",
                    "title" to "Fixture", "manualSelection" to "false"))
            try {
                runCurrent()
                assertNull(fixture.vm.uiState.value.autoPlayStream)
                assertTrue("Pending providers keep initial discovery active", fixture.vm.uiState.value.showDirectAutoPlayOverlay)
                finish.complete(Unit)
                runCurrent()
                assertEquals("A later valid provider still participates in initial autoplay", row, fixture.vm.uiState.value.autoPlayStream)
            } finally { finish.complete(Unit); fixture.close() }
        }
    }

    @Test fun `a fast failed provider cannot retry until the slower discovery collector settles`() = runTest {
        val finishSlowProvider = CompletableDeferred<Unit>()
        val initial = AddonStreams("Fixture", null, listOf(source()), retryDiagnostics(SourceProviderStatus.TEMPORARY_FAILURE))
        val slow = AddonStreams("Slow", null, listOf(source().copy(addonName = "Slow", url = "https://fixture.invalid/slow.mp4")),
            retryDiagnostics(SourceProviderStatus.SUCCEEDED))
        var retries = 0
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns flow {
                // A plugin can still be pending even when the published group's own report is complete.
                emit(NetworkResult.Success(listOf(initial)))
                finishSlowProvider.await()
                emit(NetworkResult.Success(listOf(initial, slow)))
            }
            every { retryFailedProviders(any(), any(), any(), any()) } answers {
                retries++
                flowOf(NetworkResult.Success(listOf(initial.copy(searchDiagnostics = retryDiagnostics(SourceProviderStatus.SUCCEEDED)), slow)))
            }
        }
        val fixture = Fixture(repository)
        try {
            runCurrent()
            assertFalse(fixture.vm.uiState.value.searchSettled)
            assertEquals(listOf(source()), fixture.vm.uiState.value.filteredStreams)
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            runCurrent()
            assertEquals(0, retries)
            finishSlowProvider.complete(Unit)
            runCurrent()
            assertTrue(fixture.vm.uiState.value.searchSettled)
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            runCurrent()
            assertEquals(1, retries)
            assertEquals(2, fixture.vm.uiState.value.filteredStreams.size)
        } finally { finishSlowProvider.complete(Unit); fixture.close() }
    }

    @Test fun `fast selective retry bypasses the bounded thirty second autoplay wait`() = runTest {
        val initial = AddonStreams("Fixture", null, listOf(source()), retryDiagnostics(SourceProviderStatus.TEMPORARY_FAILURE))
        val recovered = source().copy(name = "Fast recovered source", url = "https://fixture.invalid/fast.mp4")
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns flowOf(NetworkResult.Success(listOf(initial)))
            every { retryFailedProviders(any(), any(), any(), any()) } returns flowOf(NetworkResult.Success(listOf(
                initial.copy(streams = listOf(source(), recovered), searchDiagnostics = retryDiagnostics(SourceProviderStatus.SUCCEEDED)))))
        }
        val fixture = Fixture(repository, playerSettingsFlow = flowOf(PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM, streamAutoPlayTimeoutSeconds = 30)))
        try {
            runCurrent()
            val before = testScheduler.currentTime
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            runCurrent()
            assertEquals("A manual retry must settle without advancing the autoplay timer", before, testScheduler.currentTime)
            assertFalse(fixture.vm.uiState.value.isRetryingFailedProviders)
            assertTrue(fixture.vm.uiState.value.searchSettled)
            assertEquals(listOf(source(), recovered), fixture.vm.uiState.value.filteredStreams)
            assertNull(fixture.vm.uiState.value.autoPlayStream)
            assertFalse(fixture.vm.uiState.value.showDirectAutoPlayOverlay)
        } finally { fixture.close() }
    }

    @Test fun `provider retry progress settles while separate background source preparation remains pending`() = runTest {
        val preparation = CompletableDeferred<Unit>()
        val candidate = source().copy(url = null, infoHash = "a".repeat(40),
            debridCacheStatus = StreamDebridCacheStatus("torbox", "TorBox", StreamDebridCacheState.CACHED))
        val initial = AddonStreams("Fixture", null, listOf(candidate), retryDiagnostics(SourceProviderStatus.TEMPORARY_FAILURE))
        var preparations = 0
        val preparer = mockk<DirectDebridStreamPreparer>(relaxed = true) {
            coEvery { prepare(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
                preparations++
                preparation.await()
            }
        }
        val repository = mockk<StreamRepository>(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } returns flowOf(NetworkResult.Success(listOf(initial)))
            every { retryFailedProviders(any(), any(), any(), any()) } returns flowOf(NetworkResult.Success(listOf(
                initial.copy(searchDiagnostics = retryDiagnostics(SourceProviderStatus.SUCCEEDED)))))
        }
        val fixture = Fixture(repository, preparer = preparer,
            playerSettingsFlow = flowOf(PlayerSettings(streamAutoPlayTimeoutSeconds = 30)))
        try {
            runCurrent()
            fixture.vm.onEvent(StreamScreenEvent.OnRetry)
            runCurrent()
            assertEquals(2, preparations)
            assertFalse("Provider progress does not wait for independent source preparation", fixture.vm.uiState.value.isRetryingFailedProviders)
            assertTrue(fixture.vm.uiState.value.searchSettled)
            assertFalse(preparation.isCompleted)
            assertEquals(listOf(candidate), fixture.vm.uiState.value.filteredStreams)
        } finally { preparation.complete(Unit); fixture.close() }
    }

    @Test fun `credential rotation and provider removal during title retry clear obsolete rows and explicit refresh recovers`() = runTest {
        for (providerRemoved in listOf(false, true)) {
            val finishRetry = CompletableDeferred<Unit>()
            val credentials = AtomicLong(1L)
            val initial = AddonStreams("Fixture", null, listOf(source()), retryDiagnostics(SourceProviderStatus.TEMPORARY_FAILURE))
            val obsolete = source().copy(name = "Obsolete provider target", badges = listOf(StreamBadge("Obsolete provider badge")))
            val restored = source().copy(name = "Current refreshed source", url = "https://fixture.invalid/current.mp4")
            var searches = 0
            val repository = mockk<StreamRepository>(relaxed = true) {
                every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                    searches++
                    flowOf(NetworkResult.Success(listOf(if (searches == 1) initial else initial.copy(streams = listOf(restored),
                        searchDiagnostics = retryDiagnostics(SourceProviderStatus.SUCCEEDED)))))
                }
                every { retryFailedProviders(any(), any(), any(), any()) } returns flow {
                    emit(NetworkResult.Success(listOf(initial.copy(searchDiagnostics = retryDiagnostics(SourceProviderStatus.RUNNING)))))
                    finishRetry.await()
                    if (providerRemoved) throw SourceConfigurationChangedException()
                    emit(NetworkResult.Success(listOf(initial.copy(streams = listOf(obsolete),
                        searchDiagnostics = retryDiagnostics(SourceProviderStatus.SUCCEEDED)))))
                }
            }
            val fixture = Fixture(repository, credentialRevision = credentials)
            try {
                runCurrent()
                fixture.vm.onEvent(StreamScreenEvent.OnRetry)
                runCurrent()
                assertTrue(fixture.vm.uiState.value.isRetryingFailedProviders)
                assertEquals(listOf(source()), fixture.vm.uiState.value.filteredStreams)
                if (!providerRemoved) credentials.incrementAndGet()
                finishRetry.complete(Unit)
                runCurrent()
                val cleared = fixture.vm.uiState.value
                assertTrue(cleared.allStreams.isEmpty())
                assertTrue(cleared.filteredStreams.isEmpty())
                assertTrue(cleared.addonStreams.isEmpty())
                assertTrue(cleared.sourceChips.isEmpty())
                assertTrue(cleared.availableAddons.isEmpty())
                assertFalse(cleared.isRetryingFailedProviders)
                assertFalse(cleared.isLoading)
                assertFalse(cleared.retrySessionUnavailable)
                assertNull(cleared.sourceResolutionFailure)
                assertNull(cleared.sourceFailedStreamKey)
                assertNull(cleared.autoPlayStream)
                assertNull(cleared.autoPlayPlaybackInfo)
                assertFalse(cleared.showDirectAutoPlayOverlay)
                fixture.vm.onEvent(StreamScreenEvent.OnResume)
                runCurrent()
                assertEquals("Ownership loss requires a deliberate new search", 1, searches)
                fixture.vm.onEvent(StreamScreenEvent.OnRefresh)
                runCurrent()
                assertEquals(2, searches)
                assertEquals(listOf(restored), fixture.vm.uiState.value.filteredStreams)
                assertNull(fixture.vm.uiState.value.autoPlayStream)
                assertNull(fixture.vm.uiState.value.autoPlayPlaybackInfo)
            } finally { finishRetry.complete(Unit); fixture.close() }
        }
    }

    private fun retryDiagnostics(status: SourceProviderStatus) = SourceSearchDiagnostics(
        providers = 1, completed = if (status == SourceProviderStatus.RUNNING) 0 else 1,
        failed = if (status == SourceProviderStatus.TEMPORARY_FAILURE) 1 else 0,
        complete = status != SourceProviderStatus.RUNNING,
        providerOutcomes = listOf(SourceProviderOutcome("fixture-provider", status)))

    private fun repository(cache: StreamSearchSessionCache, results: () -> List<AddonStreams>): StreamRepository =
        mockk(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                cache.observe(StreamSearchRequestKey(1, "movie", "fixture", null, null, "fixture"),
                    forceRefresh = arg(4)) { flow { emit(NetworkResult.Success(results())) } }
            }
        }

    private class Fixture(
        repository: StreamRepository,
        debridSettings: MutableStateFlow<DebridSettings> = MutableStateFlow(DebridSettings()),
        presentationOverride: DebridStreamPresentation? = null,
        credentialRevision: AtomicLong = AtomicLong(1L),
        preparer: DirectDebridStreamPreparer = mockk(relaxed = true),
        playerSettingsFlow: Flow<PlayerSettings> = flowOf(PlayerSettings(streamAutoPlayTimeoutSeconds = 0)),
        badgePresentation: StreamBadgePresentation = mockk(relaxed = true),
        badgeSettingsFlow: Flow<StreamBadgeSettings> = flowOf(StreamBadgeSettings(rules = fixtureBadgeRules)),
        arguments: Map<String, String> = mapOf("profileId" to "1", "videoId" to "fixture",
            "contentType" to "movie", "title" to "Fixture", "manualSelection" to "true")
    ) {
        private val context = mockk<Context>(relaxed = true) {
            every { getString(R.string.stream_error_fetch_failed) } returns "Unable to fetch sources"
        }
        private val debridStore = mockk<DebridSettingsDataStore>(relaxed = true) {
            every { settings } returns debridSettings
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileSelectionRevision } returns 1L
            every { activeCredentialRevision } answers { credentialRevision.get() }
        }
        private val playerStore = mockk<PlayerSettingsDataStore> {
            every { playerSettings } returns playerSettingsFlow
        }
        private val linkCache = mockk<StreamLinkCacheDataStore>(relaxed = true) {
            coEvery { getValid(any(), any()) } returns null
        }
        private val badgeStore = mockk<StreamBadgeSettingsDataStore> {
            every { settings } returns badgeSettingsFlow
        }
        private val torrentStore = mockk<TorrentSettings>(relaxed = true)
        private val party = mockk<PartyRepository> {
            every { state } returns MutableStateFlow(PartyUiState())
            every { sharedStream } returns MutableStateFlow(null)
        }
        private val watchProgress = mockk<WatchProgressRepository> {
            every { getProgress(any(), any()) } returns flowOf(null)
            every { getEpisodeProgress(any(), any(), any(), any()) } returns flowOf(null)
        }
        private val addons = mockk<AddonRepository> {
            every { getInstalledAddons() } returns flowOf(emptyList())
        }
        private val plugins = mockk<PluginManager> {
            every { pluginsEnabled } returns flowOf(false)
        }
        private val meta = mockk<MetaRepository> {
            every { getMetaFromAllAddons(any(), any()) } returns flowOf(NetworkResult.Error("No metadata"))
        }
        private val serverStreams = mockk<ServerStreams>(relaxed = true)
        private val presentation = presentationOverride ?: mockk<DebridStreamPresentation> {
            every { rankAll(any(), any(), any(), any()) } answers { firstArg() }
        }
        val vm = StreamScreenViewModel(context, repository, addons, plugins, meta, playerStore,
            linkCache, badgePresentation, badgeStore, mockk(relaxed = true), torrentStore,
            watchProgress, mockk(relaxed = true), mockk(relaxed = true), preparer,
            presentation, mockk(relaxed = true), mockk(relaxed = true), debridStore,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), serverStreams, mockk(relaxed = true), party,
            mockk(relaxed = true), SavedStateHandle(arguments))
        private val models = ViewModelStore().apply { put("fixture", vm) }

        suspend fun close() {
            val owner = vm.viewModelScope.coroutineContext.job
            vm.cancelStreamsLoad()
            models.clear()
            owner.join()
        }
    }

    private fun source() = Stream("Recovered source", null, null, "https://fixture.invalid/video.mkv",
        null, null, null, null, null, "Fixture", null)

    private fun badgeJob(vm: StreamScreenViewModel) =
        StreamScreenViewModel::class.java.getDeclaredField("streamBadgePresentationJob")
            .apply { isAccessible = true }.get(vm) as? Job

    private suspend fun awaitBadgeJob(vm: StreamScreenViewModel) = withContext(Dispatchers.Default) {
        withTimeout(5_000) { badgeJob(vm)?.join() }
    }

    private fun badgePresentation(matched: AtomicInteger, releaseMatching: CountDownLatch? = null,
        started: CountDownLatch? = null): StreamBadgePresentation {
        fun applyFixture(groups: List<AddonStreams>) = groups.map { group -> group.copy(streams = group.streams.map { stream ->
            started?.countDown()
            check(releaseMatching?.await(5, TimeUnit.SECONDS) != false)
            matched.incrementAndGet()
            val name = stream.behaviorHints?.filename?.substringBefore('.') ?: "Matched"
            stream.copy(badges = stream.badges + StreamBadge(name, tagStyle = "fixture-import"))
        }) }
        val presentation = mockk<StreamBadgePresentation>(relaxed = true)
        coEvery { presentation.hasActiveFilters() } returns true
        every { presentation.hasActiveFilters(any()) } returns true
        coEvery { presentation.apply(any()) } coAnswers { applyFixture(firstArg()) }
        every { presentation.apply(any(), any()) } answers { applyFixture(firstArg()) }
        return presentation
    }

    companion object {
        private val fixtureBadgeRules = StreamBadgeRules(listOf(StreamBadgeImport("fixture", listOf(
            StreamBadgeFilter(name = "Matched", pattern = ".")))))
    }
}
