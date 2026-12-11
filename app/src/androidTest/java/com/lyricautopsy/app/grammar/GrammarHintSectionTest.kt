package com.lyricautopsy.app.grammar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.GrammarHintSection
import com.lyricautopsy.app.library.GrammarHintView
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T15 AC3/AC5 on screen: a stale pack warns but still shows every hint, hidden
 * hints stay reachable for restore, and a stale song can hand over a fresh
 * grammar request.
 *
 * The section is driven directly for the hint rendering (it is a pure renderer
 * of the rows it is handed), and the re-export is driven through the real detail
 * screen, because "re-export is available" is a promise about the screen, not
 * about a lambda.
 */
@RunWith(AndroidJUnit4::class)
class GrammarHintSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hintsShowTheirLineOrderQuoteAndExplanationWithAHideButton() {
        composeRule.setContent {
            MaterialTheme {
                GrammarHintSection(
                    hints = listOf(
                        hint(lineOrder = 2, quote = "Hello", type = "tense", explanation = "问候语"),
                        hint(lineOrder = 2, quote = "world", type = "collocation", explanation = "搭配"),
                    ),
                    state = GrammarPackState.READY,
                    onToggleHidden = {},
                )
            }
        }

        composeRule.onNodeWithTag("grammar_hint_line_${LINE_KEY_2}")
            .assertIsDisplayed()
            .assertTextContains("第 2 行", substring = true)
        composeRule.onNodeWithTag("grammar_hint_point_${POINT_KEY_1}", useUnmergedTree = true)
            .assertTextContains("「Hello」（tense）：问候语", substring = true)
        composeRule.onNodeWithTag("grammar_hint_point_${POINT_KEY_2}", useUnmergedTree = true)
            .assertTextContains("「world」（collocation）：搭配", substring = true)
        composeRule.onNodeWithTag("grammar_hint_hide_$POINT_KEY_1").assertIsDisplayed()
        composeRule.onNodeWithTag("grammar_hint_hide_$POINT_KEY_2").assertIsDisplayed()
        composeRule.onNodeWithTag("grammar_hints_stale_warning").assertDoesNotExist()
    }

    @Test
    fun aStalePackWarnsAndKeepsEveryHintReadable() {
        // AC3: stale hints are old, not wrong — the warning sits above a list
        // that is otherwise unchanged, and nothing is turned into an error.
        composeRule.setContent {
            MaterialTheme {
                GrammarHintSection(
                    hints = listOf(hint(lineOrder = 1, quote = "Hello", explanation = "问候语")),
                    state = GrammarPackState.STALE,
                    onToggleHidden = {},
                )
            }
        }

        composeRule.onNodeWithTag("grammar_hints_stale_warning")
            .assertIsDisplayed()
            .assertTextContains("语法提示已过期（歌词已变化），仍可查看", substring = true)
        composeRule.onNodeWithTag("grammar_hint_point_$POINT_KEY_1", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("「Hello」", substring = true)
        composeRule.onNodeWithTag("grammar_hints_empty").assertDoesNotExist()
    }

    @Test
    fun theHideAndRestoreButtonsReportTheHintTheyBelongTo() {
        val toggles = mutableListOf<GrammarHintView>()
        composeRule.setContent {
            MaterialTheme {
                GrammarHintSection(
                    hints = listOf(
                        hint(lineOrder = 1, quote = "Hello", pointKey = POINT_KEY_1),
                        hint(lineOrder = 2, quote = "world", pointKey = POINT_KEY_2, hidden = true),
                    ),
                    state = GrammarPackState.STALE,
                    onToggleHidden = { toggles += it },
                )
            }
        }

        composeRule.onNodeWithTag("grammar_hints_hidden_header")
            .assertIsDisplayed()
            .assertTextContains("已隐藏（1）", substring = true)
        composeRule.onNodeWithTag("grammar_hint_hide_$POINT_KEY_1").performClick()
        composeRule.onNodeWithTag("grammar_hint_restore_$POINT_KEY_2").performClick()
        composeRule.waitForIdle()

        // The callback names the exact hint: the screen above flips whatever it
        // receives, so a wrong identity would hide the wrong point.
        assertEquals(listOf(false, true), toggles.map { it.hidden })
        assertEquals(listOf(POINT_KEY_1, POINT_KEY_2), toggles.map { it.pointKey })
        assertEquals(listOf(LINE_KEY_1, LINE_KEY_2), toggles.map { it.lineKey })
    }

    @Test
    fun anEmptyHintListWithANonNoneStateSaysThereIsNothing() {
        composeRule.setContent {
            MaterialTheme {
                GrammarHintSection(
                    hints = emptyList(),
                    state = GrammarPackState.READY,
                    onToggleHidden = {},
                )
            }
        }

        composeRule.onNodeWithTag("grammar_hints_empty")
            .assertIsDisplayed()
            .assertTextContains("暂无可用语法提示", substring = true)
        composeRule.onNodeWithTag("grammar_hints_stale_warning").assertDoesNotExist()
    }

    @Test
    fun aStaleSongOffersAReExportThatHandsOverTheSameRequest() {
        var captured: String? = null
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity(),
                    lyricLineDataSource = FakeLyricLineDataSource(listOf(lyricLine())),
                    onBack = {},
                    // AC5: the stale state is exactly when a re-export is needed,
                    // so it must be offered with the pack present.
                    grammarPackFlow = flowOf(pack()),
                    grammarStateFlow = flowOf(GrammarPackState.STALE),
                    grammarPackSink = { captured = it },
                    now = { 1234L },
                )
            }
        }
        // The grammar controls live beside the lexeme browser, as in T13.
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_reexport"))
        composeRule.onNodeWithTag("grammar_reexport")
            .assertIsDisplayed()
            .assertTextContains("重新导出语法请求", substring = true)
        composeRule.onNodeWithTag("grammar_reexport").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { captured != null }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_pack_export_status"))

        assertNotNull("重新导出未生成请求", captured)
        val json = captured.orEmpty()
        // The same T13 request, built from the current lyrics: line keys and the
        // fingerprints an imported pack will be matched against.
        assertTrue(json.contains("\"schemaVersion\""))
        assertTrue(json.contains("\"lyricsFingerprint\""))
        assertTrue(json.contains("\"lineKey\":\"${LINE_KEY_1}\""))
        assertTrue(json.contains("\"generatedAt\":1234"))
    }

    @Test
    fun deletingThePackTakesTwoTapsOnTheSameButton() {
        var deletes = 0
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity(),
                    lyricLineDataSource = FakeLyricLineDataSource(listOf(lyricLine())),
                    onBack = {},
                    grammarPackFlow = flowOf(pack()),
                    grammarStateFlow = flowOf(GrammarPackState.READY),
                    onDeleteGrammarPack = { deletes++ },
                )
            }
        }
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_delete_pack"))
        // Nothing is armed until the first tap: no consequence line yet.
        composeRule.onNodeWithTag("grammar_delete_pack_hint").assertDoesNotExist()
        composeRule.onNodeWithTag("grammar_delete_pack")
            .assertTextContains("删除语法提示", substring = true)

        composeRule.onNodeWithTag("grammar_delete_pack").performClick()
        composeRule.waitForIdle()

        // The first tap only arms the delete: no callback, but the irreversible
        // consequence (hints *and* hidden markers) is now spelled out.
        assertEquals("删除语法提示", 0, deletes)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_delete_pack_hint"))
        composeRule.onNodeWithTag("grammar_delete_pack_hint")
            .assertIsDisplayed()
            .assertTextContains("语法提示与隐藏标记都会被清除", substring = true)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_delete_pack"))
        composeRule.onNodeWithTag("grammar_delete_pack")
            .assertTextContains("确认删除语法提示", substring = true)

        // The second tap on the same tag performs the delete, exactly once.
        composeRule.onNodeWithTag("grammar_delete_pack").performClick()
        composeRule.waitForIdle()
        assertEquals(1, deletes)
    }

    private fun hint(
        lineOrder: Int,
        lineKey: String = if (lineOrder == 1) LINE_KEY_1 else LINE_KEY_2,
        quote: String,
        type: String = "tense",
        explanation: String = "hint about \"$quote\"",
        pointKey: String = if (quote == "world") POINT_KEY_2 else POINT_KEY_1,
        hidden: Boolean = false,
    ) = GrammarHintView(
        lineKey = lineKey,
        lineOrder = lineOrder,
        type = type,
        quote = quote,
        explanation = explanation,
        pointKey = pointKey,
        hidden = hidden,
    )

    private fun identity() = TrackDetailIdentity(
        trackId = 7L,
        title = "Midnight Static",
        artist = "Paper Satellites",
        externalUuid = TRACK_UUID,
        sourceFingerprint = "source-fingerprint-a",
        primaryLanguage = "en",
    )

    private fun pack() = GrammarPackEntity(
        id = 1L,
        trackExternalUuid = TRACK_UUID,
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        source = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
        model = "model-x",
        promptVersion = "grammar-request-v2",
        explanationLanguage = "zh",
        lyricsFingerprint = "lyrics-fp",
        trackFingerprint = "source-fingerprint-a",
        primaryLanguage = "en",
        batchIndex = 1,
        batchTotal = 1,
        packGeneratedAt = IMPORTED_AT - 1_000L,
        importedAt = IMPORTED_AT,
    )

    private fun lyricLine() = LyricLineEntity(
        lyricLineId = 1L,
        trackId = 7L,
        lineOrder = 1,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = 1,
        rawText = "[00:01.00]Hello world",
        startTimeMs = 1_000L,
        endTimeMs = 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = "Hello world",
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LINE_KEY_1,
    )

    private class FakeLyricLineDataSource(
        initialLines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        private val lines = MutableStateFlow(initialLines)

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

    private companion object {
        const val TRACK_UUID = "eeeeeeee-1111-2222-3333-444444444444"
        const val LINE_KEY_1 = "en|Hello world|1"
        const val LINE_KEY_2 = "en|Fade to black|1"
        const val POINT_KEY_1 = "$LINE_KEY_1#tense#Hello#1"
        const val POINT_KEY_2 = "$LINE_KEY_2#collocation#world#2"
        const val IMPORTED_AT = 1_700_000_100_000L
    }
}
