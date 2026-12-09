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

    /** Hidden lexemes of one track; `DISTINCT` because a lexeme has many occurrences. */
    @Query(
        "SELECT DISTINCT o.lexemeId AS lexemeId FROM occurrences o " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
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
            "WHERE v.lexemeId = t.lexemeId AND v.field = :field LIMIT 1) AS meaningOverride " +
            "FROM (SELECT DISTINCT o.lexemeId AS lexemeId FROM occurrences o " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId WHERE ll.trackId = :trackId) t " +
            "LEFT JOIN user_lexeme_content c ON c.lexemeId = t.lexemeId " +
            "ORDER BY t.lexemeId ASC",
    )
    fun observeTrackContentRows(
        trackId: Long,
        field: String,
    ): Flow<List<TrackUserContentRow>>

    @Query(
        "SELECT DISTINCT lt.lexemeId AS lexemeId, t.name AS name FROM lexeme_tags lt " +
            "JOIN tags t ON t.tagId = lt.tagId " +
            "JOIN occurrences o ON o.lexemeId = lt.lexemeId " +
            "JOIN lyric_lines ll ON ll.id = o.lyricLineId " +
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

    /** REPLACE relies on the unique `(lexemeId, field)` index for one override per field. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOverride(override: UserOverrideEntity): Long

    @Query("DELETE FROM user_overrides WHERE lexemeId = :lexemeId AND field = :field")
    suspend fun deleteOverride(lexemeId: Long, field: String)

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
    @Query("SELECT pointKey FROM hidden_grammar_points WHERE trackExternalUuid = :trackExternalUuid")
    fun observeHiddenGrammarPointKeys(trackExternalUuid: String): Flow<List<String>>

    @Query(
        "DELETE FROM hidden_grammar_points WHERE trackExternalUuid = :trackExternalUuid " +
            "AND lineKey = :lineKey AND pointKey = :pointKey",
    )
    suspend fun deleteHiddenGrammarPoint(
        trackExternalUuid: String,
        lineKey: String,
        pointKey: String,
    )

    /**
     * Drops every hidden marker of one song (T15).
     *
     * Used when the learner deletes the song's whole Grammar Pack: the markers
     * are a separate override table with no foreign key to the pack, so they
     * would otherwise survive as orphans and a re-import of the same song would
     * silently inherit the old hidden set.
     */
    @Query("DELETE FROM hidden_grammar_points WHERE trackExternalUuid = :trackExternalUuid")
    suspend fun deleteHiddenGrammarPointsForTrack(trackExternalUuid: String)

    @Query(
        "SELECT * FROM hidden_grammar_points ORDER BY trackExternalUuid ASC, " +
            "lineKey ASC, pointKey ASC",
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
            "lineKey ASC, pointKey ASC",
    )
    suspend fun exportHiddenGrammarPoints(): List<HiddenGrammarPointEntity>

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
