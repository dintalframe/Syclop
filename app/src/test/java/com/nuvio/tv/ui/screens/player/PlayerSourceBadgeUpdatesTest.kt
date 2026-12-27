package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.streams.StreamBadgeFilter
import com.nuvio.tv.core.streams.StreamBadgeImport
import com.nuvio.tv.core.streams.StreamBadgePresentation
import com.nuvio.tv.core.streams.StreamBadgeRules
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.core.streams.SourceStreamBadgeWork
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.domain.model.StreamBehaviorHints
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerSourceBadgeUpdatesTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    @Test fun `player badges process new same provider rows and changed matching metadata`() = runTest {
        val first = source("Alpha")
        val second = source("Beta").copy(url = "https://fixture.invalid/second.mkv")
        val matches = AtomicInteger()
        val fixture = Fixture(backgroundScope, listOf(first), presenter(matches))
        fixture.controller.scheduleSourceBadgeApplication()
        fixture.awaitJobs()
        assertEquals(listOf("Alpha"), fixture.state.value.sourceAllStreams.single().badges.map { it.name })

        fixture.replaceRows(listOf(fixture.state.value.sourceAllStreams.single(), second))
        fixture.controller.scheduleSourceBadgeApplication()
        fixture.awaitJobs()
        assertEquals(listOf(listOf("Alpha"), listOf("Beta")), fixture.state.value.sourceAllStreams.map { it.badges.map { badge -> badge.name } })
        assertEquals(2, matches.get())

        val changed = second.copy(behaviorHints = second.behaviorHints?.copy(filename = "Gamma.mkv"))
        fixture.replaceRows(listOf(fixture.state.value.sourceAllStreams.first(), changed))
        fixture.controller.scheduleSourceBadgeApplication()
        fixture.awaitJobs()
        assertEquals(listOf("Gamma"), fixture.state.value.sourceAllStreams.last().badges.map { it.name })
        assertEquals(3, matches.get())
    }

    @Test fun `player badge patches preserve equal URL rows other fields and exact duplicates`() = runTest {
        val first = source("Alpha").copy(title = "First", behaviorHints = source("Alpha").behaviorHints?.copy(bingeGroup = "one"))
        val second = source("Beta").copy(title = "Second", behaviorHints = source("Beta").behaviorHints?.copy(bingeGroup = "two"))
        val raw = listOf(first, second, first)
        val matches = AtomicInteger()
        val fixture = Fixture(backgroundScope, raw, presenter(matches))
        fixture.controller.scheduleSourceBadgeApplication()
        fixture.awaitJobs()

        val rows = fixture.state.value.sourceAllStreams
        assertEquals(raw, rows.map { it.copy(badges = emptyList()) })
        assertEquals(listOf(listOf("Alpha"), listOf("Beta"), listOf("Alpha")), rows.map { it.badges.map { badge -> badge.name } })
        assertEquals(2, matches.get())
    }

    @Test fun `a duplicate with its own label cannot suppress a match on the other row`() = runTest {
        val native = StreamBadge("Alpha", tagStyle = "native")
        val row = source("Alpha")
        val matches = AtomicInteger()
        val fixture = Fixture(backgroundScope, listOf(row.copy(badges = listOf(native)), row), presenter(matches))
        fixture.controller.scheduleSourceBadgeApplication()
        fixture.awaitJobs()
        assertEquals(listOf(listOf(native), listOf(StreamBadge("Alpha"))),
            fixture.state.value.sourceAllStreams.map { it.badges })
        assertEquals(1, matches.get())
    }

    @Test fun `cancelling a player matcher does not enqueue a new job on the viewer scope`() = runTest {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val fixture = Fixture(backgroundScope, listOf(source("Alpha")), presenter(AtomicInteger(), started, release))
        try {
            fixture.controller.scheduleSourceBadgeApplication()
            withContext(Dispatchers.Default) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
            val owner = backgroundScope.coroutineContext.job
            val existing = owner.children.toSet()
            val worker = fixture.jobs.single()
            worker.invokeOnCompletion { finished.countDown() }
            worker.cancel()
            release.countDown()
            // Keep the test UI dispatcher paused while the cancelled background work exits.
            assertTrue(finished.await(5, TimeUnit.SECONDS))
            assertTrue("A cancelled matcher left a UI callback", owner.children.none { it !in existing })
        } finally { release.countDown() }
    }

    @Test fun `repeated source emissions cannot overlap background badge matching`() = runTest {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val matches = AtomicInteger()
        val fixture = Fixture(backgroundScope, listOf(source("Alpha")), presenter(matches, started, release))
        try {
            fixture.controller.scheduleSourceBadgeApplication()
            withContext(Dispatchers.Default) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
            fixture.controller.scheduleSourceBadgeApplication()
            release.countDown()
            fixture.awaitJobs()

            assertEquals("One worker must own a source input until it completes", 1, matches.get())
            assertEquals(1, fixture.jobs.size)
        } finally { release.countDown() }
    }

    @Test fun `old account and replaced request badge results cannot publish`() = runTest {
        for (accountChanged in listOf(false, true)) {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val candidate = source("Alpha")
            val fixture = Fixture(backgroundScope, listOf(candidate), presenter(AtomicInteger(), started, release))
            try {
                fixture.controller.scheduleSourceBadgeApplication()
                withContext(Dispatchers.Default) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
                if (accountChanged) fixture.credentialRevision.incrementAndGet() else {
                    fixture.state.value = fixture.state.value.copy(sourceStreamsRequestKey = "movie|replacement|-1|-1")
                }
                release.countDown()
                fixture.awaitJobs()
                assertEquals(listOf(candidate), fixture.state.value.sourceAllStreams)
            } finally { release.countDown() }
        }
    }

    @Test fun `badge matching stays in background while filtered-list publication uses the UI thread`() = runTest {
        val mainThread = Thread.currentThread()
        val matchingThreads = CopyOnWriteArrayList<Thread>()
        val fixture = Fixture(backgroundScope, listOf(source("Alpha")), presenter(AtomicInteger(), matchingThreads = matchingThreads))
        fixture.controller.scheduleSourceBadgeApplication()
        fixture.awaitJobs()

        assertTrue(matchingThreads.isNotEmpty())
        assertTrue("Matching stays off the UI thread", matchingThreads.all { it !== mainThread })
        assertTrue(fixture.fullListWrites.isNotEmpty())
        assertTrue("Filter/paging state publishes on the UI thread", fixture.fullListWrites.all { it === mainThread })
    }

    @Test fun `a batch of 250 matched rows publishes the filtered list only once`() = runTest {
        val rows = List(250) { source("Copy$it").copy(url = "https://fixture.invalid/$it") }
        val matches = AtomicInteger()
        val fixture = Fixture(backgroundScope, rows, presenter(matches))
        fixture.controller.scheduleSourceBadgeApplication()
        fixture.awaitJobs()
        assertEquals(250, matches.get())
        assertEquals(1, fixture.fullListWrites.size)
        assertTrue(fixture.state.value.sourceFilteredStreams.all { it.badges.isNotEmpty() })
    }

    @Test fun `an old episode badge cannot replace a newer episode or its selected filter`() = runTest {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val old = source("Previous")
        val next = source("New")
        val fixture = Fixture(backgroundScope, listOf(old), presenter(AtomicInteger(), started, release))
        try {
            fixture.state.value = fixture.state.value.copy(episodeStreamsForVideoId = "show:1:1",
                episodeAllStreams = listOf(old), episodeFilteredStreams = listOf(old))
            fixture.controller.scheduleEpisodeBadgeApplication()
            withContext(Dispatchers.Default) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
            val newer = fixture.state.value.copy(episodeStreamsForVideoId = "show:1:2",
                episodeAllStreams = listOf(next), episodeFilteredStreams = listOf(next),
                episodeSelectedAddonFilter = "Fixture")
            fixture.state.value = newer
            release.countDown()
            fixture.awaitJobs()
            assertEquals(newer, fixture.state.value)
        } finally { release.countDown() }
    }

    private class Fixture(testScope: CoroutineScope, rows: List<Stream>, badges: StreamBadgePresentation) {
        val state = MutableStateFlow(PlayerUiState(sourceStreamsRequestKey = "movie|fixture|-1|-1",
            sourceAllStreams = rows, sourceFilteredStreams = rows, sourceAvailableAddons = listOf("Fixture")))
        val jobs = CopyOnWriteArrayList<Job>()
        val credentialRevision = AtomicLong(1L)
        val fullListWrites = CopyOnWriteArrayList<Thread>()
        private var badgeJob: Job? = null
        private var episodeJob: Job? = null
        private val badgeWork = SourceStreamBadgeWork()
        private var fullList = rows
        private val badgeStore = mockk<StreamBadgeSettingsDataStore> {
            every { settings } returns flowOf(StreamBadgeSettings(rules = rules))
        }
        private val debridStore = mockk<DebridSettingsDataStore> {
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileSelectionRevision } returns 1L
            every { activeCredentialRevision } answers { credentialRevision.get() }
        }
        val controller = mockk<PlayerRuntimeController>(relaxed = true) {
            every { _uiState } returns state
            every { scope } returns testScope
            every { profileId } returns 1
            every { streamBadgePresentation } returns badges
            every { streamBadgeSettingsDataStore } returns badgeStore
            every { debridSettingsDataStore } returns debridStore
            every { sourceBadgeJob } answers { badgeJob }
            every { episodeBadgeJob } answers { episodeJob }
            every { episodeBadgeJob = any() } answers { episodeJob = firstArg(); episodeJob?.let { jobs.add(it) }; Unit }
            every { sourceBadgeJob = any() } answers { badgeJob = firstArg(); badgeJob?.let { jobs.add(it) }; Unit }
            every { sourceBadgeWork } returns badgeWork
            every { sourceFilterFullList } answers { fullList }
            every { sourceFilterFullList = any() } answers { fullListWrites.add(Thread.currentThread()); fullList = firstArg() }
        }

        fun replaceRows(rows: List<Stream>) {
            state.value = state.value.copy(sourceAllStreams = rows, sourceFilteredStreams = rows)
            fullList = rows
        }

        suspend fun awaitJobs() = withContext(Dispatchers.Default) {
            withTimeout(5_000) { jobs.toList().forEach { it.join() } }
        }
    }

    private fun presenter(matches: AtomicInteger, started: CountDownLatch? = null,
        release: CountDownLatch? = null, matchingThreads: MutableList<Thread>? = null): StreamBadgePresentation {
        fun applyFixture(groups: List<AddonStreams>) = groups.map { group -> group.copy(streams = group.streams.map { stream ->
            matchingThreads?.add(Thread.currentThread())
            started?.countDown()
            check(release?.await(5, TimeUnit.SECONDS) != false)
            matches.incrementAndGet()
            stream.copy(badges = stream.badges + StreamBadge(stream.behaviorHints?.filename?.substringBefore('.') ?: "Matched"))
        }) }
        val presentation = mockk<StreamBadgePresentation>(relaxed = true)
        coEvery { presentation.hasActiveFilters() } returns true
        every { presentation.hasActiveFilters(any()) } returns true
        coEvery { presentation.apply(any()) } coAnswers { applyFixture(firstArg()) }
        every { presentation.apply(any(), any()) } answers { applyFixture(firstArg()) }
        return presentation
    }

    private fun source(filename: String) = Stream("Same source", null, null, "https://fixture.invalid/same.mkv",
        null, null, null, null, StreamBehaviorHints(null, null, null, null, filename = "$filename.mkv"), "Fixture", null)

    companion object {
        private val rules = StreamBadgeRules(listOf(StreamBadgeImport("fixture", listOf(StreamBadgeFilter(name = "Matched", pattern = ".")))))
    }
}
