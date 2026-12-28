package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.R
import com.nuvio.tv.core.debrid.DebridProviders
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.DebridStreamFormatter
import com.nuvio.tv.core.debrid.DebridStreamTemplateEngine
import com.nuvio.tv.core.debrid.LocalDebridAvailabilityService
import com.nuvio.tv.core.debrid.LocalDebridService
import com.nuvio.tv.core.debrid.LocalDebridCachedItem
import com.nuvio.tv.core.express.ExpressAddonAdapter
import com.nuvio.tv.core.express.ExpressSearchReport
import com.nuvio.tv.core.express.ExpressSearchUpdate
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.mapper.toDomain
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.data.mediaserver.ServerRepository
import com.nuvio.tv.data.mediaserver.MemoryServerPersistence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import com.nuvio.tv.data.remote.api.AddonApi
import com.nuvio.tv.data.remote.dto.BehaviorHintsDto
import com.nuvio.tv.data.remote.dto.MetaDto
import com.nuvio.tv.data.remote.dto.MetaResponseDto
import com.nuvio.tv.data.remote.dto.VideoDto
import com.nuvio.tv.data.remote.dto.StreamClientResolveDto
import com.nuvio.tv.data.remote.dto.StreamDto
import com.nuvio.tv.data.remote.dto.StreamResponseDto
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.DebridStreamMinimumQuality
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamResolution
import com.nuvio.tv.domain.model.DebridStreamSortCriterion
import com.nuvio.tv.domain.model.DebridStreamSortMode
import com.nuvio.tv.domain.model.StreamAvailabilityScope
import com.nuvio.tv.domain.model.LocalScraperResult
import com.nuvio.tv.domain.model.PluginRepository
import com.nuvio.tv.domain.model.RepositoryType
import com.nuvio.tv.domain.model.ScraperInfo
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.SourceProviderOutcome
import com.nuvio.tv.domain.model.SourceProviderStatus
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.SourceConfigurationChangedException
import java.io.IOException
import okhttp3.ResponseBody.Companion.toResponseBody
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import com.nuvio.tv.domain.repository.AddonRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Test
import retrofit2.Response

class StreamRepositoryPluginIsolationTest {
    @Test
    fun `clean Express no matches cannot hide another addons error or prevent recovery on reopen`() = runBlocking {
        val expressAddon = compatibleAddon().copy(id = "empty-express", name = "Empty Express", displayName = "Empty Express")
        val express = mockk<ExpressAddonAdapter>()
        val expressSearches = AtomicInteger()
        every { express.isExpress(any()) } answers { firstArg<Addon>().id == expressAddon.id }
        every { express.searchProgressively(any(), any()) } returns flow {
            expressSearches.incrementAndGet()
            emit(ExpressSearchUpdate(emptyList(), ExpressSearchReport(1, 1, 0, 0, 0, 0, false, complete = true)))
        }
        val context = mockk<Context>(relaxed = true)
        every { context.getString(R.string.error_stream_tried_issues, any(), any(), any(), any()) } answers {
            secondArg<Array<Any>>().last().toString()
        }
        val h = newHarness(emptyList(), express, context = context)
        every { h.addonRepository.getInstalledAddons() } returns flowOf(listOf(compatibleAddon(), expressAddon))
        val regularSearches = AtomicInteger()
        coEvery { h.api.getStreams(any()) } coAnswers {
            if (regularSearches.incrementAndGet() == 1) throw IOException("Synthetic regular addon unavailable")
            Response.success(StreamResponseDto(streams = listOf(
                StreamDto(name = "Recovered regular source", url = "https://stream.example/recovered.m3u8"))))
        }

        val failed = h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList().last()
        val failureGroups = (failed as NetworkResult.Success).data
        assertEquals(1, failureGroups.sumOf { it.searchDiagnostics?.retryableProviderCount() ?: 0 })
        assertTrue(failureGroups.all { it.streams.isEmpty() })
        assertNull(h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338"))
        assertEquals(1, regularSearches.get())
        assertEquals(1, expressSearches.get())

        val reopened = h.completedStreams()
        assertEquals(listOf("Recovered regular source"), reopened.flatMap { it.streams }.map { it.name })
        assertEquals(2, regularSearches.get())
        assertEquals(2, expressSearches.get())
    }

    @Test
    fun `late provider rows survive a collector leaving and rejoining with new display preferences`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        val requests = AtomicInteger()
        val releaseLateRows = CompletableDeferred<Unit>()
        val lateRowsProduced = CompletableDeferred<Unit>()
        val finishProvider = CompletableDeferred<Unit>()
        val low = syntheticStream("Low", 'a').copy(title = "Movie.720p.WEB-DL.mkv")
        val high = syntheticStream("High", 'b').copy(title = "Movie.2160p.WEB-DL.mkv")
        every { express.searchProgressively(any(), any()) } returns flow {
            requests.incrementAndGet()
            emit(ExpressSearchUpdate(listOf(low), ExpressSearchReport(3, 1, 0, 0, 0, 1, false, complete = false)))
            releaseLateRows.await()
            emit(ExpressSearchUpdate(listOf(low, high), ExpressSearchReport(3, 2, 0, 0, 0, 2, false, complete = false)))
            lateRowsProduced.complete(Unit)
            finishProvider.await()
            emit(ExpressSearchUpdate(listOf(low, high), ExpressSearchReport(3, 3, 0, 0, 0, 2, false, complete = true)))
        }
        val h = newHarness(emptyList(), express, nativeAvailability = true, realPresentation = true)
        coEvery { h.backend.checkCached(any(), any()) } returns mapOf(
            "a".repeat(40) to LocalDebridCachedItem("Movie.720p.WEB-DL.mkv", 123L),
            "b".repeat(40) to LocalDebridCachedItem("Movie.2160p.WEB-DL.mkv", 456L))
        h.settings.value = h.settings.value.copy(streamNameTemplate = "Before {stream.resolution}")
        try {
            val initial = withTimeout(2_000) {
                h.repository.getStreamsFromAllAddons("movie", "tt1341338").first { result ->
                    result is NetworkResult.Success && result.data.single().streams.any { it.name == "Before 720p" }
                }
            } as NetworkResult.Success
            assertEquals(listOf("Before 720p"), initial.data.single().streams.map { it.name })
            h.settings.value = h.settings.value.copy(streamNameTemplate = "Latest {stream.resolution}",
                streamPreferences = DebridStreamPreferences(requiredResolutions = listOf(DebridStreamResolution.P2160)))
            releaseLateRows.complete(Unit)
            withTimeout(2_000) { lateRowsProduced.await() }
            assertEquals(1, requests.get())
            val updates = Channel<AddonStreams>(Channel.UNLIMITED)
            val seen = mutableListOf<AddonStreams>()
            val resumedObservation = async {
                h.repository.getStreamsFromAllAddons("movie", "tt1341338").collect { result ->
                    if (result is NetworkResult.Success) {
                        seen += result.data.single()
                        updates.send(result.data.single())
                    }
                }
            }
            try {
                val resumed = updates.awaitProgress(2)
                assertEquals(listOf("Latest 2160p"), resumed.streams.map { it.name })
                assertEquals(1, resumed.hiddenByPreferencesCount)
                assertEquals(false, resumed.searchDiagnostics?.complete)
                assertTrue(finishProvider.isActive)
                assertEquals(1, requests.get())
                finishProvider.complete(Unit)
                withTimeout(2_000) { resumedObservation.await() }
                assertEquals(listOf("Latest 2160p"), seen.last().streams.map { it.name })
                assertEquals(1, seen.last().hiddenByPreferencesCount)
                assertEquals(true, seen.last().searchDiagnostics?.complete)
                assertEquals(3, seen.last().searchDiagnostics?.completed)
                assertEquals(1, requests.get())
            } finally { resumedObservation.cancel() }
        } finally {
            releaseLateRows.complete(Unit)
            finishProvider.complete(Unit)
        }
    }

    @Test
    fun `retry account epoch and addon changes each start a fresh provider search`() = runBlocking {
        val h = newHarness(emptyList())
        val requests = AtomicInteger()
        coEvery { h.api.getStreams(any()) } coAnswers {
            val attempt = requests.incrementAndGet()
            Response.success(StreamResponseDto(streams = listOf(
                StreamDto(name = "Attempt $attempt", url = "https://stream.example/$attempt.m3u8"))))
        }
        assertEquals("Attempt 1", h.completedStreams().single().streams.single().name)
        h.settings.value = h.settings.value.copy(streamNameTemplate = "New display template")
        assertEquals("Attempt 2", h.completedStreams(forceRefresh = true).single().streams.single().name)
        assertEquals("Attempt 2", h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338")
            ?.single()?.streams?.single()?.name)
        assertEquals(2, requests.get())

        h.credentialRevision.incrementAndGet()
        assertNull(h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338"))
        assertEquals("Attempt 3", h.completedStreams().single().streams.single().name)
        h.settings.value = h.settings.value.copy(preferredResolverProviderId = DebridProviders.TORBOX_ID)
        assertEquals("Attempt 4", h.completedStreams().single().streams.single().name)

        val otherAddon = compatibleAddon().copy(id = "other-addon", name = "Other Addon",
            displayName = "Other Addon", baseUrl = "https://other-addon.example")
        every { h.addonRepository.getInstalledAddons() } returns flowOf(listOf(otherAddon))
        val changedProvider = h.completedStreams().single()
        assertEquals("Other Addon", changedProvider.addonName)
        assertEquals("Attempt 5", changedProvider.streams.single().name)
        assertEquals(5, requests.get())
    }

    @Test
    fun `a display edit during formatting cannot publish the old presentation`() = runBlocking {
        val h = newHarness(emptyList())
        val finishAvailability = CompletableDeferred<Unit>()
        coEvery { h.availability.annotateCachedAvailability(any(), any(), any(), any()) } coAnswers {
            finishAvailability.await()
            firstArg<List<AddonStreams>>()
        }
        every { h.presentation.apply(any(), any<DebridSettings>(), any(), any()) } answers {
            h.settings.value = h.settings.value.copy(streamNameTemplate = "Latest")
            firstArg<List<AddonStreams>>().map { group ->
                group.copy(streams = group.streams.map { it.copy(name = "Obsolete") })
            }
        }
        val published = mutableListOf<List<AddonStreams>>()
        try {
            h.repository.getStreamsFromAllAddons("movie", "tt1341338").collect { result ->
                if (result is NetworkResult.Success) {
                    published += result.data
                    finishAvailability.complete(Unit)
                }
            }
            fail("Expected the outdated presentation to be cancelled")
        } catch (_: CancellationException) { }
        finally { finishAvailability.complete(Unit) }
        assertTrue("No success can escape from the stale formatting pass", published.isEmpty())
    }

    @Test
    fun `a display edit during cached formatting cannot return the old presentation`() = runBlocking {
        val h = newHarness(emptyList())
        h.completedStreams()
        every { h.presentation.apply(any(), any<DebridSettings>(), any(), any()) } answers {
            h.settings.value = h.settings.value.copy(streamDescriptionTemplate = "Latest")
            firstArg<List<AddonStreams>>()
        }
        try {
            h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338")
            fail("Expected the outdated cached presentation to be cancelled")
        } catch (_: CancellationException) { }
        coVerify(exactly = 1) { h.api.getStreams(any()) }
    }

    @Test
    fun `completed provider search is reused for sorting filtering templates and cached peek`() = runBlocking {
        val h = newHarness(emptyList(), nativeAvailability = true, realPresentation = true)
        coEvery { h.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = listOf(
            StreamDto(title = "Movie.720p.WEB-DL.mkv", infoHash = "a".repeat(40)),
            StreamDto(title = "Movie.2160p.WEB-DL.mkv", infoHash = "b".repeat(40)))))
        coEvery { h.backend.checkCached(any(), any()) } returns mapOf(
            "a".repeat(40) to LocalDebridCachedItem("Movie.720p.WEB-DL.mkv", 123L),
            "b".repeat(40) to LocalDebridCachedItem("Movie.2160p.WEB-DL.mkv", 456L))
        h.settings.value = h.settings.value.copy(streamNameTemplate = "Before {stream.resolution}")

        val initial = h.completedStreams().single()
        assertEquals(listOf("Before 720p", "Before 2160p"), initial.streams.map { it.name })
        assertEquals(0, initial.hiddenByPreferencesCount)

        h.settings.value = h.settings.value.copy(
            streamNameTemplate = "Sorted {stream.resolution}",
            streamDescriptionTemplate = "New description {stream.resolution}",
            streamPreferences = DebridStreamPreferences(sortCriteria = listOf(DebridStreamSortCriterion())))
        val sorted = h.completedStreams().single()
        assertEquals(listOf("Sorted 2160p", "Sorted 720p"), sorted.streams.map { it.name })
        assertEquals(listOf("New description 2160p", "New description 720p"), sorted.streams.map { it.description })
        coVerify(exactly = 1) { h.api.getStreams(any()) }

        h.settings.value = h.settings.value.copy(streamPreferences = DebridStreamPreferences(
            requiredResolutions = listOf(DebridStreamResolution.P2160)))
        val filtered = h.completedStreams().single()
        assertEquals(listOf("Sorted 2160p"), filtered.streams.map { it.name })
        assertEquals(1, filtered.hiddenByPreferencesCount)
        coVerify(exactly = 1) { h.api.getStreams(any()) }

        h.settings.value = h.settings.value.copy(streamPreferences = DebridStreamPreferences(),
            streamSortMode = DebridStreamSortMode.QUALITY_DESC,
            streamMinimumQuality = DebridStreamMinimumQuality.P1080)
        val legacyPreferences = h.completedStreams().single()
        assertEquals(listOf("Sorted 2160p"), legacyPreferences.streams.map { it.name })
        assertEquals(1, legacyPreferences.hiddenByPreferencesCount)
        coVerify(exactly = 1) { h.api.getStreams(any()) }

        h.settings.value = h.settings.value.copy(streamNameTemplate = "Restored {stream.resolution}",
            streamSortMode = DebridStreamSortMode.DEFAULT, streamMinimumQuality = DebridStreamMinimumQuality.ANY,
            streamPreferences = DebridStreamPreferences())
        val peek = h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338")!!.single()
        assertEquals(listOf("Restored 720p", "Restored 2160p"), peek.streams.map { it.name })
        assertEquals(0, peek.hiddenByPreferencesCount)
        coVerify(exactly = 1) { h.api.getStreams(any()) }
    }

    @Test
    fun `ten progress-only updates share one availability pass and late callbacks retain latest diagnostics`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        val providerUpdates = Channel<ExpressSearchUpdate>(Channel.UNLIMITED)
        every { express.searchProgressively(any(), any()) } returns flow {
            for (update in providerUpdates) emit(update)
        }
        val h = newHarness(emptyList(), express)
        coEvery { h.availability.markChecking(any(), any(), any()) } coAnswers {
            firstArg<List<AddonStreams>>().withCacheState(StreamDebridCacheState.CHECKING)
        }
        val entered = CompletableDeferred<Unit>()
        val bulkRelease = CompletableDeferred<Unit>()
        val finalRelease = CompletableDeferred<Unit>()
        val cancelled = AtomicInteger()
        val passes = AtomicInteger()
        coEvery { h.availability.annotateCachedAvailability(any(), any(), any(), any()) } coAnswers {
            passes.incrementAndGet()
            val captured = firstArg<List<AddonStreams>>()
            val onBulkReady = arg<suspend (List<AddonStreams>) -> Unit>(3)
            entered.complete(Unit)
            try {
                bulkRelease.await()
                onBulkReady(captured.withCacheState(StreamDebridCacheState.CACHED))
                finalRelease.await()
                captured.withCacheState(StreamDebridCacheState.CACHED).map { group ->
                    group.copy(streams = group.streams.map { stream ->
                        stream.copy(debridCacheStatus = stream.debridCacheStatus?.copy(cachedName = "library-file.mkv"))
                    })
                }
            } catch (error: CancellationException) {
                cancelled.incrementAndGet()
                throw error
            }
        }
        val updates = Channel<AddonStreams>(Channel.UNLIMITED)
        val seen = mutableListOf<AddonStreams>()
        val observed = async {
            h.repository.getStreamsFromAllAddons("movie", "tt1341338").collect { result ->
                if (result is NetworkResult.Success) {
                    seen += result.data.single()
                    updates.send(result.data.single())
                }
            }
        }
        val stream = syntheticStream("First", 'a')
        fun providerUpdate(completed: Int, complete: Boolean = false) = ExpressSearchUpdate(
            listOf(stream), ExpressSearchReport(11, completed, 0, 0, 0, 1, false, complete = complete))
        try {
            providerUpdates.send(providerUpdate(0))
            withTimeout(2_000) { entered.await() }
            repeat(10) { index ->
                providerUpdates.send(providerUpdate(index + 1))
                val progress = updates.awaitProgress(index + 1)
                assertEquals(StreamDebridCacheState.CHECKING, progress.streams.single().debridCacheStatus?.state)
            }
            assertEquals("Progress must not restart the delayed lookup", 1, passes.get())
            assertEquals(0, cancelled.get())
            assertTrue(bulkRelease.isActive)

            bulkRelease.complete(Unit)
            val bulk = withTimeout(2_000) {
                var result = updates.receive()
                while (result.streams.single().debridCacheStatus?.state != StreamDebridCacheState.CACHED) {
                    result = updates.receive()
                }
                result
            }
            assertEquals(10, bulk.searchDiagnostics?.completed)
            assertEquals(false, bulk.searchDiagnostics?.complete)
            assertTrue(finalRelease.isActive)

            providerUpdates.send(providerUpdate(11, complete = true))
            providerUpdates.close()
            val complete = updates.awaitProgress(11)
            assertEquals(true, complete.searchDiagnostics?.complete)
            assertEquals(StreamDebridCacheState.CACHED, complete.streams.single().debridCacheStatus?.state)
            finalRelease.complete(Unit)
            withTimeout(2_000) { observed.await() }
            val final = seen.last()
            assertEquals(11, final.searchDiagnostics?.completed)
            assertEquals(true, final.searchDiagnostics?.complete)
            assertEquals(StreamDebridCacheState.CACHED, final.streams.single().debridCacheStatus?.state)
            assertEquals("library-file.mkv", final.streams.single().debridCacheStatus?.cachedName)
            assertEquals(1, passes.get())
            assertEquals(0, cancelled.get())
        } finally {
            bulkRelease.complete(Unit)
            finalRelease.complete(Unit)
            providerUpdates.close()
            observed.cancel()
        }
    }

    @Test
    fun `provider progress after completed availability preserves the cached verdict without another pass`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        val providerUpdates = Channel<ExpressSearchUpdate>(Channel.UNLIMITED)
        every { express.searchProgressively(any(), any()) } returns flow {
            for (update in providerUpdates) emit(update)
        }
        val h = newHarness(emptyList(), express)
        coEvery { h.availability.markChecking(any(), any(), any()) } coAnswers {
            firstArg<List<AddonStreams>>().withCacheState(StreamDebridCacheState.CHECKING)
        }
        val passes = AtomicInteger()
        coEvery { h.availability.annotateCachedAvailability(any(), any(), any(), any()) } coAnswers {
            passes.incrementAndGet()
            firstArg<List<AddonStreams>>().withCacheState(StreamDebridCacheState.CACHED)
        }
        val updates = Channel<AddonStreams>(Channel.UNLIMITED)
        val seen = mutableListOf<AddonStreams>()
        val observed = async {
            h.repository.getStreamsFromAllAddons("movie", "tt1341338").collect { result ->
                if (result is NetworkResult.Success) {
                    seen += result.data.single()
                    updates.send(result.data.single())
                }
            }
        }
        val stream = syntheticStream("First", 'a')
        try {
            providerUpdates.send(ExpressSearchUpdate(listOf(stream),
                ExpressSearchReport(2, 1, 0, 0, 0, 1, false, complete = false)))
            withTimeout(2_000) {
                while (updates.receive().streams.single().debridCacheStatus?.state != StreamDebridCacheState.CACHED) Unit
            }
            val firstCachedIndex = seen.lastIndex
            providerUpdates.send(ExpressSearchUpdate(listOf(stream),
                ExpressSearchReport(2, 2, 0, 0, 0, 1, false, complete = true)))
            providerUpdates.close()
            withTimeout(2_000) { observed.await() }
            assertEquals(1, passes.get())
            assertTrue(seen.drop(firstCachedIndex).all {
                it.streams.single().debridCacheStatus?.state == StreamDebridCacheState.CACHED
            })
            assertEquals(2, seen.last().searchDiagnostics?.completed)
            assertEquals(true, seen.last().searchDiagnostics?.complete)
        } finally {
            providerUpdates.close()
            observed.cancel()
        }
    }

    @Test
    fun `an empty addon progress group cannot restart another addons availability lookup`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        val emptyAddon = compatibleAddon().copy(id = "empty-express", name = "Empty Express", displayName = "Empty Express")
        every { express.isExpress(any()) } answers { firstArg<Addon>().id == emptyAddon.id }
        val publishEmpty = CompletableDeferred<Unit>()
        val finishProvider = CompletableDeferred<Unit>()
        every { express.searchProgressively(any(), any()) } returns flow {
            publishEmpty.await()
            emit(ExpressSearchUpdate(emptyList(), ExpressSearchReport(2, 1, 0, 0, 0, 0, false, complete = false)))
            finishProvider.await()
            emit(ExpressSearchUpdate(emptyList(), ExpressSearchReport(2, 2, 0, 0, 0, 0, false, complete = true)))
        }
        val h = newHarness(emptyList(), express)
        every { h.addonRepository.getInstalledAddons() } returns flowOf(listOf(compatibleAddon(), emptyAddon))
        coEvery { h.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = listOf(
            StreamDto(name = "Native candidate", infoHash = HASH))))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val passes = AtomicInteger()
        coEvery { h.availability.markChecking(any(), any(), any()) } coAnswers {
            firstArg<List<AddonStreams>>().withCacheState(StreamDebridCacheState.CHECKING)
        }
        coEvery { h.availability.annotateCachedAvailability(any(), any(), any(), any()) } coAnswers {
            passes.incrementAndGet()
            val captured = firstArg<List<AddonStreams>>()
            entered.complete(Unit)
            release.await()
            captured.withCacheState(StreamDebridCacheState.CACHED)
        }
        val emptyProgress = CompletableDeferred<List<AddonStreams>>()
        val cached = CompletableDeferred<List<AddonStreams>>()
        val seen = mutableListOf<List<AddonStreams>>()
        val observed = async {
            h.repository.getStreamsFromAllAddons("movie", "tt1341338").collect { result ->
                if (result is NetworkResult.Success) {
                    seen += result.data
                    if (result.data.any { it.addonName == "Empty Express" && it.searchDiagnostics?.completed == 1 }) emptyProgress.complete(result.data)
                    if (result.data.flatMap { it.streams }.any { it.debridCacheStatus?.state == StreamDebridCacheState.CACHED }) {
                        cached.complete(result.data)
                    }
                }
            }
        }
        try {
            withTimeout(2_000) { entered.await() }
            publishEmpty.complete(Unit)
            val progress = withTimeout(2_000) { emptyProgress.await() }
            assertEquals(listOf("Fast Addon", "Empty Express"), progress.map { it.addonName })
            assertEquals(1, progress.last().searchDiagnostics?.completed)
            assertTrue(progress.last().streams.isEmpty())
            assertEquals(1, passes.get())
            assertTrue(release.isActive)
            release.complete(Unit)
            val annotated = withTimeout(2_000) { cached.await() }
            assertEquals(1, annotated.last().searchDiagnostics?.completed)
            assertTrue(annotated.last().streams.isEmpty())
            finishProvider.complete(Unit)
            withTimeout(2_000) { observed.await() }
            assertEquals(true, seen.last().last().searchDiagnostics?.complete)
            assertEquals(1, passes.get())
        } finally {
            publishEmpty.complete(Unit)
            finishProvider.complete(Unit)
            release.complete(Unit)
            observed.cancel()
        }
    }

    @Test
    fun `provider progress clears an expired cached verdict without starting another lookup`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        val providerUpdates = Channel<ExpressSearchUpdate>(Channel.UNLIMITED)
        every { express.searchProgressively(any(), any()) } returns flow {
            for (update in providerUpdates) emit(update)
        }
        val h = newHarness(emptyList(), express, nativeAvailability = true)
        coEvery { h.backend.checkCached(any(), any()) } returns mapOf(
            "a".repeat(40) to LocalDebridCachedItem("movie.mkv", 123L))
        val cached = CompletableDeferred<Unit>()
        val seen = mutableListOf<AddonStreams>()
        val observed = async {
            h.repository.getStreamsFromAllAddons("movie", "tt1341338").collect { result ->
                if (result is NetworkResult.Success) {
                    val group = result.data.single()
                    seen += group
                    if (group.streams.single().debridCacheStatus?.state == StreamDebridCacheState.CACHED) {
                        cached.complete(Unit)
                    }
                }
            }
        }
        val stream = syntheticStream("First", 'a')
        try {
            providerUpdates.send(ExpressSearchUpdate(listOf(stream),
                ExpressSearchReport(2, 1, 0, 0, 0, 1, false, complete = false)))
            withTimeout(2_000) { cached.await() }
            h.now.addAndGet(30_000)
            providerUpdates.send(ExpressSearchUpdate(listOf(stream),
                ExpressSearchReport(2, 2, 0, 0, 0, 1, false, complete = true)))
            providerUpdates.close()
            withTimeout(2_000) { observed.await() }
            val complete = seen.filter { it.searchDiagnostics?.complete == true }
            assertTrue(complete.isNotEmpty())
            assertTrue(complete.all { it.streams.single().debridCacheStatus?.state == StreamDebridCacheState.UNKNOWN })
            assertTrue(complete.all { it.streams.single().debridCacheStatus?.cachedName == null })
            coVerify(exactly = 1) { h.backend.checkCached(any(), any()) }
        } finally {
            providerUpdates.close()
            observed.cancel()
        }
    }

    @Test
    fun `stale availability cancels the observed search while a provider remains pending`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        val providerRelease = CompletableDeferred<Unit>()
        val providerFinished = CompletableDeferred<Unit>()
        val initial = syntheticStream("First", 'a')
        every { express.searchProgressively(any(), any()) } returns flow {
            try {
                emit(ExpressSearchUpdate(listOf(initial), ExpressSearchReport(2, 1, 0, 0, 0, 1, false, complete = false)))
                providerRelease.await()
                emit(ExpressSearchUpdate(listOf(initial), ExpressSearchReport(2, 2, 0, 0, 0, 1, false, complete = true)))
            } finally { providerFinished.complete(Unit) }
        }
        val h = newHarness(emptyList(), express)
        val annotationEntered = CompletableDeferred<Unit>()
        val annotationRelease = CompletableDeferred<Unit>()
        coEvery { h.availability.annotateCachedAvailability(any(), any(), any(), any()) } coAnswers {
            annotationEntered.complete(Unit)
            annotationRelease.await()
            throw CancellationException("Synthetic stale captured service")
        }
        val observed = async { h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList() }
        try {
            withTimeout(2_000) { annotationEntered.await() }
            h.credentialRevision.incrementAndGet()
            annotationRelease.complete(Unit)
            try { withTimeout(2_000) { observed.await() }; fail("Expected whole observed search cancellation") }
            catch (error: CancellationException) {
                assertTrue(error is SourceConfigurationChangedException)
            }
            assertTrue(providerRelease.isActive)
        } finally {
            annotationRelease.complete(Unit)
            providerRelease.complete(Unit)
            withTimeout(2_000) { providerFinished.await() }
        }
    }

    @Test
    fun `superseded enrichment cancellation still allows the newer provider snapshot to finish`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        val nextSnapshot = CompletableDeferred<Unit>()
        val first = syntheticStream("First", 'a')
        val second = syntheticStream("Second", 'b')
        every { express.searchProgressively(any(), any()) } returns flow {
            emit(ExpressSearchUpdate(listOf(first), ExpressSearchReport(2, 1, 0, 0, 0, 1, false, complete = false)))
            nextSnapshot.await()
            emit(ExpressSearchUpdate(listOf(first, second), ExpressSearchReport(2, 2, 0, 0, 0, 2, false, complete = true)))
        }
        val h = newHarness(emptyList(), express)
        val entered = CompletableDeferred<Unit>()
        val firstCancelled = CompletableDeferred<Unit>()
        val neverComplete = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        coEvery { h.availability.annotateCachedAvailability(any(), any(), any(), any()) } coAnswers {
            if (calls.incrementAndGet() == 1) {
                entered.complete(Unit)
                try { neverComplete.await() } finally { firstCancelled.complete(Unit) }
            }
            firstArg<List<AddonStreams>>()
        }
        val observed = async { h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList() }
        withTimeout(2_000) { entered.await() }
        nextSnapshot.complete(Unit)
        val results = withTimeout(2_000) { observed.await() }
        assertTrue(firstCancelled.isCompleted)
        val final = results.last() as NetworkResult.Success
        assertEquals(2, final.data.single().streams.size)
        assertEquals(true, final.data.single().searchDiagnostics?.complete)
    }

    @Test
    fun `negative availability cannot erase raw candidates from a reused source search`() = runBlocking {
        val h = nativeCacheHarness()
        coEvery { h.backend.checkCached(any(), any()) } returns emptyMap()
        val first = h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList().last() as NetworkResult.Success
        assertTrue(first.data.single().streams.isEmpty())
        h.now.addAndGet(10_000)
        coEvery { h.backend.checkCached(any(), any()) } returns mapOf(HASH to LocalDebridCachedItem("movie.mkv", 123L))
        val second = h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList().last() as NetworkResult.Success
        assertEquals(1, second.data.single().streams.size)
        assertEquals(StreamDebridCacheState.CACHED, second.data.single().streams.single().debridCacheStatus?.state)
        coVerify(exactly = 1) { h.api.getStreams(any()) }
        coVerify(exactly = 2) { h.backend.checkCached(any(), any()) }
    }

    @Test
    fun `cached peek reuses fresh observations without refreshing expired ones`() = runBlocking {
        val h = nativeCacheHarness()
        coEvery { h.backend.checkCached(any(), any()) } returns mapOf(HASH to LocalDebridCachedItem("movie.mkv", 123L))
        h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList()
        val fresh = h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338")!!.single().streams.single()
        assertEquals(StreamDebridCacheState.CACHED, fresh.debridCacheStatus?.state)
        assertEquals("movie.mkv", fresh.debridCacheStatus?.cachedName)

        h.now.addAndGet(30_000)
        val expired = h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338")!!.single().streams.single()
        assertEquals(StreamDebridCacheState.UNKNOWN, expired.debridCacheStatus?.state)
        assertNull(expired.debridCacheStatus?.cachedName)
        coVerify(exactly = 1) { h.api.getStreams(any()) }
        coVerify(exactly = 1) { h.backend.checkCached(any(), any()) }
        h.credentialRevision.incrementAndGet()
        assertNull(h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338"))
        coVerify(exactly = 1) { h.backend.checkCached(any(), any()) }
    }

    @Test
    fun `cached peek never returns an observation after its captured account epoch changes`() = runBlocking {
        val h = nativeCacheHarness()
        coEvery { h.backend.checkCached(any(), any()) } returns mapOf(HASH to LocalDebridCachedItem("old-account.mkv", 123L))
        h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { h.debridSettingsDataStore.credentialForProfile(1, DebridProviders.TORBOX_ID) } coAnswers {
            entered.complete(Unit)
            release.await()
            "synthetic-tb"
        }
        val cached = async { h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338") }
        withTimeout(2_000) { entered.await() }
        h.credentialRevision.incrementAndGet()
        release.complete(Unit)
        try { cached.await(); fail("Expected stale cached observation cancellation") }
        catch (_: CancellationException) { }
        coVerify(exactly = 1) { h.backend.checkCached(any(), any()) }
    }

    @Test
    fun `admitted addon rows are published before slow availability and next addon stays progressive`() = runBlocking {
        val harness = newHarness(emptyList())
        val second = compatibleAddon().copy(id = "second", name = "Second Addon", displayName = "Second Addon", baseUrl = "https://second.example")
        every { harness.addonRepository.getInstalledAddons() } returns flowOf(listOf(compatibleAddon(), second))
        coEvery { harness.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = listOf(
            StreamDto(name = "Native candidate", infoHash = HASH))))
        val cacheCheck = CompletableDeferred<Unit>()
        coEvery { harness.availability.annotateCachedAvailability(any(), any(), any(), any()) } coAnswers {
            cacheCheck.await()
            firstArg<List<AddonStreams>>()
        }
        try {
            val result = withTimeout(2_000) {
                harness.repository.getStreamsFromAllAddons("movie", "tt1341338")
                    .first { it is NetworkResult.Success && it.data.size == 2 }
            } as NetworkResult.Success
            assertEquals(setOf("Fast Addon", "Second Addon"), result.data.map { it.addonName }.toSet())
            assertTrue(cacheCheck.isActive)
        } finally { cacheCheck.complete(Unit) }
    }

    @Test
    fun `Express admission is delivered before its provider search finishes and carries request diagnostics`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        val finishSearch = CompletableDeferred<Unit>()
        val stream = Stream("First source", "Show", description = null, url = null, ytId = null, infoHash = "a".repeat(40),
            fileIdx = null, externalUrl = null, behaviorHints = null, addonName = "Provider", addonLogo = null)
        every { express.searchProgressively(any(), any()) } returns flow {
            emit(ExpressSearchUpdate(listOf(stream), ExpressSearchReport(2, 1, 0, 0, 0, 1, false, complete = false)))
            finishSearch.await()
            emit(ExpressSearchUpdate(listOf(stream), ExpressSearchReport(2, 2, 0, 0, 0, 1, false, complete = true)))
        }
        val harness = newHarness(emptyList(), express)
        try {
            val result = withTimeout(2_000) {
                harness.repository.getStreamsFromAllAddons("movie", "tt1341338")
                    .first { it is NetworkResult.Success && it.data.any { group -> group.streams.isNotEmpty() } }
            } as NetworkResult.Success
            assertEquals(1, result.data.single().streams.size)
            assertEquals(false, result.data.single().searchDiagnostics?.complete)
            assertTrue(finishSearch.isActive)
        } finally { finishSearch.complete(Unit) }
    }

    @Test
    fun `addon results arrive while plugin TMDB lookup is pending`() = runBlocking {
        val harness = newHarness(listOf(compatibleScraper()))
        val tmdbResult = CompletableDeferred<String?>()
        coEvery { harness.tmdbService.ensureTmdbId("tt1341338", "movie") } coAnswers {
            tmdbResult.await()
        }

        val result = withTimeout(1_000) {
            harness.repository.getStreamsFromAllAddons(
                type = "movie",
                videoId = "tt1341338",
                season = null,
                episode = null
            ).first { it is NetworkResult.Success }
        }

        val groups = (result as NetworkResult.Success).data
        assertEquals(listOf("Fast Addon"), groups.map { it.addonName })
        assertEquals(1, groups.single().streams.size)
        assertTrue(tmdbResult.isActive)
        coVerify(exactly = 1) { harness.api.getStreams(any()) }
        tmdbResult.complete(null)
        Unit
    }

    @Test
    fun `TMDB lookup is skipped when no compatible plugin is enabled`() = runTest {
        val harness = newHarness(emptyList())

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null
        ).toList()

        assertTrue(results.last() is NetworkResult.Success)
        coVerify(exactly = 0) { harness.tmdbService.ensureTmdbId(any(), any()) }
        coVerify(exactly = 1) { harness.api.getStreams(any()) }
    }

    /**
     * The stream path must read addon display info from the installed [Addon] it was given, not
     * refetch the manifest. fetchAddon is deliberately left stubbed on the harness so this asserts
     * the call is available and still not made, rather than merely un-stubbed.
     */
    @Test
    fun `stream lookup issues no manifest request`() = runTest {
        val harness = newHarness(emptyList())

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null
        ).toList()

        val success = results.last() as NetworkResult.Success
        assertEquals(listOf("Fast Addon"), success.data.map { it.addonName })
        // Pins the URL too: the regression is not merely "one call happened", it is that the
        // stream request is the only request, built from the addon's own baseUrl.
        coVerify(exactly = 1) { harness.api.getStreams("https://addon.example/stream/movie/tt1341338.json") }
        coVerify(exactly = 0) { harness.addonRepository.fetchAddon(any()) }
    }

    @Test
    fun `streams carry the installed addon name and logo`() = runTest {
        val harness = newHarness(emptyList())

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie",
            videoId = "tt1341338",
            season = null,
            episode = null
        ).toList()

        val success = results.last() as NetworkResult.Success
        val groups = success.data
        assertEquals(listOf("Fast Addon"), groups.map { it.addonName })
        assertEquals(listOf(ADDON_LOGO), groups.map { it.addonLogo })
        assertEquals("568b32bf03991cf0ec6e8f5046d66f907a456c8e667d7e98f2ab535f6fda14bd", groups.single().sourceId)
        assertEquals(groups.single().sourceId, groups.single().searchDiagnostics!!.providerOutcomes.single().providerId)
        assertTrue(groups.single().streams.all { it.addonName == "Fast Addon" })
        assertTrue(groups.single().streams.all { it.addonLogo == ADDON_LOGO })
        coVerify(exactly = 0) { harness.addonRepository.fetchAddon(any()) }
    }

    @Test
    fun `repository grouping preserves each plugin provider name`() = runTest {
        assertPluginProviderNames(groupByRepository = true)
    }

    @Test
    fun `ungrouped plugins retain their existing group names`() = runTest {
        assertPluginProviderNames(groupByRepository = false)
    }

    private suspend fun assertPluginProviderNames(groupByRepository: Boolean) {
        val scrapers = listOf(
            compatibleScraper().copy(id = "first", name = "First provider"),
            compatibleScraper().copy(id = "second", name = "Second provider")
        )
        val harness = newHarness(scrapers)
        every { harness.pluginManager.groupStreamsByRepository } returns flowOf(groupByRepository)
        every { harness.pluginManager.repositories } returns flowOf(
            listOf(PluginRepository(id = "repo", name = "Repository", url = "https://repo.example"))
        )
        coEvery { harness.tmdbService.ensureTmdbId("tt1341338", "movie") } returns "123"
        every { harness.pluginManager.executeScrapersStreaming("123", "movie", null, null) } returns
            flowOf(*scrapers.map { scraper ->
                scraper to listOf(LocalScraperResult(
                    title = "Shared title",
                    url = "https://stream.example/${scraper.id}.m3u8"
                ))
            }.toTypedArray())

        val results = harness.repository.getStreamsFromAllAddons(
            type = "movie", videoId = "tt1341338", season = null, episode = null
        ).toList()
        val groups = (results.last() as NetworkResult.Success).data
        val pluginGroups = groups.filter { it.addonName != "Fast Addon" }
        assertEquals(
            if (groupByRepository) listOf("Repository") else scrapers.map { it.name },
            pluginGroups.map { it.addonName }
        )
        val streams = pluginGroups.flatMap { it.streams }
        assertEquals(scrapers.map { it.name }, streams.map { it.pluginSourceName })
        assertEquals(listOf("Shared title", "Shared title"), streams.map { it.title })
        assertTrue(streams.all { stream ->
            stream.addonName == if (groupByRepository) "Repository" else stream.pluginSourceName
        })
        assertTrue(groups.single { it.addonName == "Fast Addon" }.streams.all { it.pluginSourceName == null })
    }

    @Test fun `selective retry preserves same-name successes and authoritative empty addons`() = runBlocking {
        val h = newHarness(emptyList())
        val addons = listOf("one", "two", "empty", "failed").map { key ->
            compatibleAddon().copy(id = key, name = "Shared", displayName = "Shared", baseUrl = "https://$key.example")
        }
        every { h.addonRepository.getInstalledAddons() } returns flowOf(addons)
        val counts = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
        coEvery { h.api.getStreams(any()) } coAnswers {
            val host = firstArg<String>().substringAfter("https://").substringBefore('/')
            val count = counts.getOrPut(host) { AtomicInteger() }.incrementAndGet()
            when {
                host == "failed.example" && count == 1 -> Response.error(503, "temporary".toResponseBody())
                host == "empty.example" -> Response.success(StreamResponseDto(streams = emptyList()))
                else -> Response.success(StreamResponseDto(streams = listOf(StreamDto(name = host, url = "https://video.example/$host"))))
            }
        }
        val first = h.completedStreams()
        assertEquals(4, first.size)
        assertEquals(4, first.map { it.sourceId }.toSet().size)
        assertEquals(1, first.sumOf { it.searchDiagnostics?.retryableProviderCount() ?: 0 })
        val retained = first.flatMap { it.streams }.associateBy { it.stableKey() }
        val retried = (h.repository.retryFailedProviders("movie", "tt1341338").toList().last() as NetworkResult.Success).data
        assertEquals(4, retried.size)
        assertEquals(3, retried.flatMap { it.streams }.size)
        retained.forEach { (key, stream) -> assertEquals(stream, retried.flatMap { it.streams }.single { it.stableKey() == key }) }
        assertEquals(mapOf("one.example" to 1, "two.example" to 1, "empty.example" to 1, "failed.example" to 2),
            counts.mapValues { it.value.get() })
        assertEquals(0, retried.sumOf { it.searchDiagnostics?.retryableProviderCount() ?: 0 })
        h.repository.retryFailedProviders("movie", "tt1341338").toList()
        assertEquals(5, counts.values.sumOf { it.get() })
        h.completedStreams(forceRefresh = true)
        assertEquals(9, counts.values.sumOf { it.get() })
        coVerify(exactly = 0) { h.api.getInlineStreamMeta(any()) }
    }

    @Test fun `all failed search retains explicit retry but normal reopen requests providers again`() = runBlocking {
        val h = newHarness(emptyList())
        val attempts = AtomicInteger()
        coEvery { h.api.getStreams(any()) } coAnswers {
            if (attempts.incrementAndGet() < 3) Response.error(503, "temporary".toResponseBody())
            else Response.success(StreamResponseDto(streams = listOf(StreamDto(name = "Recovered", url = "https://video.example/recovered"))))
        }
        val first = h.completedStreams()
        assertEquals(SourceProviderStatus.TEMPORARY_FAILURE, first.single().searchDiagnostics!!.providerOutcomes.single().status)
        assertNull(h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338"))
        val repeated = (h.repository.retryFailedProviders("movie", "tt1341338").toList().last() as NetworkResult.Success).data
        assertEquals(2, attempts.get())
        assertEquals(1, repeated.single().searchDiagnostics!!.retryableProviderCount())
        assertNull(h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338"))
        assertEquals("Recovered", h.completedStreams().single().streams.single().name)
        assertEquals(3, attempts.get())
    }

    @Test fun `concurrent retry joins one provider operation and account failures are not retried`() = runBlocking {
        val h = newHarness(emptyList())
        val account = compatibleAddon().copy(id = "account", displayName = "Account", baseUrl = "https://account.example")
        every { h.addonRepository.getInstalledAddons() } returns flowOf(listOf(compatibleAddon(), account))
        val attempts = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { h.api.getStreams(any()) } coAnswers {
            if (firstArg<String>().contains("account.example")) Response.error(401, "account".toResponseBody())
            else if (attempts.incrementAndGet() == 1) Response.error(503, "temporary".toResponseBody())
            else {
                entered.complete(Unit); release.await()
                Response.success(StreamResponseDto(streams = listOf(StreamDto(name = "Recovered", url = "https://video.example/recovered"))))
            }
        }
        h.completedStreams()
        val a = async { h.repository.retryFailedProviders("movie", "tt1341338").toList() }
        withTimeout(2_000) { entered.await() }
        val b = async { h.repository.retryFailedProviders("movie", "tt1341338").toList() }
        release.complete(Unit)
        assertEquals((a.await().last() as NetworkResult.Success).data, (b.await().last() as NetworkResult.Success).data)
        assertEquals(2, attempts.get())
        coVerify(exactly = 1) { h.api.getStreams(match { it.contains("account.example") }) }
    }

    @Test fun `missing and changed-scope selective retries never fall back to full discovery`() = runBlocking {
        val h = newHarness(emptyList())
        val missing = h.repository.retryFailedProviders("movie", "tt1341338").toList().last() as NetworkResult.Error
        assertEquals(NetworkResult.SOURCE_SEARCH_SESSION_EXPIRED_CODE, missing.code)
        coVerify(exactly = 0) { h.api.getStreams(any()) }
        coEvery { h.api.getStreams(any()) } returns Response.error(503, "temporary".toResponseBody())
        h.completedStreams()
        h.credentialRevision.incrementAndGet()
        try { h.repository.retryFailedProviders("movie", "tt1341338").toList(); fail("Expected changed-source invalidation") }
        catch (_: SourceConfigurationChangedException) { }
        coVerify(exactly = 1) { h.api.getStreams(any()) }
    }

    @Test fun `addon replacement while retry is running rejects its late recovery`() = runBlocking {
        val h = newHarness(emptyList())
        val installed = MutableStateFlow(listOf(compatibleAddon()))
        every { h.addonRepository.getInstalledAddons() } returns installed
        val attempts = AtomicInteger()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery { h.api.getStreams(any()) } coAnswers {
            if (attempts.incrementAndGet() == 1) Response.error(503, "temporary".toResponseBody())
            else {
                entered.complete(Unit); release.await()
                Response.success(StreamResponseDto(streams = listOf(StreamDto(name = "Stale", url = "https://video.example/stale"))))
            }
        }
        h.completedStreams()
        val seen = mutableListOf<NetworkResult<List<AddonStreams>>>()
        val retry = async {
            try { h.repository.retryFailedProviders("movie", "tt1341338").toList(seen); null }
            catch (error: CancellationException) { error }
        }
        withTimeout(2_000) { entered.await() }
        installed.value = listOf(compatibleAddon().copy(baseUrl = "https://replacement.example"))
        release.complete(Unit)
        assertTrue(withTimeout(2_000) { retry.await() } is SourceConfigurationChangedException)
        assertTrue(seen.filterIsInstance<NetworkResult.Success<List<AddonStreams>>>().flatMap { it.data }
            .flatMap { it.streams }.none { it.name == "Stale" })
        assertEquals(2, attempts.get())
    }

    @Test fun `completed empty addon cannot mark search complete while another addon remains pending`() = runBlocking {
        val h = newHarness(emptyList())
        val slow = compatibleAddon().copy(id = "slow", displayName = "Slow", baseUrl = "https://slow.example")
        every { h.addonRepository.getInstalledAddons() } returns flowOf(listOf(compatibleAddon(), slow))
        val release = CompletableDeferred<Unit>()
        coEvery { h.api.getStreams(any()) } coAnswers {
            if (firstArg<String>().contains("slow.example")) {
                release.await()
                Response.success(StreamResponseDto(streams = listOf(StreamDto(name = "Late", url = "https://video.example/late"))))
            } else Response.success(StreamResponseDto(streams = emptyList()))
        }
        try {
            val first = withTimeout(2_000) { h.repository.getStreamsFromAllAddons("movie", "tt1341338")
                .first { it is NetworkResult.Success } } as NetworkResult.Success
            assertEquals(2, first.data.size)
            assertEquals(SourceProviderStatus.EMPTY, first.data.single { it.addonName == "Fast Addon" }.searchDiagnostics!!.providerOutcomes.single().status)
            assertEquals(false, first.data.single { it.addonName == "Slow" }.searchDiagnostics?.complete)
            assertEquals(SourceProviderStatus.RUNNING, first.data.single { it.addonName == "Slow" }.searchDiagnostics!!.providerOutcomes.single().status)
        } finally { release.complete(Unit) }
    }

    @Test fun `failed inline fallback retries meta without repeating successful empty stream request`() = runBlocking {
        val h = newHarness(emptyList())
        val addon = compatibleAddon().copy(resources = compatibleAddon().resources + AddonResource("meta", listOf("movie"), listOf("tt")))
        every { h.addonRepository.getInstalledAddons() } returns flowOf(listOf(addon))
        coEvery { h.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = emptyList()))
        val metaRequests = AtomicInteger()
        coEvery { h.api.getInlineStreamMeta(any()) } coAnswers {
            if (metaRequests.incrementAndGet() == 1) Response.error(503, "temporary".toResponseBody())
            else Response.success(MetaResponseDto(MetaDto("tt1341338", "movie", "Fixture", videos = listOf(
                VideoDto("tt1341338", streams = listOf(StreamDto(name = "Inline", url = "https://video.example/inline")))))))
        }
        val first = h.completedStreams()
        assertEquals(1, first.single().searchDiagnostics!!.retryableProviderCount())
        assertSettledOrdinaryOutcome(first, SourceProviderStatus.TEMPORARY_FAILURE)
        assertEquals("b25457c5e04567315cbaaf209bfe229c8947981a75b1e32baac90c9d1b840ed7",
            first.single().searchDiagnostics!!.providerOutcomes.single().providerId)
        val recovered = (h.repository.retryFailedProviders("movie", "tt1341338").toList().last() as NetworkResult.Success).data
        assertEquals("Inline", recovered.single().streams.single().name)
        assertEquals("Fast Addon", recovered.single().streams.single().addonName)
        assertEquals(ADDON_LOGO, recovered.single().streams.single().addonLogo)
        assertSettledOrdinaryOutcome(recovered, SourceProviderStatus.SUCCEEDED)
        coVerify(exactly = 1) { h.api.getStreams(any()) }
        coVerify(exactly = 2) { h.api.getInlineStreamMeta(any()) }
        assertSettledOrdinaryOutcome(h.completedStreams(forceRefresh = true), SourceProviderStatus.SUCCEEDED)
        coVerify(exactly = 2) { h.api.getStreams(any()) }
        coVerify(exactly = 3) { h.api.getInlineStreamMeta(any()) }
    }

    @Test fun `failed stream retry can settle empty inline outcome without retaining old failed identity`() = runBlocking {
        val h = newHarness(emptyList())
        val addon = compatibleAddon().copy(resources = compatibleAddon().resources + AddonResource("meta", listOf("movie"), listOf("tt")))
        every { h.addonRepository.getInstalledAddons() } returns flowOf(listOf(addon))
        val requests = AtomicInteger()
        coEvery { h.api.getStreams(any()) } coAnswers {
            if (requests.incrementAndGet() == 1) Response.error(503, "temporary".toResponseBody())
            else Response.success(StreamResponseDto(streams = emptyList()))
        }
        coEvery { h.api.getInlineStreamMeta(any()) } returns Response.success(MetaResponseDto())
        assertSettledOrdinaryOutcome(h.completedStreams(), SourceProviderStatus.TEMPORARY_FAILURE)
        val recovered = (h.repository.retryFailedProviders("movie", "tt1341338").toList().last() as NetworkResult.Success).data
        assertSettledOrdinaryOutcome(recovered, SourceProviderStatus.EMPTY)
        assertEquals(0, recovered.single().searchDiagnostics!!.retryableProviderCount())
        assertTrue(recovered.single().streams.isEmpty())
        assertSettledOrdinaryOutcome(h.completedStreams(), SourceProviderStatus.EMPTY)
        coVerify(exactly = 2) { h.api.getStreams(any()) }
        coVerify(exactly = 1) { h.api.getInlineStreamMeta(any()) }
        assertSettledOrdinaryOutcome(h.completedStreams(forceRefresh = true), SourceProviderStatus.EMPTY)
        coVerify(exactly = 3) { h.api.getStreams(any()) }
        coVerify(exactly = 2) { h.api.getInlineStreamMeta(any()) }
    }

    @Test fun `first ordinary snapshot preserves distinct files sharing one URL and display text`() = runBlocking {
        val h = newHarness(emptyList())
        val rows = listOf(
            StreamDto(name = "File", url = "https://video.example/shared", fileIdx = 1, behaviorHints = BehaviorHintsDto(filename = "first.mkv")),
            StreamDto(name = "File", url = "https://video.example/shared", fileIdx = 2, behaviorHints = BehaviorHintsDto(filename = "second.mkv")),
            StreamDto(name = "File", url = "https://video.example/shared", fileIdx = 1, behaviorHints = BehaviorHintsDto(filename = "alternate.mkv")))
        coEvery { h.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = rows))
        val first = h.completedStreams().single().streams
        assertEquals(listOf(1, 2, 1), first.map { it.fileIdx })
        assertEquals(listOf("first.mkv", "second.mkv", "alternate.mkv"), first.map { it.behaviorHints?.filename })
        val repeated = (h.repository.retryFailedProviders("movie", "tt1341338").toList().last() as NetworkResult.Success).data.single().streams
        assertEquals(first, repeated)
        coVerify(exactly = 1) { h.api.getStreams(any()) }
    }

    @Test fun `cold empty server configuration is loaded before first search scope and reused`() = runBlocking {
        val servers = ServerRepository(MemoryServerPersistence(), emptyList(), CoroutineScope(Dispatchers.Unconfined))
        assertEquals(0, servers.uiState.value.revision)
        val source = ServerStreams(servers, mockk())
        val h = newHarness(emptyList(), serverOverride = source)
        val first = h.completedStreams()
        assertEquals(1, servers.uiState.value.revision)
        assertEquals(first, h.completedStreams())
        assertEquals(first, h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338"))
        coVerify(exactly = 1) { h.api.getStreams(any()) }
    }

    @Test fun `Express selective recovery reuses completed session and keeps successful empty and file identities`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        every { express.cachedConfigurationIdentity(any()) } returns "fixed"
        val retained = syntheticStream("Retained", 'a').copy(fileIdx = 1)
        val recovered = syntheticStream("Recovered", 'b')
        val otherFile = retained.copy(fileIdx = 2)
        val otherProof = retained.copy(nativeKitsuProofCacheKey = "verified-other-episode")
        val outcomes = listOf(SourceProviderOutcome("healthy", SourceProviderStatus.SUCCEEDED),
            SourceProviderOutcome("empty", SourceProviderStatus.EMPTY),
            SourceProviderOutcome("failed", SourceProviderStatus.TEMPORARY_FAILURE,
                counts = mapOf(SourceSearchReason.TIMEOUT to 1)))
        every { express.searchProgressively(any(), any()) } returns flowOf(ExpressSearchUpdate(listOf(retained),
            ExpressSearchReport(3, 2, 1, 0, 0, 1, false, reasons = mapOf(SourceSearchReason.TIMEOUT to 1),
                complete = true, providerOutcomes = outcomes)))
        val release = CompletableDeferred<Unit>()
        every { express.retryProgressively(any(), any(), any()) } answers {
            assertEquals(setOf("failed"), thirdArg<Set<String>>())
            flow {
                emit(ExpressSearchUpdate(emptyList(), ExpressSearchReport(1, 0, 0, 0, 0, 0, false,
                    complete = false, providerOutcomes = listOf(SourceProviderOutcome("failed", SourceProviderStatus.RUNNING)))))
                release.await()
                emit(ExpressSearchUpdate(listOf(retained, recovered, recovered, otherFile, otherProof),
                    ExpressSearchReport(1, 1, 0, 0, 0, 5, false, complete = true,
                        providerOutcomes = listOf(SourceProviderOutcome("failed", SourceProviderStatus.SUCCEEDED)))))
            }
        }
        val h = newHarness(emptyList(), express)
        val first = h.completedStreams()
        val original = first.single().streams.single()
        try {
            // Leaving this collector must leave the selected provider work owned by the session.
            val running = h.repository.retryFailedProviders("movie", "tt1341338").first { result ->
                result is NetworkResult.Success && result.data.single().searchDiagnostics!!.providerOutcomes.any {
                    it.providerId == "failed" && it.status == SourceProviderStatus.RUNNING
                }
            } as NetworkResult.Success
            assertEquals(listOf(original), running.data.single().streams)
            assertEquals(outcomes.take(2), running.data.single().searchDiagnostics!!.providerOutcomes.take(2))
            assertTrue(release.isActive)
            val resumed = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                h.repository.retryFailedProviders("movie", "tt1341338").toList()
            }
            release.complete(Unit)
            val updates = withTimeout(2_000) { resumed.await() }
            assertTrue(updates.none { it == NetworkResult.Loading })
            val final = (updates.last() as NetworkResult.Success).data
            val streams = final.single().streams
            assertEquals(listOf("Retained", "Recovered", "Retained", "Retained"), streams.map { it.name })
            assertEquals(listOf(1, null, 2, 1), streams.map { it.fileIdx })
            assertEquals(original, streams.first())
            assertEquals(original.stableKey(), streams.first().stableKey())
            assertEquals(1, streams.count { it.nativeKitsuProofCacheKey == "verified-other-episode" })
            val diagnostics = final.single().searchDiagnostics!!
            assertTrue(diagnostics.complete)
            assertEquals(3, diagnostics.providers)
            assertEquals(3, diagnostics.completed)
            assertEquals(0, diagnostics.failed)
            assertEquals(4, diagnostics.sourceCount)
            assertEquals(outcomes.take(2), diagnostics.providerOutcomes.take(2))
            assertEquals(SourceProviderStatus.SUCCEEDED, diagnostics.providerOutcomes.single { it.providerId == "failed" }.status)
            assertTrue(diagnostics.providerOutcomes.none { it.status == SourceProviderStatus.RUNNING })
            assertEquals(0, diagnostics.retryableProviderCount())
            assertEquals(0, diagnostics.counts[SourceSearchReason.TIMEOUT] ?: 0)
            assertEquals(final, h.completedStreams())
            assertEquals(final, h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338"))
            assertEquals(final, (h.repository.retryFailedProviders("movie", "tt1341338").toList().last() as NetworkResult.Success).data)
            io.mockk.verify(exactly = 1) { express.searchProgressively(any(), any()) }
            io.mockk.verify(exactly = 1) { express.retryProgressively(any(), any(), setOf("failed")) }
            coVerify(exactly = 0) { h.api.getStreams(any()) }
            coVerify(exactly = 0) { h.api.getInlineStreamMeta(any()) }
        } finally { release.complete(Unit) }
    }

    @Test fun `Express retry rejects late recovery with typed invalidation after account or profile switch`() = runBlocking {
        for (switchProfile in listOf(false, true)) {
            val express = mockk<ExpressAddonAdapter>()
            every { express.isExpress(any()) } returns true
            every { express.cachedConfigurationIdentity(any()) } returns "fixed"
            every { express.searchProgressively(any(), any()) } returns flowOf(ExpressSearchUpdate(listOf(syntheticStream("Retained", 'a')),
                ExpressSearchReport(2, 1, 1, 0, 0, 1, false, complete = true, providerOutcomes = listOf(
                    SourceProviderOutcome("healthy", SourceProviderStatus.SUCCEEDED),
                    SourceProviderOutcome("failed", SourceProviderStatus.TEMPORARY_FAILURE)))))
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            every { express.retryProgressively(any(), any(), any()) } answers {
                assertEquals(setOf("failed"), thirdArg<Set<String>>())
                flow {
                    entered.complete(Unit)
                    release.await()
                    emit(ExpressSearchUpdate(listOf(syntheticStream("Obsolete recovery", 'b')),
                        ExpressSearchReport(1, 1, 0, 0, 0, 1, false, complete = true,
                            providerOutcomes = listOf(SourceProviderOutcome("failed", SourceProviderStatus.SUCCEEDED)))))
                }
            }
            val h = newHarness(emptyList(), express)
            h.completedStreams()
            val seen = mutableListOf<NetworkResult<List<AddonStreams>>>()
            val retry = async {
                try { h.repository.retryFailedProviders("movie", "tt1341338").toList(seen); null }
                catch (error: CancellationException) { error }
            }
            try {
                withTimeout(2_000) { entered.await() }
                if (switchProfile) h.profile.value = 2 else h.credentialRevision.incrementAndGet()
                release.complete(Unit)
                assertTrue(withTimeout(2_000) { retry.await() } is SourceConfigurationChangedException)
                assertTrue(seen.filterIsInstance<NetworkResult.Success<List<AddonStreams>>>().flatMap { it.data }
                    .flatMap { it.streams }.none { it.name == "Obsolete recovery" })
                assertNull(h.repository.getCachedStreamsFromAllAddons("movie", "tt1341338"))
                h.repository.retryFailedProviders("movie", "tt1341338").toList()
                io.mockk.verify(exactly = 1) { express.searchProgressively(any(), any()) }
                io.mockk.verify(exactly = 1) { express.retryProgressively(any(), any(), setOf("failed")) }
            } finally { release.complete(Unit); retry.cancel() }
        }
    }

    @Test fun `recovered ordinary batch deduplicates repeated rows while preserving file choices and order`() = runBlocking {
        val h = newHarness(emptyList())
        val first = StreamDto(name = "A", url = "https://video.example/shared", fileIdx = 1,
            behaviorHints = BehaviorHintsDto(filename = "first.mkv"))
        val second = first.copy(fileIdx = 2, behaviorHints = BehaviorHintsDto(filename = "second.mkv"))
        val requests = AtomicInteger()
        coEvery { h.api.getStreams(any()) } coAnswers {
            if (requests.incrementAndGet() == 1) Response.error(503, "temporary".toResponseBody())
            else Response.success(StreamResponseDto(streams = listOf(first, first, second)))
        }
        h.completedStreams()
        val final = (h.repository.retryFailedProviders("movie", "tt1341338").toList().last() as NetworkResult.Success).data
        assertEquals(listOf("A", "A"), final.single().streams.map { it.name })
        assertEquals(listOf(1, 2), final.single().streams.map { it.fileIdx })
        assertEquals(listOf("first.mkv", "second.mkv"), final.single().streams.map { it.behaviorHints?.filename })
        assertEquals(2, final.single().searchDiagnostics!!.sourceCount)
        assertSettledOrdinaryOutcome(final, SourceProviderStatus.SUCCEEDED)
        assertEquals(final, h.completedStreams())
        coVerify(exactly = 2) { h.api.getStreams(any()) }
    }

    @Test fun `ineligible direct hoster and invalid hash rows publish once per progress after clearing every native availability claim`() = runBlocking {
        val express = mockk<ExpressAddonAdapter>()
        every { express.isExpress(any()) } returns true
        every { express.cachedConfigurationIdentity(any()) } returns "fixed"
        val nativeClaim = StreamDebridCacheStatus(DebridProviders.TORBOX_ID, "TorBox", StreamDebridCacheState.CACHED,
            cachedName = "untrusted.mkv", cachedSize = 999L, nativeScope = StreamAvailabilityScope(99, 5L, 12L),
            infoHash = HASH, checkedAtMs = 1_000L, expiresAtMs = 31_000L)
        val providerClaim = nativeClaim.copy(nativeScope = null, infoHash = null, checkedAtMs = null, expiresAtMs = null)
        val rows = listOf(
            syntheticStream("Direct", 'a').copy(url = "https://video.example/direct", debridCacheStatus = nativeClaim,
                nativeDebridAvailability = listOf(nativeClaim), quality = "1080p", sources = listOf("synthetic-source"),
                behaviorHints = StreamBehaviorHints(null, "direct-group", null, null, videoSize = 123L, filename = "direct.mkv")),
            syntheticStream("Provider report", 'b').copy(url = "https://video.example/reported", debridCacheStatus = providerClaim,
                nativeDebridAvailability = listOf(nativeClaim.copy(nativeScope = null))),
            syntheticStream("Hoster", 'c').copy(url = "https://video.example/hoster", debridCacheStatus = nativeClaim,
                nativeDebridAvailability = listOf(nativeClaim), clientResolve = StreamClientResolveDto(type = "hoster",
                    infoHash = "c".repeat(40), service = DebridProviders.TORBOX_ID, filename = "hoster.mkv").toDomain()),
            syntheticStream("Already resolved", 'd').copy(debridCacheStatus = nativeClaim, nativeDebridAvailability = listOf(nativeClaim),
                clientResolve = StreamClientResolveDto(type = "debrid", service = DebridProviders.TORBOX_ID,
                    isCached = true, infoHash = "d".repeat(40)).toDomain()),
            syntheticStream("Invalid hash", 'e').copy(infoHash = "not-a-btih", debridCacheStatus = nativeClaim,
                nativeDebridAvailability = listOf(nativeClaim)))
        val release = CompletableDeferred<Unit>()
        every { express.searchProgressively(any(), any()) } returns flow {
            emit(ExpressSearchUpdate(rows, ExpressSearchReport(2, 1, 0, 0, 0, rows.size, false, complete = false)))
            release.await()
            emit(ExpressSearchUpdate(rows, ExpressSearchReport(2, 2, 0, 0, 0, rows.size, false, complete = true)))
        }
        val h = newHarness(emptyList(), express, nativeAvailability = true, spyAvailability = true)
        val firstPublished = CompletableDeferred<Unit>()
        val seen = mutableListOf<List<AddonStreams>>()
        val observed = async {
            h.repository.getStreamsFromAllAddons("movie", "tt1341338").collect { result ->
                if (result is NetworkResult.Success) { seen += result.data; firstPublished.complete(Unit) }
            }
        }
        try {
            withTimeout(2_000) { firstPublished.await() }
            release.complete(Unit)
            withTimeout(2_000) { observed.await() }
            val expected = rows.map { row -> row.copy(addonName = "Fast Addon", addonLogo = ADDON_LOGO,
                nativeDebridAvailability = emptyList(), debridCacheStatus = row.debridCacheStatus?.takeIf { it.nativeScope == null }) }
            assertTrue(seen.isNotEmpty())
            assertTrue("No native availability can escape even in the first selectable rows", seen.all { it.single().streams == expected })
            assertEquals(listOf(1, 2), seen.map { it.single().searchDiagnostics!!.completed })
            assertEquals(false, seen.first().single().searchDiagnostics!!.complete)
            assertEquals(true, seen.last().single().searchDiagnostics!!.complete)
            assertEquals(expected, h.completedStreams().single().streams)
            coVerify(exactly = 0) { h.availability.markChecking(any(), any(), any()) }
            coVerify(exactly = 0) { h.availability.annotateCachedAvailability(any(), any(), any(), any()) }
            coVerify(exactly = 0) { h.availability.refreshRetainedAvailability(any(), any(), any(), any()) }
            coVerify(exactly = 0) { h.debridSettingsDataStore.credentialForProfile(any(), any()) }
            coVerify(exactly = 0) { h.backend.checkCached(any(), any()) }
            io.mockk.verify(exactly = 1) { express.searchProgressively(any(), any()) }
        } finally { release.complete(Unit); observed.cancel() }
    }

    @Test fun `empty source outcomes keep diagnostics without entering native checking`() = runBlocking {
        val h = newHarness(emptyList(), nativeAvailability = true, spyAvailability = true)
        coEvery { h.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = emptyList()))
        val successes = h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList()
            .filterIsInstance<NetworkResult.Success<List<AddonStreams>>>()
        assertEquals(1, successes.size)
        assertTrue(successes.single().data.single().streams.isEmpty())
        assertSettledOrdinaryOutcome(successes.single().data, SourceProviderStatus.EMPTY)
        coVerify(exactly = 0) { h.availability.markChecking(any(), any(), any()) }
        coVerify(exactly = 0) { h.availability.annotateCachedAvailability(any(), any(), any(), any()) }
        coVerify(exactly = 0) { h.debridSettingsDataStore.credentialForProfile(any(), any()) }
        coVerify(exactly = 0) { h.backend.checkCached(any(), any()) }
    }

    @Test fun `mixed direct and native hash rows retain checking and one real availability lookup`() = runBlocking {
        val h = newHarness(emptyList(), nativeAvailability = true, spyAvailability = true)
        coEvery { h.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = listOf(
            StreamDto(name = "Direct", url = "https://video.example/direct"),
            StreamDto(name = "Native", infoHash = HASH))))
        coEvery { h.backend.checkCached(any(), any()) } returns mapOf(HASH to LocalDebridCachedItem("native.mkv", 456L))
        val successes = h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList()
            .filterIsInstance<NetworkResult.Success<List<AddonStreams>>>()
        assertTrue(successes.all { result -> result.data.single().streams.single { it.name == "Direct" }
            .let { it.debridCacheStatus == null && it.nativeDebridAvailability.isEmpty() } })
        assertEquals(StreamDebridCacheState.CHECKING, successes.first().data.single().streams.single { it.name == "Native" }.debridCacheStatus?.state)
        assertEquals(StreamDebridCacheState.CACHED, successes.last().data.single().streams.single { it.name == "Native" }.debridCacheStatus?.state)
        assertEquals(true, successes.last().data.single().searchDiagnostics?.complete)
        coVerify(exactly = 1) { h.availability.markChecking(any(), any(), any()) }
        coVerify(exactly = 1) { h.availability.annotateCachedAvailability(any(), any(), any(), any()) }
        coVerify(exactly = 1) { h.backend.checkCached(any(), listOf(HASH)) }
    }

    @Test fun `ineligible row publication still rejects profile and account changes before first success`() = runBlocking {
        for (switchProfile in listOf(false, true)) {
            val h = newHarness(emptyList(), nativeAvailability = true, spyAvailability = true)
            every { h.presentation.apply(any(), any<DebridSettings>(), any(), any()) } answers {
                if (switchProfile) h.profile.value = 2 else h.credentialRevision.incrementAndGet()
                firstArg<List<AddonStreams>>()
            }
            val seen = mutableListOf<NetworkResult<List<AddonStreams>>>()
            try {
                h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList(seen)
                fail("Expected changed-owner cancellation")
            } catch (_: SourceConfigurationChangedException) { }
            assertTrue(seen.none { it is NetworkResult.Success })
            coVerify(exactly = 0) { h.availability.markChecking(any(), any(), any()) }
            coVerify(exactly = 0) { h.availability.annotateCachedAvailability(any(), any(), any(), any()) }
            coVerify(exactly = 0) { h.backend.checkCached(any(), any()) }
        }
    }

    @Test fun `cancelling native enrichment cannot publish its rows into the next direct-only search`() = runBlocking {
        val h = newHarness(emptyList(), nativeAvailability = true, spyAvailability = true)
        val requests = AtomicInteger()
        coEvery { h.api.getStreams(any()) } coAnswers {
            Response.success(StreamResponseDto(streams = if (requests.incrementAndGet() == 1)
                listOf(StreamDto(name = "Native", infoHash = HASH)) else
                listOf(StreamDto(name = "Direct", url = "https://video.example/direct"))))
        }
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val neverFinish = CompletableDeferred<Unit>()
        coEvery { h.backend.checkCached(any(), any()) } coAnswers {
            entered.complete(Unit)
            try { neverFinish.await(); emptyMap() } finally { cancelled.complete(Unit) }
        }
        val original = async { h.repository.getStreamsFromAllAddons("movie", "tt1341338").toList() }
        try {
            withTimeout(2_000) { entered.await() }
            original.cancelAndJoin()
            withTimeout(2_000) { cancelled.await() }
            val direct = h.repository.getStreamsFromAllAddons("movie", "tt1341338", forceRefresh = true).toList()
                .filterIsInstance<NetworkResult.Success<List<AddonStreams>>>()
            assertEquals(1, direct.size)
            assertEquals(listOf("Direct"), direct.single().data.single().streams.map { it.name })
            assertTrue(direct.single().data.single().streams.single().nativeDebridAvailability.isEmpty())
            coVerify(exactly = 1) { h.availability.markChecking(any(), any(), any()) }
            coVerify(exactly = 1) { h.availability.annotateCachedAvailability(any(), any(), any(), any()) }
            coVerify(exactly = 1) { h.backend.checkCached(any(), any()) }
        } finally { original.cancel(); neverFinish.complete(Unit) }
    }

    private fun assertSettledOrdinaryOutcome(groups: List<AddonStreams>, status: SourceProviderStatus) {
        val diagnostics = groups.single().searchDiagnostics!!
        assertTrue(diagnostics.complete)
        assertEquals(1, diagnostics.providers)
        assertEquals(1, diagnostics.providerOutcomes.size)
        assertEquals(status, diagnostics.providerOutcomes.single().status)
        assertTrue(diagnostics.providerOutcomes.none { it.status == SourceProviderStatus.RUNNING })
    }

    private fun newHarness(enabledScrapers: List<ScraperInfo>, express: ExpressAddonAdapter? = null,
        nativeAvailability: Boolean = false, realPresentation: Boolean = false,
        context: Context = mockk(relaxed = true), serverOverride: ServerStreams? = null,
        spyAvailability: Boolean = false): Harness {
        val addon = compatibleAddon()
        val api = mockk<AddonApi>()
        coEvery { api.getStreams(any()) } returns Response.success(
            StreamResponseDto(
                streams = listOf(
                    StreamDto(
                        name = "Fast Stream",
                        url = "https://stream.example/video.m3u8"
                    )
                )
            )
        )

        val addonRepository = mockk<AddonRepository>()
        every { addonRepository.getInstalledAddons() } returns flowOf(listOf(addon))
        coEvery { addonRepository.fetchAddon(addon.baseUrl) } returns NetworkResult.Success(addon)

        val pluginManager = mockk<PluginManager>(relaxed = true)
        every { pluginManager.enabledScrapers } returns flowOf(enabledScrapers)
        every { pluginManager.pluginsEnabled } returns flowOf(enabledScrapers.isNotEmpty())
        every { pluginManager.groupStreamsByRepository } returns flowOf(false)
        every { pluginManager.repositories } returns flowOf(emptyList())

        val profileManager = mockk<ProfileManager>(relaxed = true)
        val profile = MutableStateFlow(1)
        every { profileManager.activeProfileId } returns profile

        val tmdbService = mockk<TmdbService>(relaxed = true)
        val debridSettingsDataStore = mockk<DebridSettingsDataStore>()
        val settings = MutableStateFlow(if (nativeAvailability) DebridSettings(enabled = true, torboxApiKey = "synthetic-tb") else DebridSettings())
        val credentialRevision = AtomicLong(0L)
        val now = AtomicLong(1_000L)
        every { debridSettingsDataStore.settings } returns settings
        every { debridSettingsDataStore.activeProfileId } returns profile
        every { debridSettingsDataStore.activeProfileSelectionRevision } returns 0L
        every { debridSettingsDataStore.activeCredentialRevision } answers { credentialRevision.get() }
        coEvery { debridSettingsDataStore.credentialForProfile(any(), any()) } coAnswers { settings.value.apiKeyFor(secondArg()) }
        val presentation = if (realPresentation) DebridStreamPresentation(
            dataStore = debridSettingsDataStore,
            streamBadgeSettingsDataStore = mockk<StreamBadgeSettingsDataStore>(relaxed = true),
            formatter = DebridStreamFormatter(DebridStreamTemplateEngine()),
            nativeGrant = { false },
            currentScope = { StreamAvailabilityScope(profile.value, 0L, credentialRevision.get()) },
            clock = now::get
        ) else mockk<DebridStreamPresentation>().also { mock ->
            every { mock.apply(any(), any<DebridSettings>(), any(), any()) } answers {
                firstArg<List<AddonStreams>>()
            }
        }
        val backend = mockk<LocalDebridService>()
        val availability = (if (nativeAvailability) LocalDebridAvailabilityService(debridSettingsDataStore, backend, now::get)
        else mockk<LocalDebridAvailabilityService>().also { mock ->
            every { mock.hasExpiredNativeAvailability(any()) } returns false
            coEvery { mock.annotateFromMemory(any(), any(), any()) } coAnswers { firstArg<List<AddonStreams>>() }
            coEvery { mock.markChecking(any(), any(), any()) } coAnswers { firstArg<List<AddonStreams>>() }
            coEvery { mock.annotateCachedAvailability(any(), any(), any(), any()) } coAnswers { firstArg<List<AddonStreams>>() }
        }).let { if (spyAvailability) spyk(it) else it }

        return Harness(
            repository = StreamRepositoryImpl(
                context = context,
                api = api,
                addonRepository = addonRepository,
                pluginManager = pluginManager,
                profileManager = profileManager,
                debridSettingsDataStore = debridSettingsDataStore,
                tmdbService = tmdbService,
                debridStreamPresentation = presentation,
                localDebridAvailabilityService = availability,
                serverStreams = serverOverride ?: mockk {
                    every { isNativeRequest(any()) } returns false
                    every { revision } returns 0
                    every { sources(any(), any(), any(), any(), any()) } returns emptyList()
                },
                expressAdapter = express
            ),
            api = api,
            tmdbService = tmdbService,
            addonRepository = addonRepository,
            pluginManager = pluginManager,
            availability = availability,
            presentation = presentation, backend = backend, now = now, credentialRevision = credentialRevision,
            debridSettingsDataStore = debridSettingsDataStore,
            settings = settings,
            profile = profile
        )
    }

    private fun nativeCacheHarness(): Harness {
        val h = newHarness(emptyList(), nativeAvailability = true)
        coEvery { h.api.getStreams(any()) } returns Response.success(StreamResponseDto(streams = listOf(
            StreamDto(name = "Synthetic candidate", infoHash = HASH))))
        // The presentation boundary deliberately removes confirmed negatives, exactly where
        // the regression lost raw candidates. Actual account/TTL work uses the real service.
        every { h.presentation.apply(any(), any<DebridSettings>(), any(), any()) } answers {
            firstArg<List<AddonStreams>>().map { group -> group.copy(streams = group.streams.filterNot {
                it.debridCacheStatus?.state == StreamDebridCacheState.NOT_CACHED
            }) }
        }
        return h
    }

    private fun syntheticStream(name: String, hash: Char) = Stream(name, "Synthetic title", null, null, null,
        hash.toString().repeat(40), null, null, null, "Synthetic provider", null)

    private suspend fun Harness.completedStreams(forceRefresh: Boolean = false): List<AddonStreams> =
        (repository.getStreamsFromAllAddons("movie", "tt1341338", forceRefresh = forceRefresh)
            .toList().last() as NetworkResult.Success).data

    private fun List<AddonStreams>.withCacheState(state: StreamDebridCacheState) = map { group ->
        group.copy(streams = group.streams.map { stream ->
            stream.copy(debridCacheStatus = StreamDebridCacheStatus(
                providerId = DebridProviders.TORBOX_ID, providerName = "TorBox", state = state))
        })
    }

    private suspend fun Channel<AddonStreams>.awaitProgress(completed: Int): AddonStreams = withTimeout(2_000) {
        var result = receive()
        while (result.searchDiagnostics?.completed != completed) result = receive()
        result
    }

    private fun compatibleAddon(): Addon = Addon(
        id = "fast-addon",
        name = "Fast Addon",
        version = "1.0.0",
        description = null,
        logo = ADDON_LOGO,
        baseUrl = "https://addon.example",
        catalogs = emptyList(),
        types = emptyList(),
        resources = listOf(
            AddonResource(
                name = "stream",
                types = listOf("movie"),
                idPrefixes = listOf("tt")
            )
        )
    )

    private fun compatibleScraper(): ScraperInfo = ScraperInfo(
        id = "plugin",
        name = "Plugin",
        description = "",
        version = "1.0.0",
        filename = "plugin.js",
        supportedTypes = listOf("movie"),
        enabled = true,
        manifestEnabled = true,
        logo = null,
        contentLanguage = emptyList(),
        repositoryId = "repo",
        formats = null,
        type = RepositoryType.NUVIO_JS
    )

    private companion object {
        const val ADDON_LOGO = "https://addon.example/logo.png"
        const val HASH = "0123456789abcdef0123456789abcdef01234567"
    }

    private data class Harness(
        val repository: StreamRepositoryImpl,
        val api: AddonApi,
        val tmdbService: TmdbService,
        val addonRepository: AddonRepository,
        val pluginManager: PluginManager,
        val availability: LocalDebridAvailabilityService,
        val presentation: DebridStreamPresentation,
        val backend: LocalDebridService,
        val now: AtomicLong,
        val credentialRevision: AtomicLong,
        val debridSettingsDataStore: DebridSettingsDataStore,
        val settings: MutableStateFlow<DebridSettings>,
        val profile: MutableStateFlow<Int>
    )
}
