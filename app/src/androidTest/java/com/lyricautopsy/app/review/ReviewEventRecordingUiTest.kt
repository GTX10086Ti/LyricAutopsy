package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.ReviewEventDao
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T11.6 on the real run path: `ReviewHomeScreen.onFinalResult` is wired to the
 * production [ReviewEventWriterImpl] over an in-memory database, so pressing
 * "下一词" actually appends a Review Event.
 *
 * AC1–AC3 are read back from the rows (lexeme, both ratings, re-rating flag,
 * detail flag, timestamp); AC4 is proved by running a second round over the same
 * lexeme: the row count grows and the earlier rows are byte-for-byte unchanged.
 */
@RunWith(AndroidJUnit4::class)
class ReviewEventRecordingUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var dao: ReviewEventDao
    private lateinit var scope: CoroutineScope
    private val written = AtomicInteger(0)

    @Before
    fun createDatabaseAndSeedLexemes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.reviewEventDao()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // Seed the same lexemes the fake repository offers, so ids and forms do
        // not drift from ReviewTestFixtures.ENTITY when a fixture entry changes.
        ENTRIES.forEach { seedLexeme(it.lexemeId, it.normalizedForm, it.languageTag) }
    }

    @After
    fun closeDatabase() {
        scope.cancel()
        database.close()
    }

    @Test
    fun eachNextAppendsOneEventAndASecondRoundAppendsWithoutRewriting() {
        val writer = ReviewEventWriterImpl(dao)
        setReviewHome { result ->
            scope.launchRecord(written) { writer.record(result, detailOpened = true) }
        }

        composeRule.onNodeWithTag("review_start_en").performClick()
        answerAndAdvance("第 1 / 3 词条", "apple", ReviewRating.KNOW)
        // Second word is judged fuzzy on recall then re-rated to forget in detail.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("linger")
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        answerAndAdvance("第 3 / 3 词条", "memory", ReviewRating.FORGET)

        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertTextEquals("本轮复习完成")
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 3 }

        val firstRound = runBlocking { dao.events() }
        assertEquals(3, firstRound.size)
        assertEquals(listOf(3L, 2L, 1L), firstRound.map { it.lexemeId })
        assertEquals(listOf("KNOW", "FUZZY", "FORGET"), firstRound.map { it.initialRating })
        assertEquals(listOf("KNOW", "FORGET", "FORGET"), firstRound.map { it.finalRating })
        assertEquals(listOf(false, true, false), firstRound.map { it.wasRerated })
        // AC3: every current-path event confirms from the detail page.
        assertTrue(firstRound.all { it.detailOpened })
        // AC1: a real timestamp and a stable, distinct export identity per event.
        assertTrue(firstRound.all { it.occurredAt > 0L })
        assertEquals(3, firstRound.map { it.externalUuid }.toSet().size)
        firstRound.forEach { event ->
            assertEquals(
                event.externalUuid,
                java.util.UUID.fromString(event.externalUuid).toString(),
            )
        }

        // A second round over the same lexemes appends instead of overwriting.
        composeRule.onNodeWithTag("review_start_en").performClick()
        answerAndAdvance("第 1 / 3 词条", "apple", ReviewRating.FUZZY)
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 4 }

        val secondRound = runBlocking { dao.events() }
        assertEquals(4, secondRound.size)
        // AC4: the three earlier rows are unchanged, field for field.
        assertEquals(firstRound, secondRound.take(3))
        val appended = secondRound.last()
        assertEquals(3L, appended.lexemeId)
        assertEquals("FUZZY", appended.initialRating)
        assertEquals("FUZZY", appended.finalRating)
        assertNotEquals(firstRound.first().externalUuid, appended.externalUuid)
    }

    private fun setReviewHome(onFinalResult: (ReviewFinalResult) -> Unit) {
        val repository = FakeReviewRepository()
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = repository,
                    onFinalResult = onFinalResult,
                )
            }
        }
    }

    private fun answerAndAdvance(
        expectedProgress: String,
        expectedForm: String,
        rating: ReviewRating,
    ) {
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals(expectedProgress)
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals(expectedForm)
        composeRule.onNodeWithTag(ratingTestTag(rating)).performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals(expectedForm)
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
    }

    /** Runs one write off the UI thread and counts it when it actually landed. */
    private fun CoroutineScope.launchRecord(
        written: AtomicInteger,
        record: suspend () -> Long,
    ) {
        launch {
            record()
            written.incrementAndGet()
        }
    }

    private fun seedLexeme(id: Long, form: String, language: String = "en") {
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO `lexemes` (`id`, `externalUuid`, `language`, `normalizedForm`, " +
                "`displayForm`, `partOfSpeech`, `ipa`, `reading`, `baseMeaning`, " +
                "`meaningSource`, `createdAt`) " +
                "VALUES($id, 'seed-uuid-$id', '$language', '$form', '$form', 'noun', " +
                "NULL, NULL, 'meaning', 'DICTIONARY', 1700000000000)",
        )
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
