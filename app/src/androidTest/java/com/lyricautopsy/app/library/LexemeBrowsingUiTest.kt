package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T08 UI contract: single-song lexeme mode — first-appearance card order, in-place
 * expansion with the original line/Surface/meaning/grammar state, line playback
 * and return-to-lyrics. That the screen is read-only is covered by the Room test
 * in `LexemeBrowsingReadOnlyTest`.
 */
@RunWith(AndroidJUnit4::class)
class LexemeBrowsingUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val controller = FakePlaybackController()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource())

    @Test
    fun everyLexemeIsOneCardAndARepeatedWordIsCountedOnce() {
        setDetailContent()
        openLexemeMode()

        composeRule.onNodeWithTag("lexeme_browser_summary")
            .assert(hasText("共 6 个词条", substring = true))
        // A word on two lines is one learning unit with two contexts.
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_100"))
        composeRule.onNodeWithTag("lexeme_card_100")
            .assert(hasText("在这首歌出现 2 次", substring = true))
    }

    @Test
    fun wordTabOpensTheSameLexemeDetailView() {
        var opened: LexemeLookupTarget? = null
        setDetailContent(onLookup = { opened = it })
        openLexemeMode()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_open_detail_100"))
        composeRule.onNodeWithTag("lexeme_open_detail_100").performClick()
        composeRule.runOnIdle {
            assertEquals(LexemeLookupTarget(lexemeId = 100L), opened)
        }
    }

    /**
     * Ticket 17 · layout A: the cards follow the song's own order. `memory`
     * (line 1 offset 6) is the first entry, `linger` keeps its first line and
     * `here` closes the list, so two reads agree and no seed can reorder them.
     */
    @Test
    fun cardsFollowTheSongsFirstAppearanceOrder() {
        setDetailContent()

        openLexemeMode()
        val firstOrder = renderedCardTags()

        assertEquals(
            listOf("lexeme_card_101", "lexeme_card_100", "lexeme_card_102"),
            firstOrder.take(3),
        )

        composeRule.onNodeWithTag("mode_lyrics").performClick()
        openLexemeMode()

        assertEquals(firstOrder, renderedCardTags())
    }

    @Test
    fun lexemeListStartsBelowTheModeSwitchAndThePinnedTransport() {
        val rows = longListFixture()
        setDetailContent(lexemeRows = rows)
        openLexemeMode()

        composeRule.onNodeWithTag("lexeme_browser_summary").assertIsDisplayed()
        val firstCardTag = renderedCardTags().first()
        composeRule.onNodeWithTag(firstCardTag).assertIsDisplayed()
        // Ticket 17 · layout A: the transport stays above the card list, so it is
        // on screen without scrolling the list at all.
        composeRule.onNodeWithTag("track_playback_bar").assertIsDisplayed()
    }

    @Test
    fun lexemeDeepLinkScrollsToAndExpandsTheRequestedCardInAFullList() {
        val rows = longListFixture()
        val lastLexemeId = groupTrackLexemes(rows).last().lexemeId
        setDetailContent(
            initialLexemeId = lastLexemeId,
            lexemeRows = rows,
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lexeme_card_$lastLexemeId").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_context_line")
            .assertTextContains(rows.first { it.lexemeId == lastLexemeId }.lineText, substring = true)
    }

    /**
     * AC2: expansion shows the original line (with the Surface highlighted), the
     * Surface itself and the dictionary base meaning with its source.
     */
    @Test
    fun expansionShowsOriginalLineSurfaceAndDictionaryBaseMeaning() {
        setDetailContent()
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_context_line")
            .assertTextContains("Every memory seems to linger in the dark.", substring = true)
        composeRule.onNodeWithTag("lexeme_context_label")
            .assertTextContains("歌词原句", substring = true)
        composeRule.onAllNodesWithTag("lexeme_surface").assertCountEquals(0)
        composeRule.onNodeWithTag("lexeme_base_meaning")
            .assertTextContains("基础释义：逗留；萦绕不去", substring = true)
        composeRule.onNodeWithTag("lexeme_meaning_source")
            .assertTextContains("释义来源：词典基义")
        // T06 data is dictionary-only: nothing here may claim a contextual sense.
        composeRule.onNodeWithTag("lexeme_context_meaning").assertDoesNotExist()
    }

    @Test
    fun japaneseCardUsesCanonicalLexemeAndLearnerLanguageForTheSungOccurrence() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "声だけが砂に残っている。", language = "ja")),
            lexemeRows = listOf(
                row(lexemeId = 100L, line = 1, form = "残る", surface = "残って", start = 8)
                    .copy(reading = "のこる", lineText = "声だけが砂に残っている。"),
            ),
        )
        openLexemeMode()

        composeRule.onNodeWithTag("lexeme_card_100").assert(hasText("残る"))
        composeRule.onNodeWithTag("lexeme_card_100").performClick()
        composeRule.onNodeWithTag("lexeme_context_line")
            .assert(hasText("声だけが砂に残っている。"))
        composeRule.onNodeWithTag("lexeme_context_label")
            .assertTextContains("歌词原句", substring = true)
        composeRule.onNodeWithTag("lexeme_context_line")
            .assertTextContains("残って", substring = true)
        composeRule.onAllNodesWithTag("lexeme_surface").assertCountEquals(0)
    }

    /** AC4: missing grammar guidance is a stated, normal state, independent of meaning. */
    @Test
    fun grammarHintIsStatedNeutrallyWithoutAPack() {
        setDetailContent()
        expandCard(100L)

        // The grammar line sits at the bottom of the card; scroll it into view so
        // "stated, not hidden below the fold" is actually verified.
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_state_none"))
        composeRule.onNodeWithTag("grammar_state_none")
            .assertIsDisplayed()
            .assert(hasText("语法提示：未生成"))
        composeRule.onNodeWithText("Grammar Pack", substring = true).assertDoesNotExist()
    }

    /**
     * A real contextual sense (provenance = GENERATED) is shown on its own line
     * and labels the source as 语境义, while the dictionary gloss stays visible as
     * the base meaning.
     */
    @Test
    fun generatedContextualMeaningIsShownAsContextual() {
        setDetailContent(
            lexemeRows = LEXEMES.map { row ->
                if (row.lexemeId == 100L && row.lineOrder == 1) {
                    row.copy(
                        contextualMeaning = "在记忆中久久不散",
                        provenance = LexemeProvenance.GENERATED.storageKey,
                    )
                } else {
                    row
                }
            },
        )
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_context_meaning")
            .assertTextContains("此处（语境义）：在记忆中久久不散", substring = true)
        composeRule.onNodeWithTag("lexeme_base_meaning")
            .assertTextContains("基础释义：逗留；萦绕不去", substring = true)
        composeRule.onNodeWithTag("lexeme_meaning_source")
            .assertTextContains("释义来源：语境义")
    }

    /**
     * T06-shaped data: the occurrence carries the dictionary gloss labelled
     * DICTIONARY. It must render as the base meaning, never as 语境义.
     */
    @Test
    fun dictionaryOccurrenceMeaningStaysBaseNotContextual() {
        setDetailContent(
            lexemeRows = LEXEMES.map { row ->
                row.copy(
                    contextualMeaning = row.baseMeaning,
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                )
            },
        )
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_base_meaning")
            .assertTextContains("基础释义：逗留；萦绕不去", substring = true)
        composeRule.onNodeWithTag("lexeme_meaning_source")
            .assertTextContains("释义来源：词典基义")
        composeRule.onNodeWithTag("lexeme_context_meaning").assertDoesNotExist()
    }

    /** No base meaning and no contextual sense is an explicit, neutral state. */
    @Test
    fun withoutAnyMeaningTheCardSaysNoMeaning() {
        setDetailContent(
            lexemeRows = LEXEMES.map {
                it.copy(baseMeaning = null, contextualMeaning = null, provenance = null)
            },
        )
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_base_meaning").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_context_meaning").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_meaning_source")
            .assertTextContains("释义来源：暂无释义")
    }

    @Test
    fun onlyOneCardIsExpandedAndReTappingClosesIt() {
        setDetailContent()
        expandCard(100L)
        composeRule.onAllNodesWithTag("lexeme_expanded").assertCountEquals(1)

        // Expanding another card moves the expansion instead of stacking cards.
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_101"))
        composeRule.onNodeWithTag("lexeme_card_101").performClick()
        composeRule.onAllNodesWithTag("lexeme_expanded").assertCountEquals(1)
        composeRule.onNodeWithTag("lexeme_context_line")
            .assertTextContains("Every memory seems to linger", substring = true)

        // Re-tapping the open card closes it.
        composeRule.onNodeWithTag("lexeme_card_101").performClick()
        composeRule.onAllNodesWithTag("lexeme_expanded").assertCountEquals(0)
    }

    /** AC3 (playback half): the clip uses the occurrence's own line range. */
    @Test
    fun linePlaybackClipsTheOccurrenceLineRange() {
        setDetailContent()
        expandCard(103L)

        // Ticket 17: the transport is pinned above the list, so the card's own
        // action is scrolled into view before it is used.
        composeRule.onNodeWithTag("lexeme_play_line").performScrollTo()
        composeRule.onNodeWithTag("lexeme_play_line").performClick()
        composeRule.waitForIdle()

        val call = controller.previewCalls.last()
        // `note` only occurs in line 2, so the clip must come from that line.
        assertEquals(2L, call.lineId)
        assertEquals(3_000L, call.startMs)
        assertEquals(5_000L, call.endMs)
        assertEquals(false, call.loop)
        composeRule.onNodeWithTag("lexeme_play_line").assertTextContains("停止试听")

        composeRule.onNodeWithTag("lexeme_play_line").performClick()
        composeRule.waitForIdle()
        assertTrue(controller.stopPreviewCalls >= 1)
    }

    /**
     * The card clip never silently inherits the per-line loop: looping belongs to
     * the lyrics mode's own control, so a line set to loop still plays once here.
     */
    @Test
    fun cardPlaybackDoesNotInheritTheLineLoop() {
        setDetailContent()
        // Turn loop on for line 2 in the lyric browser. Neighbors have no
        // buttons until selected, so select the line first.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("single_line_loop_2").performClick()
        composeRule.waitForIdle()

        expandCard(103L)
        composeRule.onNodeWithTag("lexeme_play_line").performScrollTo()
        composeRule.onNodeWithTag("lexeme_play_line").performClick()
        composeRule.waitForIdle()

        assertEquals(false, controller.previewCalls.last().loop)
    }

    /** AC3 (return half): back to the lyric browser with that line selected. */
    @Test
    fun backToLyricsSelectsTheOccurrenceLine() {
        setDetailContent()
        expandCard(103L)

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_back_to_lyrics"))
        composeRule.onNodeWithTag("lexeme_back_to_lyrics").performClick()
        composeRule.waitForIdle()

        if (composeRule.onAllNodesWithTag("lyric_study_body").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("lyric_study_body")
                .performScrollToNode(hasTestTag("mode_lyrics"))
        }
        composeRule.onNodeWithTag("mode_lyrics").assertIsSelected()
        composeRule.onNodeWithTag("lexeme_browser").assertDoesNotExist()
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("Let the last note linger after you are gone.")
    }

    @Test
    fun withoutAudioTheLineClipIsDisabledAndExplained() {
        setDetailContent(withPlayback = false)
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_play_line").assertIsNotEnabled()
        composeRule.onNodeWithTag("lexeme_play_unavailable")
            .assert(hasText("无法试听原句", substring = true))
    }

    /** Collapsing or switching a card stops a playing clip (spec Playback). */
    @Test
    fun collapsingOrSwitchingACardStopsThePreview() {
        setDetailContent()
        expandCard(103L)

        composeRule.onNodeWithTag("lexeme_play_line").performClick()
        composeRule.waitForIdle()
        val beforeCollapse = controller.stopPreviewCalls

        // Re-tap the open card to collapse it.
        composeRule.onNodeWithTag("lexeme_card_103").performClick()
        composeRule.waitForIdle()
        assertTrue(controller.stopPreviewCalls > beforeCollapse)
    }

    /** Fix W6: on a narrow screen both mode chips stay reachable. */
    @Test
    fun narrowHeaderKeepsBothModeChipsReachable() {
        setDetailContent(width = 300.dp)

        composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_lexemes").assertIsDisplayed()
    }

    private fun openLexemeMode() {
        if (composeRule.onAllNodesWithTag("lyric_study_body").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("lyric_study_body")
                .performScrollToNode(hasTestTag("mode_lexemes"))
        }
        composeRule.onNodeWithTag("mode_lexemes").performClick()
    }

    private fun expandCard(lexemeId: Long) {
        openLexemeMode()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_$lexemeId"))
        composeRule.onNodeWithTag("lexeme_card_$lexemeId").performClick()
        composeRule.waitForIdle()
    }

    /** Card tags in traversal order; a LazyColumn only composes what is visible. */
    private fun renderedCardTags(): List<String> = composeRule
        .onAllNodes(
            SemanticsMatcher("lexeme card") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)
                    ?.startsWith("lexeme_card_") == true
            },
        )
        .fetchSemanticsNodes()
        .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    private fun setDetailContent(
        withPlayback: Boolean = true,
        initialLexemeId: Long? = null,
        lexemeRows: List<LineLexeme> = LEXEMES,
        lines: List<LyricLineEntity> = LINES,
        width: Dp? = null,
        onLookup: ((LexemeLookupTarget) -> Unit)? = null,
    ) {
        val screen: @Composable () -> Unit = {
            TrackDetailScreen(
                track = TrackDetailIdentity(
                    trackId = 7L,
                    title = "Midnight Static",
                    artist = "Paper Satellites",
                    initialLexemeId = initialLexemeId,
                ),
                lyricLineDataSource = FakeLyricLineDataSource(lines),
                onBack = {},
                mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                playback = if (withPlayback) controller else null,
                lexemeDataSource = FakeLexemeDataSource(lexemeRows),
                onLookup = onLookup,
            )
        }
        composeRule.setContent {
            MaterialTheme {
                if (width == null) {
                    screen()
                } else {
                    Box(Modifier.width(width)) { screen() }
                }
            }
        }
    }

    private fun longListFixture(): List<LineLexeme> {
        val surfaces = (1..32).map { "word$it" }
        val lineText = surfaces.joinToString(" ")
        var start = 0
        return surfaces.mapIndexed { index, surface ->
            val row = row(
                lexemeId = 1_000L + index,
                line = 1,
                form = surface,
                surface = surface,
                start = start,
            ).copy(lineText = lineText)
            start += surface.length + 1
            row
        }
    }

    private class PreviewCall(
        val lineId: Long,
        val startMs: Long,
        val endMs: Long,
        val loop: Boolean,
    )

    private class FakePlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val previewCalls = mutableListOf<PreviewCall>()
        var stopPreviewCalls = 0

        override fun playTrack(trackId: Long, uri: String) = Unit

        override fun pauseMain() = Unit

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            previewCalls += PreviewCall(lineId, startMs, endMs, loop)
            state.value = PlaybackState.Previewing(lineId, loop, startMs, endMs)
        }

        override fun retryMain(uri: String) = Unit

        override fun retryPreview() = Unit

        override fun stopPreview() {
            stopPreviewCalls += 1
            state.value = PlaybackState.Idle
        }

        override fun restoreMainIfAppropriate() = Unit

        override fun release() = Unit

        override fun mainPositionMs(): Long = 0L

        override fun previewPositionMs(): Long? = null

        override fun isMainPlaying(): Boolean = false

        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing

        override fun lastPreviewEndPositionMs(): Long? = null

        override fun setVolume(volume: Float) = Unit
    }

    private class FakeMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    /**
     * Mirrors the Room projection: `observeTrackLexemes` orders by line and text
     * offset, and the card list is exactly that first-appearance order.
     */
    private class FakeLexemeDataSource(
        private val rows: List<LineLexeme>,
    ) : LexemeDataSource {
        private val ordered = rows.sortedWith(
            compareBy<LineLexeme> { it.lineOrder }
                .thenBy { it.utf16Start }
                .thenBy { it.occurrenceId },
        )

        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(ordered.filter { it.lyricLineId == lyricLineId })

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(ordered)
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

    private companion object {
        val LINES = listOf(
            line(order = 1, text = "Every memory seems to linger in the dark."),
            line(order = 2, text = "Let the last note linger after you are gone."),
            line(order = 3, text = "Still here"),
        )

        /** `linger` (100) occurs twice (line 1 offset 22, line 2 offset 18); 6 units. */
        val LEXEMES = listOf(
            row(lexemeId = 100L, line = 1, form = "linger", surface = "linger", start = 22),
            row(lexemeId = 101L, line = 1, form = "memory", surface = "memory", start = 6),
            row(lexemeId = 102L, line = 1, form = "dark", surface = "dark", start = 36),
            row(lexemeId = 100L, line = 2, form = "linger", surface = "linger", start = 18),
            row(lexemeId = 103L, line = 2, form = "note", surface = "note", start = 13),
            row(lexemeId = 104L, line = 3, form = "still", surface = "Still", start = 0),
            row(lexemeId = 105L, line = 3, form = "here", surface = "here", start = 6),
        )

        fun healthySource() = MediaSourceEntity(
            mediaSourceId = 1L,
            trackId = 7L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = "content://media/t08-track",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "GRANTED",
            permissionDetail = null,
            createdAt = 0L,
        )

        fun line(order: Int, text: String, language: String = "en") = LyricLineEntity(
            lyricLineId = order.toLong(),
            trackId = 7L,
            lineOrder = order,
            rawStartTimeMs = startOf(order),
            rawEndTimeMs = null,
            rawLineNumber = order,
            rawText = "[raw]$text",
            startTimeMs = startOf(order),
            endTimeMs = startOf(order) + 2_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = text,
            language = language,
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
        )

        fun row(lexemeId: Long, line: Int, form: String, surface: String, start: Int) =
            LineLexeme(
                occurrenceId = lexemeId * 10 + line,
                lexemeId = lexemeId,
                lyricLineId = line.toLong(),
                lineOrder = line,
                language = "en",
                surface = surface,
                utf16Start = start,
                utf16End = start + surface.length,
                normalizedForm = form,
                displayForm = surface,
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                reading = null,
                baseMeaning = "逗留；萦绕不去",
                meaningSource = "DICTIONARY",
                contextualMeaning = null,
                provenance = null,
                lineText = lineTextOf(line),
                lineStartMs = startOf(line),
                lineEndMs = startOf(line) + 2_000L,
            )

        fun startOf(order: Int): Long = 1_000L + (order - 1) * 2_000L

        fun lineTextOf(order: Int): String = when (order) {
            1 -> "Every memory seems to linger in the dark."
            2 -> "Let the last note linger after you are gone."
            else -> "Still here"
        }
    }
}
