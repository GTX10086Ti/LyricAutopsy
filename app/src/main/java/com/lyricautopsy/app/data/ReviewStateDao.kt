package com.lyricautopsy.app.data

import androidx.annotation.VisibleForTesting
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Read seam (plus the plain upsert) for the one-row-per-lexeme `review_states`
 * table (T11.7).
 *
 * The production write path does **not** call [upsertState] directly: a Review
 * State must be written in the same transaction as its Review Event, so the
 * writer goes through [ReviewRecordingDao.record]. [upsertState] is exposed here
 * for the DAO-level tests and for a future restore/import path that re-creates
 * state rows without a matching judgement.
 */
@Dao
interface ReviewStateDao {
    /**
     * REPLACE, not ABORT: the transaction has already read the previous count, so
     * the same lexeme can only ever occupy this single row.
     *
     * Only [ReviewRecordingDao.record] (or a test) may call this. A test seam
     * exists because the tests seed an already-overdue state directly; a
     * production caller writing a state on its own would break the invariant
     * that a state is only ever written in the same transaction as its event.
     */
    @VisibleForTesting
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertState(state: ReviewStateEntity)

    @Query("SELECT * FROM review_states WHERE lexemeId = :lexemeId LIMIT 1")
    suspend fun stateFor(lexemeId: Long): ReviewStateEntity?

    /** Test/verification seam: whole-table read, ordered by lexeme id. */
    @VisibleForTesting
    @Query("SELECT * FROM review_states ORDER BY lexemeId ASC")
    suspend fun states(): List<ReviewStateEntity>

    /** Test/verification seam; no production path counts the whole state table. */
    @VisibleForTesting
    @Query("SELECT COUNT(*) FROM review_states")
    suspend fun count(): Int
}
