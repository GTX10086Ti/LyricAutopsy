package com.lyricautopsy.app.data

import androidx.annotation.VisibleForTesting
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

/**
 * Append-only access to the review-event history (T11.6).
 *
 * There is deliberately **no update and no delete**: the only write is [insert],
 * so completing the same lexeme twice keeps both rows and every previously
 * stored field stays exactly as it was. Reads are ordered by [ReviewEventEntity]
 * `occurredAt` then `id`, so two events of one lexeme stay in the order they
 * happened even when their timestamps collide.
 */
@Dao
interface ReviewEventDao {
    @Insert
    suspend fun insert(event: ReviewEventEntity): Long

    @Query(
        "SELECT * FROM review_events WHERE lexemeId = :lexemeId " +
            "ORDER BY occurredAt ASC, id ASC",
    )
    suspend fun eventsForLexeme(lexemeId: Long): List<ReviewEventEntity>

    /** Test/verification seam over the whole history; ordered like [eventsForLexeme]. */
    @VisibleForTesting
    @Query("SELECT * FROM review_events ORDER BY occurredAt ASC, id ASC")
    suspend fun events(): List<ReviewEventEntity>

    /** Test/verification seam; no production path counts the whole history yet. */
    @VisibleForTesting
    @Query("SELECT COUNT(*) FROM review_events")
    suspend fun count(): Int
}
