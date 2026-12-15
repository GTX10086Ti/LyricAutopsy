package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import java.util.UUID

/**
 * Read and write seam over `lyric_versions`.
 *
 * Every write targets an owned `(trackId, versionUuid)` pair. The guarded
 * [deleteInactive] refuses to delete the active version, and there is no
 * SQLite REPLACE path for owned version rows.
 */
@Dao
interface LyricVersionDao {
    /** Newest first, deterministic tie-break on the stable version UUID. */
    @Query(
        "SELECT * FROM lyric_versions WHERE trackId = :trackId " +
            "ORDER BY createdAt DESC, versionUuid ASC",
    )
    suspend fun versionsForTrack(trackId: Long): List<LyricVersionEntity>

    @Query(
        "SELECT * FROM lyric_versions WHERE trackId = :trackId AND versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun versionFor(trackId: Long, versionUuid: String): LyricVersionEntity?

    @Query("SELECT versionUuid FROM lyric_versions WHERE trackId = :trackId AND contentFingerprint = :fingerprint ORDER BY createdAt DESC, versionUuid ASC")
    suspend fun versionUuidsWithFingerprint(trackId: Long, fingerprint: String): List<String>

    @Query("SELECT COUNT(*) FROM lyric_versions WHERE trackId = :trackId")
    suspend fun countForTrack(trackId: Long): Int

    @Query("SELECT externalUuid FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun trackExternalUuid(trackId: Long): String?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(version: LyricVersionEntity)

    /** Trimmed, nonblank rename of exactly one owned version. */
    @Query(
        "UPDATE lyric_versions SET displayName = :displayName " +
            "WHERE trackId = :trackId AND versionUuid = :versionUuid",
    )
    suspend fun rename(trackId: Long, versionUuid: String, displayName: String): Int

    /**
     * Deletes one inactive version owned by [trackId]. The active version (and
     * the last remaining version) never matches, so 0 rows are deleted.
     */
    @Query(
        "DELETE FROM lyric_versions " +
            "WHERE trackId = :trackId AND versionUuid = :versionUuid " +
            "AND EXISTS (SELECT 1 FROM track_lyric_state " +
            "WHERE trackId = :trackId AND activeVersionUuid <> :versionUuid)",
    )
    suspend fun deleteInactive(trackId: Long, versionUuid: String): Int

    /**
     * Creates a fresh owned version with a new UUID (never equal to the Song's
     * external UUID) and returns it. The Song must already exist; the FK rejects
     * a missing Song and the insert is ABORT so a duplicate key fails loudly.
     */
    @Transaction
    suspend fun createVersion(
        trackId: Long,
        displayName: String,
        fileName: String? = null,
        primaryLanguage: String? = null,
        isMixedLanguage: Boolean = false,
        splitRule: String = LYRIC_SPLIT_RULE_NONE,
        separator: String? = null,
        contentFingerprint: String? = null,
        createdAt: Long = System.currentTimeMillis(),
    ): LyricVersionEntity {
        val trimmedName = displayName.trim()
        require(trimmedName.isNotEmpty()) { "Version display name must not be blank" }
        val songUuid = trackExternalUuid(trackId)
            ?: error("Song $trackId does not exist")
        var versionUuid = UUID.randomUUID().toString()
        while (versionUuid == songUuid) {
            versionUuid = UUID.randomUUID().toString()
        }
        val version = LyricVersionEntity(
            versionUuid = versionUuid,
            trackId = trackId,
            displayName = trimmedName,
            fileName = fileName,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = isMixedLanguage,
            splitRule = splitRule,
            separator = separator,
            contentFingerprint = contentFingerprint,
            createdAt = createdAt,
        )
        insert(version)
        return version
    }
}
