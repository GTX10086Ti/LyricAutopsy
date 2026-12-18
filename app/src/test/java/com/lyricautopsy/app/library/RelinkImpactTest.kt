package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelinkImpactTest {
    @Test fun `shorter recording counts all version lines and clips once without shifting`() {
        val impact = calculateRelinkImpact(10_000, 5_000, mapOf(
            "a" to listOf(RelinkTimeRange(1_000, 2_000), RelinkTimeRange(4_000, 5_500)),
            "b" to listOf(RelinkTimeRange(7_000, 8_000)),
        ), listOf(RelinkTimeRange(7_000, 9_000), RelinkTimeRange(1_000, 3_000)))
        assertEquals(2, impact.unavailableLines)
        assertEquals(1, impact.unavailableClips)
        assertTrue(impact.requiresWarning)
    }

    @Test fun `unknown proposed duration warns when saved ranges exist`() {
        val impact = calculateRelinkImpact(10_000, null, mapOf("v" to listOf(RelinkTimeRange(1, 2))), emptyList())
        assertEquals(1, impact.unavailableLines)
        assertTrue(impact.requiresWarning)
    }
}
