package com.lyricautopsy.app.lyricimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 09: reliable span mapping, JSON shape and rejection rules.
 * Spans are zero-based half-open UTF-16 offsets on the FINAL original.
 */
class ReliableInlineSpansTest {

    private val emojiSource = "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home\n"

    @Test
    fun `a repeated word after a supplementary character keeps its own offset`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = emojiSource,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )
        val row = reviewed.rows.single()
        assertEquals("Hold me close 😀 go go home", row.normalizedOriginal)
        assertEquals(
            listOf(
                LrcReliableSpan(0, 19, 12_000L),
                LrcReliableSpan(20, 22, 12_350L),
                LrcReliableSpan(23, 27, 12_800L),
            ),
            row.reliableSpans,
        )
        assertEquals("go", row.normalizedOriginal.substring(20, 22))
        assertEquals("go", row.normalizedOriginal.substring(0, 19).takeLast(2))
        // The raw marker list is unchanged and still carries every original time.
        assertEquals(listOf(12_000L, 12_350L, 12_800L), row.originalInlineTimingMs)
    }

    @Test
    fun `compact json is ordered with integer utf16 half open fields`() {
        val spans = listOf(
            LrcReliableSpan(0, 19, 12_000L),
            LrcReliableSpan(20, 22, 12_350L),
        )
        assertEquals(
            "[{\"utf16Start\":0,\"utf16End\":19,\"timeMs\":12000}," +
                "{\"utf16Start\":20,\"utf16End\":22,\"timeMs\":12350}]",
            ReliableInlineSpans.serialize(spans),
        )
        assertEquals(spans, ReliableInlineSpans.deserialize(ReliableInlineSpans.serialize(spans)))
        assertNull(ReliableInlineSpans.serialize(emptyList()))
        assertNull(ReliableInlineSpans.deserialize(null))
        assertNull(ReliableInlineSpans.deserialize("{bad json"))
        assertNull(ReliableInlineSpans.deserialize("[{\"utf16Start\":0.5}]"))
    }

    @Test
    fun `surrogate splitting and reversed or out of bounds spans are rejected`() {
        val text = "😀 go"
        // [1,2) would cut between the high and low surrogate of the emoji.
        assertFalse(ReliableInlineSpans.structurallyValid(listOf(LrcReliableSpan(1, 2, 1L)), text))
        assertTrue(ReliableInlineSpans.structurallyValid(listOf(LrcReliableSpan(0, 2, 1L)), text))
        assertFalse(ReliableInlineSpans.structurallyValid(listOf(LrcReliableSpan(4, 3, 1L)), text))
        assertFalse(ReliableInlineSpans.structurallyValid(listOf(LrcReliableSpan(4, 6, 1L)), text))
        assertFalse(
            ReliableInlineSpans.structurallyValid(
                listOf(LrcReliableSpan(0, 2, 1L), LrcReliableSpan(1, 3, 2L)), text,
            ),
        )
        assertTrue(ReliableInlineSpans.splitsSurrogate(text, 1))
        assertFalse(ReliableInlineSpans.splitsSurrogate(text, 2))
    }

    @Test
    fun `split mapping keeps original markers and drops translation only markers`() {
        val source = "[00:12.00]<00:12.20>Hold me close<00:12.60> | <00:13.00>抱紧我<00:13.50>\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = " | ",
        )
        val row = reviewed.rows.single()
        assertEquals("Hold me close", row.normalizedOriginal)
        assertEquals("抱紧我", row.translationText)
        // <00:12.60> sits at the split boundary and <00:13.00>/<00:13.50>
        // belong to the translation: none may become a word span.
        assertEquals(listOf(LrcReliableSpan(0, 13, 12_200L)), row.reliableSpans)
        // The serialized marker list still keeps the original original-side tags.
        assertEquals(listOf(12_200L, 12_600L), row.originalInlineTimingMs)
    }

    @Test
    fun `markers at or after the split boundary never enter the original`() {
        // view "hello | world": the separator starts at index 5.
        val spans = ReliableInlineSpans.fromSplitView(
            view = "hello | world",
            markers = listOf(
                ReliableInlineSpans.ViewTimeMarker(0, 1L),
                ReliableInlineSpans.ViewTimeMarker(5, 2L),
                ReliableInlineSpans.ViewTimeMarker(8, 3L),
            ),
            boundaryStart = 5,
            finalOriginal = "hello",
        )
        assertEquals(listOf(LrcReliableSpan(0, 5, 1L)), spans)

        // A marker whose text is absent from the final original is not fabricated.
        val missing = ReliableInlineSpans.fromSplitView(
            view = "hello | world",
            markers = listOf(ReliableInlineSpans.ViewTimeMarker(0, 1L)),
            boundaryStart = 5,
            finalOriginal = "GOODBYE",
        )
        assertEquals(emptyList<LrcReliableSpan>(), missing)
    }

    @Test
    fun `split markers retain source positions after whitespace cleanup and untimed prefix`() {
        val parsed = ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]go <00:02.00>go\t<00:03.00>走\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = "\t",
        ).rows.single()
        assertEquals("go go", parsed.normalizedOriginal)
        assertEquals("走", parsed.translationText)
        assertEquals(listOf(LrcReliableSpan(3, 5, 2_000L)), parsed.reliableSpans)

        val spans = ReliableInlineSpans.fromSplitView(
            view = "go go\t走",
            markers = listOf(
                ReliableInlineSpans.ViewTimeMarker(3, 2_000L),
                ReliableInlineSpans.ViewTimeMarker(6, 3_000L),
            ),
            boundaryStart = 5,
            finalOriginal = "go go",
        )
        assertEquals(listOf(LrcReliableSpan(3, 5, 2_000L)), spans)

        val afterEmojiAndCollapsedSpaces = ReliableInlineSpans.fromSplitView(
            view = "😀 go  go\t走",
            markers = listOf(
                ReliableInlineSpans.ViewTimeMarker(7, 2_000L),
                ReliableInlineSpans.ViewTimeMarker(10, 3_000L),
            ),
            boundaryStart = 9,
            finalOriginal = "😀 go go",
        )
        assertEquals(listOf(LrcReliableSpan(6, 8, 2_000L)), afterEmojiAndCollapsedSpaces)
    }

    @Test
    fun `file and line offsets are applied once to stored span times`() {
        val source = "[offset:+500][00:12.00]<+250><00:12.00>go <00:12.35>go <00:12.80>home\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )
        val row = reviewed.rows.single()
        assertEquals(12_750L, row.startTimeMs)
        assertEquals(
            listOf(12_750L, 13_100L, 13_550L),
            row.reliableSpans.map { it.timeMs },
        )
        assertEquals(listOf(0, 3, 6), row.reliableSpans.map { it.utf16Start })
        assertEquals(listOf(12_750L, 13_100L, 13_550L), row.originalInlineTimingMs)
    }

    @Test
    fun `unreliable parser ranges leave the mapping absent`() {
        // A bare timestamp list has no text ranges: no spans can be derived.
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]go go home\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )
        assertTrue(reviewed.rows.single().reliableSpans.isEmpty())
        assertNull(ReliableInlineSpans.serialize(reviewed.rows.single().reliableSpans))
    }
}
