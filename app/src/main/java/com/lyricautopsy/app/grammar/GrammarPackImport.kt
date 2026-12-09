package com.lyricautopsy.app.grammar

/**
 * One persisted grammar point, without provenance.
 *
 * Provenance (source, model, prompt version, import time) is added by T14.8's
 * storage layer; this type is deliberately only the payload an import can
 * decide about today. Field values are copied verbatim from [GrammarPoint]:
 * the validator has already judged them, and an import must not trim, re-case
 * or otherwise "helpfully" rewrite what the learner will see.
 */
data class StoredGrammarPoint(
    val lineKey: String,
    val type: String,
    val quote: String,
    val explanation: String,
    val order: Int,
)

/**
 * The storage seam an import writes through.
 *
 * T14.8 supplies the Room implementation; T14.7 only defines the contract the
 * execution layer needs. [pointsFor] lets a caller inspect what a track
 * already has (tests use it for before/after snapshots); [confirm] never reads
 * it, because a whole-line replacement is decided by the plan alone.
 *
 * [replaceLinePoints] replaces **all** points of exactly one line. It is never
 * called for a skipped line, so hints already attached to a skipped line are
 * untouched. If an accepted line's points were all refused,
 * [GrammarPackImportSession.confirm] skips the whole line instead of writing an
 * empty list: the old hints stay. T14.5 never produces such a line; the guard
 * only defends against a hand-built plan.
 *
 * No transaction is promised here: atomicity, rollback and re-import
 * deduplication belong to T14.9.
 */
interface GrammarPackSink {
    /**
     * Reads the points a track already holds. No production caller yet: T14.12's
     * replacement preview will need to read an existing pack through a Room
     * sink, so this stays part of the contract today.
     */
    suspend fun pointsFor(trackId: Long): Map<String, List<StoredGrammarPoint>>

    /** Replaces all points of exactly one line; never called for skipped lines. */
    suspend fun replaceLinePoints(trackId: Long, lineKey: String, points: List<StoredGrammarPoint>)
}

/**
 * What [GrammarPackImportSession.confirm] actually wrote, so a caller can
 * compare it with the [GrammarPackPreview] the learner approved.
 *
 * Counts describe **lines/points written by this call**, not everything the
 * track holds afterwards. Writes follow [GrammarPackImportPlan.accepted] order,
 * but [writtenLineKeys] follows [GrammarPackPreview.lines] display order
 * (`lineOrder`, then `lineKey`): the key set is the same, only the order may
 * differ, which is T14.6's display contract.
 */
data class GrammarPackImportResult(
    val writtenLineCount: Int,
    val writtenPointCount: Int,
    val writtenLineKeys: List<String>,
) {
    companion object {
        /**
         * The result of a confirm that wrote nothing: either it was not allowed,
         * or it was allowed but the READY plan had no accepted line to write.
         */
        val EMPTY = GrammarPackImportResult(0, 0, emptyList())
    }
}

/**
 * A reviewable import action.
 *
 * **Cancel is represented by not calling [confirm].** Constructing a session
 * changes nothing — no sink, no database, no upload is touched — so discarding
 * the session is all "cancel" needs to mean. (There is deliberately no
 * `cancel()` method: a no-op would only invite callers to think it undoes a
 * confirm.)
 *
 * [canImport] is `true` only for a [GrammarPackImportDecision.READY] plan; a
 * learner-facing screen uses it to decide whether to show a confirm button at
 * all. [confirm] also checks it, so a stale session cannot import a pack that
 * needed confirmation or was rejected: it writes nothing and returns
 * [GrammarPackImportResult.EMPTY] rather than throwing.
 *
 * [preview] is held for comparison only. Writes come from [plan], never from
 * the preview projection (T14.6's explicit boundary).
 */
class GrammarPackImportSession(
    val plan: GrammarPackImportPlan,
    val preview: GrammarPackPreview,
    private val trackId: Long,
) {
    val canImport: Boolean get() = plan.decision == GrammarPackImportDecision.READY

    /**
     * Writes the plan's accepted points through [sink], once per accepted line.
     *
     * Skipped lines are never passed to [GrammarPackSink.replaceLinePoints], so
     * their existing hints survive unchanged. Each accepted line is replaced
     * wholesale with its **valid** points; this is what makes the write idempotent
     * when a session is confirmed twice, and what keeps a refused point from
     * lingering in storage. An accepted line whose points were all refused is
     * skipped in the same way — no empty-list replacement, old hints intact.
     * T14.5 never produces such a line; this is only a defence for hand-built
     * plans.
     *
     * Writing follows [GrammarPackImportPlan.accepted] order, but
     * [GrammarPackImportResult.writtenLineKeys] reports the written keys in
     * [GrammarPackPreview.lines] order so the result reads the same way as the
     * preview the learner approved.
     *
     * This is pure execution logic: no transaction, no provenance, no upload,
     * no LLM call (T14.8/T14.9 are the storage and atomicity tickets).
     */
    suspend fun confirm(sink: GrammarPackSink): GrammarPackImportResult {
        if (!canImport) return GrammarPackImportResult.EMPTY

        val writtenKeys = HashSet<String>()
        var writtenLineCount = 0
        var writtenPointCount = 0
        for (line in plan.accepted) {
            // `plan.accepted` is already filtered by T14.5. The extra `issue ==
            // null` guard keeps a hand-built plan from writing a point the
            // validator refused, without changing any normal plan's behaviour.
            val points = line.points.filter { it.issue == null }.map { validation ->
                val point = validation.point
                StoredGrammarPoint(
                    lineKey = line.lineKey,
                    type = point.type,
                    quote = point.quote,
                    explanation = point.explanation,
                    order = point.order,
                )
            }
            // A line with no valid point has no business deleting existing
            // hints; T14.5 never produces one, but hand-built plans can.
            if (points.isEmpty()) continue
            sink.replaceLinePoints(trackId, line.lineKey, points)
            writtenKeys += line.lineKey
            writtenLineCount++
            writtenPointCount += points.size
        }
        val orderedKeys = preview.lines.map { it.lineKey }.filter { it in writtenKeys }
        return GrammarPackImportResult(
            writtenLineCount = writtenLineCount,
            writtenPointCount = writtenPointCount,
            writtenLineKeys = orderedKeys,
        )
    }
}
