package com.lyricautopsy.app.library

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Highlight ranges are built from persisted UTF-16 offsets, so they must be
 * clamped/ordered here instead of throwing when a line text changed.
 */
class LexemeHighlightingTest {
    private val style = SpanStyle(background = Color.Yellow)

    @Test
    fun `spans map to the exact text ranges`() {
        val text = "Every memory seems to linger in the dark."
        val ranges = validHighlightRanges(
            text,
            listOf(
                LexemeHighlightSpan(6, 12),
                LexemeHighlightSpan(13, 28),
                LexemeHighlightSpan(29, 40),
            ),
        )

        assertEquals(listOf(6..11, 13..27, 29..39), ranges)
        assertEquals("memory", text.substring(ranges[0].first, ranges[0].last + 1))
        // A phrase keeps its multi-word span, inner spaces included.
        assertEquals("seems to linger", text.substring(ranges[1].first, ranges[1].last + 1))
        assertEquals("in the dark", text.substring(ranges[2].first, ranges[2].last + 1))
    }

    @Test
    fun `undrawable offsets are dropped instead of crashing`() {
        val text = "Linger"
        val ranges = validHighlightRanges(
            text,
            listOf(
                LexemeHighlightSpan(-3, 4),
                LexemeHighlightSpan(3, 3),
                LexemeHighlightSpan(40, 50),
                LexemeHighlightSpan(0, 6),
            ),
        )

        assertEquals(listOf(0..5), ranges)
    }

    @Test
    fun `annotated line carries one style per occurrence`() {
        val text = "Linger, linger"
        val annotated = buildHighlightedLine(
            text,
            listOf(LexemeHighlightSpan(0, 6), LexemeHighlightSpan(8, 14)),
            style,
        )

        assertEquals(text, annotated.text)
        assertEquals(2, annotated.spanStyles.size)
        assertEquals(0, annotated.spanStyles[0].start)
        assertEquals(6, annotated.spanStyles[0].end)
        assertEquals(8, annotated.spanStyles[1].start)
        assertEquals(14, annotated.spanStyles[1].end)
        assertTrue(annotated.spanStyles.all { it.item.background == Color.Yellow })
    }

    @Test
    fun `no spans leaves plain text`() {
        val annotated = buildHighlightedLine("Plain line", emptyList(), style)
        assertEquals("Plain line", annotated.text)
        assertTrue(annotated.spanStyles.isEmpty())
    }
}
