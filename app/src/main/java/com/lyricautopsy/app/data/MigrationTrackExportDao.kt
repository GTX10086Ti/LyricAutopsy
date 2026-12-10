package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * Raw, read-only snapshot behind T16.2's export. Local row ids stay in this
 * snapshot only so tracks can be joined to their media sources and lyric lines;
 * the export mapper replaces them with the stable external UUID.
 */
data class MigrationTrackRawSnapshot(
    val tracks: List<TrackEntity>,
    val mediaSources: List<MediaSourceEntity>,
    val lyricLines: List<LyricLineEntity>,
)

/**
 * T16.2's dedicated read-only whole-library seam, following T18's pattern: a
 * **new DAO** rather than a change to any existing entity/query signature. All
 * three reads share one Room transaction so the exported rows describe one
 * consistent point in time, and nothing here writes to any table.
 */
@Dao
interface MigrationTrackExportDao {
    @Query("SELECT * FROM tracks ORDER BY createdAt ASC, id ASC")
    suspend fun tracks(): List<TrackEntity>

    @Query("SELECT * FROM media_sources ORDER BY trackId ASC, id ASC")
    suspend fun mediaSources(): List<MediaSourceEntity>

    @Query("SELECT * FROM lyric_lines ORDER BY trackId ASC, lineOrder ASC, id ASC")
    suspend fun lyricLines(): List<LyricLineEntity>

    @Transaction
    suspend fun snapshot(): MigrationTrackRawSnapshot = MigrationTrackRawSnapshot(
        tracks = tracks(),
        mediaSources = mediaSources(),
        lyricLines = lyricLines(),
    )
}
