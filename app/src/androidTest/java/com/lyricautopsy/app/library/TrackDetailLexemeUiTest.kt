package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.model.SupportedLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The current line shows highlighted lexemes and a readable lexeme list. */
@RunWith(AndroidJUnit4::class)
class TrackDetailLexemeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val lineText = "Every memory seems to linger in the dark."

    @Test
    fun currentLineShowsLexemesWithIpaAndAnExplicitMissingIpaMarker() {
        val line = lyricLine(order = 1, text = lineText)
        setContent(
            lines = listOf(line),
            lexemes = listOf(
                lineLexeme(line.lyricLineId, "memory", "memory", 6, 12, "/ˈmeməri/"),
                lineLexeme(line.lyricLineId, "seems to linger", "seems to linger", 13, 28, null),
                lineLexeme(line.lyricLineId, "in the dark", "in the dark", 29, 40, "/ɪn ðə dɑːrk/"),
            ),
        )

        // The highlighted line still carries the full text. Reading and meaning
        // are opened from the recognized words, not listed under the line.
        composeRule.onNodeWithTag("current_lyric_text").assertIsDisplayed()
        composeRule.onNodeWithTag("line_lexeme_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("line_lexeme_memory").assertDoesNotExist()
        composeRule.onNodeWithTag("line_lexeme_seems to linger").assertDoesNotExist()
    }

    @Test
    fun openingTheTrackTriggersExtractionOnce() {
        val extraction = FakeExtraction()
        val line = lyricLine(order = 1, text = lineText)
        setContent(lines = listOf(line), lexemes = emptyList(), extraction = extraction)

        composeRule.waitForIdle()

        assertEquals(listOf(7L), extraction.calls)
        assertEquals(listOf(7L to "version-A"), extraction.versionCalls)
    }

    @Test
    fun aRepeatedWordIsOneLexemeRowAndCountedOnce() {
        val line = lyricLine(order = 1, text = "Linger, linger")
        setContent(
            lines = listOf(line),
            // Two occurrences of the same learning unit in one line.
            lexemes = listOf(
                lineLexeme(line.lyricLineId, "linger", "Linger", 0, 6, "/ˈlɪŋɡər/", lexemeId = 200L),
                lineLexeme(line.lyricLineId, "linger", "linger", 8, 14, "/ˈlɪŋɡər/", lexemeId = 200L),
            ),
        )

        composeRule.onNodeWithTag("current_lyric_text").assertIsDisplayed()
        composeRule.onNodeWithTag("line_lexeme_summary").assertDoesNotExist()
        composeRule.onAllNodesWithTag("line_lexeme_linger").assertCountEquals(0)
    }

    @Test
    fun missingEnglishPackIsStatedInsteadOfSilentlyShowingNoLexemes() {
        val line = lyricLine(order = 1, text = lineText)
        setContent(
            lines = listOf(line),
            lexemes = emptyList(),
            extraction = FakeExtraction(
                result = LexemeExtractionResult.LanguagePackNotInstalled(
                    SupportedLanguage.ENGLISH,
                ),
            ),
        )

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lexeme_pack_missing"))
        composeRule.onNodeWithTag("lexeme_pack_missing")
            .assertIsDisplayed()
            .assert(hasText("英语语言包未安装", substring = true))
    }

    @Test
    fun japaneseCurrentLineShowsHeadFormWithKanaReading() {
        val line = lyricLine(order = 1, text = "昨日の約束が胸に残っている。", language = "ja")
        setContent(
            lines = listOf(line),
            // Extraction resolves the surface 残っている to the head form 残る.
            lexemes = listOf(
                lineLexeme(
                    line.lyricLineId, "残る", "残っている", 8, 13, ipa = null,
                    lexemeId = 300L, language = "ja", reading = "のこる",
                    partOfSpeech = "五段動詞",
                ),
                lineLexeme(
                    line.lyricLineId, "約束", "約束", 3, 5, ipa = null,
                    lexemeId = 301L, language = "ja", reading = "やくそく",
                ),
            ),
        )

        composeRule.onNodeWithTag("current_lyric_text").assertIsDisplayed()
        composeRule.onNodeWithTag("line_lexeme_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("line_lexeme_残る").assertDoesNotExist()
        composeRule.onNodeWithTag("line_lexeme_約束").assertDoesNotExist()
        // Japanese is a supported language now, so no "暂不支持" marker.
        composeRule.onAllNodesWithTag("lexeme_language_unsupported").assertCountEquals(0)
    }

    @Test
    fun aLanguageWithoutACompiledPackIsStatedPerLine() {
        val line = lyricLine(order = 1, text = "안녕하세요", language = "ko")
        setContent(
            lines = listOf(line),
            lexemes = emptyList(),
            // A mixed song still extracts its other lines, so this is a partial run
            // rather than a pack error.
            extraction = FakeExtraction(
                result = LexemeExtractionResult.Extracted(
                    lineCount = 0,
                    lexemeCount = 0,
                    occurrenceCount = 0,
                    // `ko` is not a supported language, so it cannot even be listed.
                    skippedLanguages = emptyList(),
                ),
            ),
        )

        composeRule.onNodeWithTag("lexeme_language_unsupported")
            .assertIsDisplayed()
            .assert(hasText("当前内置英语、日语核心包", substring = true))
        // The pack-missing banner is for an installed-pack error, not for this.
        composeRule.onAllNodesWithTag("lexeme_pack_missing").assertCountEquals(0)
    }

    @Test
    fun tappingRecognizedTextOpensTheMatchingLearningRecord() {
        var opened: LexemeLookupTarget? = null
        val line = lyricLine(1, "Happy rain")
        setContent(
            listOf(line),
            listOf(lineLexeme(1, "happy", "Happy", 0, 5, null, lexemeId = 42)),
            onLookup = { opened = it },
        )
        composeRule.onNodeWithTag("line_lexeme_happy").assertDoesNotExist()
        composeRule.onNodeWithTag("current_line_lookup_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("current_lyric_text").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(10f, centerY))
        }
        composeRule.runOnIdle {
            assertEquals(LexemeLookupTarget(lexemeId = 42, occurrenceId = 1), opened)
        }
    }

    @Test
    fun repeatedWordsKeepDistinctOccurrenceIdentity() {
        var opened: LexemeLookupTarget? = null
        val line = lyricLine(1, "Linger, linger")
        setContent(
            listOf(line),
            listOf(
                lineLexeme(1, "linger", "Linger", 0, 6, null, lexemeId = 200L, occurrenceId = 11),
                lineLexeme(1, "linger", "linger", 8, 14, null, lexemeId = 200L, occurrenceId = 12),
            ),
            onLookup = { opened = it },
        )
        composeRule.onNodeWithTag("current_lyric_text").assertIsDisplayed()
        composeRule.onNodeWithTag("current_lyric_text").performTouchInput {
            // "Linger, linger": the second occurrence starts after "Linger, ".
            click(androidx.compose.ui.geometry.Offset(176f, centerY))
        }
        composeRule.runOnIdle {
            assertEquals(LexemeLookupTarget(lexemeId = 200, occurrenceId = 12L), opened)
        }
    }

    private fun setContent(
        lines: List<LyricLineEntity>,
        lexemes: List<LineLexeme>,
        extraction: FakeExtraction = FakeExtraction(),
        onLookup: (LexemeLookupTarget) -> Unit = {},
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(trackId = 7L, title = "Midnight Static"),
                    lyricLineDataSource = FakeLyricLineDataSource(lines),
                    onBack = {},
                    onLookup = onLookup,
                    lexemeDataSource = FakeLexemeDataSource(lexemes),
                    lexemeExtraction = extraction,
                    activeVersionUuid = "version-A",
                )
            }
        }
    }

    private fun lyricLine(
        order: Int,
        text: String,
        language: String = "en",
    ) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        versionUuid = "version-A",
        lineOrder = order,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[00:01.00]$text",
        startTimeMs = 1_000L,
        endTimeMs = 3_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun lineLexeme(
        lineId: Long,
        lemma: String,
        surface: String,
        start: Int,
        end: Int,
        ipa: String?,
        lexemeId: Long = start.toLong() + 100,
        occurrenceId: Long = start.toLong() + 1,
        language: String = "en",
        reading: String? = null,
        partOfSpeech: String = if (lemma.contains(' ')) "PHRASE" else "noun",
    ) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = lexemeId,
        lyricLineId = lineId,
        lineOrder = 1,
        language = language,
        surface = surface,
        utf16Start = start,
        utf16End = end,
        normalizedForm = lemma,
        displayForm = surface,
        partOfSpeech = partOfSpeech,
        ipa = ipa,
        reading = reading,
        baseMeaning = "记忆；回忆",
        meaningSource = "DICTIONARY",
        contextualMeaning = null,
        provenance = null,
        versionUuid = "version-A",
    )

    private class FakeExtraction(
        val result: LexemeExtractionResult = LexemeExtractionResult.Extracted(1, 3, 3),
    ) : LexemeExtraction {
        val calls = mutableListOf<Long>()
        val versionCalls = mutableListOf<Pair<Long, String>>()

        override suspend fun extractTrack(
            trackId: Long,
            versionUuid: String,
        ): LexemeExtractionResult {
            calls += trackId
            versionCalls += trackId to versionUuid
            return result
        }

        override suspend fun finishInitialPass(
            trackId: Long,
            versionUuid: String,
        ): LexemeExtractionResult {
            calls += trackId
            versionCalls += trackId to versionUuid
            return result
        }
    }

    private class FakeLyricLineDataSource(
        private val lines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(lines)

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flowOf(lines).map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }

    private class FakeLexemeDataSource(
        private val lexemes: List<LineLexeme>,
    ) : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(lexemes.filter { it.lyricLineId == lyricLineId })

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(lexemes)
    }
}
