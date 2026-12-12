package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S5 recall → detail transition (T11.3): a judgement moves the session to the
 * detail stage carrying a provisional rating, the current lexeme is unchanged,
 * and nothing is recorded or advanced.
 */
@RunWith(AndroidJUnit4::class)
class ReviewRatingUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun choosingFuzzyEntersDetailWithTheProvisionalRating() {
        setHome()

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_language").assertTextEquals("英语 EN")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：模糊")

        // AC2: the recall judgements are gone, so the stage really changed.
        ReviewRating.entries.forEach { rating ->
            composeRule.onNodeWithTag(ratingTestTag(rating)).assertDoesNotExist()
        }
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
        composeRule.onNodeWithTag("review_recall_hint").assertDoesNotExist()
    }

    @Test
    fun knowAndForgetEachReachDetailWithTheirOwnRating() {
        setHome()

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：认识")

        composeRule.onNodeWithTag("review_detail_exit").performClick()
        composeRule.onNodeWithTag("review_pending_exit_discard").performClick()
        composeRule.onNodeWithTag("review_card_en").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail").assertDoesNotExist()

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_forget").performClick()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：忘记")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")
    }

    @Test
    fun detailShowsAnswerOnlyAfterTheInitialJudgement() {
        setHome()

        composeRule.onNodeWithTag("review_start_en").performClick()

        // AC6: before the judgement the recall page carries no answer content,
        // even though the detail's data sources are already wired behind it.
        val answerTokens = listOf(
            "基础释义", "读音", "发音", "词性", "语境", "语法", "标签", "笔记", "试听",
        )
        answerTokens.forEach { token ->
            composeRule.onAllNodes(hasText(token, substring = true), useUnmergedTree = true)
                .assertCountEquals(0)
        }
        composeRule.onNodeWithTag("review_detail_answer").assertDoesNotExist()
        // Structured stage check, not only a text blacklist: the recall page is
        // on screen while every region the answer owns is absent. Listed by tag
        // so it cannot be satisfied by wording that happens to avoid a token.
        composeRule.onNodeWithTag("review_recall_lexeme").assertIsDisplayed()
        listOf(
            "review_detail_answer",
            "review_surface_lexeme",
            "review_detail_contexts_empty",
            "review_detail_pending_note",
        ).forEach { tag ->
            composeRule.onNodeWithTag(tag).assertDoesNotExist()
        }

        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        // The answer area exists only from this stage on (its rich content is
        // asserted in ReviewDetailContextsUiTest with seeded contexts).
        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_pending_note")
            .assertTextEquals("点「下一词」后才记录最终评定。")
    }

    @Test
    fun detailKeepsTheLexemeAccessibleToScreenReaders() {
        setHome()

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()

        composeRule.onNodeWithTag("review_detail_lexeme", useUnmergedTree = true)
            .assertTextEquals("apple")
        // The lexeme keeps its own description and the three re-rating options
        // each read as "认识：能回忆起词义" rather than a bare two-character
        // button.
        assertEqualsIgnoringOrder(
            expected = listOf(
                "复习词条：apple，语言：英语",
                "认识：能回忆起词义",
                "模糊：见过但记不牢",
                "忘记：想不起词义",
            ),
            actual = contentDescriptions(),
        )
    }

    @Test
    fun openingDetailCompletesNothingAndAdvancesNothing() {
        setHome()

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail_exit").performClick()
        composeRule.onNodeWithTag("review_pending_exit_discard").performClick()

        // AC4: the provisional rating and the detail visit are not a result, so
        // the queue is untouched and the same lexeme is still first.
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
    }

    @Test
    fun detailSurvivesStateRestoration() {
        // Keep one repository instance outside the composition; a per-recompose
        // fake restarts its flows and the restored screen never idles.
        val repository = FakeReviewRepository()
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()

        // The saved 8-slot session keeps the stage, both judgement values and
        // the lexeme it was bound to, so a restored process shows the same word
        // — not the queue's first remaining id.
        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：模糊")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")
        composeRule.onNodeWithTag("review_detail_language").assertTextEquals("英语 EN")
    }

    private fun setHome(repository: FakeReviewRepository = FakeReviewRepository()) {
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }
    }

    /**
     * Every text the semantics tree renders, so nothing can hide off-screen.
     *
     * Only `Text` nodes are collected: content descriptions, editable fields and
     * any future non-Text content are not covered here, so T12 has to extend
     * this whole-tree assertion together with the detail body it adds.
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

    private fun contentDescriptions(): List<String> {
        val root = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
        val descriptions = mutableListOf<String>()
        fun collect(node: SemanticsNode) {
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach {
                descriptions += it
            }
            node.children.forEach(::collect)
        }
        collect(root)
        return descriptions
    }

    private fun assertEqualsIgnoringOrder(expected: List<String>, actual: List<String>) {
        assertTrue(
            "expected $expected but the screen rendered $actual",
            expected.sorted() == actual.sorted(),
        )
    }
}
