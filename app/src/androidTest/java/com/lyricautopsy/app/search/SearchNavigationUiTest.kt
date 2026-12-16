package com.lyricautopsy.app.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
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
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Search deep links reopen the exact line or the exact expanded lexeme card. */
@RunWith(AndroidJUnit4::class)
class SearchNavigationUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun initialLineIdSelectsThatLineOnFirstContextEmission() {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(trackId = 7L, initialLineId = 2L),
                    lyricLineDataSource = FakeLyricLineDataSource(lines()),
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
    }

    @Test
    fun initialLexemeIdOpensAndExpandsThatCardInLexemeMode() {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(trackId = 7L, initialLexemeId = 107L),
                    lyricLineDataSource = FakeLyricLineDataSource(lines()),
                    lexemeDataSource = FakeLexemeDataSource(rows()),
                    onBack = {},
                    activeVersionUuid = ACTIVE_VERSION,
                    sessionShuffleSeed = 42L,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mode_lexemes").assertIsSelected()
        composeRule.onNodeWithTag("lexeme_card_107").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_expanded").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_card_107").assertTextContains("word107", substring = true)
        composeRule.onNodeWithTag("lexeme_context_line")
            .assertTextContains("word107 in first verse", substring = true)
    }

    private fun lines() = (1..3).map { order ->
        LyricLineEntity(
            lyricLineId = order.toLong(),
            trackId = 7L,
            versionUuid = ACTIVE_VERSION,
            lineOrder = order,
            rawStartTimeMs = order * 1_000L,
            rawEndTimeMs = null,
            rawLineNumber = order,
            rawText = "[raw]Line $order",
            startTimeMs = order * 1_000L,
            endTimeMs = (order + 1) * 1_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = when (order) {
                1 -> "word107 in first verse"
                2 -> "Second line"
                else -> "Third line"
            },
            language = "en",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
        )
    }

    // More than 16 rows so the browser uses one lazy item per card; the compact
    // single-slot layout cannot scroll an individual deep-linked card into view.
    private fun rows() = (100..120).map { id ->
        val text = "word$id"
        LineLexeme(
            occurrenceId = id.toLong(),
            lexemeId = id.toLong(),
            lyricLineId = 1L,
            lineOrder = 1,
            versionUuid = ACTIVE_VERSION,
            language = "en",
            surface = text,
            utf16Start = 0,
            utf16End = text.length,
            normalizedForm = text,
            displayForm = text,
            partOfSpeech = "noun",
            ipa = null,
            reading = null,
            baseMeaning = "词义 $id",
            meaningSource = "DICTIONARY",
            contextualMeaning = null,
            provenance = null,
            lineText = "word107 in first verse",
            lineStartMs = 1_000L,
            lineEndMs = 2_000L,
        )
    }

    private class FakeLyricLineDataSource(
        private val rows: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(rows)

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flowOf(rows).map { current ->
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
        private val rows: List<LineLexeme>,
    ) : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> = flowOf(rows)

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(rows)
    }

    private companion object {
        const val ACTIVE_VERSION = "search-nav-version-A"
    }
}
