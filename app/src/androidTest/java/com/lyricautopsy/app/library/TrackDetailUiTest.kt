package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackDetailUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun currentLineHasOwnMarkerWhileNeighborsUsePlaceholdersOnFirstLine() {
        setDetailContent(lines = threeLines())

        composeRule.onNodeWithTag("lyric_context_card").assertIsDisplayed()
        composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_context_card").assertIsDisplayed()
        // Current line: own marker + large text, not only a color difference.
        composeRule.onNodeWithTag("current_line_marker").assertTextEquals("▶ 当前句")
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("previous_lyric_text").assertTextEquals("（无上一句）")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("Second line")
        composeRule.onNodeWithTag("line_previous").assertIsNotEnabled()
        composeRule.onNodeWithTag("line_next").assertIsEnabled()
        composeRule.onNodeWithTag("current_line_practice").assertExists()
        composeRule.onNodeWithTag("line_lexeme_summary").assertDoesNotExist()
        // Selection is exposed as semantics, not just background color.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_1"))
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        // The context card grows with the current line's lexemes, so the second
        // row now needs scrolling before it is composed.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").assertIsNotSelected()
    }

    @Test
    fun headerShowsTitleAndArtistInsteadOfInternalId() {
        setDetailContent(lines = threeLines())

        composeRule.onNodeWithTag("track_detail_song_title").assertTextEquals("Midnight Static")
        composeRule.onNodeWithTag("track_detail_artist").assertTextEquals("歌手：Paper Satellites")
        composeRule.onNodeWithText("歌曲 ID：7", substring = true).assertDoesNotExist()
    }

    @Test
    fun missingTitleAndArtistFallBackToUnknownLabels() {
        setDetailContent(
            lines = threeLines(),
            identity = TrackDetailIdentity(trackId = 7L),
        )

        composeRule.onNodeWithTag("track_detail_song_title").assertTextEquals("未命名歌曲")
        composeRule.onNodeWithTag("track_detail_artist").assertTextEquals("歌手：未知歌手")
    }

    @Test
    fun selectingLineMovesCurrentAndNeighbors() {
        setDetailContent(lines = threeLines())

        selectLine(2)

        // A row tap selects in place. The pinned card updates without scrolling.
        composeRule.onNodeWithTag("lyric_context_card").assertIsDisplayed()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        composeRule.onNodeWithTag("previous_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("Third line")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_1"))
        composeRule.onNodeWithTag("lyric_line_1").assertIsNotSelected()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        // Only the selected row exposes the line's inline actions.
        composeRule.onNodeWithTag("original_line_2").assertExists()
        composeRule.onNodeWithTag("original_line_1").assertDoesNotExist()
        composeRule.onNodeWithTag("practice_expand_1").assertDoesNotExist()
    }

    @Test
    fun selectingADeepLineKeepsItVisibleUntilTheLearnerReturnsToTheTop() {
        setDetailContent(lines = thirtyLines())

        // Nothing sits above the viewport yet, so the return control is hidden.
        composeRule.onNodeWithTag("back_to_top").assertDoesNotExist()

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_30"))
        composeRule.onNodeWithTag("lyric_line_30").performClick()

        // P15: the tap selects in place. Before any further scroll the tapped
        // row is still on screen and still selected, and the card did not pull
        // the learner away from the passage.
        composeRule.onNodeWithTag("lyric_line_30").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("lyric_context_card").assertIsDisplayed()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Line 30")
        composeRule.onNodeWithTag("original_line_30").assertExists()
        composeRule.onNodeWithTag("back_to_top").assertIsDisplayed()

        // Repeating the tap keeps the position and the selection.
        composeRule.onNodeWithTag("lyric_line_30").performClick()
        composeRule.onNodeWithTag("lyric_line_30").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("back_to_top").assertIsDisplayed()

        // A neighboring row takes over the selection, and only that row keeps
        // the inline actions.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_29"))
        composeRule.onNodeWithTag("lyric_line_29").performClick()
        composeRule.onNodeWithTag("lyric_line_29").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("original_line_29").assertExists()
        composeRule.onNodeWithTag("original_line_30").assertDoesNotExist()
        composeRule.onNodeWithTag("back_to_top").assertIsDisplayed()

        composeRule.onNodeWithTag("back_to_top").performClick()

        // The deliberate return shows the song controls above the card, hides
        // the control again, and leaves the selection untouched.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("back_to_top").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
        composeRule.onNodeWithTag("main_play_pause").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_context_card").assertIsDisplayed()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Line 29")
        composeRule.onNodeWithTag("back_to_top").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_29"))
        composeRule.onNodeWithTag("lyric_line_29").assertIsSelected()
        composeRule.onNodeWithTag("lyric_line_30").assertIsNotSelected()
    }

    @Test
    fun shrinkingLineListCoercesSelectionInsteadOfCrashing() {
        val source = FakeLyricLineDataSource(threeLines())
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = defaultIdentity().copy(trackDurationMs = 8_000L),
                    lyricLineDataSource = source,
                    onBack = {},
                )
            }
        }

        selectLine(3)
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")

        // Re-import can drop lines while a deep line is still selected.
        source.lines.value = listOf(lyricLine(order = 1, text = "First line", start = 1_000L, end = 3_000L))
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("lyric_study_body").assertIsDisplayed()
    }

    @Test
    fun lastLineShowsExplicitNoNextPlaceholder() {
        setDetailContent(lines = threeLines())

        selectLine(3)

        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("（无下一句）")
        composeRule.onNodeWithTag("line_next").assertIsNotEnabled()
        composeRule.onNodeWithTag("line_previous").assertIsEnabled()
    }

    @Test
    fun adjacentNavigationUpdatesContextAndDisablesAtSongBoundaries() {
        setDetailContent(lines = threeLines())

        composeRule.onNodeWithTag("line_previous").assertIsNotEnabled()
        composeRule.onNodeWithTag("line_next").assertIsEnabled()
        selectLine(2)
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        composeRule.onNodeWithTag("line_previous").performClick()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("line_next").performClick()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        selectLine(3)
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")
        composeRule.onNodeWithTag("lyric_line_3").assertIsSelected()
    }

    @Test
    fun lyricStudyControlsAndLastLineShareOneScrollableBody() {
        setDetailContent(lines = thirtyLines())

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_30"))
        composeRule.onNodeWithTag("lyric_line_30").assertIsDisplayed().performClick()
        // The selected row stays where it was tapped; the card is a separate,
        // deliberate scroll for a learner who wants the hierarchy.
        composeRule.onNodeWithTag("lyric_line_30").assertIsSelected()
        composeRule.onNodeWithTag("lyric_context_card").assertIsDisplayed()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Line 30")
        composeRule.onNodeWithTag("line_previous").assertIsEnabled()
        composeRule.onNodeWithTag("line_next").assertIsNotEnabled()

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_30"))
        composeRule.onNodeWithTag("lyric_line_30").assertIsDisplayed()
        // Ticket 17 · layout A: the transport is pinned above the current lyric,
        // so it stays visible without scrolling the line list.
        composeRule.onNodeWithTag("track_playback_bar").assertIsDisplayed()
        // The mode switch stays inside the scrolling body and is still reachable.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("track_detail_mode_switch"))
        composeRule.onNodeWithTag("mode_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
    }

    @Test
    fun rowStartTimeIsAlwaysTheNormalizedValue() {
        // The LRC raw start is 3.000 s but the sung line starts at 3.200 s after
        // normalization. The reading list must speak the normalized clock,
        // because that is the interval the preview and the editor use.
        setDetailContent(
            lines = listOf(
                lyricLine(order = 1, text = "First line", start = 1_000L, end = 3_000L),
                lyricLine(
                    order = 2,
                    text = "Second line",
                    start = 3_200L,
                    end = 5_500L,
                    rawStart = 3_000L,
                ),
                lyricLine(order = 3, text = "Third line", start = 5_500L, end = 8_000L),
            ),
        )

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_time_2").assertTextEquals("0:03.200")
    }

    @Test
    fun invalidLineStaysReadableAndKeepsItsGuidanceBesideTheActions() {
        setDetailContent(
            lines = listOf(
                lyricLine(
                    order = 1,
                    text = "Broken",
                    start = 1_000L,
                    end = 500L,
                    validity = LyricLineValidityState.INVALID_TIMING,
                ),
            ),
        )

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_1"))
        // The line is still readable; only its playable slice is unavailable.
        composeRule.onNodeWithTag("lyric_line_text_1").assertTextEquals("Broken")
        composeRule.onNodeWithTag("line_invalid_timing_1", useUnmergedTree = true)
            .assertTextEquals("时间轴无效")
            .assertIsDisplayed()
        // The card no longer repeats the diagnostic.
        composeRule.onNodeWithTag("invalid_timing_warning").assertDoesNotExist()
        // Opening 精听 keeps the actionable reason next to the disabled preview.
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("line_play_unavailable_1", useUnmergedTree = true)
            .assertTextContains("时间轴无效，无法播放该句切片", substring = true)
    }

    @Test
    fun contextCardEndsAfterTheNextLineAndShowsNoTimingDiagnostics() {
        setDetailContent(
            lines = threeLines(),
            lexemes = listOf(
                lineLexeme(lineId = 1L, lemma = "First", surface = "First", start = 0, end = 5),
            ),
        )

        composeRule.onNodeWithTag("line_previous").assertIsNotEnabled()
        composeRule.onNodeWithTag("line_next").assertIsEnabled()
        composeRule.onNodeWithTag("previous_lyric_text").assertTextEquals("（无上一句）")
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("Second line")
        composeRule.onNodeWithTag("line_lexeme_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("line_lexeme_First").assertDoesNotExist()

        // P16: no layer label, mode chips, start/end details, provenance,
        // derivation note or word timing summary anywhere in the card.
        val removedTags = listOf(
            "timing_layer_label",
            "raw_start_time",
            "raw_end_time",
            "normalized_start_time",
            "normalized_end_time",
            "timing_source_raw",
            "timing_source_derived",
            "timing_source_unknown",
            "timing_derivation_basis",
            "word_timing_summary",
            "toggle_normalized_timing",
            "toggle_raw_timing",
            "invalid_timing_warning",
        )
        removedTags.forEach { tag ->
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).assertCountEquals(0)
        }
        val cardTags = testTagsIn(
            composeRule.onNodeWithTag("lyric_context_card", useUnmergedTree = true)
                .fetchSemanticsNode(),
        )
        assertTrue(removedTags.none { it in cardTags })
        assertTrue("previous_lyric_text" in cardTags)
        assertTrue("next_lyric_text" in cardTags)
        assertTrue("line_lexeme_summary" !in cardTags)

        selectLine(3)
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("（无下一句）")
        composeRule.onNodeWithTag("line_next").assertIsNotEnabled()
        composeRule.onNodeWithTag("line_previous").assertIsEnabled()
    }

    @Test
    fun emptyLyricLinesShowsExplicitState() {
        setDetailContent(lines = emptyList())

        composeRule.onNodeWithTag("lyric_lines_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_context_card").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric_line_1").assertDoesNotExist()
    }

    @Test
    fun backButtonReportsToCaller() {
        var backCalls = 0
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = defaultIdentity(),
                    lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                    onBack = { backCalls += 1 },
                )
            }
        }

        composeRule.onNodeWithTag("track_detail_back").performClick()

        assertEquals(1, backCalls)
    }

    private fun setDetailContent(
        lines: List<LyricLineEntity>,
        identity: TrackDetailIdentity = defaultIdentity(),
        trackDurationMs: Long? = identity.trackDurationMs,
        lexemes: List<LineLexeme>? = null,
        onOpenLyricManagement: () -> Unit = {},
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity.copy(trackDurationMs = trackDurationMs),
                    lyricLineDataSource = FakeLyricLineDataSource(lines),
                    onBack = {},
                    lexemeDataSource = lexemes?.let { FakeLexemeDataSource(it) },
                    onOpenLyricManagement = onOpenLyricManagement,
                )
            }
        }
    }

    @Test
    fun detailOverflowOpensLyricManagementWithoutLeakingVersionsIntoTheReader() {
        var opened = 0
        setDetailContent(lines = threeLines(), onOpenLyricManagement = { opened += 1 })

        // The header/reader never show version labels, counts or switchers.
        composeRule.onNodeWithTag("track_detail_song_title").assertTextEquals("Midnight Static")
        composeRule.onNodeWithTag("track_detail_back").assertIsDisplayed()
        composeRule.onAllNodesWithText("歌词管理", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("版本", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("当前版本", substring = true).assertCountEquals(0)

        composeRule.onNodeWithContentDescription("本曲更多操作").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("歌词管理").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("menu_lyric_management")
            .assertIsDisplayed()
            .assertTextEquals("歌词管理")
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, opened)
        composeRule.onNodeWithTag("menu_lyric_management").assertDoesNotExist()
        composeRule.onNodeWithTag("track_detail_song_title").assertTextEquals("Midnight Static")
        composeRule.onAllNodesWithText("版本", substring = true).assertCountEquals(0)
    }

    /** Depth-first test tags, so "the card ends after the next line" is checkable. */
    private fun testTagsIn(
        node: SemanticsNode,
        into: MutableList<String> = mutableListOf(),
    ): List<String> {
        node.config.getOrNull(SemanticsProperties.TestTag)?.let(into::add)
        node.children.forEach { child -> testTagsIn(child, into) }
        return into
    }

    private fun defaultIdentity() = TrackDetailIdentity(
        trackId = 7L,
        title = "Midnight Static",
        artist = "Paper Satellites",
        trackDurationMs = null,
    )

    private fun selectLine(order: Int) {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_$order"))
        composeRule.onNodeWithTag("lyric_line_$order").performClick()
        // A row tap selects in place: it never moves the reading position back
        // up to the card, so tests that read the card ask for it explicitly.
        composeRule.waitForIdle()
    }

    private fun threeLines(): List<LyricLineEntity> = listOf(
        lyricLine(order = 1, text = "First line", start = 1_000L, end = 3_000L),
        lyricLine(
            order = 2,
            text = "Second line",
            start = 3_000L,
            end = 5_500L,
            rawEnd = 5_500L,
        ),
        lyricLine(order = 3, text = "Third line", start = 5_500L, end = 8_000L),
    )

    private fun thirtyLines(): List<LyricLineEntity> = (1..30).map { index ->
        lyricLine(
            order = index,
            text = "Line $index",
            start = index * 1_000L,
            end = (index + 1) * 1_000L,
        )
    }

    @Suppress("LongParameterList")
    private fun lyricLine(
        order: Int,
        text: String,
        start: Long,
        end: Long,
        rawStart: Long = start,
        rawEnd: Long? = null,
        inlineTiming: String? = null,
        validity: LyricLineValidityState = LyricLineValidityState.VALID,
        storageKey: String = if (rawEnd == null) {
            LyricTimingSource.DERIVED.storageKey
        } else {
            LyricTimingSource.RAW.storageKey
        },
    ) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = rawStart,
        rawEndTimeMs = rawEnd,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = inlineTiming,
        validityState = validity.storageKey,
    )

    private fun lineLexeme(
        lineId: Long,
        lemma: String,
        surface: String,
        start: Int,
        end: Int,
    ) = LineLexeme(
        occurrenceId = start.toLong() + 1,
        lexemeId = start.toLong() + 100,
        lyricLineId = lineId,
        lineOrder = 1,
        language = "en",
        surface = surface,
        utf16Start = start,
        utf16End = end,
        normalizedForm = lemma,
        displayForm = surface,
        partOfSpeech = "noun",
        ipa = null,
        reading = null,
        baseMeaning = null,
        meaningSource = null,
        contextualMeaning = null,
        provenance = null,
    )

    private class FakeLexemeDataSource(
        private val lexemes: List<LineLexeme>,
    ) : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(lexemes.filter { it.lyricLineId == lyricLineId })

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(lexemes)
    }

    private class FakeLyricLineDataSource(
        initialLines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        val lines = MutableStateFlow(initialLines)

        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = lines

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            lines.map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }
}
