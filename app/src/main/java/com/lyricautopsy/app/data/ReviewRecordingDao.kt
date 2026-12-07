package com.lyricautopsy.app.data

import androidx.annotation.VisibleForTesting
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

/**
 * The single write gateway for review judgement data (T11.7).
 *
 * A confirmed judgement produces two rows with opposite natures: one **append**
 * into the immutable `review_events` history and one **update** of the lexeme's
 * current `review_states` value. Writing them separately would let a failure
 * between the two leave either a judgement with no scheduling state or a state
 * that no event ever produced. [record] therefore does both inside one Room
 * transaction: a failure anywhere rolls the whole thing back, so the two tables
 * always agree.
 *
 * [review_states] and its reads are re-declared here on purpose. A Room
 * `@Transaction` default method can only call other methods of *its own* DAO
 * interface, and the state read has to happen inside the transaction (the
 * previous `reviewCount` decides the next one). [ReviewStateDao] stays the read
 * seam the rest of the app uses; the two declarations describe the same table.
 */
@Dao
interface ReviewRecordingDao {
    /**
     * Append-only: there is no update/delete of an event anywhere.
     *
     * Only [record] (or a test) may call this. Calling it directly writes an
     * event without its Review State and breaks the "one judgement = one event
     * + one state, in one transaction" invariant; the annotation is the warning,
     * and the tests need the bare call to prove the rollback.
     */
    @VisibleForTesting
    @Insert
    suspend fun insertEvent(event: ReviewEventEntity): Long

    /**
     * Only [record] (or a test) may call this: a state written on its own can
     * describe a judgement that no event ever produced, so it breaks the same
     * one-transaction invariant as [insertEvent].
     */
    @VisibleForTesting
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertState(state: ReviewStateEntity)

    /** The row as it exists right now; `null` for a never-reviewed lexeme. */
    @Query("SELECT * FROM review_states WHERE lexemeId = :lexemeId LIMIT 1")
    suspend fun storedState(lexemeId: Long): ReviewStateEntity?

    /**
     * Records one judgement atomically: read the stored state, append the event,
     * then upsert the state with `reviewCount = previous + 1`. Returns the new
     * event id.
     *
     * [state.reviewCount] is a placeholder: the transaction always derives the
     * count from the stored row, so callers cannot lose an increment by reading
     * the state outside the transaction. `dueAt`/`lastRating` are **not**
     * recomputed here — they come from the scheduler policy via the caller — and
     * `lexemeId` must match [event]'s, because both rows describe that lexeme.
     */
    @Transaction
    suspend fun record(event: ReviewEventEntity, state: ReviewStateEntity): Long {
        require(state.lexemeId == event.lexemeId) {
            "A Review State must describe the same lexeme as its Review Event."
        }
        val previous = storedState(event.lexemeId)
        val eventId = insertEvent(event)
        upsertState(state.copy(reviewCount = (previous?.reviewCount ?: 0) + 1))
        return eventId
    }
}
