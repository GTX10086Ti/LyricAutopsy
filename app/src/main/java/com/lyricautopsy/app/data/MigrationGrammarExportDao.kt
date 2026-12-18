package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * One `grammar_packs` row, addressed by the stable `(trackExternalUuid,
 * versionUuid)` pair it is keyed by. No local pack id is projected.
 */
data class MigrationGrammarPackExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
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

/** One `grammar_pack_lines` row with its pack's stable track + version scope. */
data class MigrationGrammarLineExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "text") val text: String?,
    @ColumnInfo(name = "textHash") val textHash: String?,
    @ColumnInfo(name = "language") val language: String?,
)

/** One `grammar_pack_points` row resolved to track + version + line key. */
data class MigrationGrammarPointExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "type") val type: String,
    @ColumnInfo(name = "quote") val quote: String,
    @ColumnInfo(name = "explanation") val explanation: String,
    @ColumnInfo(name = "order") val order: Int,
    @ColumnInfo(name = "pointKey") val pointKey: String,
)

/**
 * One learner override marker: "this hint of this song version is hidden".
 * [createdAt] is carried so an unbound marker (one whose version owns no pack)
 * can still be restored with its own timestamp. [versionUuid] scopes the
 * marker to its owning lyric version.
 */
data class MigrationHiddenGrammarPointExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "pointKey") val pointKey: String,
    @ColumnInfo(name = "createdAt") val createdAt: Long,
)

/** The current lyrics of one (track, version) that owns a Grammar Pack. */
data class MigrationGrammarLyricLineExportRow(
    @ColumnInfo(name = "trackExternalUuid") val trackExternalUuid: String,
    @ColumnInfo(name = "versionUuid") val versionUuid: String,
    @ColumnInfo(name = "lineKey") val lineKey: String,
    @ColumnInfo(name = "lineOrder") val lineOrder: Int,
    @ColumnInfo(name = "normalizedText") val normalizedText: String,
    @ColumnInfo(name = "language") val language: String?,
    @ColumnInfo(name = "validityState") val validityState: String,
)

data class MigrationGrammarRawSnapshot(
    val packs: List<MigrationGrammarPackExportRow>,
    val lines: List<MigrationGrammarLineExportRow>,
    val points: List<MigrationGrammarPointExportRow>,
    val hiddenPoints: List<MigrationHiddenGrammarPointExportRow>,
    val lyricLines: List<MigrationGrammarLyricLineExportRow>,
    val orphanRowCount: Int,
)

/**
 * T16.6/Ticket 16's dedicated read-only seam over the Grammar Pack source
 * layer. All reads run inside one Room transaction so the packs, children,
 * markers and lyrics describe a single point in time; nothing here writes.
 */
@Dao
interface MigrationGrammarExportDao {
    @Query(
        "SELECT gp.trackExternalUuid AS trackExternalUuid, " +
            "gp.versionUuid AS versionUuid, " +
            "gp.schemaVersion AS schemaVersion, gp.source AS source, gp.model AS model, " +
            "gp.promptVersion AS promptVersion, " +
            "gp.explanationLanguage AS explanationLanguage, " +
            "gp.lyricsFingerprint AS lyricsFingerprint, " +
            "gp.trackFingerprint AS trackFingerprint, " +
            "gp.primaryLanguage AS primaryLanguage, gp.batchIndex AS batchIndex, " +
            "gp.batchTotal AS batchTotal, gp.packGeneratedAt AS packGeneratedAt, " +
            "gp.importedAt AS importedAt " +
            "FROM grammar_packs gp " +
            "ORDER BY gp.trackExternalUuid ASC, gp.versionUuid ASC",
    )
    suspend fun packRows(): List<MigrationGrammarPackExportRow>

    @Query(
        "SELECT gp.trackExternalUuid AS trackExternalUuid, gp.versionUuid AS versionUuid, " +
            "gpl.lineKey AS lineKey, " +
            "gpl.lineOrder AS lineOrder, gpl.text AS text, gpl.textHash AS textHash, " +
            "gpl.language AS language " +
            "FROM grammar_pack_lines gpl JOIN grammar_packs gp ON gp.id = gpl.packId " +
            "ORDER BY gp.trackExternalUuid ASC, gp.versionUuid ASC, " +
            "gpl.lineOrder ASC, gpl.lineKey ASC",
    )
    suspend fun lineRows(): List<MigrationGrammarLineExportRow>

    @Query(
        "SELECT gp.trackExternalUuid AS trackExternalUuid, gp.versionUuid AS versionUuid, " +
            "gpl.lineKey AS lineKey, " +
            "gpp.type AS type, gpp.quote AS quote, gpp.explanation AS explanation, " +
            "gpp.`order` AS `order`, gpp.pointKey AS pointKey " +
            "FROM grammar_pack_points gpp " +
            "JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId " +
            "JOIN grammar_packs gp ON gp.id = gpl.packId " +
            "ORDER BY gp.trackExternalUuid ASC, gp.versionUuid ASC, gpl.lineOrder ASC, " +
            "gpp.`order` ASC, gpp.pointKey ASC",
    )
    suspend fun pointRows(): List<MigrationGrammarPointExportRow>

    @Query(
        "SELECT h.trackExternalUuid AS trackExternalUuid, h.versionUuid AS versionUuid, " +
            "h.lineKey AS lineKey, h.pointKey AS pointKey, h.createdAt AS createdAt " +
            "FROM hidden_grammar_points h " +
            "ORDER BY h.trackExternalUuid ASC, h.versionUuid ASC, h.lineKey ASC, " +
            "h.pointKey ASC",
    )
    suspend fun hiddenPointRows(): List<MigrationHiddenGrammarPointExportRow>

    /**
     * The lyrics of every (track, version) that owns a pack: the input of the
     * per-version state derivation.
     */
    @Query(
        "SELECT t.externalUuid AS trackExternalUuid, ll.versionUuid AS versionUuid, " +
            "ll.lineKey AS lineKey, ll.lineOrder AS lineOrder, " +
            "ll.normalizedText AS normalizedText, ll.language AS language, " +
            "ll.validityState AS validityState " +
            "FROM lyric_lines ll JOIN tracks t ON t.id = ll.trackId " +
            "WHERE EXISTS (SELECT 1 FROM grammar_packs gp " +
            "  WHERE gp.trackExternalUuid = t.externalUuid AND gp.versionUuid = ll.versionUuid) " +
            "ORDER BY t.externalUuid ASC, ll.versionUuid ASC, ll.lineOrder ASC",
    )
    suspend fun lyricLineRows(): List<MigrationGrammarLyricLineExportRow>

    /**
     * Rows the joins above would drop: a line without its pack, a point without
     * its line, and a hidden marker whose track or lyric version is gone.
     */
    @Query(
        "SELECT " +
            "(SELECT COUNT(*) FROM grammar_pack_lines gpl " +
            "LEFT JOIN grammar_packs gp ON gp.id = gpl.packId WHERE gp.id IS NULL) + " +
            "(SELECT COUNT(*) FROM grammar_pack_points gpp " +
            "LEFT JOIN grammar_pack_lines gpl ON gpl.id = gpp.lineId WHERE gpl.id IS NULL) + " +
            "(SELECT COUNT(*) FROM hidden_grammar_points h " +
            "LEFT JOIN tracks t ON t.externalUuid = h.trackExternalUuid " +
            "LEFT JOIN lyric_versions v ON v.trackId = t.id AND v.versionUuid = h.versionUuid " +
            "WHERE t.id IS NULL OR v.versionUuid IS NULL)",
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
