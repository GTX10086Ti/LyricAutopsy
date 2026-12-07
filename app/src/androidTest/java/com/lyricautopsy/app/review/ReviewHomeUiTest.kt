package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
            .assert(hasText("到期 0 · 新词 3", substring = true))
        composeRule.onNodeWithTag("review_card_ja").assertIsDisplayed()
        composeRule.onNodeWithText("日语 JA").assertIsDisplayed()
        composeRule.onNodeWithTag("review_count_ja")
            .assert(hasText("到期 0 · 新词 2", substring = true))
        composeRule.onNodeWithTag("review_due_explanation")
            .assert(hasText("T11.7", substring = true))
    }

    @Test
    fun singleLanguageStartCreatesOnlyThatLanguageQueueAndCanReturn() {
        setReviewHome()

        composeRule.onNodeWithTag("review_start_ja").performClick()
        composeRule.onNodeWithTag("review_queue_ready")
            .assert(hasText("日语 · 2 个词条", substring = true))
        composeRule.onNodeWithTag("review_card_en").assertDoesNotExist()

        composeRule.onNodeWithTag("review_queue_back").performClick()
        composeRule.onNodeWithTag("review_card_en").assertIsDisplayed()
        composeRule.onNodeWithTag("review_card_ja").assertIsDisplayed()
    }

    @Test
    fun mixedReviewIsAnExplicitSeparateActionWithBothLanguages() {
        setReviewHome()

        composeRule.onNodeWithText("主动选择；可能增加语言切换负担。").assertIsDisplayed()
        composeRule.onNodeWithTag("review_start_mixed").performClick()

        composeRule.onNodeWithTag("review_queue_ready").assert(
            hasText("混合 · 5 个词条（英语 3 · 日语 2）", substring = true),
        )
    }

    @Test
    fun allLexemesIsAnExplicitT12Placeholder() {
        setReviewHome()

        composeRule.onNodeWithTag("review_all_lexemes_placeholder")
            .assert(hasText("全部词条由 T12 提供"))
    }

    @Test
    fun queueIsNotRegeneratedByLaterRepositoryEmissions() {
        val repository = FakeReviewRepository()
        setReviewHome(repository)

        composeRule.onNodeWithTag("review_start_en").performClick()
        repository.entries.value = repository.entries.value + ReviewLexemeEntry(99L, "en", "zzz")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("review_queue_ready")
            .assert(hasText("英语 · 3 个词条", substring = true))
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

    private fun setReviewHome(repository: FakeReviewRepository = FakeReviewRepository()) {
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }
    }

    private class FakeReviewRepository : ReviewRepository {
        val summaries = MutableStateFlow(
            listOf(
                ReviewLanguageSummary("en", due = 0, newCount = 3),
                ReviewLanguageSummary("ja", due = 0, newCount = 2),
            ),
        )
        val entries = MutableStateFlow(
            listOf(
                ReviewLexemeEntry(1L, "en", "memory"),
                ReviewLexemeEntry(2L, "en", "linger"),
                ReviewLexemeEntry(3L, "en", "apple"),
                ReviewLexemeEntry(4L, "ja", "残る"),
                ReviewLexemeEntry(5L, "ja", "消える"),
            ),
        )

        override fun observeLanguageSummaries(): Flow<List<ReviewLanguageSummary>> = summaries

        override fun observeLexemeEntries(): Flow<List<ReviewLexemeEntry>> = entries
    }
}
