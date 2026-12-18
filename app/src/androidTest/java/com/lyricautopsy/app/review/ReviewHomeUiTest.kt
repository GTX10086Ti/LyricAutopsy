package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.BackfillStatusBanner
import com.lyricautopsy.app.backfillStatusMessage
import com.lyricautopsy.app.lexicon.BackfillResult
import com.lyricautopsy.app.lexicon.LexemeBackfillFailure
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** S4 review home contract with a fake repository; no Hilt or Room needed here. */
@RunWith(AndroidJUnit4::class)
class ReviewHomeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun bothLanguageCardsShowHonestDueAndNewCounts() {
        setReviewHome()

        composeRule.onNodeWithTag("review_home_title").assert(hasText("背词"))
        composeRule.onNodeWithTag("review_home_section_title").assert(hasText("今日复习"))
        composeRule.onNodeWithTag("review_card_en").assertIsDisplayed()
        composeRule.onNodeWithText("英语 EN").assertIsDisplayed()
        composeRule.onNodeWithTag("review_count_en")
            .assert(hasText("到期 0 · 新词 3 · 范围内 3"))
        composeRule.onNodeWithTag("review_card_ja").assertIsDisplayed()
        composeRule.onNodeWithText("日语 JA").assertIsDisplayed()
        composeRule.onNodeWithTag("review_count_ja")
            .assert(hasText("到期 0 · 新词 2 · 范围内 2"))
        composeRule.onNodeWithTag("review_due_explanation")
            .assert(hasText("到期数量按本机复习记录计算", substring = true))
        composeRule.onNodeWithText("T11.9", substring = true).assertDoesNotExist()
    }

    @Test
    fun singleLanguageStartCreatesOnlyThatLanguageQueueAndCanReturn() {
        setReviewHome()

        composeRule.onNodeWithTag("review_start_ja").performClick()
        composeRule.onNodeWithTag("review_recall_language").assertTextEquals("日语 JA")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("残る")
        composeRule.onNodeWithTag("review_card_en").assertDoesNotExist()

        composeRule.onNodeWithTag("review_recall_exit").performClick()
        composeRule.onNodeWithTag("review_card_en").assertIsDisplayed()
        composeRule.onNodeWithTag("review_card_ja").assertIsDisplayed()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()

        // Exiting wrote no completion: the same word is still first.
        composeRule.onNodeWithTag("review_start_ja").performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("残る")
    }

    @Test
    fun mixedReviewIsAnExplicitSeparateActionWithBothLanguages() {
        setReviewHome()

        composeRule.onNodeWithText("主动选择；可能增加语言切换负担。").assertIsDisplayed()
        composeRule.onNodeWithTag("review_start_mixed").performClick()

        composeRule.onNodeWithTag("review_recall_language").assertTextEquals("英语 EN")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
    }

    @Test
    fun reviewHomeDoesNotExposeTicketPlaceholder() {
        setReviewHome()

        composeRule.onNodeWithTag("review_all_lexemes_placeholder").assertDoesNotExist()
        composeRule.onNodeWithText("T12", substring = true).assertDoesNotExist()
    }

    @Test
    fun queueIsNotRegeneratedByLaterRepositoryEmissions() {
        val repository = FakeReviewRepository()
        setReviewHome(repository)

        composeRule.onNodeWithTag("review_start_en").performClick()
        repository.entries.value = repository.entries.value + ReviewLexemeEntry(99L, "en", "zzz")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
    }

    @Test
    fun backfillFailureIsVisibleAsANonBlockingBanner() {
        val bannerMessage = mutableStateOf(
            backfillStatusMessage(
                BackfillResult(
                    totalTracks = 2,
                    extractedTracks = 1,
                    skippedTracks = 0,
                    failedTracks = listOf(LexemeBackfillFailure(12L, "boom")),
                ),
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                BackfillStatusBanner(bannerMessage.value)
            }
        }

        composeRule.onNodeWithTag("lexeme_backfill_status").assertIsDisplayed()
        composeRule.onNodeWithText("词条回填：成功 1 首，失败 1 首。").assertIsDisplayed()

        bannerMessage.value = backfillStatusMessage(
            BackfillResult(
                totalTracks = 2,
                extractedTracks = 1,
                skippedTracks = 0,
                skippedLanguages = setOf("en", "ja"),
            ),
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithText("部分语言未处理（en, ja）", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun startIsBlockedWhileEntriesAreStillLoading() {
        // Hoisted: a fake built inside setContent is a new instance on every
        // recomposition, so its flows restart and a restored/recomposed screen
        // can never idle.
        val repository = FakeReviewRepository(entriesNeverEmit = true)
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }

        // Counts arrive from a separate Flow, so the cards are already there
        // while the candidate lexemes are still missing.
        composeRule.onNodeWithTag("review_card_ja").assertIsDisplayed()
        composeRule.onNodeWithTag("review_entries_loading").assertIsDisplayed()

        composeRule.onNodeWithTag("review_start_ja").performClick()

        // A click before entries arrive must not freeze an empty session queue:
        // no recall screen, so neither the empty state nor progress may appear.
        composeRule.onNodeWithTag("review_recall_empty").assertDoesNotExist()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
        composeRule.onNodeWithTag("review_entries_loading").assertIsDisplayed()
    }

    @Test
    fun emptyReviewCountsDisableSingleAndMixedStarts() {
        val repository = FakeReviewRepository(
            summaries = listOf(
                ReviewLanguageSummary("en", due = 0, newCount = 0, inScope = 4),
                ReviewLanguageSummary("ja", due = 0, newCount = 0, inScope = 2),
            ),
        )
        setReviewHome(repository)

        composeRule.onNodeWithTag("review_start_en").assertIsNotEnabled()
        composeRule.onNodeWithTag("review_start_ja").assertIsNotEnabled()
        composeRule.onNodeWithTag("review_start_mixed").assertIsNotEnabled()
    }

    @Test
    fun restoredQueueShowsLoadingInsteadOfFalseEmptyState() {
        val restoredQueue = ReviewQueueState.fromEntries(
            entries = listOf(ReviewLexemeEntry(3L, "en", "apple")),
            mode = ReviewQueueMode.SINGLE,
            languageTag = "en",
        )
        // Hoisted for the same reason as above: the never-emitting fake must not
        // be rebuilt by a recomposition.
        val repository = FakeReviewRepository(entriesNeverEmit = true)

        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = repository,
                    initialQueue = restoredQueue,
                )
            }
        }

        // Restored queue + entries still in flight is "loading", never "no words
        // left", and never a card built from incomplete entries.
        composeRule.onNodeWithTag("review_recall_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("review_recall_empty").assertDoesNotExist()
        composeRule.onNodeWithTag("review_recall_lexeme").assertDoesNotExist()
    }

    @Test
    fun reviewHomeShowsLoadingUntilTheScheduleArrives() {
        val repository = FakeReviewRepository(summariesNeverEmit = true)
        composeRule.setContent {
            MaterialTheme { ReviewHomeScreen(repository = repository) }
        }
        composeRule.onNodeWithTag("review_home_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("review_home_empty").assertDoesNotExist()
    }

    @Test
    fun reviewHomeExplainsAnEmptyScheduleAndKeepsLanguageCards() {
        val emptyRepository = FakeReviewRepository(
            summaries = listOf(
                ReviewLanguageSummary("en", due = 0, newCount = 0),
                ReviewLanguageSummary("ja", due = 0, newCount = 0),
            ),
            entries = emptyList(),
        )
        composeRule.setContent {
            MaterialTheme { ReviewHomeScreen(repository = emptyRepository) }
        }
        composeRule.onNodeWithTag("review_home_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("review_home_loading").assertDoesNotExist()
        composeRule.onNodeWithTag("review_card_en").assertIsDisplayed()
    }

    private fun setReviewHome(repository: FakeReviewRepository = FakeReviewRepository()) {
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }
    }
}
