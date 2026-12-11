package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * One `grammar_packs` row, addressed by the stable track UUID it is keyed by.
 *
 * Every provenance column the app stores is projected verbatim — the pack's
 * `schemaVersion`, `source`, `model`, `promptVersion`, `explanationLanguage`,
 * both fingerprints, `primaryLanguage`, the batch counters, `packGeneratedAt`
 * and `importedAt` — because a restore must be able to re-check and re-display
 * exactly what the import recorded, and an omitted column could only be
 * re-invented. The local `id` is not projected: it is a join key inside one
 * installation only.
 */
data class MigrationGrammarPackExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "schemaVersion") val schemaVersion: Int,
    @ColumnInfo(name = "source") val source: String,
    @ColumnInfo(name = "model") val model: String?,
    @ColumnInfo(name = "promptVersion") val promptVersion: String?,
    @ColumnInfo(name = "explanationLanguage") val explanationLanguage: String?,
    @ColumnInfo(name = "lyricsFingerprint") val lyricsFingerprint: String,
    @ColumnInfo(name = "trackFingerprint") val trackFingerprint: String,
    @ColumnInfo(name = "primaryLanguage") val primaryLanguage: String?,
    @ColumnInfo(name = "batchIndex") val batchIndex: Int?,
    @ColumnInfo(name = "batchTotal") val batchTotal: Int?,
    @ColumnInfo(name = "packGeneratedAt") val packGeneratedAt: Long?,
    @ColumnInfo(name = "importedAt") val importedAt: Long,
)

/**
 * One `grammar_pack_lines` row with its pack's stable track UUID instead of the
 * local `packId` foreign key.
 *
 * [text]/[textHash]/[language] are echoed from the pack document and stay
 * nullable: the import tolerates a model that omitted them, so the export must
 * not turn "the model did not copy this" into a fabricated empty string.
 */
data class MigrationGrammarLineExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "text") val text: String?,
    @ColumnInfo(name = "textHash") val textHash: String?,
    @ColumnInfo(name = "language") val language: String?,
)

/**
 * One `grammar_pack_points` row, resolved through both parents to the stable
 * track UUID and the lyric line key so no local id survives the read.
 *
 * [pointKey] is copied from the row, never re-derived here: it is the identity a
 * learner's `hidden_grammar_points` marker and a re-import both rely on, so an
 * export must carry what was stored even if a re-derivation would differ.
 * [order] is quoted because it is a SQL keyword.
 */
data class MigrationGrammarPointExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "quote") val quote: String,
    @ColumnInfo(name = "explanation") val explanation: String,
    @ColumnInfo(name = "order") val order: Int,
    @ColumnInfo(name = "pointKey") val pointKey: String,
)

/**
 * One learner override marker: "this hint of this song is hidden".
 *
 * The marker's own `createdAt` is deliberately **not** projected. A marker's
 * meaning is the triple (track, line key, point key); its timestamp is
 * bookkeeping, and a restore writes its own write time. The track is the
 * enclosing pack's stable UUID, so it is not repeated per row.
 */
data class MigrationHiddenGrammarPointExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "pointKey") val pointKey: String,
)

/**
 * The current lyrics of a song that has a Grammar Pack, projected to exactly the
 * four columns a state re-derivation needs.
 *
 * The Grammar Pack state (READY / PARTIAL / STALE / NONE) is **derived**, never
 * stored, so an export can only carry the *inputs* of that derivation plus a
 * read-only observation of the result. This row is one input: the lyric line key,
 * its normalized text and raw language (the pair the import fingerprint hashes)
 * and its validity state (which decides whether the line is readable at all).
 */
data class MigrationGrammarLyricLineExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "normalizedText") val normalizedText: String,
    @ColumnInfo(name = "language") val language: String?,
    @ColumnInfo(name = "validityState") val validityState: String,
)

/**
 * Raw, read-only snapshot of the Grammar Pack source layer plus the override
 * markers and the lyrics the state observation needs.
 *
 * [orphanRowCount] counts the rows the joins above would silently swallow: a
 * grammar line whose pack is gone, a grammar point whose line is gone, and a
 * hidden marker whose track is gone. The foreign keys should make the first two
 * impossible, and a marker for a deleted track can only come from a damaged
 * database — every such row would be dropped by an inner join, so the
 * aggregation refuses instead of shipping a backup that quietly lost a hint or
 * an override. Zero is the only acceptable value.
 *
 * A marker whose track still exists but has no pack is **not** counted: it hides
 * a hint that does not exist, so there is nothing this section could carry and
 * nothing is lost (see `MigrationGrammarExportSource`).
 */
data class MigrationGrammarRawSnapshot(
    val packs: List<MigrationGrammarPackExportRow>,
    val lines: List<MigrationGrammarLineExportRow>,
    val points: List<MigrationGrammarPointExportRow>,
    val hiddenPoints: List<MigrationHiddenGrammarPointExportRow>,
    val lyricLines: List<MigrationGrammarLyricLineExportRow>,
    val orphanRowCount: Int,
)

/**
 * T16.6's dedicated read-only seam over the Grammar Pack source layer.
 *
 * A **new DAO** rather than a change to [GrammarPackDao], following the
 * T16.2–T16.5 pattern: the existing DAO's reads are Flow-shaped, per-track and
 * partly `@VisibleForTesting`, and a later screen-driven change there must not
 * be able to reshape a backup. Every statement below is `SELECT` only, so
 * exporting physically cannot rewrite a pack, touch a marker or edit a lyric
 * line.
 *
 * All reads run inside one Room transaction ([snapshot]) so the pack, its
 * lines/points, the markers and the lyrics describe a single point in time — a
 * re-import or a hide action midway through the export would otherwise land in
 * one query and not the other.
 */
@Dao
interface MigrationGrammarExportDao {
    /** Every stored pack, ordered by its stable track UUID. */
    @Query(
        "SELECT gp.trackExternalUuid AS trackExternalUuid, " +
            "gp.schemaVersion AS schemaVersion, gp.source AS source, gp.model AS model, " +
            "gp.promptVersion AS promptVersion, " +
            "gp.explanationLanguage AS explanationLanguage, " +
            "gp.lyricsFingerprint AS lyricsFingerprint, " +
            "gp.trackFingerprint AS trackFingerprint, " +
            "gp.primaryLanguage AS primaryLanguage, gp.batchIndex AS batchIndex, " +
            "gp.batchTotal AS batchTotal, gp.packGeneratedAt AS packGeneratedAt, " +
            "gp.importedAt AS importedAt " +
            "FROM grammar_packs gp ORDER BY gp.trackExternalUuid ASC",
    )
    suspend fun packRows(): List<MigrationGrammarPackExportRow>

    /**
     * Every pack line, addressed by its pack's stable track UUID.
     *
     * Ordered by track, `lineOrder`, `lineKey`: the learner's reading order, with
     * the line key as a tie-breaker so two lines claiming one order still export
     * deterministically (the aggregation sorts again on the same key).
     */
    @Query(
        "SELECT gp.trackExternalUuid AS trackExternalUuid, gpl.lineKey AS lineKey, " +
            "gpl.lineOrder AS lineOrder, gpl.text AS text, gpl.textHash AS textHash, " +
            "gpl.language AS language " +
            "FROM grammar_pack_lines gpl JOIN grammar_packs gp ON gp.id = gpl.packId " +
            "ORDER BY gp.trackExternalUuid ASC, gpl.lineOrder ASC, gpl.lineKey ASC",
    )
    suspend fun lineRows(): List<MigrationGrammarLineExportRow>

    /**
     * Every pack point, resolved to (track UUID, line key) through both parents.
     *
     * Ordered by track, then the line's reading order, then the point's own
     * `order` and its stable `pointKey` — the exact order the aggregation writes,
     * so the array order is never an accident of storage.
     */
    @Query(
        "SELECT gp.trackExternalUuid AS trackExternalUuid, gpl.lineKey AS lineKey, " +
            "gpp.type AS type, gpp.quote AS quote, gpp.explanation AS explanation, " +
            "gpp.`order` AS `order`, gpp.pointKey AS pointKey " +
            "FROM grammar_pack_points gpp " +
            "JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId " +
            "JOIN grammar_packs gp ON gp.id = gpl.packId " +
            "ORDER BY gp.trackExternalUuid ASC, gpl.lineOrder ASC, gpp.`order` ASC, " +
            "gpp.pointKey ASC",
    )
    suspend fun pointRows(): List<MigrationGrammarPointExportRow>

    /**
     * Every hidden marker, ordered by track, line key and point key.
     *
     * No join on purpose: a marker is the learner's own override and must be
     * readable even when the pack it refers to was re-imported with different
     * points (the marker then simply matches nothing, exactly as in the app).
     */
    @Query(
        "SELECT h.trackExternalUuid AS trackExternalUuid, h.lineKey AS lineKey, " +
            "h.pointKey AS pointKey " +
            "FROM hidden_grammar_points h " +
            "ORDER BY h.trackExternalUuid ASC, h.lineKey ASC, h.pointKey ASC",
    )
    suspend fun hiddenPointRows(): List<MigrationHiddenGrammarPointExportRow>

    /**
     * The current lyrics of every song that has a pack: the input of the state
     * observation.
     *
     * Restricted to tracks that own a pack, because no other song's lyrics can
     * influence a pack's derived state. `lineOrder` is the pack's own line order
     * within the request mapping, and `validityState` lets the aggregation drop
     * `INVALID_TIMING` lines from coverage exactly as the detail screen does.
     */
    @Query(
        "SELECT t.externalUuid AS trackExternalUuid, ll.lineKey AS lineKey, " +
            "ll.lineOrder AS lineOrder, ll.normalizedText AS normalizedText, " +
            "ll.language AS language, ll.validityState AS validityState " +
            "FROM lyric_lines ll JOIN tracks t ON t.id = ll.trackId " +
            "WHERE t.externalUuid IN (SELECT gp.trackExternalUuid FROM grammar_packs gp) " +
            "ORDER BY t.externalUuid ASC, ll.lineOrder ASC",
    )
    suspend fun lyricLineRows(): List<MigrationGrammarLyricLineExportRow>

    /**
     * Rows the joins above would drop: a line without its pack, a point without
     * its line, and a marker without its track. Each sub-count is the exact
     * inverse of one read query (`LEFT JOIN ... WHERE parent.id IS NULL`), so a
     * lost child is counted instead of disappearing.
     */
    @Query(
        "SELECT " +
            "(SELECT COUNT(*) FROM grammar_pack_lines gpl " +
            "LEFT JOIN grammar_packs gp ON gp.id = gpl.packId WHERE gp.id IS NULL) + " +
            "(SELECT COUNT(*) FROM grammar_pack_points gpp " +
            "LEFT JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId WHERE gpl.id IS NULL) + " +
            "(SELECT COUNT(*) FROM hidden_grammar_points h " +
            "LEFT JOIN tracks t ON t.externalUuid = h.trackExternalUuid WHERE t.id IS NULL)",
    )
    suspend fun orphanRowCount(): Int

    @Transaction
    suspend fun snapshot(): MigrationGrammarRawSnapshot = MigrationGrammarRawSnapshot(
        packs = packRows(),
        lines = lineRows(),
        points = pointRows(),
        hiddenPoints = hiddenPointRows(),
        lyricLines = lyricLineRows(),
        orphanRowCount = orphanRowCount(),
    )
}
