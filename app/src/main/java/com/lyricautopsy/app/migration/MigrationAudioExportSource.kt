package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationAudioExportDao
import javax.inject.Inject

/**
 * One media source that *could* be packed, already resolved to its track's
 * stable UUID.
 *
 * The stored `locator` is carried as-is: packing needs to open exactly the file
 * the library points at, and the relinking information written into the package
 * is derived from it by [MigrationTrackExport.exportedLocator] rather than
 * stored twice.
 */
data class ExportedAudioCandidate(
    val trackExternalUuid: String,
    val sourceKind: String,
    val locator: String,
    val healthState: String,
    val permissionState: String,
)

/**
 * Read-only seam for the audio part of a migration export.
 *
 * Keeping the query behind an interface means the packager can be unit tested
 * without Room, and no implementation can ever write to the library.
 */
interface MigrationAudioExportSource {
    suspend fun candidates(): List<ExportedAudioCandidate>
}

/**
 * Maps the read-only DAO projection into exported candidates.
 *
 * The DAO already orders the rows; they are sorted again here on the identity
 * fields the section actually carries, so the packager never depends on a SQL
 * `ORDER BY` staying untouched. No orphan guard is needed: `media_sources` has a
 * cascading foreign key to `tracks` and the DAO inner-joins it, so a row without
 * a track cannot be read and cannot be silently dropped by this mapping.
 */
class RoomMigrationAudioExportSource @Inject constructor(
    private val dao: MigrationAudioExportDao,
) : MigrationAudioExportSource {
    override suspend fun candidates(): List<ExportedAudioCandidate> =
        dao.candidates()
            .map { row ->
                ExportedAudioCandidate(
                    trackExternalUuid = row.trackExternalUuid,
                    sourceKind = row.sourceKind,
                    locator = row.locator,
                    healthState = row.healthState,
                    permissionState = row.permissionState,
                )
            }
            .sortedWith(
                compareBy(
                    { it.trackExternalUuid },
                    { it.locator },
                    { it.sourceKind },
                ),
            )
}
