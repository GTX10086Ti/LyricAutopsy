package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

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
    @ColumnInfo(name = "sourceFingerprint")
    val sourceFingerprint: String,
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
interface TrackLibraryDataSource {
    suspend fun findByExternalUuid(externalUuid: String): TrackEntity?
    suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity?
    suspend fun persistIfAbsent(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
    ): TrackPersistOutcome
    suspend fun insertTrackWithMediaSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
    ): Long

    fun observeLibrary(): Flow<List<LibraryTrack>>
}

@Dao
interface TrackDao : TrackLibraryDataSource {
    @Query("SELECT * FROM tracks WHERE externalUuid = :externalUuid LIMIT 1")
    override suspend fun findByExternalUuid(externalUuid: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE sourceFingerprint = :sourceFingerprint LIMIT 1")
    override suspend fun findBySourceFingerprint(sourceFingerprint: String): TrackEntity?

    @Query(
        "SELECT id, externalUuid, title, artist, durationMs, primaryLanguage, sourceFingerprint " +
            "FROM tracks ORDER BY createdAt DESC, id DESC",
    )
    override fun observeLibrary(): Flow<List<LibraryTrack>>

    /**
     * Single transactional entry point for an import: dedupe lookups and the
     * Track + MediaSource write all happen in one Room transaction, so two
     * concurrent imports of the same content cannot both create a Track.
     */
    @Transaction
    override suspend fun persistIfAbsent(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
    ): TrackPersistOutcome {
        findByExternalUuid(track.externalUuid)?.let { existing ->
            return existing.asDuplicate(TrackPersistDuplicateReason.EXTERNAL_UUID)
        }
        findBySourceFingerprint(track.sourceFingerprint)?.let { existing ->
            return existing.asDuplicate(TrackPersistDuplicateReason.SOURCE_FINGERPRINT)
        }

        val trackId = try {
            insertTrackWithMediaSource(track, mediaSource)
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
        return TrackPersistOutcome.Saved(trackId = trackId, externalUuid = track.externalUuid)
    }

    /**
     * Import write seam. Lyric lines and timing layers can join this transaction
     * in T02.5 without changing the repository contract.
     */
    @Transaction
    override suspend fun insertTrackWithMediaSource(
        track: TrackEntity,
        mediaSource: MediaSourceEntity,
    ): Long {
        val trackId = insertTrack(track)
        insertMediaSource(mediaSource.copy(trackId = trackId))
        return trackId
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTrack(track: TrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMediaSource(mediaSource: MediaSourceEntity)

    @Query("SELECT * FROM media_sources WHERE trackId = :trackId ORDER BY id")
    suspend fun mediaSourcesForTrack(trackId: Long): List<MediaSourceEntity>
}

private fun TrackEntity.asDuplicate(reason: TrackPersistDuplicateReason) =
    TrackPersistOutcome.Duplicate(
        trackId = trackId,
        externalUuid = externalUuid,
        reason = reason,
    )
