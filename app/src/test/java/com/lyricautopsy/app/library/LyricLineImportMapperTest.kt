package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricLineImportMapperTest {
    @Test
    fun `translation-side negative offset does not change stored original interval`() {
        val reviewed = com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder.build(
            sourceText = "[00:01.00]Go\t<-2000>走\n[00:03.00]Next",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "TAB",
        )

        val lines = LyricLineImportMapper.from(reviewed, durationMs = 5_000L, versionUuid = "v1")

        assertEquals(listOf(1_000L, 3_000L), lines.map { it.startTimeMs })
        assertEquals(3_000L, lines.first().endTimeMs)
        assertEquals("走", lines.first().translationText)
    }
    @Test
    fun `ordinary lrc keeps raw layers and derives end from next start`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "Hello", "[00:01.00]Hello", lineNumber = 3),
                parsed(3_000L, "World", "[00:03.00]World", lineNumber = 5),
                parsed(5_000L, "Again", "[00:05.00]Again", lineNumber = 9),
            ),
            durationMs = 8_000L,
        )

        assertEquals(listOf(1, 2, 3), lines.map { it.lineOrder })
        assertEquals(listOf(3, 5, 9), lines.map { it.rawLineNumber })
        assertEquals("[00:01.00]Hello", lines[0].rawText)
        assertEquals("Hello", lines[0].normalizedText)
        assertEquals(1_000L, lines[0].rawStartTimeMs)
        assertNull(lines[0].rawEndTimeMs)
        assertEquals(3_000L, lines[0].endTimeMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, lines[0].timingSource)

        assertEquals(5_000L, lines[1].endTimeMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, lines[1].timingSource)

        assertEquals(8_000L, lines[2].endTimeMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, lines[2].timingSource)
        assertTrue(lines.all { it.validityState == LyricLineValidityState.VALID.storageKey })
    }

    @Test
    fun `inline word timing stays in its own layer and never becomes a raw end`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(
                    startTimeMs = 1_000L,
                    text = "Stay",
                    rawLine = "[00:01.00]<00:01.30>Stay<00:01.60>",
                    lineNumber = 1,
                    inlineTimingMs = listOf(1_300L, 1_600L),
                ),
                parsed(
                    startTimeMs = 3_000L,
                    text = "Awhile",
                    rawLine = "[00:03.00]<00:03.20>Awhile<00:03.50>",
                    lineNumber = 2,
                    inlineTimingMs = listOf(3_200L, 3_500L),
                ),
            ),
            durationMs = 5_000L,
        )

        // Word timing is serialized separately and adds no raw end time.
        assertEquals("1300,1600", lines[0].inlineTimingMs)
        assertNull(lines[0].rawEndTimeMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, lines[0].timingSource)
        // The end is the next line's start, not the last word timestamp.
        assertEquals(3_000L, lines[0].endTimeMs)

        assertNull(lines[1].rawEndTimeMs)
        assertEquals("3200,3500", lines[1].inlineTimingMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, lines[1].timingSource)
        // Last line: no successor, so the track duration is the end.
        assertEquals(5_000L, lines[1].endTimeMs)
        assertTrue(lines.all { it.validityState == LyricLineValidityState.VALID.storageKey })
    }

    @Test
    fun `explicit lrc line end is the only source of a raw end`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(
                    startTimeMs = 1_000L,
                    text = "Stay",
                    rawLine = "[00:01.00]Stay",
                    endTimeMs = 1_600L,
                ),
            ),
            durationMs = 8_000L,
        )

        val line = lines.single()
        assertEquals(1_600L, line.rawEndTimeMs)
        assertEquals(1_600L, line.endTimeMs)
        assertEquals(LyricTimingSource.RAW.storageKey, line.timingSource)
    }

    @Test
    fun `final line without explicit end uses track duration and keeps it out of raw`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(
                    startTimeMs = 7_000L,
                    text = "Fade",
                    rawLine = "[00:07.00]<00:09.00>Fade",
                    inlineTimingMs = listOf(9_000L),
                ),
            ),
            durationMs = 8_000L,
        )

        val finalLine = lines.single()
        assertNull(finalLine.rawEndTimeMs)
        assertEquals(8_000L, finalLine.endTimeMs)
        // The word layer keeps its own value untouched.
        assertEquals("9000", finalLine.inlineTimingMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, finalLine.timingSource)
        // A word timestamp past the track end is still bad timing data.
        assertEquals(LyricLineValidityState.INVALID_TIMING.storageKey, finalLine.validityState)
    }

    @Test
    fun `unknown duration uses final line start without inventing an end`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "One", "[00:01.00]One"),
                parsed(3_000L, "Two", "[00:03.00]Two"),
            ),
            durationMs = null,
        )

        assertEquals(3_000L, lines[0].endTimeMs)
        assertEquals(3_000L, lines[1].endTimeMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, lines[1].timingSource)
        assertTrue(lines.all { it.validityState == LyricLineValidityState.VALID.storageKey })
    }

    @Test
    fun `negative reversed and reversed inline timings are invalid while equal starts stay valid`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(-1L, "Negative", "[00:00.00]Negative", lineNumber = 1),
                parsed(5_000L, "First", "[00:05.00]First", lineNumber = 2),
                parsed(5_000L, "Duplicate", "[00:05.00]Duplicate", lineNumber = 3),
                parsed(3_000L, "Reversed", "[00:03.00]Reversed", lineNumber = 4),
                parsed(
                    startTimeMs = 8_000L,
                    text = "BadInline",
                    rawLine = "[00:08.00]<00:07.00>BadInline",
                    lineNumber = 5,
                    inlineTimingMs = listOf(7_000L),
                ),
            ),
            durationMs = 20_000L,
        )

        assertEquals(
            listOf(
                LyricLineValidityState.INVALID_TIMING.storageKey,
                LyricLineValidityState.VALID.storageKey,
                LyricLineValidityState.VALID.storageKey,
                LyricLineValidityState.INVALID_TIMING.storageKey,
                LyricLineValidityState.INVALID_TIMING.storageKey,
            ),
            lines.map { it.validityState },
        )
        assertEquals(-1L, lines[0].startTimeMs)
        // Equal starts share the next strictly greater start as their end.
        assertEquals(8_000L, lines[1].endTimeMs)
        assertEquals(8_000L, lines[2].endTimeMs)
        assertEquals(8_000L, lines[3].endTimeMs)
        // Inline word timing 7s sits before the 8s line start, so it never becomes
        // the raw or normalized end; the normalized end falls back to the duration.
        assertNull(lines[4].rawEndTimeMs)
        assertEquals(20_000L, lines[4].endTimeMs)
        assertEquals("7000", lines[4].inlineTimingMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, lines[4].timingSource)
    }

    @Test
    fun `per line languages override parsed values and stay independent`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "Hello", "[00:01.00]Hello").copy(lineLanguage = "ja"),
                parsed(3_000L, "こんにちは", "[00:03.00]こんにちは"),
            ),
            durationMs = 8_000L,
            lineLanguages = listOf("en", "ja"),
        )

        assertEquals(listOf("en", "ja"), lines.map { it.language })
    }

    @Test
    fun `missing line language entries fall back to parsed language`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "Hello", "[00:01.00]Hello").copy(lineLanguage = "ja"),
                parsed(3_000L, "World", "[00:03.00]World"),
            ),
            durationMs = 8_000L,
            lineLanguages = listOf("en"),
        )

        assertEquals("en", lines[0].language)
        assertNull(lines[1].language)
    }

    @Test
    fun `repeated text inside one track gets incrementing duplicate ordinals`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "Every memory seems to linger", "[00:01.00]Every memory seems to linger"),
                parsed(3_000L, "Every memory seems to linger", "[00:03.00]Every memory seems to linger"),
            ),
            durationMs = 8_000L,
            lineLanguages = listOf("en", "en"),
        )

        assertEquals(
            listOf(
                "en|Every memory seems to linger|1",
                "en|Every memory seems to linger|2",
            ),
            lines.map { it.lineKey },
        )
    }

    @Test
    fun `the same text in different languages starts its own ordinal at one`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "Stay", "[00:01.00]Stay"),
                parsed(3_000L, "Stay", "[00:03.00]Stay"),
                parsed(5_000L, "Stay", "[00:05.00]Stay"),
            ),
            durationMs = 8_000L,
            lineLanguages = listOf("en", "ja", "en"),
        )

        assertEquals(
            listOf("en|Stay|1", "ja|Stay|1", "en|Stay|2"),
            lines.map { it.lineKey },
        )
    }

    @Test
    fun `a line with no language still gets a key`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(parsed(1_000L, "Hello", "[00:01.00]Hello")),
            durationMs = 8_000L,
        )

        assertEquals("|Hello|1", lines.single().lineKey)
    }

    @Test
    fun `line keys are stable across a re parse`() {
        val first = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "Hello", "[00:01.00]Hello"),
                parsed(3_000L, "Hello", "[00:03.00]Hello"),
                parsed(5_000L, "World", "[00:05.00]World"),
            ),
            durationMs = 8_000L,
            lineLanguages = listOf("en", "en", "en"),
        )
        val second = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "Hello", "[00:01.00]Hello"),
                parsed(3_000L, "Hello", "[00:03.00]Hello"),
                parsed(5_000L, "World", "[00:05.00]World"),
            ),
            durationMs = 8_000L,
            lineLanguages = listOf("en", "en", "en"),
        )

        assertEquals(first.map { it.lineKey }, second.map { it.lineKey })
    }

    @Test
    fun `raw source row normalized text line number and translation fields are mapped separately`() {
        val sourceRow = "  [00:01.00] Hello  "
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                ParsedLyricLine(
                    startTimeMs = 1_000L,
                    text = "Hello",
                    rawLine = "[00:01.00] Hello",
                    lineNumber = 4,
                    endTimeMs = 1_500L,
                    inlineTimingMs = listOf(1_100L),
                    rawSourceLine = sourceRow,
                    sourceRowStartOffset = 10,
                    sourceRowEndOffset = 10 + sourceRow.length,
                ),
            ),
            durationMs = 8_000L,
            lineLanguages = listOf("en"),
            versionUuid = "version-a",
        )

        val line = lines.single()
        assertEquals(sourceRow, line.rawText)
        assertEquals("[00:01.00] Hello", line.rawText.trim())
        assertEquals("Hello", line.normalizedText)
        assertEquals(4, line.rawLineNumber)
        assertEquals(1_000L, line.rawStartTimeMs)
        assertEquals(1_500L, line.rawEndTimeMs)
        assertEquals(LyricTimingSource.RAW.storageKey, line.timingSource)
        assertEquals("en", line.language)
        assertEquals("1100", line.inlineTimingMs)
        assertEquals("version-a", line.versionUuid)
        assertNull(line.translationText)
        assertNull(line.translationRow)
        assertNull(line.inlineRangesJson)
        assertEquals("en|Hello|1", line.lineKey)
    }

    @Test
    fun `line keys are assigned per version and duplicates reset per version`() {
        val sourceLines = listOf(
            parsed(1_000L, "Go", "[00:01.00]Go"),
            parsed(3_000L, "Go", "[00:03.00]Go"),
            parsed(5_000L, "Home", "[00:05.00]Home"),
        )
        val firstVersion = LyricLineImportMapper.map(
            lines = sourceLines,
            durationMs = 8_000L,
            lineLanguages = listOf("en", "en", "en"),
            versionUuid = "version-a",
        )
        val secondVersion = LyricLineImportMapper.map(
            lines = sourceLines,
            durationMs = 8_000L,
            lineLanguages = listOf("en", "en", "en"),
            versionUuid = "version-b",
        )

        assertEquals(listOf("en|Go|1", "en|Go|2", "en|Home|1"), firstVersion.map { it.lineKey })
        assertEquals(firstVersion.map { it.lineKey }, secondVersion.map { it.lineKey })
        assertTrue(firstVersion.all { it.versionUuid == "version-a" })
        assertTrue(secondVersion.all { it.versionUuid == "version-b" })
        assertEquals(firstVersion.size, firstVersion.map { it.lineKey }.distinct().size)
        assertEquals(secondVersion.size, secondVersion.map { it.lineKey }.distinct().size)
    }

    @Test
    fun `reviewed split rows persist translations separately without changing originals or keys`() {
        val reviewed = com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]<00:12.20>Hold me close<00:12.60> | <00:13.00>抱紧我<00:13.50>\n" +
                "[00:17.00]Let the streetlights lead us home\n",
            audioFileName = "Fixture.flac",
            lyricsFileName = "fixture.lrc",
            splitRule = "CUSTOM",
            separator = " | ",
        ).withLanguageConfirmation("en", false)

        val lines = LyricLineImportMapper.from(reviewed, durationMs = 60_000L, versionUuid = "version-a")

        assertEquals(2, lines.size)
        assertEquals("Hold me close", lines[0].normalizedText)
        assertEquals("抱紧我", lines[0].translationText)
        assertEquals(1, lines[0].translationRow)
        assertEquals("[00:12.00]<00:12.20>Hold me close<00:12.60> | <00:13.00>抱紧我<00:13.50>", lines[0].rawText)
        assertEquals("12200,12600", lines[0].inlineTimingMs)
        assertEquals("en|Hold me close|1", lines[0].lineKey)
        assertNull(lines[1].translationText)
        assertNull(lines[1].translationRow)
        assertEquals("Let the streetlights lead us home", lines[1].normalizedText)
        assertEquals(17_000L, lines[0].endTimeMs)
        // Ticket 09: the original-side inline time maps to one reliable span;
        // the translation-side markers produce no span and no extra line.
        assertEquals(
            "[{\"utf16Start\":0,\"utf16End\":13,\"timeMs\":12200}]",
            lines[0].inlineRangesJson,
        )
        assertNull(lines[1].inlineRangesJson)
    }

    @Test
    fun `equal starts outside same time stay separate valid lines with the next strictly greater end`() {
        val source = "[00:12.00]First\n[00:12.00]Second\n[00:12.00]Third\n[00:17.00]Later\n"
        val reviewed = com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
        )
        val lines = LyricLineImportMapper.from(reviewed, durationMs = 20_000L, versionUuid = "version-a")

        assertEquals(4, lines.size)
        assertEquals(listOf(12_000L, 12_000L, 12_000L, 17_000L), lines.map { it.startTimeMs })
        assertEquals(listOf(17_000L, 17_000L, 17_000L, 20_000L), lines.map { it.endTimeMs })
        assertEquals(listOf("First", "Second", "Third", "Later"), lines.map { it.normalizedText })
        assertTrue(lines.all { it.validityState == LyricLineValidityState.VALID.storageKey })
        assertTrue(lines.all { it.translationText == null && it.translationRow == null })
        assertEquals(listOf("en|First|1", "en|Second|1", "en|Third|1", "en|Later|1"), lines.map { it.lineKey })
    }

    @Test
    fun `equal starts keep explicit ends and reversed times remain invalid`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "A", "[00:01.00]A", lineNumber = 1),
                parsed(1_000L, "B", "[00:01.00]B", lineNumber = 2, endTimeMs = 1_400L),
                parsed(1_000L, "C", "[00:01.00]C", lineNumber = 3),
                parsed(3_000L, "D", "[00:03.00]D", lineNumber = 4),
                parsed(2_000L, "Backwards", "[00:02.00]Backwards", lineNumber = 5),
            ),
            durationMs = 8_000L,
        )

        assertEquals(1_400L, lines[1].rawEndTimeMs!!)
        assertEquals(1_400L, lines[1].endTimeMs)
        assertEquals(LyricTimingSource.RAW.storageKey, lines[1].timingSource)
        assertEquals(3_000L, lines[0].endTimeMs)
        assertEquals(3_000L, lines[2].endTimeMs)
        assertEquals(8_000L, lines[3].endTimeMs)
        assertEquals(
            listOf(
                LyricLineValidityState.VALID.storageKey,
                LyricLineValidityState.VALID.storageKey,
                LyricLineValidityState.VALID.storageKey,
                LyricLineValidityState.VALID.storageKey,
                LyricLineValidityState.INVALID_TIMING.storageKey,
            ),
            lines.map { it.validityState },
        )
    }

    @Test
    fun `reliable spans persist as compact json on the original only`() {
        val reviewed = com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder.build(
            sourceText = "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home | " +
                "<00:13.00>抱紧我\n",
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = "CUSTOM",
            separator = " | ",
        ).withLanguageConfirmation("en", false)
        val lines = LyricLineImportMapper.from(reviewed, durationMs = 60_000L, versionUuid = "v9")

        val original = lines.single()
        assertEquals("Hold me close 😀 go go home", original.normalizedText)
        assertEquals("抱紧我", original.translationText)
        // The original-side marker list is untouched; translation tags are absent.
        assertEquals("12000,12350,12800", original.inlineTimingMs)
        assertEquals(
            "[{\"utf16Start\":0,\"utf16End\":19,\"timeMs\":12000}," +
                "{\"utf16Start\":20,\"utf16End\":22,\"timeMs\":12350}," +
                "{\"utf16Start\":23,\"utf16End\":27,\"timeMs\":12800}]",
            original.inlineRangesJson,
        )
        assertEquals(
            listOf(0, 20, 23),
            LyricLineImportMapper.deserializeInlineRangesJson(original.inlineRangesJson)
                ?.map { it.utf16Start },
        )
    }

    @Test
    fun `no reliable mapping leaves inline ranges null`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "go go home", "[00:01.00]go go home", inlineTimingMs = listOf(1_000L)),
            ),
            durationMs = 5_000L,
        )
        assertNull(lines.single().inlineRangesJson)
        assertNull(LyricLineImportMapper.deserializeInlineRangesJson(null))
    }

    private fun parsed(
        startTimeMs: Long,
        text: String,
        rawLine: String,
        lineNumber: Int = 1,
        endTimeMs: Long? = null,
        inlineTimingMs: List<Long> = emptyList(),
    ) = ParsedLyricLine(
        startTimeMs = startTimeMs,
        text = text,
        rawLine = rawLine,
        lineNumber = lineNumber,
        endTimeMs = endTimeMs,
        inlineTimingMs = inlineTimingMs,
    )
}
