package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 14, P13: the two clipboard payloads are pure functions of original
 * lyric lines and their occurrences. Raw line numbers, metadata and translations
 * are not inputs; neither are audio, private notes, ratings or local paths.
 */
class ExternalAnnotationPromptTest {
    private val lines = listOf(
        lyricLine(order = 1, text = "Train Window", start = 820L, end = 1_340L, rawNumber = 40),
        lyricLine(order = 2, text = "go go home", start = 2_000L, end = 3_000L, rawNumber = 41),
        lyricLine(order = 3, text = "GO again", start = 4_000L, end = 5_000L, rawNumber = 42),
        lyricLine(order = 4, text = "Remember your name", start = 7_200L, end = 10_800L, rawNumber = 99),
    )

    private val song = ExternalAnnotationSong(
        title = "After the Rain",
        artist = "Test Artist",
        durationMs = 18_000L,
    )

    @Test
    fun allScopeNumbersOriginalLinesFromOneAndKeepsSungSpelling() {
        val prompt = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.ALL,
            song = song,
            lines = lines,
            targets = emptyList(),
            includeLyrics = true,
        )

        assertTrue(prompt.contains("每个有意义的词或短语"))
        assertTrue(prompt.contains("1. [00:00.820 – 00:01.340] Train Window"))
        assertTrue(prompt.contains("Train Window"))
        assertTrue(prompt.contains("go go home"))
        assertTrue(prompt.contains("GO again"))
        assertTrue(prompt.contains("Remember your name"))
        // Numbering follows prompt order, never raw/source row numbers.
        assertFalse(prompt.contains("40. Train Window"))
        assertFalse(prompt.contains("99. Remember your name"))
        // Raw LRC text is never presented as the sung original.
        assertFalse(prompt.contains("[raw]"))
        assertFalse(prompt.contains("中文翻译"))
        assertFalse(prompt.contains("line 41"))
        assertForbiddenFields(prompt)
    }

    @Test
    fun fullCopyCarriesSongInfoAndAvailableTimesButBasicCopyDoesNot() {
        val basic = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.ALL,
            song = song,
            lines = lines,
            targets = emptyList(),
            includeLyrics = false,
        )
        val full = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.ALL,
            song = song,
            lines = lines,
            targets = emptyList(),
            includeLyrics = true,
        )

        assertTrue(full.startsWith(basic))
        assertFalse(basic.contains("After the Rain · Test Artist"))
        assertTrue(full.contains("After the Rain · Test Artist · 00:18"))
        assertTrue(full.contains("1. [00:00.820 – 00:01.340] Train Window"))
        assertTrue(full.contains("2. [00:02.000 – 00:03.000] go go home"))
        assertTrue(full.contains("4. [00:07.200 – 00:10.800] Remember your name"))
        assertFalse(full.contains("content://"))
        assertForbiddenFields(basic)
        assertForbiddenFields(full)
    }

    @Test
    fun targetedScopeKeepsExactRepeatedExcerptsAndSeparatesTheirContexts() {
        val lexemes = listOf(
            occurrence(occurrenceId = 11L, line = lines[1], surface = "go", start = 0, end = 2),
            occurrence(occurrenceId = 12L, line = lines[1], surface = "go", start = 3, end = 5),
            occurrence(occurrenceId = 13L, line = lines[2], surface = "GO", start = 0, end = 2),
        )
        val targets = buildExternalAnnotationTargets(lines, lexemes)
        val twoOccurrences = targets.filter { it.line == 2 && it.text == "go" }
        assertEquals(2, twoOccurrences.size)
        assertEquals(1, twoOccurrences[0].occurrenceInLine)
        assertEquals(2, twoOccurrences[0].occurrencesInLine)
        assertEquals(2, twoOccurrences[1].occurrenceInLine)
        assertNotEquals(twoOccurrences[0].stableId, twoOccurrences[1].stableId)
        // Case is part of the sung excerpt and must not be normalized away.
        assertTrue(targets.any { it.line == 3 && it.text == "GO" })

        val prompt = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.TARGETED,
            song = song,
            lines = lines,
            targets = listOf(twoOccurrences[1], targets.first { it.line == 3 && it.text == "GO" }),
            includeLyrics = false,
        )
        assertTrue(prompt.contains("这些词或短语"))
        assertTrue(prompt.contains("第 2 句（本句第 2 处/共 2 处）「go」"))
        assertTrue(prompt.contains("第 3 句（本句第 1 处/共 1 处）「GO」"))
        assertTrue(prompt.contains("保留演唱词形和大小写"))
        assertFalse(prompt.contains("After the Rain · Test Artist"))
        assertFalse(prompt.contains("1. [00:00.820"))
        assertForbiddenFields(prompt)
    }

    @Test(expected = IllegalArgumentException::class)
    fun targetedScopeRequiresAtLeastOneSelection() {
        buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.TARGETED,
            song = song,
            lines = lines,
            targets = emptyList(),
            includeLyrics = true,
        )
    }

    @Test
    fun contractAsksForAbsoluteIntegerMillisecondsAndExplicitEstimates() {
        val prompt = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.ALL,
            song = song,
            lines = lines,
            targets = emptyList(),
            includeLyrics = false,
        )
        assertTrue(prompt.contains("\"version\":1"))
        assertTrue(prompt.contains("\"segments\":["))
        assertTrue(prompt.contains("\"line\":1"))
        assertTrue(prompt.contains("\"text\":\"train\""))
        assertTrue(prompt.contains("\"startMs\":820"))
        assertTrue(prompt.contains("\"endMs\":1340"))
        assertTrue(prompt.contains("\"estimated\":false"))
        assertTrue(prompt.contains("整数毫秒"))
        assertTrue(prompt.contains("从录音开头算起"))
        assertTrue(prompt.contains("estimated 为 true"))
        assertTrue(prompt.contains("精确节选"))
        assertTrue(prompt.contains("编号从 1 开始"))
    }

    @Test
    fun unknownLineTimesAreNotInvented() {
        val untimed = lines.first().copy(validityState = LyricLineValidityState.INVALID_TIMING.storageKey)
        val full = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.ALL,
            song = song,
            lines = listOf(untimed),
            targets = emptyList(),
            includeLyrics = true,
        )
        assertTrue(full.contains("1. [时间不可用] Train Window"))
        assertFalse(full.contains("00:00.820 – 00:01.340"))
    }

    private fun assertForbiddenFields(text: String) {
        listOf("录音路径", "localPath", "content://", "private_note", "我的笔记", "rating", "熟悉度", "review").forEach {
            assertFalse("$it leaked into clipboard", text.contains(it, ignoreCase = true))
        }
    }

    private fun lyricLine(
        order: Int,
        text: String,
        start: Long,
        end: Long,
        rawNumber: Int,
    ) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = end,
        rawLineNumber = rawNumber,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|1",
    )

    private fun occurrence(
        occurrenceId: Long,
        line: LyricLineEntity,
        surface: String,
        start: Int,
        end: Int,
    ) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = occurrenceId,
        lyricLineId = line.lyricLineId,
        lineOrder = line.lineOrder,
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
        lineText = line.normalizedText,
        lineStartMs = line.startTimeMs,
        lineEndMs = line.endTimeMs,
    )
}
