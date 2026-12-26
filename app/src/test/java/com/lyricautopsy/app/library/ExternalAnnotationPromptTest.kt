package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.study.StudyScopeRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 14 / Ticket 17: the two clipboard payloads are pure functions of
 * original lyric lines and their occurrences. Raw line numbers, metadata,
 * translations, study labels and private data are not inputs.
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

        assertTrue(prompt.contains("every meaningful word or phrase"))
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
            scope = ExternalAnnotationScope.MANUAL,
            song = song,
            lines = lines,
            targets = listOf(twoOccurrences[1], targets.first { it.line == 3 && it.text == "GO" }),
            includeLyrics = false,
        )
        assertTrue(prompt.contains("these words or phrases"))
        assertTrue(prompt.contains("line 2 (occurrence 2 of 2 in this line) \"go\""))
        assertTrue(prompt.contains("line 3 (occurrence 1 of 1 in this line) \"GO\""))
        assertTrue(prompt.contains("sung spelling and capitalization"))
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

    @Test(expected = IllegalArgumentException::class)
    fun emptyScopeAndUnmasteredFiltersAlsoRequireAtLeastOneSelection() {
        buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.IN_SCOPE,
            song = song,
            lines = lines,
            targets = emptyList(),
            includeLyrics = false,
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
        assertTrue(prompt.contains("integer milliseconds"))
        assertTrue(prompt.contains("from the beginning of the recording"))
        assertTrue(prompt.contains("set estimated to true"))
        assertTrue(prompt.contains("exact excerpt"))
        assertTrue(prompt.contains("Numbering starts at 1"))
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

    @Test
    fun storyboardFixtureCountsScopedAndUnmasteredPositionsAcrossLines() {
        val fixture = storyboardFixture()
        val targets = buildExternalAnnotationTargets(fixture.lines, fixture.lexemes)

        val ieltsRows = studyRows(ielts = true, cet4 = false)
        val ieltsScoped = externalAnnotationTargetsForScope(
            ExternalAnnotationScope.IN_SCOPE,
            targets,
            ieltsRows,
        )
        val ieltsUnmastered = externalAnnotationTargetsForScope(
            ExternalAnnotationScope.UNMASTERED,
            targets,
            ieltsRows,
        )
        assertEquals(8, ieltsScoped.size)
        assertEquals(6, ieltsUnmastered.size)
        // fading and fade are distinct sung positions of the same Lexeme.
        assertEquals(1, ieltsScoped.count { it.text == "fading" })
        assertEquals(1, ieltsScoped.count { it.text == "fade" })
        assertTrue(ieltsScoped.all { it.lexemeId != null })
        // Mastered quiet is in scope but never unmastered.
        assertEquals(2, ieltsScoped.count { it.text.equals("quiet", ignoreCase = true) })
        assertEquals(0, ieltsUnmastered.count { it.text.equals("quiet", ignoreCase = true) })

        val bothRows = studyRows(ielts = true, cet4 = true)
        assertEquals(
            14,
            externalAnnotationTargetsForScope(ExternalAnnotationScope.IN_SCOPE, targets, bothRows).size,
        )
        assertEquals(
            12,
            externalAnnotationTargetsForScope(ExternalAnnotationScope.UNMASTERED, targets, bothRows).size,
        )

        // Unrecognized text stays in the manual picker but never enters a study filter.
        val unrecognized = targets.filter { it.lexemeId == null }
        assertTrue(unrecognized.isNotEmpty())
        val manual = externalAnnotationTargetsForScope(ExternalAnnotationScope.MANUAL, targets, bothRows)
        assertEquals(targets, manual)
        assertTrue(
            externalAnnotationTargetsForScope(
                ExternalAnnotationScope.IN_SCOPE,
                targets,
                emptyMap(),
            ).isEmpty(),
        )
        assertTrue(
            externalAnnotationTargetsForScope(
                ExternalAnnotationScope.UNMASTERED,
                targets,
                emptyMap(),
            ).isEmpty(),
        )
    }

    @Test
    fun manualSecondDreamPreservesOrdinalSpellingCaseAndRange() {
        val fixture = storyboardFixture()
        val targets = buildExternalAnnotationTargets(fixture.lines, fixture.lexemes)
        val dreams = targets.filter { it.line == 4 && it.text.equals("dream", ignoreCase = true) }
        assertEquals(2, dreams.size)
        val second = dreams[1]
        assertEquals(2, second.occurrenceInLine)
        assertEquals(2, second.occurrencesInLine)
        assertEquals("dream", second.text)
        assertEquals(20, second.utf16Start)
        assertEquals(25, second.utf16End)
        assertEquals("4:20:25", second.stableId)

        val basic = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.MANUAL,
            song = ExternalAnnotationSong(title = "After the Rain"),
            lines = fixture.lines,
            targets = listOf(second),
            includeLyrics = false,
        )
        assertTrue(basic.contains("line 4 (occurrence 2 of 2 in this line) \"dream\""))
        assertFalse(basic.contains("1. ["))

        val full = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.MANUAL,
            song = ExternalAnnotationSong(title = "After the Rain"),
            lines = fixture.lines,
            targets = listOf(second),
            includeLyrics = true,
        )
        assertTrue(full.startsWith(basic))
        assertTrue(full.contains("4. [00:09.000 – 00:11.500] Your dream is in my dream"))
        assertTrue(full.contains("6. [00:15.000 – 00:17.500] The quiet hours fade away"))

        // Different casing is preserved in the excerpt while the ordinal still
        // addresses the second occurrence in that line.
        val mixedCaseLine = lyricLine(1, "Your Dream is in my dream", 0L, 2_000L, 1)
        val mixedLexemes = listOf(
            occurrence(
                occurrenceId = 1L,
                line = mixedCaseLine,
                surface = "Dream",
                start = mixedCaseLine.normalizedText.indexOf("Dream"),
                end = mixedCaseLine.normalizedText.indexOf("Dream") + 5,
                lexemeId = 7L,
            ),
            occurrence(
                occurrenceId = 2L,
                line = mixedCaseLine,
                surface = "dream",
                start = mixedCaseLine.normalizedText.lastIndexOf("dream"),
                end = mixedCaseLine.normalizedText.lastIndexOf("dream") + 5,
                lexemeId = 7L,
            ),
        )
        val mixedTargets = buildExternalAnnotationTargets(listOf(mixedCaseLine), mixedLexemes)
            .filter { it.text.equals("dream", ignoreCase = true) }
        assertEquals(2, mixedTargets.size)
        assertEquals("Dream", mixedTargets[0].text)
        assertEquals(1, mixedTargets[0].occurrenceInLine)
        assertEquals(2, mixedTargets[0].occurrencesInLine)
        assertEquals("dream", mixedTargets[1].text)
        assertEquals(2, mixedTargets[1].occurrenceInLine)
    }

    @Test
    fun promptUsesEnglishOrJapaneseWordingAndKeepsTheV11Contract() {
        val english = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.ALL,
            song = song,
            lines = lines,
            targets = emptyList(),
            includeLyrics = false,
        )
        assertTrue(english.contains("Using the English lyrics and the available recording"))
        assertTrue(english.contains("exact excerpt"))
        assertTrue(english.contains("\"version\":1"))
        assertFalse(english.contains("请结合我提供的英语歌词"))

        val japaneseLines = listOf(
            lyricLine(
                order = 1,
                text = "夜の空",
                start = 1_000L,
                end = 3_000L,
                rawNumber = 1,
                language = "ja",
                translation = "夜晚的天空",
            ),
            lyricLine(
                order = 2,
                text = "心臓の音",
                start = 3_000L,
                end = 5_000L,
                rawNumber = 2,
                language = "ja",
            ),
        )
        val japaneseBasic = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.ALL,
            song = ExternalAnnotationSong(title = "夜の空"),
            lines = japaneseLines,
            targets = emptyList(),
            includeLyrics = false,
        )
        assertTrue(japaneseBasic.contains("日本語の歌詞"))
        assertTrue(japaneseBasic.contains("正確な抜粋"))
        assertTrue(japaneseBasic.contains("整数ミリ秒"))
        assertTrue(japaneseBasic.contains("estimated"))
        assertTrue(japaneseBasic.contains("\"version\":1"))
        assertFalse(japaneseBasic.contains("English lyrics"))
        assertFalse(japaneseBasic.contains("夜晚的天空"))

        val japaneseFull = buildExternalAnnotationPrompt(
            scope = ExternalAnnotationScope.ALL,
            song = ExternalAnnotationSong(title = "夜の空"),
            lines = japaneseLines,
            targets = emptyList(),
            includeLyrics = true,
        )
        assertTrue(japaneseFull.startsWith(japaneseBasic))
        assertTrue(japaneseFull.contains("1. [00:01.000 – 00:03.000] 夜の空"))
        assertTrue(japaneseFull.contains("2. [00:03.000 – 00:05.000] 心臓の音"))
        assertFalse(japaneseFull.contains("夜晚的天空"))
        assertFalse(japaneseFull.contains("英语歌词"))
    }

    private fun assertForbiddenFields(text: String) {
        listOf(
            "录音路径", "localPath", "content://", "private_note", "我的笔记", "rating",
            "熟悉度", "review", "IELTS", "CET-4", "已掌握", "范围内", "中文翻译",
        ).forEach {
            assertFalse("$it leaked into clipboard", text.contains(it, ignoreCase = true))
        }
    }

    private data class StoryboardFixture(
        val lines: List<LyricLineEntity>,
        val lexemes: List<LineLexeme>,
    )

    private fun storyboardFixture(): StoryboardFixture {
        val texts = listOf(
            "Happy in the quiet rain",
            "The harbor light is fading",
            "A silver rain is falling",
            "Your dream is in my dream",
            "Happy by the harbor light",
            "The quiet hours fade away",
        )
        val fixtureLines = texts.mapIndexed { index, text ->
            val order = index + 1
            val start = (order - 1) * 3_000L
            lyricLine(
                order = order,
                text = text,
                start = start,
                end = start + 2_500L,
                rawNumber = order,
                translation = "译文$order",
            )
        }
        val specs = listOf(
            Triple(1, 1L, "Happy"),
            Triple(1, 4L, "quiet"),
            Triple(1, 5L, "rain"),
            Triple(2, 2L, "harbor"),
            Triple(2, 6L, "light"),
            Triple(2, 3L, "fading"),
            Triple(3, 8L, "silver"),
            Triple(3, 5L, "rain"),
            Triple(4, 7L, "dream"),
            Triple(4, 7L, "dream"),
            Triple(5, 1L, "Happy"),
            Triple(5, 2L, "harbor"),
            Triple(5, 6L, "light"),
            Triple(6, 4L, "quiet"),
            Triple(6, 3L, "fade"),
        )
        var occurrenceId = 100L
        val cursors = mutableMapOf<Int, Int>()
        val lexemes = specs.map { (lineNumber, lexemeId, surface) ->
            occurrenceId += 1
            val line = fixtureLines[lineNumber - 1]
            val from = cursors[lineNumber] ?: 0
            val start = line.normalizedText.indexOf(surface, from)
            require(start >= 0) { "Missing $surface on line $lineNumber from $from" }
            cursors[lineNumber] = start + surface.length
            occurrence(
                occurrenceId = occurrenceId,
                line = line,
                surface = surface,
                start = start,
                end = start + surface.length,
                lexemeId = lexemeId,
            )
        }
        return StoryboardFixture(fixtureLines, lexemes)
    }

    private fun studyRows(ielts: Boolean, cet4: Boolean): Map<Long, StudyScopeRow> {
        val inScope = mutableSetOf<Long>()
        if (ielts) inScope += setOf(1L, 2L, 3L, 4L)
        if (cet4) inScope += setOf(1L, 5L, 6L, 7L)
        val forms = mapOf(
            1L to "happy",
            2L to "harbor",
            3L to "fade",
            4L to "quiet",
            5L to "rain",
            6L to "light",
            7L to "dream",
            8L to "silver",
        )
        return forms.mapValues { (lexemeId, form) ->
            val scoped = lexemeId in inScope
            val mastered = lexemeId == 4L
            StudyScopeRow(
                lexemeId = lexemeId,
                language = "en",
                normalizedForm = form,
                preference = "FOLLOW",
                familiarity = if (mastered) "KNOWN" else "UNKNOWN",
                dueAt = null,
                inScope = if (scoped) 1 else 0,
                marked = if (scoped && !mastered) 1 else 0,
                isNew = if (scoped && !mastered) 1 else 0,
                isDue = 0,
            )
        }
    }

    private fun lyricLine(
        order: Int,
        text: String,
        start: Long,
        end: Long,
        rawNumber: Int,
        language: String = "en",
        translation: String? = null,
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
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "$language|$text|1",
        translationText = translation,
    )

    private fun occurrence(
        occurrenceId: Long,
        line: LyricLineEntity,
        surface: String,
        start: Int,
        end: Int,
        lexemeId: Long = occurrenceId,
        language: String = line.language ?: "en",
    ) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = lexemeId,
        lyricLineId = line.lyricLineId,
        lineOrder = line.lineOrder,
        language = language,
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
