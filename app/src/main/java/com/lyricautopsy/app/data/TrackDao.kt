package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Flat library projection; screens must not build recursive object graphs. */
data class LibraryTrack(
    @ColumnInfo(name = "id")
    val trackId: Long,
    @ColumnInfo(name = "externalUuid")
    val externalUuid: String,
    val title: String?,
    val artist: String?,
    val durationMs: Long?,
    @ColumnInfo(name = "primaryLanguage")
    val primaryLanguage: String?,
    @ColumnInfo(name = "isMixedLanguage")
    val isMixedLanguage: Boolean = false,
    @ColumnInfo(name = "sourceFingerprint")
    val sourceFingerprint: String,
    @ColumnInfo(name = "healthState")
    val mediaHealthState: String? = null,
    /** Transient URI for resolving a legacy file name; never persisted on tracks. */
    @ColumnInfo(name = "audioLocator")
    val audioLocator: String? = null,
)

enum class TrackPersistDuplicateReason {
    EXTERNAL_UUID,
    SOURCE_FINGERPRINT,
}

/** Result of the single transactional import entry point. */
sealed interface TrackPersistOutcome {
    data class Saved(
        val trackId: Long,
        val externalUuid: String,
    ) : TrackPersistOutcome

    data class Duplicate(
        val trackId: Long,
        val externalUuid: String,
        val reason: TrackPersistDuplicateReason,
    ) : TrackPersistOutcome
}

/** Plain seam so the persistence use-case can be unit tested without Android. */
interface TrackLibraryDataSource : TrackMediaSourceDataSource {
    suspend fun findByExternalUuid(externalUuid: String): TrackEntity?
    suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity?
    suspend fun persistIfAbsent(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity> = emptyList(),
    ): TrackPersistOutcome
    suspend fun insertTrackWithMediaSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity> = emptyList(),
    ): Long

    fun observeLibrary(): Flow<List<LibraryTrack>>
    suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity>
    suspend fun updateMediaSource(mediaSource: MediaSourceEntity)
    override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?>
}

/** Read seam for track detail; projections are flat and ordered by lineOrder. */
interface LyricLineDataSource {
    fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>>
    fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>>
}

@Dao
interface TrackDao : TrackLibraryDataSource, LyricLineDataSource {
    @Query("SELECT * FROM tracks WHERE externalUuid = :externalUuid LIMIT 1")
    override suspend fun findByExternalUuid(externalUuid: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE sourceFingerprint = :sourceFingerprint LIMIT 1")
    override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity?

    @Query(
        "SELECT tracks.id, tracks.externalUuid, tracks.title, tracks.artist, tracks.durationMs, " +
            "tracks.primaryLanguage, tracks.isMixedLanguage, tracks.sourceFingerprint, " +
            "(SELECT media_sources.healthState FROM media_sources " +
            "WHERE media_sources.trackId = tracks.id " +
            "ORDER BY media_sources.id ASC LIMIT 1) AS healthState " +
            ",(SELECT media_sources.locator FROM media_sources " +
            "WHERE media_sources.trackId = tracks.id " +
            "ORDER BY media_sources.id ASC LIMIT 1) AS audioLocator " +
            "FROM tracks ORDER BY tracks.createdAt DESC, tracks.id DESC",
    )
    override fun observeLibrary(): Flow<List<LibraryTrack>>

    /** Backwards-compatible seam for callers that do not import lyrics. */
    suspend fun persistIfAbsent(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
    ): TrackPersistOutcome = persistIfAbsent(track, mediaSource, emptyList())

    /**
     * Single transactional entry point for an import: dedupe lookups and the
     * Track + MediaSource + LyricLine write all happen in one Room transaction,
     * so two concurrent imports of the same content cannot both create a Track.
     * Any exception from any write escapes the transaction, so Room rolls back
     * all three tables and a later retry starts from a clean state.
     */
    @Transaction
    override suspend fun persistIfAbsent(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
    ): TrackPersistOutcome {
        findByExternalUuid(track.externalUuid)?.let { existing ->
            return existing.asDuplicate(TrackPersistDuplicateReason.EXTERNAL_UUID)
        }
        findBySourceFingerprint(track.sourceFingerprint)?.let { existing ->
            return existing.asDuplicate(TrackPersistDuplicateReason.SOURCE_FINGERPRINT)
        }

        // Only a Track INSERT can be a duplicate. Catching later writes here
        // could return Duplicate and commit a partial Track + MediaSource row.
        val trackId = try {
            insertTrack(track)
        } catch (constraint: SQLiteConstraintException) {
            // The unique indexes are authoritative if another writer committed
            // after the lookups above; resolve the winner instead of failing.
            findByExternalUuid(track.externalUuid)?.let { existing ->
                return existing.asDuplicate(TrackPersistDuplicateReason.EXTERNAL_UUID)
            }
            findBySourceFingerprint(track.sourceFingerprint)?.let { existing ->
                return existing.asDuplicate(TrackPersistDuplicateReason.SOURCE_FINGERPRINT)
            }
            throw constraint
        }
        insertMediaSource(mediaSource.copy(trackId = trackId))
        if (lyricLines.isNotEmpty()) {
            insertLyricLines(lyricLines.map { it.copy(trackId = trackId) })
        }
        return TrackPersistOutcome.Saved(trackId = trackId, externalUuid = track.externalUuid)
    }

    /** Backwards-compatible seam for callers that do not import lyrics. */
    suspend fun insertTrackWithMediaSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
    ): Long = insertTrackWithMediaSource(track, mediaSource, emptyList())

    /** Import write seam: every row belongs to the same Room transaction. */
    @Transaction
    override suspend fun insertTrackWithMediaSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
        lyricLines: List<LyricLineEntity>,
    ): Long {
        val trackId = insertTrack(track)
        insertMediaSource(mediaSource.copy(trackId = trackId))
        if (lyricLines.isNotEmpty()) {
            insertLyricLines(lyricLines.map { it.copy(trackId = trackId) })
        }
        return trackId
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTrack(track: TrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMediaSource(mediaSource: MediaSourceEntity)

    /**
     * Raw insert, reachable only from [insertLyricLines] inside this DAO.
     *
     * Calling it directly skips the [LineKey] backfill, so an empty `lineKey`
     * reaches the unique index on `(trackId, lineKey)` and the insert fails on
     * a constraint violation.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLyricLinesRaw(lyricLines: List<LyricLineEntity>)

    /**
     * Single write seam: fills any missing key before insert, so the unique index
     * on `(trackId, lineKey)` does not see `""`.
     *
     * A key the import mapper already derived is kept as-is, so the stable
     * identity of a line is decided by its content, not by how many rows happen
     * to be in this batch.
     *
     * Every call must carry the complete lyric line set of its track. The
     * duplicate ordinals are derived per batch and restart at 1, so appending a
     * second batch to a track re-derives keys the first batch already stored and
     * the unique index rejects the write; the transaction rolls back, so no
     * partial rows are left behind.
     */
    @Transaction
    suspend fun insertLyricLines(lyricLines: List<LyricLineEntity>) {
        insertLyricLinesRaw(LineKey.assign(lyricLines))
    }

    @Query("SELECT * FROM media_sources WHERE trackId = :trackId ORDER BY id")
    override suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity>

    @Query("SELECT * FROM media_sources WHERE trackId = :trackId ORDER BY id ASC LIMIT 1")
    override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?>

    @Update(onConflict = OnConflictStrategy.ABORT)
    override suspend fun updateMediaSource(mediaSource: MediaSourceEntity)

    @Query("SELECT * FROM lyric_lines WHERE trackId = :trackId ORDER BY lineOrder ASC, id ASC")
    override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>>

    override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
        observeLyricLines(trackId).map { lines ->
            lines.mapIndexed { index, line ->
                LyricLineContext(
                    current = line,
                    previous = lines.getOrNull(index - 1),
                    next = lines.getOrNull(index + 1),
                )
            }
        }
}

private fun TrackEntity.asDuplicate(reason: TrackPersistDuplicateReason) =
    TrackPersistOutcome.Duplicate(
        trackId = trackId,
        externalUuid = externalUuid,
        reason = reason,
    )
