package com.nuvio.tv.ui.screens.stream

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import com.nuvio.tv.MainDispatcherRule
import com.nuvio.tv.core.debrid.DebridStreamPresentation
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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

    private fun repository(cache: StreamSearchSessionCache, results: () -> List<AddonStreams>): StreamRepository =
        mockk(relaxed = true) {
            every { getStreamsFromAllAddons(any(), any(), any(), any(), any()) } answers {
                cache.observe(StreamSearchRequestKey(1, "movie", "fixture", null, null, "fixture"),
                    forceRefresh = arg(4)) { flow { emit(NetworkResult.Success(results())) } }
            }
        }

    private class Fixture(repository: StreamRepository) {
        private val context = mockk<Context>(relaxed = true)
        private val debridStore = mockk<DebridSettingsDataStore>(relaxed = true) {
            every { settings } returns MutableStateFlow(DebridSettings())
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
        private val presentation = mockk<DebridStreamPresentation> {
            every { rankAll(any(), any(), any(), any()) } answers { firstArg() }
        }
        val vm = StreamScreenViewModel(context, repository, addons, plugins, meta, playerStore,
            mockk(relaxed = true), mockk(relaxed = true), badgeStore, mockk(relaxed = true), torrentStore,
            watchProgress, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            presentation, mockk(relaxed = true), mockk(relaxed = true), debridStore,
            mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
            mockk(relaxed = true), serverStreams, mockk(relaxed = true), party,
            mockk(relaxed = true), SavedStateHandle(mapOf("profileId" to "1", "videoId" to "fixture",
                "contentType" to "movie", "title" to "Fixture", "manualSelection" to "true")))
        private val models = ViewModelStore().apply { put("fixture", vm) }

        fun close() {
            vm.cancelStreamsLoad()
            models.clear()
        }
    }

    private fun source() = Stream("Recovered source", null, null, "https://fixture.invalid/video.mkv",
        null, null, null, null, null, "Fixture", null)
}
