package com.lyricautopsy.app.study

import com.lyricautopsy.app.data.LineLexeme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket 15 pure policy: marker spans, readable status labels and zero-count reasons. */
class StudyReaderPolicyTest {
    @Test
    fun statusLabelsDeriveFromPreferenceMasteryAndScope() {
        assertEquals("范围内", studyStatusLabel(row()))
        assertEquals("范围外", studyStatusLabel(row(inScope = 0)))
        assertEquals("已掌握", studyStatusLabel(row(familiarity = "KNOWN")))
        assertEquals("强制学习", studyStatusLabel(row(preference = "FORCE")))
        assertEquals("忽略", studyStatusLabel(row(preference = "IGNORE", inScope = 0)))
        // Mastery still wins over a force exception, matching the marker rule.
        assertEquals(
            "已掌握",
            studyStatusLabel(row(preference = "FORCE", familiarity = "KNOWN")),
        )
        assertEquals("范围外", studyStatusLabel(null))
    }

    @Test
    fun markedSpansKeepEveryEligibleOccurrenceIncludingRepeats() {
        val lexemes = listOf(
            lexeme(1L, 10L, "Happy", 0, 5),
            lexeme(2L, 20L, "quiet", 13, 18),
            lexeme(3L, 10L, "Happy", 19, 24),
            lexeme(4L, 30L, "rain", 25, 29),
        )
        val spans = markedSpans(
            lexemes = lexemes,
            markedLexemeIds = setOf(10L, 30L),
            lineText = "Happy in the quiet Happy rain",
        )
        assertEquals(listOf("Happy", "Happy", "rain"), spans.map { it.surface })
        assertEquals(listOf(0, 19, 25), spans.map { it.utf16Start })
        assertEquals(listOf(1L, 3L, 4L), spans.map { it.occurrenceId })

        assertTrue(markedSpans(lexemes, emptySet(), "Happy in the quiet Happy rain").isEmpty())
        // Out-of-range persisted offsets are ignored, never drawn.
        assertEquals(
            listOf("Happy"),
            markedSpans(lexemes, setOf(10L), "Happy").map { it.surface },
        )
    }

    @Test
    fun scopeSummaryAndZeroReasonsExplainEveryZeroCase() {
        val eligible = TrackScopeSummary(totalLexemes = 8, inScopeLexemes = 4, markedLexemes = 3)
        val text = studyScopeSummaryText(eligible)
        assertTrue(text.contains("本曲 8 词"))
        assertTrue(text.contains("范围内 4"))
        assertTrue(text.contains("可标记 3"))
        assertNull(studyScopeZeroReason(eligible))

        assertTrue(
            studyScopeZeroReason(TrackScopeSummary(0, 0, 0))!!.contains("没有可标记"),
        )
        assertTrue(
            studyScopeZeroReason(TrackScopeSummary(8, 0, 0))!!.contains("未选择分组或已忽略"),
        )
        assertTrue(
            studyScopeZeroReason(TrackScopeSummary(8, 4, 0))!!.contains("均已掌握"),
        )
    }

    private fun row(
        preference: String = "FOLLOW",
        familiarity: String = "UNKNOWN",
        inScope: Int = 1,
        marked: Int = if (inScope == 1 && familiarity != "KNOWN") 1 else 0,
    ) = StudyScopeRow(
        lexemeId = 1L,
        language = "en",
        normalizedForm = "happy",
        preference = preference,
        familiarity = familiarity,
        dueAt = null,
        inScope = inScope,
        marked = marked,
        isNew = marked,
        isDue = 0,
    )

    private fun lexeme(
        occurrenceId: Long,
        lexemeId: Long,
        surface: String,
        start: Int,
        end: Int,
    ) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = lexemeId,
        lyricLineId = 1L,
        lineOrder = 1,
        language = "en",
        surface = surface,
        utf16Start = start,
        utf16End = end,
        normalizedForm = surface.lowercase(),
        displayForm = surface,
        partOfSpeech = null,
        ipa = null,
        reading = null,
        baseMeaning = null,
        meaningSource = null,
        contextualMeaning = null,
        provenance = null,
    )
}
