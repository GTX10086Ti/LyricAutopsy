package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 11 JVM contract: highlighting and deep links resolve against one
 * active-version snapshot only. The same position yields each version's own
 * timing, and a stale line id from another version never falls back by ordinal.
 */
class ActiveLyricSelectionTest {
    @Test
    fun samePositionHighlightsEachVersionsOwnTiming() {
        val versionA = contexts(
            line(id = 1L, version = "version-a", order = 1, startMs = 1_000L),
            line(id = 2L, version = "version-a", order = 2, startMs = 5_000L),
            line(id = 3L, version = "version-a", order = 3, startMs = 9_000L),
        )
        val versionB = contexts(
            line(id = 4L, version = "version-b", order = 1, startMs = 2_000L),
            line(id = 5L, version = "version-b", order = 2, startMs = 7_000L),
            line(id = 6L, version = "version-b", order = 3, startMs = 11_000L),
        )

        // At 6 s version A is on its second line; version B starts later.
        assertEquals(1, activeLineIndexAt(versionA, 6_000L))
        assertEquals(0, activeLineIndexAt(versionB, 6_000L))
        // At 8 s version B's second line is highlighted by its own start time.
        assertEquals(1, activeLineIndexAt(versionB, 8_000L))
        assertEquals(1, activeLineIndexAt(versionA, 8_000L))
        // Before every start the first active line is the safe index.
        assertEquals(0, activeLineIndexAt(versionB, 0L))
        assertEquals(0, activeLineIndexAt(emptyList(), 5_000L))
    }

    @Test
    fun staleDeepLinkFromAnotherVersionDoesNotLandByOrdinalOrKey() {
        val versionB = contexts(
            line(id = 11L, version = "version-b", order = 1, startMs = 2_000L, key = "en|one|1"),
            line(id = 12L, version = "version-b", order = 2, startMs = 7_000L, key = "en|two|1"),
        )

        // Line id 1 belonged to version A; it is absent from the active snapshot.
        assertNull(activeLineIndexForId(versionB, 1L))
        // Even though the new version has a line at the same ordinal and key,
        // only an exact line identity matches.
        assertEquals(0, activeLineIndexForId(versionB, 11L))
        assertEquals(1, activeLineIndexForId(versionB, 12L))
    }

    @Test
    fun lexemeProjectionsOnlyCombineWithTheirTaggedVersion() {
        val row = lexemeRow(versionUuid = "version-b")

        assertTrue(row.belongsToVersion("version-b"))
        assertFalse(row.belongsToVersion("version-a"))
        // Untagged legacy fakes stay usable only when both sides are blank; a
        // tagged row never matches a missing displayed version.
        assertFalse(row.belongsToVersion(null))
        assertTrue(row.copy(versionUuid = "").belongsToVersion(null))
        assertTrue(row.copy(versionUuid = "").belongsToVersion(""))
        // Fail-closed: a blank row tag never passes for a known displayed version.
        assertFalse(row.copy(versionUuid = "").belongsToVersion("version-a"))
        assertFalse(row.belongsToVersion(""))
        assertFalse(row.belongsToVersion("   "))
    }

    private fun contexts(vararg lines: LyricLineEntity): List<LyricLineContext> =
        lines.mapIndexed { index, line ->
            LyricLineContext(
                current = line,
                previous = lines.getOrNull(index - 1),
                next = lines.getOrNull(index + 1),
            )
        }

    private fun line(
        id: Long,
        version: String,
        order: Int,
        startMs: Long,
        key: String = "en|line $order|1",
    ) = LyricLineEntity(
        lyricLineId = id,
        trackId = 1L,
        versionUuid = version,
        lineOrder = order,
        rawStartTimeMs = startMs,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "line $order",
        startTimeMs = startMs,
        endTimeMs = startMs + 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = "line $order",
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = key,
    )

    private fun lexemeRow(versionUuid: String) = LineLexeme(
        occurrenceId = 1L,
        lexemeId = 2L,
        lyricLineId = 3L,
        lineOrder = 1,
        language = "en",
        surface = "linger",
        utf16Start = 0,
        utf16End = 6,
        normalizedForm = "linger",
        displayForm = "linger",
        partOfSpeech = "verb",
        ipa = null,
        reading = null,
        baseMeaning = null,
        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        contextualMeaning = null,
        provenance = null,
        versionUuid = versionUuid,
    )
}
