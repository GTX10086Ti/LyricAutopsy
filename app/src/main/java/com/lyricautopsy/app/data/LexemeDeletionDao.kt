package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query

/**
 * Ticket 09 read/write projection for safely deleting a learner-created lexeme.
 *
 * All occurrence scans intentionally omit the active-version filter so the
 * learner sees every affected position across every song and every active or
 * inactive lyric version before confirming deletion. No query here writes until
 * the repository has revalidated the preview inside its transaction.
 */
data class LexemeDeletionOccurrenceRow(
    @ColumnInfo(name = "occurrenceId") val occurrenceId: Long,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "trackTitle") val trackTitle: String?,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "versionDisplayName") val versionDisplayName: String?,
    @ColumnInfo(name = "versionIsActive") val versionIsActive: Boolean,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "lineText") val lineText: String,
    @ColumnInfo(name = "translationText") val translationText: String?,
    @ColumnInfo(name = "lineStartMs") val lineStartMs: Long,
    @ColumnInfo(name = "lineEndMs") val lineEndMs: Long,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int,
    @ColumnInfo(name = "utf16End") val utf16End: Int,
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "manuallyAssigned") val manuallyAssigned: Boolean,
    @ColumnInfo(name = "legacySpanSlot") val legacySpanSlot: Long,
    @ColumnInfo(name = "contextualMeaning") val contextualMeaning: String?,
    @ColumnInfo(name = "provenance") val provenance: String?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

data class LexemeDeletionClipRow(
    @ColumnInfo(name = "clipId") val clipId: Long,
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "occurrenceId") val occurrenceId: Long?,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "contextText") val contextText: String,
    @ColumnInfo(name = "selectedText") val selectedText: String?,
    @ColumnInfo(name = "startMs") val startMs: Long,
    @ColumnInfo(name = "endMs") val endMs: Long,
    @ColumnInfo(name = "source") val source: String,
)

data class LexemeDeletionAudioLinkRow(
    @ColumnInfo(name = "recordingUuid") val recordingUuid: String,
    @ColumnInfo(name = "kind") val kind: String,
    @ColumnInfo(name = "customLabel") val customLabel: String?,
    @ColumnInfo(name = "preferred") val preferred: Int?,
    @ColumnInfo(name = "recordingLabel") val recordingLabel: String,
    @ColumnInfo(name = "durationMs") val durationMs: Long,
    @ColumnInfo(name = "packUuid") val packUuid: String?,
    @ColumnInfo(name = "packDisplayName") val packDisplayName: String?,
    @ColumnInfo(name = "relativePath") val relativePath: String?,
    @ColumnInfo(name = "otherLinkCount") val otherLinkCount: Int,
)

data class LexemeDeletionPersonalRecordingRow(
    @ColumnInfo(name = "recordingUuid") val recordingUuid: String,
    @ColumnInfo(name = "relativePath") val relativePath: String?,
    @ColumnInfo(name = "label") val label: String,
)

@Dao
interface LexemeDeletionDao {
    @Query(
        """
        SELECT
            o.id AS occurrenceId,
            o.lexemeId AS lexemeId,
            o.lyricLineId AS lyricLineId,
            ll.trackId AS trackId,
            t.title AS trackTitle,
            ll.versionUuid AS versionUuid,
            lv.displayName AS versionDisplayName,
            CASE WHEN s.activeVersionUuid = ll.versionUuid THEN 1 ELSE 0 END AS versionIsActive,
            ll.lineKey AS lineKey,
            ll.lineOrder AS lineOrder,
            ll.normalizedText AS lineText,
            ll.translationText AS translationText,
            ll.startTimeMs AS lineStartMs,
            ll.endTimeMs AS lineEndMs,
            o.utf16Start AS utf16Start,
            o.utf16End AS utf16End,
            o.surface AS surface,
            o.language AS language,
            o.manuallyAssigned AS manuallyAssigned,
            o.legacySpanSlot AS legacySpanSlot,
            o.contextualMeaning AS contextualMeaning,
            o.provenance AS provenance,
            o.createdAt AS createdAt
        FROM occurrences o
        INNER JOIN lyric_lines ll ON ll.id = o.lyricLineId
        INNER JOIN tracks t ON t.id = ll.trackId
        LEFT JOIN lyric_versions lv ON lv.versionUuid = ll.versionUuid
        LEFT JOIN track_lyric_state s ON s.trackId = ll.trackId
        WHERE o.lexemeId = :lexemeId
        ORDER BY ll.trackId ASC, ll.lineOrder ASC, o.utf16Start ASC, o.id ASC
        """,
    )
    suspend fun occurrenceImpactRows(lexemeId: Long): List<LexemeDeletionOccurrenceRow>

    @Query(
        """
        SELECT
            pc.id AS clipId,
            pc.externalUuid AS externalUuid,
            pc.name AS name,
            pc.occurrenceId AS occurrenceId,
            pc.trackId AS trackId,
            pc.lineKey AS lineKey,
            pc.contextText AS contextText,
            pc.selectedText AS selectedText,
            pc.startMs AS startMs,
            pc.endMs AS endMs,
            pc.source AS source
        FROM practice_clips pc
        INNER JOIN occurrences o ON o.id = pc.occurrenceId
        WHERE o.lexemeId = :lexemeId
        ORDER BY pc.id ASC
        """,
    )
    suspend fun clipsForLexeme(lexemeId: Long): List<LexemeDeletionClipRow>

    @Query(
        "SELECT t.name FROM tags t " +
            "INNER JOIN lexeme_tags lt ON lt.tagId = t.tagId " +
            "WHERE lt.lexemeId = :lexemeId ORDER BY t.name ASC",
    )
    suspend fun tagNames(lexemeId: Long): List<String>

    @Query("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = :lexemeId LIMIT 1")
    suspend fun studyPreference(lexemeId: Long): String?

    @Query("SELECT * FROM pronunciation_targets WHERE lexemeId = :lexemeId LIMIT 1")
    suspend fun pronunciationTarget(lexemeId: Long): PronunciationTargetEntity?

    @Query(
        """
        SELECT
            l.recordingUuid AS recordingUuid,
            l.kind AS kind,
            l.customLabel AS customLabel,
            l.preferred AS preferred,
            r.label AS recordingLabel,
            r.durationMs AS durationMs,
            r.packUuid AS packUuid,
            p.displayName AS packDisplayName,
            r.relativePath AS relativePath,
            (
                SELECT COUNT(*) FROM pronunciation_links AS otherLink
                WHERE otherLink.recordingUuid = l.recordingUuid
                  AND otherLink.targetId <> l.targetId
            ) AS otherLinkCount
        FROM pronunciation_targets t
        INNER JOIN pronunciation_links l ON l.targetId = t.id
        INNER JOIN pronunciation_recordings r ON r.recordingUuid = l.recordingUuid
        LEFT JOIN pronunciation_packs p ON p.packUuid = r.packUuid
        WHERE t.lexemeId = :lexemeId
        ORDER BY l.sortOrder ASC, l.recordingUuid ASC
        """,
    )
    suspend fun audioLinksForLexeme(lexemeId: Long): List<LexemeDeletionAudioLinkRow>

    @Query("SELECT COUNT(*) FROM pending_pronunciations WHERE lexemeId = :lexemeId")
    suspend fun pendingPronunciationCount(lexemeId: Long): Int

    @Query(
        """
        SELECT DISTINCT
            r.recordingUuid AS recordingUuid,
            r.relativePath AS relativePath,
            r.label AS label
        FROM pronunciation_recordings r
        INNER JOIN pronunciation_links l ON l.recordingUuid = r.recordingUuid
        INNER JOIN pronunciation_targets t ON t.id = l.targetId
        WHERE t.lexemeId = :lexemeId
          AND r.packUuid IS NULL
          AND NOT EXISTS (
              SELECT 1 FROM pronunciation_links AS otherLink
              WHERE otherLink.recordingUuid = r.recordingUuid
                AND otherLink.targetId <> t.id
          )
        ORDER BY r.recordingUuid ASC
        """,
    )
    suspend fun reclaimablePersonalRecordings(lexemeId: Long): List<LexemeDeletionPersonalRecordingRow>

    @Query("SELECT COUNT(*) FROM occurrences WHERE lexemeId = :lexemeId")
    suspend fun countOccurrencesForLexeme(lexemeId: Long): Int

    @Query(
        """
        UPDATE occurrences
        SET lexemeId = :toId,
            manuallyAssigned = 1,
            contextualMeaning = CASE WHEN provenance = 'DICTIONARY' THEN NULL ELSE contextualMeaning END,
            provenance = CASE WHEN provenance = 'DICTIONARY' THEN NULL ELSE provenance END
        WHERE id = :occurrenceId
          AND lexemeId = :fromId
          AND lyricLineId = :lineId
          AND utf16Start = :start
          AND utf16End = :end
          AND surface = :surface
          AND manuallyAssigned = :expectedManual
          AND legacySpanSlot = :expectedLegacySlot
        """,
    )
    suspend fun reassignOccurrenceGuarded(
        occurrenceId: Long,
        fromId: Long,
        lineId: Long,
        start: Int,
        end: Int,
        surface: String,
        expectedManual: Boolean,
        expectedLegacySlot: Long,
        toId: Long,
    ): Int

    @Query(
        """
        DELETE FROM occurrences
        WHERE id = :occurrenceId
          AND lexemeId = :fromId
          AND lyricLineId = :lineId
          AND utf16Start = :start
          AND utf16End = :end
          AND surface = :surface
          AND manuallyAssigned = :expectedManual
          AND legacySpanSlot = :expectedLegacySlot
        """,
    )
    suspend fun deleteOccurrenceGuarded(
        occurrenceId: Long,
        fromId: Long,
        lineId: Long,
        start: Int,
        end: Int,
        surface: String,
        expectedManual: Boolean,
        expectedLegacySlot: Long,
    ): Int

    @Query(
        """
        DELETE FROM pronunciation_recordings
        WHERE recordingUuid = :recordingUuid
          AND packUuid IS NULL
          AND NOT EXISTS (
              SELECT 1 FROM pronunciation_links
              WHERE recordingUuid = :recordingUuid
          )
        """,
    )
    suspend fun deleteUnreferencedPersonalRecording(recordingUuid: String): Int

    @Query("UPDATE lexemes SET recognitionDefault = NULL WHERE id = :lexemeId AND recognitionDefault = 1")
    suspend fun clearRecognitionDefault(lexemeId: Long): Int

    @Query("UPDATE lexemes SET recognitionDefault = 1 WHERE id = :lexemeId AND recognitionDefault IS NULL")
    suspend fun setRecognitionDefault(lexemeId: Long): Int

    @Query("DELETE FROM lexemes WHERE id = :lexemeId AND learnerCreated = 1")
    suspend fun deleteLearnerCreatedLexeme(lexemeId: Long): Int
}
