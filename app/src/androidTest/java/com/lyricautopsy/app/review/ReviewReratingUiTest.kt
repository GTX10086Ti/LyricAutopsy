package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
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

        // AC3/AC4: a re-rating alone produces no result and no advancement. The
        // "下一词" action exists (T11.5) but was not clicked, so the detail is
        // still open on the same word and no recall progress has appeared.
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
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
        composeRule.onNodeWithTag("review_pending_exit_discard").performClick()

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
        // One repository instance for the whole composition: building it inside
        // setContent would hand a new instance to every recomposition, restart
        // the collected flows and spin forever instead of settling.
        val repository = FakeReviewRepository()
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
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
        // Hoisted for the same reason: a per-recomposition fake restarts both
        // repository flows and never lets the composition idle.
        val repository = FakeReviewRepository()
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
    }
}

