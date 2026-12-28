package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Ticket 06: read/write seam over the imported reference dictionary tables.
 *
 * Writes touch only `vocabulary_entries`, `vocabulary_senses` and
 * `vocabulary_language_state.dictionaryRevision`. Lexemes, occurrences, group
 * memberships, groups, personal content, review states and schedules are never
 * referenced here; the repository wraps every apply in one Room transaction.
 */
@Dao
interface VocabularyDictionaryDao {
    @Query(
        "SELECT * FROM vocabulary_entries " +
            "WHERE language = :language AND normalizedForm = :normalizedForm LIMIT 1",
    )
    suspend fun entry(language: String, normalizedForm: String): VocabularyEntryEntity?

    @Query(
        "SELECT * FROM vocabulary_senses " +
            "WHERE language = :language AND normalizedForm = :normalizedForm " +
            "ORDER BY senseOrder ASC",
    )
    suspend fun senses(language: String, normalizedForm: String): List<VocabularySenseEntity>

    /** Absent state row means revision 0 for dictionary comparison purposes. */
    @Query("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language = :language LIMIT 1")
    suspend fun dictionaryRevision(language: String): Long?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertEntry(entry: VocabularyEntryEntity): Long

    @Query(
        "UPDATE vocabulary_entries SET displayForm = :displayForm, searchKey = :searchKey " +
            "WHERE language = :language AND normalizedForm = :normalizedForm",
    )
    suspend fun updateEntry(
        language: String,
        normalizedForm: String,
        displayForm: String,
        searchKey: String,
    ): Int

    @Query("DELETE FROM vocabulary_senses WHERE language = :language AND normalizedForm = :normalizedForm")
    suspend fun deleteSenses(language: String, normalizedForm: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSenses(senses: List<VocabularySenseEntity>)

    /**
     * Creates the language's state row with the neutral ALL scope only when it
     * is missing; an existing SELECTED/selected-groups row is never rewritten.
     */
    @Query(
        "INSERT OR IGNORE INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) " +
            "VALUES (:language, 'ALL', 0)",
    )
    suspend fun ensureLanguageState(language: String)

    /** Increments once per affected language per committed dictionary change. */
    @Query(
        "UPDATE vocabulary_language_state SET dictionaryRevision = dictionaryRevision + 1 " +
            "WHERE language = :language",
    )
    suspend fun bumpDictionaryRevision(language: String): Int

    @Query("SELECT * FROM vocabulary_entries WHERE language = :language ORDER BY normalizedForm ASC")
    suspend fun entriesForLanguage(language: String): List<VocabularyEntryEntity>

    @Query("SELECT COUNT(*) FROM vocabulary_entries WHERE language = :language")
    suspend fun countEntriesForLanguage(language: String): Int

    /**
     * Ticket 16: stored UTF-8 bytes of this language's imported heads and senses.
     * Used only to estimate the space an imported-dictionary removal releases.
     */
    @Query(
        """
        SELECT
            COALESCE((
                SELECT SUM(
                    LENGTH(CAST(normalizedForm AS BLOB)) +
                    LENGTH(CAST(displayForm AS BLOB)) +
                    LENGTH(CAST(searchKey AS BLOB))
                )
                FROM vocabulary_entries WHERE language = :language
            ), 0)
            +
            COALESCE((
                SELECT SUM(
                    LENGTH(CAST(normalizedForm AS BLOB)) +
                    LENGTH(CAST(COALESCE(partOfSpeech, '') AS BLOB)) +
                    LENGTH(CAST(COALESCE(meaning, '') AS BLOB)) +
                    LENGTH(CAST(COALESCE(ipa, '') AS BLOB)) +
                    LENGTH(CAST(COALESCE(reading, '') AS BLOB))
                )
                FROM vocabulary_senses WHERE language = :language
            ), 0)
        """,
    )
    suspend fun dictionaryTextBytes(language: String): Long

    /**
     * Ticket 11: removes only that language's imported dictionary heads. The
     * foreign-key cascade deletes each head's `vocabulary_senses` rows and
     * nothing else; lexemes, occurrences, groups, memberships, personal
     * content, review states and schedules are never referenced here.
     */
    @Query("DELETE FROM vocabulary_entries WHERE language = :language")
    suspend fun deleteEntriesForLanguage(language: String): Int

    /**
     * Ticket 07: candidate heads whose stored folded `searchKey` matches one of
     * the incoming Japanese folded keys. Used only for uncertain-binding
     * inspection; never as an identity join.
     */
    @Query(
        "SELECT * FROM vocabulary_entries " +
            "WHERE language = :language AND searchKey IN (:searchKeys) " +
            "ORDER BY normalizedForm ASC",
    )
    suspend fun entriesBySearchKeys(
        language: String,
        searchKeys: List<String>,
    ): List<VocabularyEntryEntity>

    @Query(
        "SELECT * FROM vocabulary_senses WHERE language = :language " +
            "ORDER BY normalizedForm ASC, senseOrder ASC",
    )
    suspend fun sensesForLanguage(language: String): List<VocabularySenseEntity>
}
