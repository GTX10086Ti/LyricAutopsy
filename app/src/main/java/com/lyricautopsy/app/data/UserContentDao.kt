package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * User content for one lexeme inside the lexemes of one track, in the flat shape
 * the detail screen renders. A row exists for every lexeme of the track (the
 * joins are LEFT joins), so "no user content yet" is a row with null/default
 * fields instead of a missing element the UI would have to guess about.
 *
 * [hidden] is nullable because an untouched lexeme has no content row at all;
 * `null` and `false` both mean "not hidden".
 */
data class TrackUserContentRow(
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "note") val note: String?,
    @ColumnInfo(name = "familiarity") val familiarity: String?,
    @ColumnInfo(name = "hidden") val hidden: Boolean?,
    @ColumnInfo(name = "meaningOverride") val meaningOverride: String?,
    /** Ticket 10: the English IPA correction, or null when only the base IPA applies. */
    @ColumnInfo(name = "ipaOverride") val ipaOverride: String? = null,
    /** Ticket 10: the Japanese kana correction, or null when only the base reading applies. */
    @ColumnInfo(name = "readingOverride") val readingOverride: String? = null,
)

/** One `(lexeme, tag name)` edge of a track's lexemes. */
data class TrackLexemeTagRow(
    @ColumnInfo(name = "lexemeId") val lexemeId: Long,
    @ColumnInfo(name = "name") val name: String,
)

/** Export row: user content addressed by the stable lexeme UUID, never a local id. */
data class UserContentExportRow(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "note") val note: String?,
    @ColumnInfo(name = "familiarity") val familiarity: String,
    @ColumnInfo(name = "hidden") val hidden: Boolean,
)

/** Export row: one tag of one lexeme (by external UUID). */
data class UserTagExportRow(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "name") val name: String,
)

/** Export row: one override of one lexeme (by external UUID). */
data class UserOverrideExportRow(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "field") val field: String,
    @ColumnInfo(name = "value") val value: String,
)

data class TrackTransferApplyResult(val restoredLexemeCount: Int, val skippedLexemeCount: Int)

/**
 * Every write in this DAO touches only the user-content tables
 * (`user_lexeme_content`, `tags`, `lexeme_tags`, `user_overrides`,
 * `hidden_grammar_points`). No statement here updates `lexemes`, `occurrences`,
 * `lyric_lines` or `language_packs`, so an override can never mutate the source
 * layer it replaces.
 */
@Dao
interface UserContentDao {
    @Query("SELECT * FROM user_lexeme_content WHERE lexemeId = :lexemeId")
    fun observeContent(lexemeId: Long): Flow<UserLexemeContentEntity?>

    @Query(
        "SELECT t.name AS name FROM lexeme_tags lt JOIN tags t ON t.tagId = lt.tagId " +
            "WHERE lt.lexemeId = :lexemeId ORDER BY t.name ASC",
    )
    fun observeTagNames(lexemeId: Long): Flow<List<String>>

    @Query(
        "SELECT value FROM user_overrides WHERE lexemeId = :lexemeId AND field = :field LIMIT 1",
    )
    fun observeOverride(lexemeId: Long, field: String): Flow<String?>

    /**
     * Hidden lexemes of one Song's active lyric version; `DISTINCT` because a
     * lexeme has many occurrences. Ticket 12: the active-state join runs before
     * distinct/order, so an inactive version's hidden lexeme never appears in
     * the current Song's reader.
     */
    @Query(
        "SELECT DISTINCT o.lexemeId AS lexemeId FROM occurrences o " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN track_lyric_state s " +
            "ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid " +
            "JOIN user_lexeme_content c ON c.lexemeId = o.lexemeId " +
            "WHERE ll.trackId = :trackId AND c.hidden = 1 ORDER BY o.lexemeId ASC",
    )
    fun observeHiddenLexemeIds(trackId: Long): Flow<List<Long>>

    /**
     * Flat projection of every lexeme of a track plus its user content. LEFT
     * joins keep an untouched lexeme in the result, so the UI never has to
     * distinguish "no row" from "empty content".
     *
     * [field] is the override field to project (a [UserOverrideField] storage
     * key supplied by the caller), so the query never hard-codes which
     * correction the schema happens to have today.
     */
    @Query(
        "SELECT t.lexemeId AS lexemeId, c.note AS note, c.familiarity AS familiarity, " +
            "c.hidden AS hidden, " +
            "(SELECT v.value FROM user_overrides v " +
            "WHERE v.lexemeId = t.lexemeId AND v.field = :field LIMIT 1) AS meaningOverride, " +
            "NULL AS ipaOverride, NULL AS readingOverride " +
            "FROM (SELECT DISTINCT o.lexemeId AS lexemeId FROM occurrences o " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN track_lyric_state s " +
            "ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid " +
            "WHERE ll.trackId = :trackId) t " +
            "LEFT JOIN user_lexeme_content c ON c.lexemeId = t.lexemeId " +
            "ORDER BY t.lexemeId ASC",
    )
    fun observeTrackContentRows(
        trackId: Long,
        field: String,
    ): Flow<List<TrackUserContentRow>>

    /**
     * Ticket 10: the same active-version projection with pronunciation
     * corrections alongside the meaning one. Each field is resolved separately:
     * a row stored under another field is never projected as the meaning, an
     * IPA correction is not projected as a kana reading, and vice versa.
     */
    @Query(
        "SELECT t.lexemeId AS lexemeId, c.note AS note, c.familiarity AS familiarity, " +
            "c.hidden AS hidden, " +
            "(SELECT v.value FROM user_overrides v " +
            "WHERE v.lexemeId = t.lexemeId AND v.field = :meaningField LIMIT 1) AS meaningOverride, " +
            "(SELECT v.value FROM user_overrides v " +
            "WHERE v.lexemeId = t.lexemeId AND v.field = :ipaField LIMIT 1) AS ipaOverride, " +
            "(SELECT v.value FROM user_overrides v " +
            "WHERE v.lexemeId = t.lexemeId AND v.field = :readingField LIMIT 1) AS readingOverride " +
            "FROM (SELECT DISTINCT o.lexemeId AS lexemeId FROM occurrences o " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN track_lyric_state s " +
            "ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid " +
            "WHERE ll.trackId = :trackId) t " +
            "LEFT JOIN user_lexeme_content c ON c.lexemeId = t.lexemeId " +
            "ORDER BY t.lexemeId ASC",
    )
    fun observeTrackContentRowsWithPronunciation(
        trackId: Long,
        meaningField: String,
        ipaField: String,
        readingField: String,
    ): Flow<List<TrackUserContentRow>>

    @Query(
        "SELECT DISTINCT lt.lexemeId AS lexemeId, t.name AS name FROM lexeme_tags lt " +
            "JOIN tags t ON t.tagId = lt.tagId " +
            "JOIN occurrences o ON o.lexemeId = lt.lexemeId " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "JOIN track_lyric_state s " +
            "ON s.trackId = ll.trackId AND s.activeVersionUuid = ll.versionUuid " +
            "WHERE ll.trackId = :trackId ORDER BY t.name ASC",
    )
    fun observeTrackTagRows(trackId: Long): Flow<List<TrackLexemeTagRow>>

    @Query("SELECT * FROM user_lexeme_content WHERE lexemeId = :lexemeId")
    suspend fun content(lexemeId: Long): UserLexemeContentEntity?

    /** REPLACE keeps exactly one content row per lexeme (the primary key). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertContent(content: UserLexemeContentEntity): Long

    /**
     * Read-modify-write inside one transaction: a partial edit (e.g. only the
     * note) keeps the other fields, and a missing row is created with defaults.
     */
    @Transaction
    suspend fun writeContent(
        lexemeId: Long,
        now: Long,
        transform: (UserLexemeContentEntity) -> UserLexemeContentEntity,
    ) {
        val existing = content(lexemeId) ?: UserLexemeContentEntity(
            lexemeId = lexemeId,
            note = null,
            familiarity = Familiarity.UNKNOWN.storageKey,
            hidden = false,
            updatedAt = now,
        )
        val updated = transform(existing).copy(lexemeId = lexemeId, updatedAt = now)
        upsertContent(updated)
    }

    @Query("SELECT * FROM tags WHERE name = :name LIMIT 1")
    suspend fun tagByName(name: String): TagEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTag(tag: TagEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLexemeTag(lexemeTag: LexemeTagEntity): Long

    @Query(
        "DELETE FROM lexeme_tags WHERE lexemeId = :lexemeId AND tagId = " +
            "(SELECT tagId FROM tags WHERE name = :name)",
    )
    suspend fun deleteLexemeTag(lexemeId: Long, name: String)

    /**
     * Attaches a tag, creating it once if needed. The tag row itself is shared
     * between lexemes and survives detaching; only the link is removed.
     */
    @Transaction
    suspend fun attachTag(lexemeId: Long, name: String, now: Long) {
        val existing = tagByName(name)
        val tagId = existing?.tagId ?: run {
            insertTag(TagEntity(name = name, createdAt = now))
            tagByName(name)?.tagId
        } ?: return
        insertLexemeTag(LexemeTagEntity(lexemeId = lexemeId, tagId = tagId))
    }

    @Query("SELECT language FROM lexemes WHERE id = :lexemeId LIMIT 1")
    suspend fun lexemeLanguage(lexemeId: Long): String?

    /** Raw insert used only after field/language compatibility has been checked. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOverrideRaw(override: UserOverrideEntity): Long

    /**
     * Ticket 10: rejects an override whose field is blank/unknown, whose lexeme
     * is missing, or whose language/field pair is incompatible (IPA for Japanese,
     * READING for English). Returns the row id, or -1 when nothing was written;
     * an existing stored correction is left untouched on rejection.
     */
    @Transaction
    suspend fun upsertOverride(override: UserOverrideEntity): Long {
        val field = UserOverrideField.fromStorageKey(override.field) ?: return -1L
        if (override.field != field.storageKey) return -1L
        val language = lexemeLanguage(override.lexemeId) ?: return -1L
        if (!field.compatibleWith(language)) return -1L
        return insertOverrideRaw(override)
    }

    @Query("DELETE FROM user_overrides WHERE lexemeId = :lexemeId AND field = :field")
    suspend fun deleteOverride(lexemeId: Long, field: String)

    /** Ticket 04: one-shot override read for effective fields of a created lexeme. */
    @Query("SELECT * FROM user_overrides WHERE lexemeId = :lexemeId ORDER BY field ASC")
    suspend fun overridesFor(lexemeId: Long): List<UserOverrideEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertHiddenGrammarPoint(point: HiddenGrammarPointEntity): Long

    /**
     * The `pointKey`s of this song's hidden hints (T15), read-only.
     *
     * Narrow on purpose: the hint list only needs to know *which* hints are
     * hidden, not the whole marker row. It is keyed by the track's external UUID
     * (resolved by the caller), the same identity the pack uses, so a hidden
     * point keeps applying across a pack re-import — the import never writes this
     * table, and this read never touches the pack tables.
     */
    @Query(
        "SELECT s.activeVersionUuid FROM track_lyric_state s " +
            "JOIN tracks t ON t.id = s.trackId " +
            "WHERE t.externalUuid = :trackExternalUuid LIMIT 1",
    )
    suspend fun activeVersionUuidForTrackExternal(trackExternalUuid: String): String?

    @Query("SELECT EXISTS(SELECT 1 FROM tracks WHERE externalUuid = :externalUuid)")
    suspend fun trackExistsByExternalUuid(externalUuid: String): Boolean

    /** Verified ownership for a normal hidden-marker write (ticket 13). */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM lyric_versions v " +
            "JOIN tracks t ON t.id = v.trackId " +
            "WHERE t.externalUuid = :trackExternalUuid AND v.versionUuid = :versionUuid)",
    )
    suspend fun versionOwnedByTrackUuid(trackExternalUuid: String, versionUuid: String): Boolean

    /**
     * The `pointKey`s of the active version's hidden hints (ticket 13).
     *
     * Exact owner match: the marker's `versionUuid` must equal the Song's
     * active version UUID. There is no COALESCE fallback, so an unbound legacy
     * marker (scoped to the Song UUID) stays invisible until a version with
     * exactly that UUID is active.
     */
    @Query(
        "SELECT h.pointKey FROM hidden_grammar_points h " +
            "WHERE h.trackExternalUuid = :trackExternalUuid " +
            "AND h.versionUuid = (SELECT s.activeVersionUuid FROM track_lyric_state s " +
            "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = :trackExternalUuid LIMIT 1)",
    )
    fun observeHiddenGrammarPointKeys(trackExternalUuid: String): Flow<List<String>>

    @Query(
        "DELETE FROM hidden_grammar_points WHERE trackExternalUuid = :trackExternalUuid " +
            "AND versionUuid = :versionUuid " +
            "AND lineKey = :lineKey AND pointKey = :pointKey",
    )
    suspend fun deleteHiddenGrammarPoint(
        trackExternalUuid: String,
        versionUuid: String,
        lineKey: String,
        pointKey: String,
    )

    /**
     * Drops every hidden marker of one exact `(Song, version)` pair (T13/T15).
     *
     * Used when the learner deletes one version's Grammar Pack: the markers are
     * a separate override table with no foreign key to the pack, so they would
     * otherwise survive as orphans and a re-import of the same version would
     * silently inherit the old hidden set. Other versions are untouched.
     */
    @Query(
        "DELETE FROM hidden_grammar_points WHERE trackExternalUuid = :trackExternalUuid " +
            "AND versionUuid = :versionUuid",
    )
    suspend fun deleteHiddenGrammarPointsForVersion(trackExternalUuid: String, versionUuid: String)

    @Query(
        "SELECT * FROM hidden_grammar_points ORDER BY trackExternalUuid ASC, " +
            "versionUuid ASC, lineKey ASC, pointKey ASC",
    )
    suspend fun hiddenGrammarPoints(): List<HiddenGrammarPointEntity>

    // --- Export / restore reads (whole user layer, addressed by external UUID) ---

    @Query(
        "SELECT l.externalUuid AS externalUuid, c.note AS note, " +
            "c.familiarity AS familiarity, c.hidden AS hidden FROM user_lexeme_content c " +
            "JOIN lexemes l ON l.id = c.lexemeId ORDER BY l.externalUuid ASC",
    )
    suspend fun exportContentRows(): List<UserContentExportRow>

    @Query(
        "SELECT l.externalUuid AS externalUuid, t.name AS name FROM lexeme_tags lt " +
            "JOIN tags t ON t.tagId = lt.tagId JOIN lexemes l ON l.id = lt.lexemeId " +
            "ORDER BY l.externalUuid ASC, t.name ASC",
    )
    suspend fun exportTagRows(): List<UserTagExportRow>

    @Query(
        "SELECT l.externalUuid AS externalUuid, o.field AS field, o.value AS value " +
            "FROM user_overrides o JOIN lexemes l ON l.id = o.lexemeId " +
            "ORDER BY l.externalUuid ASC, o.field ASC",
    )
    suspend fun exportOverrideRows(): List<UserOverrideExportRow>

    @Query(
        "SELECT * FROM hidden_grammar_points ORDER BY trackExternalUuid ASC, " +
            "versionUuid ASC, lineKey ASC, pointKey ASC",
    )
    suspend fun exportHiddenGrammarPoints(): List<HiddenGrammarPointEntity>

    /**
     * Lexemes owned by this Song alone. Shared lexemes have globally shared user
     * content.
     *
     * Ticket 12: this and every destructive per-Song transfer query below read
     * **all versions of every Song** (no `track_lyric_state` join). A Lexeme
     * shared only through an inactive version is still shared and must never be
     * treated as private, exported by a per-Song transfer, or overwritten by a
     * per-Song restore; conversely a Lexeme that occurs only in this Song's own
     * inactive version still belongs to this Song. Full backup DAOs likewise
     * keep every version; only display/search/review/interop reads are active-only.
     */
    @Query(
        "SELECT DISTINCT o.lexemeId FROM occurrences o " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "WHERE ll.trackId = :trackId AND NOT EXISTS (" +
            "SELECT 1 FROM occurrences other JOIN lyric_lines otherLine " +
            "ON otherLine.id = other.lyricLineId " +
            "WHERE other.lexemeId = o.lexemeId AND otherLine.trackId != :trackId) " +
            "ORDER BY o.lexemeId ASC",
    )
    suspend fun privateLexemeIdsForTrack(trackId: Long): List<Long>

    @Query(
        "SELECT DISTINCT o.lexemeId FROM occurrences o " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
            "WHERE ll.trackId = :trackId AND EXISTS (" +
            "SELECT 1 FROM occurrences other JOIN lyric_lines ol ON ol.id = other.lyricLineId " +
            "WHERE other.lexemeId = o.lexemeId AND ol.trackId != :trackId) " +
            "AND ((SELECT c.note FROM user_lexeme_content c WHERE c.lexemeId = o.lexemeId) " +
            "IS NOT NULL AND TRIM((SELECT c.note FROM user_lexeme_content c " +
            "WHERE c.lexemeId = o.lexemeId)) != '' OR " +
            "EXISTS (SELECT 1 FROM lexeme_tags lt WHERE lt.lexemeId = o.lexemeId) " +
            "OR EXISTS (SELECT 1 FROM user_overrides u WHERE u.lexemeId = o.lexemeId " +
            "AND u.field = 'MEANING')) ORDER BY o.lexemeId ASC",
    )
    suspend fun sharedLexemesWithTransferableContent(trackId: Long): List<Long>

    @Query(
        "SELECT l.externalUuid AS externalUuid, c.note AS note, " +
            "c.familiarity AS familiarity, c.hidden AS hidden " +
            "FROM user_lexeme_content c JOIN lexemes l ON l.id = c.lexemeId " +
            "WHERE EXISTS (SELECT 1 FROM occurrences o JOIN lyric_lines ll " +
            "ON ll.id = o.lyricLineId WHERE o.lexemeId = c.lexemeId AND ll.trackId = :trackId) " +
            "AND NOT EXISTS (SELECT 1 FROM occurrences other JOIN lyric_lines ol " +
            "ON ol.id = other.lyricLineId WHERE other.lexemeId = c.lexemeId " +
            "AND ol.trackId != :trackId) ORDER BY l.externalUuid ASC",
    )
    suspend fun exportContentRowsForTrack(trackId: Long): List<UserContentExportRow>

    @Query(
        "SELECT l.externalUuid AS externalUuid, t.name AS name " +
            "FROM lexeme_tags lt JOIN tags t ON t.tagId = lt.tagId " +
            "JOIN lexemes l ON l.id = lt.lexemeId " +
            "WHERE EXISTS (SELECT 1 FROM occurrences o JOIN lyric_lines ll " +
            "ON ll.id = o.lyricLineId WHERE o.lexemeId = lt.lexemeId AND ll.trackId = :trackId) " +
            "AND NOT EXISTS (SELECT 1 FROM occurrences other JOIN lyric_lines ol " +
            "ON ol.id = other.lyricLineId WHERE other.lexemeId = lt.lexemeId " +
            "AND ol.trackId != :trackId) ORDER BY l.externalUuid ASC, t.name ASC",
    )
    suspend fun exportTagRowsForTrack(trackId: Long): List<UserTagExportRow>

    @Query(
        "SELECT l.externalUuid AS externalUuid, o.field AS field, o.value AS value " +
            "FROM user_overrides o JOIN lexemes l ON l.id = o.lexemeId " +
            "WHERE EXISTS (SELECT 1 FROM occurrences x JOIN lyric_lines ll " +
            "ON ll.id = x.lyricLineId WHERE x.lexemeId = o.lexemeId AND ll.trackId = :trackId) " +
            "AND NOT EXISTS (SELECT 1 FROM occurrences other JOIN lyric_lines ol " +
            "ON ol.id = other.lyricLineId WHERE other.lexemeId = o.lexemeId " +
            "AND ol.trackId != :trackId) ORDER BY l.externalUuid ASC, o.field ASC",
    )
    suspend fun exportOverrideRowsForTrack(trackId: Long): List<UserOverrideExportRow>

    /**
     * Applies one restore in a single transaction: content fields overwrite,
     * tags are unioned, overrides overwrite and hidden grammar points are added.
     * A failure midway leaves the user layer exactly as it was.
     *
     * Returns the number of distinct lexemes that were actually written (content,
     * tag link or override). An empty list contributes nothing, so the caller can
     * report exactly what the file changed instead of how many entries it named.
     */
    @Transaction
    suspend fun applyRestore(
        contents: List<UserLexemeContentEntity>,
        tags: List<Pair<Long, String>>,
        overrides: List<UserOverrideEntity>,
        hiddenGrammarPoints: List<HiddenGrammarPointEntity>,
        now: Long,
    ): Int {
        contents.forEach { upsertContent(it) }
        tags.forEach { (lexemeId, name) -> attachTag(lexemeId, name, now) }
        overrides.forEach { upsertOverride(it) }
        hiddenGrammarPoints.forEach { insertHiddenGrammarPoint(it) }
        return (contents.map { it.lexemeId } + tags.map { it.first } +
            overrides.map { it.lexemeId }).toSet().size
    }

    /** Rechecks song ownership inside the write transaction and preserves non-transfer fields. */
    @Transaction
    suspend fun applyTrackTransfer(
        trackId: Long,
        notes: List<UserLexemeContentEntity>,
        tags: List<Pair<Long, String>>,
        overrides: List<UserOverrideEntity>,
        namedLexemeIds: Set<Long>,
        now: Long,
    ): TrackTransferApplyResult {
        val allowed = privateLexemeIdsForTrack(trackId).toSet()
        val safeNotes = notes.filter { it.lexemeId in allowed }
        val safeTags = tags.filter { it.first in allowed }
        val safeOverrides = overrides.filter { it.lexemeId in allowed }
        safeNotes.forEach { incoming ->
            val existing = content(incoming.lexemeId) ?: UserLexemeContentEntity(
                lexemeId = incoming.lexemeId,
                note = null,
                familiarity = Familiarity.UNKNOWN.storageKey,
                hidden = false,
                updatedAt = now,
            )
            upsertContent(existing.copy(note = incoming.note, updatedAt = now))
        }
        safeTags.forEach { (lexemeId, name) -> attachTag(lexemeId, name, now) }
        safeOverrides.forEach { upsertOverride(it) }
        val written = (safeNotes.map { it.lexemeId } + safeTags.map { it.first } +
            safeOverrides.map { it.lexemeId }).toSet()
        return TrackTransferApplyResult(
            restoredLexemeCount = written.size,
            skippedLexemeCount = (namedLexemeIds - allowed).size,
        )
    }

    /** Test seam: empties the whole user layer without touching source tables. */
    @Transaction
    suspend fun clearAllUserContent() {
        clearLexemeTags()
        clearTags()
        clearOverrides()
        clearContent()
        clearHiddenGrammarPoints()
    }

    @Query("DELETE FROM lexeme_tags")
    suspend fun clearLexemeTags()

    @Query("DELETE FROM tags")
    suspend fun clearTags()

    @Query("DELETE FROM user_overrides")
    suspend fun clearOverrides()

    @Query("DELETE FROM user_lexeme_content")
    suspend fun clearContent()

    @Query("DELETE FROM hidden_grammar_points")
    suspend fun clearHiddenGrammarPoints()

    /** Test seam: whole-table read of the user layer. */
    @Query("SELECT * FROM user_lexeme_content ORDER BY lexemeId ASC")
    suspend fun contents(): List<UserLexemeContentEntity>

    /** Test seam: whole-table read of tag links. */
    @Query("SELECT * FROM lexeme_tags ORDER BY lexemeId ASC, tagId ASC")
    suspend fun lexemeTags(): List<LexemeTagEntity>

    /** Test seam: whole-table read of tags. */
    @Query("SELECT * FROM tags ORDER BY tagId ASC")
    suspend fun tags(): List<TagEntity>

    /** Test seam: whole-table read of overrides. */
    @Query("SELECT * FROM user_overrides ORDER BY overrideId ASC")
    suspend fun overrides(): List<UserOverrideEntity>
}
