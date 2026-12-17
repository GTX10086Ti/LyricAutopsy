package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * One saved clip projected with its stable Song identity and its optional live
 * line/occurrence resolved to stable identities.
 *
 * Local `practice_clips.id`, `lyricLineId` and `occurrenceId` are join keys
 * only and are never projected: `liveLineVersionUuid` comes from the live
 * `lyric_lines` row and `liveLexemeUuid`/`liveOccurrenceStart` from the live
 * `occurrences` row. A detached clip has null live columns and keeps its
 * absolute interval and snapshot fields.
 */
data class MigrationPracticeClipExportRow(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "trackUuid") val trackUuid: String,
    @ColumnInfo(name = "sourceVersionUuid") val sourceVersionUuid: String?,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "contextText") val contextText: String,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int?,
    @ColumnInfo(name = "utf16End") val utf16End: Int?,
    @ColumnInfo(name = "selectedText") val selectedText: String?,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "estimated") val estimated: Boolean,
    @ColumnInfo(name = "startMs") val startMs: Long,
    @ColumnInfo(name = "endMs") val endMs: Long,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
    @ColumnInfo(name = "liveLineVersionUuid") val liveLineVersionUuid: String?,
    @ColumnInfo(name = "liveLexemeUuid") val liveLexemeUuid: String?,
    @ColumnInfo(name = "liveOccurrenceStart") val liveOccurrenceStart: Int?,
)

/**
 * Raw read-only snapshot of `practice_clips` resolved to stable identities.
 * [orphanRowCount] counts live pointers whose parent row is missing or whose
 * occurrence does not belong to the clip's live line; such a row could not be
 * restored faithfully, so export refuses instead of dropping it.
 */
data class MigrationPracticeClipRawSnapshot(
    val clips: List<MigrationPracticeClipExportRow>,
    val orphanRowCount: Int,
)

@Dao
interface MigrationPracticeClipExportDao {
    @Query(
        "SELECT c.externalUuid AS externalUuid, t.externalUuid AS trackUuid, " +
            "c.sourceVersionUuid AS sourceVersionUuid, c.lineKey AS lineKey, " +
            "c.lineOrder AS lineOrder, c.contextText AS contextText, " +
            "c.utf16Start AS utf16Start, c.utf16End AS utf16End, " +
            "c.selectedText AS selectedText, c.name AS name, c.source AS source, " +
            "c.estimated AS estimated, c.startMs AS startMs, c.endMs AS endMs, " +
            "c.createdAt AS createdAt, ll.versionUuid AS liveLineVersionUuid, " +
            "l.externalUuid AS liveLexemeUuid, o.utf16Start AS liveOccurrenceStart " +
            "FROM practice_clips c " +
            "JOIN tracks t ON t.id = c.trackId " +
            "LEFT JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
            "LEFT JOIN occurrences o ON o.id = c.occurrenceId " +
            "LEFT JOIN lexemes l ON l.id = o.lexemeId " +
            "ORDER BY t.externalUuid ASC, c.createdAt ASC, c.externalUuid ASC",
    )
    suspend fun clipRows(): List<MigrationPracticeClipExportRow>

    @Query(
        "SELECT " +
            "(SELECT COUNT(*) FROM practice_clips c " +
            "LEFT JOIN tracks t ON t.id = c.trackId WHERE t.id IS NULL) + " +
            "(SELECT COUNT(*) FROM practice_clips c " +
            "LEFT JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
            "WHERE c.lyricLineId IS NOT NULL AND ll.id IS NULL) + " +
            "(SELECT COUNT(*) FROM practice_clips c " +
            "LEFT JOIN occurrences o ON o.id = c.occurrenceId " +
            "WHERE c.occurrenceId IS NOT NULL AND o.id IS NULL) + " +
            "(SELECT COUNT(*) FROM practice_clips c " +
            "JOIN occurrences o ON o.id = c.occurrenceId " +
            "LEFT JOIN lexemes l ON l.id = o.lexemeId WHERE l.id IS NULL) + " +
            "(SELECT COUNT(*) FROM practice_clips c " +
            "WHERE c.lyricLineId IS NULL AND c.occurrenceId IS NOT NULL) + " +
            "(SELECT COUNT(*) FROM practice_clips c " +
            "JOIN occurrences o ON o.id = c.occurrenceId " +
            "WHERE o.lyricLineId <> c.lyricLineId)",
    )
    suspend fun orphanRowCount(): Int

    @Transaction
    suspend fun snapshot(): MigrationPracticeClipRawSnapshot = MigrationPracticeClipRawSnapshot(
        clips = clipRows(),
        orphanRowCount = orphanRowCount(),
    )
}
