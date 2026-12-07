package com.lyricautopsy.app.review

import com.lyricautopsy.app.data.ReviewEventDao
import com.lyricautopsy.app.data.ReviewEventEntity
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
 * T11.6 write seam: one final result becomes exactly one appended event with the
 * lexeme, both ratings, the re-rating flag, the detail flag and the timestamp.
 *
 * The DAO is an in-memory fake here so the mapping from the in-memory result to
 * the row can be checked without Room; the real insert/read/cascade contract is
 * covered by `ReviewEventDaoTest` on a device.
 */
class ReviewEventWriterTest {
    private val dao = RecordingReviewEventDao()
    private val writer = ReviewEventWriterImpl(dao)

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
        // Export identity is fresh and stable, never the local row number.
        assertEquals(stored.externalUuid, UUID.fromString(stored.externalUuid).toString())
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

    /** Ordered in-memory stand-in for the Room DAO; no update/delete exists. */
    private class RecordingReviewEventDao : ReviewEventDao {
        val events = mutableListOf<ReviewEventEntity>()
        private var nextId = 1L

        override suspend fun insert(event: ReviewEventEntity): Long {
            val id = nextId++
            events += event.copy(eventId = id)
            return id
        }

        override suspend fun eventsForLexeme(lexemeId: Long): List<ReviewEventEntity> =
            events.filter { it.lexemeId == lexemeId }.sortedWith(ORDER)

        override suspend fun events(): List<ReviewEventEntity> = events.sortedWith(ORDER)

        override suspend fun count(): Int = events.size

        private companion object {
            val ORDER = compareBy<ReviewEventEntity>({ it.occurredAt }, { it.eventId })
        }
    }
}
