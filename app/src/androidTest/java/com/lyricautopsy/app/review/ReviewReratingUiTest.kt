package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S5 `detail → detail` re-rating (T11.4): the judgement can be changed after
 * reading the detail, the change rewrites the provisional value only, and the
 * session stays on the same lexeme in the same queue.
 */
@RunWith(AndroidJUnit4::class)
class ReviewReratingUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun detailShowsTheCurrentRatingAndAllThreeReratingOptions() {
        enterDetailFromFuzzy()

        // AC1: the current provisional rating is visible as text in the head and
        // the re-rating row is titled "改判"; the row does not repeat the
        // selection as its own "当前判断：X" line.
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：模糊")
        composeRule.onNodeWithTag("review_detail_rerate_title")
            .assertTextEquals("改判")
        composeRule.onNodeWithTag("review_detail_current").assertDoesNotExist()

        ReviewRating.entries.forEach { rating ->
            composeRule.onNodeWithTag(reratingTestTag(rating)).assertIsDisplayed()
        }
        // The current option is a filled tonal button, the others are outlined;
        // the visual difference carries the selection and the `selected`
        // semantics state is exposed for assistive technology.
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FUZZY)).assertIsSelected()
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.KNOW)).assertIsNotSelected()
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).assertIsNotSelected()
    }

    @Test
    fun reratingToForgetUpdatesOnlyTheProvisionalValue() {
        enterDetailFromFuzzy()

        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()

        // AC2: only the provisional value moved. The stage, the lexeme and the
        // queue position are untouched.
        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：忘记")
        composeRule.onNodeWithTag("review_detail_rerate_title")
            .assertTextEquals("改判")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")
        composeRule.onNodeWithTag("review_detail_language").assertTextEquals("英语 EN")

        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).assertIsSelected()
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FUZZY)).assertIsNotSelected()

        // AC3/AC4: no second event, no advancement — there is no "下一词" or
        // completion affordance anywhere on the re-rated detail.
        assertNoAdvancementAffordance()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
    }

    @Test
    fun reratingTwiceKeepsTheLastJudgement() {
        enterDetailFromFuzzy()

        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.KNOW)).performClick()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：认识")

        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：忘记")
        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.KNOW)).assertIsNotSelected()
    }

    @Test
    fun reratingDoesNotAdvanceTheQueue() {
        enterDetailFromFuzzy()

        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()
        composeRule.onNodeWithTag("review_detail_exit").performClick()

        // Exiting records nothing, so re-entering shows the same first card of
        // the same queue: the re-rating neither completed nor advanced it.
        composeRule.onNodeWithTag("review_card_en").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail").assertDoesNotExist()

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
    }

    @Test
    fun reratedDetailSurvivesStateRestoration() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = FakeReviewRepository())
            }
        }

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：忘记")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")
    }

    private fun enterDetailFromFuzzy() {
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = FakeReviewRepository())
            }
        }
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
    }

    /**
     * The detail must not offer "下一词" or a completion state: advancing is
     * T11.5 and a re-rating never produces a result.
     *
     * The scope note may *name* the future tickets ("下一词由 T11.5 提供"), so
     * a bare substring match would fire on that sentence. Both groups below are
     * therefore filtered to clickable nodes: 改判后的详情不得存在可点击的推进/完成控件.
     */
    private fun assertNoAdvancementAffordance() {
        listOf("下一词", "下一个").forEach(::assertNoClickableAdvancementControl)
        // One "完成" token already covers "已完成"/"复习完成"/"本轮完成"; the
        // clickable filter keeps an explanatory "本轮尚未完成" note out of it.
        assertNoClickableAdvancementControl("完成")
        composeRule.onNodeWithTag("review_detail_next").assertDoesNotExist()
    }

    private fun assertNoClickableAdvancementControl(token: String) {
        val matches = composeRule.onAllNodes(
            hasText(token, substring = true) and hasClickAction(),
            useUnmergedTree = true,
        ).fetchSemanticsNodes()
        assertEquals(
            "改判后的详情不得存在可点击的推进/完成控件（匹配 \"$token\"）",
            0,
            matches.size,
        )
    }
}

