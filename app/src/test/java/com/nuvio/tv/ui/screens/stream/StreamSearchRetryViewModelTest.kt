package com.nuvio.tv.ui.screens.stream

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.debrid.DebridStreamPresentation
import com.nuvio.tv.core.debrid.DebridStreamFormatter
import com.nuvio.tv.core.debrid.DebridStreamTemplateEngine
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.party.PartyRepository
import com.nuvio.tv.core.party.PartyUiState
import com.nuvio.tv.core.plugin.PluginManager
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.core.torrent.TorrentSettings
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import com.nuvio.tv.data.local.StreamBadgeSettingsDataStore
import com.nuvio.tv.data.mediaserver.ServerStreams
import com.nuvio.tv.data.repository.StreamSearchRequestKey
import com.nuvio.tv.data.repository.StreamSearchSessionCache
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.DebridSettings
import com.nuvio.tv.domain.model.DebridStreamPreferences
import com.nuvio.tv.domain.model.DebridStreamVisualTag
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.MetaRepository
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StreamSearchRetryViewModelTest {
    @get:Rule val mainDispatcher = MainDispatcherRule()

    @Test fun `explicit retry replaces a cached provider failure with a fresh successful search`() = runTest {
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
        arguments: Map<String, String> = mapOf("profileId" to "1", "videoId" to "fixture",
            "contentType" to "movie", "title" to "Fixture", "manualSelection" to "true")
    ) {
        private val context = mockk<Context>(relaxed = true)
        private val debridStore = mockk<DebridSettingsDataStore>(relaxed = true) {
            every { settings } returns debridSettings
            every { activeProfileId } returns MutableStateFlow(1)
            every { activeProfileSelectionRevision } returns 1L
            every { activeCredentialRevision } returns 1L
        }
        private val playerStore = mockk<PlayerSettingsDataStore> {
            every { playerSettings } returns flowOf(PlayerSettings(streamAutoPlayTimeoutSeconds = 0))
        }
        private val badgeStore = mockk<StreamBadgeSettingsDataStore> {
            every { settings } returns flowOf(StreamBadgeSettings())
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
            mockk(relaxed = true), mockk(relaxed = true), badgeStore, mockk(relaxed = true), torrentStore,
            watchProgress, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            presentation, mockk(relaxed = true), mockk(relaxed = true), debridStore,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), serverStreams, mockk(relaxed = true), party,
            mockk(relaxed = true), SavedStateHandle(arguments))
        private val models = ViewModelStore().apply { put("fixture", vm) }

        fun close() {
            vm.cancelStreamsLoad()
            models.clear()
        }
    }

    private fun source() = Stream("Recovered source", null, null, "https://fixture.invalid/video.mkv",
        null, null, null, null, null, "Fixture", null)
}
