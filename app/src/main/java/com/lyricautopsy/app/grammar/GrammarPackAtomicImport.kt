package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPointPersistence
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.GRAMMAR_PACK_SOURCE_EXTERNAL_LLM
import com.lyricautopsy.app.data.GrammarPackDao
import kotlinx.coroutines.CancellationException

/**
 * The single write seam a whole-import coordinator needs (T14.9).
 *
 * Production hands this to [RoomGrammarPackAtomicWriter], which reaches
 * [GrammarPackDao.applyImportForVersion] through [GrammarPackRoomSink.commitAll].
 * Tests use a fake writer that records calls and can simulate transaction
 * rollback. The old [GrammarPackSink.replaceLinePoints] path is intentionally
 * kept: the coordinator never goes through [GrammarPackImportSession], and the
 * Room sink's per-line path now shares the same active-version write checks.
 */
interface GrammarPackAtomicWriter {
    /** Applies one already-planned batch and returns the persisted pack id. */
    suspend fun write(
        trackId: Long,
        pack: GrammarPack,
        lines: List<GrammarLinePersistence>,
    ): Long
}

/** Room-backed [GrammarPackAtomicWriter], with one fixed provenance stamp. */
class RoomGrammarPackAtomicWriter(
    private val dao: GrammarPackDao,
    /** Target lyric version captured before preview; required, never resolved lazily. */
    private val versionUuid: String,
    private val source: String = GRAMMAR_PACK_SOURCE_EXTERNAL_LLM,
    private val importedAt: Long = System.currentTimeMillis(),
) : GrammarPackAtomicWriter {
    override suspend fun write(
        trackId: Long,
        pack: GrammarPack,
        lines: List<GrammarLinePersistence>,
    ): Long = GrammarPackRoomSink(dao, pack, versionUuid, source, importedAt)
        .commitAll(trackId, lines)
}

/**
 * Every terminal outcome of an atomic import attempt.
 *
 * [Rejected] covers both parse and validation failures: a rejected document
 * never reaches the writer. [NeedsConfirmation] is the metadata-only warning
 * that T14.5 asks the learner to acknowledge; it is also a zero-write outcome.
 * [Imported] is the only success state, and [Failed] reports a write exception
 * after Room has rolled the whole transaction back.
 */
sealed interface GrammarPackAtomicImportResult {
    data class Rejected(
        val reason: String,
        val plan: GrammarPackImportPlan? = null,
        val preview: GrammarPackPreview? = null,
    ) : GrammarPackAtomicImportResult

    data class NeedsConfirmation(
        val plan: GrammarPackImportPlan,
        val preview: GrammarPackPreview,
    ) : GrammarPackAtomicImportResult

    data class Imported(
        val packId: Long,
        val plan: GrammarPackImportPlan,
        val preview: GrammarPackPreview,
        val writtenLineCount: Int,
        val writtenPointCount: Int,
        val writtenLineKeys: List<String>,
    ) : GrammarPackAtomicImportResult

    data class Failed(
        val reason: String,
        val cause: Throwable,
        val plan: GrammarPackImportPlan,
        val preview: GrammarPackPreview,
    ) : GrammarPackAtomicImportResult
}

/**
 * Orders parse → manifest validation → planning → preview → one atomic write.
 *
 * This is the T14.9 orchestration seam for T14.10 and the product screen. It is
 * deliberately stateless: a rejected or failed attempt leaves nothing to undo,
 * and retrying with a corrected document simply calls [import] again. Parse,
 * [matchManifest], [planGrammarPackImport] and [buildGrammarPackPreview] are all
 * pure, so no DAO method can be reached until a READY plan exists. A write
 * exception is reported as [GrammarPackAtomicImportResult.Failed] after the
 * DAO's transaction has rolled back; coroutine cancellation is rethrown so it
 * is never mistaken for a pack rejection.
 */
class GrammarPackImportCoordinator(
    private val writer: GrammarPackAtomicWriter,
    private val trackId: Long,
    private val expectation: GrammarPackExpectation,
    private val currentLines: List<LyricLineEntity>,
) {
    /** Parses a returned document first; a parse rejection never calls the writer. */
    suspend fun import(
        document: String,
        metadataWarningsConfirmed: Boolean = false,
    ): GrammarPackAtomicImportResult = when (val parsed = GrammarPackParser.parse(document)) {
        is GrammarPackParse.Parsed -> import(parsed.pack, metadataWarningsConfirmed)
        is GrammarPackParse.Rejected -> GrammarPackAtomicImportResult.Rejected(parsed.reason)
    }

    /** Imports an already parsed pack, still re-validating it before any write. */
    suspend fun import(
        pack: GrammarPack,
        metadataWarningsConfirmed: Boolean = false,
    ): GrammarPackAtomicImportResult {
        val plan = planGrammarPackImport(pack, expectation, currentLines, metadataWarningsConfirmed)
        val preview = buildGrammarPackPreview(plan, currentLines)
        when (plan.decision) {
            GrammarPackImportDecision.REJECTED -> {
                return GrammarPackAtomicImportResult.Rejected(
                    reason = plan.rejection?.message().orEmpty(),
                    plan = plan,
                    preview = preview,
                )
            }
            GrammarPackImportDecision.NEEDS_CONFIRMATION -> {
                return GrammarPackAtomicImportResult.NeedsConfirmation(plan, preview)
            }
            GrammarPackImportDecision.READY -> Unit
        }

        return try {
            // Built from the plan, never from the preview: T14.6's projection
            // is only shown to the learner, it does not decide what is written.
            val lines = grammarPackPersistenceLines(pack, plan)
            val packId = writer.write(trackId, pack, lines)
            GrammarPackAtomicImportResult.Imported(
                packId = packId,
                plan = plan,
                preview = preview,
                writtenLineCount = lines.size,
                writtenPointCount = lines.sumOf { it.points.size },
                writtenLineKeys = preview.lines.map { it.lineKey }.filter { key ->
                    lines.any { it.lineKey == key }
                },
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (rejected: GrammarPackTargetRejectedException) {
            // Stale/blank/mismatched target at apply time: nothing was written,
            // so report a package rejection rather than a write failure.
            GrammarPackAtomicImportResult.Rejected(
                reason = rejected.message ?: "目标歌词版本已切换，请重新预览后再导入",
                plan = plan,
                preview = preview,
            )
        } catch (exception: Exception) {
            GrammarPackAtomicImportResult.Failed(
                reason = exception.message ?: "Grammar Pack 写入失败",
                cause = exception,
                plan = plan,
                preview = preview,
            )
        }
    }
}

/**
 * Maps accepted lines to the DAO shape. The document's array position is the
 * line order, resolved through [grammarPackLineOrder] so this projection and
 * [GrammarPackRoomSink] can never disagree about a duplicated lineKey. Refused
 * points are filtered again here so a hand-built plan cannot smuggle one into
 * storage.
 *
 * A top-level function rather than a member of [GrammarPackImportCoordinator]
 * because T14.12's replacement session writes through the very same projection:
 * "what a first import writes" and "what a re-import replaces" must never be two
 * slightly different rules.
 */
internal fun grammarPackPersistenceLines(
    pack: GrammarPack,
    plan: GrammarPackImportPlan,
): List<GrammarLinePersistence> {
    val packLines = grammarPackLineOrder(pack)
    return plan.accepted.mapNotNull { accepted ->
        val points = accepted.points.filter { it.issue == null }.map { validation ->
            GrammarPointPersistence(
                type = validation.point.type,
                quote = validation.point.quote,
                explanation = validation.point.explanation,
                order = validation.point.order,
            )
        }
        if (points.isEmpty()) return@mapNotNull null
        val (lineOrder, line) = packLines.getValue(accepted.lineKey)
        GrammarLinePersistence(
            lineKey = accepted.lineKey,
            lineOrder = lineOrder,
            text = line.text,
            textHash = line.textHash,
            language = line.language,
            points = points,
        )
    }
}

/**
 * Document order (1-based) per lineKey; the first occurrence owns the key.
 *
 * The coordinator's write projection and [GrammarPackRoomSink]'s per-line path
 * both resolve line order through this single function, so a duplicated lineKey
 * cannot mean "first" on one path and "last" on the other. Keeping the first
 * occurrence is also the rule T14.3's DUPLICATE_LINE_KEY validation already
 * applies when it admits only the first line carrying that key.
 */
internal fun grammarPackLineOrder(pack: GrammarPack): Map<String, Pair<Int, GrammarLine>> {
    val lines = LinkedHashMap<String, Pair<Int, GrammarLine>>()
    pack.lines.withIndex().forEach { (index, line) ->
        lines.putIfAbsent(line.lineKey, (index + 1) to line)
    }
    return lines
}
