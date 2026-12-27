package com.nuvio.tv.ui.screens.detail

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.NextToWatch
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.ui.theme.NuvioTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the production hero and episode shelf with local artwork, without account or network setup. */
@RunWith(AndroidJUnit4::class)
class DetailsPresentationTvTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun seriesRevealsSeasonShelfBeforeScrollingAndRestoresSourcesFocus() {
        val meta = fixture(series = true)
        var sources = 0
        var plays = 0
        var restoreSources by mutableIntStateOf(0)
        var playFocusRestores = 0
        var sourceFocusRestores = 0
        setContent {
            val play = remember { FocusRequester() }
            val source = remember { FocusRequester() }
            val season = remember { FocusRequester() }
            LazyColumn {
                item(key = "hero") {
                    hero(meta, play, source, restoreSources, { plays++ }, { sources++ },
                        { playFocusRestores++ }, { sourceFocusRestores++ })
                }
                item(key = "season_tabs") {
                    SeasonTabs(listOf(1, 2), 1, {}, selectedTabFocusRequester = season,
                        upFocusRequester = play)
                }
                item(key = "episodes_1") {
                    EpisodesRow(meta.videos, onEpisodeClick = {}, onToggleEpisodeWatched = {},
                        upFocusRequester = season)
                }
            }
        }
        compose.onNodeWithText("Season 1").assertIsDisplayed()
        compose.onNodeWithText("Resume S1 E2").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.runOnIdle { playFocusRestores = 0; sourceFocusRestores = 0 }
        compose.onNodeWithText("Sources").performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle {
            assertEquals(1, sources); assertEquals(0, plays)
            assertEquals(0, playFocusRestores); assertEquals(1, sourceFocusRestores)
        }
        compose.onNodeWithText("Resume S1 E2").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.runOnIdle { restoreSources++ }
        compose.onNodeWithText("Sources").assertIsFocused()
        compose.runOnIdle { assertEquals(1, playFocusRestores); assertEquals(2, sourceFocusRestores) }
        capture("details-series-artless-sources")
    }

    @Test fun movieArtworkKeepsTitleAndPlaybackWithinTheFirstFold() {
        val meta = fixture(series = false).copy(background = artwork())
        setContent { hero(meta) }
        compose.onNodeWithText(meta.name).assertIsDisplayed()
        compose.onNodeWithText("Sources").assertIsDisplayed()
        val root = compose.onNodeWithTag("details_fixture").fetchSemanticsNode().boundsInRoot
        val hero = compose.onNodeWithTag("details_hero").fetchSemanticsNode().boundsInRoot
        val title = compose.onNodeWithText(meta.name).fetchSemanticsNode().boundsInRoot
        val play = compose.onNodeWithText("Resume").fetchSemanticsNode().boundsInRoot
        assertTrue("Title precedes playback", title.bottom < play.top)
        assertTrue("Hero leaves room for the next shelf", hero.bottom < root.bottom)
        capture("details-movie-artwork")
    }

    @Test fun portraitPosterFallbackKeepsTheUpperSubjectVisible() {
        val poster = artwork(portrait = true)
        val meta = fixture(series = false).copy(poster = poster, background = poster)
        setContent { hero(meta) }
        val pane = compose.onNodeWithTag("details_hero_artwork")
        compose.waitUntil(timeoutMillis = 5_000) {
            val pixels = pane.captureToImage().toPixelMap()
            val sample = pixels[pixels.width / 2, pixels.height / 4]
            sample.red > 0.8f || sample.blue > 0.8f
        }
        val pixels = pane.captureToImage().toPixelMap()
        assertTrue("The subject near the top of a portrait poster stays visible",
            pixels[pixels.width / 2, pixels.height / 4].red > 0.8f)
        compose.onNodeWithText("Sources").assertIsDisplayed()
        capture("details-movie-portrait-fallback")
    }

    @Test fun longArtlessTitleAndPlaybackFitWithLargeTextAndRtl() {
        val meta = fixture(series = false).copy(name = "A quiet river through the old forest and beyond the mountains")
        setContent(fontScale = 1.3f, rtl = true) { hero(meta) }
        compose.onNodeWithText(meta.name).assertIsDisplayed()
        compose.onNodeWithText("Sources").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.RequestFocus)
        compose.onNodeWithText("Sources").assertIsFocused()
        val root = compose.onNodeWithTag("details_fixture").fetchSemanticsNode().boundsInRoot
        listOf(meta.name, "Resume", "Start from beginning", "Sources").forEach { text ->
            val bounds = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
            assertTrue("$text stays inside the viewport", root.contains(bounds.topLeft) && root.contains(bounds.bottomRight))
        }
        capture("details-movie-artless-large-rtl")
    }

    @Test fun failedArtworkReturnsItsSpaceWithoutLosingTheFocusedSourcesAction() {
        val meta = fixture(series = false).copy(background = "/missing/details-artwork.png")
        var sources = 0
        setContent { hero(meta, onSources = { sources++ }) }
        compose.onNodeWithText("Sources").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag("details_hero_artwork").fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithText(meta.name).assertIsDisplayed()
        compose.onNodeWithText("Sources").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(1, sources) }
        capture("details-movie-failed-artwork")
    }

    @Test fun laterSeasonKeepsRemoteFocusWhenEnteringAndLeavingTheEpisodeShelf() {
        val meta = fixture(series = true).copy(background = artwork())
        var selectedSeason by mutableIntStateOf(8)
        setContent {
            val play = remember { FocusRequester() }
            val selected = remember { FocusRequester() }
            val firstEpisode = remember(selectedSeason) { FocusRequester() }
            val videos = meta.videos.map { it.copy(id = "fixture:$selectedSeason:${it.episode}", season = selectedSeason) }
            LazyColumn {
                item(key = "hero") { hero(meta, play = play) }
                item(key = "season_tabs") {
                    SeasonTabs((1..12).toList(), selectedSeason, { selectedSeason = it },
                        selectedTabFocusRequester = selected, upFocusRequester = play,
                        downFocusRequester = firstEpisode)
                }
                item(key = "episodes_$selectedSeason") {
                    EpisodesRow(videos, onEpisodeClick = {}, onToggleEpisodeWatched = {},
                        episodeFocusRequesters = mutableMapOf(videos.first().id to firstEpisode),
                        upFocusRequester = selected)
                }
            }
        }
        compose.onNodeWithText("Season 8").performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.waitUntil(timeoutMillis = 5_000) { selectedSeason == 9 }
        compose.onNodeWithText("Season 9").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        compose.onNodeWithText("Chapter 2").assertIsDisplayed().assertIsFocused()
        capture("details-series-artwork-episodes")
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithText("Season 9").assertIsFocused()
    }

    @Test fun episodeSetupNeedsASecondSelectAndBackKeepsTheChosenCard() {
        val videos = fixture(series = true).videos
        val setup = instrumentation.targetContext.getString(R.string.hero_set_up_playback)
        val setupRequests = mutableListOf<String>()
        setContent {
            EpisodesRow(videos,
                onEpisodeClick = { error("No playable source") },
                canPlayEpisode = { false },
                onSetupPlayback = { setupRequests += it.id },
                onToggleEpisodeWatched = { error("Setup must not mark an episode watched") },
                upFocusRequester = remember { FocusRequester() })
        }
        val card = compose.onNodeWithText("Chapter 3")
        fun assertSetupFocused() {
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodes(hasText(setup) and isFocused()).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithText(setup).assertIsDisplayed().assertIsFocused()
        }
        card.performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertSetupFocused()
        compose.runOnIdle { assertTrue(setupRequests.isEmpty()) }
        press(KeyEvent.KEYCODE_BACK)
        card.assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertSetupFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf("fixture:1:3"), setupRequests) }
        compose.onNodeWithText(setup).assertDoesNotExist()
    }

    @Test fun episodeSetupRespectsProfileChangesAndSkipsPlayableVideos() {
        val videos = fixture(series = true).videos
        val setup = instrumentation.targetContext.getString(R.string.hero_set_up_playback)
        var mayConfigure by mutableStateOf(true)
        val selections = mutableListOf<String>()
        setContent {
            EpisodesRow(videos,
                onEpisodeClick = { selections += it.id },
                canPlayEpisode = { it.episode == 2 },
                onSetupPlayback = if (mayConfigure) ({ _: Video -> error("Unexpected setup request") }) else null,
                onToggleEpisodeWatched = { error("Unexpected watched action") },
                upFocusRequester = remember { FocusRequester() })
        }
        compose.onNodeWithText("Chapter 2").performSemanticsAction(SemanticsActions.RequestFocus)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(setup).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf("fixture:1:2"), selections) }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        compose.onNodeWithText("Chapter 3").assertIsFocused()
        compose.runOnIdle { mayConfigure = false }
        compose.waitForIdle()
        compose.onNodeWithText("Chapter 3").assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.onNodeWithText(setup).assertDoesNotExist()
        // The caller handles unavailable titles for profiles without source management.
        compose.runOnIdle { assertEquals(listOf("fixture:1:2", "fixture:1:3"), selections) }
    }

    @Composable private fun hero(
        meta: Meta,
        play: FocusRequester? = null,
        source: FocusRequester? = null,
        restoreSources: Int = 0,
        onPlay: () -> Unit = {},
        onSources: () -> Unit = {},
        onPlayFocused: () -> Unit = {},
        onSourcesFocused: () -> Unit = {}
    ) {
        val series = meta.type == ContentType.SERIES
        HeroContentSection(meta, meta.videos.firstOrNull(),
            NextToWatch(null, true, if (series) "fixture:1:2" else meta.id,
                if (series) 1 else null, if (series) 2 else null, if (series) "Resume S1 E2" else "Resume"),
            onPlayClick = onPlay, onSourcesClick = onSources, onStartFromBeginning = {},
            sourcesFocusRequester = source, restoreSourcesFocusToken = restoreSources,
            playButtonFocusRequester = play, isInLibrary = false, onToggleLibrary = {},
            onPlayFocusRestored = onPlayFocused, onSourcesFocusRestored = onSourcesFocused,
            onLibraryLongPress = {}, isMovieWatched = false, isMovieWatchedPending = false,
            onToggleMovieWatched = {})
    }

    private fun fixture(series: Boolean) = Meta("fixture:details", if (series) ContentType.SERIES else ContentType.MOVIE,
        name = if (series) "The quiet river" else "Beyond the mountains", poster = null,
        posterShape = PosterShape.POSTER, background = null, logo = null,
        description = "A journey through remote valleys brings an unexpected discovery and a chance to begin again.",
        releaseInfo = "2026", imdbRating = 8.2f, genres = listOf("Adventure", "Drama"), runtime = "102 min",
        director = listOf("Alex River"), cast = emptyList(), videos = if (series) (2..4).map {
            Video("fixture:1:$it", "Chapter $it", "2020-01-01", null, season = 1, episode = it,
                overview = "The journey continues along the river.")
        } else emptyList(), country = null, awards = null, language = null, links = emptyList())

    private fun setContent(fontScale: Float = 1f, rtl: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale),
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                NuvioTheme {
                    Box(Modifier.fillMaxSize().background(NuvioTheme.colors.Background).testTag("details_fixture")) { content() }
                }
            }
        }
    }

    private fun artwork(portrait: Boolean = false): String {
        val bitmap = Bitmap.createBitmap(if (portrait) 480 else 960, if (portrait) 720 else 540, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        if (portrait) {
            canvas.drawColor(Color.BLUE)
            canvas.drawRect(0f, 0f, 480f, 240f, Paint().apply { color = Color.RED })
        } else {
            canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 960f, 540f,
                Color.rgb(18, 63, 70), Color.rgb(170, 110, 62), Shader.TileMode.CLAMP) })
            canvas.drawCircle(760f, 150f, 90f, Paint().apply { color = Color.rgb(225, 192, 138) })
            canvas.drawRect(0f, 390f, 960f, 540f, Paint().apply { color = Color.rgb(15, 42, 49) })
        }
        val file = File(instrumentation.targetContext.cacheDir, "details-fixture-artwork-$portrait.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return file.absolutePath
    }

    private fun press(key: Int) { instrumentation.sendKeyDownUpSync(key); compose.waitForIdle() }
    private fun capture(name: String) {
        compose.waitForIdle()
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(instrumentation.targetContext.getExternalFilesDir(null)!!, "$name.png").outputStream().use {
            check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        screenshot.recycle()
    }
}
