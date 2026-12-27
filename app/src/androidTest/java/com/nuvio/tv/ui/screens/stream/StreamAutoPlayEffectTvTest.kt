package com.nuvio.tv.ui.screens.stream

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.nuvio.tv.data.local.PlayerPreference
import com.nuvio.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StreamAutoPlayEffectTvTest {
    @get:Rule val compose = createComposeRule()

    private val url = "https://fixture.invalid/video.mp4"
    private val source = Stream("Source", null, null, url, null, null, null, null, null, "Fixture", null)
    private val cached = StreamPlaybackInfo(url, "Title", "Source", null, false, false, null,
        null, null, null, "movie", null, null, null, null, "fixture", null, null, null, null, 1)

    @Test fun cachedLinkWaitsForExternalPlayerPreference() =
        launchOnce(StreamScreenUiState(autoPlayPlaybackInfo = cached), PlayerPreference.EXTERNAL)

    @Test fun preselectedSourceWaitsForInternalPlayerPreference() =
        launchOnce(StreamScreenUiState(autoPlayStream = source), PlayerPreference.INTERNAL)

    @Test fun restoredChoiceUsesAskEveryTimeExactlyOnce() =
        launchOnce(StreamScreenUiState(autoPlayPlaybackInfo = cached), PlayerPreference.ASK_EVERY_TIME)

    @Test fun cancelledSourceIsNotResurrectedWhenThePreferenceArrives() {
        val ui = mutableStateOf(StreamScreenUiState(autoPlayStream = source))
        val preference = mutableStateOf<PlayerPreference?>(null)
        var count = 0
        compose.setContent { StreamAutoPlayEffect(ui.value, preference.value) { count++ } }
        compose.runOnIdle { ui.value = StreamScreenUiState() }
        compose.runOnIdle { preference.value = PlayerPreference.INTERNAL }
        compose.runOnIdle { assertEquals(0, count) }
    }

    private fun launchOnce(initial: StreamScreenUiState, desired: PlayerPreference) {
        val ui = mutableStateOf(initial)
        val preference = mutableStateOf<PlayerPreference?>(null)
        val launches = mutableListOf<PlayerPreference>()
        compose.setContent { StreamAutoPlayEffect(ui.value, preference.value) { launches += it } }
        compose.runOnIdle {
            assertEquals(emptyList<PlayerPreference>(), launches)
            preference.value = desired
        }
        compose.runOnIdle {
            assertEquals(listOf(desired), launches)
            ui.value = initial.copy(isLoading = false)
            preference.value = if (desired == PlayerPreference.INTERNAL) PlayerPreference.EXTERNAL else PlayerPreference.INTERNAL
        }
        compose.runOnIdle { assertEquals(listOf(desired), launches) }
    }
}
