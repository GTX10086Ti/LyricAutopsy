package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query

/**
 * Ticket 08 read/write projection for one lyric occurrence and its peers.
 *
 * [lineText] is `lyric_lines.normalizedText`; [utf16Start]/[utf16End] are the
 * half-open UTF-16 range inside that text. Surface verification uses Kotlin
 * `String.substring`, never SQLite `length`/`substr`, so supplementary
 * characters keep their two-code-unit offsets.
 */
data class OccurrenceReassignmentRow(
    @ColumnInfo(name = "occurrenceId") val occurrenceId: Long,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "lyricLineId") val lyricLineId: Long,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "surface") val surface: String,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int,
    @ColumnInfo(name = "utf16End") val utf16End: Int,
    @ColumnInfo(name = "contextualMeaning") val contextualMeaning: String?,
    @ColumnInfo(name = "provenance") val provenance: String?,
    @ColumnInfo(name = "manuallyAssigned") val manuallyAssigned: Boolean,
    @ColumnInfo(name = "legacySpanSlot") val legacySpanSlot: Long,
    @ColumnInfo(name = "trackId") val trackId: Long,
    @ColumnInfo(name = "trackTitle") val trackTitle: String?,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "lineText") val lineText: String,
    @ColumnInfo(name = "lineTranslation") val lineTranslation: String?,
    @ColumnInfo(name = "lineStartMs") val lineStartMs: Long,
    @ColumnInfo(name = "lineEndMs") val lineEndMs: Long,
    @ColumnInfo(name = "lexemeExternalUuid") val lexemeExternalUuid: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "displayForm") val displayForm: String,
    @ColumnInfo(name = "partOfSpeech") val partOfSpeech: String?,
    @ColumnInfo(name = "reading") val reading: String?,
    @ColumnInfo(name = "ipa") val ipa: String?,
    @ColumnInfo(name = "baseMeaning") val baseMeaning: String?,
    @ColumnInfo(name = "meaningSource") val meaningSource: String?,
    @ColumnInfo(name = "learnerCreated") val learnerCreated: Boolean,
    @ColumnInfo(name = "recallCue") val recallCue: String?,
    @ColumnInfo(name = "recognitionDefault") val recognitionDefault: Int?,
)

@Dao
interface OccurrenceReassignmentDao {
    @Query(
        """
        SELECT
            o.id AS occurrenceId,
            o.lexemeId AS lexemeId,
            o.lyricLineId AS lyricLineId,
            o.language AS language,
            o.surface AS surface,
            o.utf16Start AS utf16Start,
            o.utf16End AS utf16End,
            o.contextualMeaning AS contextualMeaning,
            o.provenance AS provenance,
            o.manuallyAssigned AS manuallyAssigned,
            o.legacySpanSlot AS legacySpanSlot,
            ll.trackId AS trackId,
            t.title AS trackTitle,
            ll.versionUuid AS versionUuid,
            ll.lineKey AS lineKey,
            ll.lineOrder AS lineOrder,
            ll.normalizedText AS lineText,
            ll.translationText AS lineTranslation,
            ll.startTimeMs AS lineStartMs,
            ll.endTimeMs AS lineEndMs,
            l.externalUuid AS lexemeExternalUuid,
            l.normalizedForm AS normalizedForm,
            l.displayForm AS displayForm,
            l.partOfSpeech AS partOfSpeech,
            l.reading AS reading,
            l.ipa AS ipa,
            l.baseMeaning AS baseMeaning,
            l.meaningSource AS meaningSource,
            l.learnerCreated AS learnerCreated,
            l.recallCue AS recallCue,
            l.recognitionDefault AS recognitionDefault
        FROM occurrences o
        INNER JOIN lyric_lines ll ON ll.id = o.lyricLineId
        INNER JOIN lexemes l ON l.id = o.lexemeId
        INNER JOIN tracks t ON t.id = ll.trackId
        WHERE o.id = :occurrenceId
        LIMIT 1
        """,
    )
    suspend fun occurrenceRow(occurrenceId: Long): OccurrenceReassignmentRow?

    /** Same language and headword occurrences of one line, ordered by UTF-16 offset. */
    @Query(
        """
        SELECT
            o.id AS occurrenceId,
            o.lexemeId AS lexemeId,
            o.lyricLineId AS lyricLineId,
            o.language AS language,
            o.surface AS surface,
            o.utf16Start AS utf16Start,
            o.utf16End AS utf16End,
            o.contextualMeaning AS contextualMeaning,
            o.provenance AS provenance,
            o.manuallyAssigned AS manuallyAssigned,
            o.legacySpanSlot AS legacySpanSlot,
            ll.trackId AS trackId,
            t.title AS trackTitle,
            ll.versionUuid AS versionUuid,
            ll.lineKey AS lineKey,
            ll.lineOrder AS lineOrder,
            ll.normalizedText AS lineText,
            ll.translationText AS lineTranslation,
            ll.startTimeMs AS lineStartMs,
            ll.endTimeMs AS lineEndMs,
            l.externalUuid AS lexemeExternalUuid,
            l.normalizedForm AS normalizedForm,
            l.displayForm AS displayForm,
            l.partOfSpeech AS partOfSpeech,
            l.reading AS reading,
            l.ipa AS ipa,
            l.baseMeaning AS baseMeaning,
            l.meaningSource AS meaningSource,
            l.learnerCreated AS learnerCreated,
            l.recallCue AS recallCue,
            l.recognitionDefault AS recognitionDefault
        FROM occurrences o
        INNER JOIN lyric_lines ll ON ll.id = o.lyricLineId
        INNER JOIN lexemes l ON l.id = o.lexemeId
        INNER JOIN tracks t ON t.id = ll.trackId
        WHERE ll.id = :lyricLineId
          AND l.language = :language
          AND l.normalizedForm = :normalizedForm
        ORDER BY o.utf16Start ASC, o.id ASC
        """,
    )
    suspend fun lineOccurrenceRowsForHeadword(
        lyricLineId: Long,
        language: String,
        normalizedForm: String,
    ): List<OccurrenceReassignmentRow>

    /**
     * Guarded in-place reassignment from the database design: exactly one row
     * matching id, expected lexeme, line, range, surface and manual state is
     * updated. Dictionary-derived occurrence glosses become stale and clear;
     * independent contextual content is preserved. Identity, range, timing and
     * clip references are untouched.
     */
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
        """,
    )
    suspend fun reassignOccurrence(
        occurrenceId: Long,
        fromId: Long,
        lineId: Long,
        start: Int,
        end: Int,
        surface: String,
        expectedManual: Boolean,
        toId: Long,
    ): Int

    @Query("UPDATE lexemes SET recognitionDefault = NULL WHERE id = :lexemeId AND recognitionDefault = 1")
    suspend fun clearRecognitionDefault(lexemeId: Long): Int

    @Query("UPDATE lexemes SET recognitionDefault = 1 WHERE id = :lexemeId AND recognitionDefault IS NULL")
    suspend fun setRecognitionDefault(lexemeId: Long): Int
}
