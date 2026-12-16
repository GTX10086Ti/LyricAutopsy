package com.lyricautopsy.app.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S5 recall stage contract: the lexeme and language only, plus progress and an
 * exit. Answer-side content (meaning, reading, lyrics, grammar, context, tags,
 * notes) must never reach this screen.
 */
@RunWith(AndroidJUnit4::class)
class ReviewRecallUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recallRendersOnlyTheLexemeLanguageProgressRatingAndExit() {
        setRecall(singleLanguageQueue("en"))

        composeRule.onNodeWithTag("review_recall_language").assertTextEquals("英语 EN")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_progress_indicator").assertIsDisplayed()
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
        composeRule.onNodeWithTag("review_recall_hint").assertTextEquals("先判断，再展开详情")
        composeRule.onNodeWithTag("review_recall_exit").assertIsDisplayed()

        // Strongest form of AC1: the whole tree carries no other text at all.
        assertEqualsIgnoringOrder(
            expected = listOf(
                "英语 EN", "第 1 / 3 词条", "apple", "先判断，再展开详情", "退出",
                "认识", "模糊", "忘记",
            ),
            actual = visibleTexts(),
        )
    }

    @Test
    fun threeRatingOptionsCarryLabelsAndReadableSemantics() {
        setRecall(singleLanguageQueue("en"))

        ReviewRating.entries.forEach { rating ->
            composeRule.onNodeWithTag(ratingTestTag(rating))
                .assertIsDisplayed()
                .assertTextEquals(rating.label)
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("${rating.label}：${rating.description}"),
                    ),
                )
        }
        assertEquals(
            listOf("review_rating_know", "review_rating_fuzzy", "review_rating_forget"),
            ReviewRating.entries.map(::ratingTestTag),
        )
    }

    @Test
    fun selectingARatingReportsItWithoutChangingTheCard() {
        var selected: ReviewRating? = null
        var selectedLexemeId: Long? = null
        setRecall(
            singleLanguageQueue("en"),
            onSelectRating = { rating, lexemeId ->
                selected = rating
                selectedLexemeId = lexemeId
            },
        )

        composeRule.onNodeWithTag("review_rating_forget").performClick()

        // The screen itself only reports the judgement *and* the lexeme it was
        // made on; moving to the detail stage is the caller's state change.
        assertEquals(ReviewRating.FORGET, selected)
        assertEquals(3L, selectedLexemeId)
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
    }

    @Test
    fun ticket10RecallPromptHasNoTranslationClueInTextOrAccessibility() {
        // S6.03 / Stories 28–29: even when the reader has hidden or revealed
        // lines, the recall stage sees only the lexeme head and its language.
        val entries = listOf(ReviewLexemeEntry(9L, "en", "river"))
        setRecall(ReviewQueueState.fromEntries(entries, ReviewQueueMode.SINGLE, "en"), entries)

        val root = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val readable = mutableListOf<String>()
        fun collect(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)
                ?.forEach { readable += it.text }
            node.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.forEach { readable += it }
            node.children.forEach(::collect)
        }
        collect(root)

        val forbidden = listOf("译文", "译", "查看译文", "隐藏译文", "抱紧我", "Hold me close", "river 的译文")
        forbidden.forEach { clue ->
            assertFalse(
                "recall prompt leaked '$clue' in text or semantics: $readable",
                readable.any { it.contains(clue, ignoreCase = true) },
            )
        }
        assertTrue(readable.any { it.contains("river") })
    }

    @Test
    fun recallNeverShowsMeaningPronunciationLyricsGrammarOrContext() {
        setRecall(singleLanguageQueue("ja"))

        val forbidden = listOf(
            "基础释义", "释义", "读音", "发音", "/ˈlɪŋɡər/", "歌词", "语境", "语法",
            "标签", "笔记", "到期", "新词", "例句",
        )
        forbidden.forEach { token ->
            composeRule.onAllNodes(hasText(token, substring = true), useUnmergedTree = true)
                .assertCountEquals(0)
        }
    }

    @Test
    fun lexemeIsExposedToScreenReadersAndMarkedAsHeading() {
        setRecall(singleLanguageQueue("en"))

        composeRule.onNodeWithTag("review_recall_lexeme", useUnmergedTree = true)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("复习词条：apple，语言：英语"),
                ),
            )
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun exitInvokesTheExitCallbackOnce() {
        var exits = 0
        setRecall(singleLanguageQueue("en"), onExit = { exits++ })

        composeRule.onNodeWithTag("review_recall_exit").performClick()

        assertEquals(1, exits)
    }

    @Test
    fun exitingAndReenteringKeepsTheSessionAtTheFirstCard() {
        // Hoisted so recomposition cannot swap in a new repository instance.
        val repository = FakeReviewRepository()
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")

        composeRule.onNodeWithTag("review_recall_exit").performClick()
        composeRule.onNodeWithTag("review_start_en").performClick()

        // Exiting records nothing: the same lexeme is still first, not the 2nd.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
    }

    @Test
    fun recompositionAndNewLexemeEmissionsKeepTheSessionQueue() {
        val repository = FakeReviewRepository()
        val nonce = mutableStateOf(0)
        composeRule.setContent {
            MaterialTheme {
                // Reading nonce recomposes the parent without touching the queue.
                Box(modifier = Modifier.padding(top = (nonce.value % 2).dp)) {
                    ReviewHomeScreen(repository = repository)
                }
            }
        }

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")

        nonce.value = 1
        repository.entries.value = repository.entries.value +
            ReviewLexemeEntry(99L, "en", "aaa")
        composeRule.waitForIdle()

        // A regenerated queue would start at "aaa" and report 1 / 4.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
        composeRule.onNodeWithTag("review_recall_language").assertTextEquals("英语 EN")
    }

    @Test
    fun emptyQueueShowsAnEmptyStateWithAWayBack() {
        var exits = 0
        setRecall(
            queue = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "de"),
            onExit = { exits++ },
        )

        composeRule.onNodeWithTag("review_recall_empty")
            .assertTextEquals("当前没有到期词条")
            .assert(isHeading())
        composeRule.onNodeWithTag("review_recall_lexeme").assertDoesNotExist()
        composeRule.onNodeWithTag("review_recall_empty_exit")
            .assert(hasText("返回复习首页"))
        composeRule.onNodeWithTag("review_recall_empty_exit").performClick()

        assertEquals(1, exits)
    }

    @Test
    fun liveFeedbackAppearsBelowTheRecallHeading() {
        setRecall(
            queue = singleLanguageQueue("en"),
            notices = listOf(ReviewNotice("评定未能保存，请重试。", "review_event_write_error")),
        )

        composeRule.onNodeWithTag("review_recall_lexeme").assertIsDisplayed()
        composeRule.onNodeWithTag("review_event_write_error")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Polite,
                ),
            )
        assertTrue(
            composeRule.onNodeWithTag("review_recall_lexeme").fetchSemanticsNode().boundsInRoot.bottom <=
                composeRule.onNodeWithTag("review_event_write_error").fetchSemanticsNode().boundsInRoot.top,
        )
    }

    private fun setRecall(
        queue: ReviewQueueState,
        entries: List<ReviewLexemeEntry> = ENTRIES,
        onExit: () -> Unit = {},
        onSelectRating: (ReviewRating, Long) -> Unit = { _, _ -> },
        notices: List<ReviewNotice> = emptyList(),
    ) {
        composeRule.setContent {
            MaterialTheme {
                ReviewRecallScreen(
                    queue = queue,
                    entries = entries,
                    onExit = onExit,
                    onSelectRating = onSelectRating,
                    notices = notices,
                )
            }
        }
    }

    private fun singleLanguageQueue(tag: String): ReviewQueueState =
        ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, tag)

    /**
     * Every text the semantics tree renders, so nothing can hide off-screen.
     *
     * This is an exact whole-tree assertion: any UI added by T11.3 (judge/expand
     * actions) has to be added here in the same change.
     */
    private fun visibleTexts(): List<String> {
        val root = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val texts = mutableListOf<String>()
        fun collect(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.Text)?.forEach { texts += it.text }
            node.children.forEach(::collect)
        }
        collect(root)
        return texts
    }

    private fun assertEqualsIgnoringOrder(expected: List<String>, actual: List<String>) {
        assertTrue(
            "expected texts $expected but the screen rendered $actual",
            expected.sorted() == actual.sorted(),
        )
    }
}
