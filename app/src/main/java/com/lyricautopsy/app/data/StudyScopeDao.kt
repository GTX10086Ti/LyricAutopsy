package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Query
import com.lyricautopsy.app.study.LexemeGroupMembership
import com.lyricautopsy.app.study.ScopeGroupRow
import com.lyricautopsy.app.study.ScopeMembershipRow
import com.lyricautopsy.app.study.StudyProjection
import com.lyricautopsy.app.study.StudyScopeRow
import kotlinx.coroutines.flow.Flow

/**
 * Ticket 13 · Database guide §1 and §4
 *
 * Read/write seam for the learning scope and the shared study projection.
 * Queries reuse the exact `study-projection.sql` expression compiled into
 * [StudyProjection] constants, bound to one epoch-millisecond `:now` per
 * snapshot. Writes touch only `vocabulary_language_state.scopeMode` and
 * `vocabulary_groups.selected` (plus creating a preset group definition on
 * first selection); `dictionaryRevision`, lexemes, memberships, preferences and
 * review states are never modified here.
 */
@Dao
interface StudyScopeDao {
    @Query(StudyProjection.SCOPE_ROWS)
    fun observeScopeRows(
        languages: List<String>,
        now: Long,
    ): Flow<List<StudyScopeRow>>

    @Query(StudyProjection.SCOPE_ROW_FOR_LEXEME)
    fun observeLexemeScope(
        lexemeId: Long,
        now: Long,
    ): Flow<StudyScopeRow?>

    @Query(StudyProjection.SAVED_SCOPE_COUNT)
    suspend fun savedScopeCount(language: String): Int

    @Query(StudyProjection.PROPOSED_SCOPE_COUNT)
    suspend fun proposedScopeCount(
        language: String,
        mode: String,
        selectedCount: Int,
        selectedKeys: List<String>,
    ): Int

    /**
     * Scope group rows: encountered matches count only learning records in this
     * language (before individual exceptions); [ScopeGroupRow.memberCount]
     * keeps the management count including unmatched heads.
     */
    @Query(
        "SELECT g.groupKey AS groupKey, g.displayName AS displayName, g.selected AS selected, " +
            "(SELECT COUNT(*) FROM vocabulary_memberships m " +
            "WHERE m.language = g.language AND m.groupKey = g.groupKey) AS memberCount, " +
            "(SELECT COUNT(*) FROM vocabulary_memberships m " +
            "JOIN lexemes l ON l.language = m.language AND l.normalizedForm = m.normalizedForm " +
            "WHERE m.language = g.language AND m.groupKey = g.groupKey) AS encounteredCount " +
            "FROM vocabulary_groups g " +
            "WHERE g.language = :language ORDER BY g.groupKey ASC",
    )
    suspend fun scopeGroups(language: String): List<ScopeGroupRow>

    @Query("SELECT * FROM vocabulary_groups WHERE language = :language ORDER BY groupKey ASC")
    suspend fun groupsForLanguage(language: String): List<VocabularyGroupEntity>

    @Query(
        "SELECT groupKey AS groupKey, normalizedForm AS normalizedForm FROM vocabulary_memberships " +
            "WHERE language = :language ORDER BY groupKey ASC, normalizedForm ASC",
    )
    suspend fun membershipsForLanguage(language: String): List<ScopeMembershipRow>

    @Query("SELECT scopeMode FROM vocabulary_language_state WHERE language = :language LIMIT 1")
    suspend fun scopeModeFor(language: String): String?

    @Query(
        "INSERT OR IGNORE INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) " +
            "VALUES (:language, 'ALL', 0)",
    )
    suspend fun ensureLanguageState(language: String)

    /** Updates only the scope mode; `dictionaryRevision` stays untouched. */
    @Query("UPDATE vocabulary_language_state SET scopeMode = :mode WHERE language = :language")
    suspend fun updateScopeMode(language: String, mode: String): Int

    @Query("UPDATE vocabulary_groups SET selected = 0 WHERE language = :language")
    suspend fun clearGroupSelections(language: String): Int

    @Query(
        "UPDATE vocabulary_groups SET selected = 1 " +
            "WHERE language = :language AND groupKey IN (:groupKeys)",
    )
    suspend fun selectGroups(language: String, groupKeys: List<String>): Int

    @Query(
        "INSERT OR IGNORE INTO vocabulary_groups (language, groupKey, displayName, selected) " +
            "VALUES (:language, :groupKey, :displayName, 0)",
    )
    suspend fun insertGroupIfAbsent(language: String, groupKey: String, displayName: String)

    /**
     * Ticket 14: sparse per-Lexeme study exception reads/writes. Only
     * `lexeme_study_preferences` is touched; returning to FOLLOW deletes the
     * one row for [lexemeId].
     */
    @Query("SELECT EXISTS(SELECT 1 FROM lexemes WHERE id = :lexemeId)")
    suspend fun lexemeExists(lexemeId: Long): Boolean

    @Query(
        "INSERT OR REPLACE INTO lexeme_study_preferences (lexemeId, preference) " +
            "VALUES (:lexemeId, :preference)",
    )
    suspend fun upsertPreference(lexemeId: Long, preference: String)

    @Query("DELETE FROM lexeme_study_preferences WHERE lexemeId = :lexemeId")
    suspend fun deletePreference(lexemeId: Long): Int

    /** Group badges of one learning record, ordered by display name. */
    @Query(
        "SELECT g.groupKey AS groupKey, g.displayName AS displayName, g.selected AS selected " +
            "FROM vocabulary_memberships m " +
            "INNER JOIN vocabulary_groups g " +
            "ON g.language = m.language AND g.groupKey = m.groupKey " +
            "WHERE m.language = :language AND m.normalizedForm = :normalizedForm " +
            "ORDER BY g.displayName ASC, g.groupKey ASC",
    )
    fun observeLexemeGroups(
        language: String,
        normalizedForm: String,
    ): Flow<List<LexemeGroupMembership>>

    /** Selected groups of one language, used only to explain a skip reason. */
    @Query(
        "SELECT groupKey AS groupKey, displayName AS displayName, selected AS selected " +
            "FROM vocabulary_groups " +
            "WHERE language = :language AND selected = 1 " +
            "ORDER BY displayName ASC, groupKey ASC",
    )
    fun observeSelectedGroups(language: String): Flow<List<LexemeGroupMembership>>

    @Query("SELECT scopeMode FROM vocabulary_language_state WHERE language = :language LIMIT 1")
    fun observeScopeMode(language: String): Flow<String?>

    /** Distinct lexeme ids occurring in the Song's active lyric version. */
    @Query(
        "SELECT DISTINCT o.lexemeId AS lexemeId FROM occurrences o " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN track_lyric_state s ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid " +
            "WHERE ll.trackId = :trackId ORDER BY o.lexemeId ASC",
    )
    fun observeTrackLexemeIds(trackId: Long): Flow<List<Long>>
}
