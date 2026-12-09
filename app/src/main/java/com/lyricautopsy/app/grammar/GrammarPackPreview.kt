package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity

/**
 * One lyric line the pack named but the import refused as a whole, as the preview
 * shows it.
 *
 * These are the refusals that are about the line rather than about one of its
 * points: an unknown or blank key, changed text, a language difference, or a
 * repeated key. They are **not** listed as invalid points — a line that never
 * matched has no trustworthy point verdicts, and quoting its points as "invalid
 * quotes" would invent a reason the validator never gave. The learner still sees
 * exactly which line was skipped and why.
 *
 * [lineOrder] is the current row's order, so the row can be rendered as "line 7";
 * it is `null` exactly when no current row carries [lineKey] (an unknown or blank
 * key), and those rows sort last.
 *
 * [message] is [GrammarPackLineErrorReason.message], repeated here so a row never
 * has to look the enum up again; it is always non-blank.
 */
data class GrammarPreviewLineError(
    val lineKey: String,
    val lineOrder: Int?,
    val reason: GrammarPackLineErrorReason,
    val message: String,
)

/**
 * One rejected grammar point, as the preview shows it.
 *
 * [quote] and [type] are the author's original values, so the learner can see
 * *which* hint was refused — not just that something was. Both are nullable so
 * the model can also represent a line-level placeholder without inventing a
 * quote; a concrete refusal always carries the pack's values.
 *
 * [reason] is always renderable: it is [GrammarPointIssue.message] for a concrete
 * point. [issue] stays available (typed) for any later grouping or counting; it
 * is `null` exactly when there is no point verdict to name.
 */
data class GrammarPreviewInvalidPoint(
    val lineKey: String,
    val lineOrder: Int?,
    val quote: String?,
    val type: String?,
    val issue: GrammarPointIssue?,
    val reason: String,
)

/**
 * One lyric line as the preview shows it.
 *
 * [lineOrder] is the stored row order, or [UNKNOWN_LINE_ORDER] when no current
 * row carries [lineKey] (the plan only reports such a line for a matched key, so
 * that case is a caller error rather than a normal outcome).
 *
 * A line can appear here with both lists filled (some points kept, some skipped),
 * with only [acceptedPoints] (fully valid), with only [invalidPoints] (every
 * point refused), or with neither (the matched line carried no point at all) —
 * in the last cases the line is still shown, because a matched pack line must
 * never silently disappear from the preview.
 */
data class GrammarPreviewLine(
    val lineKey: String,
    val lineOrder: Int,
    val acceptedPoints: List<GrammarPoint>,
    val invalidPoints: List<GrammarPreviewInvalidPoint>,
)

/**
 * Everything a learner must see before confirming an import — and nothing that
 * writes anything.
 *
 * The three counts the acceptance criteria name are [validPointCount],
 * [invalidPointCount] and [totalLyricLineCount]; coverage adds
 * [coveredLineCount] / [uncoveredLineCount] / [skippedLineCount], because "what
 * this pack leaves without hints" is the other half of deciding whether a partial
 * import is acceptable.
 *
 * **The coverage counts are not a partition.** [coveredLineCount] +
 * [uncoveredLineCount] + [skippedLineCount] need **not** equal
 * [totalLyricLineCount]: one line can be both covered (a valid point was attached)
 * and skipped (another of its points was refused), and a matched line with no
 * point at all is covered by no accepted point yet is not uncovered either. They
 * are three independent questions about the same rows, not slices of one whole.
 *
 * **Counting rules are deliberately taken from the plan, one level at a time.**
 *
 * [invalidPointCount] is `skippedLines.flatMap { invalidPoints }.size`: it counts
 * concrete refused points only, never a "this matched line had no point at all"
 * placeholder. The plan's [GrammarPackImportPlan.skippedPointCount] equals the
 * same number, and is kept for a badge.
 *
 * [emptyPointLineCount] counts the matched lines that carried no importable point
 * — each [GrammarPackLineErrorReason.POINT_INVALID] entry with an empty
 * `invalidPoints` list. Such a line has nothing to quote, so it is visible in
 * [lines] (with neither accepted nor invalid points) and counted here rather than
 * padded into [invalidPoints].
 *
 * [skippedLineCount] counts distinct line keys in the plan's skipped lines, so a
 * key that both lost a point and was repeated (two entries, one key) is one
 * skipped line. A line that stayed accepted while losing a point is therefore
 * both "covered" and "skipped": coverage is about the line being attached, this
 * count is about something having been dropped.
 *
 * Terminal decisions stay consistent with the plan: [REJECTED][GrammarPackImportDecision.REJECTED]
 * has a [rejectionMessage] and zero counts (nothing was judged, and
 * [totalLyricLineCount] still reports how many lines the song has), while a
 * [NEEDS_CONFIRMATION][GrammarPackImportDecision.NEEDS_CONFIRMATION] preview
 * carries [warningMessages] next to the real line-level coverage.
 *
 * **This object never holds the plan.** T14.7 writes from the
 * [GrammarPackImportPlan] the caller still owns; the preview is a projection that
 * can be shown, compared and thrown away. Keeping the plan out makes that
 * separation explicit instead of letting a screen write whatever it happens to
 * remember.
 */
data class GrammarPackPreview(
    val decision: GrammarPackImportDecision,
    val rejectionMessage: String?,
    val warningMessages: List<String>,
    val totalLyricLineCount: Int,
    val coveredLineCount: Int,
    val uncoveredLineCount: Int,
    val validPointCount: Int,
    val invalidPointCount: Int,
    val emptyPointLineCount: Int,
    val skippedLineCount: Int,
    val lineErrors: List<GrammarPreviewLineError>,
    val lines: List<GrammarPreviewLine>,
    val invalidPoints: List<GrammarPreviewInvalidPoint>,
)

/**
 * Renders [plan] as the preview the learner decides on.
 *
 * **Pure function, and the whole point of the ticket.** It takes no DAO and no
 * repository, performs no I/O, and cannot write: the same plan and the same
 * lyrics produce byte-identical output every time, so a preview can be shown (and
 * thrown away) without any risk of a half-imported pack. T14.7 is what writes,
 * and it writes from the plan — not from this object.
 *
 * [currentLines] is read only to translate keys into the orders a learner
 * recognises. The **first** row of a key owns it (T14.3/T14.5 do the same), and a
 * key with no row is shown without an order ([GrammarPreviewLineError.lineOrder]
 * is `null`, and a [GrammarPreviewLine] falls back to [UNKNOWN_LINE_ORDER])
 * rather than being dropped, so a preview can render a line the plan reported
 * without inventing an order for it.
 *
 * Ordering is stable and independent of input order: [GrammarPackPreview.lines]
 * is sorted by order then key, [GrammarPackPreview.lineErrors] by order (unknown
 * keys last) then key, and [GrammarPackPreview.invalidPoints] by order, then key,
 * then the plan's own order (so two bad points of one line keep the pack's
 * sequence).
 */
fun buildGrammarPackPreview(
    plan: GrammarPackImportPlan,
    currentLines: List<LyricLineEntity>,
): GrammarPackPreview {
    val orderByKey = HashMap<String, Int>()
    for (line in currentLines) {
        if (line.lineKey.isNotBlank()) orderByKey.putIfAbsent(line.lineKey, line.lineOrder)
    }
    val invalidByKey = LinkedHashMap<String, MutableList<GrammarPreviewInvalidPoint>>()
    val emptyPointKeys = LinkedHashSet<String>()
    val lineErrors = ArrayList<GrammarPreviewLineError>()
    for (error in plan.skippedLines) {
        // A line refused for its key, text or language is a line error: it has
        // no trustworthy point verdicts, so it is reported as a skipped line
        // with a reason, never as an "invalid quote".
        if (error.reason != GrammarPackLineErrorReason.POINT_INVALID) {
            lineErrors += GrammarPreviewLineError(
                lineKey = error.lineKey,
                lineOrder = orderByKey[error.lineKey],
                reason = error.reason,
                message = error.reason.message(),
            )
            continue
        }
        if (error.invalidPoints.isEmpty()) {
            // The matched line carried no point at all. There is nothing to
            // quote, so it is remembered for [lines] and counted separately
            // instead of being padded into [invalidPoints].
            emptyPointKeys += error.lineKey
            continue
        }
        val bucket = invalidByKey.getOrPut(error.lineKey) { mutableListOf() }
        for (validation in error.invalidPoints) {
            bucket += GrammarPreviewInvalidPoint(
                lineKey = error.lineKey,
                lineOrder = orderByKey[error.lineKey],
                quote = validation.point.quote,
                type = validation.point.type,
                // A carried entry always has an issue (T14.5 only carries failed
                // points); `.orEmpty()` keeps the render total instead of
                // throwing on a hand-built plan.
                issue = validation.issue,
                reason = validation.issue?.message().orEmpty(),
            )
        }
    }

    val acceptedKeys = plan.accepted.mapTo(HashSet()) { it.lineKey }
    val lines = plan.accepted.map { accepted ->
        GrammarPreviewLine(
            lineKey = accepted.lineKey,
            lineOrder = orderByKey[accepted.lineKey] ?: UNKNOWN_LINE_ORDER,
            acceptedPoints = accepted.points.map { it.point },
            invalidPoints = invalidByKey[accepted.lineKey].orEmpty(),
        )
    } + (invalidByKey.keys + emptyPointKeys)
        .filter { key -> key !in acceptedKeys }
        .distinct()
        .map { key ->
            GrammarPreviewLine(
                lineKey = key,
                lineOrder = orderByKey[key] ?: UNKNOWN_LINE_ORDER,
                acceptedPoints = emptyList(),
                invalidPoints = invalidByKey[key].orEmpty(),
            )
        }
    val sortedLines = lines.sortedWith(compareBy({ it.lineOrder }, { it.lineKey }))
    val sortedLineErrors = lineErrors.sortedWith(
        compareBy(
            { it.lineOrder ?: UNKNOWN_LINE_ORDER },
            { it.lineKey },
        ),
    )
    val invalidPoints = invalidByKey.values
        .flatten()
        .sortedWith(
            compareBy(
                { it.lineOrder ?: UNKNOWN_LINE_ORDER },
                { it.lineKey },
            ),
        )

    return GrammarPackPreview(
        decision = plan.decision,
        rejectionMessage = plan.rejection?.message(),
        warningMessages = plan.warnings.map { it.message() },
        totalLyricLineCount = currentLines.size,
        coveredLineCount = acceptedKeys.size,
        uncoveredLineCount = plan.uncoveredCurrentLineCount,
        validPointCount = plan.accepted.sumOf { it.points.size },
        // Concrete refused points only: a "no point at all" line is counted by
        // emptyPointLineCount, never padded into this number.
        invalidPointCount = plan.skippedLines.sumOf { it.invalidPoints.size },
        emptyPointLineCount = plan.skippedLines.count {
            it.reason == GrammarPackLineErrorReason.POINT_INVALID && it.invalidPoints.isEmpty()
        },
        skippedLineCount = plan.skippedLines.mapTo(HashSet()) { it.lineKey }.size,
        lineErrors = sortedLineErrors,
        lines = sortedLines,
        invalidPoints = invalidPoints,
    )
}

/**
 * The order a line is drawn at when the current lyrics carry no row for it.
 *
 * `Int.MAX_VALUE` puts it last instead of first, which is the only safe default:
 * a line the plan reported but the song no longer has (a caller error — the plan
 * only names matched lines here) must not push real lines 1, 2, 3 downwards. The
 * same sentinel sorts a [GrammarPreviewLineError] with no order last.
 */
const val UNKNOWN_LINE_ORDER = Int.MAX_VALUE
