package com.nuvio.tv.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StreamStableKeyTest {
    private val row = Stream("Fixture", "Example", null, "https://fixture.invalid/private",
        null, null, null, null, null, "Fixture provider", null)

    @Test fun `repeated lookups and duplicate occurrences read the immutable source only once`() {
        var reads = 0
        val sources = object : AbstractList<String>() {
            override val size = 1
            override fun get(index: Int): String {
                require(index == 0)
                reads++
                return "source"
            }
        }
        val stream = row.copy(sources = sources)
        val original = stream.stableKey()
        repeat(10) {
            assertEquals(original, stream.stableKey(0))
            assertEquals(original.substringBefore('|') + "|12", stream.stableKey(12))
        }
        assertEquals(1, reads)
    }

    @Test fun `a copy never inherits an identity computed for different playback inputs`() {
        val initial = row.stableKey()
        assertEquals(66, initial.length)
        assertFalse(initial.contains("private"))
        assertNotEquals(initial, row.copy(url = "https://fixture.invalid/new").stableKey())
        assertNotEquals(initial, row.copy(fileIdx = 2).stableKey())
        assertNotEquals(initial, row.copy(nativeKitsuProofCacheKey = "another-proof").stableKey())
        assertEquals(initial, row.copy(addonLogo = "new-logo").stableKey())
        assertEquals(row.copy(), row)
    }
}
