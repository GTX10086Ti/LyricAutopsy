package com.lyricautopsy.app.review

import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewRecordingDao
import com.lyricautopsy.app.data.ReviewStateEntity
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T11.6/T11.7 write seam: one final result becomes exactly one appended event
 * **and** one Review State row (updated in place on the next confirmation).
 *
 * The DAO is an in-memory fake here so the mapping from the in-memory result to
 * the two rows can be checked without Room — including that the state's dueAt
 * comes from the policy.
 *
 * The fake derives `reviewCount` itself (`RecordingReviewRecordingDao.record`
 * repeats the "previous + 1" arithmetic), so **this test only verifies the
 * writer's field mapping**. That the real `@Transaction record` derives the count
 * inside the transaction, and that a failed second statement rolls the first one
 * back, is covered on a device by `ReviewSchedulingTransactionTest`; the
 * insert/upsert/cascade contract by `ReviewEventDaoTest` and
 * `ReviewStateDaoTest`.
 */
class ReviewEventWriterTest {
    private val dao = RecordingReviewRecordingDao()
    private val policy = FixedSchedulePolicy()
    private val writer = ReviewEventWriterImpl(dao, policy, now = { 999L })

    @Test
    fun `a confirmed result is appended with lexeme ratings timestamp and flags`() = runBlocking {
        writer.record(
            ReviewFinalResult(
                lexemeId = 42L,
                initialRating = ReviewRating.FUZZY,
                finalRating = ReviewRating.FORGET,
            ),
            detailOpened = true,
            occurredAt = 1_700_000_123_456L,
        )

        val stored = dao.events.single()
        // AC1: lexeme, final rating and timestamp.
        assertEquals(42L, stored.lexemeId)
        assertEquals("FORGET", stored.finalRating)
        assertEquals(1_700_000_123_456L, stored.occurredAt)
        // AC2: initial rating and the re-rating flag.
        assertEquals("FUZZY", stored.initialRating)
        assertTrue(stored.wasRerated)
        // AC3: the current flow always confirms from the detail page.
        assertTrue(stored.detailOpened)
        // AC3 (T11.8): the scheduler version names the policy that computed the
        // state's dueAt, and a result without a measurement stores none.
        assertEquals("test-v9", stored.schedulerVersion)
        assertNull(stored.responseTimeMs)
        // Export identity is fresh and stable, never the local row number.
        assertEquals(stored.externalUuid, UUID.fromString(stored.externalUuid).toString())
    }

    @Test
    fun `the measured response time travels from the result into the row`() = runBlocking {
        writer.record(
            ReviewFinalResult(
                lexemeId = 42L,
                initialRating = ReviewRating.KNOW,
                finalRating = ReviewRating.KNOW,
                responseTimeMs = 2_750L,
            ),
            detailOpened = true,
            occurredAt = 1_000L,
        )

        // AC1 (T11.8): the writer stores the session's measurement verbatim — it
        // must not re-derive it from `occurredAt`, which is the confirmation
        // instant, not the rating instant.
        assertEquals(2_750L, dao.events.single().responseTimeMs)
    }

    @Test
    fun `the writer passes the full confirmed context to the scheduling policy`() = runBlocking {
        val captureDao = RecordingReviewRecordingDao()
        val capturing = CapturingSchedulePolicy()
        val capturingWriter = ReviewEventWriterImpl(captureDao, capturing, now = { 999L })

        capturingWriter.record(
            ReviewFinalResult(
                lexemeId = 42L,
                initialRating = ReviewRating.FUZZY,
                finalRating = ReviewRating.KNOW,
                responseTimeMs = 2_750L,
            ),
            detailOpened = true,
            occurredAt = 1_700_000_123_456L,
        )

        // AC(a): no field is dropped or reconstructed from a clock/UI value.
        assertEquals(
            ReviewScheduleRequest(
                rating = ReviewRating.KNOW,
                reviewedAt = 1_700_000_123_456L,
                responseTimeMs = 2_750L,
                initialRating = ReviewRating.FUZZY,
                wasRerated = true,
            ),
            capturing.requests.single(),
        )
    }

    @Test
    fun `replacing the policy changes both the stored due time and version`() = runBlocking {
        val baselineDao = RecordingReviewRecordingDao()
        val replacedDao = RecordingReviewRecordingDao()
        val baselineWriter = ReviewEventWriterImpl(
            baselineDao,
            FixedSchedulePolicy(version = "test-v9"),
            now = { 999L },
        )
        val replacedWriter = ReviewEventWriterImpl(
            replacedDao,
            ReplacedSchedulePolicy(),
            now = { 999L },
        )
        val result = ReviewFinalResult(
            lexemeId = 42L,
            initialRating = ReviewRating.FUZZY,
            finalRating = ReviewRating.KNOW,
            responseTimeMs = 100L,
        )

        baselineWriter.record(result, detailOpened = true, occurredAt = 1_000L)
        replacedWriter.record(result, detailOpened = true, occurredAt = 1_000L)

        // AC(b): swapping one implementation changes both persisted outputs.
        assertEquals("test-v9", baselineDao.events.single().schedulerVersion)
        assertEquals(1_070L, baselineDao.states.single().dueAt)
        assertEquals("replaced-v2", replacedDao.events.single().schedulerVersion)
        assertEquals(1_060L, replacedDao.states.single().dueAt)
        assertNotEquals(baselineDao.events.single().schedulerVersion, replacedDao.events.single().schedulerVersion)
        assertNotEquals("unused-policy-property", replacedDao.events.single().schedulerVersion)
        assertNotEquals(baselineDao.states.single().dueAt, replacedDao.states.single().dueAt)
    }

    @Test
    fun `the scheduler version comes from the injected policy not from a constant`() = runBlocking {
        writer.record(
            ReviewFinalResult(1L, ReviewRating.KNOW, ReviewRating.KNOW),
            detailOpened = true,
            occurredAt = 10L,
        )
        otherVersionWriter.record(
            ReviewFinalResult(1L, ReviewRating.KNOW, ReviewRating.KNOW),
            detailOpened = false,
            occurredAt = 20L,
        )

        // AC3: two policies, two versions — so the column is the algorithm's
        // identity, not a literal this class happens to contain.
        assertEquals("test-v9", dao.events.single().schedulerVersion)
        assertEquals("test-v10", otherDao.events.single().schedulerVersion)
        // AC2: a judgement confirmed without opening the detail is still
        // versioned, and response time is independent of that flag.
        assertFalse(otherDao.events.single().detailOpened)
    }

    @Test
    fun `a rerated judgement keeps the response time of its first rating`() = runBlocking {
        writer.record(
            ReviewFinalResult(
                lexemeId = 5L,
                initialRating = ReviewRating.FUZZY,
                finalRating = ReviewRating.FORGET,
                responseTimeMs = 480L,
            ),
            detailOpened = true,
            occurredAt = 900L,
        )

        val stored = dao.events.single()
        assertTrue(stored.wasRerated)
        // The re-rating changed the judgement, not the measured duration.
        assertEquals(480L, stored.responseTimeMs)
        assertEquals("test-v9", stored.schedulerVersion)
    }

    @Test
    fun `the confirmed rating also writes the lexeme state with the policy due time`() = runBlocking {
        writer.record(
            ReviewFinalResult(42L, ReviewRating.KNOW, ReviewRating.FUZZY),
            detailOpened = true,
            occurredAt = 1_000L,
        )

        val state = dao.states.single()
        // T11.7: one state row describing the *final* rating, not the initial one.
        assertEquals(42L, state.lexemeId)
        assertEquals(ReviewRating.FUZZY.storageKey, state.lastRating)
        assertEquals(1_000L, state.lastReviewedAt)
        // The due time is the policy's answer for that confirmed result; the
        // writer does not do the interval arithmetic itself.
        assertEquals(
            policy.schedule(
                ReviewScheduleRequest(
                    rating = ReviewRating.FUZZY,
                    reviewedAt = 1_000L,
                    responseTimeMs = null,
                    initialRating = ReviewRating.KNOW,
                    wasRerated = true,
                ),
            ).dueAt,
            state.dueAt,
        )
        assertEquals(1, state.reviewCount)
        assertEquals(999L, state.updatedAt)
    }

    @Test
    fun `an unchanged judgement stores the same rating twice without the rerated flag`() = runBlocking {
        writer.record(
            ReviewFinalResult(
                lexemeId = 7L,
                initialRating = ReviewRating.KNOW,
                finalRating = ReviewRating.KNOW,
            ),
            detailOpened = true,
            occurredAt = 5L,
        )

        val stored = dao.events.single()
        assertEquals(stored.initialRating, stored.finalRating)
        assertFalse(stored.wasRerated)
        assertEquals(ReviewRating.KNOW, ReviewRating.fromStorageKey(stored.initialRating))
    }

    @Test
    fun `detail opened is stored independently of the ratings`() = runBlocking {
        writer.record(
            ReviewFinalResult(1L, ReviewRating.KNOW, ReviewRating.KNOW),
            detailOpened = false,
            occurredAt = 10L,
        )
        writer.record(
            ReviewFinalResult(1L, ReviewRating.KNOW, ReviewRating.KNOW),
            detailOpened = true,
            occurredAt = 20L,
        )

        assertEquals(listOf(false, true), dao.events.map { it.detailOpened })
        // The flag never touches the ratings: both rows agree on them.
        assertTrue(dao.events.all { it.initialRating == "KNOW" && it.finalRating == "KNOW" })
    }

    @Test
    fun `recording the same lexeme twice keeps two events with distinct identities`() = runBlocking {
        val firstId = writer.record(
            ReviewFinalResult(9L, ReviewRating.FUZZY, ReviewRating.FUZZY),
            detailOpened = true,
            occurredAt = 100L,
        )
        val firstCopy = dao.events.single()
        val secondId = writer.record(
            ReviewFinalResult(9L, ReviewRating.FORGET, ReviewRating.FORGET),
            detailOpened = true,
            occurredAt = 200L,
        )

        // AC4: append-only — the older row is untouched and both remain.
        assertEquals(2, dao.events.size)
        assertNotEquals(firstId, secondId)
        assertEquals(firstCopy, dao.events.first())
        assertNotEquals(
            dao.events.first().externalUuid,
            dao.events.last().externalUuid,
        )
    }

    @Test
    fun `the same lexeme reviewed twice updates one state row and grows the count`() = runBlocking {
        writer.record(
            ReviewFinalResult(9L, ReviewRating.FUZZY, ReviewRating.FUZZY),
            detailOpened = true,
            occurredAt = 100L,
        )
        writer.record(
            ReviewFinalResult(9L, ReviewRating.FORGET, ReviewRating.FORGET),
            detailOpened = true,
            occurredAt = 200L,
        )

        // AC1: two events, but still exactly one state row for the lexeme.
        assertEquals(2, dao.events.size)
        val state = dao.states.single()
        assertEquals(2, state.reviewCount)
        // The later judgement wins the single row.
        assertEquals(ReviewRating.FORGET.storageKey, state.lastRating)
        assertEquals(200L, state.lastReviewedAt)
        assertEquals(
            policy.schedule(
                ReviewScheduleRequest(
                    rating = ReviewRating.FORGET,
                    reviewedAt = 200L,
                    responseTimeMs = null,
                    initialRating = ReviewRating.FORGET,
                    wasRerated = false,
                ),
            ).dueAt,
            state.dueAt,
        )
    }

    @Test
    fun `a failed write is reported to the caller and a later success clears it`() = runBlocking {
        val failing = object : ReviewEventWriter {
            override suspend fun record(
                result: ReviewFinalResult,
                detailOpened: Boolean,
                occurredAt: Long,
            ): Long = error("disk full")
        }
        val result = ReviewFinalResult(3L, ReviewRating.KNOW, ReviewRating.KNOW)

        // The guard never propagates: the UI gets a message instead of a crash.
        assertEquals(
            REVIEW_EVENT_WRITE_ERROR_MESSAGE,
            recordReviewEventOrNull(failing, result),
        )
        // A successful write reports nothing, which is what clears the notice.
        assertNull(recordReviewEventOrNull(writer, result))
        assertEquals(1, dao.events.size)
        assertEquals(1, dao.states.size)
    }

    @Test
    fun `a cancelled write is rethrown instead of becoming a failure notice`() = runBlocking {
        val cancelling = object : ReviewEventWriter {
            override suspend fun record(
                result: ReviewFinalResult,
                detailOpened: Boolean,
                occurredAt: Long,
            ): Long = throw CancellationException("scope gone")
        }

        // Cancellation is not a write failure: it must reach the caller, not
        // turn into the "not recorded" banner.
        val thrown = runCatching {
            recordReviewEventOrNull(
                cancelling,
                ReviewFinalResult(3L, ReviewRating.KNOW, ReviewRating.KNOW),
            )
        }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
    }

    @Test
    fun `every rating round-trips through its storage key`() {
        ReviewRating.entries.forEach { rating ->
            assertEquals(rating, ReviewRating.fromStorageKey(rating.storageKey))
            assertEquals(rating, ReviewRating.fromStorageKey("  ${rating.storageKey} "))
        }
        assertNull(ReviewRating.fromStorageKey("NOPE"))
        assertNull(ReviewRating.fromStorageKey(null))
    }

    /** One fixed interval per rating, so the writer's mapping is checkable. */
    private class FixedSchedulePolicy(
        override val version: String = "test-v9",
    ) : ReviewSchedulePolicy {
        override fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision =
            ReviewScheduleDecision(
                dueAt = request.reviewedAt + when (request.rating) {
                    ReviewRating.KNOW -> 70L
                    ReviewRating.FUZZY -> 30L
                    ReviewRating.FORGET -> 10L
                },
                version = version,
            )
    }

    /**
     * A genuinely different algorithm: different interval *and* a version that
     * deliberately disagrees with the policy's property, proving the writer uses
     * the per-call decision rather than a class literal or a UI constant.
     */
    private class ReplacedSchedulePolicy : ReviewSchedulePolicy {
        override val version: String = "unused-policy-property"

        override fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision =
            ReviewScheduleDecision(
                dueAt = request.reviewedAt + 60L,
                version = "replaced-v2",
            )
    }

    /** Records the exact request the writer sent across the strategy boundary. */
    private class CapturingSchedulePolicy : ReviewSchedulePolicy {
        override val version: String = "capturing-v1"
        val requests = mutableListOf<ReviewScheduleRequest>()

        override fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision {
            requests += request
            return ReviewScheduleDecision(request.reviewedAt + 1L, version)
        }
    }

    /** A second algorithm identity, to prove the version travels from the policy. */
    private val otherDao = RecordingReviewRecordingDao()
    private val otherVersionWriter = ReviewEventWriterImpl(
        otherDao,
        FixedSchedulePolicy(version = "test-v10"),
        now = { 999L },
    )

    /**
     * Ordered in-memory stand-in for the Room write gateway: append events, keep
     * one state row per lexeme, and derive `reviewCount` the same way the real
     * `@Transaction record` does.
     */
    private class RecordingReviewRecordingDao : ReviewRecordingDao {
        val events = mutableListOf<ReviewEventEntity>()
        val states = mutableListOf<ReviewStateEntity>()
        private var nextId = 1L

        override suspend fun insertEvent(event: ReviewEventEntity): Long {
            val id = nextId++
            events += event.copy(eventId = id)
            return id
        }

        override suspend fun upsertState(state: ReviewStateEntity) {
            states.removeAll { it.lexemeId == state.lexemeId }
            states += state
        }

        override suspend fun storedState(lexemeId: Long): ReviewStateEntity? =
            states.firstOrNull { it.lexemeId == lexemeId }

        override suspend fun record(event: ReviewEventEntity, state: ReviewStateEntity): Long {
            val count = (storedState(event.lexemeId)?.reviewCount ?: 0) + 1
            val id = insertEvent(event)
            upsertState(state.copy(reviewCount = count))
            return id
        }
    }
}
