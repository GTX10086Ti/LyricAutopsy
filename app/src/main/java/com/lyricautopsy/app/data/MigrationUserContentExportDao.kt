package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * One `user_lexeme_content` row addressed by its lexeme's **stable** UUID.
 *
 * `updatedAt` is read because a restore must be able to tell "the learner never
 * touched this lexeme" apart from "the learner touched it and the row holds
 * default values"; the T09 `UserContentDao.exportContentRows()` projection
 * deliberately omits it, which is exactly why T16.4 reads through its own DAO
 * instead of changing that read.
 */
data class MigrationContentExportRow(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "note") val note: String?,
    @ColumnInfo(name = "familiarity") val familiarity: String,
    @ColumnInfo(name = "hidden") val hidden: Boolean,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/** One `(lexeme, tag name)` edge, addressed by the lexeme's stable UUID. */
data class MigrationTagExportRow(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "name") val name: String,
)

/**
 * One `user_overrides` row, addressed by the lexeme's stable UUID.
 *
 * [field] is kept because an override only means anything together with the
 * source field it replaces: "the learner corrected this lexeme's meaning" must
 * stay distinguishable from "the learner corrected some other field".
 */
data class MigrationOverrideExportRow(
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "field") val field: String,
    @ColumnInfo(name = "value") val value: String,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * Raw, read-only snapshot of the whole user-content layer: the four user tables
 * only, each row already resolved to a stable lexeme UUID.
 *
 * [orphanRowCount] counts the rows of `user_lexeme_content`, `lexeme_tags` and
 * `user_overrides` whose `lexemeId` matches no `lexemes` row. The foreign keys
 * should make that impossible, and every one of those rows would be swallowed by
 * the `JOIN lexemes` in [MigrationUserContentExportDao.contentRows] /
 * [MigrationUserContentExportDao.tagRows] /
 * [MigrationUserContentExportDao.overrideRows] — so the aggregation refuses to
 * export instead of shipping a backup that silently lost the learner's notes,
 * tags or corrections. Zero is the only acceptable value.
 */
data class MigrationUserContentRawSnapshot(
    val contents: List<MigrationContentExportRow>,
    val tags: List<MigrationTagExportRow>,
    val overrides: List<MigrationOverrideExportRow>,
    val orphanRowCount: Int,
)

/**
 * T16.4's dedicated read-only seam over the user-content layer, following the
 * T16.2/T16.3 pattern: a **new DAO** instead of a change to
 * [UserContentDao]'s existing signatures.
 *
 * The queries deliberately do **not** join `lexemes` beyond resolving
 * `externalUuid` and never touch `occurrences`, `lyric_lines`, `lexemes`'
 * source columns or `grammar_packs`, so the exported user layer is physically
 * incapable of carrying or rewriting source data. `hidden_grammar_points` is
 * absent on purpose: it belongs to the Grammar Pack override layer (T16.6), not
 * to the lexeme-level user content this section exports.
 *
 * Every statement is `SELECT` only, and [snapshot] runs the reads in one
 * Room transaction so the exported rows and the [orphanRowCount] describe a
 * single point in time.
 */
@Dao
interface MigrationUserContentExportDao {
    @Query(
        "SELECT l.externalUuid AS externalUuid, c.note AS note, " +
            "c.familiarity AS familiarity, c.hidden AS hidden, c.updatedAt AS updatedAt " +
            "FROM user_lexeme_content c JOIN lexemes l ON l.id = c.lexemeId " +
            "ORDER BY l.externalUuid ASC",
    )
    suspend fun contentRows(): List<MigrationContentExportRow>

    @Query(
        "SELECT l.externalUuid AS externalUuid, t.name AS name FROM lexeme_tags lt " +
            "JOIN tags t ON t.tagId = lt.tagId JOIN lexemes l ON l.id = lt.lexemeId " +
            "ORDER BY l.externalUuid ASC, t.name ASC",
    )
    suspend fun tagRows(): List<MigrationTagExportRow>

    @Query(
        "SELECT l.externalUuid AS externalUuid, o.field AS field, o.value AS value, " +
            "o.updatedAt AS updatedAt FROM user_overrides o " +
            "JOIN lexemes l ON l.id = o.lexemeId " +
            "ORDER BY l.externalUuid ASC, o.field ASC",
    )
    suspend fun overrideRows(): List<MigrationOverrideExportRow>

    /**
     * User-content rows whose lexeme is gone: the sum of the three broken links
     * that the `JOIN lexemes` above would otherwise drop on the floor.
     *
     * Each count mirrors exactly one of the three read queries — the same child
     * table and the same `lexemeId` join — so a row that [contentRows],
     * [tagRows] or [overrideRows] would silently skip is counted here instead of
     * disappearing from the backup. `LEFT JOIN ... WHERE l.id IS NULL` is the
     * precise inverse of the inner joins the export uses.
     */
    @Query(
        "SELECT " +
            "(SELECT COUNT(*) FROM user_lexeme_content c " +
            "LEFT JOIN lexemes l ON l.id = c.lexemeId WHERE l.id IS NULL) + " +
            "(SELECT COUNT(*) FROM lexeme_tags lt " +
            "LEFT JOIN lexemes l ON l.id = lt.lexemeId WHERE l.id IS NULL) + " +
            "(SELECT COUNT(*) FROM user_overrides o " +
            "LEFT JOIN lexemes l ON l.id = o.lexemeId WHERE l.id IS NULL)",
    )
    suspend fun orphanRowCount(): Int

    @Transaction
    suspend fun snapshot(): MigrationUserContentRawSnapshot = MigrationUserContentRawSnapshot(
        contents = contentRows(),
        tags = tagRows(),
        overrides = overrideRows(),
        orphanRowCount = orphanRowCount(),
    )
}
