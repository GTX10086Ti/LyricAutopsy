package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.lyricautopsy.app.migration.ExportedGrammarPack
import com.lyricautopsy.app.migration.ExportedLanguagePack
import com.lyricautopsy.app.migration.ExportedPracticeClip
import com.lyricautopsy.app.migration.ExportedStudyPreference
import com.lyricautopsy.app.migration.ExportedUserContent
import com.lyricautopsy.app.migration.ExportedVocabularyEntry
import com.lyricautopsy.app.migration.ExportedVocabularyGroup
import com.lyricautopsy.app.migration.ExportedVocabularyMembership
import com.lyricautopsy.app.migration.ExportedVocabularySense
import com.lyricautopsy.app.migration.LocalImmutableLyricLine
import com.lyricautopsy.app.migration.LocalLyricVersionContent
import com.lyricautopsy.app.migration.LocalVocabularyEntrySnapshot
import com.lyricautopsy.app.migration.LocalVocabularySnapshot
import com.lyricautopsy.app.migration.LocalVocabularyStateSnapshot
import com.lyricautopsy.app.migration.MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION
import com.lyricautopsy.app.migration.MIGRATION_PACKAGE_SCHEMA_VERSION
import com.lyricautopsy.app.migration.MigrationImportLibrarySnapshot
import com.lyricautopsy.app.migration.MigrationImportMerge
import com.lyricautopsy.app.migration.MigrationLexemeIdentity
import com.lyricautopsy.app.migration.MigrationOccurrenceChoice
import com.lyricautopsy.app.migration.OccurrencePosition
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportResult
import com.lyricautopsy.app.migration.MigrationImportSnapshot
import com.lyricautopsy.app.migration.MigrationPracticeClipExport
import com.lyricautopsy.app.migration.ExportedPronunciationLink
import com.lyricautopsy.app.migration.MigrationPendingPronunciations
import com.lyricautopsy.app.migration.MigrationPronunciationLinks
import com.lyricautopsy.app.migration.MigrationPronunciationPacks
import com.lyricautopsy.app.migration.MigrationPronunciationRecordings
import com.lyricautopsy.app.migration.MigrationPronunciationTargets
import com.lyricautopsy.app.migration.MigrationSections
import com.lyricautopsy.app.migration.MigrationVocabularyRestore
import com.lyricautopsy.app.migration.StudyPreferenceRestoreAction
import com.lyricautopsy.app.migration.VocabularyDictionaryRestoreAction
import com.lyricautopsy.app.migration.VocabularyRestorePlan
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.vocabulary.vocabularySearchKey

/** Flat track identity projection; local row ids are never exported or imported. */
data class LocalTrackIdentity(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "sourceFingerprint") val sourceFingerprint: String,
    @ColumnInfo(name = "activeVersionUuid") val activeVersionUuid: String?,
)

/** Flat lexeme identity projection: UUID, (language, head form) pair and default marker. */
data class LocalLexemeIdentity(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "recognitionDefault") val recognitionDefault: Int? = null,
)

/** Flat lexeme reading projection, used only to label a conflicting choice. */
data class LocalLexemeReading(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "reading") val reading: String?,
)

/** Flat portable position projection of one local occurrence row. */
data class LocalOccurrencePositionRow(
    @ColumnInfo(name = "lexemeUuid") val lexemeUuid: String,
    @ColumnInfo(name = "trackUuid") val trackUuid: String,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int,
    @ColumnInfo(name = "utf16End") val utf16End: Int,
    @ColumnInfo(name = "legacySpanSlot") val legacySpanSlot: Long,
    @ColumnInfo(name = "manuallyAssigned") val manuallyAssigned: Boolean,
)

/**
 * One stored occurrence at an exact line span, used to decide and to guard a
 * conflicting assignment before it is resolved in place.
 */
data class LocalOccurrenceSpanRow(
    @ColumnInfo(name = "occurrenceId") val occurrenceId: Long,
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "lexemeUuid") val lexemeUuid: String,
    @ColumnInfo(name = "utf16Start") val utf16Start: Int,
    @ColumnInfo(name = "utf16End") val utf16End: Int,
    @ColumnInfo(name = "manuallyAssigned") val manuallyAssigned: Boolean,
    @ColumnInfo(name = "legacySpanSlot") val legacySpanSlot: Long,
)

/** Flat projection of one stored lyric version used for merge validation. */
data class LocalLyricVersionRow(
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "trackUuid") val trackUuid: String,
    @ColumnInfo(name = "fileName") val fileName: String?,
    @ColumnInfo(name = "primaryLanguage") val primaryLanguage: String?,
    @ColumnInfo(name = "isMixedLanguage") val isMixedLanguage: Boolean,
    @ColumnInfo(name = "splitRule") val splitRule: String,
    @ColumnInfo(name = "separator") val separator: String?,
    @ColumnInfo(name = "contentFingerprint") val contentFingerprint: String?,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

/** Flat projection of one stored lyric line's immutable fields. */
data class LocalLyricLineRow(
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "language") val language: String?,
    @ColumnInfo(name = "rawText") val rawText: String,
    @ColumnInfo(name = "rawStartTimeMs") val rawStartTimeMs: Long,
    @ColumnInfo(name = "rawEndTimeMs") val rawEndTimeMs: Long?,
    @ColumnInfo(name = "rawLineNumber") val rawLineNumber: Int,
    @ColumnInfo(name = "normalizedText") val normalizedText: String,
    @ColumnInfo(name = "startTimeMs") val startTimeMs: Long,
    @ColumnInfo(name = "endTimeMs") val endTimeMs: Long,
    @ColumnInfo(name = "timingSource") val timingSource: String,
    @ColumnInfo(name = "validityState") val validityState: String,
    @ColumnInfo(name = "inlineTimingMs") val inlineTimingMs: String?,
    @ColumnInfo(name = "translationText") val translationText: String?,
    @ColumnInfo(name = "translationRow") val translationRow: Int?,
    @ColumnInfo(name = "inlineRangesJson") val inlineRangesJson: String?,
) {
    fun toImmutable(): LocalImmutableLyricLine = LocalImmutableLyricLine(
        lineKey = lineKey,
        lineOrder = lineOrder,
        language = language,
        rawText = rawText,
        rawStartTimeMs = rawStartTimeMs,
        rawEndTimeMs = rawEndTimeMs,
        rawLineNumber = rawLineNumber,
        normalizedText = normalizedText,
        startTimeMs = startTimeMs,
        endTimeMs = endTimeMs,
        timingSource = timingSource,
        validityState = validityState,
        inlineTimingMs = inlineTimingMs,
        translationText = translationText,
        translationRow = translationRow,
        inlineRangesJson = inlineRangesJson,
    )
}

/** Flat projection of one stored practice clip with its live references resolved. */
data class LocalPracticeClipRow(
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
    @ColumnInfo(name = "status") val status: String,
    @ColumnInfo(name = "liveLineVersionUuid") val liveLineVersionUuid: String?,
    @ColumnInfo(name = "liveLexemeUuid") val liveLexemeUuid: String?,
    @ColumnInfo(name = "liveOccurrenceStart") val liveOccurrenceStart: Int?,
) {
    fun toExported(): ExportedPracticeClip = ExportedPracticeClip(
        externalUuid = externalUuid,
        trackUuid = trackUuid,
        sourceVersionUuid = sourceVersionUuid,
        lineKey = lineKey,
        lineOrder = lineOrder,
        contextText = contextText,
        utf16Start = utf16Start,
        utf16End = utf16End,
        selectedText = selectedText,
        name = name,
        source = source,
        estimated = estimated,
        startMs = startMs,
        endMs = endMs,
        createdAt = createdAt,
        status = status,
        liveLineVersionUuid = liveLineVersionUuid,
        liveLexemeUuid = liveLexemeUuid,
        liveOccurrenceStart = liveOccurrenceStart,
    )
}

/** One persisted vocabulary language state row (scope mode only). */
data class LocalVocabularyStateRow(
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "scopeMode") val scopeMode: String,
)

/** One imported dictionary head with its locally derived search key. */
data class LocalVocabularyEntryRow(
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "displayForm") val displayForm: String,
    @ColumnInfo(name = "searchKey") val searchKey: String,
)

/** One sparse study preference resolved to its stable lexeme UUID. */
data class LocalStudyPreferenceRow(
    @ColumnInfo(name = "lexemeUuid") val lexemeUuid: String,
    @ColumnInfo(name = "preference") val preference: String,
)

/**
 * T17's local data gateway.
 *
 * Every read here is a plain projection used to build the preview; every write
 * lives behind one [applyImport] transaction. A cancelled preview calls only
 * the read half, so the database is byte-for-byte unchanged until the learner
 * explicitly confirms MERGE or REPLACE. Re-running the same apply after a
 * failure is idempotent: identities are resolved by external UUID / stable key,
 * and duplicate review events, occurrences, tags and markers are ignored.
 *
 * Identity columns (`externalUuid`, `sourceFingerprint`, `(language,
 * normalizedForm)`) are never rewritten: a REPLACE updates content in place on
 * the same local row, so user content and review history stay attached to the
 * same lexeme and a conflicting fingerprint can never be silently reassigned.
 */
@Dao
interface MigrationImportDao : TrackLyricStateDao {
    @Query("SELECT t.externalUuid, t.sourceFingerprint, s.activeVersionUuid FROM tracks t LEFT JOIN track_lyric_state s ON s.trackId = t.id")
    suspend fun trackIdentities(): List<LocalTrackIdentity>

    @Query("SELECT externalUuid, language, normalizedForm, recognitionDefault FROM lexemes")
    suspend fun lexemeIdentities(): List<LocalLexemeIdentity>

    @Query("SELECT externalUuid, reading FROM lexemes")
    suspend fun lexemeReadings(): List<LocalLexemeReading>

    @Query(
        "SELECT language, normalizedForm FROM lexemes " +
            "GROUP BY language, normalizedForm " +
            "HAVING SUM(CASE WHEN recognitionDefault = 1 THEN 1 ELSE 0 END) <> 1 " +
            "OR SUM(CASE WHEN recognitionDefault IS NOT NULL AND recognitionDefault <> 1 " +
            "THEN 1 ELSE 0 END) > 0",
    )
    suspend fun recognitionDefaultViolations(): List<RecognitionDefaultViolation>

    @Query(
        "SELECT l.externalUuid AS lexemeUuid, t.externalUuid AS trackUuid, " +
            "ll.versionUuid AS versionUuid, ll.lineKey AS lineKey, " +
            "o.utf16Start AS utf16Start, o.utf16End AS utf16End, " +
            "o.legacySpanSlot AS legacySpanSlot, o.manuallyAssigned AS manuallyAssigned " +
            "FROM occurrences o " +
            "JOIN lexemes l ON l.id = o.lexemeId " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN tracks t ON t.id = ll.trackId",
    )
    suspend fun occurrencePositions(): List<LocalOccurrencePositionRow>

    @Query(
        "SELECT o.id AS occurrenceId, o.lexemeId AS lexemeId, l.externalUuid AS lexemeUuid, " +
            "o.utf16Start AS utf16Start, o.utf16End AS utf16End, " +
            "o.manuallyAssigned AS manuallyAssigned, o.legacySpanSlot AS legacySpanSlot " +
            "FROM occurrences o JOIN lexemes l ON l.id = o.lexemeId " +
            "WHERE o.lyricLineId = :lineId AND o.utf16Start = :start AND o.utf16End = :end " +
            "ORDER BY o.id ASC",
    )
    suspend fun occurrenceRowsAtSpan(
        lineId: Long,
        start: Int,
        end: Int,
    ): List<LocalOccurrenceSpanRow>

    /** Occurrence ids sharing one line and start offset, used to remap a clip. */
    @Query(
        "SELECT id FROM occurrences WHERE lyricLineId = :lineId AND utf16Start = :start " +
            "ORDER BY id ASC",
    )
    suspend fun occurrenceIdsAtStart(lineId: Long, start: Int): List<Long>

    /**
     * Adopts the backup's assignment on the surviving local row when the
     * learner explicitly chooses it: one guarded UPDATE keeps the row id (and
     * with it the practice clip), never creates a second link and writes the
     * backup's manual status and contextual content.
     */
    @Query(
        "UPDATE occurrences SET lexemeId = :lexemeId, manuallyAssigned = :manuallyAssigned, " +
            "contextualMeaning = :contextualMeaning, provenance = :provenance " +
            "WHERE id = :occurrenceId AND lexemeId = :expectedLexemeId " +
            "AND manuallyAssigned = :expectedManual AND legacySpanSlot = 0 " +
            "AND utf16Start = :start AND utf16End = :end",
    )
    suspend fun adoptBackupOccurrenceAssignment(
        occurrenceId: Long,
        expectedLexemeId: Long,
        expectedManual: Boolean,
        start: Int,
        end: Int,
        lexemeId: Long,
        manuallyAssigned: Boolean,
        contextualMeaning: String?,
        provenance: String?,
    ): Int


    @Query(
        "SELECT l.externalUuid AS externalUuid FROM review_states s " +
            "JOIN lexemes l ON l.id = s.lexemeId",
    )
    suspend fun reviewStateLexemeUuids(): List<String>

    @Query("SELECT externalUuid FROM review_events")
    suspend fun reviewEventUuids(): List<String>

    @Query("SELECT trackExternalUuid FROM grammar_packs")
    suspend fun grammarPackTrackUuids(): List<String>

    @Query(
        "SELECT l.externalUuid AS externalUuid FROM user_lexeme_content u " +
            "JOIN lexemes l ON l.id = u.lexemeId",
    )
    suspend fun userContentLexemeUuids(): List<String>

    @Query(
        "SELECT v.versionUuid AS versionUuid, t.externalUuid AS trackUuid, " +
            "v.fileName AS fileName, v.primaryLanguage AS primaryLanguage, " +
            "v.isMixedLanguage AS isMixedLanguage, v.splitRule AS splitRule, " +
            "v.separator AS separator, v.contentFingerprint AS contentFingerprint, " +
            "v.createdAt AS createdAt FROM lyric_versions v " +
            "JOIN tracks t ON t.id = v.trackId",
    )
    suspend fun lyricVersionRows(): List<LocalLyricVersionRow>

    @Query(
        "SELECT ll.versionUuid AS versionUuid, ll.lineKey AS lineKey, " +
            "ll.lineOrder AS lineOrder, ll.language AS language, ll.rawText AS rawText, " +
            "ll.rawStartTimeMs AS rawStartTimeMs, ll.rawEndTimeMs AS rawEndTimeMs, " +
            "ll.rawLineNumber AS rawLineNumber, ll.normalizedText AS normalizedText, " +
            "ll.startTimeMs AS startTimeMs, ll.endTimeMs AS endTimeMs, " +
            "ll.timingSource AS timingSource, ll.validityState AS validityState, " +
            "ll.inlineTimingMs AS inlineTimingMs, ll.translationText AS translationText, " +
            "ll.translationRow AS translationRow, ll.inlineRangesJson AS inlineRangesJson " +
            "FROM lyric_lines ll ORDER BY ll.versionUuid, ll.lineOrder, ll.id",
    )
    suspend fun lyricLineRows(): List<LocalLyricLineRow>

    @Query(
        "SELECT substr(CAST(sourceText AS BLOB), :start, :length) " +
            "FROM lyric_version_sources WHERE versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun versionSourceBytesChunk(versionUuid: String, start: Int, length: Int): ByteArray?

    @Query(
        "SELECT c.externalUuid AS externalUuid, t.externalUuid AS trackUuid, " +
            "c.sourceVersionUuid AS sourceVersionUuid, c.lineKey AS lineKey, " +
            "c.lineOrder AS lineOrder, c.contextText AS contextText, " +
            "c.utf16Start AS utf16Start, c.utf16End AS utf16End, " +
            "c.selectedText AS selectedText, c.name AS name, c.source AS source, " +
            "c.estimated AS estimated, c.startMs AS startMs, c.endMs AS endMs, " +
            "c.createdAt AS createdAt, " +
            "CASE WHEN c.lyricLineId IS NULL THEN 'DETACHED' ELSE 'ATTACHED' END AS status, " +
            "ll.versionUuid AS liveLineVersionUuid, l.externalUuid AS liveLexemeUuid, " +
            "o.utf16Start AS liveOccurrenceStart FROM practice_clips c " +
            "JOIN tracks t ON t.id = c.trackId " +
            "LEFT JOIN lyric_lines ll ON ll.id = c.lyricLineId " +
            "LEFT JOIN occurrences o ON o.id = c.occurrenceId " +
            "LEFT JOIN lexemes l ON l.id = o.lexemeId",
    )
    suspend fun practiceClipRows(): List<LocalPracticeClipRow>

    @Query("SELECT trackExternalUuid || '|' || versionUuid FROM grammar_packs")
    suspend fun grammarPackScopes(): List<String>

    @Query("SELECT language, scopeMode FROM vocabulary_language_state ORDER BY language ASC")
    suspend fun localVocabularyStates(): List<LocalVocabularyStateRow>

    @Query(
        "SELECT language, groupKey, displayName, selected FROM vocabulary_groups " +
            "ORDER BY language ASC, groupKey ASC",
    )
    suspend fun localVocabularyGroups(): List<VocabularyGroupEntity>

    @Query(
        "SELECT language, groupKey, normalizedForm FROM vocabulary_memberships " +
            "ORDER BY language ASC, groupKey ASC, normalizedForm ASC",
    )
    suspend fun localVocabularyMemberships(): List<VocabularyMembershipEntity>

    @Query(
        "SELECT language, normalizedForm, displayForm, searchKey FROM vocabulary_entries " +
            "ORDER BY language ASC, normalizedForm ASC",
    )
    suspend fun localVocabularyEntries(): List<LocalVocabularyEntryRow>

    @Query(
        "SELECT language, normalizedForm, senseOrder, partOfSpeech, meaning, ipa, reading " +
            "FROM vocabulary_senses " +
            "ORDER BY language ASC, normalizedForm ASC, senseOrder ASC",
    )
    suspend fun localVocabularySenses(): List<MigrationVocabularySenseRow>

    @Query(
        "SELECT l.externalUuid AS lexemeUuid, p.preference AS preference " +
            "FROM lexeme_study_preferences p JOIN lexemes l ON l.id = p.lexemeId " +
            "ORDER BY l.externalUuid ASC",
    )
    suspend fun localStudyPreferences(): List<LocalStudyPreferenceRow>

    @Query(
        "INSERT OR IGNORE INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) " +
            "VALUES (:language, :scopeMode, 0)",
    )
    suspend fun insertVocabularyStateIfAbsent(language: String, scopeMode: String)

    @Query("UPDATE vocabulary_language_state SET scopeMode = :scopeMode WHERE language = :language")
    suspend fun updateVocabularyScopeMode(language: String, scopeMode: String): Int

    @Query(
        "INSERT OR IGNORE INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) " +
            "VALUES (:language, 'ALL', 0)",
    )
    suspend fun ensureVocabularyState(language: String)

    @Query(
        "UPDATE vocabulary_language_state SET dictionaryRevision = dictionaryRevision + 1 " +
            "WHERE language = :language",
    )
    suspend fun bumpVocabularyDictionaryRevision(language: String): Int

    @Query(
        "INSERT OR IGNORE INTO vocabulary_groups (language, groupKey, displayName, selected) " +
            "VALUES (:language, :groupKey, :displayName, :selected)",
    )
    suspend fun insertVocabularyGroupIfAbsent(
        language: String,
        groupKey: String,
        displayName: String,
        selected: Boolean,
    )

    @Query("DELETE FROM vocabulary_memberships WHERE language = :language")
    suspend fun deleteVocabularyMembershipsForLanguage(language: String): Int

    @Query("DELETE FROM vocabulary_groups WHERE language = :language")
    suspend fun deleteVocabularyGroupsForLanguage(language: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertVocabularyMemberships(memberships: List<VocabularyMembershipEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertVocabularyEntries(entries: List<VocabularyEntryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVocabularySenses(senses: List<VocabularySenseEntity>)

    @Query("DELETE FROM vocabulary_entries WHERE language = :language")
    suspend fun deleteVocabularyEntriesForLanguage(language: String): Int

    @Query("DELETE FROM lexeme_study_preferences WHERE lexemeId = :lexemeId")
    suspend fun deleteStudyPreferenceRow(lexemeId: Long): Int

    @Query("SELECT * FROM pronunciation_targets")
    suspend fun allPronunciationTargetRowsForImport(): List<PronunciationTargetEntity>

    @Query("SELECT * FROM pronunciation_targets WHERE lexemeId = :lexemeId LIMIT 1")
    suspend fun pronunciationTargetForLexemeForImport(lexemeId: Long): PronunciationTargetEntity?

    @Query(
        "SELECT * FROM pronunciation_targets WHERE language = :language " +
            "AND normalizedForm = :normalizedForm AND dictionarySource = :dictionarySource LIMIT 1",
    )
    suspend fun pronunciationTargetForDictionaryForImport(
        language: String,
        normalizedForm: String,
        dictionarySource: String,
    ): PronunciationTargetEntity?

    @Query(
        "UPDATE pronunciation_targets SET flagged = :flagged, readingNote = :readingNote " +
            "WHERE id = :targetId",
    )
    suspend fun updatePronunciationTargetFlagAndNoteForImport(
        targetId: Long,
        flagged: Boolean,
        readingNote: String?,
    ): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPronunciationTargetForImport(target: PronunciationTargetEntity): Long

    @Query("SELECT * FROM pending_pronunciations WHERE requestUuid = :requestUuid LIMIT 1")
    suspend fun pendingPronunciationForImport(requestUuid: String): PendingPronunciationEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPendingPronunciationForImport(pending: PendingPronunciationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPendingPronunciationForImport(pending: PendingPronunciationEntity)

    @Query("SELECT requestUuid FROM pending_pronunciations")
    suspend fun allPendingPronunciationUuidsForImport(): List<String>

    @Query("DELETE FROM pending_pronunciations WHERE requestUuid IN (:requestUuids)")
    suspend fun deletePendingPronunciationsByUuidsForImport(requestUuids: List<String>): Int

    @Query("SELECT * FROM pronunciation_packs WHERE packUuid = :packUuid LIMIT 1")
    suspend fun pronunciationPackByUuidForImport(packUuid: String): PronunciationPackEntity?

    @Query("SELECT * FROM pronunciation_packs WHERE language = :language AND packageId = :packageId LIMIT 1")
    suspend fun pronunciationPackByIdentityForImport(
        language: String,
        packageId: String,
    ): PronunciationPackEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPronunciationPackForImport(pack: PronunciationPackEntity)

    @Update
    suspend fun updatePronunciationPackForImport(pack: PronunciationPackEntity)

    @Query("SELECT * FROM pronunciation_recordings WHERE recordingUuid = :recordingUuid LIMIT 1")
    suspend fun pronunciationRecordingByUuidForImport(recordingUuid: String): PronunciationRecordingEntity?

    @Query(
        "SELECT * FROM pronunciation_recordings WHERE packUuid = :packUuid " +
            "AND sourceId = :sourceId LIMIT 1",
    )
    suspend fun pronunciationRecordingByPackSourceForImport(
        packUuid: String,
        sourceId: String,
    ): PronunciationRecordingEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPronunciationRecordingForImport(recording: PronunciationRecordingEntity)

    @Update
    suspend fun updatePronunciationRecordingForImport(recording: PronunciationRecordingEntity)

    @Query("SELECT recordingUuid FROM pronunciation_recordings")
    suspend fun allPronunciationRecordingUuidsForImport(): List<String>

    @Query("DELETE FROM pronunciation_recordings WHERE recordingUuid IN (:recordingUuids)")
    suspend fun deletePronunciationRecordingsByUuidsForImport(recordingUuids: List<String>): Int

    @Query("SELECT packUuid FROM pronunciation_packs")
    suspend fun allPronunciationPackUuidsForImport(): List<String>

    @Query("DELETE FROM pronunciation_packs WHERE packUuid IN (:packUuids)")
    suspend fun deletePronunciationPacksByUuidsForImport(packUuids: List<String>): Int

    @Query("SELECT * FROM pronunciation_links WHERE targetId = :targetId AND recordingUuid = :recordingUuid LIMIT 1")
    suspend fun pronunciationLinkForImport(targetId: Long, recordingUuid: String): PronunciationLinkEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPronunciationLinkForImport(link: PronunciationLinkEntity)

    @Update
    suspend fun updatePronunciationLinkForImport(link: PronunciationLinkEntity)

    @Query("DELETE FROM pronunciation_links")
    suspend fun deleteAllPronunciationLinksForImport(): Int

    @Query(
        "SELECT id FROM pronunciation_targets WHERE language = :language " +
            "AND dictionarySource = :dictionarySource AND normalizedForm = :normalizedForm LIMIT 1",
    )
    suspend fun pronunciationTargetIdForDictionaryForImport(
        language: String,
        dictionarySource: String,
        normalizedForm: String,
    ): Long?

    @Query(
        "UPDATE pronunciation_targets SET displayForm = :displayForm WHERE id = :targetId " +
            "AND (displayForm IS NULL OR displayForm = '')",
    )
    suspend fun fillPronunciationTargetDisplayFormForImport(targetId: Long, displayForm: String): Int

    @Query("SELECT COUNT(*) FROM pronunciation_links WHERE preferred = 0")
    suspend fun countInvalidPreferredZeroLinks(): Int

    @Query("UPDATE pronunciation_links SET preferred = NULL WHERE targetId = :targetId AND preferred = 1")
    suspend fun clearAllPreferredForImport(targetId: Long)

    @Query("SELECT * FROM pronunciation_links WHERE targetId = :targetId AND preferred = 1 LIMIT 1")
    suspend fun preferredLinkForTargetForImport(targetId: Long): PronunciationLinkEntity?

    @Query(
        "INSERT OR REPLACE INTO lexeme_study_preferences (lexemeId, preference) " +
            "VALUES (:lexemeId, :preference)",
    )
    suspend fun upsertStudyPreferenceRow(lexemeId: Long, preference: String)

    /** Loads one stored version source through bounded UTF-8 chunks (never truncated). */
    suspend fun readVersionSource(versionUuid: String): String? {
        val chunkSize = LYRIC_SOURCE_READ_CHUNK_BYTES
        val first = versionSourceBytesChunk(versionUuid, 1, chunkSize) ?: return null
        if (first.size < chunkSize) return first.toString(Charsets.UTF_8)
        val output = java.io.ByteArrayOutputStream(first.size + chunkSize)
        output.write(first)
        var offset = first.size
        while (true) {
            val chunk = versionSourceBytesChunk(versionUuid, offset + 1, chunkSize) ?: return null
            if (chunk.isEmpty()) break
            output.write(chunk)
            offset += chunk.size
            if (chunk.size < chunkSize) break
        }
        return output.toByteArray().toString(Charsets.UTF_8)
    }

    /** All local identity reads used by the preview, in one call. */
    suspend fun librarySnapshot(
        includeVocabulary: Boolean = true,
    ): MigrationImportLibrarySnapshot {
        val tracks = trackIdentities()
        val lexemes = lexemeIdentities()
        val lineRowsByVersion = lyricLineRows().groupBy { it.versionUuid }
        val versionContents = LinkedHashMap<String, LocalLyricVersionContent>()
        for (row in lyricVersionRows()) {
            versionContents[row.versionUuid] = LocalLyricVersionContent(
                trackUuid = row.trackUuid,
                fileName = row.fileName,
                primaryLanguage = row.primaryLanguage,
                isMixedLanguage = row.isMixedLanguage,
                splitRule = row.splitRule,
                separator = row.separator,
                contentFingerprint = row.contentFingerprint,
                createdAt = row.createdAt,
                sourceText = readVersionSource(row.versionUuid),
                lines = lineRowsByVersion[row.versionUuid].orEmpty().map { it.toImmutable() },
            )
        }
        val clipContents = practiceClipRows().associate { it.externalUuid to it.toExported() }
        val occurrencesByPosition = occurrencePositions().groupBy { row ->
            OccurrencePosition(
                trackUuid = row.trackUuid,
                versionUuid = row.versionUuid,
                lineKey = row.lineKey,
                utf16Start = row.utf16Start,
                utf16End = row.utf16End,
            )
        }
        return MigrationImportLibrarySnapshot(
            trackUuids = tracks.map { it.externalUuid }.toSet(),
            activeVersionUuids = tracks.associate { it.externalUuid to it.activeVersionUuid },
            trackFingerprints = tracks.associate { it.sourceFingerprint to it.externalUuid },
            lexemeUuids = lexemes.map { it.externalUuid }.toSet(),
            lexemeHeadForms = lexemes.map { it.language to it.normalizedForm }.toSet(),
            lexemeIdentities = lexemes.associate {
                it.externalUuid to MigrationLexemeIdentity(it.language, it.normalizedForm)
            },
            lexemeReadings = lexemeReadings().associate { it.externalUuid to it.reading },
            recognitionDefaults = lexemes
                .filter { it.recognitionDefault == 1 }
                .associate { (it.language to it.normalizedForm) to it.externalUuid },
            occurrencePositions = occurrencesByPosition.mapValues { (_, rows) ->
                rows.map { it.lexemeUuid }.toSet()
            },
            occurrenceManualAssignments = occurrencesByPosition.mapValues { (_, rows) ->
                rows.all { it.manuallyAssigned }
            },
            occurrenceCollisionPositions = occurrencesByPosition
                .filter { (_, rows) -> rows.size > 1 || rows.any { it.legacySpanSlot != 0L } }
                .keys,
            reviewStateLexemeUuids = reviewStateLexemeUuids().toSet(),
            reviewEventUuids = reviewEventUuids().toSet(),
            grammarPackTrackUuids = grammarPackTrackUuids().toSet(),
            grammarPackScopes = grammarPackScopes().toSet(),
            userContentLexemeUuids = userContentLexemeUuids().toSet(),
            practiceClipUuids = clipContents.keys,
            practiceClipContents = clipContents,
            lyricVersions = versionContents,
            vocabulary = if (includeVocabulary) {
                readLocalVocabularySnapshot()
            } else {
                LocalVocabularySnapshot()
            },
        )
    }

    private suspend fun readLocalVocabularySnapshot(): LocalVocabularySnapshot {
        val sensesByHead = localVocabularySenses().groupBy { it.language to it.normalizedForm }
        return LocalVocabularySnapshot(
            states = localVocabularyStates().map {
                LocalVocabularyStateSnapshot(it.language, it.scopeMode)
            },
            groups = localVocabularyGroups().map {
                ExportedVocabularyGroup(it.language, it.groupKey, it.displayName, it.selected)
            },
            memberships = localVocabularyMemberships().map {
                ExportedVocabularyMembership(it.language, it.groupKey, it.normalizedForm)
            },
            entries = localVocabularyEntries().map { row ->
                LocalVocabularyEntrySnapshot(
                    language = row.language,
                    normalizedForm = row.normalizedForm,
                    displayForm = row.displayForm,
                    searchKey = row.searchKey,
                    senses = sensesByHead[row.language to row.normalizedForm].orEmpty()
                        .sortedBy { it.senseOrder }
                        .map { sense ->
                            ExportedVocabularySense(
                                partOfSpeech = sense.partOfSpeech,
                                meaning = sense.meaning,
                                ipa = sense.ipa,
                                reading = sense.reading,
                            )
                        },
                )
            },
            preferences = localStudyPreferences().map {
                ExportedStudyPreference(it.lexemeUuid, it.preference)
            },
        ).normalized()
    }

    @Query("SELECT id FROM tracks WHERE externalUuid = :uuid LIMIT 1")
    suspend fun trackIdFor(uuid: String): Long?

    @Query("SELECT * FROM tracks WHERE externalUuid = :uuid LIMIT 1")
    suspend fun trackFor(uuid: String): TrackEntity?

    @Query("SELECT id FROM lexemes WHERE externalUuid = :uuid LIMIT 1")
    suspend fun lexemeIdFor(uuid: String): Long?

    @Query("SELECT * FROM lexemes WHERE externalUuid = :uuid LIMIT 1")
    suspend fun lexemeFor(uuid: String): LexemeEntity?

    @Query(
        "SELECT * FROM lexemes WHERE language = :language AND normalizedForm = :normalizedForm " +
            "ORDER BY id ASC",
    )
    suspend fun lexemesForHeadword(language: String, normalizedForm: String): List<LexemeEntity>

    @Query(
        "UPDATE lexemes SET learnerCreated = :learnerCreated, recallCue = :recallCue " +
            "WHERE externalUuid = :uuid",
    )
    suspend fun updateLexemeV4Fields(uuid: String, learnerCreated: Boolean, recallCue: String?)

    @Query(
        "UPDATE lexemes SET recognitionDefault = NULL " +
            "WHERE language = :language AND normalizedForm = :normalizedForm",
    )
    suspend fun clearRecognitionDefaultsForHeadword(language: String, normalizedForm: String): Int

    @Query("UPDATE lexemes SET recognitionDefault = 1 WHERE id = :lexemeId")
    suspend fun setRecognitionDefault(lexemeId: Long): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM lexemes WHERE language = :language " +
            "AND normalizedForm = :normalizedForm)",
    )
    suspend fun headwordHasLexeme(language: String, normalizedForm: String): Boolean

    @Query(
        "SELECT id FROM lyric_lines " +
            "WHERE trackId = :trackId AND versionUuid = :versionUuid AND lineKey = :lineKey LIMIT 1",
    )
    suspend fun lineIdForVersion(trackId: Long, versionUuid: String, lineKey: String): Long?

    @Query("SELECT COUNT(*) FROM lyric_lines WHERE trackId = :trackId AND versionUuid = :versionUuid")
    suspend fun lyricLineCountForVersion(trackId: Long, versionUuid: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM lyric_version_sources WHERE versionUuid = :versionUuid)")
    suspend fun versionSourceExists(versionUuid: String): Boolean

    /** Stores the exact decoded source bytes (UTF-8) so a leading BOM survives. */
    @Query(
        "INSERT INTO lyric_version_sources (versionUuid, sourceText) " +
            "VALUES (:versionUuid, CAST(:sourceBytes AS TEXT))",
    )
    suspend fun insertVersionSourceBytes(versionUuid: String, sourceBytes: ByteArray)

    @Query(
        "SELECT id FROM occurrences " +
            "WHERE lexemeId = :lexemeId AND lyricLineId = :lineId AND utf16Start = :start LIMIT 1",
    )
    suspend fun occurrenceIdForLexemeLineStart(lexemeId: Long, lineId: Long, start: Int): Long?

    @Query(
        "UPDATE occurrences SET contextualMeaning = :contextualMeaning, provenance = :provenance " +
            "WHERE id = :id",
    )
    suspend fun updateOccurrenceContent(
        id: Long,
        contextualMeaning: String?,
        provenance: String?,
    ): Int

    @Query("UPDATE occurrences SET manuallyAssigned = :manuallyAssigned WHERE id = :id")
    suspend fun updateOccurrenceManualAssigned(id: Long, manuallyAssigned: Boolean): Int

    @Query("SELECT EXISTS(SELECT 1 FROM practice_clips WHERE externalUuid = :externalUuid)")
    suspend fun practiceClipExists(externalUuid: String): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPracticeClip(clip: PracticeClipEntity): Long

    @Query("SELECT * FROM lyric_versions WHERE trackId = :trackId AND versionUuid = :versionUuid LIMIT 1")
    suspend fun lyricVersionFor(trackId: Long, versionUuid: String): LyricVersionEntity?

    @Query("SELECT * FROM language_packs WHERE language = :language LIMIT 1")
    suspend fun languagePackFor(language: String): LanguagePackEntity?

    @Query("SELECT tagId FROM tags WHERE name = :name LIMIT 1")
    suspend fun tagIdFor(name: String): Long?

    @Query(
        "SELECT gp.id FROM grammar_packs gp " +
            "JOIN tracks t ON t.externalUuid = gp.trackExternalUuid " +
            "JOIN track_lyric_state s ON s.trackId = t.id AND s.activeVersionUuid = gp.versionUuid " +
            "WHERE gp.trackExternalUuid = :uuid LIMIT 1",
    )
    suspend fun packIdFor(uuid: String): Long?

    @Query(
        "SELECT id FROM grammar_packs " +
            "WHERE trackExternalUuid = :uuid AND versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun packIdForVersion(uuid: String, versionUuid: String): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM review_states WHERE lexemeId = :lexemeId)")
    suspend fun hasReviewState(lexemeId: Long): Boolean

    @Query("SELECT overrideId FROM user_overrides WHERE lexemeId = :lexemeId AND field = :field LIMIT 1")
    suspend fun overrideIdFor(lexemeId: Long, field: String): Long?

    @Query("SELECT EXISTS(SELECT 1 FROM user_lexeme_content WHERE lexemeId = :lexemeId)")
    suspend fun hasUserContent(lexemeId: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTrackRow(track: TrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLyricVersion(version: LyricVersionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTrackLyricState(state: TrackLyricStateEntity)

    /**
     * Restores/creates one local Song together with its deterministic LEGACY
     * version and active state row. Old v1 backups have no version field, so
     * this is the exact convention the in-place upgrade uses.
     */
    @Transaction
    suspend fun insertTrack(track: TrackEntity): Long {
        val trackId = insertTrackRow(track)
        val legacyVersion = legacyLyricVersion(track, trackId)
        insertLyricVersion(legacyVersion)
        insertTrackLyricState(
            TrackLyricStateEntity(
                trackId = trackId,
                activeVersionUuid = legacyVersion.versionUuid,
                showTranslations = true,
            ),
        )
        return trackId
    }

    @Query(
        "UPDATE lyric_versions SET primaryLanguage = :primaryLanguage, " +
            "isMixedLanguage = :isMixedLanguage " +
            "WHERE trackId = (SELECT id FROM tracks WHERE externalUuid = :uuid) " +
            "AND versionUuid = (SELECT s.activeVersionUuid FROM track_lyric_state s " +
            "WHERE s.trackId = (SELECT id FROM tracks WHERE externalUuid = :uuid))",
    )
    suspend fun updateActiveVersionLanguage(
        uuid: String,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
    )

    @Query(
        "UPDATE tracks SET title = :title, artist = :artist, durationMs = :durationMs, " +
            "primaryLanguage = :primaryLanguage, isMixedLanguage = :isMixedLanguage " +
            "WHERE externalUuid = :uuid",
    )
    suspend fun updateTrackContent(
        uuid: String,
        title: String?,
        artist: String?,
        durationMs: Long?,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
    )

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMediaSources(sources: List<MediaSourceEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLyricLines(lines: List<LyricLineEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLexemeRow(lexeme: LexemeEntity): Long

    /** Restore writes reject the invalid marker 0; first-in-group rows carry 1. */
    @Transaction
    suspend fun insertLexeme(lexeme: LexemeEntity): Long {
        val marker = lexeme.recognitionDefault
        require(marker == null || marker == 1) {
            "recognitionDefault must be 1 or NULL, was $marker"
        }
        return insertLexemeRow(lexeme)
    }

    @Query(
        "UPDATE lexemes SET displayForm = :displayForm, partOfSpeech = :partOfSpeech, " +
            "ipa = :ipa, reading = :reading, baseMeaning = :baseMeaning, " +
            "meaningSource = :meaningSource WHERE externalUuid = :uuid",
    )
    suspend fun updateLexemeContent(
        uuid: String,
        displayForm: String,
        partOfSpeech: String?,
        ipa: String?,
        reading: String?,
        baseMeaning: String?,
        meaningSource: String?,
    )

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertOccurrences(occurrences: List<OccurrenceEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertReviewState(state: ReviewStateEntity)

    @Query(
        "UPDATE review_states SET lastRating = :lastRating, lastReviewedAt = :lastReviewedAt, " +
            "dueAt = :dueAt, reviewCount = :reviewCount, updatedAt = :updatedAt " +
            "WHERE lexemeId = :lexemeId",
    )
    suspend fun updateReviewState(
        lexemeId: Long,
        lastRating: String,
        lastReviewedAt: Long,
        dueAt: Long,
        reviewCount: Int,
        updatedAt: Long,
    )

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReviewEvents(events: List<ReviewEventEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGrammarPack(pack: GrammarPackEntity): Long

    @Query(
        "UPDATE grammar_packs SET schemaVersion = :schemaVersion, source = :source, " +
            "model = :model, promptVersion = :promptVersion, " +
            "explanationLanguage = :explanationLanguage, " +
            "lyricsFingerprint = :lyricsFingerprint, trackFingerprint = :trackFingerprint, " +
            "primaryLanguage = :primaryLanguage, batchIndex = :batchIndex, " +
            "batchTotal = :batchTotal, packGeneratedAt = :packGeneratedAt, " +
            "importedAt = :importedAt WHERE trackExternalUuid = :uuid AND versionUuid = :versionUuid",
    )
    suspend fun updateGrammarPack(
        uuid: String,
        versionUuid: String,
        schemaVersion: Int,
        source: String,
        model: String?,
        promptVersion: String?,
        explanationLanguage: String?,
        lyricsFingerprint: String,
        trackFingerprint: String,
        primaryLanguage: String?,
        batchIndex: Int?,
        batchTotal: Int?,
        packGeneratedAt: Long?,
        importedAt: Long,
    )

    @Query("DELETE FROM grammar_pack_lines WHERE packId = :packId")
    suspend fun deleteGrammarPackLines(packId: Long)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGrammarLine(line: GrammarPackLineEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGrammarPoint(point: GrammarPackPointEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertHiddenGrammarPoints(points: List<HiddenGrammarPointEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertUserContent(content: UserLexemeContentEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLanguagePack(pack: LanguagePackEntity)

    @Query(
        "UPDATE language_packs SET version = :version, sizeBytes = :sizeBytes, " +
            "license = :license, installationState = :installationState, updatedAt = :updatedAt " +
            "WHERE language = :language",
    )
    suspend fun updateLanguagePack(
        language: String,
        version: String,
        sizeBytes: Long,
        license: String,
        installationState: String,
        updatedAt: Long,
    ): Int

    @Query(
        "UPDATE user_lexeme_content SET note = :note, familiarity = :familiarity, " +
            "hidden = :hidden, updatedAt = :updatedAt WHERE lexemeId = :lexemeId",
    )
    suspend fun updateUserContent(
        lexemeId: Long,
        note: String?,
        familiarity: String,
        hidden: Boolean,
        updatedAt: Long,
    )

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTag(tag: TagEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLexemeTags(links: List<LexemeTagEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertOverride(override: UserOverrideEntity)

    @Query("UPDATE user_overrides SET value = :value, updatedAt = :updatedAt WHERE overrideId = :id")
    suspend fun updateOverride(id: Long, value: String, updatedAt: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM media_sources WHERE trackId = :trackId)")
    suspend fun trackHasMediaSources(trackId: Long): Boolean

    @Query(
        "UPDATE lyric_versions SET displayName = :displayName " +
            "WHERE trackId = :trackId AND versionUuid = :versionUuid",
    )
    suspend fun updateLyricVersionDisplayName(
        trackId: Long,
        versionUuid: String,
        displayName: String,
    ): Int

    @Query(
        "UPDATE lyric_versions SET fileName = :fileName, primaryLanguage = :primaryLanguage, " +
            "isMixedLanguage = :isMixedLanguage, splitRule = :splitRule, " +
            "separator = :separator, contentFingerprint = :contentFingerprint, " +
            "createdAt = :createdAt WHERE trackId = :trackId AND versionUuid = :versionUuid",
    )
    suspend fun adoptLyricVersionContent(
        trackId: Long,
        versionUuid: String,
        fileName: String?,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
        splitRule: String,
        separator: String?,
        contentFingerprint: String?,
        createdAt: Long,
    ): Int

    /**
     * The single transaction that applies a confirmed preview.
     *
     * Conflicts are rechecked against a fresh library snapshot inside the
     * transaction, so a stale preview can never partially merge or replace a
     * conflicting package. MERGE keeps local labels, active choice, visibility
     * and conflicting learner data; REPLACE adopts the imported labels,
     * choices, visibility and mutable fields through UPDATE statements on the
     * same local rows (never SQLite REPLACE). Other local versions and clips
     * are never deleted, and the Song row's recording is never replaced: a
     * lyrics-only merge/restore keeps the local media source and matching
     * duration on existing Songs.
     *
     * [audioLocators] maps a track UUID to the app-private locator of the
     * verified archive entry after it was copied out; a track without one keeps
     * its original (non-portable) locator and gets an explicit relink state.
     * [relinkReasons] supplies the learner-facing reason for that state.
     *
     * [occurrenceChoices] holds the learner's explicit decisions for previewed
     * conflicting lyric positions, keyed by [OccurrencePosition.label]. Every
     * conflicting position without an entry keeps the local link, so neither
     * MERGE nor REPLACE silently replaces a manual choice.
     */
    @Transaction
    suspend fun applyImport(
        snapshot: MigrationImportSnapshot,
        mode: MigrationImportMode,
        audioLocators: Map<String, String>,
        relinkReasons: Map<String, String>,
        expectedActiveVersions: Map<String, String?> = emptyMap(),
        expectedVocabulary: LocalVocabularySnapshot? = null,
        occurrenceChoices: Map<String, MigrationOccurrenceChoice> = emptyMap(),
        pronunciationMediaPaths: Map<String, String> = emptyMap(),
    ): MigrationImportResult {
        val schemaVersion = snapshot.packageValue.manifest.schemaVersion
        val supportsVocabulary = schemaVersion >= MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION
        val hasV4Identity = schemaVersion >= MIGRATION_PACKAGE_SCHEMA_VERSION
        val liveSnapshot = librarySnapshot(includeVocabulary = supportsVocabulary)
        com.lyricautopsy.app.migration.MigrationLexemeExport.rejectionReason(
            com.lyricautopsy.app.migration.MigrationLexemeExportSnapshot(
                lexemes = snapshot.lexemes,
                occurrences = snapshot.occurrences,
                languagePacks = snapshot.languagePacks,
            ),
            schemaVersion,
        )?.let { reason ->
            error("迁移包词条与出现位置无效，导入已取消：$reason")
        }
        if (supportsVocabulary) {
            MigrationVocabularyRestore.validate(snapshot)?.let { reason ->
                error("迁移包词汇与学习设置无效，导入已取消：$reason")
            }
        }
        MigrationImportMerge.blockingRejection(snapshot, liveSnapshot)?.let { reason ->
            error("迁移包与本机内容冲突，导入已取消：$reason")
        }
        // Ticket 24: revalidate portable owners against live local lexemes
        // before any write (preview may have been confirmed after changes).
        MigrationPronunciationTargets.rejectionReason(
            snapshot.pronunciationTargets,
            allowedLexemeUuids = liveSnapshot.lexemeUuids + snapshot.lexemes.map { it.externalUuid },
        )?.let { reason ->
            error("迁移包发音标记与备注无效，导入已取消：$reason")
        }
        MigrationPendingPronunciations.rejectionReason(snapshot.pendingPronunciations)
            ?.let { reason ->
                error("迁移包待补充发音无效，导入已取消：$reason")
            }
        // Ticket 28: revalidate portable pronunciation identities and references
        // inside the transaction before any write (preview may be stale).
        MigrationPronunciationPacks.rejectionReason(snapshot.pronunciationPacks)
            ?.let { reason -> error("迁移包发音包无效，导入已取消：$reason") }
        MigrationPronunciationRecordings.rejectionReason(
            snapshot.pronunciationRecordings,
            allowedPackUuids = snapshot.pronunciationPacks.map { it.packUuid }.toSet(),
        )?.let { reason -> error("迁移包发音录音无效，导入已取消：$reason") }
        MigrationPronunciationLinks.rejectionReason(
            snapshot.pronunciationLinks,
            allowedRecordingUuids = snapshot.pronunciationRecordings.map { it.recordingUuid }.toSet(),
            allowedLexemeUuids = liveSnapshot.lexemeUuids + snapshot.lexemes.map { it.externalUuid },
        )?.let { reason -> error("迁移包发音关联无效，导入已取消：$reason") }
        check(countInvalidPreferredZeroLinks() == 0) {
            "本机发音偏好存在非法的 preferred=0，导入已取消"
        }
        val vocabularyPlan: VocabularyRestorePlan = if (supportsVocabulary) {
            val plan = MigrationVocabularyRestore.plan(snapshot, liveSnapshot.vocabulary, mode)
            if (expectedVocabulary != null) {
                val incoming = MigrationVocabularyRestore.vocabularySnapshotOf(snapshot)
                val expected = MigrationVocabularyRestore.relevantLocalSnapshot(
                    incoming,
                    expectedVocabulary,
                ).normalized()
                val live = MigrationVocabularyRestore.relevantLocalSnapshot(
                    incoming,
                    liveSnapshot.vocabulary,
                ).normalized()
                if (expected != live && plan.hasChanges) {
                    error("词汇或学习设置在预览后已发生变化，导入已取消，请重新预览")
                }
            }
            plan
        } else {
            VocabularyRestorePlan()
        }

        var insertedTracks = 0
        var keptTracks = 0
        for (track in snapshot.tracks) {
            val existingTrack = trackFor(track.externalUuid)
            val trackId: Long
            if (existingTrack != null) {
                keptTracks++
                if (mode == MigrationImportMode.REPLACE) {
                    // The retained local recording owns its duration; only a
                    // Song with no local audio may adopt the imported duration.
                    val durationMs = if (trackHasMediaSources(existingTrack.trackId)) {
                        existingTrack.durationMs
                    } else {
                        track.durationMs
                    }
                    updateTrackContent(
                        uuid = track.externalUuid,
                        title = track.title,
                        artist = track.artist,
                        durationMs = durationMs,
                        primaryLanguage = track.primaryLanguage,
                        isMixedLanguage = track.isMixedLanguage,
                    )
                }
                trackId = existingTrack.trackId
            } else {
                // Insert only the Song row here: versions come from the package
                // (v1 normalized to its LEGACY version) and the state row is
                // inserted after those versions so its composite FK holds.
                trackId = insertTrackRow(
                    TrackEntity(
                        externalUuid = track.externalUuid,
                        title = track.title,
                        artist = track.artist,
                        durationMs = track.durationMs,
                        primaryLanguage = track.primaryLanguage,
                        isMixedLanguage = track.isMixedLanguage,
                        sourceFingerprint = track.sourceFingerprint,
                        createdAt = track.createdAt,
                    ),
                )
                insertedTracks++
            }

            val packageVersions = snapshot.lyricVersions.filter {
                it.trackUuid == track.externalUuid
            }
            for (version in packageVersions) {
                if (version.versionUuid.isBlank()) {
                    error("歌曲 ${track.externalUuid} 的歌词版本缺少 versionUuid，导入已取消")
                }
                val existingVersion = lyricVersionFor(trackId, version.versionUuid)
                if (existingVersion == null) {
                    insertLyricVersion(
                        LyricVersionEntity(
                            versionUuid = version.versionUuid,
                            trackId = trackId,
                            displayName = version.displayName,
                            fileName = version.fileName,
                            primaryLanguage = version.primaryLanguage,
                            isMixedLanguage = version.isMixedLanguage,
                            splitRule = version.splitRule,
                            separator = version.separator,
                            contentFingerprint = version.contentFingerprint,
                            createdAt = version.createdAt,
                        ),
                    )
                } else {
                    val placeholder = existingVersion.splitRule == LEGACY_LYRIC_SPLIT_RULE &&
                        existingVersion.contentFingerprint == null &&
                        lyricLineCountForVersion(trackId, version.versionUuid) == 0 &&
                        !versionSourceExists(version.versionUuid)
                    if (placeholder) {
                        // The deterministic upgrade shell had no lyrics of its
                        // own yet; fill its immutable metadata once.
                        val adopted = adoptLyricVersionContent(
                            trackId = trackId,
                            versionUuid = version.versionUuid,
                            fileName = version.fileName,
                            primaryLanguage = version.primaryLanguage,
                            isMixedLanguage = version.isMixedLanguage,
                            splitRule = version.splitRule,
                            separator = version.separator,
                            contentFingerprint = version.contentFingerprint,
                            createdAt = version.createdAt,
                        )
                        check(adopted == 1) {
                            "歌曲 ${track.externalUuid} 的歌词版本 ${version.versionUuid} 无法补齐，导入已取消"
                        }
                    }
                    if (mode == MigrationImportMode.REPLACE &&
                        existingVersion.displayName != version.displayName
                    ) {
                        // Labels are mutable: MERGE keeps the local label,
                        // REPLACE adopts the imported one on the same row.
                        val renamed = updateLyricVersionDisplayName(
                            trackId = trackId,
                            versionUuid = version.versionUuid,
                            displayName = version.displayName,
                        )
                        check(renamed == 1) {
                            "歌曲 ${track.externalUuid} 的歌词版本 ${version.versionUuid} 标签更新失败，导入已取消"
                        }
                    }
                }
                version.sourceText?.let { sourceText ->
                    if (!versionSourceExists(version.versionUuid)) {
                        insertVersionSourceBytes(
                            versionUuid = version.versionUuid,
                            sourceBytes = sourceText.toByteArray(Charsets.UTF_8),
                        )
                    }
                }
            }

            val packageLines = snapshot.lyricLines.filter { it.trackUuid == track.externalUuid }
            for ((lineVersionUuid, linesForVersion) in packageLines.groupBy { it.versionUuid }) {
                if (lyricVersionFor(trackId, lineVersionUuid) == null) {
                    error(
                        "歌词行引用的歌词版本 ${track.externalUuid}/$lineVersionUuid 无法解析，导入已取消",
                    )
                }
                if (lyricLineCountForVersion(trackId, lineVersionUuid) != 0) continue
                insertLyricLines(
                    linesForVersion.map { line ->
                        LyricLineEntity(
                            trackId = trackId,
                            versionUuid = lineVersionUuid,
                            lineOrder = line.lineOrder,
                            rawStartTimeMs = line.rawStartTimeMs,
                            rawEndTimeMs = line.rawEndTimeMs,
                            rawLineNumber = line.rawLineNumber,
                            rawText = line.rawText,
                            startTimeMs = line.startTimeMs,
                            endTimeMs = line.endTimeMs,
                            timingSource = line.timingSource,
                            normalizedText = line.normalizedText,
                            language = line.language,
                            inlineTimingMs = line.inlineTimingMs,
                            validityState = line.validityState,
                            // The exporter's stable key is copied, never re-derived:
                            // occurrences and Grammar Packs already address it.
                            lineKey = line.lineKey,
                            translationText = line.translationText,
                            translationRow = line.translationRow,
                            inlineRangesJson = line.inlineRangesJson,
                        )
                    },
                )
            }

            if (existingTrack == null) {
                val locator = audioLocators[track.externalUuid]
                insertMediaSources(
                    track.mediaSources.map { source ->
                        MediaSourceEntity(
                            trackId = trackId,
                            sourceKind = if (locator != null) MediaSourceKind.LOCAL_FILE.storageKey else source.sourceKind,
                            locator = locator ?: source.locator.value,
                            healthState = if (locator != null) {
                                MediaHealthState.HEALTHY.storageKey
                            } else {
                                MediaHealthState.STALE_PERMISSION.storageKey
                            },
                            permissionState = if (locator != null) {
                                com.lyricautopsy.app.library.APP_PRIVATE_PERMISSION
                            } else {
                                "RELINK_REQUIRED"
                            },
                            permissionDetail = if (locator != null) {
                                null
                            } else {
                                relinkReasons[track.externalUuid] ?: "迁移后需要重新关联音频"
                            },
                            createdAt = source.createdAt,
                        )
                    },
                )
            }

            // The Song always has exactly one state row pointing at one of its
            // owned versions. MERGE keeps an existing active choice; a new Song
            // and REPLACE adopt the package's choice and visibility.
            val existingState = stateFor(trackId)
            if (existingTrack != null && existingState == null) {
                error("歌曲 ${track.externalUuid} 缺少歌词状态，导入已取消")
            }
            if (mode == MigrationImportMode.REPLACE &&
                expectedActiveVersions.containsKey(track.externalUuid) &&
                expectedActiveVersions[track.externalUuid] != existingState?.activeVersionUuid
            ) {
                error("歌曲 ${track.externalUuid} 的当前歌词选择已变化，导入已取消")
            }
            val activeTarget = when {
                existingState == null -> track.activeVersionUuid
                mode == MigrationImportMode.REPLACE -> {
                    val activation = restoreSelection(
                        trackId = trackId,
                        expectedActiveVersionUuid = existingState.activeVersionUuid,
                        nextVersionUuid = track.activeVersionUuid,
                        showTranslations = track.showTranslations,
                    )
                    check(activation == LyricVersionActivationResult.SWITCHED ||
                        activation == LyricVersionActivationResult.UNCHANGED
                    ) { "歌曲 ${track.externalUuid} 的当前歌词选择已变化或目标无效，导入已取消" }
                    track.activeVersionUuid
                }
                else -> existingState.activeVersionUuid
            }
            if (existingState == null) {
                insertTrackLyricState(
                    TrackLyricStateEntity(
                        trackId = trackId,
                        activeVersionUuid = activeTarget,
                        showTranslations = track.showTranslations,
                    ),
                )
            }
            if (existingState == null) {
                val activeVersion = lyricVersionFor(trackId, activeTarget)
                    ?: error(
                        "歌曲 ${track.externalUuid} 的 activeVersionUuid $activeTarget 无法解析，导入已取消",
                    )
                val projected = updateLanguageProjection(
                    trackId = trackId,
                    primaryLanguage = activeVersion.primaryLanguage,
                    isMixedLanguage = activeVersion.isMixedLanguage,
                )
                check(projected == 1) { "歌曲 ${track.externalUuid} 的语言投影更新失败，导入已取消" }
            }
        }

        var insertedLexemes = 0
        var keptLexemes = 0
        val packageDefaultByGroup = LinkedHashMap<Pair<String, String>, String>()
        snapshot.lexemes.forEach { lexeme ->
            if (lexeme.recognitionDefault == 1) {
                packageDefaultByGroup[lexeme.language to lexeme.normalizedForm] = lexeme.externalUuid
            }
        }
        val localLexemesByGroupBefore = LinkedHashMap<Pair<String, String>, List<LexemeEntity>>()
        snapshot.lexemes
            .map { it.language to it.normalizedForm }
            .distinct()
            .forEach { group ->
                localLexemesByGroupBefore[group] = lexemesForHeadword(group.first, group.second)
            }
        if (mode == MigrationImportMode.REPLACE) {
            // Clear old markers first so an imported default can be written
            // without violating the one-default-per-group unique index.
            for (group in localLexemesByGroupBefore.keys) {
                clearRecognitionDefaultsForHeadword(group.first, group.second)
            }
        }
        for (lexeme in snapshot.lexemes) {
            val group = lexeme.language to lexeme.normalizedForm
            val localBefore = localLexemesByGroupBefore[group].orEmpty()
            val existing = lexemeIdFor(lexeme.externalUuid)
            if (existing != null) {
                keptLexemes++
                if (mode == MigrationImportMode.REPLACE) {
                    updateLexemeContent(
                        uuid = lexeme.externalUuid,
                        displayForm = lexeme.displayForm,
                        partOfSpeech = lexeme.partOfSpeech,
                        ipa = lexeme.ipa,
                        reading = lexeme.reading,
                        baseMeaning = lexeme.baseMeaning,
                        meaningSource = lexeme.meaningSource,
                    )
                    if (hasV4Identity) {
                        updateLexemeV4Fields(
                            uuid = lexeme.externalUuid,
                            learnerCreated = lexeme.learnerCreated,
                            recallCue = lexeme.recallCue,
                        )
                    }
                } else if (hasV4Identity) {
                    val current = lexemeFor(lexeme.externalUuid)
                        ?: error("词条 ${lexeme.externalUuid} 无法读取，导入已取消")
                    val mergedLearnerCreated = current.learnerCreated || lexeme.learnerCreated
                    val mergedRecallCue = current.recallCue ?: lexeme.recallCue
                    if (mergedLearnerCreated != current.learnerCreated ||
                        mergedRecallCue != current.recallCue
                    ) {
                        updateLexemeV4Fields(
                            uuid = lexeme.externalUuid,
                            learnerCreated = mergedLearnerCreated,
                            recallCue = mergedRecallCue,
                        )
                    }
                }
                continue
            }
            val marker = when {
                lexeme.recognitionDefault != 1 -> null
                mode == MigrationImportMode.REPLACE -> 1
                localBefore.isEmpty() -> 1
                else -> null
            }
            insertLexeme(
                LexemeEntity(
                    externalUuid = lexeme.externalUuid,
                    language = lexeme.language,
                    normalizedForm = lexeme.normalizedForm,
                    displayForm = lexeme.displayForm,
                    partOfSpeech = lexeme.partOfSpeech,
                    ipa = lexeme.ipa,
                    reading = lexeme.reading,
                    baseMeaning = lexeme.baseMeaning,
                    meaningSource = lexeme.meaningSource,
                    createdAt = lexeme.createdAt,
                    learnerCreated = if (hasV4Identity) lexeme.learnerCreated else false,
                    recallCue = if (hasV4Identity) lexeme.recallCue else null,
                    recognitionDefault = marker,
                ),
            )
            insertedLexemes++
        }
        if (mode == MigrationImportMode.REPLACE) {
            for (group in localLexemesByGroupBefore.keys) {
                val defaultUuid = packageDefaultByGroup[group] ?: continue
                val defaultLexemeId = lexemeIdFor(defaultUuid)
                    ?: error("备份中声明为识别默认的词条 $defaultUuid 无法解析，导入已取消")
                val updated = setRecognitionDefault(defaultLexemeId)
                check(updated == 1) {
                    "词条 $defaultUuid 的识别默认标记更新失败，导入已取消"
                }
            }
        }
        check(recognitionDefaultViolations().isEmpty()) {
            "识别默认约束校验失败，导入已取消"
        }

        // A pre-existing same-range collision is a protected legacy position:
        // the package may not slip a new ordinary row into it, because the free
        // legacy slot would otherwise let an ordinary write borrow the legacy
        // exception. The position stays as it is and was reported in the preview.
        val restorableOccurrences = snapshot.occurrences.filter { occurrence ->
            OccurrencePosition(
                trackUuid = occurrence.trackUuid,
                versionUuid = occurrence.versionUuid,
                lineKey = occurrence.lineKey,
                utf16Start = occurrence.utf16Start,
                utf16End = occurrence.utf16End,
            ) !in liveSnapshot.occurrenceCollisionPositions
        }
        val occurrenceEntities = restorableOccurrences.map { occurrence ->
            val lexemeId = lexemeIdFor(occurrence.lexemeUuid)
                ?: error("出现位置引用的词条 ${occurrence.lexemeUuid} 无法解析，导入已取消")
            val trackId = trackIdFor(occurrence.trackUuid)
                ?: error("出现位置引用的歌曲 ${occurrence.trackUuid} 无法解析，导入已取消")
            val lineId = lineIdForVersion(
                trackId = trackId,
                versionUuid = occurrence.versionUuid,
                lineKey = occurrence.lineKey,
            ) ?: error(
                "出现位置引用的歌词行 ${occurrence.trackUuid}/${occurrence.versionUuid}/" +
                    "${occurrence.lineKey} 无法解析，导入已取消",
            )
            OccurrenceEntity(
                lexemeId = lexemeId,
                lyricLineId = lineId,
                language = occurrence.language,
                surface = occurrence.surface,
                utf16Start = occurrence.utf16Start,
                utf16End = occurrence.utf16End,
                contextualMeaning = occurrence.contextualMeaning,
                provenance = occurrence.provenance,
                createdAt = occurrence.createdAt,
                manuallyAssigned = occurrence.manuallyAssigned,
            )
        }
        val insertedOccurrenceIds = insertOccurrences(occurrenceEntities)
        if (mode == MigrationImportMode.REPLACE) {
            restorableOccurrences.forEachIndexed { index, occurrence ->
                val entity = occurrenceEntities[index]
                val existingId = occurrenceIdForLexemeLineStart(
                    lexemeId = entity.lexemeId,
                    lineId = entity.lyricLineId,
                    start = entity.utf16Start,
                ) ?: return@forEachIndexed
                updateOccurrenceContent(
                    id = existingId,
                    contextualMeaning = occurrence.contextualMeaning,
                    provenance = occurrence.provenance,
                )
                if (hasV4Identity) {
                    updateOccurrenceManualAssigned(existingId, occurrence.manuallyAssigned)
                }
            }
        }
        val assignments = resolveOccurrenceAssignments(
            snapshot = snapshot,
            live = liveSnapshot,
            choices = occurrenceChoices,
        )

        for (state in snapshot.reviewStates) {
            val lexemeId = lexemeIdFor(state.lexemeUuid)
                ?: error("复习状态引用的词条 ${state.lexemeUuid} 无法解析，导入已取消")
            val hasState = hasReviewState(lexemeId)
            if (mode == MigrationImportMode.REPLACE && hasState) {
                updateReviewState(
                    lexemeId = lexemeId,
                    lastRating = state.lastRating,
                    lastReviewedAt = state.lastReviewedAt,
                    dueAt = state.dueAt,
                    reviewCount = state.reviewCount,
                    updatedAt = state.updatedAt,
                )
            } else if (!hasState) {
                // A retry after a rollback (or an already-imported lexeme) must
                // not fail on the one-row-per-lexeme primary key.
                insertReviewState(
                    ReviewStateEntity(
                        lexemeId = lexemeId,
                        lastRating = state.lastRating,
                        lastReviewedAt = state.lastReviewedAt,
                        dueAt = state.dueAt,
                        reviewCount = state.reviewCount,
                        updatedAt = state.updatedAt,
                    ),
                )
            }
        }
        val eventEntities = snapshot.reviewEvents.map { event ->
            val lexemeId = lexemeIdFor(event.lexemeUuid)
                ?: error("复习事件引用的词条 ${event.lexemeUuid} 无法解析，导入已取消")
            ReviewEventEntity(
                externalUuid = event.externalUuid,
                lexemeId = lexemeId,
                initialRating = event.initialRating,
                finalRating = event.finalRating,
                wasRerated = event.wasRerated,
                detailOpened = event.detailOpened,
                occurredAt = event.occurredAt,
                responseTimeMs = event.responseTimeMs,
                schedulerVersion = event.schedulerVersion,
            )
        }
        val insertedEventIds = insertReviewEvents(eventEntities)

        for (entry in snapshot.userContent) {
            applyUserContent(entry, mode)
        }
        for (pack in snapshot.grammarPacks) {
            applyGrammarPack(pack, mode)
        }
        applyUnboundGrammarMarkers(snapshot.unboundGrammarMarkers)
        applyPracticeClips(snapshot.practiceClips)
        for (pack in snapshot.languagePacks) {
            applyLanguagePack(pack, mode)
        }
        if (vocabularyPlan.hasChanges) {
            applyVocabularyPlan(vocabularyPlan)
        }
        applyPronunciationTargetsForImport(snapshot, mode)
        applyPendingPronunciationsForImport(snapshot, mode)
        val usedPronunciationMediaPaths = applyPronunciationMediaForImport(
            snapshot,
            mode,
            pronunciationMediaPaths,
        )
        check(countInvalidPreferredZeroLinks() == 0) {
            "导入后发音偏好出现非法的 preferred=0，已回滚"
        }

        return MigrationImportResult(
            mode = mode,
            insertedTracks = insertedTracks,
            keptTracks = keptTracks,
            insertedLexemes = insertedLexemes,
            keptLexemes = keptLexemes,
            insertedOccurrences = insertedOccurrenceIds.count { it != -1L },
            insertedEvents = insertedEventIds.count { it != -1L },
            relinkTracks = snapshot.tracks.count {
                audioLocators[it.externalUuid] == null && it.mediaSources.isNotEmpty()
            },
            keptLocalAssignments = assignments.first,
            adoptedBackupAssignments = assignments.second,
            usedPronunciationMediaPaths = usedPronunciationMediaPaths,
        )
    }

    /**
     * Ticket 10: resolves every previewed conflicting lyric position. The
     * portable position is resolved first; the local link is kept unless the
     * learner explicitly chose the backup, in which case the surviving row is
     * updated in place so one link, the chosen manual status and the practice
     * clip's playable range survive. A position whose live state no longer
     * matches the preview aborts the whole transaction.
     */
    private suspend fun resolveOccurrenceAssignments(
        snapshot: MigrationImportSnapshot,
        live: MigrationImportLibrarySnapshot,
        choices: Map<String, MigrationOccurrenceChoice>,
    ): Pair<Int, Int> {
        var keptLocal = 0
        var adoptedBackup = 0
        for (assignment in MigrationImportMerge.occurrenceAssignments(snapshot, live)) {
            val position = assignment.position
            val choice = choices[position.label()] ?: assignment.defaultChoice
            if (choice != MigrationOccurrenceChoice.USE_BACKUP) {
                keptLocal++
                continue
            }
            val backup = snapshot.occurrences.firstOrNull { occurrence ->
                occurrence.trackUuid == position.trackUuid &&
                    occurrence.versionUuid == position.versionUuid &&
                    occurrence.lineKey == position.lineKey &&
                    occurrence.utf16Start == position.utf16Start &&
                    occurrence.utf16End == position.utf16End
            } ?: error("歌词位置 ${position.label()} 在备份中不存在，导入已取消")
            val trackId = trackIdFor(position.trackUuid)
                ?: error("歌词位置引用的歌曲 ${position.trackUuid} 无法解析，导入已取消")
            val lineId = lineIdForVersion(trackId, position.versionUuid, position.lineKey)
                ?: error("歌词位置引用的歌词行 ${position.label()} 无法解析，导入已取消")
            val rows = occurrenceRowsAtSpan(lineId, position.utf16Start, position.utf16End)
            if (rows.size != 1 || rows.single().legacySpanSlot != 0L) {
                error("歌词位置 ${position.label()} 已变化，导入已取消，请重新预览")
            }
            val row = rows.single()
            if (row.lexemeUuid != assignment.localLexemeUuid ||
                row.manuallyAssigned != assignment.localManuallyAssigned
            ) {
                error("歌词位置 ${position.label()} 的关联已变化，导入已取消，请重新预览")
            }
            val backupLexemeId = lexemeIdFor(assignment.backupLexemeUuid)
                ?: error("歌词位置引用的词条 ${assignment.backupLexemeUuid} 无法解析，导入已取消")
            val updated = adoptBackupOccurrenceAssignment(
                occurrenceId = row.occurrenceId,
                expectedLexemeId = row.lexemeId,
                expectedManual = row.manuallyAssigned,
                start = position.utf16Start,
                end = position.utf16End,
                lexemeId = backupLexemeId,
                manuallyAssigned = backup.manuallyAssigned,
                contextualMeaning = backup.contextualMeaning,
                provenance = backup.provenance,
            )
            check(updated == 1) {
                "歌词位置 ${position.label()} 的关联已变化，导入已取消，请重新预览"
            }
            adoptedBackup++
        }
        return keptLocal to adoptedBackup
    }

    /**
     * Ticket 22: applies the pure v3 vocabulary plan inside the restore
     * transaction. Groups are written before members, dictionary revisions bump
     * only when the language dictionary actually changed, and represented
     * preferences are written after every package lexeme has been resolved.
     */
    /**
     * Ticket 24: restores only flag/note metadata onto exact owners. MERGE
     * upserts backup-mentioned owners and never touches unmentioned local
     * targets; REPLACE also resets flag/note on unmentioned local targets while
     * keeping target rows (and therefore links/stars) intact. An absent section
     * leaves all local flag/note state untouched in both modes.
     */
    private suspend fun applyPronunciationTargetsForImport(
        snapshot: MigrationImportSnapshot,
        mode: MigrationImportMode,
    ) {
        if (snapshot.packageValue.sections[MigrationSections.PRONUNCIATION_TARGETS] == null) return
        val mentionedTargetIds = mutableSetOf<Long>()
        for (row in snapshot.pronunciationTargets) {
            val lexemeUuid = row.lexemeExternalUuid
            val existing = if (lexemeUuid != null) {
                val localLexemeId = lexemeIdFor(lexemeUuid)
                    ?: error("发音标记引用的词条 $lexemeUuid 无法解析，导入已取消")
                pronunciationTargetForLexemeForImport(localLexemeId)
            } else {
                pronunciationTargetForDictionaryForImport(
                    language = row.language,
                    normalizedForm = row.normalizedForm,
                    dictionarySource = requireNotNull(row.dictionarySource),
                )
            }
            if (existing != null) {
                mentionedTargetIds += existing.id
                if (existing.flagged != row.flagged || existing.readingNote != row.readingNote) {
                    updatePronunciationTargetFlagAndNoteForImport(
                        existing.id,
                        row.flagged,
                        row.readingNote,
                    )
                }
            } else if (row.flagged || row.readingNote != null) {
                val localLexemeId = if (lexemeUuid != null) lexemeIdFor(lexemeUuid) else null
                val newId = insertPronunciationTargetForImport(
                    PronunciationTargetEntity(
                        lexemeId = localLexemeId,
                        dictionarySource = if (localLexemeId == null) row.dictionarySource else null,
                        language = row.language,
                        normalizedForm = row.normalizedForm,
                        displayForm = row.displayForm,
                        flagged = row.flagged,
                        readingNote = row.readingNote,
                    ),
                )
                mentionedTargetIds += newId
            }
        }
        if (mode == MigrationImportMode.REPLACE) {
            for (local in allPronunciationTargetRowsForImport()) {
                if (local.id !in mentionedTargetIds && (local.flagged || local.readingNote != null)) {
                    updatePronunciationTargetFlagAndNoteForImport(local.id, false, null)
                }
            }
        }
    }

    /**
     * Ticket 26: restores pending requests by their own `requestUuid`.
     * - Absent section touches nothing in either mode.
     * - MERGE inserts only unseen `requestUuid`s and never modifies or deletes
     *   an existing local row (repeat restore is idempotent and local newer
     *   requests survive). Unmentioned local rows are never removed on MERGE.
     * - REPLACE replaces the represented section: backup rows are upserted by
     *   `requestUuid` and local rows unmentioned in the backup are deleted.
     * - Optional `lexemeExternalUuid` resolves to local `lexemeId` only when
     *   that lexeme exists; otherwise `NULL` is stored and no lexeme is created.
     *   `trackExternalUuid` is never checked against `tracks`.
     */
    private suspend fun applyPendingPronunciationsForImport(
        snapshot: MigrationImportSnapshot,
        mode: MigrationImportMode,
    ) {
        if (snapshot.packageValue.sections[MigrationSections.PENDING_PRONUNCIATIONS] == null) return
        val mentioned = HashSet<String>()
        for (row in snapshot.pendingPronunciations) {
            mentioned += row.requestUuid
            val resolvedLexemeId = row.lexemeExternalUuid?.let { uuid -> lexemeIdFor(uuid) }
            val entity = PendingPronunciationEntity(
                requestUuid = row.requestUuid,
                language = row.language,
                selectedText = row.selectedText,
                lexemeId = resolvedLexemeId,
                trackExternalUuid = row.trackExternalUuid,
                versionUuid = row.versionUuid,
                lineKey = row.lineKey,
                contextText = row.contextText,
                createdAt = row.createdAt,
            )
            if (mode == MigrationImportMode.REPLACE) {
                upsertPendingPronunciationForImport(entity)
            } else if (pendingPronunciationForImport(row.requestUuid) == null) {
                insertPendingPronunciationForImport(entity)
            }
        }
        if (mode == MigrationImportMode.REPLACE) {
            val unmentioned = allPendingPronunciationUuidsForImport().filterNot { it in mentioned }
            for (chunk in unmentioned.chunked(500)) {
                deletePendingPronunciationsByUuidsForImport(chunk)
            }
        }
    }

    /**
     * Ticket 28: reconciles portable packs, recordings and links by stable
     * identity before writing links. Local integer ids are resolved fresh;
     * existing local media files are preserved on MERGE, and omitted media
     * always leaves `relativePath = NULL` instead of inventing a playable path.
     *
     * Absent sections are no-ops in both modes. REPLACE prunes unmentioned
     * links, recordings and packs but never deletes `pronunciation_targets`
     * rows (so flags, notes and their ids survive).
     */
    private suspend fun applyPronunciationMediaForImport(
        snapshot: MigrationImportSnapshot,
        mode: MigrationImportMode,
        stagedPaths: Map<String, String>,
    ): Set<String> {
        val sections = snapshot.packageValue.sections
        val hasPacks = sections[MigrationSections.PRONUNCIATION_PACKS] != null
        val hasRecordings = sections[MigrationSections.PRONUNCIATION_RECORDINGS] != null
        val hasLinks = sections[MigrationSections.PRONUNCIATION_LINKS] != null
        if (!hasPacks && !hasRecordings && !hasLinks) return emptySet()

        val usedPaths = LinkedHashSet<String>()
        val packUuidMap = LinkedHashMap<String, String>()
        val mentionedPacks = mutableSetOf<String>()
        if (hasPacks) {
            for (row in snapshot.pronunciationPacks) {
                val existing = pronunciationPackByUuidForImport(row.packUuid)
                    ?: row.packageId?.let { pronunciationPackByIdentityForImport(row.language, it) }
                if (existing != null) {
                    packUuidMap[row.packUuid] = existing.packUuid
                    mentionedPacks += existing.packUuid
                    if (mode == MigrationImportMode.REPLACE) {
                        updatePronunciationPackForImport(
                            existing.copy(
                                version = row.version,
                                displayName = row.displayName,
                                enabled = row.enabled,
                                priority = row.priority,
                            ),
                        )
                    }
                } else {
                    val generation = stagedPaths.entries
                        .firstOrNull { (uuid, path) ->
                            path.startsWith("packs/${row.language}/") &&
                                snapshot.pronunciationRecordings.any { rec ->
                                    rec.recordingUuid == uuid && rec.packUuid == row.packUuid
                                }
                        }?.value?.split('/')?.getOrNull(2)
                    insertPronunciationPackForImport(
                        PronunciationPackEntity(
                            packUuid = row.packUuid,
                            language = row.language,
                            packageId = row.packageId,
                            version = row.version,
                            displayName = row.displayName,
                            enabled = row.enabled,
                            priority = row.priority,
                            generation = generation,
                        ),
                    )
                    packUuidMap[row.packUuid] = row.packUuid
                    mentionedPacks += row.packUuid
                }
            }
        }

        val recordingUuidMap = LinkedHashMap<String, String>()
        val mentionedRecordings = mutableSetOf<String>()
        if (hasRecordings) {
            for (row in snapshot.pronunciationRecordings) {
                val packUuid = row.packUuid?.let { incoming ->
                    packUuidMap[incoming]
                        ?: error("发音录音 ${row.recordingUuid} 引用的发音包 $incoming 无法解析，导入已取消")
                }
                val existing = pronunciationRecordingByUuidForImport(row.recordingUuid)
                    ?: if (packUuid != null && row.sourceId != null) {
                        pronunciationRecordingByPackSourceForImport(packUuid, row.sourceId)
                    } else {
                        null
                    }
                val staged = stagedPaths[row.recordingUuid]
                val resolvedPath = when {
                    existing == null -> staged
                    mode == MigrationImportMode.REPLACE -> staged
                    !existing.relativePath.isNullOrBlank() -> existing.relativePath
                    else -> staged
                }
                if (resolvedPath != null) usedPaths += resolvedPath
                if (existing == null) {
                    insertPronunciationRecordingForImport(
                        PronunciationRecordingEntity(
                            recordingUuid = row.recordingUuid,
                            packUuid = packUuid,
                            sourceId = row.sourceId,
                            normalizedForm = row.normalizedForm,
                            readingKey = row.readingKey,
                            label = row.label,
                            sourceOrder = row.sourceOrder,
                            contentSha256 = row.contentSha256,
                            byteSize = row.byteSize,
                            durationMs = row.durationMs,
                            relativePath = resolvedPath,
                        ),
                    )
                    recordingUuidMap[row.recordingUuid] = row.recordingUuid
                    mentionedRecordings += row.recordingUuid
                } else {
                    recordingUuidMap[row.recordingUuid] = existing.recordingUuid
                    mentionedRecordings += existing.recordingUuid
                    if (mode == MigrationImportMode.REPLACE) {
                        updatePronunciationRecordingForImport(
                            existing.copy(
                                packUuid = packUuid,
                                sourceId = row.sourceId,
                                normalizedForm = row.normalizedForm,
                                readingKey = row.readingKey,
                                label = row.label,
                                sourceOrder = row.sourceOrder,
                                contentSha256 = row.contentSha256,
                                byteSize = row.byteSize,
                                durationMs = row.durationMs,
                                relativePath = resolvedPath,
                            ),
                        )
                    } else if (existing.relativePath == null && resolvedPath != null) {
                        updatePronunciationRecordingForImport(
                            existing.copy(relativePath = resolvedPath),
                        )
                    }
                }
            }
        }

        // REPLACE clears the represented link graph before inserting backup
        // links, so replacing one attachment removes stale links and stars.
        if (mode == MigrationImportMode.REPLACE && hasLinks) {
            deleteAllPronunciationLinksForImport()
        }
        if (hasLinks) {
            for (row in snapshot.pronunciationLinks) {
                val recordingUuid = recordingUuidMap[row.recordingUuid]
                    ?: error("发音关联引用了备份外的录音 ${row.recordingUuid}，导入已取消")
                val targetId = targetIdForPronunciationLinkOwner(row)
                val existing = pronunciationLinkForImport(targetId, recordingUuid)
                if (existing != null) {
                    if (mode == MigrationImportMode.REPLACE) {
                        if (row.preferred == 1) clearAllPreferredForImport(targetId)
                        updatePronunciationLinkForImport(
                            existing.copy(
                                kind = row.kind,
                                customLabel = row.customLabel,
                                sortOrder = row.sortOrder,
                                preferred = row.preferred,
                            ),
                        )
                    }
                } else {
                    var preferred = row.preferred
                    if (preferred == 1 && mode == MigrationImportMode.MERGE &&
                        preferredLinkForTargetForImport(targetId) != null
                    ) {
                        // MERGE keeps the local star by default when a new
                        // incoming link also claims to be preferred.
                        preferred = null
                    }
                    if (preferred == 1) clearAllPreferredForImport(targetId)
                    insertPronunciationLinkForImport(
                        PronunciationLinkEntity(
                            targetId = targetId,
                            recordingUuid = recordingUuid,
                            kind = row.kind,
                            customLabel = row.customLabel,
                            sortOrder = row.sortOrder,
                            preferred = preferred,
                        ),
                    )
                }
            }
        }

        if (mode == MigrationImportMode.REPLACE) {
            if (hasRecordings) {
                val unmentioned = allPronunciationRecordingUuidsForImport()
                    .filterNot { it in mentionedRecordings }
                for (chunk in unmentioned.chunked(500)) {
                    deletePronunciationRecordingsByUuidsForImport(chunk)
                }
            }
            if (hasPacks) {
                val unmentioned = allPronunciationPackUuidsForImport()
                    .filterNot { it in mentionedPacks }
                for (chunk in unmentioned.chunked(500)) {
                    deletePronunciationPacksByUuidsForImport(chunk)
                }
            }
        }
        return usedPaths
    }

    private suspend fun targetIdForPronunciationLinkOwner(row: ExportedPronunciationLink): Long {
        val lexemeUuid = row.lexemeExternalUuid
        val lexemeId = lexemeUuid?.let { lexemeIdFor(it) }
        if (lexemeUuid != null && lexemeId == null) {
            error("发音关联引用的词条 $lexemeUuid 无法解析，导入已取消")
        }
        val existing = if (lexemeId != null) {
            pronunciationTargetForLexemeForImport(lexemeId)
        } else {
            pronunciationTargetForDictionaryForImport(
                language = row.language,
                normalizedForm = row.normalizedForm,
                dictionarySource = requireNotNull(row.dictionarySource),
            )
        }
        if (existing != null) {
            if (existing.displayForm.isBlank()) {
                fillPronunciationTargetDisplayFormForImport(existing.id, row.displayForm)
            }
            return existing.id
        }
        return insertPronunciationTargetForImport(
            PronunciationTargetEntity(
                lexemeId = lexemeId,
                dictionarySource = if (lexemeId == null) row.dictionarySource else null,
                language = row.language,
                normalizedForm = row.normalizedForm,
                displayForm = row.displayForm,
                flagged = false,
                readingNote = null,
            ),
        )
    }

    private suspend fun applyVocabularyPlan(plan: VocabularyRestorePlan) {
        for (languagePlan in plan.languages) {
            val language = languagePlan.language
            if (languagePlan.replaceGroupSnapshot) {
                deleteVocabularyMembershipsForLanguage(language)
                deleteVocabularyGroupsForLanguage(language)
            }
            for (group in languagePlan.groupsToInsert) {
                insertVocabularyGroupIfAbsent(
                    language = language,
                    groupKey = group.groupKey,
                    displayName = group.displayName,
                    selected = group.selected,
                )
            }
            languagePlan.membershipsToInsert
                .map { VocabularyMembershipEntity(it.language, it.groupKey, it.normalizedForm) }
                .chunked(200)
                .forEach { chunk -> insertVocabularyMemberships(chunk) }

            when (val dictionary = languagePlan.dictionary) {
                VocabularyDictionaryRestoreAction.None -> Unit
                is VocabularyDictionaryRestoreAction.AddEntries -> writeVocabularyEntries(
                    language = language,
                    entries = dictionary.entries,
                )
                is VocabularyDictionaryRestoreAction.ReplaceEntries -> {
                    deleteVocabularyEntriesForLanguage(language)
                    writeVocabularyEntries(language = language, entries = dictionary.entries)
                }
            }

            languagePlan.scopeModeToSet?.let { scopeMode ->
                insertVocabularyStateIfAbsent(language, scopeMode)
                val updated = updateVocabularyScopeMode(language, scopeMode)
                check(updated == 1) { "语言 $language 的学习范围更新失败，导入已取消" }
            }
            if (languagePlan.bumpDictionaryRevision) {
                ensureVocabularyState(language)
                val bumped = bumpVocabularyDictionaryRevision(language)
                check(bumped == 1) { "语言 $language 的词典版本号更新失败，导入已取消" }
            }
        }
        for (action in plan.preferences) {
            applyStudyPreference(action)
        }
    }

    private suspend fun writeVocabularyEntries(
        language: String,
        entries: List<ExportedVocabularyEntry>,
    ) {
        if (entries.isEmpty()) return
        entries
            .map { entry ->
                VocabularyEntryEntity(
                    language = entry.language,
                    normalizedForm = entry.normalizedForm,
                    displayForm = entry.displayForm,
                    searchKey = vocabularySearchKey(entry.language, entry.displayForm),
                )
            }
            .chunked(200)
            .forEach { chunk -> insertVocabularyEntries(chunk) }
        entries
            .flatMap { entry ->
                entry.senses.mapIndexed { index, sense ->
                    VocabularySenseEntity(
                        language = entry.language,
                        normalizedForm = entry.normalizedForm,
                        senseOrder = index,
                        partOfSpeech = sense.partOfSpeech,
                        meaning = sense.meaning,
                        ipa = sense.ipa,
                        reading = sense.reading,
                    )
                }
            }
            .chunked(100)
            .forEach { chunk -> insertVocabularySenses(chunk) }
    }

    private suspend fun applyStudyPreference(action: StudyPreferenceRestoreAction) {
        val lexemeId = lexemeIdFor(action.lexemeUuid)
            ?: error("学习偏好引用的词条 ${action.lexemeUuid} 无法解析，导入已取消")
        if (action.preference == StudyPreference.FOLLOW.storageKey) {
            deleteStudyPreferenceRow(lexemeId)
        } else {
            upsertStudyPreferenceRow(lexemeId, action.preference)
        }
    }

    /** One pack per track version; REPLACE swaps its lines and points in the same transaction. */
    private suspend fun applyGrammarPack(pack: ExportedGrammarPack, mode: MigrationImportMode) {
        val uuid = pack.metadata.trackExternalUuid
        val trackId = trackIdFor(uuid)
            ?: error("Grammar Pack 引用的歌曲 $uuid 无法解析，导入已取消")
        // v1 backups were normalized to versionUuid = Song UUID; v2 packs carry
        // their exact owning version. Never attach a pack to another version.
        val versionUuid = pack.metadata.versionUuid
        lyricVersionFor(trackId, versionUuid)
            ?: error("Grammar Pack 引用的歌曲 $uuid 缺少歌词版本 $versionUuid，导入已取消")
        val existing = packIdForVersion(uuid, versionUuid)
        if (existing != null && mode == MigrationImportMode.MERGE) return
        val metadata = pack.metadata
        val packId = if (existing != null) {
            updateGrammarPack(
                uuid = uuid,
                versionUuid = versionUuid,
                schemaVersion = metadata.schemaVersion,
                source = metadata.source,
                model = metadata.model,
                promptVersion = metadata.promptVersion,
                explanationLanguage = metadata.explanationLanguage,
                lyricsFingerprint = metadata.lyricsFingerprint,
                trackFingerprint = metadata.trackFingerprint,
                primaryLanguage = metadata.primaryLanguage,
                batchIndex = metadata.batchIndex,
                batchTotal = metadata.batchTotal,
                packGeneratedAt = metadata.packGeneratedAt,
                importedAt = metadata.importedAt,
            )
            deleteGrammarPackLines(existing)
            existing
        } else {
            insertGrammarPack(
                GrammarPackEntity(
                    trackExternalUuid = uuid,
                    schemaVersion = metadata.schemaVersion,
                    source = metadata.source,
                    model = metadata.model,
                    promptVersion = metadata.promptVersion,
                    explanationLanguage = metadata.explanationLanguage,
                    lyricsFingerprint = metadata.lyricsFingerprint,
                    trackFingerprint = metadata.trackFingerprint,
                    primaryLanguage = metadata.primaryLanguage,
                    batchIndex = metadata.batchIndex,
                    batchTotal = metadata.batchTotal,
                    packGeneratedAt = metadata.packGeneratedAt,
                    importedAt = metadata.importedAt,
                    versionUuid = versionUuid,
                ),
            )
        }
        for (line in pack.lines) {
            val lineId = insertGrammarLine(
                GrammarPackLineEntity(
                    packId = packId,
                    lineKey = line.lineKey,
                    lineOrder = line.lineOrder,
                    text = line.text,
                    textHash = line.textHash,
                    language = line.language,
                ),
            )
            for (point in line.points) {
                insertGrammarPoint(
                    GrammarPackPointEntity(
                        lineId = lineId,
                        type = point.type,
                        quote = point.quote,
                        explanation = point.explanation,
                        order = point.order,
                        pointKey = point.pointKey,
                    ),
                )
            }
        }
        insertHiddenGrammarPoints(
            pack.hiddenPointKeys.map { hidden ->
                HiddenGrammarPointEntity(
                    trackExternalUuid = uuid,
                    lineKey = hidden.lineKey,
                    pointKey = hidden.pointKey,
                    createdAt = hidden.createdAt.takeIf { it > 0L } ?: metadata.importedAt,
                    versionUuid = versionUuid,
                )
            },
        )
    }

    /**
     * Unbound hidden markers are restored after packs with their own timestamp
     * and exact (track, version) scope. IGNORE keeps a retry idempotent on the
     * unique (track, version, lineKey, pointKey) index.
     */
    private suspend fun applyUnboundGrammarMarkers(
        markers: List<com.lyricautopsy.app.migration.ExportedUnboundGrammarMarker>,
    ) {
        if (markers.isEmpty()) return
        for (marker in markers) {
            val trackId = trackIdFor(marker.trackExternalUuid)
                ?: error("隐藏语法点标记引用的歌曲 ${marker.trackExternalUuid} 无法解析，导入已取消")
            lyricVersionFor(trackId, marker.versionUuid)
                ?: error(
                    "隐藏语法点标记引用的歌词版本 ${marker.trackExternalUuid}/${marker.versionUuid} " +
                        "无法解析，导入已取消",
                )
        }
        insertHiddenGrammarPoints(
            markers.map { marker ->
                HiddenGrammarPointEntity(
                    trackExternalUuid = marker.trackExternalUuid,
                    lineKey = marker.lineKey,
                    pointKey = marker.pointKey,
                    createdAt = marker.createdAt,
                    versionUuid = marker.versionUuid,
                )
            },
        )
    }

    /**
     * Resolves every live clip by its exact version + line key, then its
     * optional Occurrence by Lexeme UUID and occurrence start offset. A clip
     * whose position survives under a different lexeme (a resolved assignment
     * conflict) is remapped to that surviving occurrence before its contents
     * are considered, so one link is kept and the playable range is unchanged.
     * Detached clips keep null live pointers and are never recreated as
     * attached; a detached sourceVersionUuid may cite a deleted version
     * without recreating it. A retry skips already-imported clip UUIDs.
     */
    private suspend fun applyPracticeClips(
        clips: List<com.lyricautopsy.app.migration.ExportedPracticeClip>,
    ) {
        for (clip in clips) {
            val trackId = trackIdFor(clip.trackUuid)
                ?: error("练习片段 ${clip.externalUuid} 引用的歌曲 ${clip.trackUuid} 无法解析，导入已取消")
            if (practiceClipExists(clip.externalUuid)) continue
            val attached = clip.status == MigrationPracticeClipExport.STATUS_ATTACHED
            val lineId: Long?
            val occurrenceId: Long?
            if (attached) {
                val versionUuid = clip.liveLineVersionUuid
                    ?: error("练习片段 ${clip.externalUuid} 缺少 liveLineVersionUuid，导入已取消")
                lineId = lineIdForVersion(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    lineKey = clip.lineKey,
                ) ?: error(
                    "练习片段 ${clip.externalUuid} 引用的歌词行 " +
                        "${clip.trackUuid}/$versionUuid/${clip.lineKey} 无法解析，导入已取消",
                )
                val liveLexeme = clip.liveLexemeUuid
                if (liveLexeme != null) {
                    val lexemeId = lexemeIdFor(liveLexeme)
                        ?: error(
                            "练习片段 ${clip.externalUuid} 引用的词条 $liveLexeme 无法解析，导入已取消",
                        )
                    val start = clip.liveOccurrenceStart
                        ?: error(
                            "练习片段 ${clip.externalUuid} 缺少 liveOccurrenceStart，导入已取消",
                        )
                    occurrenceId = occurrenceIdForLexemeLineStart(
                        lexemeId = lexemeId,
                        lineId = lineId,
                        start = start,
                    ) ?: survivingOccurrenceId(lineId, start) ?: error(
                        "练习片段 ${clip.externalUuid} 引用的出现位置 $liveLexeme@$start 无法解析，导入已取消",
                    )
                } else {
                    occurrenceId = null
                }
            } else {
                lineId = null
                occurrenceId = null
            }
            insertPracticeClip(
                PracticeClipEntity(
                    externalUuid = clip.externalUuid,
                    trackId = trackId,
                    sourceVersionUuid = clip.sourceVersionUuid,
                    lyricLineId = lineId,
                    lineKey = clip.lineKey,
                    lineOrder = clip.lineOrder,
                    contextText = clip.contextText,
                    occurrenceId = occurrenceId,
                    utf16Start = clip.utf16Start,
                    utf16End = clip.utf16End,
                    selectedText = clip.selectedText,
                    name = clip.name,
                    startMs = clip.startMs,
                    endMs = clip.endMs,
                    source = clip.source,
                    estimated = clip.estimated,
                    createdAt = clip.createdAt,
                ),
            )
        }
    }

    /**
     * The single occurrence that survives at a portable position, used only
     * when the backup's live lexeme no longer names it. Ambiguity resolves to
     * null so the caller fails loudly instead of guessing a link.
     */
    private suspend fun survivingOccurrenceId(lineId: Long, start: Int): Long? =
        occurrenceIdsAtStart(lineId, start).singleOrNull()

    /** Dictionary descriptors are portable metadata; asset bytes never travel. */
    private suspend fun applyLanguagePack(pack: ExportedLanguagePack, mode: MigrationImportMode) {
        val existing = languagePackFor(pack.language)
        if (existing == null) {
            insertLanguagePack(
                LanguagePackEntity(
                    language = pack.language,
                    version = pack.version,
                    sizeBytes = pack.sizeBytes,
                    license = pack.license,
                    installationState = pack.installationState,
                    updatedAt = pack.updatedAt,
                ),
            )
        } else if (mode == MigrationImportMode.REPLACE) {
            val updated = updateLanguagePack(
                language = pack.language,
                version = pack.version,
                sizeBytes = pack.sizeBytes,
                license = pack.license,
                installationState = pack.installationState,
                updatedAt = pack.updatedAt,
            )
            check(updated == 1) { "语言包 ${pack.language} 更新失败，导入已取消" }
        }
    }

    /** Learner content never mutates source rows; it is restored into its own tables. */
    private suspend fun applyUserContent(entry: ExportedUserContent, mode: MigrationImportMode) {
        val lexemeId = lexemeIdFor(entry.externalUuid)
            ?: error("用户内容引用的词条 ${entry.externalUuid} 无法解析，导入已取消")
        val hasContent = entry.note != null ||
            entry.familiarity != Familiarity.UNKNOWN.storageKey ||
            entry.hidden || entry.updatedAt != null
        if (hasContent && entry.updatedAt != null) {
            if (!hasUserContent(lexemeId)) {
                insertUserContent(
                    UserLexemeContentEntity(
                        lexemeId = lexemeId,
                        note = entry.note,
                        familiarity = entry.familiarity,
                        hidden = entry.hidden,
                        updatedAt = entry.updatedAt,
                    ),
                )
            } else if (mode == MigrationImportMode.REPLACE) {
                updateUserContent(
                    lexemeId = lexemeId,
                    note = entry.note,
                    familiarity = entry.familiarity,
                    hidden = entry.hidden,
                    updatedAt = entry.updatedAt,
                )
            }
        }

        val links = entry.tags.mapNotNull { name ->
            val tagId = tagIdFor(name) ?: insertTag(
                TagEntity(name = name, createdAt = entry.updatedAt ?: 0L),
            )
            LexemeTagEntity(lexemeId = lexemeId, tagId = tagId)
        }
        insertLexemeTags(links)

        for (override in entry.overrides) {
            val existingId = overrideIdFor(lexemeId, override.field)
            if (existingId == null) {
                insertOverride(
                    UserOverrideEntity(
                        lexemeId = lexemeId,
                        field = override.field,
                        value = override.value,
                        updatedAt = override.updatedAt,
                    ),
                )
            } else if (mode == MigrationImportMode.REPLACE) {
                updateOverride(existingId, override.value, override.updatedAt)
            }
        }
    }
}
