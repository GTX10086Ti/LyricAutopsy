package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LineLexeme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 05 pure rules: literal-selection prefill, separate copy values for the
 * selection / recognized headword / reading, action availability with and
 * without a recognized match, phrase support, word bounds and cancellation.
 */
class SelectionTextTest {
    private val nokoruSpan = RecognizedSelectionSpan(
        lexemeId = 7L,
        occurrenceId = 11L,
        surface = "残って",
        utf16Start = 0,
        utf16End = 3,
        headword = "残る",
        reading = "のこる",
    )

    @Test
    fun `selection prefill keeps the literal text and leaves optional fields blank`() {
        val snapshot = SelectionSnapshot(
            text = "残って 夜",
            languageTag = "ja",
            start = 0,
            end = 3,
            recognized = listOf(nokoruSpan),
        )
        val prefill = requireNotNull(selectionPrefill(snapshot, fallbackLanguage = "en"))
        assertEquals("ja", prefill.language)
        assertEquals("残って", prefill.headword)
        assertEquals("", prefill.meaning)
        assertEquals("", prefill.partOfSpeech)
        assertEquals("", prefill.writtenReading)
        assertEquals("", prefill.recallCue)

        val draft = prefill.toDraft()
        assertTrue(draft.includeInStudyScope)
        assertTrue(LexemeCreationPolicy.validate(draft).isValid)
    }

    @Test
    fun `phrase selection can stand alone as a headword`() {
        val snapshot = SelectionSnapshot(
            text = "残っている",
            languageTag = "ja",
            start = 0,
            end = 5,
        )
        val prefill = requireNotNull(selectionPrefill(snapshot))
        assertEquals("残っている", prefill.headword)
        val values = LexemeCreationPolicy.confirmedValues(prefill.toDraft())
        assertEquals("残っている", values.displayForm)
        assertEquals("残っている", values.normalizedForm)
        assertNull(values.baseMeaning)
        assertNull(values.reading)
    }

    @Test
    fun `language comes from the surface and falls back when absent`() {
        val english = SelectionSnapshot("paper moon", "en", 0, 10)
        assertEquals("en", selectionPrefill(english)?.language)
        val unsupported = SelectionSnapshot("bonjour", "fr", 0, 7)
        assertEquals("ja", selectionPrefill(unsupported, fallbackLanguage = "ja")?.language)
        val noLanguage = SelectionSnapshot("残って", null, 0, 3)
        assertEquals("", selectionPrefill(noLanguage)?.language)
        assertFalse(LexemeCreationPolicy.validate(noLanguage.let { selectionPrefill(it)!!.toDraft() }).isValid)
    }

    @Test
    fun `copy values are exact and separate for selection headword and reading`() {
        val snapshot = SelectionSnapshot(
            text = "昨日の約束が胸に残って いる",
            languageTag = "ja",
            start = 8,
            end = 11,
            recognized = listOf(nokoruSpan.copy(utf16Start = 8, utf16End = 11)),
        )
        assertEquals("残って", selectionCopyValue(snapshot, SelectionActionKind.COPY_SELECTION))
        assertEquals("残る", selectionCopyValue(snapshot, SelectionActionKind.COPY_HEADWORD))
        assertEquals("のこる", selectionCopyValue(snapshot, SelectionActionKind.COPY_READING))
        assertNull(selectionCopyValue(snapshot, SelectionActionKind.CREATE_LEXEME))
        assertEquals(
            listOf(
                SelectionActionKind.COPY_SELECTION,
                SelectionActionKind.COPY_HEADWORD,
                SelectionActionKind.COPY_READING,
                SelectionActionKind.CREATE_LEXEME,
            ),
            selectionActions(snapshot, allowCreate = true),
        )
        assertEquals(
            listOf(
                SelectionActionKind.COPY_SELECTION,
                SelectionActionKind.COPY_HEADWORD,
                SelectionActionKind.COPY_READING,
            ),
            selectionActions(snapshot, allowCreate = false),
        )
    }

    @Test
    fun `plain selection without a recognized match only copies the exact selection and creates`() {
        val snapshot = SelectionSnapshot("残って 夜", "ja", 4, 5, recognized = listOf(nokoruSpan))
        assertNull(snapshot.matched)
        assertEquals(
            listOf(SelectionActionKind.COPY_SELECTION, SelectionActionKind.CREATE_LEXEME),
            selectionActions(snapshot, allowCreate = true),
        )
        assertEquals("夜", selectionCopyValue(snapshot, SelectionActionKind.COPY_SELECTION))
        assertNull(selectionCopyValue(snapshot, SelectionActionKind.COPY_HEADWORD))
        assertNull(selectionCopyValue(snapshot, SelectionActionKind.COPY_READING))
        assertEquals("夜", selectionPrefill(snapshot)?.headword)
    }

    @Test
    fun `missing reading removes only the reading copy action`() {
        val snapshot = SelectionSnapshot(
            text = "残って",
            languageTag = "ja",
            start = 0,
            end = 3,
            recognized = listOf(nokoruSpan.copy(reading = "  ")),
        )
        assertEquals(
            listOf(
                SelectionActionKind.COPY_SELECTION,
                SelectionActionKind.COPY_HEADWORD,
                SelectionActionKind.CREATE_LEXEME,
            ),
            selectionActions(snapshot, allowCreate = true),
        )
        assertNull(selectionCopyValue(snapshot, SelectionActionKind.COPY_READING))
    }

    @Test
    fun `a selection inside one occurrence maps to it while ambiguous matches never pick a winner`() {
        val inside = SelectionSnapshot("残って", "ja", 1, 3, recognized = listOf(nokoruSpan))
        assertEquals(7L, inside.matched?.lexemeId)
        assertEquals("残る", selectionCopyValue(inside, SelectionActionKind.COPY_HEADWORD))

        val ambiguous = SelectionSnapshot(
            text = "生",
            languageTag = "ja",
            start = 0,
            end = 1,
            recognized = listOf(
                nokoruSpan.copy(lexemeId = 1L, surface = "生", utf16Start = 0, utf16End = 1),
                nokoruSpan.copy(lexemeId = 2L, surface = "生", utf16Start = 0, utf16End = 1),
            ),
        )
        assertNull(ambiguous.matched)
        assertEquals(
            listOf(SelectionActionKind.COPY_SELECTION, SelectionActionKind.CREATE_LEXEME),
            selectionActions(ambiguous, allowCreate = true),
        )

        val wrongSurface = SelectionSnapshot(
            text = "残ります",
            languageTag = "ja",
            start = 0,
            end = 3,
            recognized = listOf(nokoruSpan),
        )
        assertNull(wrongSurface.matched)
    }

    @Test
    fun `cancelled or collapsed selection leaves no actions, copy value or prefill`() {
        val collapsed = SelectionSnapshot("残って", "ja", 2, 2, recognized = listOf(nokoruSpan))
        assertFalse(collapsed.hasSelection)
        assertTrue(selectionActions(collapsed, allowCreate = true).isEmpty())
        assertTrue(selectionActions(null, allowCreate = true).isEmpty())
        assertNull(selectionCopyValue(collapsed, SelectionActionKind.COPY_SELECTION))
        assertNull(selectionPrefill(collapsed))
        assertNull(selectionPrefill(null))

        val whitespace = SelectionSnapshot("   ", "ja", 0, 3)
        assertNull(selectionPrefill(whitespace))
    }

    @Test
    fun `word bounds prefer the recognized occurrence and otherwise select a script run`() {
        assertEquals(
            SelectionBounds(0, 3),
            selectionWordBounds("残って 夜", 1, listOf(nokoruSpan)),
        )
        assertEquals(SelectionBounds(0, 3), selectionWordBounds("残って 夜", 2))
        assertEquals(SelectionBounds(4, 5), selectionWordBounds("残って 夜", 4))
        assertEquals(SelectionBounds(0, 5), selectionWordBounds("残っている", 2))
        assertEquals(SelectionBounds(7, 12), selectionWordBounds("memory seems", 8))
        assertEquals(SelectionBounds(6, 7), selectionWordBounds("memory,", 6))
        assertEquals(SelectionBounds(0, 2), selectionWordBounds("留下 夜晚", 0))
        assertNull(selectionWordBounds("", 0))
    }

    @Test
    fun `recognized spans and readings use kana for Japanese and IPA for English`() {
        assertEquals("のこる", effectiveReading("ja", "のこる", "/no/"))
        assertEquals("/no/", effectiveReading("en", "のこる", "/no/"))
        assertNull(effectiveReading("ja", "  ", null))

        val spans = recognizedSpansOf(
            listOf(
                LineLexeme(
                    occurrenceId = 5L,
                    lexemeId = 9L,
                    lyricLineId = 1L,
                    lineOrder = 1,
                    language = "ja",
                    surface = "残って",
                    utf16Start = 0,
                    utf16End = 3,
                    normalizedForm = "残る",
                    displayForm = "残る",
                    partOfSpeech = "五段動詞",
                    ipa = null,
                    reading = "のこる",
                    baseMeaning = "留下",
                    meaningSource = "DICTIONARY",
                    contextualMeaning = null,
                    provenance = null,
                ),
            ),
        ).single()
        assertEquals("残る", spans.headword)
        assertEquals("のこる", spans.reading)
        assertEquals(5L, spans.occurrenceId)
        assertEquals("残って", spans.surface)
    }
}
