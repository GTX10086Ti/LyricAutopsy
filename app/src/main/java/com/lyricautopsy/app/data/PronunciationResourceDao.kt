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
}
