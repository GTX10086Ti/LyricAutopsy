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
 * [replaceLinePoints] keeps T14.7's per-line write contract; [commitAll] is the
 * T14.9 whole-import path used by the coordinator.
 */
class GrammarPackRoomSink(
    private val dao: GrammarPackDao,
    private val pack: GrammarPack,
    private val source: String = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
    private val importedAt: Long = System.currentTimeMillis(),
    /** Optional explicit target version; null resolves the Song's active state. */
    private val versionUuid: String? = null,
) : GrammarPackSink {
    // The pack's document order is the line order; GrammarLine itself carries
    // no ordinal because the array position already is that ordinal. Shared with
    // the coordinator's projection so both agree that the first occurrence of a
    // duplicated lineKey owns it.
    private val linesByKey: Map<String, Pair<Int, GrammarLine>> = grammarPackLineOrder(pack)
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

    /**
     * Writes a whole accepted batch through [GrammarPackDao.applyImport].
     *
     * This is deliberately an extra method rather than a change to
     * [GrammarPackSink]: T14.7's session keeps its per-line contract and tests.
     * The DAO transaction covers provenance and every line together, so a
     * failure here leaves the old pack untouched; the cached id is only updated
     * after the transaction succeeds.
     */
    suspend fun commitAll(trackId: Long, lines: List<GrammarLinePersistence>): Long {
        val uuid = requireTrackUuid(trackId)
        val targetVersion = requireVersionUuid(trackId)
        return dao.applyImportForVersion(uuid, targetVersion, metadata, importedAt, lines)
            .also { packId = it }
    }

    override suspend fun replaceLinePoints(
        trackId: Long,
        lineKey: String,
        points: List<StoredGrammarPoint>,
    ) {
        val uuid = requireTrackUuid(trackId)
        val targetVersion = requireVersionUuid(trackId)
        // Refresh provenance on the first write of this session, but never
        // delete children: accepted lines are overwritten below, skipped lines
        // keep the hints a previous import left there. A repeated confirm
        // reuses the cached row without stamping a new import time.
        val liveId = dao.packIdForVersion(uuid, targetVersion)
        val cachedId = packId
        val id = when {
            cachedId == null || liveId == null ->
                dao.upsertPackMetadataForVersion(uuid, targetVersion, metadata, importedAt)
                    .also { packId = it }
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

    /**
     * Resolves the track's external UUID and refuses a mismatch.
     *
     * Both write paths guard the same invariant, so a pack exported for one song
     * cannot be attached to another. A missing track and a wrong UUID share one
     * message on purpose: the caller only learns that this pack is not for this
     * track.
     */
    private suspend fun requireTrackUuid(trackId: Long): String {
        val externalUuid = requireNotNull(dao.externalUuidForTrack(trackId)) {
            "Grammar Pack manifest does not match track $trackId"
        }
        require(externalUuid == pack.manifest.trackExternalUuid) {
            "Grammar Pack manifest does not match track $trackId"
        }
        return externalUuid
    }

    /**
     * Resolves the owned target version: an explicit version must belong to
     * the Song; otherwise the Song's active state is used. A Song without state
     * is an integrity error and never falls back to a newest version.
     */
    private suspend fun requireVersionUuid(trackId: Long): String {
        val explicit = versionUuid
        if (explicit != null) {
            require(explicit.isNotBlank()) { "Grammar Pack version UUID must not be blank" }
            require(dao.versionExistsForTrack(trackId, explicit)) {
                "Grammar Pack version $explicit is not owned by track $trackId"
            }
            return explicit
        }
        return requireNotNull(dao.activeVersionUuidForTrack(trackId)) {
            "Track $trackId has no track_lyric_state row"
        }
    }
}
