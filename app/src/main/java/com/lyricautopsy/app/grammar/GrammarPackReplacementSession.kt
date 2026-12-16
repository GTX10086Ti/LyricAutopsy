package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GrammarPackDao
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.StoredGrammarPointRow
import kotlinx.coroutines.CancellationException

/**
 * Every outcome of a re-import preview (T14.12).
 *
 * [Ready] is the only state a caller may [GrammarPackReplacementSession.confirm]:
 * the diff has been computed and nothing was written. [NeedsConfirmation] and
 * [Rejected] are the T14.5 decisions that never reach a preview at all — a
 * metadata warning or a whole-pack refusal — and are reported unchanged so the
 * caller can show the T14.5/T14.6 screen instead of a diff panel. [Replaced] is
 * the one success, carrying the same [GrammarPackDiff] the learner approved so a
 * screen can say what it just did without recomputing anything. [Failed] reports
 * a write or read error; the DAO transaction has rolled back when it is a write
 * error, so the previous pack is still the one in force.
 */
sealed interface GrammarPackReplacementResult {
    data class Ready(
        val diff: GrammarPackDiff,
        val plan: GrammarPackImportPlan,
        val preview: GrammarPackPreview,
    ) : GrammarPackReplacementResult

    data class NeedsConfirmation(
        val pack: GrammarPack,
        val plan: GrammarPackImportPlan,
        val preview: GrammarPackPreview,
    ) : GrammarPackReplacementResult

    data class Rejected(val reason: String) : GrammarPackReplacementResult

    data class Replaced(
        val diff: GrammarPackDiff,
        val packId: Long,
        val importedAt: Long,
    ) : GrammarPackReplacementResult

    data class Failed(val reason: String, val cause: Throwable) : GrammarPackReplacementResult
}

/**
 * Shows what a re-import would change, and only writes once the learner says so
 * (T14.12; prototype: "导入前必须预览，不直接覆盖").
 *
 * The session is deliberately **two calls**, not one:
 *
 * 1. [prepare] reads the stored pack, plans the incoming one and computes the
 *    diff. It writes **nothing** — not provenance, not a line, not a point — so
 *    the pack in force is untouched until the learner has seen the differences
 *    (AC1).
 * 2. [confirm] performs the replacement, and only when [prepare] returned
 *    [GrammarPackReplacementResult.Ready]. Calling it before a successful
 *    [prepare] is a programming error and writes nothing either.
 *
 * **Cancel has no method.** Not calling [confirm] *is* the cancel (the same
 * rule T14.7's import session follows): there is nothing to undo because nothing
 * was written, and a `cancel()` that only flips a flag would invite a caller to
 * believe it had rolled something back. A UI's "取消" button therefore just
 * navigates away; the tests prove the zero-write by dropping the session.
 *
 * **A second [prepare] supersedes the first.** Only the most recent READY
 * preview can be confirmed, so confirming after the learner picked a different
 * file cannot write the file they rejected.
 *
 * **The replacement is stamped when it happens, not when the session was built.**
 * Provenance's `importedAt` comes from [now] at [confirm] time (AC4), so a
 * session kept open for a while still records the real import moment.
 * [writerFor] builds the write path from that stamp, so the writer and the
 * [GrammarPackReplacementResult.Replaced.importedAt] the caller is handed come
 * from one fact rather than a guess. Production passes
 * `{ ts -> RoomGrammarPackAtomicWriter(dao, versionUuid = expectation.versionUuid, importedAt = ts) }` — `source` is set
 * by that constructor and is never overwritten here — while tests pass
 * `{ _ -> fakeWriter }` and pin the stamp through [now] themselves.
 *
 * Cancellation is rethrown from both methods so a cancelled coroutine is never
 * reported as a rejected pack.
 */
class GrammarPackReplacementSession(
    private val dao: GrammarPackDao,
    private val writerFor: (importedAt: Long) -> GrammarPackAtomicWriter,
    private val trackId: Long,
    private val expectation: GrammarPackExpectation,
    private val currentLines: List<LyricLineEntity>,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    /** The approved preview; `null` until [prepare] returns [Ready]. */
    private var pending: Pending? = null

    /**
     * Reads the stored points and the incoming plan, and computes the diff.
     *
     * Order is the T14.5 contract, unchanged: a [GrammarPackImportDecision.REJECTED]
     * pack is refused before anything is read, and a
     * [GrammarPackImportDecision.NEEDS_CONFIRMATION] pack is reported as such
     * because acknowledging a metadata warning is a different question from
     * replacing hints. Only a READY plan is diffed.
     *
     * **Read-only.** The DAO is asked for [GrammarPackDao.pointsForTrackVersion]
     * (and the live active-version check) and nothing else; no writer is
     * reachable from here. Any read failure — including the target-activity
     * read — is reported as [GrammarPackReplacementResult.Failed] rather than
     * thrown (cancellation is still rethrown), so a screen never has to wrap
     * this call.
     *
     * [metadataWarningsConfirmed] is passed through to T14.5 unchanged: the
     * caller decides whether the warning was already acknowledged.
     */
    suspend fun prepare(
        pack: GrammarPack,
        metadataWarningsConfirmed: Boolean = false,
    ): GrammarPackReplacementResult {
        // A new preview invalidates the previous one, whatever its outcome.
        pending = null
        return try {
            if (!targetStillActive()) {
                return GrammarPackReplacementResult.Rejected(
                    GrammarPackRejection.STALE_TARGET.message(),
                )
            }
            val plan = planGrammarPackImport(pack, expectation, currentLines, metadataWarningsConfirmed)
            when (plan.decision) {
                GrammarPackImportDecision.REJECTED -> {
                    return GrammarPackReplacementResult.Rejected(plan.rejection?.message().orEmpty())
                }
                GrammarPackImportDecision.NEEDS_CONFIRMATION -> {
                    return GrammarPackReplacementResult.NeedsConfirmation(
                        pack = pack,
                        plan = plan,
                        preview = buildGrammarPackPreview(plan, currentLines),
                    )
                }
                GrammarPackImportDecision.READY -> Unit
            }
            val existing = existingPoints()
            val diff = diffGrammarPack(existing, plan)
            pending = Pending(pack = pack, plan = plan, diff = diff)
            GrammarPackReplacementResult.Ready(
                diff = diff,
                plan = plan,
                preview = buildGrammarPackPreview(plan, currentLines),
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: Exception) {
            GrammarPackReplacementResult.Failed(
                reason = exception.message ?: "无法读取现有语法提示",
                cause = exception,
            )
        }
    }

    /**
     * Writes the previewed replacement. Nothing happens without a [Ready] from
     * [prepare].
     *
     * The write is T14.9's atomic import path — active-target validation,
     * provenance plus every accepted line in one Room transaction — so the
     * lines the incoming pack does not name keep their old hints and a failure
     * leaves the whole pack intact. The live active-version read before writing
     * is inside the same try: an unreadable database is reported as [Failed]
     * (cancellation is rethrown), never thrown to the UI. On success the
     * pending preview is consumed: a repeated [confirm] does not stamp a second
     * import time. On failure it is kept, because the rollback means the
     * learner may simply retry.
     *
     * The stamp handed to [writerFor] is the very value reported back on
     * [GrammarPackReplacementResult.Replaced.importedAt], so the result can never
     * claim a time the write did not use.
     */
    suspend fun confirm(): GrammarPackReplacementResult {
        val pending = pending
            ?: return GrammarPackReplacementResult.Failed(
                reason = "尚未计算替换预览",
                cause = IllegalStateException("confirm() called before a successful prepare()"),
            )
        return try {
            // Revalidate the captured target at apply time: a switch after
            // preview drops the pending plan instead of replacing another
            // version's pack.
            if (!targetStillActive()) {
                this.pending = null
                return GrammarPackReplacementResult.Rejected(GrammarPackRejection.STALE_TARGET.message())
            }
            val importedAt = now()
            val writer = writerFor(importedAt)
            val lines = grammarPackPersistenceLines(pending.pack, pending.plan)
            val packId = writer.write(trackId, pending.pack, lines)
            this.pending = null
            GrammarPackReplacementResult.Replaced(
                diff = pending.diff,
                packId = packId,
                importedAt = importedAt,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (rejected: GrammarPackTargetRejectedException) {
            this.pending = null
            GrammarPackReplacementResult.Rejected(
                rejected.message ?: GrammarPackRejection.STALE_TARGET.message(),
            )
        } catch (exception: Exception) {
            GrammarPackReplacementResult.Failed(
                reason = exception.message ?: "Grammar Pack 替换失败",
                cause = exception,
            )
        }
    }

    /** True only while the captured target is still this Song's active version. */
    private suspend fun targetStillActive(): Boolean {
        val expected = expectation.versionUuid
        if (expected.isBlank()) return false
        return dao.activeVersionUuidForTrack(trackId) == expected
    }

    /**
     * The points the track holds now, grouped by line key and keyed by
     * [com.lyricautopsy.app.data.grammarPointKey].
     *
     * The DAO returns flat rows with their parent's `lineKey` (T14.8), so the
     * grouping is exactly the shape [diffGrammarPack] compares against, and the
     * stable keys are recomputed here from the stored fields rather than trusted
     * from a column — the diff and the storage must agree even for a row written
     * before the `pointKey` column existed.
     */
    private suspend fun existingPoints(): Map<String, List<GrammarPointRef>> =
        dao.pointsForTrackVersion(trackId, expectation.versionUuid)
            .map { row -> row.toRef() }
            .groupBy { ref -> ref.lineKey }

    /** The one confirmable preview: the pack it came from, its plan and its diff. */
    private data class Pending(
        val pack: GrammarPack,
        val plan: GrammarPackImportPlan,
        val diff: GrammarPackDiff,
    )
}

/**
 * Maps one stored row to the diff-side identity, key recomputed from its fields.
 *
 * Shares [grammarPointRef] with the incoming side rather than repeating the
 * `grammarPointKey` call: "the same point" must mean the same thing whether it
 * came from Room or from the pack being previewed.
 */
private fun StoredGrammarPointRow.toRef() = grammarPointRef(
    lineKey,
    GrammarPoint(type = type, quote = quote, explanation = explanation, order = order),
)
