package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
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

    @Insert
    suspend fun insert(clip: PracticeClipEntity): Long

    /**
     * Ticket 10: rename changes only `name`. The identity, song/line keys,
     * times, source and estimate flag are deliberately left untouched.
     */
    @Query("UPDATE `practice_clips` SET `name` = :name WHERE `id` = :clipId")
    suspend fun renameById(clipId: Long, name: String)

    @Query("DELETE FROM `practice_clips` WHERE `id` = :clipId")
    suspend fun deleteById(clipId: Long)
}
