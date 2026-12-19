package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Storage seam for saved listening-practice passages.
 *
 * Every query is scoped to one song: the 练习片段 list never shows another
 * song's clips, even in a mixed review answer. Writes touch only
 * `practice_clips`; lyrics, occurrences, reviews and media sources are never
 * modified here.
 */
@Dao
interface PracticeClipDao {
    /** Newest first; `id` breaks same-millisecond ties deterministically. */
    @Query(
        "SELECT * FROM `practice_clips` WHERE `trackId` = :trackId " +
            "ORDER BY `createdAt` DESC, `id` DESC",
    )
    fun observeTrackClips(trackId: Long): Flow<List<PracticeClipEntity>>

    @Query(
        "SELECT COUNT(*) FROM `practice_clips` " +
            "WHERE `trackId` = :trackId AND `lyricLineId` = :lyricLineId",
    )
    suspend fun countForLine(trackId: Long, lyricLineId: Long): Int

    /** Ticket 19: read-only clip snapshot for affected-link previews. */
    @Query(
        "SELECT * FROM `practice_clips` WHERE `trackId` = :trackId " +
            "ORDER BY `createdAt` DESC, `id` DESC",
    )
    suspend fun clipsForTrack(trackId: Long): List<PracticeClipEntity>

    @Insert
    suspend fun insert(clip: PracticeClipEntity): Long

    /**
     * Ticket 16: one confirmed annotation import writes every included row in
     * a single transaction. Room wraps this default method in a transaction,
     * so any failure rolls the whole batch back and the clip list is untouched.
     * No schema change: this only calls the existing single-row insert.
     */
    @Transaction
    suspend fun insertAll(clips: List<PracticeClipEntity>) {
        clips.forEach { insert(it) }
    }

    /**
     * Ticket 10: rename changes only `name`. The identity, song/line keys,
     * times, source and estimate flag are deliberately left untouched.
     */
    @Query("UPDATE `practice_clips` SET `name` = :name WHERE `id` = :clipId")
    suspend fun renameById(clipId: Long, name: String)

    @Query("DELETE FROM `practice_clips` WHERE `id` = :clipId")
    suspend fun deleteById(clipId: Long)

    /**
     * Ticket 20: detaches only the obsolete live Occurrence pointer from clips
     * that referenced it. Saved text, offsets, line link, absolute times,
     * recording and name stay untouched.
     */
    @Query("UPDATE `practice_clips` SET `occurrenceId` = NULL WHERE `occurrenceId` = :occurrenceId")
    suspend fun detachOccurrence(occurrenceId: Long): Int
}
