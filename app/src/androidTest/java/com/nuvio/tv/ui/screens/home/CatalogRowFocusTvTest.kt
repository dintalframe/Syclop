package com.nuvio.tv.ui.screens.home

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.tv.material3.Text
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.components.CatalogRowSection
import com.nuvio.tv.ui.components.PosterCardDefaults
import com.nuvio.tv.ui.components.rememberVisibleRowFocusIndex
import com.nuvio.tv.ui.theme.NuvioTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogRowFocusTvTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fallbackPrefersVisibleCardsAndExcludesTheLoadingSlot() {
        val last = mutableIntStateOf(-1)
        val count = mutableIntStateOf(3)
        var classic: Int? = null
        var grid: Int? = null
        compose.setContent {
            val list = rememberLazyListState()
            val first = rememberVisibleRowFocusIndex(list, count.intValue, last, savedIndex = 1)
            val nearest = rememberVisibleRowFocusIndex(list, count.intValue, last, nearestIfHidden = true)
            SideEffect {
                classic = first
                grid = nearest
            }
            LazyRow(modifier = Modifier.width(250.dp), state = list) {
                items(4) { Spacer(Modifier.size(100.dp)) }
            }
        }
        compose.runOnIdle {
            assertEquals(1 to 0, classic to grid)
            last.intValue = 2
        }
        compose.runOnIdle {
            assertEquals(2 to 2, classic to grid)
            count.intValue = 2
        }
        compose.runOnIdle {
            assertEquals(0 to 1, classic to grid)
            count.intValue = 0
        }
        compose.runOnIdle { assertEquals(null to null, classic to grid) }
    }

    @Test fun classicShelfSettlesAfterLoadingAndRestoresTheSelectedCard() {
        val before = FocusRequester()
        val shelf = FocusRequester()
        val shown = mutableStateOf(false)
        val data = mutableStateOf(row(loading = true))
        val played = mutableListOf<String>()
        compose.setContent {
            NuvioTheme {
                AnimatedVisibility(visible = shown.value) {
                    LazyColumn {
                        item { Text("Resume", Modifier.focusRequester(before).focusable()) }
                        item {
                            CatalogRowSection(
                                catalogRow = data.value,
                                onItemClick = { id, _, _ -> played += id },
                                posterCardStyle = PosterCardDefaults.Style.copy(width = 104.dp, height = 156.dp),
                                rowFocusRequester = shelf,
                                upFocusRequester = before,
                                listState = rememberLazyListState()
                            )
                        }
                    }
                }
            }
        }
        compose.runOnIdle { shown.value = true }
        val resume = compose.onNodeWithText("Resume")
        resume.performSemanticsAction(SemanticsActions.RequestFocus)
        compose.runOnIdle { data.value = row(loading = false) }
        resume.assertIsFocused()
        compose.runOnIdle { shelf.requestFocus() }
        card(0).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        card(1).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_UP)
        resume.assertIsFocused()
        compose.runOnIdle { shelf.requestFocus() }
        card(1).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        compose.runOnIdle { assertEquals(listOf("id-1"), played) }
    }

    private fun press(code: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        compose.waitForIdle()
    }

    private fun card(index: Int) =
        compose.onNode(hasClickAction() and hasContentDescription("Movie $index"))

    private fun row(loading: Boolean): CatalogRow {
        val pkg = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        return CatalogRow("fixture", "Fixture", "https://fixture.example", "movies", "Movies",
            ContentType.MOVIE, isLoading = loading, hasMore = false, items = List(12) { index ->
                MetaPreview(
                    id = if (loading) "__placeholder_$index" else "id-$index",
                    type = ContentType.MOVIE, name = "Movie $index",
                    poster = if (loading) PLACEHOLDER_IMAGE_URL else "android.resource://$pkg/drawable/syclop_primary_head_512",
                    posterShape = PosterShape.POSTER, background = null, logo = null,
                    description = null, releaseInfo = null, imdbRating = null, genres = emptyList()
                )
            })
    }
}
