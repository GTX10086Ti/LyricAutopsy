package com.lyricautopsy.app.grammar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.library.TrackLibrarySection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T14.10 AC4: both screens consume the derived state. The detail card consumes
 * it as a `Flow<GrammarPackState>`; the Song screen's library list consumes it
 * per track through the injected [GrammarPackStateSource]. No real database is
 * involved — the point is the rendering contract, not the query.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackStateUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theDetailCardShowsAPartialStateBesideThePackProvenance() {
        setDetailContent(grammarPack = pack(), state = GrammarPackState.PARTIAL)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_state"))
        composeRule.onNodeWithTag("grammar_state")
            .assertIsDisplayed()
            .assertTextContains("语法提示部分覆盖", substring = true)
        composeRule.onNodeWithTag("grammar_provenance").assertIsDisplayed()
    }

    @Test
    fun aStalePackStaysVisibleAsAWarningRatherThanAnError() {
        setDetailContent(grammarPack = pack(), state = GrammarPackState.STALE)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_state"))
        composeRule.onNodeWithTag("grammar_state")
            .assertIsDisplayed()
            .assertTextContains("语法提示已过期（歌词已变化）", substring = true)
    }

    @Test
    fun aRejectedImportWithoutAPackShowsTheRejectedLine() {
        setDetailContent(grammarPack = null, state = GrammarPackState.REJECTED)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_state"))
        composeRule.onNodeWithTag("grammar_state")
            .assertIsDisplayed()
            .assertTextContains("语法提示导入被拒绝", substring = true)
        composeRule.onNodeWithTag("grammar_state_none").assertDoesNotExist()
    }

    @Test
    fun aPackWithNoUsableHintsShowsTheNoneStateNextToProvenance() {
        // A pack is present but yields nothing the learner can read. Staying
        // silent would leave the provenance line unexplained, so the card must
        // say "no grammar hints" right beside it.
        setDetailContent(grammarPack = pack(), state = GrammarPackState.NONE)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_state"))
        composeRule.onNodeWithTag("grammar_provenance").assertIsDisplayed()
        composeRule.onNodeWithTag("grammar_state")
            .assertIsDisplayed()
            .assertTextContains("暂无语法提示", substring = true)
        composeRule.onNodeWithTag("grammar_state_none").assertDoesNotExist()
    }

    @Test
    fun noneKeepsTheNeutralNoPackLineWithoutADuplicateStateLine() {
        setDetailContent(grammarPack = null, state = GrammarPackState.NONE)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_state_none"))
        composeRule.onNodeWithTag("grammar_state_none")
            .assertIsDisplayed()
            .assertTextContains("语法提示：未生成", substring = true)
        composeRule.onNodeWithTag("grammar_state").assertDoesNotExist()
    }

    @Test
    fun theSongScreenLibraryBadgeShowsThePerTrackState() {
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(libraryTrack(trackId = 42L, "Midnight Static")),
                    grammarStateSource = object : GrammarPackStateSource {
                        override fun observeState(trackId: Long): Flow<GrammarPackState> =
                            flowOf(if (trackId == 42L) GrammarPackState.PARTIAL else GrammarPackState.NONE)
                    },
                )
            }
        }
        composeRule.onNodeWithTag("grammar_state_badge_42")
            .assertExists()
            .assertTextContains("语法提示部分覆盖", substring = true)
    }

    @Test
    fun theLibraryBadgeFollowsItsOwnTrackWhenSeveralSongsExist() {
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(
                        libraryTrack(trackId = 1L, "Ready Song"),
                        libraryTrack(trackId = 2L, "Stale Song"),
                    ),
                    grammarStateSource = object : GrammarPackStateSource {
                        override fun observeState(trackId: Long): Flow<GrammarPackState> =
                            flowOf(
                                when (trackId) {
                                    1L -> GrammarPackState.READY
                                    2L -> GrammarPackState.STALE
                                    else -> GrammarPackState.NONE
                                },
                            )
                    },
                )
            }
        }
        composeRule.onNodeWithTag("grammar_state_badge_1")
            .assertTextContains("语法提示已就绪", substring = true)
        composeRule.onNodeWithTag("grammar_state_badge_2")
            .assertTextContains("语法提示已过期（歌词已变化）", substring = true)
    }

    private fun setDetailContent(grammarPack: GrammarPackEntity?, state: GrammarPackState) {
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
                    grammarPackFlow = flowOf(grammarPack),
                    grammarStateFlow = flowOf(state),
                )
            }
        }
    }

    private fun libraryTrack(trackId: Long, title: String) = LibraryTrack(
        trackId = trackId,
        externalUuid = "uuid-$trackId",
        title = title,
        artist = "Paper Satellites",
        durationMs = 200_000L,
        primaryLanguage = "en",
        sourceFingerprint = "fingerprint-$trackId",
        mediaHealthState = "HEALTHY",
    )

    private fun pack() = GrammarPackEntity(
        id = 1L,
        trackExternalUuid = "33333333-1111-2222-3333-444444444444",
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
        model = "model-x",
        promptVersion = "grammar-request-v2",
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
