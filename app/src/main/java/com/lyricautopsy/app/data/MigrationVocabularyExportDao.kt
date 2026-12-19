package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/** One language's persisted scope mode; `dictionaryRevision` is deliberately not read. */
data class MigrationVocabularyLanguageStateRow(
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "scopeMode") val scopeMode: String,
)

/** One imported dictionary head without its derived `searchKey`. */
data class MigrationVocabularyEntryRow(
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "displayForm") val displayForm: String,
)

/** One ordered sense row; `senseOrder` is used only to keep display order. */
data class MigrationVocabularySenseRow(
    @ColumnInfo(name = "language") val language: String,
    @ColumnInfo(name = "normalizedForm") val normalizedForm: String,
    @ColumnInfo(name = "senseOrder") val senseOrder: Int,
    @ColumnInfo(name = "partOfSpeech") val partOfSpeech: String?,
    @ColumnInfo(name = "meaning") val meaning: String?,
    @ColumnInfo(name = "ipa") val ipa: String?,
    @ColumnInfo(name = "reading") val reading: String?,
)

/** One learning record resolved to its stable UUID with its sparse preference row. */
data class MigrationLearningRecordRow(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "preference") val preference: String?,
)

/** One outstanding first recognition pass that has not completed yet. */
data class MigrationPendingExtractionRow(
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "language") val language: String,
)

/** Raw, read-only snapshot of every v3 vocabulary source table. */
data class MigrationVocabularyRawSnapshot(
    val languageStates: List<MigrationVocabularyLanguageStateRow>,
    val groups: List<VocabularyGroupEntity>,
    val memberships: List<VocabularyMembershipEntity>,
    val entries: List<MigrationVocabularyEntryRow>,
    val senses: List<MigrationVocabularySenseRow>,
    val learningRecords: List<MigrationLearningRecordRow>,
    val pendingExtractions: List<MigrationPendingExtractionRow>,
)

/**
 * Ticket 21's dedicated read-only seam over the vocabulary, scope and study
 * preference tables. Every statement is `SELECT` only and [snapshot] runs them
 * in one Room transaction so the exported rows describe one consistent point in
 * time. Local ids, `dictionaryRevision`, `searchKey`, pending jobs and derived
 * lookup overlays are never exported.
 */
@Dao
interface MigrationVocabularyExportDao {
    @Query("SELECT language, scopeMode FROM vocabulary_language_state ORDER BY language ASC")
    suspend fun languageStates(): List<MigrationVocabularyLanguageStateRow>

    @Query(
        "SELECT language, groupKey, displayName, selected FROM vocabulary_groups " +
            "ORDER BY language ASC, groupKey ASC",
    )
    suspend fun groups(): List<VocabularyGroupEntity>

    @Query(
        "SELECT language, groupKey, normalizedForm FROM vocabulary_memberships " +
            "ORDER BY language ASC, groupKey ASC, normalizedForm ASC",
    )
    suspend fun memberships(): List<VocabularyMembershipEntity>

    @Query(
        "SELECT language, normalizedForm, displayForm FROM vocabulary_entries " +
            "ORDER BY language ASC, normalizedForm ASC",
    )
    suspend fun entries(): List<MigrationVocabularyEntryRow>

    @Query(
        "SELECT language, normalizedForm, senseOrder, partOfSpeech, meaning, ipa, reading " +
            "FROM vocabulary_senses " +
            "ORDER BY language ASC, normalizedForm ASC, senseOrder ASC",
    )
    suspend fun senses(): List<MigrationVocabularySenseRow>

    @Query(
        "SELECT l.externalUuid AS externalUuid, p.preference AS preference " +
            "FROM lexemes l LEFT JOIN lexeme_study_preferences p ON p.lexemeId = l.id " +
            "ORDER BY l.externalUuid ASC",
    )
    suspend fun learningRecords(): List<MigrationLearningRecordRow>

    @Query(
        "SELECT versionUuid, language FROM pending_lexeme_extractions " +
            "ORDER BY versionUuid ASC, language ASC",
    )
    suspend fun pendingExtractions(): List<MigrationPendingExtractionRow>

    @Transaction
    suspend fun snapshot(): MigrationVocabularyRawSnapshot = MigrationVocabularyRawSnapshot(
        languageStates = languageStates(),
        groups = groups(),
        memberships = memberships(),
        entries = entries(),
        senses = senses(),
        learningRecords = learningRecords(),
        pendingExtractions = pendingExtractions(),
    )
}
