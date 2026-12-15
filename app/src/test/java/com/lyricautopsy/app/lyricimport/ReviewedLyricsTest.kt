package com.lyricautopsy.app.lyricimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ReviewedLyricsTest {
    private val source = "\uFEFF[ti:日本語のタイトル]\r\n" +
        "  [00:01.00]Hello  \r\n" +
        "\r\n" +
        "[00:02.00]<00:02.50>World<00:03.00>\r\n" +
        "[00:04.00][00:05.00]Repeat\r\n"

    @Test
    fun `none rule keeps exact source rows offsets markers and whole originals`() {
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Riverbend_Live.wav",
            lyricsFileName = "晚风双语.lrc",
        )

        assertEquals(source, reviewed.sourceText)
        assertEquals("NONE", reviewed.splitRule)
        assertEquals("Riverbend_Live.wav", reviewed.audioFileName)
        assertEquals("晚风双语.lrc", reviewed.lyricsFileName)
        assertEquals(listOf(1, 2, 3, 4), reviewed.rows.map { it.lineOrder })
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 5_000L), reviewed.rows.map { it.startTimeMs })
        assertEquals(listOf("Hello", "World", "Repeat", "Repeat"), reviewed.rows.map { it.normalizedOriginal })
        assertTrue(reviewed.rows.all { it.translationText == null })
        assertTrue(reviewed.rows.all { it.reliableSpans.isEmpty() })
        assertTrue(reviewed.rows.all { it.explicitEndTimeMs == null })

        // Metadata and blank source rows are skipped; raw row numbers stay one-based.
        assertEquals(listOf(2, 4, 5, 5), reviewed.rows.map { it.rawLineNumber })
        assertEquals("  [00:01.00]Hello  ", reviewed.rows[0].rawSourceRow)
        assertEquals("[00:02.00]<00:02.50>World<00:03.00>", reviewed.rows[1].rawSourceRow)
        assertEquals("[00:04.00][00:05.00]Repeat", reviewed.rows[2].rawSourceRow)
        assertEquals("[00:04.00][00:05.00]Repeat", reviewed.rows[3].rawSourceRow)

        // Source offsets are UTF-16 offsets into the exact decoded document.
        val helloRowStart = source.indexOf("  [00:01.00]Hello  ")
        assertEquals(helloRowStart, reviewed.rows[0].sourceRowStartOffset)
        assertEquals(helloRowStart + "  [00:01.00]Hello  ".length, reviewed.rows[0].sourceRowEndOffset)
        assertEquals("Hello", source.substring(reviewed.rows[0].sourceBodyStartOffset, reviewed.rows[0].sourceBodyEndOffset))

        val worldRowStart = source.indexOf("[00:02.00]<00:02.50>World<00:03.00>")
        assertEquals(worldRowStart, reviewed.rows[1].sourceRowStartOffset)
        assertEquals(
            "<00:02.50>World<00:03.00>",
            source.substring(reviewed.rows[1].sourceBodyStartOffset, reviewed.rows[1].sourceBodyEndOffset),
        )
        assertEquals(listOf("[00:02.00]", "<00:02.50>", "<00:03.00>"), reviewed.rows[1].sourceMarkers.map { it.tagText })
        assertEquals(
            listOf(
                LrcSourceMarkerKind.TIMESTAMP,
                LrcSourceMarkerKind.INLINE_TIME,
                LrcSourceMarkerKind.INLINE_TIME,
            ),
            reviewed.rows[1].sourceMarkers.map { it.kind },
        )
        assertEquals(listOf(2_000L, 2_500L, 3_000L), reviewed.rows[1].sourceMarkers.map { it.rawTimeMs })
        reviewed.rows[1].sourceMarkers.forEach { marker ->
            assertEquals(marker.tagText, source.substring(marker.sourceStartOffset, marker.sourceEndOffset))
        }
        assertEquals(listOf(2_500L, 3_000L), reviewed.rows[1].originalInlineTimingMs)

        // Multi-timestamp expansion shares one source row and all markers.
        assertEquals(
            listOf("[00:04.00]", "[00:05.00]"),
            reviewed.rows[2].sourceMarkers.map { it.tagText },
        )
        assertEquals(reviewed.rows[2].sourceRowStartOffset, reviewed.rows[3].sourceRowStartOffset)
        assertEquals(reviewed.rows[2].sourceMarkers, reviewed.rows[3].sourceMarkers)

        // Digest equals the documented lyrics-v1 calculation over these rows.
        assertEquals(
            LyricsContentFingerprint.calculate(source, reviewed.rows.map { it.toDigestRow() }),
            reviewed.contentFingerprint,
        )
        assertEquals(64, reviewed.contentFingerprint.length)
    }

    @Test
    fun `language detection uses originals only and per line languages stay independent of primary`() {
        val mixedSource = "[ti:日本語のタイトル]\n" +
            "[00:01.00]Hello there\n" +
            "[00:03.00]こんにちは\n" +
            "[00:05.00]世界\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = mixedSource,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            primaryLanguage = "ja",
            isMixedLanguage = true,
        )

        assertEquals(listOf("en", "ja", "ja"), reviewed.lineLanguages)
        assertTrue(reviewed.isMixedLanguage)

        val corrected = reviewed.withLanguageConfirmation("en", false)
        assertEquals("en", corrected.primaryLanguage)
        assertFalse(corrected.isMixedLanguage)
        // Confirming another primary language never rewrites per-line languages.
        assertEquals(listOf("en", "ja", "ja"), corrected.lineLanguages)
        assertEquals(reviewed.rows, corrected.rows)
        assertEquals(reviewed.contentFingerprint, corrected.contentFingerprint)
        assertEquals(reviewed.sourceText, corrected.sourceText)

        val same = reviewed.withLanguageConfirmation("ja", true)
        assertTrue(same === reviewed)

        val englishOnly = ReviewedLyricsBuilder.build(
            sourceText = "[ti:夜]\n[00:01.00]Hello\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )
        assertEquals(listOf("en"), englishOnly.lineLanguages)
        assertEquals("en", LanguageDetectorForTest.primaryOf(mixedSource))
    }

    @Test
    fun `none keeps a tab separated bilingual line whole and does not split`() {
        val tabSource = "[00:12.00]Go\t走"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = tabSource,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )

        assertEquals(1, reviewed.rows.size)
        assertEquals("Go\t走", reviewed.rows.single().normalizedOriginal)
        assertNull(reviewed.rows.single().translationText)
        assertNotEquals(LyricsContentFingerprint.PUBLISHED_VECTOR_SHA256, reviewed.contentFingerprint)
        assertEquals(
            LyricsContentFingerprint.calculate(tabSource, listOf(LyricsDigestRow(12_000L, null, "Go\t走"))),
            reviewed.contentFingerprint,
        )
    }

    @Test
    fun `equivalent normalized sources and different filenames produce equal output`() {
        val withBomCrlf = "\uFEFF[00:01.00]Hello\r\n[00:03.00]World\r\n"
        val plainLf = "[00:01.00]Hello\n[00:03.00]World\n"
        val first = ReviewedLyricsBuilder.build(withBomCrlf, "a.flac", "a.lrc")
        val second = ReviewedLyricsBuilder.build(plainLf, "b.mp3", "b.lrc")

        assertEquals(first.rows.map { it.toDigestRow() }, second.rows.map { it.toDigestRow() })
        assertEquals(first.contentFingerprint, second.contentFingerprint)
    }

    @Test
    fun `invalid source cannot build a reviewed result`() {
        try {
            ReviewedLyricsBuilder.build("[00:xy]Bad", "a.flac", "a.lrc")
            fail("Expected invalid LRC to be rejected")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message.orEmpty().contains("第 1 行"))
        }
    }

    private object LanguageDetectorForTest {
        fun primaryOf(source: String): String? =
            com.lyricautopsy.app.language.LanguageDetector
                .detect(LrcParser.parse(source).let { (it as LrcParseOutcome.Success).result.lines.map { line -> line.text } })
                .primaryLanguage?.tag
    }
}
