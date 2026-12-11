package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query

/**
 * One stored media source, addressed by its track's **stable UUID**.
 *
 * [locator] is exported verbatim because it is the only way to relink the file
 * on the device that produced the backup; it is never presented as portable.
 * [createdAt] is projected only so the read can be ordered by the original
 * insertion sequence — it is not written into the audio section (an entry's
 * identity there is the track UUID plus the archive entry name). The local
 * `mediaSourceId` is not projected: it is a join key inside one installation.
 */
data class MigrationAudioCandidateRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "sourceKind") val sourceKind: String,
    @ColumnInfo(name = "locator") val locator: String,
    @ColumnInfo(name = "healthState") val healthState: String,
    @ColumnInfo(name = "permissionState") val permissionState: String,
    @ColumnInfo(name = "permissionDetail") val permissionDetail: String?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

/**
 * T16.7's dedicated read-only seam over `media_sources`.
 *
 * A **new DAO** rather than a change to [TrackDao], following the T16.2–T16.6
 * pattern: the library DAO's media reads are per-track and shaped for the detail
 * screen, and a later screen change there must not be able to reshape a backup.
 * The single statement is a `SELECT`, so exporting physically cannot rewrite a
 * locator or mark a source healthy.
 *
 * The join is an inner join on purpose. The foreign key cascades, so a source
 * without its track cannot normally exist; if one did, it would be a row no
 * track can own and therefore no package section could attach it to.
 */
@Dao
interface MigrationAudioExportDao {
    /**
     * Every media source of every track, in a stable order.
     *
     * Ordered by stable track UUID first so the section is reproducible, then by
     * the original insertion time and row id so multiple sources of one track
     * keep the order the learner imported them in.
     */
    @Query(
        "SELECT t.externalUuid AS trackExternalUuid, ms.sourceKind AS sourceKind, " +
            "ms.locator AS locator, ms.healthState AS healthState, " +
            "ms.permissionState AS permissionState, " +
            "ms.permissionDetail AS permissionDetail, ms.createdAt AS createdAt " +
            "FROM media_sources ms JOIN tracks t ON t.id = ms.trackId " +
            "ORDER BY t.externalUuid ASC, ms.createdAt ASC, ms.id ASC",
    )
    suspend fun candidates(): List<MigrationAudioCandidateRow>
}
