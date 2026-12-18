package com.lyricautopsy.app.lyricimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LyricsContentFingerprintTest {
    @Test
    fun `published vector matches exact compact json and sha256`() {
        val source = "[00:12.00]Go\t走"
        val rows = listOf(
            LyricsDigestRow(
                startTimeMs = 12_000L,
                explicitEndTimeMs = null,
                normalizedOriginal = "Go",
                translationText = "走",
            ),
        )

        val json = LyricsContentFingerprint.compactJson(source, rows)

        assertEquals(
            """["lyrics-v1","[00:12.00]Go\t走",[[12000,null,"Go","走",[],[]]]]""",
            json,
        )
        assertEquals(
            "99dd8f0b7d576c2e105615ada5a79ca5121808b3d0b0539e72bb33a01d8d885d",
            LyricsContentFingerprint.calculate(source, rows),
        )
        assertEquals(
            LyricsContentFingerprint.PUBLISHED_VECTOR_SHA256,
            LyricsContentFingerprint.calculate(source, rows),
        )
    }

    @Test
    fun `normalized source removes one leading bom and converts crlf and cr to lf`() {
        assertEquals("line1\nline2\n", LyricsContentFingerprint.normalizeSource("\uFEFFline1\r\nline2\r"))
        assertEquals("\uFEFFline1\n", LyricsContentFingerprint.normalizeSource("\uFEFF\uFEFFline1\r\n"))
        assertEquals("a\nb\nc\n", LyricsContentFingerprint.normalizeSource("a\rb\r\nc\n"))
    }

    @Test
    fun `rows serialize explicit end inline times null translation and reliable spans in fixed order`() {
        val source = "s"
        val rows = listOf(
            LyricsDigestRow(
                startTimeMs = 1_000L,
                explicitEndTimeMs = 1_500L,
                normalizedOriginal = "Go \"now\"",
                translationText = null,
                originalInlineTimingMs = listOf(1_100L, 1_200L),
                reliableSpans = listOf(LrcReliableSpan(0, 2, 1_100L)),
            ),
        )

        assertEquals(
            """["lyrics-v1","s",[[1000,1500,"Go \"now\"",null,[1100,1200],[[0,2,1100]]]]]""",
            LyricsContentFingerprint.compactJson(source, rows),
        )
    }

    @Test
    fun `digest excludes filenames labels and ids but includes output fields`() {
        val source = "\uFEFF[00:01.00]Hello\r\n"
        val otherSource = "[00:01.00]Hello\n"
        val first = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "a.flac",
            lyricsFileName = "a.lrc",
            primaryLanguage = "en",
        )
        val second = ReviewedLyricsBuilder.build(
            sourceText = otherSource,
            audioFileName = "b.mp3",
            lyricsFileName = "b.lrc",
            primaryLanguage = "ja",
            isMixedLanguage = true,
        )
        assertEquals(first.contentFingerprint, second.contentFingerprint)

        val rows = listOf(LyricsDigestRow(1_000L, null, "Hello"))
        assertEquals(
            LyricsContentFingerprint.calculate(otherSource, rows),
            first.contentFingerprint,
        )
        assertNotEquals(
            first.contentFingerprint,
            LyricsContentFingerprint.calculate(otherSource, rows.map { it.copy(translationText = "你好") }),
        )
        assertNotEquals(
            first.contentFingerprint,
            LyricsContentFingerprint.calculate(otherSource, rows.map { it.copy(explicitEndTimeMs = 2_000L) }),
        )
        assertNotEquals(
            first.contentFingerprint,
            LyricsContentFingerprint.calculate(otherSource, rows.map { it.copy(originalInlineTimingMs = listOf(1_500L)) }),
        )
        assertNotEquals(
            first.contentFingerprint,
            LyricsContentFingerprint.calculate(otherSource, rows.map { it.copy(reliableSpans = listOf(LrcReliableSpan(0, 1, 1_000L))) }),
        )
        assertNotEquals(
            first.contentFingerprint,
            LyricsContentFingerprint.calculate("[00:02.00]Hello\n", rows),
        )
    }
}
