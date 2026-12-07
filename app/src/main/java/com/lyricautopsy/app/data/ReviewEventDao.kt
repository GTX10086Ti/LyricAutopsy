package com.lyricautopsy.app.data

import androidx.annotation.VisibleForTesting
import androidx.room.Dao
import androidx.room.Query

/**
 * Read-only access to the review-event history (T11.6).
 *
 * The write side moved to [ReviewRecordingDao] in T11.7, because "append the
 * event" and "update the lexeme's Review State" must happen in one transaction;
 * keeping a bare insert here would invite a caller to do only half of it. What
 * remains is reads only — no update, no delete — so an ordinary update elsewhere
 * in the app cannot rewrite history and a later re-judgement of the same lexeme
 * stays a second row rather than replacing the old one.
 *
 * Reads are ordered by [ReviewEventEntity] `occurredAt` then `id`, so two events
 * of one lexeme stay in the order they happened even when their timestamps
 * collide.
 */
@Dao
interface ReviewEventDao {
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
