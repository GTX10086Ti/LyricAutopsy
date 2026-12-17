package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Result of the Ticket 19 guarded switch transaction. Only [SWITCHED] writes
 * anything; [UNCHANGED] is a valid re-selection of the already active version;
 * every other value leaves state, language projection and players untouched.
 */
enum class LyricVersionActivationResult {
    SWITCHED,
    UNCHANGED,
    STALE_SELECTION,
    TARGET_NOT_OWNED,
    MISSING_STATE,
}

/**
 * One row per Song: the active lyric version and the Song-wide translation
 * visibility preference. No delete method is exposed: a committed Song always
 * keeps exactly one owned state row.
 */
@Dao
interface TrackLyricStateDao {
    @Query("SELECT * FROM track_lyric_state WHERE trackId = :trackId LIMIT 1")
    suspend fun stateFor(trackId: Long): TrackLyricStateEntity?

    @Query("SELECT * FROM track_lyric_state WHERE trackId = :trackId LIMIT 1")
    fun observeState(trackId: Long): Flow<TrackLyricStateEntity?>

    @Query("SELECT activeVersionUuid FROM track_lyric_state WHERE trackId = :trackId LIMIT 1")
    suspend fun activeVersionUuid(trackId: Long): String?

    suspend fun requireActiveVersionUuid(trackId: Long): String =
        activeVersionUuid(trackId)
            ?: error("Song $trackId has no track_lyric_state row")

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(state: TrackLyricStateEntity)

    /**
     * Guarded activation: only succeeds when the current active version matches
     * [expectedActiveVersionUuid] and [nextVersionUuid] is owned by [trackId].
     * Returns the affected row count (0 for a stale or foreign selection).
     */
    @Query(
        "UPDATE track_lyric_state SET activeVersionUuid = :nextVersionUuid " +
            "WHERE trackId = :trackId AND activeVersionUuid = :expectedActiveVersionUuid " +
            "AND EXISTS (SELECT 1 FROM lyric_versions " +
            "WHERE trackId = :trackId AND versionUuid = :nextVersionUuid)",
    )
    suspend fun activateGuarded(
        trackId: Long,
        expectedActiveVersionUuid: String,
        nextVersionUuid: String,
    ): Int

    @Query(
        "SELECT * FROM lyric_versions WHERE trackId = :trackId AND versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun versionFor(trackId: Long, versionUuid: String): LyricVersionEntity?

    @Query(
        "UPDATE tracks SET primaryLanguage = :primaryLanguage, isMixedLanguage = :isMixedLanguage " +
            "WHERE id = :trackId",
    )
    suspend fun updateLanguageProjection(
        trackId: Long,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
    ): Int

    /**
     * Activates an owned version and copies its language projection to the Song
     * in one transaction. A stale expected value or foreign version affects 0
     * rows and leaves both the state and the projection untouched.
     */
    @Transaction
    suspend fun activate(
        trackId: Long,
        expectedActiveVersionUuid: String,
        nextVersionUuid: String,
    ): Int {
        val updated = activateGuarded(trackId, expectedActiveVersionUuid, nextVersionUuid)
        if (updated != 1) return updated
        val target = versionFor(trackId, nextVersionUuid)
            ?: error("Target lyric version $nextVersionUuid is missing for Song $trackId")
        val projected = updateLanguageProjection(
            trackId = trackId,
            primaryLanguage = target.primaryLanguage,
            isMixedLanguage = target.isMixedLanguage,
        )
        check(projected == 1) { "Song $trackId is missing while activating version $nextVersionUuid" }
        return updated
    }

    /**
     * Ticket 19 · Database §5 Activation. The learner explicitly selected
     * [nextVersionUuid] for [trackId] while the list showed [expectedActiveVersionUuid]
     * as current.
     *
     * Runs in one Room transaction:
     * 1. read the owned state row and refuse a stale expected selection or a
     *    missing state before touching anything;
     * 2. require [nextVersionUuid] to be owned by this Song (foreign/missing
     *    targets are rejected without writing);
     * 3. return [LyricVersionActivationResult.UNCHANGED] when the selection is
     *    already active (re-selecting the current version writes nothing);
     * 4. run the guarded UPDATE and require exactly one affected row;
     * 5. copy both language projection fields from that version to `tracks`
     *    and require exactly one row; a failure throws so Room rolls the whole
     *    transaction back. `showTranslations` is never touched.
     */
    @Transaction
    suspend fun activateFromSelection(
        trackId: Long,
        expectedActiveVersionUuid: String,
        nextVersionUuid: String,
    ): LyricVersionActivationResult {
        val current = stateFor(trackId)?.activeVersionUuid
            ?: return LyricVersionActivationResult.MISSING_STATE
        if (current != expectedActiveVersionUuid) {
            return LyricVersionActivationResult.STALE_SELECTION
        }
        val target = versionFor(trackId, nextVersionUuid)
            ?: return LyricVersionActivationResult.TARGET_NOT_OWNED
        if (current == nextVersionUuid) {
            return LyricVersionActivationResult.UNCHANGED
        }
        val updated = activateGuarded(trackId, expectedActiveVersionUuid, nextVersionUuid)
        if (updated != 1) return LyricVersionActivationResult.STALE_SELECTION
        val projected = updateLanguageProjection(
            trackId = trackId,
            primaryLanguage = target.primaryLanguage,
            isMixedLanguage = target.isMixedLanguage,
        )
        check(projected == 1) {
            "Song $trackId is missing while activating version $nextVersionUuid"
        }
        return LyricVersionActivationResult.SWITCHED
    }

    /** Updates only translation visibility on the one owned state row. */
    @Query("UPDATE track_lyric_state SET showTranslations = :show WHERE trackId = :trackId")
    suspend fun setShowTranslations(trackId: Long, show: Boolean): Int

    /** Restore a package selection only when the previewed local choice is still current. */
    @Transaction
    suspend fun restoreSelection(
        trackId: Long,
        expectedActiveVersionUuid: String,
        nextVersionUuid: String,
        showTranslations: Boolean,
    ): LyricVersionActivationResult {
        val activation = activateFromSelection(trackId, expectedActiveVersionUuid, nextVersionUuid)
        if (activation != LyricVersionActivationResult.SWITCHED &&
            activation != LyricVersionActivationResult.UNCHANGED
        ) return activation
        if (activation == LyricVersionActivationResult.UNCHANGED) {
            val target = versionFor(trackId, nextVersionUuid)
                ?: return LyricVersionActivationResult.TARGET_NOT_OWNED
            check(updateLanguageProjection(trackId, target.primaryLanguage, target.isMixedLanguage) == 1) {
                "Song $trackId is missing while restoring its language projection"
            }
        }
        check(setShowTranslations(trackId, showTranslations) == 1) {
            "Song $trackId is missing while restoring translation visibility"
        }
        return activation
    }
}
