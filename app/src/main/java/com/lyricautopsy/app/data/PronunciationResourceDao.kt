package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * Ticket 11: local installed-content counts for one language. Reads only the
 * existing dictionary and v16 pronunciation tables; writes nothing.
 */
data class InstalledResourceCounts(
    @ColumnInfo(name = "dictionaryEntries") val dictionaryEntries: Int,
    @ColumnInfo(name = "pronunciationPacks") val pronunciationPacks: Int,
    @ColumnInfo(name = "pronunciationRecordings") val pronunciationRecordings: Int,
)

/** Ticket 12: one installed pack row shown on the 发音库 surface. */
data class InstalledPronunciationPackRow(
    @ColumnInfo(name = "packUuid") val packUuid: String,
    @ColumnInfo(name = "packageId") val packageId: String?,
    @ColumnInfo(name = "version") val version: String?,
    @ColumnInfo(name = "displayName") val displayName: String,
    @ColumnInfo(name = "enabled") val enabled: Boolean,
    @ColumnInfo(name = "priority") val priority: Int,
    @ColumnInfo(name = "recordingCount") val recordingCount: Int,
    @ColumnInfo(name = "totalBytes") val totalBytes: Long,
)

@Dao
interface PronunciationResourceDao {
    @Query(
        """
        SELECT
            (SELECT COUNT(*) FROM vocabulary_entries WHERE language = :language) AS dictionaryEntries,
            (SELECT COUNT(*) FROM pronunciation_packs WHERE language = :language) AS pronunciationPacks,
            (
                (SELECT COUNT(*) FROM pronunciation_recordings AS r
                    INNER JOIN pronunciation_packs AS p ON p.packUuid = r.packUuid
                    WHERE p.language = :language)
                +
                (SELECT COUNT(DISTINCT r.recordingUuid) FROM pronunciation_recordings AS r
                    INNER JOIN pronunciation_links AS l ON l.recordingUuid = r.recordingUuid
                    INNER JOIN pronunciation_targets AS t ON t.id = l.targetId
                    WHERE r.packUuid IS NULL AND t.language = :language)
            ) AS pronunciationRecordings
        """,
    )
    fun observeInstalledCounts(language: String): Flow<InstalledResourceCounts>

    /**
     * Ticket 12: installed packs for one language with logical recording count
     * and byte total derived from distinct installed rows. Absent packs (NULL
     * generation) are not listed.
     */
    @Query(
        """
        SELECT p.packUuid, p.packageId, p.version, p.displayName, p.enabled, p.priority,
               COUNT(r.recordingUuid) AS recordingCount,
               COALESCE(SUM(r.byteSize), 0) AS totalBytes
        FROM pronunciation_packs AS p
        LEFT JOIN pronunciation_recordings AS r ON r.packUuid = p.packUuid
        WHERE p.language = :language AND p.generation IS NOT NULL
        GROUP BY p.packUuid
        ORDER BY p.priority ASC, p.packUuid ASC
        """,
    )
    fun observeInstalledPacks(language: String): Flow<List<InstalledPronunciationPackRow>>
}
