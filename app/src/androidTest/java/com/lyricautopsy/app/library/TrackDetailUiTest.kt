package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_context_card"))
        composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_context_card").assertIsDisplayed()
        // Current line: own marker + large text, not only a color difference.
        composeRule.onNodeWithTag("current_line_marker").assertTextEquals("▶ 当前句")
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("previous_lyric_text").assertTextEquals("（无上一句）")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("Second line")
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

        // A row tap selects in place, so the card is asked for explicitly.
        scrollToContextCard()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        composeRule.onNodeWithTag("previous_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("Third line")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("lyric_line_1").assertIsNotSelected()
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
        composeRule.onNodeWithTag("lyric_context_card").assertDoesNotExist()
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
        scrollToContextCard()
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
        scrollToContextCard()

        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")
        composeRule.onNodeWithTag("previous_lyric_text").assertTextEquals("Second line")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("（无下一句）")
    }

    @Test
    fun adjacentNavigationUpdatesContextAndDisablesAtSongBoundaries() {
        setDetailContent(lines = threeLines())

        composeRule.onNodeWithTag("line_previous").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("上一句")
            .assertIsDisplayed()
            .assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("下一句")
            .assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithTag("line_next").assertIsEnabled().performClick()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        composeRule.onNodeWithTag("previous_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("next_lyric_text").assertTextEquals("Third line")

        composeRule.onNodeWithTag("line_next").performClick()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")
        composeRule.onNodeWithTag("line_next").assertIsNotEnabled()
        composeRule.onNodeWithTag("line_previous").assertIsEnabled()
        composeRule.onNodeWithContentDescription("上一句").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithContentDescription("下一句").assertIsDisplayed().assertIsNotEnabled()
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
        scrollToContextCard()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Line 30")
        composeRule.onNodeWithTag("line_previous").assertIsEnabled()
        composeRule.onNodeWithTag("line_next").assertIsNotEnabled()

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_30"))
        composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("track_playback_bar"))
        composeRule.onNodeWithTag("track_playback_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_lyrics").assertIsDisplayed()
    }

    @Test
    fun timingLayerToggleSwitchesBetweenNormalizedAndRawValues() {
        setDetailContent(lines = threeLines())

        composeRule.onNodeWithTag("timing_layer_label").assertTextEquals("时间层：规范化时间")
        composeRule.onNodeWithTag("normalized_start_time").assertTextEquals("规范化开始：0:01.000")
        composeRule.onNodeWithTag("normalized_end_time").assertTextEquals("规范化结束：0:03.000")
        composeRule.onNodeWithTag("raw_end_time").assertDoesNotExist()
        composeRule.onNodeWithTag("timing_source_derived")
            .assertTextEquals("结束时间来源：派生（非原始 LRC 行结束）")
        // The wording names the real basis instead of always claiming "next line".
        composeRule.onNodeWithTag("timing_derivation_basis")
            .assertTextEquals("推导依据：由下一行开始时间推导")

        composeRule.onNodeWithTag("toggle_raw_timing").performClick()

        composeRule.onNodeWithTag("timing_layer_label").assertTextEquals("时间层：原始时间")
        composeRule.onNodeWithTag("raw_start_time").assertTextEquals("原始开始：0:01.000")
        composeRule.onNodeWithTag("raw_end_time").assertTextEquals("原始结束：无原始结束时间")
        composeRule.onNodeWithTag("normalized_start_time").assertDoesNotExist()
    }

    @Test
    fun lastDerivedLineExplainsTrackDurationBasis() {
        setDetailContent(lines = threeLines(), trackDurationMs = 8_000L)

        selectLine(3)
        scrollToContextCard()

        composeRule.onNodeWithTag("timing_source_derived").assertIsDisplayed()
        composeRule.onNodeWithTag("timing_derivation_basis")
            .assertTextEquals("推导依据：由曲目时长推导")
    }

    @Test
    fun lineWithImportedEndKeepsRawTimingSource() {
        setDetailContent(lines = threeLines())

        selectLine(2)
        scrollToContextCard()
        composeRule.onNodeWithTag("toggle_raw_timing").performClick()

        composeRule.onNodeWithTag("timing_source_raw").assertTextEquals("结束时间来源：原始")
        composeRule.onNodeWithTag("raw_end_time").assertTextEquals("原始结束：0:05.500")
        composeRule.onNodeWithTag("timing_source_derived").assertDoesNotExist()
        // A raw end needs no derivation note.
        composeRule.onNodeWithTag("timing_derivation_basis").assertDoesNotExist()
    }

    @Test
    fun unknownTimingSourceIsStatedInsteadOfLookingRaw() {
        setDetailContent(
            lines = listOf(
                lyricLine(
                    order = 1,
                    text = "Mystery",
                    start = 1_000L,
                    end = 3_000L,
                    storageKey = "FUTURE_KIND",
                ),
            ),
        )

        composeRule.onNodeWithTag("timing_source_unknown")
            .assertTextEquals("结束时间来源：来源未知")
        composeRule.onNodeWithTag("timing_source_raw").assertDoesNotExist()
    }

    @Test
    fun invalidTimingIsStatedInTextNotOnlyColor() {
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
            .performScrollToNode(hasTestTag("lyric_context_card"))
        composeRule.onNodeWithTag("invalid_timing_warning")
            .assertTextEquals("时间轴无效：请检查该行的原始 LRC 时间戳")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_1"))
        composeRule.onNodeWithTag("line_invalid_timing_1", useUnmergedTree = true)
            .assertTextEquals("时间轴无效")
    }

    @Test
    fun wordTimingSummaryIsReadOnlyWithNoEditorControl() {
        setDetailContent(
            lines = listOf(
                lyricLine(
                    order = 1,
                    text = "Stay",
                    start = 1_000L,
                    end = 1_800L,
                    rawEnd = 1_800L,
                    inlineTiming = "1300,1450,1600,1800",
                ),
            ),
        )

        composeRule.onNodeWithTag("word_timing_summary")
            .assertTextEquals("逐词时间：4 段（只读，未改写原始时间）")
        // Read-only means no editing affordance exists at all, not just no label.
        assertTrue(
            composeRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag("word_timing_editor").assertDoesNotExist()
    }

    @Test
    fun lineWithoutWordTimingSaysNone() {
        setDetailContent(lines = threeLines())

        composeRule.onNodeWithTag("word_timing_summary").assertTextEquals("逐词时间：无")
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
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity.copy(trackDurationMs = trackDurationMs),
                    lyricLineDataSource = FakeLyricLineDataSource(lines),
                    onBack = {},
                )
            }
        }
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

    private fun scrollToContextCard() {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_context_card"))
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
        rawStartTimeMs = start,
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
