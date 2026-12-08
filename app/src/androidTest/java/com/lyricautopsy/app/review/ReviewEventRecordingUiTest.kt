package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.ReviewEventDao
import com.lyricautopsy.app.data.ReviewStateDao
import com.lyricautopsy.app.data.ReviewStateEntity
import java.util.concurrent.TimeUnit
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T11.6/T11.7 on the real run path: `ReviewHomeScreen.onFinalResult` is wired to
 * the production [ReviewEventWriterImpl] over an in-memory database, so pressing
 * "下一词" appends a Review Event **and** updates the lexeme's Review State.
 *
 * The first test reads the event rows back and proves append-only behaviour; the
 * second proves the home's "到期 / 新词" numbers are the ones the recorded state
 * actually implies (new drops after a judgement, due turns non-zero only once a
 * past due time exists).
 */
@RunWith(AndroidJUnit4::class)
class ReviewEventRecordingUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var dao: ReviewEventDao
    private lateinit var stateDao: ReviewStateDao
    private lateinit var scope: CoroutineScope
    private val written = AtomicInteger(0)

    @Before
    fun createDatabaseAndSeedLexemes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.reviewEventDao()
        stateDao = database.reviewStateDao()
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
        val writer = productionWriter()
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

        // T11.7: the three lexemes judged in the first round each have one state
        // row, and re-judging "apple" grew that same row instead of adding one.
        val states = runBlocking { stateDao.states() }
        assertEquals(listOf(1L, 2L, 3L), states.map { it.lexemeId })
        assertEquals(2, states.first { it.lexemeId == 3L }.reviewCount)
        assertEquals("FUZZY", states.first { it.lexemeId == 3L }.lastRating)
    }

    /**
     * T11.7: the home shows the counts the stored state implies.
     *
     * Starting point is "nothing reviewed": every seeded lexeme is new and none
     * is due. Judging one English lexeme gives it a state that is not due yet, so
     * the new count drops and the due count stays 0 — that is exactly the "review
     * one word and its new-count goes down" contract. Seeding a state whose
     * `dueAt` is already in the past then makes the due count non-zero, proving
     * the number comes from `review_states` and not from the event history.
     */
    @Test
    fun homeCountsComeFromTheRecordedStateNotFromAConstant() {
        val writer = productionWriter()
        val repository = ReviewRepositoryImpl(database.lexemeDao())
        // The due count is computed at the app's real wall clock, so the seeded
        // instants have to be relative to it: `NOW` alone is a fixed 2023
        // instant that every judgement would already have outlived.
        val nowInstant = System.currentTimeMillis()
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = repository,
                    onFinalResult = { result ->
                        scope.launchRecord(written) {
                            writer.record(result, detailOpened = true, occurredAt = nowInstant)
                        }
                    },
                )
            }
        }

        awaitCount("review_count_en", "到期 0 · 新词 3")
        awaitCount("review_count_ja", "到期 0 · 新词 2")

        composeRule.onNodeWithTag("review_start_en").performClick()
        answerAndAdvance("第 1 / 3 词条", "apple", ReviewRating.KNOW)
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }
        // The state written by that judgement is scheduled into the future, so it
        // is neither due nor new any more.
        composeRule.onNodeWithTag("review_recall_exit").performClick()
        awaitCount("review_count_en", "到期 0 · 新词 2")
        awaitCount("review_count_ja", "到期 0 · 新词 2")

        // A lexeme whose state is already overdue is due; the rest stay as they
        // were. Written through the real DAO, so this is the same table the app
        // reads.
        runBlocking {
            stateDao.upsertState(
                ReviewStateEntity(
                    lexemeId = 2L,
                    lastRating = ReviewRating.FUZZY.storageKey,
                    lastReviewedAt = nowInstant - 4_000L,
                    dueAt = nowInstant - 1L,
                    reviewCount = 1,
                    updatedAt = nowInstant - 4_000L,
                ),
            )
        }
        awaitCount("review_count_en", "到期 1 · 新词 1")
        awaitCount("review_count_ja", "到期 0 · 新词 2")
    }

    /**
     * T11.8 on the real run path: the clock the screen is given is the one the
     * event is measured with.
     *
     * The home gets a manual clock, so "recall shown → first rating" is a value
     * this test chooses: start the round, advance the clock, rate, spend more
     * time in detail, re-rate, advance again. The stored event must carry the
     * *first* rating's distance (not the confirmation time), the re-rating and
     * detail flags, and the scheduler version of the policy that computed
     * `dueAt`.
     */
    @Test
    fun theEventRecordsTheResponseTimeTheDetailFlagsAndTheSchedulerVersion() {
        val clock = ManualClock(1_700_000_000_000L)
        val writer = productionWriter()
        setReviewHome(now = clock::now) { result ->
            scope.launchRecord(written) { writer.record(result, detailOpened = true) }
        }

        composeRule.onNodeWithTag("review_start_en").performClick()
        // The recall page is up; the user thinks for 2 750 ms.
        clock.advanceBy(2_750L)
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.KNOW)).performClick()
        // ...reads the detail for 6 000 ms, then changes the judgement.
        clock.advanceBy(6_000L)
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()
        clock.advanceBy(1_000L)
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()

        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }

        val event = runBlocking { dao.events() }.single()
        // AC1: exactly the recall-shown → first-rating distance, unaffected by
        // the 6 000 ms spent in detail before re-rating.
        assertEquals(2_750L, event.responseTimeMs)
        // AC2: the detail was opened and the judgement changed.
        assertTrue(event.detailOpened)
        assertTrue(event.wasRerated)
        assertEquals("KNOW", event.initialRating)
        assertEquals("FORGET", event.finalRating)
        // AC3: the version names the algorithm that scheduled this row.
        assertEquals(PLACEHOLDER_SCHEDULER_VERSION, event.schedulerVersion)
        assertEquals("simple-fixed-v1", event.schedulerVersion)
        // The real UI path still uses today's 1-day interval for 忘记.
        val state = runBlocking { stateDao.stateFor(event.lexemeId)!! }
        assertEquals(event.occurredAt + TimeUnit.DAYS.toMillis(1), state.dueAt)

        // The next card restarts the measurement at the advance instant, so the
        // first card's 2 750 ms cannot leak into the second event.
        clock.advanceBy(500L)
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.FUZZY)).performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 2 }

        val second = runBlocking { dao.events() }.last()
        assertEquals(2L, second.lexemeId)
        assertEquals(500L, second.responseTimeMs)
    }

    /**
     * AC4 on the real table: an event written by another algorithm does not
     * rewrite, or retro-attribute, the rows that came before it.
     */
    @Test
    fun aLaterSchedulerVersionDoesNotRewriteEarlierEvents() {
        val clock = ManualClock(1_700_000_000_000L)
        val currentWriter = productionWriter()
        setReviewHome(now = clock::now) { result ->
            scope.launchRecord(written) { currentWriter.record(result, detailOpened = true) }
        }

        composeRule.onNodeWithTag("review_start_en").performClick()
        clock.advanceBy(800L)
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.KNOW)).performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }
        val beforeSwap = runBlocking { dao.events() }.single()

        // The same table, a different algorithm identity (what T11.9 would do).
        val futureWriter = ReviewEventWriterImpl(
            dao = database.reviewRecordingDao(),
            schedulePolicy = FixedIntervalVersionPolicy("some-future-v2"),
            now = { NOW },
        )
        runBlocking {
            futureWriter.record(
                ReviewFinalResult(1L, ReviewRating.FUZZY, ReviewRating.FUZZY, responseTimeMs = 3_000L),
                detailOpened = false,
                occurredAt = NOW + 1_000L,
            )
        }

        val afterSwap = runBlocking { dao.events() }
        assertEquals(2, afterSwap.size)
        // The history is ordered by `occurredAt`, and the future row carries a
        // fixed (earlier) instant, so rows are matched by their export identity.
        val later = afterSwap.single { it.externalUuid == beforeSwap.externalUuid }
        val future = afterSwap.single { it.externalUuid != beforeSwap.externalUuid }
        // AC4: the earlier row is untouched, field for field...
        assertEquals(beforeSwap, later)
        assertEquals("simple-fixed-v1", beforeSwap.schedulerVersion)
        assertEquals(800L, later.responseTimeMs)
        // ...and the new row states its own version, so both remain explainable.
        assertEquals("some-future-v2", future.schedulerVersion)
        assertEquals(3_000L, future.responseTimeMs)
        assertFalse(future.detailOpened)
        assertNotEquals(later.schedulerVersion, future.schedulerVersion)
        // The replacement policy's own interval is persisted too, not just its
        // label: the UI and Room state stay in step after the swap.
        assertEquals("some-future-v2", future.schedulerVersion)
        val futureState = runBlocking { stateDao.stateFor(1L)!! }
        assertEquals(NOW + 1_000L + 60_000L, futureState.dueAt)
    }

    /**
     * T11.11 on the real write path: a full Japanese round walks the spec's
     * `recall → detail → detail → recall` cycle (with a re-rating) and then
     * finishes, leaving exactly one committed event and one state row per
     * completed lexeme. `FakeReviewRepository` alone cannot prove the write
     * half, so this test wires [onFinalResult] to [ReviewEventWriterImpl].
     */
    @Test
    fun japaneseRoundRunsTheWholeStateMachineWithOneEventPerLexeme() {
        val writer = productionWriter()
        setReviewHome { result ->
            scope.launchRecord(written) { writer.record(result, detailOpened = true) }
        }

        composeRule.onNodeWithTag("review_start_ja").performClick()
        // recall(残る) → detail → detail (FUZZY becomes FORGET) → recall(消える).
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("残る")
        rateInDetailThenRerate(
            expectedForm = "残る",
            initial = ReviewRating.FUZZY,
            rerated = ReviewRating.FORGET,
            committedBefore = 0,
        )
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()

        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 2 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("消える")
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }
        answerAndAdvance("第 2 / 2 词条", "消える", ReviewRating.KNOW)
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG)
            .assertTextEquals("本轮复习完成")
        composeRule.onNodeWithTag("review_home_title").assertExists()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 2 }

        val events = runBlocking { dao.events() }
        // One event and one state per completed lexeme, even though 残る was
        // judged twice inside the detail before "下一词" was pressed.
        assertOneFinalEventAndStatePerLexeme(listOf(4L, 5L))
        val rerated = events.single { it.lexemeId == 4L }
        assertEquals("FUZZY", rerated.initialRating)
        assertEquals("FORGET", rerated.finalRating)
        assertTrue(rerated.wasRerated)
        val plain = events.single { it.lexemeId == 5L }
        assertEquals("KNOW", plain.initialRating)
        assertEquals("KNOW", plain.finalRating)
        assertFalse(plain.wasRerated)
    }

    /**
     * T11.11 on the explicit mixed queue: five cards across both languages run
     * through the real writer with re-ratings on one English and one Japanese
     * card. The result is five distinct final events and five state rows, so a
     * cross-language session neither loses nor duplicates a judgement.
     */
    @Test
    fun mixedRoundRunsTheWholeStateMachineWithOneEventPerLexeme() {
        val restorationTester = createRestorableReviewHome()

        composeRule.onNodeWithTag("review_start_mixed").performClick()
        // Head-form order across languages: apple, linger, memory, 残る, 消える.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("apple")
        rateInDetailThenRerate(
            expectedForm = "apple",
            initial = ReviewRating.FUZZY,
            rerated = ReviewRating.KNOW,
            committedBefore = 0,
        )
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }

        answerAndAdvance("第 2 / 5 词条", "linger", ReviewRating.FUZZY)
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 2 }
        // A mixed queue survives an interruption: progress resumes on memory and
        // the two committed events are not replayed.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 3 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("memory")
        assertEquals(2, written.get())
        assertEquals(2, runBlocking { dao.count() })
        answerAndAdvance("第 3 / 5 词条", "memory", ReviewRating.FORGET)
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 3 }
        answerAndAdvance("第 4 / 5 词条", "残る", ReviewRating.KNOW)
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 4 }
        // recall(消える) → detail → detail (KNOW becomes FORGET) → review home.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 5 / 5 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("消える")
        rateInDetailThenRerate(
            expectedForm = "消える",
            initial = ReviewRating.KNOW,
            rerated = ReviewRating.FORGET,
            committedBefore = 4,
        )
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG)
            .assertTextEquals("本轮复习完成")
        composeRule.onNodeWithTag("review_home_title").assertExists()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 5 }

        val events = runBlocking { dao.events() }
        assertOneFinalEventAndStatePerLexeme(listOf(3L, 2L, 1L, 4L, 5L))
        val englishRerated = events.single { it.lexemeId == 3L }
        assertEquals("FUZZY", englishRerated.initialRating)
        assertEquals("KNOW", englishRerated.finalRating)
        assertTrue(englishRerated.wasRerated)
        val japaneseRerated = events.single { it.lexemeId == 5L }
        assertEquals("KNOW", japaneseRerated.initialRating)
        assertEquals("FORGET", japaneseRerated.finalRating)
        assertTrue(japaneseRerated.wasRerated)
        assertFalse(events.single { it.lexemeId == 4L }.wasRerated)
    }

    /**
     * T11.8 across a restore: the first card of a restored recall page is
     * measured from when that page is shown *again*.
     *
     * A restored session comes back while the entries are still loading, so
     * neither the instant the state was saved nor the composition instant before
     * the words land may count. Only the time the learner actually had the card
     * on screen is measured — hence the exact 1 250 ms below.
     */
    @Test
    fun aRestoredRecallPageIsMeasuredFromWhenItIsShownAgain() {
        val clock = ManualClock(1_700_000_000_000L)
        val writer = productionWriter()
        setReviewHome(
            now = clock::now,
            initialQueue = ReviewQueueState.fromEntries(
                entries = ENTRIES,
                mode = ReviewQueueMode.SINGLE,
                languageTag = "en",
            ),
        ) { result ->
            scope.launchRecord(written) { writer.record(result, detailOpened = true) }
        }

        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 1 / 3 词条")
        clock.advanceBy(1_250L)
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.KNOW)).performClick()
        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }

        val event = runBlocking { dao.events() }.single()
        assertEquals(1_250L, event.responseTimeMs)
    }

    /**
     * T11.10 AC3 on the real write path: a process-recreation-style restore
     * between two "下一词" clicks neither rewinds the queue nor writes the
     * already-submitted judgement a second time. Only the two remaining clicks
     * append rows, so the finished round has exactly one event per lexeme.
     */
    @Test
    fun submittedEventsAreNotDuplicatedByStateRestoration() {
        val restorationTester = createRestorableReviewHome()

        composeRule.onNodeWithTag("review_start_en").performClick()
        answerAndAdvance("第 1 / 3 词条", "apple", ReviewRating.KNOW)
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }

        // Snapshot the committed history *before* the restore: the same rows
        // must still be there afterwards, with no extra row for the first word.
        val beforeRestore = runBlocking { dao.events() }
        assertEquals(1, beforeRestore.size)
        val firstEvent = beforeRestore.single()
        assertEquals(3L, firstEvent.lexemeId)
        assertEquals("KNOW", firstEvent.initialRating)
        assertEquals("KNOW", firstEvent.finalRating)

        restorationTester.emulateSavedInstanceStateRestore()

        // AC1: the saved queue resumes on the second word, not on apple again.
        composeRule.onNodeWithTag("review_recall_progress").assertTextEquals("第 2 / 3 词条")
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        assertEquals(1, written.get())
        assertEquals(beforeRestore, runBlocking { dao.events() })

        answerAndAdvance("第 2 / 3 词条", "linger", ReviewRating.FUZZY)
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 2 }
        answerAndAdvance("第 3 / 3 词条", "memory", ReviewRating.FORGET)
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 3 }
        composeRule.onNodeWithTag(COMPLETION_NOTICE_TEST_TAG).assertTextEquals("本轮复习完成")

        val events = runBlocking { dao.events() }
        // AC3: three confirmations, three rows, no restore-induced duplicate.
        assertEquals(3, events.size)
        assertEquals(firstEvent, events.first())
        assertEquals(listOf(3L, 2L, 1L), events.map { it.lexemeId })
        assertEquals(events.map { it.lexemeId }.toSet().size, events.size)
        assertEquals(listOf("KNOW", "FUZZY", "FORGET"), events.map { it.initialRating })
        assertEquals(listOf("KNOW", "FUZZY", "FORGET"), events.map { it.finalRating })
        // Each row keeps its own export identity, including the one written
        // before the restore; a replay would have reused or replaced it.
        assertEquals(3, events.map { it.externalUuid }.toSet().size)
        assertEquals(firstEvent.externalUuid, events.first().externalUuid)
        events.forEach { event ->
            assertEquals(
                event.externalUuid,
                java.util.UUID.fromString(event.externalUuid).toString(),
            )
        }
    }

    /**
     * T11.10 AC2 with an interruption *inside* the provisional detail: a rating
     * the learner has not confirmed is still not a review event after the saved
     * state is restored. "下一词" after the restore writes exactly one row.
     */
    @Test
    fun aProvisionalRatingInterruptedByRestoreWritesNoEventUntilNext() {
        val restorationTester = createRestorableReviewHome()

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.FUZZY)).performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")

        restorationTester.emulateSavedInstanceStateRestore()

        // The judgement and its binding survive, but they stay provisional.
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：模糊")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")
        assertEquals(0, written.get())
        assertEquals(0, runBlocking { dao.count() })

        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }

        val event = runBlocking { dao.events() }.single()
        assertEquals(3L, event.lexemeId)
        assertEquals("FUZZY", event.initialRating)
        assertEquals("FUZZY", event.finalRating)
        assertFalse(event.wasRerated)
    }

    /**
     * T11.10 AC4 on the UI: a saved session the saver refuses is treated as no
     * session, so the learner lands back on the review home and can start a new
     * round. An old eight-slot save is refused the same way.
     */
    @Test
    fun aCorruptSavedSessionReturnsToReviewHome() {
        val queue = ReviewQueueState.fromEntries(
            entries = ENTRIES.filter { it.languageTag == "en" },
            mode = ReviewQueueMode.SINGLE,
            languageTag = "en",
        )
        val slots = save(ReviewSessionState(queue)).toMutableList()
        slots[4] = "BOGUS_STAGE"
        assertNull(ReviewSessionStateSaver.restore(slots))
        assertNull(ReviewSessionStateSaver.restore(save(ReviewSessionState(queue)).take(8)))

        val repository = FakeReviewRepository()
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(repository = repository)
            }
        }
        // The fake's entries arrive on a Flow: wait until the loading hint is
        // gone before asserting the start button is usable.
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("review_entries_loading")
                .fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("review_home_title").assertExists()
        composeRule.onNodeWithTag("review_start_en").assertExists()
        composeRule.onNodeWithTag("review_recall_progress").assertDoesNotExist()
        composeRule.onNodeWithTag("review_detail").assertDoesNotExist()
    }

    /**
     * T11.10 AC2 across a re-rating: changing the provisional judgement before
     * the restore does not turn it into a final result. "下一词" afterwards
     * writes one row whose initial rating is still the recall-page choice.
     */
    @Test
    fun aReratedDetailInterruptedByRestoreWritesOneFinalEvent() {
        val restorationTester = createRestorableReviewHome()

        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag(ratingTestTag(ReviewRating.FUZZY)).performClick()
        composeRule.onNodeWithTag(reratingTestTag(ReviewRating.FORGET)).performClick()

        restorationTester.emulateSavedInstanceStateRestore()

        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals("暂定判断：忘记")
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("apple")
        assertEquals(0, written.get())
        assertEquals(0, runBlocking { dao.count() })

        composeRule.onNodeWithTag(NEXT_LEXEME_TEST_TAG).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { written.get() == 1 }

        val event = runBlocking { dao.events() }.single()
        assertEquals("FUZZY", event.initialRating)
        assertEquals("FORGET", event.finalRating)
        assertTrue(event.wasRerated)
        assertEquals(3L, event.lexemeId)
        assertEquals(1, runBlocking { dao.count() })
    }

    /** Runs the real `listSaver` with a permissive scope, like `rememberSaveable`. */
    @Suppress("UNCHECKED_CAST")
    private fun save(state: ReviewSessionState?): List<Any> {
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        val saved = ReviewSessionStateSaver.run { scope.run { save(state) } }
        return saved as? List<Any> ?: emptyList()
    }

    /** Hoisted repository/composition for `StateRestorationTester` scenarios. */
    private fun createRestorableReviewHome(): StateRestorationTester {
        val writer = productionWriter()
        return createRestorableReviewHomeWith { result ->
            scope.launchRecord(written) { writer.record(result, detailOpened = true) }
        }
    }

    private fun createRestorableReviewHomeWith(
        onFinalResult: (ReviewFinalResult) -> Unit,
    ): StateRestorationTester {
        // A new fake inside the content would restart its flows on every
        // recomposition, so the restored composition would never settle.
        val repository = FakeReviewRepository()
        return StateRestorationTester(composeRule).apply {
            setContent {
                MaterialTheme {
                    ReviewHomeScreen(
                        repository = repository,
                        onFinalResult = onFinalResult,
                    )
                }
            }
        }
    }

    private fun setReviewHome(
        now: () -> Long = { NOW },
        initialQueue: ReviewQueueState? = null,
        onFinalResult: (ReviewFinalResult) -> Unit,
    ) {
        val repository = FakeReviewRepository()
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = repository,
                    initialQueue = initialQueue,
                    onFinalResult = onFinalResult,
                    now = now,
                )
            }
        }
    }

    /** The production write path: event + state through one transaction. */
    private fun productionWriter(): ReviewEventWriterImpl = ReviewEventWriterImpl(
        dao = database.reviewRecordingDao(),
        schedulePolicy = SimpleReviewSchedulePolicy(),
        now = { NOW },
    )

    /**
     * A clock the test steps by hand, so "how long was the recall page up?" is an
     * assertion instead of a tolerance.
     */
    private class ManualClock(private var instant: Long) {
        fun now(): Long = instant

        fun advanceBy(millis: Long) {
            instant += millis
        }
    }

    /** A different algorithm: shorter interval and its own version (AC4). */
    private class FixedIntervalVersionPolicy(
        override val version: String,
    ) : ReviewSchedulePolicy {
        override fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision =
            ReviewScheduleDecision(
                dueAt = request.reviewedAt + 60_000L,
                version = version,
            )
    }

    /**
     * Waits until the node with [tag] shows [expected] (substring), because the
     * counts arrive from a Room Flow and can lag the click/seed that changed them.
     */
    private fun awaitCount(tag: String, expected: String) {
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().any { node ->
                (node.config.getOrNull(SemanticsProperties.Text) ?: emptyList())
                    .any { it.text.contains(expected) }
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

    /** "下一词" 之前，详情里的暂定判断不得落库。 */
    private fun assertNoEventCommitted(expectedCount: Int) {
        assertEquals(expectedCount, written.get())
        assertEquals(expectedCount, runBlocking { dao.count() })
        assertEquals(expectedCount, runBlocking { stateDao.count() })
    }

    /** recall → detail(暂定) → detail(改判) → 仍零写入；返回后停在 detail。 */
    private fun rateInDetailThenRerate(
        expectedForm: String,
        initial: ReviewRating,
        rerated: ReviewRating,
        committedBefore: Int,
    ) {
        composeRule.onNodeWithTag(ratingTestTag(initial)).performClick()
        composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals(expectedForm)
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals(provisionalRatingLabel(initial))
        assertNoEventCommitted(committedBefore)
        composeRule.onNodeWithTag(reratingTestTag(rerated)).performClick()
        composeRule.onNodeWithTag("review_detail_provisional")
            .assertTextEquals(provisionalRatingLabel(rerated))
        assertNoEventCommitted(committedBefore)
    }

    /** 整轮结束：每个 lexeme 恰好一条 final event、一个 state，导出身份互异。 */
    private fun assertOneFinalEventAndStatePerLexeme(expectedIds: List<Long>) {
        val events = runBlocking { dao.events() }
        assertEquals(expectedIds.size, written.get())
        assertEquals(expectedIds.size, runBlocking { dao.count() })
        assertEquals(expectedIds, events.map { it.lexemeId })
        assertEquals(events.size, events.map { it.lexemeId }.toSet().size)
        assertEquals(events.size, events.map { it.externalUuid }.toSet().size)
        assertTrue(events.all { it.detailOpened && it.occurredAt > 0L })
        events.forEach { event ->
            assertEquals(1, runBlocking { dao.eventsForLexeme(event.lexemeId).size })
            assertEquals(event.externalUuid, java.util.UUID.fromString(event.externalUuid).toString())
        }
        val states = runBlocking { stateDao.states() }
        assertEquals(expectedIds.size, runBlocking { stateDao.count() })
        assertEquals(expectedIds.sorted(), states.map { it.lexemeId })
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
        const val NOW = 1_700_000_000_000L
    }
}
