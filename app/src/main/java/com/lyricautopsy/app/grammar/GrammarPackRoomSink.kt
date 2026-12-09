package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.GrammarPackMetadata
import com.lyricautopsy.app.data.GrammarPointPersistence

/**
 * Room-backed [GrammarPackSink].
 *
 * The import execution layer only knows how to replace lines; provenance lives
 * on the pack manifest, which T14.7 deliberately never passed to the sink. This
 * adapter therefore holds the whole [GrammarPack] for one import session and
 * copies its manifest into `grammar_packs` on the first line write. [source] and
 * [importedAt] are fixed for the sink's lifetime: confirming the same session
 * twice reuses its pack row instead of stamping a new import time. A later
 * session updates that row's provenance but never deletes children, so skipped
 * lines keep their old hints (T14.7 AC1).
 *
 * The track's local id is resolved to its external UUID and checked against the
 * manifest, so a pack exported for one song cannot be attached to another.
 * Lines/points are written with the DAO's per-line transaction; whole-import
 * rollback remains T14.9's scope.
 */
class GrammarPackRoomSink(
    private val dao: GrammarPackDao,
    private val pack: GrammarPack,
    private val source: String = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
    private val importedAt: Long = System.currentTimeMillis(),
) : GrammarPackSink {
    // The pack's document order is the line order; GrammarLine itself carries
    // no ordinal because the array position already is that ordinal.
    private val linesByKey: Map<String, Pair<Int, GrammarLine>> =
        pack.lines.withIndex().associate { (index, line) -> line.lineKey to (index + 1 to line) }
    private val metadata: GrammarPackMetadata = GrammarPackMetadata(
        schemaVersion = pack.schemaVersion,
        source = source,
        model = pack.manifest.model,
        promptVersion = pack.manifest.promptVersion,
        explanationLanguage = pack.manifest.explanationLanguage,
        lyricsFingerprint = pack.manifest.lyricsFingerprint,
        trackFingerprint = pack.manifest.trackFingerprint,
        primaryLanguage = pack.manifest.primaryLanguage,
        batchIndex = pack.manifest.batchIndex,
        batchTotal = pack.manifest.batchTotal,
        packGeneratedAt = pack.manifest.generatedAt,
    )

    /** Cached after the first write so a repeated confirm never creates a second pack. */
    private var packId: Long? = null

    override suspend fun pointsFor(trackId: Long): Map<String, List<StoredGrammarPoint>> =
        dao.pointsForTrack(trackId)
            .groupBy { it.lineKey }
            .mapValues { (_, rows) ->
                rows.map { row ->
                    StoredGrammarPoint(
                        lineKey = row.lineKey,
                        type = row.type,
                        quote = row.quote,
                        explanation = row.explanation,
                        order = row.order,
                    )
                }
            }

    override suspend fun replaceLinePoints(
        trackId: Long,
        lineKey: String,
        points: List<StoredGrammarPoint>,
    ) {
        val externalUuid = dao.externalUuidForTrack(trackId)
        require(externalUuid == pack.manifest.trackExternalUuid) {
            "Grammar Pack manifest does not match track $trackId"
        }

        val uuid = requireNotNull(externalUuid)
        // Refresh provenance on the first write of this session, but never
        // delete children: accepted lines are overwritten below, skipped lines
        // keep the hints a previous import left there. A repeated confirm
        // reuses the cached row without stamping a new import time.
        val liveId = dao.packIdFor(uuid)
        val cachedId = packId
        val id = when {
            cachedId == null || liveId == null ->
                dao.upsertPackMetadata(uuid, metadata, importedAt).also { packId = it }
            cachedId != liveId -> {
                // Another sink swapped the pack row under us. Follow the live
                // row so the line insert does not fail on a stale FK, without
                // overwriting that session's provenance.
                packId = liveId
                liveId
            }
            else -> cachedId
        }

        val storedLine = linesByKey[lineKey]
        val persistence = GrammarLinePersistence(
            lineKey = lineKey,
            lineOrder = storedLine?.first ?: Int.MAX_VALUE,
            text = storedLine?.second?.text,
            textHash = storedLine?.second?.textHash,
            language = storedLine?.second?.language,
            points = points.map { point ->
                GrammarPointPersistence(
                    type = point.type,
                    quote = point.quote,
                    explanation = point.explanation,
                    order = point.order,
                )
            },
        )
        dao.replaceLinePointsInPack(id, persistence, persistence.points)
    }
}
