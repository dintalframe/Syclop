package com.nuvio.tv.ui.components

import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.SourceSearchDiagnostics
import com.nuvio.tv.domain.model.SourceSearchReason
import com.nuvio.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceSearchChipUpdatesTest {
    @Test fun `empty and failed diagnostic groups never become selectable source chips`() {
        val groups = listOf(
            AddonStreams("Empty", null, emptyList(), SourceSearchDiagnostics(complete = true)),
            AddonStreams("Failed", null, emptyList(), SourceSearchDiagnostics(failed = 1, complete = true,
                counts = mapOf(SourceSearchReason.TIMEOUT to 1))),
            AddonStreams("Pending", null, emptyList(), SourceSearchDiagnostics(complete = false)))
        assertEquals(listOf(SourceChipItem("Empty", SourceChipStatus.EMPTY), SourceChipItem("Failed", SourceChipStatus.ERROR),
            SourceChipItem("Pending", SourceChipStatus.LOADING)), sourceChipsForGroups(emptyList(), groups))
    }

    @Test fun `partial provider failure retains a selectable chip for existing rows and stable order`() {
        val row = Stream("Available", null, null, "https://fixture.invalid/row.mp4", null, null, null, null, null, "Fixture", null)
        val groups = listOf(AddonStreams("Fixture", null, listOf(row), SourceSearchDiagnostics(failed = 1, complete = false)))
        val existing = listOf(SourceChipItem("Earlier", SourceChipStatus.EMPTY), SourceChipItem("Fixture", SourceChipStatus.ERROR))
        assertEquals(listOf(SourceChipItem("Earlier", SourceChipStatus.EMPTY), SourceChipItem("Fixture", SourceChipStatus.SUCCESS)),
            sourceChipsForGroups(existing, groups))
    }
}
