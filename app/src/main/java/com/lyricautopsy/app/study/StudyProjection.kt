package com.lyricautopsy.app.study

import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Ticket 13 · Database guide §4 · `study-projection.sql`
 *
 * The single learning-record eligibility policy. Every consumer (scope preview,
 * daily counts, queue selection, Song/word scope indication) derives from the
 * same SQL CASE:
 *
 * - a learner preference wins first (`IGNORE` excludes, `FORCE` includes);
 * - otherwise an absent `vocabulary_language_state` row means `ALL`, and a
 *   `SELECTED` row requires a membership in at least one selected group of the
 *   same language (`EXISTS`, so overlapping groups never duplicate a card);
 * - `marked` is in-scope and not mastered, `isNew` additionally needs no
 *   review state row, and `isDue` requires a stored state at or before `:now`.
 *
 * The Room query constants below are compile-time constants so every query in
 * the app shares the exact same expression, and the pure policy helpers in
 * [StudyScopePolicy] build the equivalent values for proposed (unpersisted)
 * scopes and JVM tests. Reference dictionary rows (`vocabulary_entries`) are
 * never joined here: a dictionary-only head is not a learning record and can
 * never contribute to scope counts or eligibility.
 */
object StudyProjection {
    /**
     * The scoped row expression from `study-projection.sql`, restricted at the
     * query seam by language list or single language. `scoped` columns:
     * lexemeId, language, normalizedForm, preference, familiarity, dueAt, inScope.
     */
    const val SCOPED_SELECT: String =
        "SELECT l.id AS lexemeId, l.language AS language, l.normalizedForm AS normalizedForm, " +
            "l.recallCue AS recallCue, " +
            "COALESCE(p.preference, 'FOLLOW') AS preference, " +
            "COALESCE(u.familiarity, 'UNKNOWN') AS familiarity, " +
            "r.dueAt AS dueAt, " +
            "CASE " +
            "WHEN p.preference = 'IGNORE' THEN 0 " +
            "WHEN p.preference = 'FORCE' THEN 1 " +
            "WHEN COALESCE(s.scopeMode, 'ALL') = 'ALL' THEN 1 " +
            "WHEN EXISTS (" +
            "SELECT 1 FROM vocabulary_memberships m " +
            "JOIN vocabulary_groups g ON g.language = m.language AND g.groupKey = m.groupKey " +
            "WHERE m.language = l.language AND m.normalizedForm = l.normalizedForm " +
            "AND g.selected = 1" +
            ") THEN 1 " +
            "ELSE 0 END AS inScope " +
            "FROM lexemes l " +
            "LEFT JOIN vocabulary_language_state s ON s.language = l.language " +
            "LEFT JOIN lexeme_study_preferences p ON p.lexemeId = l.id " +
            "LEFT JOIN user_lexeme_content u ON u.lexemeId = l.id " +
            "LEFT JOIN review_states r ON r.lexemeId = l.id"

    const val SCOPED_BY_LANGUAGE: String =
        "WITH scoped AS ($SCOPED_SELECT WHERE l.language = :language)"

    const val SCOPED_BY_LANGUAGES: String =
        "WITH scoped AS ($SCOPED_SELECT WHERE l.language IN (:languages))"

    /** One row per learning record, matching `study-projection.sql` columns. */
    const val SCOPE_ROWS: String =
        SCOPED_BY_LANGUAGES + " " +
            "SELECT lexemeId AS lexemeId, language AS language, normalizedForm AS normalizedForm, " +
            "preference AS preference, familiarity AS familiarity, dueAt AS dueAt, inScope AS inScope, " +
            "CASE WHEN inScope = 1 AND familiarity <> 'KNOWN' THEN 1 ELSE 0 END AS marked, " +
            "CASE WHEN inScope = 1 AND familiarity <> 'KNOWN' AND dueAt IS NULL THEN 1 ELSE 0 END AS isNew, " +
            "CASE WHEN inScope = 1 AND dueAt <= :now THEN 1 ELSE 0 END AS isDue " +
            "FROM scoped"

    /** The same projection for exactly one lexeme (detail / word-indication seam). */
    const val SCOPE_ROW_FOR_LEXEME: String =
        "WITH scoped AS ($SCOPED_SELECT WHERE l.id = :lexemeId) " +
            "SELECT lexemeId AS lexemeId, language AS language, normalizedForm AS normalizedForm, " +
            "preference AS preference, familiarity AS familiarity, dueAt AS dueAt, inScope AS inScope, " +
            "CASE WHEN inScope = 1 AND familiarity <> 'KNOWN' THEN 1 ELSE 0 END AS marked, " +
            "CASE WHEN inScope = 1 AND familiarity <> 'KNOWN' AND dueAt IS NULL THEN 1 ELSE 0 END AS isNew, " +
            "CASE WHEN inScope = 1 AND dueAt <= :now THEN 1 ELSE 0 END AS isDue " +
            "FROM scoped"

    /** Distinct encountered lexemes in scope per language, including mastered/future cards. */
    const val IN_SCOPE_COUNTS: String =
        SCOPED_BY_LANGUAGES + " " +
            "SELECT language AS language, " +
            "CAST(COALESCE(SUM(CASE WHEN inScope = 1 THEN 1 ELSE 0 END), 0) AS INTEGER) AS count " +
            "FROM scoped GROUP BY language"

    /** Due cards: in-scope stored state with `dueAt <= :now` (equality counts). */
    const val DUE_COUNTS: String =
        SCOPED_BY_LANGUAGES + " " +
            "SELECT language AS language, " +
            "CAST(COALESCE(SUM(CASE WHEN inScope = 1 AND dueAt <= :now THEN 1 ELSE 0 END), 0) AS INTEGER) AS count " +
            "FROM scoped GROUP BY language"

    /** New cards: in-scope, unmastered and no review state row yet. */
    const val NEW_COUNTS: String =
        SCOPED_BY_LANGUAGES + " " +
            "SELECT language AS language, " +
            "CAST(COALESCE(SUM(CASE WHEN inScope = 1 AND dueAt IS NULL AND familiarity <> 'KNOWN' " +
            "THEN 1 ELSE 0 END), 0) AS INTEGER) AS count " +
            "FROM scoped GROUP BY language"

    /** SINGLE/MIXED candidates: exactly `inScope = 1 AND (isNew = 1 OR isDue = 1)`. */
    const val QUEUE_ENTRIES: String =
        SCOPED_BY_LANGUAGES + " " +
            "SELECT lexemeId AS lexemeId, language AS language, normalizedForm AS normalizedForm, " +
            "recallCue AS recallCue " +
            "FROM scoped " +
            "WHERE inScope = 1 AND (dueAt <= :now OR (dueAt IS NULL AND familiarity <> 'KNOWN')) " +
            "ORDER BY language ASC, normalizedForm ASC, lexemeId ASC"

    /** Saved total for one language under its persisted scope and preferences. */
    const val SAVED_SCOPE_COUNT: String =
        SCOPED_BY_LANGUAGE + " " +
            "SELECT CAST(COALESCE(SUM(CASE WHEN inScope = 1 THEN 1 ELSE 0 END), 0) AS INTEGER) AS count " +
            "FROM scoped"

    /**
     * Proposed total for one language under a draft mode and selected group
     * keys, evaluated against live memberships and preferences without writing
     * any scope row. [selectedCount] distinguishes an explicitly empty selection
     * from the query's placeholder key.
     */
    const val PROPOSED_SCOPE_COUNT: String =
        "WITH proposed AS (" +
            "SELECT l.id AS lexemeId, " +
            "CASE " +
            "WHEN COALESCE(p.preference, 'FOLLOW') = 'IGNORE' THEN 0 " +
            "WHEN COALESCE(p.preference, 'FOLLOW') = 'FORCE' THEN 1 " +
            "WHEN :mode = 'ALL' THEN 1 " +
            "WHEN :selectedCount > 0 AND EXISTS (" +
            "SELECT 1 FROM vocabulary_memberships m " +
            "WHERE m.language = l.language AND m.normalizedForm = l.normalizedForm " +
            "AND m.groupKey IN (:selectedKeys)" +
            ") THEN 1 " +
            "ELSE 0 END AS inScope " +
            "FROM lexemes l " +
            "LEFT JOIN lexeme_study_preferences p ON p.lexemeId = l.id " +
            "WHERE l.language = :language" +
            ") " +
            "SELECT CAST(COALESCE(SUM(CASE WHEN inScope = 1 THEN 1 ELSE 0 END), 0) AS INTEGER) AS count " +
            "FROM proposed"

    /** Guard used for Room `IN (:selectedKeys)` when the draft selection is empty. */
    const val EMPTY_SELECTION_KEY: String = "\u0001none"
}

/** Study preference values stored in `lexeme_study_preferences` (Ticket 14 sets them). */
enum class StudyPreference(val storageKey: String) {
    FOLLOW("FOLLOW"),
    FORCE("FORCE"),
    IGNORE("IGNORE"),
    ;

    companion object {
        fun fromStorageKey(value: String?): StudyPreference =
            entries.firstOrNull { it.storageKey == value?.trim() } ?: FOLLOW
    }
}

/** Persisted scope mode in `vocabulary_language_state.scopeMode`. */
enum class ScopeMode(val storageKey: String) {
    ALL("ALL"),
    SELECTED("SELECTED"),
    ;

    companion object {
        fun fromStorageKey(value: String?): ScopeMode =
            if (value?.trim() == SELECTED.storageKey) SELECTED else ALL
    }
}

/** Flat row of the shared study projection (daily counts, Song/word scope). */
data class StudyScopeRow(
    val lexemeId: Long,
    val language: String,
    val normalizedForm: String,
    val preference: String,
    val familiarity: String,
    val dueAt: Long?,
    val inScope: Int,
    val marked: Int,
    val isNew: Int,
    val isDue: Int,
) {
    val isInScope: Boolean get() = inScope == 1
    val isMarked: Boolean get() = marked == 1
    val isNewCard: Boolean get() = isNew == 1
    val isDueCard: Boolean get() = isDue == 1
}

/** One group row in the scope editor; counts are language-scoped. */
data class ScopeGroupRow(
    val groupKey: String,
    val displayName: String,
    val selected: Boolean,
    /** All distinct member heads, including heads never encountered (management count). */
    val memberCount: Int,
    /** Encountered learning records belonging to this group, before preferences. */
    val encounteredCount: Int,
)

/** One stored membership row for the snapshot comparison. */
data class ScopeMembershipRow(
    val groupKey: String,
    val normalizedForm: String,
)

/** Scope summary of one Song's active version, shared with Ticket 15's reader. */
data class TrackScopeSummary(
    val totalLexemes: Int,
    val inScopeLexemes: Int,
    val markedLexemes: Int,
)

/** One learning record as seen by the pure proposal policy. */
data class ScopeLexemeCandidate(
    val lexemeId: Long,
    val normalizedForm: String,
    val preference: StudyPreference = StudyPreference.FOLLOW,
)

/** Draft as edited in the scope screen; switching modes keeps selected keys. */
data class ScopeDraftSelection(
    val mode: ScopeMode = ScopeMode.ALL,
    val selectedKeys: Set<String> = emptySet(),
)

/** Stored group definition snapshot (language + groupKey identity). */
data class ScopeGroupSnapshot(
    val groupKey: String,
    val displayName: String,
    val selected: Boolean,
)

/** One membership row of the language, ordered by (groupKey, normalizedForm). */
data class ScopeMembershipSnapshot(
    val groupKey: String,
    val normalizedForm: String,
)

/**
 * Exact persisted state the proposal preview was evaluated against. A scope
 * apply compares live state with this snapshot inside its transaction and
 * rejects a stale proposal with zero writes.
 */
data class ScopeSnapshot(
    val language: String,
    val mode: ScopeMode,
    val groups: List<ScopeGroupSnapshot>,
    val memberships: List<ScopeMembershipSnapshot>,
) {
    val groupKeys: Set<String> get() = groups.mapTo(LinkedHashSet()) { it.groupKey }
}

/** Pure Ticket 13 policy helpers shared by previews, the UI and JVM tests. */
object StudyScopePolicy {
    /**
     * Union of selected groups' member forms. Overlapping groups and duplicate
     * members collapse so a shared head such as *happy* counts once.
     */
    fun unionMemberForms(
        selectedKeys: Set<String>,
        membershipsByGroup: Map<String, Set<String>>,
    ): Set<String> {
        if (selectedKeys.isEmpty()) return emptySet()
        val result = LinkedHashSet<String>()
        for (key in selectedKeys) {
            result += membershipsByGroup[key].orEmpty()
        }
        return result
    }

    /**
     * Proposed in-scope learning records for one language. Exceptions are
     * applied first: IGNORE excludes even a group member, FORCE includes even
     * outside the selection, FOLLOW uses the draft mode/union.
     */
    fun proposedInScopeLexemeIds(
        lexemes: List<ScopeLexemeCandidate>,
        mode: ScopeMode,
        selectedKeys: Set<String>,
        membershipsByGroup: Map<String, Set<String>>,
    ): Set<Long> {
        val selectedForms = unionMemberForms(selectedKeys, membershipsByGroup)
        return lexemes.asSequence()
            .filter { lexeme ->
                when (lexeme.preference) {
                    StudyPreference.IGNORE -> false
                    StudyPreference.FORCE -> true
                    StudyPreference.FOLLOW ->
                        mode == ScopeMode.ALL || lexeme.normalizedForm in selectedForms
                }
            }
            .map { it.lexemeId }
            .toCollection(LinkedHashSet())
    }

    fun proposedScopeCount(
        lexemes: List<ScopeLexemeCandidate>,
        mode: ScopeMode,
        selectedKeys: Set<String>,
        membershipsByGroup: Map<String, Set<String>>,
    ): Int = proposedInScopeLexemeIds(lexemes, mode, selectedKeys, membershipsByGroup).size

    /**
     * Switching to ALL keeps the previously chosen group keys in the draft, so
     * temporarily using all lexemes never destroys the selected-group set.
     */
    fun switchMode(draft: ScopeDraftSelection, mode: ScopeMode): ScopeDraftSelection =
        draft.copy(mode = mode)

    fun toggleGroup(draft: ScopeDraftSelection, groupKey: String): ScopeDraftSelection =
        draft.copy(
            selectedKeys = if (groupKey in draft.selectedKeys) {
                draft.selectedKeys - groupKey
            } else {
                draft.selectedKeys + groupKey
            },
        )

    /** A group selection is stale as soon as any persisted snapshot field moved. */
    fun proposalIsStale(expected: ScopeSnapshot, live: ScopeSnapshot): Boolean =
        expected != live

    /** Languages a scope editor may target; unsupported tags fall back to English. */
    fun normalizeLanguage(language: String?): SupportedLanguage =
        SupportedLanguage.fromTag(language) ?: SupportedLanguage.ENGLISH
}
