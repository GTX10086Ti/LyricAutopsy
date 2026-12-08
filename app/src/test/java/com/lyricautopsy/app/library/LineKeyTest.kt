package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import org.junit.Assert.assertEquals
import org.junit.Test

class LineKeyTest {
    @Test
    fun `key is language pipe text pipe ordinal`() {
        assertEquals(
            "en|Every memory seems to linger|1",
            LineKey.of("en", "Every memory seems to linger", 1),
        )
    }

    @Test
    fun `null language becomes an empty segment`() {
        assertEquals("|Hello|1", LineKey.of(null, "Hello", 1))
    }

    @Test
    fun `blank keys are derived and repeated text is numbered from one`() {
        val assigned = LineKey.assign(
            listOf(
                line(trackId = 1L, text = "Hey", language = "en"),
                line(trackId = 1L, text = "Hey", language = "en"),
                line(trackId = 1L, text = "Ho", language = "en"),
            ),
        )

        assertEquals(
            listOf("en|Hey|1", "en|Hey|2", "en|Ho|1"),
            assigned.map { it.lineKey },
        )
    }

    @Test
    fun `an existing non blank key is never overwritten`() {
        val mapped = line(trackId = 0L, text = "Hey", language = "en")
            .copy(lineKey = "en|mapped elsewhere|7")

        val assigned = LineKey.assign(
            listOf(mapped, line(trackId = 0L, text = "Hey", language = "en")),
        )

        assertEquals("en|mapped elsewhere|7", assigned[0].lineKey)
        // The blank sibling is numbered from its own content, so it takes the
        // first ordinal of its group — which the mapped key does not occupy —
        // and the two keys stay distinct.
        assertEquals("en|Hey|1", assigned[1].lineKey)
        assertEquals(
            assigned.size,
            assigned.map { it.lineKey }.toSet().size,
        )
    }

    @Test
    fun `a blank line before a keyed sibling does not reuse its ordinal`() {
        val assigned = LineKey.assign(
            listOf(
                line(trackId = 0L, text = "x", language = "en"),
                line(trackId = 0L, text = "x", language = "en").copy(lineKey = "en|x|1"),
            ),
        )

        assertEquals("en|x|2", assigned[0].lineKey)
        assertEquals("en|x|1", assigned[1].lineKey)
        assertEquals(
            assigned.size,
            assigned.map { it.lineKey }.toSet().size,
        )
    }

    @Test
    fun `a mixed batch numbers the blank lines around the reserved key`() {
        val reserved = "en|x|2"
        val assigned = LineKey.assign(
            listOf(
                line(trackId = 0L, text = "x", language = "en").copy(lineKey = reserved),
                line(trackId = 0L, text = "x", language = "en"),
                line(trackId = 0L, text = "x", language = "en"),
            ),
        )

        val derived = assigned.drop(1).map { it.lineKey }

        // Uniqueness plus "none of the reserved keys", so the assertion does not
        // lock the order in which the blank lines are numbered.
        assertEquals(2, derived.toSet().size)
        assertEquals(emptySet<String>(), derived.filter { it.isBlank() || it == reserved }.toSet())
        assertEquals(setOf("en|x|1", "en|x|3"), derived.toSet())
    }

    @Test
    fun `different languages count their own ordinals`() {
        val assigned = LineKey.assign(
            listOf(
                line(trackId = 1L, text = "Stay", language = "en"),
                line(trackId = 1L, text = "Stay", language = null),
                line(trackId = 1L, text = "Stay", language = "ja"),
                line(trackId = 1L, text = "Stay", language = null),
            ),
        )

        assertEquals(
            listOf("en|Stay|1", "|Stay|1", "ja|Stay|1", "|Stay|2"),
            assigned.map { it.lineKey },
        )
    }

    @Test
    fun `each track keeps its own duplicate counter`() {
        val assigned = LineKey.assign(
            listOf(
                line(trackId = 1L, text = "Chorus", language = "en"),
                line(trackId = 2L, text = "Chorus", language = "en"),
                line(trackId = 1L, text = "Chorus", language = "en"),
                line(trackId = 2L, text = "Chorus", language = "en"),
            ),
        )

        assertEquals(
            listOf("en|Chorus|1", "en|Chorus|1", "en|Chorus|2", "en|Chorus|2"),
            assigned.map { it.lineKey },
        )
    }

    @Test
    fun `assigning leaves every other field untouched`() {
        val original = line(trackId = 1L, text = "Hey", language = "en")

        assertEquals(original, LineKey.assign(listOf(original)).single().copy(lineKey = ""))
        assertEquals("en|Hey|1", LineKey.assign(listOf(original)).single().lineKey)
    }

    private fun line(
        trackId: Long,
        text: String,
        language: String?,
    ) = LyricLineEntity(
        trackId = trackId,
        lineOrder = 1,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = 1,
        rawText = "[00:01.00]$text",
        startTimeMs = 1_000L,
        endTimeMs = 3_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )
}
