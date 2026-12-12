package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * S5 `detail → recall` and `detail → review home` (T11.5): only "下一词"
 * confirms the judgement, the next lexeme comes back on the recall stage, an
 * exhausted queue returns to the review home with a completion notice, and
 * "退出" still advances nothing.
 */
@RunWith(AndroidJUnit4::class)
class ReviewAdvanceUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theNextLexemeReturnsToRecallWithTheFollowingWord() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")

        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()

        // AC2: back on recall, second card, and the judgement is gone — both the
        // provisional label and the detail stage itself.
        composeRule.onNodeWithTag("review_detail").assertDoesNotExist()
        composeRule.onNodeWithTag("review_detail_provisional").assertDoesNotExist()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        composeRule.onNodeWithTag("review_recall_language").assertTextEquals("英语 EN")
        ReviewRating.entries.forEach { rating ->
            composeRule.onNodeWithTag(ratingTestTag(rating)).assertIsDisplayed()
        }
    }

    @Test
    fun advancingTheLastLexemeReturnsToTheReviewHomeWithACompletionNotice() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()

        // The en queue in head-form order: apple, linger, memory.
        listOf(
            "第 1 / 3 词条" to "apple",
            "第 2 / 3 词条" to "linger",
            "第 3 / 3 词条" to "memory",
        ).forEach { (progress, form) ->
            answerAndAdvance(progress, form)
        }

        // AC3: no session left at all — the home cards and an explicit notice.
        composeRule.onNodeWithTag("review_detail").assertDoesNotExist()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
        composeRule.onNodeWithTag("review_home_title").assertTextEquals("背词")
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG)
            .assertIsDisplayed()
            .assertTextEquals("本轮复习完成")
        composeRule.onNodeWithTag("review_card_en").assertIsDisplayed()
        composeRule.onNodeWithTag("review_card_ja").assertIsDisplayed()
    }

    @Test
    fun singleLexemeQueueCompletesOnItsFirstNext() {
        // One English lexeme only: the very first "下一词" exhausts the queue,
        // so completion is not "one advance later than the last word".
        setHome(
            FakeReviewRepository(
                summaries = listOf(ReviewLanguageSummary("en", due = 0, newCount = 1)),
                entries = listOf(ReviewLexemeEntry(3L, "en", "apple")),
            ),
        )
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_forget").performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()

        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertTextEquals("本轮复习完成")
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
    }

    @Test
    fun advancingPastTheLastRenderableLexemeShowsCompletionInsteadOfEmptyRecall() {
        // The saved queue still lists id 1 ("memory") while the entries only
        // have apple and linger: after the last renderable word is completed the
        // queue's `remaining` is still [1], so completion has to be decided by
        // "is there a card to render" — otherwise the user lands on recall's
        // "本轮没有待复习词条" empty state and never sees the round end.
        setHome(
            repository = FakeReviewRepository(
                entries = listOf(
                    ReviewLexemeEntry(3L, "en", "apple"),
                    ReviewLexemeEntry(2L, "en", "linger"),
                ),
            ),
            initialQueue = ReviewQueueState(
                languageTag = "en",
                mode = ReviewQueueMode.SINGLE,
                orderedLexemeIds = listOf(3L, 2L, 1L),
            ),
        )

        // Progress only counts ids the database still has, so it closes at 2.
        answerAndAdvance("第 1 / 2 词条", "apple")
        answerAndAdvance("第 2 / 2 词条", "linger")

        // AC3: nothing renderable is left, so the round ends on the home with
        // the notice — never an empty recall page claiming a round in progress.
        composeRule.onNodeWithTag("review_home_title").assertIsDisplayed()
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag("review_recall_empty").assertDoesNotExist()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
    }

    @Test
    fun startingTheNextRoundClearsTheCompletionNotice() {
        setHome()
        composeRule.onNodeWithTag("review_start_ja").performClick()
        listOf("第 1 / 2 词条" to "残る", "第 2 / 2 词条" to "消える").forEach { (progress, form) ->
            answerAndAdvance(progress, form)
        }
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertIsDisplayed()

        composeRule.onNodeWithTag("review_start_ja").performClick()

        // A new round starts from the first card and the old notice is gone.
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("残る")
    }

    @Test
    fun mixedRoundCompletesAcrossBothLanguages() {
        setHome()
        composeRule.onNodeWithTag("review_start_mixed").performClick()

        // Mixed ordering is head-form first, so the two en words then the ja
        // ones; every advance moves exactly one step.
        listOf("apple", "linger", "memory", "残る", "消える").forEachIndexed { index, form ->
            answerAndAdvance(
                expectedProgress = "第 ${index + 1} / 5 词条",
                expectedForm = form,
                rating = ReviewRating.FUZZY,
            )
        }

        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
    }

    @Test
    fun exitReturnsHomeWithoutACompletionNotice() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).assertIsDisplayed()

        composeRule.onNodeWithTag("review_detail_exit").performClick()

        composeRule.onNodeWithTag("review_pending_exit_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("review_pending_exit_continue").performClick()
        composeRule.onNodeWithTag("review_pending_exit_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("review_detail").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_exit").performClick()
        composeRule.onNodeWithTag("review_pending_exit_discard").performClick()

        // AC4: "退出" is not "下一词" — back on the home, no notice, no result.
        // "The same word is still first" is deliberately *not* asserted here:
        // the exit path drops the session without calling advance, so re-entering
        // builds a brand-new queue from the same entries. "第 1 / 3 词条" would
        // therefore look the same whether or not the lexeme had been completed,
        // which makes it worthless as evidence. The authoritative proof that exit
        // advances nothing is the JVM test `exiting a detail advances nothing`.
        composeRule.onNodeWithTag("review_detail").assertDoesNotExist()
        composeRule.onNodeWithTag("review_home_title").assertIsDisplayed()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun emptyRoundOffersSecondaryReturnAction() {
        val repository = FakeReviewRepository(
            summaries = listOf(ReviewLanguageSummary("de", due = 0, newCount = 0)),
            entries = emptyList(),
        )
        setHome(
            repository = repository,
            initialQueue = ReviewQueueState(
                languageTag = null,
                mode = ReviewQueueMode.MIXED,
                orderedLexemeIds = emptyList(),
            ),
        )
        composeRule.onNodeWithTag("review_recall_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("review_recall_empty_exit").assertIsDisplayed()
        composeRule.onNodeWithTag("review_recall_empty_exit").performClick()
        composeRule.onNodeWithTag("review_home_title").assertIsDisplayed()
    }

    @Test
    fun discardingPendingJudgementKeepsEarlierFinalResults() {
        val results = mutableListOf<ReviewFinalResult>()
        setHome(onFinalResult = results::add)
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        assertEquals(listOf(3L), results.map { it.lexemeId })

        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail_exit").performClick()
        composeRule.onNodeWithTag("review_pending_exit_discard").performClick()

        assertEquals(listOf(3L), results.map { it.lexemeId })
        composeRule.onNodeWithTag("review_home_title").assertIsDisplayed()
        composeRule.onNodeWithTag("review_pending_exit_dialog").assertDoesNotExist()
    }

    @Test
    fun reratingThenNextAdvancesExactlyOnce() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：忘记")

        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()

        // One click, one step: neither the re-rating nor the "next" leaves a
        // second recall layer behind.
        composeRule.onAllNodesWithTag("review_recall_progress").assertCountEquals(1)
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        composeRule.onNodeWithTag("review_detail").assertDoesNotExist()
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun eachCompletedLexemeEmitsExactlyOneFinalResult() {
        val results = mutableListOf<ReviewFinalResult>()
        setHome(onFinalResult = results::add)

        composeRule.onNodeWithTag("review_start_en").performClick()
        answerAndAdvance("第 1 / 3 词条", "apple", ReviewRating.KNOW)

        // Second word: judged fuzzy on recall, re-rated to forget in detail.
        // Only "下一词" produces the result, and it keeps the recall-page
        // judgement as the initial one.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()

        answerAndAdvance("第 3 / 3 词条", "memory", ReviewRating.FORGET)

        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertIsDisplayed()
        composeRule.waitForIdle()

        // Exactly one result per completed lexeme, in queue order, with the
        // rerated word's initial/final values differing.
        assertEquals(listOf(3L, 2L, 1L), results.map { it.lexemeId })
        assertEquals(
            listOf(ReviewRating.KNOW, ReviewRating.FUZZY, ReviewRating.FORGET),
            results.map { it.initialRating },
        )
        assertEquals(
            listOf(ReviewRating.KNOW, ReviewRating.FORGET, ReviewRating.FORGET),
            results.map { it.finalRating },
        )
        assertEquals(listOf(false, true, false), results.map { it.wasRerated })
    }

    @Test
    fun advancedProgressSurvivesStateRestoration() {
        // Hoisted: rebuilding the fake per recomposition restarts its flows and
        // the restored composition never settles.
        val repository = FakeReviewRepository()
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")

        restorationTester.emulateSavedInstanceStateRestore()

        // The completed id and the stage travel through saved state, so a
        // recreated process resumes on the second card, not on apple again.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        composeRule.onNodeWithTag("review_detail").assertDoesNotExist()
    }

    private fun setHome(
        repository: FakeReviewRepository = FakeReviewRepository(),
        initialQueue: ReviewQueueState? = null,
        onFinalResult: (ReviewFinalResult) -> Unit = {},
    ) {
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = repository,
                    initialQueue = initialQueue,
                    onFinalResult = onFinalResult,
                )
            }
        }
    }

    /**
     * Judges the current recall card with [rating] and presses "下一词".
     *
     * Asserts the card the user is looking at before judging it and the detail
     * it lands on afterwards, so a queue that skipped or repeated a lexeme fails
     * here instead of surfacing as a confusing assertion two steps later.
     */
    private fun answerAndAdvance(
        expectedProgress: String,
        expectedForm: String,
        rating: ReviewRating = ReviewRating.KNOW,
    ) {
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals(expectedProgress)
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals(expectedForm)
        composeRule.onNodeWithTag(ratingTestTag(rating)).performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals(expectedForm)
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
    }
}
