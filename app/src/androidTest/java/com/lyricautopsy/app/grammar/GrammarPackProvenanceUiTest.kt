package com.lyricautopsy.app.grammar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * T14.8 AC4: the expanded detail card shows where an imported pack came from,
 * and a song without a pack keeps the neutral T14.0 wording. The full five-state
 * hint machine is T14.10 and is deliberately not asserted here.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackProvenanceUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun anImportedPackShowsSourceModelPromptVersionAndImportTime() {
        setDetailContent(grammarPack = pack())
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_provenance"))
        composeRule.onNodeWithTag("grammar_provenance")
            .assertIsDisplayed()
            .assertTextContains("external-llm-request", substring = true)
            .assertTextContains("model-x", substring = true)
            .assertTextContains("grammar-request-v8", substring = true)
            .assertTextContains(formattedImportTime, substring = true)
        composeRule.onNodeWithTag("grammar_state_none").assertDoesNotExist()
    }

    @Test
    fun aTrackWithoutAPackKeepsTheNeutralNoPackLine() {
        setDetailContent(grammarPack = null)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_state_none"))
        composeRule.onNodeWithTag("grammar_state_none")
            .assertIsDisplayed()
            .assertTextContains("语法提示：未生成", substring = true)
        composeRule.onNodeWithTag("grammar_provenance").assertDoesNotExist()
    }

    private fun setDetailContent(grammarPack: GrammarPackEntity?) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = 7L,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                        initialLexemeId = LEXEME_ID,
                    ),
                    lyricLineDataSource = FakeLyricLineDataSource,
                    onBack = {},
                    lexemeDataSource = FakeLexemeDataSource,
                    sessionShuffleSeed = 1L,
                    grammarPackFlow = flowOf<GrammarPackEntity?>(grammarPack),
                )
            }
        }
    }

    private fun pack() = GrammarPackEntity(
        id = 1L,
        trackExternalUuid = "33333333-1111-2222-3333-444444444444",
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        source = "external-llm-request",
        model = "model-x",
        promptVersion = "grammar-request-v8",
        explanationLanguage = "zh",
        lyricsFingerprint = "lyrics-fp",
        trackFingerprint = "track-fp",
        primaryLanguage = "en",
        batchIndex = 1,
        batchTotal = 1,
        packGeneratedAt = IMPORTED_AT - 1_000L,
        importedAt = IMPORTED_AT,
        versionUuid = "33333333-1111-2222-3333-444444444444",
    )

    private object FakeLyricLineDataSource : LyricLineDataSource {
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(listOf(line))

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flowOf(listOf(LyricLineContext(current = line, previous = null, next = null)))
    }

    private object FakeLexemeDataSource : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> = flowOf(listOf(lexeme))

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(listOf(lexeme))
    }

    private companion object {
        const val IMPORTED_AT = 1_700_000_100_000L
        const val LEXEME_ID = 100L
        const val LINE_ID = 10L
        val formattedImportTime: String =
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(IMPORTED_AT))
        val line = LyricLineEntity(
            lyricLineId = LINE_ID,
            trackId = 7L,
            lineOrder = 1,
            rawStartTimeMs = 0L,
            rawEndTimeMs = null,
            rawLineNumber = 1,
            rawText = "[00:00.00] linger here",
            startTimeMs = 0L,
            endTimeMs = 2_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = "linger here",
            language = "en",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
            lineKey = "en|linger here|1",
        )
        val lexeme = LineLexeme(
            occurrenceId = 1L,
            lexemeId = LEXEME_ID,
            lyricLineId = LINE_ID,
            lineOrder = 1,
            language = "en",
            surface = "linger",
            utf16Start = 0,
            utf16End = 6,
            normalizedForm = "linger",
            displayForm = "linger",
            partOfSpeech = "verb",
            ipa = null,
            reading = null,
            baseMeaning = "to remain",
            meaningSource = "DICTIONARY",
            contextualMeaning = null,
            provenance = null,
            lineText = line.normalizedText,
            lineStartMs = line.startTimeMs,
            lineEndMs = line.endTimeMs,
        )
    }
}
