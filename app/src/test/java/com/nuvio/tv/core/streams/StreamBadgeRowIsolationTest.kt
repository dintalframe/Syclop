package com.nuvio.tv.core.streams

import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBadge
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamBadgeRowIsolationTest {
    private val presenter = StreamBadgePresentation(mockk())
    private val rules = StreamBadgeRules(listOf(StreamBadgeImport("fixture",
        listOf(StreamBadgeFilter(name = "HD", pattern = "1080p")))))

    @Test fun `disabled badge rules never scan the source list`() = runTest {
        var scans = 0
        SourceStreamBadgeWork().process(flowOf(StreamBadgeSettings()), presenter, current = { true },
            rows = { scans++; emptyList() }, publish = { error("no badge update expected") })
        assertEquals(0, scans)
    }

    @Test fun `equal provider badge names keep their own style across rows and refreshes`() {
        val first = StreamBadge("Available", tagStyle = "native-service:one", tagColor = "#225588")
        val other = StreamBadge("Available", tagStyle = "native-service:two", tagColor = "#448866")
        assertEquals(first, apply(first).first())
        assertEquals(other, apply(other).first())
        assertEquals(first, apply(first).first())
    }

    @Test fun `an existing native badge wins when an imported matcher uses the same label`() {
        val native = StreamBadge("HD", tagStyle = "native-fact")
        assertEquals(listOf(native), apply(native))
    }

    private fun apply(badge: StreamBadge): List<StreamBadge> {
        val stream = Stream("Release 1080p", null, null, null, null, null, null, null, null,
            "Fixture", null, badges = listOf(badge))
        return presenter.apply(listOf(AddonStreams("Fixture", null, listOf(stream))), rules)
            .single().streams.single().badges
    }
}
