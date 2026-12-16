package com.lyricautopsy.app.data

import androidx.annotation.VisibleForTesting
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
 * Raised inside a pack write transaction when the targeted lyric version is
 * not the Song's current active version (or its `track_lyric_state` row is
 * missing). The write transaction rolls back; [com.lyricautopsy.app.grammar.GrammarPackRoomSink]
 * translates it into a target rejection so callers never report a stale
 * target as a database failure.
 */
class LyricVersionNotActiveException(message: String) : IllegalStateException(message)

/**
 * Source-layer storage for Grammar Packs, scoped per `(trackExternalUuid,
 * versionUuid)` pair (ticket 13: one Song can hold one pack per lyric version).
 *
 * Every write here touches only `grammar_packs`, `grammar_pack_lines` and
 * `grammar_pack_points`; the learner override tables are never modified. A
 * track/version pair holds at most one pack row (unique
 * `trackExternalUuid` + `versionUuid`), and cascading foreign keys remove all
 * lines/points only when that row is explicitly [deletePackForVersion]-ed or
 * its owning lyric version is deleted. A re-import refreshes provenance in
 * place and overwrites accepted lines one by one, so lines the new pack
 * skipped keep their old hints (T14.7 AC1).
 *
 * Every write transaction ([upsertPackMetadataForVersion],
 * [replaceLinePointsForVersion], [applyImportForVersion]) validates inside the
 * transaction that the target version is still owned by the Song and is its
 * live active version, so a stale response can never land after a switch.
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

    /** Exact-version read (ticket 13): never falls back to the active version. */
    @Query(
        "SELECT * FROM grammar_packs WHERE trackExternalUuid = :trackExternalUuid " +
            "AND versionUuid = :versionUuid LIMIT 1",
    )
    fun observePackForVersion(
        trackExternalUuid: String,
        versionUuid: String,
    ): Flow<GrammarPackEntity?>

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

    /**
     * Active-version convenience read: only tests use it to inspect the
     * current hints; production reads go through [pointsForTrackVersion] with
     * an explicitly captured version.
     */
    @VisibleForTesting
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
     * Points of one explicit `(trackExternalUuid, versionUuid)` pack, never
     * resolved through the active state. Replacement previews read the version
     * they captured, so a switch mid-session cannot diff against another
     * version's hints.
     */
    @Query(
        "SELECT gpl.lineKey AS lineKey, gpp.type AS type, gpp.quote AS quote, " +
            "gpp.explanation AS explanation, gpp.`order` AS `order` " +
            "FROM grammar_packs gp " +
            "JOIN grammar_pack_lines gpl ON gpl.packId = gp.id " +
            "JOIN grammar_pack_points gpp ON gpp.lineId = gpl.id " +
            "WHERE gp.trackExternalUuid = " +
            "(SELECT externalUuid FROM tracks WHERE id = :trackId LIMIT 1) " +
            "AND gp.versionUuid = :versionUuid " +
            "ORDER BY gpl.lineOrder ASC, gpl.lineKey ASC, gpp.`order` ASC, gpp.id ASC",
    )
    suspend fun pointsForTrackVersion(
        trackId: Long,
        versionUuid: String,
    ): List<StoredGrammarPointRow>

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

    /**
     * Deletes exactly one version's pack (ticket 13). There is deliberately no
     * active-resolving delete: a caller captures the target version first and
     * removes the exact pair, so a switch cannot delete another version's pack.
     */
    @Query(
        "DELETE FROM grammar_packs WHERE trackExternalUuid = :trackExternalUuid " +
            "AND versionUuid = :versionUuid",
    )
    suspend fun deletePackForVersion(trackExternalUuid: String, versionUuid: String)

    @Query("DELETE FROM grammar_pack_lines WHERE packId = :packId AND lineKey = :lineKey")
    suspend fun deleteLine(packId: Long, lineKey: String)

    /** Explicit-version metadata refresh; the only metadata update path. */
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
     * Keeps exactly one provenance row for the Song and version, and returns
     * its id. The pair is required and verified inside the transaction: the
     * version must be owned by the Song and still be its live active version,
     * so a stale target can never write another version's pack.
     */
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
        requireActiveVersionForWrite(trackExternalUuid, versionUuid)
        return upsertVersionPackRow(trackExternalUuid, versionUuid, metadata, importedAt)
    }

    /**
     * Atomic import into one explicit, owned and active lyric version
     * (ticket 13). Ownership and the live active version are re-checked inside
     * this transaction, provenance is refreshed first, then each accepted line
     * is replaced in turn. Because the whole method is one Room transaction, a
     * failure anywhere — including a stale active version — rolls every line
     * and the provenance back.
     */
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
        requireActiveVersionForWrite(trackExternalUuid, versionUuid)
        val packId = upsertVersionPackRow(trackExternalUuid, versionUuid, metadata, importedAt)
        for (line in lines) {
            replaceLinePointsInternal(packId, line, line.points)
        }
        return packId
    }

    /**
     * Atomically refreshes provenance and replaces one line's points for an
     * explicit, owned and active version (the T14.7 per-line write path).
     * Ownership and the live active version are validated inside the same
     * transaction, so a stale target writes neither provenance nor points.
     * Returns the pack row id that was written.
     */
    @Transaction
    suspend fun replaceLinePointsForVersion(
        trackExternalUuid: String,
        versionUuid: String,
        metadata: GrammarPackMetadata,
        importedAt: Long,
        line: GrammarLinePersistence,
        points: List<GrammarPointPersistence>,
    ): Long {
        require(versionUuid.isNotBlank()) { "Grammar Pack version UUID must not be blank" }
        require(versionOwnedByTrackUuid(trackExternalUuid, versionUuid)) {
            "Grammar Pack version $versionUuid is not owned by Song $trackExternalUuid"
        }
        requireActiveVersionForWrite(trackExternalUuid, versionUuid)
        val packId = upsertVersionPackRow(trackExternalUuid, versionUuid, metadata, importedAt)
        replaceLinePointsInternal(packId, line, points)
        return packId
    }
}

/**
 * Atomically replaces every point of one line inside the enclosing write
 * transaction. The delete relies on the cascade to remove the old points, then
 * the accepted points are inserted with their stable keys. Private to this
 * file's write transactions: callers must go through
 * [GrammarPackDao.upsertPackMetadataForVersion],
 * [GrammarPackDao.replaceLinePointsForVersion] or
 * [GrammarPackDao.applyImportForVersion] so ownership and the active version
 * are checked.
 */
private suspend fun GrammarPackDao.replaceLinePointsInternal(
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

/** Keeps one provenance row for the pair; callers validate ownership + active first. */
private suspend fun GrammarPackDao.upsertVersionPackRow(
    trackExternalUuid: String,
    versionUuid: String,
    metadata: GrammarPackMetadata,
    importedAt: Long,
): Long {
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
 * Re-checks inside the write transaction that [versionUuid] is still the
 * Song's live active version. A missing state row is treated as a mismatch
 * (never as permission to write), rolling the transaction back.
 */
private suspend fun GrammarPackDao.requireActiveVersionForWrite(
    trackExternalUuid: String,
    versionUuid: String,
) {
    val active = activeVersionUuidForTrackExternal(trackExternalUuid)
    if (active != versionUuid) {
        throw LyricVersionNotActiveException(
            if (active == null) {
                "目标歌词版本状态缺失，无法写入 Grammar Pack"
            } else {
                "目标歌词版本已切换，请重新预览后再导入"
            },
        )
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
