package com.lyricautopsy.app.study

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.review.COMPLETION_NOTICE_TEST_TAG
import com.lyricautopsy.app.review.NEXT_LEXEME_TEST_TAG
import com.lyricautopsy.app.review.ReviewEventWriterImpl
import com.lyricautopsy.app.review.ReviewHomeScreen
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.review.SimpleReviewSchedulePolicy
import com.lyricautopsy.app.review.provisionalRatingLabel
import com.lyricautopsy.app.review.ratingTestTag
import com.lyricautopsy.app.review.reratingTestTag
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 16: an active review session freezes its ordered identities, current
 * question, completed set and provisional judgement across scope edits and
 * recreation, while the next session uses the saved scope.
 */
@RunWith(AndroidJUnit4::class)
class ReviewScopeSessionDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var ids: AfterTheRainIds
    private lateinit var scopeRepository: LearningScopeRepository
    private val wallNow = System.currentTimeMillis()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun createDatabase() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        ids = database.seedAfterTheRainFixture(
            now = wallNow,
            futureOffsetMs = 86_400_000L,
        )
        scopeRepository = RoomLearningScopeRepository(database)
        Unit
    }

    @After
    fun closeDatabase() {
        ioScope.cancel()
        database.close()
        Unit
    }

    @Test
    fun scopeChangeFromRecallAndDetailKeepsSessionAndRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = ReviewRepositoryImpl(database.lexemeDao()),
                    scopeRepository = scopeRepository,
                    now = { wallNow },
                )
            }
        }
        awaitCount("review_count_en", "到期 1 · 新词 1 · 范围内 4")
        awaitCount("review_count_ja", "到期 1 · 新词 2 · 范围内 3")

        composeRule.onNodeWithTag("review_start_mixed").performScrollTo().performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("happy")
        assertRecallClueFree()

        // Open scope from recall, cancel, and return to the same clue-free card.
        composeRule.onNodeWithTag("review_recall_scope").performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_language_en").assertIsSelected()
        composeRule.onNodeWithTag("scope_cancel").performClick()
        waitForNoTag("scope_title")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("happy")
        assertRecallClueFree()

        // Complete the first card so the session carries a non-empty completed set.
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.KNOW)).performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("happy")
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("harbor")

        // Reveal the answer with 模糊, then open scope from the revealed answer.
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.FUZZY)).performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("harbor")
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals(provisionalRatingLabel(ReviewRating.FUZZY))
        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()

        composeRule.onNodeWithTag("review_detail_scope").performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 0")
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitForNoTag("scope_title")

        // The current card left the next queue, yet the stage and judgment stay.
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("harbor")
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals(provisionalRatingLabel(ReviewRating.FUZZY))
        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()

        // Recreating the screen keeps the revealed answer and provisional choice.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("harbor")
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals(provisionalRatingLabel(ReviewRating.FUZZY))
        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()

        // The original ordered session and completed set continue unchanged.
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 3 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("夜")

        finishCard("第 3 / 5 词条", "夜")
        finishCard("第 4 / 5 词条", "心")
        finishCard("第 5 / 5 词条", "空")
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertTextEquals("本轮复习完成")

        // Fresh counts reflect the saved scope: English is now explicitly empty.
        awaitCount("review_count_en", "到期 0 · 新词 0 · 范围内 0")
        awaitCount("review_count_ja", "到期 1 · 新词 2 · 范围内 3")
        composeRule.onNodeWithTag("review_start_en")
            .performScrollTo()
            .assertIsNotEnabled()
            .assert(hasText("暂无待复习词条"))
        composeRule.onNodeWithTag("review_mixed_count")
            .performScrollTo()
            .assert(hasText("可复习 3 词"))

        // The next mixed queue contains only the Japanese cards still in scope.
        composeRule.onNodeWithTag("review_start_mixed").performScrollTo().performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("夜")
    }

    @Test
    fun advanceAfterScopeChangeRecordsOneFinalEventAndLeavingWritesNothing() {
        val written = AtomicInteger(0)
        val writer = ReviewEventWriterImpl(
            dao = database.reviewRecordingDao(),
            schedulePolicy = SimpleReviewSchedulePolicy(),
            now = { wallNow },
        )
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = ReviewRepositoryImpl(database.lexemeDao()),
                    scopeRepository = scopeRepository,
                    now = { wallNow },
                    onFinalResult = { result ->
                        ioScope.launch {
                            writer.record(result, detailOpened = true, occurredAt = wallNow)
                            written.incrementAndGet()
                        }
                    },
                )
            }
        }
        awaitCount("review_count_en", "到期 1 · 新词 1 · 范围内 4")

        composeRule.onNodeWithTag("review_start_mixed").performScrollTo().performClick()
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("happy")
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.FUZZY)).performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("happy")

        // Change scope while the answer is revealed, emptying English.
        composeRule.onNodeWithTag("review_detail_scope").performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 0")
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitForNoTag("scope_title")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("happy")

        // Change the provisional rating: still nothing has been written.
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.KNOW)).performClick()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals(provisionalRatingLabel(ReviewRating.KNOW))
        assertEquals(0, written.get())
        assertEquals(0, runBlocking { database.reviewEventDao().count() })
        // The fixture already seeds three Review States (harbor, fade, 心);
        // changing a provisional rating must leave that set untouched.
        assertEquals(3, runBlocking { database.reviewStateDao().count() })
        assertNull(runBlocking { database.reviewStateDao().stateFor(ids.happy) })

        // Advancing records exactly one event and state for the original lexeme.
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.waitUntil(10_000L) { written.get() == 1 }
        val events = runBlocking { database.reviewEventDao().events() }
        assertEquals(1, events.size)
        val event = events.single()
        assertEquals(ids.happy, event.lexemeId)
        assertEquals(ReviewRating.FUZZY.storageKey, event.initialRating)
        assertEquals(ReviewRating.KNOW.storageKey, event.finalRating)
        assertTrue(event.wasRerated)
        assertTrue(event.detailOpened)
        val states = runBlocking { database.reviewStateDao().states() }
        assertEquals(4, states.size)
        val happyState = states.single { it.lexemeId == ids.happy }
        assertEquals(ReviewRating.KNOW.storageKey, happyState.lastRating)

        // Leaving a later pending judgement without advancing writes nothing.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("harbor")
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.FUZZY)).performClick()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals(provisionalRatingLabel(ReviewRating.FUZZY))
        composeRule.onNodeWithTag("review_detail_exit").performClick()
        composeRule.onNodeWithTag("review_pending_exit_discard").performClick()
        composeRule.onNodeWithTag("review_home_title").assertIsDisplayed()
        assertEquals(1, written.get())
        assertEquals(1, runBlocking { database.reviewEventDao().count() })
        assertEquals(4, runBlocking { database.reviewStateDao().count() })
        assertFalse(runBlocking { database.reviewEventDao().events() }.any { it.lexemeId != ids.happy })
    }

    @Test
    fun singleLanguageSessionKeepsQuestionWhenScopeBecomesEmptyAndNextSessionUsesIt() {
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = ReviewRepositoryImpl(database.lexemeDao()),
                    scopeRepository = scopeRepository,
                    now = { wallNow },
                )
            }
        }
        awaitCount("review_count_en", "到期 1 · 新词 1 · 范围内 4")

        composeRule.onNodeWithTag("review_start_en").performScrollTo().performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("happy")

        // Empty the English scope from recall: the current question stays.
        composeRule.onNodeWithTag("review_recall_scope").performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 0")
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitForNoTag("scope_title")
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("happy")
        assertRecallClueFree()

        finishCard("第 1 / 2 词条", "happy")
        finishCard("第 2 / 2 词条", "harbor")
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertTextEquals("本轮复习完成")

        awaitCount("review_count_en", "到期 0 · 新词 0 · 范围内 0")
        awaitCount("review_count_ja", "到期 1 · 新词 2 · 范围内 3")
        composeRule.onNodeWithTag("review_start_en")
            .performScrollTo()
            .assertIsNotEnabled()
            .assert(hasText("暂无待复习词条"))
        composeRule.onNodeWithTag("review_mixed_count")
            .performScrollTo()
            .assert(hasText("可复习 3 词"))

        // Reopening the scope shows the persisted empty selection.
        composeRule.onNodeWithTag("review_scope_en").performScrollTo().performClick()
        waitForText("已保存 0 → 应用后 0")
        composeRule.onNodeWithTag("scope_empty_warning")
            .performScrollTo()
            .assert(hasText("未选择分组，仅保留强制学习的词条", substring = true))
        composeRule.onNodeWithTag("scope_cancel").performClick()
        waitForNoTag("scope_title")

        // Japanese still starts on its own, and mixed uses only Japanese cards.
        composeRule.onNodeWithTag("review_start_ja")
            .performScrollTo()
            .assert(hasText("开始复习 · 3 词"))
            .performClick()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("夜")
    }

    private fun finishCard(expectedProgress: String, expectedForm: String) {
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals(expectedProgress)
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals(expectedForm)
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.KNOW)).performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals(expectedForm)
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
    }

    /** Recall carries no answer content before or after a scope edit. */
    private fun assertRecallClueFree() {
        listOf("基础释义", "释义", "读音", "发音", "语境", "语法", "标签", "笔记")
            .forEach { token ->
                composeRule.onAllNodes(
                    hasText(token, substring = true),
                    useUnmergedTree = true,
                ).assertCountEquals(0)
            }
    }

    private fun waitForNoTag(tag: String, timeoutMillis: Long = 15_000) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        }
        Unit
    }

    private fun waitForText(text: String, timeoutMillis: Long = 15_000) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        Unit
    }

    private fun awaitCount(tag: String, expected: String) {
        composeRule.waitUntil(15_000L) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().any { node ->
                    node.config
                        .getOrNull(SemanticsProperties.Text)
                        ?.any { it.text.contains(expected) } == true
                }
        }
        Unit
    }
}
