package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.GrammarPackMetadata
import com.lyricautopsy.app.data.GrammarPointPersistence
import com.lyricautopsy.app.data.LyricVersionNotActiveException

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
 * T14.9 whole-import path used by the coordinator. Both write through a single
 * DAO transaction that re-checks the target lyric version is still the Song's
 * live active version, so a switch between the pre-check and the write can
 * never land a pack on a newly selected version.
 */
/**
 * Raised when the captured target version can no longer receive a pack write:
 * blank, not owned, no longer active, a v2 pack that names another version, or
 * a write transaction that finds the version is no longer the live active one.
 * The coordinators catch it before their generic failure branch so a stale
 * target is reported as a rejection, never as a database error.
 *
 * Other failures — a missing/foreign track row, a unique-index violation, or
 * any other database error — surface as their own exceptions (for example
 * [IllegalArgumentException] or SQLite constraint errors) and are reported as
 * failures rather than target rejections.
 */
class GrammarPackTargetRejectedException(message: String) : IllegalStateException(message)

class GrammarPackRoomSink(
    private val dao: GrammarPackDao,
    private val pack: GrammarPack,
    /** Target lyric version captured before preview; required, never resolved lazily. */
    private val versionUuid: String,
    private val source: String = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
    private val importedAt: Long = System.currentTimeMillis(),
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

    override suspend fun pointsFor(trackId: Long): Map<String, List<StoredGrammarPoint>> =
        dao.pointsForTrackVersion(trackId, versionUuid)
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
     * Writes a whole accepted batch through [GrammarPackDao.applyImportForVersion].
     *
     * This is deliberately an extra method rather than a change to
     * [GrammarPackSink]: T14.7's session keeps its per-line contract and tests.
     * The DAO transaction covers active-target validation, provenance and every
     * line together, so a failure here leaves the old pack untouched. A data
     * layer target rejection is rethrown as [GrammarPackTargetRejectedException]
     * so the coordinator reports Rejected instead of Failed.
     */
    suspend fun commitAll(trackId: Long, lines: List<GrammarLinePersistence>): Long {
        val uuid = requireTrackUuid(trackId)
        val targetVersion = requireVersionUuid(trackId)
        return try {
            dao.applyImportForVersion(uuid, targetVersion, metadata, importedAt, lines)
        } catch (rejection: LyricVersionNotActiveException) {
            throw targetRejected(rejection)
        } catch (rejection: IllegalArgumentException) {
            throw targetRejected(rejection)
        }
    }

    override suspend fun replaceLinePoints(
        trackId: Long,
        lineKey: String,
        points: List<StoredGrammarPoint>,
    ) {
        val uuid = requireTrackUuid(trackId)
        val targetVersion = requireVersionUuid(trackId)
        // Provenance refresh and the one-line replacement share a single
        // transaction (and the same in-transaction active check). The write
        // never deletes children, so skipped lines keep the hints a previous
        // import left there. A repeated confirm reuses the pack row and stamps
        // the sink's fixed import time rather than a new one.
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
        try {
            dao.replaceLinePointsForVersion(
                trackExternalUuid = uuid,
                versionUuid = targetVersion,
                metadata = metadata,
                importedAt = importedAt,
                line = persistence,
                points = persistence.points,
            )
        } catch (rejection: LyricVersionNotActiveException) {
            throw targetRejected(rejection)
        } catch (rejection: IllegalArgumentException) {
            throw targetRejected(rejection)
        }
    }

    /**
     * Resolves the track's external UUID and refuses a mismatch.
     *
     * Both write paths guard the same invariant, so a pack exported for one song
     * cannot be attached to another. A missing track and a wrong UUID share one
     * message on purpose: the caller only learns that this pack is not for this
     * track. These checks run before the try block that maps target rejections,
     * so a broken identity still fails loudly as [IllegalArgumentException].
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
     * Revalidates the captured target at apply time: the version must be
     * non-blank, still owned by the Song, still the Song's active version and —
     * for a v2 pack — exactly the version the manifest names. Every failure in
     * this pre-check is a [GrammarPackTargetRejectedException] raised before
     * any write. The DAO write transaction then re-checks ownership and the
     * active version again, so a switch between this read and the write is
     * still rejected atomically.
     */
    private suspend fun requireVersionUuid(trackId: Long): String {
        val explicit = versionUuid
        if (explicit.isBlank()) {
            throw GrammarPackTargetRejectedException("Grammar Pack 目标歌词版本未确认")
        }
        if (!dao.versionExistsForTrack(trackId, explicit)) {
            throw GrammarPackTargetRejectedException(
                "Grammar Pack 目标歌词版本不属于当前歌曲",
            )
        }
        val active = dao.activeVersionUuidForTrack(trackId)
            ?: throw GrammarPackTargetRejectedException(
                "目标歌词版本状态缺失，请重新打开歌曲后再导入",
            )
        if (active != explicit) {
            throw GrammarPackTargetRejectedException(
                "目标歌词版本已切换，请重新预览后再导入",
            )
        }
        val packVersion = pack.manifest.versionUuid
        if (pack.schemaVersion >= GRAMMAR_PACK_SCHEMA_VERSION && packVersion.isNullOrBlank()) {
            throw GrammarPackTargetRejectedException("Grammar Pack 缺少 versionUuid")
        }
        if (packVersion != null && packVersion != explicit) {
            throw GrammarPackTargetRejectedException(
                "Grammar Pack 属于另一个歌词版本，不能写入当前目标版本",
            )
        }
        return explicit
    }

    /** Maps a data-layer target rejection to the sink's rejection contract. */
    private fun targetRejected(rejection: Exception): GrammarPackTargetRejectedException =
        GrammarPackTargetRejectedException(
            rejection.message ?: "目标歌词版本已切换，请重新预览后再导入",
        )
}
