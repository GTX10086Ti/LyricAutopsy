package com.lyricautopsy.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Flat read shape of one persisted grammar point, including its parent's stable
 * line key. The DAO keeps this in the data layer: the grammar package owns the
 * import-facing [StoredGrammarPoint] equivalent, and the sink maps between them.
 */
data class StoredGrammarPointRow(
    val lineKey: String,
    val type: String,
    val quote: String,
    val explanation: String,
    val order: Int,
)

/**
 * One hint of one lyric line of a song, in the shape the hint list renders (T15).
 *
 * [pointKey] is the stored `grammar_pack_points.pointKey`, i.e. the stable
 * `<lineKey>#<type>#<quote>#<order>` identity the learner's
 * `hidden_grammar_points` markers are keyed by. It is read from the row, never
 * recomputed here: a re-derivation could drift from what an import actually
 * stored, and then a hidden hint would silently reappear.
 *
 * [lineOrder] is the pack's own line order — the number the hint list shows next
 * to the quoted lyric line — and is not the point's `order` (that one only sorts
 * the hints inside a line).
 */
data class GrammarHintRow(
    val lineKey: String,
    val lineOrder: Int,
    val type: String,
    val quote: String,
    val explanation: String,
    val pointOrder: Int,
    val pointKey: String,
)

/**
 * Source-layer storage for Grammar Packs.
 *
 * Every write here touches only `grammar_packs`, `grammar_pack_lines` and
 * `grammar_pack_points`; the learner override tables are never modified. A
 * track has at most one pack row (unique `trackExternalUuid`), and cascading
 * foreign keys remove all lines/points only when that row is explicitly
 * [deletePack]-ed. A re-import updates provenance in place through
 * [upsertPackMetadata] and overwrites accepted lines one by one, so lines the
 * new pack skipped keep their old hints (T14.7 AC1).
 *
 * The two compound transactions are the atomic unit available in T14.8:
 * [upsertPackMetadata] keeps one provenance row, and
 * [replaceLinePointsInPack] swaps one line. T14.9 adds [applyImport], which wraps
 * both in one transaction so a whole import can roll back without undoing the
 * previous pack's untouched lines.
 */
@Dao
interface GrammarPackDao {
    @Query(
        "SELECT gp.* FROM grammar_packs gp " +
            "JOIN tracks t ON t.externalUuid = gp.trackExternalUuid " +
            "JOIN track_lyric_state s ON s.trackId = t.id AND s.activeVersionUuid = gp.versionUuid " +
            "WHERE gp.trackExternalUuid = :trackExternalUuid LIMIT 1",
    )
    fun observePack(trackExternalUuid: String): Flow<GrammarPackEntity?>

    @Query(
        "SELECT * FROM grammar_pack_lines WHERE packId = :packId " +
            "ORDER BY lineOrder ASC, lineKey ASC",
    )
    fun observeLines(packId: Long): Flow<List<GrammarPackLineEntity>>

    @Query(
        "SELECT * FROM grammar_pack_points WHERE lineId = :lineId " +
            "ORDER BY `order` ASC, id ASC",
    )
    fun observePoints(lineId: Long): Flow<List<GrammarPackPointEntity>>

    /**
     * The line keys of this pack that hold at least one point (T14.10).
     *
     * One JOIN instead of a per-line point query, so deriving the pack state for
     * a long song is a single observable query rather than N+1. A line whose
     * points were all refused by validation has no row here and therefore does
     * not count as covered.
     */
    @Query(
        "SELECT DISTINCT gpl.lineKey AS lineKey FROM grammar_pack_lines gpl " +
            "JOIN grammar_pack_points gpp ON gpp.lineId = gpl.id " +
            "WHERE gpl.packId = :packId",
    )
    fun observeCoveredLineKeys(packId: Long): Flow<List<String>>

    /**
     * Reads the stable identity of a local track. The sink checks it against the
     * pack manifest before writing, so a mismatched/foreign pack never lands on
     * a different song.
     */
    @Query("SELECT externalUuid FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun externalUuidForTrack(trackId: Long): String?

    /** Active version UUID of a local Song; missing state is an integrity error. */
    @Query("SELECT activeVersionUuid FROM track_lyric_state WHERE trackId = :trackId LIMIT 1")
    suspend fun activeVersionUuidForTrack(trackId: Long): String?

    @Query(
        "SELECT s.activeVersionUuid FROM track_lyric_state s " +
            "JOIN tracks t ON t.id = s.trackId " +
            "WHERE t.externalUuid = :trackExternalUuid LIMIT 1",
    )
    suspend fun activeVersionUuidForTrackExternal(trackExternalUuid: String): String?

    @Query(
        "SELECT EXISTS(SELECT 1 FROM lyric_versions " +
            "WHERE trackId = :trackId AND versionUuid = :versionUuid)",
    )
    suspend fun versionExistsForTrack(trackId: Long, versionUuid: String): Boolean

    @Query(
        "SELECT EXISTS(SELECT 1 FROM lyric_versions v " +
            "JOIN tracks t ON t.id = v.trackId " +
            "WHERE t.externalUuid = :trackExternalUuid AND v.versionUuid = :versionUuid)",
    )
    suspend fun versionOwnedByTrackUuid(trackExternalUuid: String, versionUuid: String): Boolean

    @Query(
        "SELECT gpl.lineKey AS lineKey, gpp.type AS type, gpp.quote AS quote, " +
            "gpp.explanation AS explanation, gpp.`order` AS `order` " +
            "FROM grammar_packs gp " +
            "JOIN grammar_pack_lines gpl ON gpl.packId = gp.id " +
            "JOIN grammar_pack_points gpp ON gpp.lineId = gpl.id " +
            "WHERE gp.trackExternalUuid = " +
            "(SELECT externalUuid FROM tracks WHERE id = :trackId LIMIT 1) " +
            "AND gp.versionUuid = " +
            "(SELECT activeVersionUuid FROM track_lyric_state WHERE trackId = :trackId LIMIT 1) " +
            "ORDER BY gpl.lineOrder ASC, gpl.lineKey ASC, gpp.`order` ASC, gpp.id ASC",
    )
    suspend fun pointsForTrack(trackId: Long): List<StoredGrammarPointRow>

    /**
     * Every hint of this song in reading order (T15), read-only.
     *
     * One JOIN ordered by lyric line then point, so the hint list needs no
     * per-line query (the same N+1 avoidance [observeCoveredLineKeys] follows).
     * The track is resolved through its external UUID — the identity a pack is
     * stored under — so a re-parsed song with new local ids still finds its own
     * hints.
     *
     * Age is not part of this query: a pack whose lyrics changed is still
     * readable, and the screen decides what to warn about (T15 AC3). Filtering
     * here would hide exactly the hints the learner is told are stale.
     */
    @Query(
        "SELECT gpl.lineKey AS lineKey, gpl.lineOrder AS lineOrder, gpp.type AS type, " +
            "gpp.quote AS quote, gpp.explanation AS explanation, gpp.`order` AS pointOrder, " +
            "gpp.pointKey AS pointKey FROM grammar_packs gp " +
            "JOIN grammar_pack_lines gpl ON gpl.packId = gp.id " +
            "JOIN grammar_pack_points gpp ON gpp.lineId = gpl.id " +
            "WHERE gp.trackExternalUuid = " +
            "(SELECT externalUuid FROM tracks WHERE id = :trackId LIMIT 1) " +
            "AND gp.versionUuid = " +
            "(SELECT activeVersionUuid FROM track_lyric_state WHERE trackId = :trackId LIMIT 1) " +
            "ORDER BY gpl.lineOrder ASC, gpp.`order` ASC, gpp.id ASC",
    )
    fun observeHintsForTrack(trackId: Long): Flow<List<GrammarHintRow>>

    @Query(
        "SELECT gp.id FROM grammar_packs gp " +
            "JOIN tracks t ON t.externalUuid = gp.trackExternalUuid " +
            "JOIN track_lyric_state s ON s.trackId = t.id AND s.activeVersionUuid = gp.versionUuid " +
            "WHERE gp.trackExternalUuid = :trackExternalUuid LIMIT 1",
    )
    suspend fun packIdFor(trackExternalUuid: String): Long?

    @Query(
        "SELECT id FROM grammar_packs " +
            "WHERE trackExternalUuid = :trackExternalUuid AND versionUuid = :versionUuid LIMIT 1",
    )
    suspend fun packIdForVersion(trackExternalUuid: String, versionUuid: String): Long?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPack(pack: GrammarPackEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLine(line: GrammarPackLineEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPoint(point: GrammarPackPointEntity): Long

    @Query(
        "DELETE FROM grammar_packs WHERE trackExternalUuid = :trackExternalUuid " +
            "AND versionUuid = (SELECT s.activeVersionUuid FROM track_lyric_state s " +
            "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = :trackExternalUuid LIMIT 1)",
    )
    suspend fun deletePack(trackExternalUuid: String)

    @Query(
        "DELETE FROM grammar_packs WHERE trackExternalUuid = :trackExternalUuid " +
            "AND versionUuid = :versionUuid",
    )
    suspend fun deletePackForVersion(trackExternalUuid: String, versionUuid: String)

    @Query("DELETE FROM grammar_pack_lines WHERE packId = :packId AND lineKey = :lineKey")
    suspend fun deleteLine(packId: Long, lineKey: String)

    /**
     * Refreshes provenance of the pack already attached to this track. It never
     * touches `grammar_pack_lines` or `grammar_pack_points`: accepted lines are
     * overwritten separately by [replaceLinePointsInPack], and skipped lines
     * keep the hints they already had.
     */
    @Query(
        "UPDATE grammar_packs SET " +
            "schemaVersion = :schemaVersion, source = :source, model = :model, " +
            "promptVersion = :promptVersion, " +
            "explanationLanguage = :explanationLanguage, " +
            "lyricsFingerprint = :lyricsFingerprint, " +
            "trackFingerprint = :trackFingerprint, " +
            "primaryLanguage = :primaryLanguage, batchIndex = :batchIndex, " +
            "batchTotal = :batchTotal, packGeneratedAt = :packGeneratedAt, " +
            "importedAt = :importedAt " +
            "WHERE trackExternalUuid = :trackExternalUuid " +
            "AND versionUuid = (SELECT s.activeVersionUuid FROM track_lyric_state s " +
            "JOIN tracks t ON t.id = s.trackId WHERE t.externalUuid = :trackExternalUuid LIMIT 1)",
    )
    suspend fun updatePackMetadata(
        trackExternalUuid: String,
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

    @Query(
        "UPDATE grammar_packs SET " +
            "schemaVersion = :schemaVersion, source = :source, model = :model, " +
            "promptVersion = :promptVersion, " +
            "explanationLanguage = :explanationLanguage, " +
            "lyricsFingerprint = :lyricsFingerprint, " +
            "trackFingerprint = :trackFingerprint, " +
            "primaryLanguage = :primaryLanguage, batchIndex = :batchIndex, " +
            "batchTotal = :batchTotal, packGeneratedAt = :packGeneratedAt, " +
            "importedAt = :importedAt " +
            "WHERE trackExternalUuid = :trackExternalUuid AND versionUuid = :versionUuid",
    )
    suspend fun updatePackMetadataForVersion(
        trackExternalUuid: String,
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

    /**
     * Keeps exactly one provenance row for the Song's active version and returns
     * its id. Legacy call sites that lack a version resolve the active state;
     * a Song without state is an integrity error, never a fallback.
     */
    @Transaction
    suspend fun upsertPackMetadata(
        trackExternalUuid: String,
        metadata: GrammarPackMetadata,
        importedAt: Long,
    ): Long {
        val versionUuid = activeVersionUuidForTrackExternal(trackExternalUuid)
            ?: error("Song $trackExternalUuid has no track_lyric_state row")
        return upsertPackMetadataForVersion(trackExternalUuid, versionUuid, metadata, importedAt)
    }

    /** Explicit-version variant of [upsertPackMetadata]; never writes an empty version UUID. */
    @Transaction
    suspend fun upsertPackMetadataForVersion(
        trackExternalUuid: String,
        versionUuid: String,
        metadata: GrammarPackMetadata,
        importedAt: Long,
    ): Long {
        require(versionUuid.isNotBlank()) { "Grammar Pack version UUID must not be blank" }
        require(versionOwnedByTrackUuid(trackExternalUuid, versionUuid)) {
            "Grammar Pack version $versionUuid is not owned by Song $trackExternalUuid"
        }
        val existingId = packIdForVersion(trackExternalUuid, versionUuid)
        if (existingId != null) {
            updatePackMetadataForVersion(
                trackExternalUuid = trackExternalUuid,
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
                importedAt = importedAt,
            )
            return existingId
        }
        return insertPack(
            GrammarPackEntity(
                trackExternalUuid = trackExternalUuid,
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
                importedAt = importedAt,
                versionUuid = versionUuid,
            ),
        )
    }

    /**
     * Atomic boundary for one complete Grammar Pack import (T14.9) against the
     * Song's active version. Provenance is refreshed first, then each accepted
     * line is replaced in turn. Because the whole method is one Room
     * transaction, a failure anywhere rolls every line and the provenance back.
     */
    @Transaction
    suspend fun applyImport(
        trackExternalUuid: String,
        metadata: GrammarPackMetadata,
        importedAt: Long,
        lines: List<GrammarLinePersistence>,
    ): Long = applyImportForVersion(
        trackExternalUuid = trackExternalUuid,
        versionUuid = activeVersionUuidForTrackExternal(trackExternalUuid)
            ?: error("Song $trackExternalUuid has no track_lyric_state row"),
        metadata = metadata,
        importedAt = importedAt,
        lines = lines,
    )

    /** Explicit-version atomic import; the version must be owned by the Song. */
    @Transaction
    suspend fun applyImportForVersion(
        trackExternalUuid: String,
        versionUuid: String,
        metadata: GrammarPackMetadata,
        importedAt: Long,
        lines: List<GrammarLinePersistence>,
    ): Long {
        require(versionUuid.isNotBlank()) { "Grammar Pack version UUID must not be blank" }
        require(versionOwnedByTrackUuid(trackExternalUuid, versionUuid)) {
            "Grammar Pack version $versionUuid is not owned by Song $trackExternalUuid"
        }
        val packId = upsertPackMetadataForVersion(trackExternalUuid, versionUuid, metadata, importedAt)
        for (line in lines) {
            replaceLinePointsInPack(packId, line, line.points)
        }
        return packId
    }

    /**
     * Atomically replaces every point of one line. The delete relies on the
     * cascade to remove the old points, then the accepted points are inserted
     * with their stable keys. A failed point insert rolls the whole line back.
     */
    @Transaction
    suspend fun replaceLinePointsInPack(
        packId: Long,
        line: GrammarLinePersistence,
        points: List<GrammarPointPersistence>,
    ) {
        deleteLine(packId, line.lineKey)
        val lineId = insertLine(line.copy(points = points).toEntity(packId))
        for (point in points) {
            insertPoint(point.toEntity(lineId, line.lineKey))
        }
    }
}

private fun GrammarLinePersistence.toEntity(packId: Long) = GrammarPackLineEntity(
    packId = packId,
    lineKey = lineKey,
    lineOrder = lineOrder,
    text = text,
    textHash = textHash,
    language = language,
)

private fun GrammarPointPersistence.toEntity(lineId: Long, lineKey: String) = GrammarPackPointEntity(
    lineId = lineId,
    type = type,
    quote = quote,
    explanation = explanation,
    order = order,
    pointKey = grammarPointKey(lineKey, type, quote, order),
)
