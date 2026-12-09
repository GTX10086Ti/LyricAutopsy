package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity

/**
 * What the import may do with a pack once every judgement has been made.
 *
 * [READY] means the pack may be imported as planned (possibly with zero accepted
 * points — see [GrammarPackImportPlan.accepted]), [NEEDS_CONFIRMATION] means the
 * learner must acknowledge a metadata-only difference first, and [REJECTED] means
 * the pack cannot be imported at all.
 *
 * The other states the spec names — no pack, partial, stale — are not decisions
 * of this function: "no pack" is the absence of a plan, "partial" is a [READY]
 * plan with [GrammarPackImportPlan.isPartial] set, and "stale" is a [REJECTED]
 * plan whose cause is [GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH]. T14.6
 * renders them; this layer only decides what may be written.
 */
enum class GrammarPackImportDecision { READY, NEEDS_CONFIRMATION, REJECTED }

/**
 * Why one pack line (or one of its points) cannot be imported, in the terms a
 * learner-facing preview needs.
 *
 * The four line-level values mirror [GrammarLineMatchStatus] one-to-one, and
 * [POINT_INVALID] covers the points of an otherwise matched line. They are a
 * separate enum rather than a reuse of [GrammarLineMatchStatus] because a
 * line-level error outlives the matching run: it is what a preview shows and a
 * learner acknowledges, so it must not silently change meaning when the matching
 * internals do.
 */
enum class GrammarPackLineErrorReason {
    /** The pack line's key matches no current line, or the key is blank. */
    LINE_KEY_INVALID,

    /** The key exists, but the current text no longer hashes to the pack's `textHash`. */
    TEXT_MISMATCH,

    /** The key exists, but the pack's line language differs from the stored one. */
    LANGUAGE_MISMATCH,

    /** An earlier pack line already claimed this key; only the first one counts. */
    DUPLICATE_LINE_KEY,

    /** The line matched, but at least one of its points failed validation and was skipped. */
    POINT_INVALID,
}

/**
 * The learner-facing sentence for a line that was refused as a whole.
 *
 * It lives next to the enum so [GrammarPackLineError.detail] and a preview's
 * line-error rows share exactly one wording per reason; a caller may append a
 * concrete value (the offending key, both sides of a mismatch) for logs.
 *
 * The four line-level refusals plus [GrammarPackLineErrorReason.POINT_INVALID]
 * cover "this matched line had no importable point" as well; the per-point detail
 * lives in [GrammarPointIssue.message].
 */
fun GrammarPackLineErrorReason.message(): String = when (this) {
    GrammarPackLineErrorReason.LINE_KEY_INVALID -> "行键不在本机歌词中，整行跳过。"
    GrammarPackLineErrorReason.TEXT_MISMATCH -> "文本与本机歌词不一致，整行跳过。"
    GrammarPackLineErrorReason.LANGUAGE_MISMATCH -> "语言与本机歌词不一致，整行跳过。"
    GrammarPackLineErrorReason.DUPLICATE_LINE_KEY -> "行键重复，仅保留首次出现的行，整行跳过。"
    GrammarPackLineErrorReason.POINT_INVALID -> "该行没有可导入的语法点。"
}

/**
 * One skipped unit with enough context to point at it.
 *
 * [lineOrder] is the current persisted row's order, so the preview can say "line
 * 7" instead of echoing an opaque key, and it is `null` exactly when no current
 * row carries [lineKey] (an unknown or blank key). It is deliberately the row
 * order, not the row id: the id is renumbered by every re-import, while the
 * order is what the learner sees.
 *
 * [detail] is a short reason sentence for display and logs; identity lives in
 * the two fields above, so translating [detail] can never change what is
 * skipped.
 *
 * [invalidPoints] is the machine-readable half of a [GrammarPackLineErrorReason.POINT_INVALID]
 * entry: every point of the line that failed validation, each with its own
 * [GrammarPointValidation.issue], so a preview can list the concrete reasons
 * instead of parsing [detail]. It is empty for a refusal reason other than
 * [GrammarPackLineErrorReason.POINT_INVALID] — a line that never matched has no
 * trustworthy point verdicts — and also empty for a matched line that carries
 * no points at all, where [detail] explains the skip.
 */
data class GrammarPackLineError(
    val lineKey: String,
    val lineOrder: Int?,
    val reason: GrammarPackLineErrorReason,
    val detail: String,
    val invalidPoints: List<GrammarPointValidation> = emptyList(),
)

/**
 * Everything one import attempt needs, decided without touching the database.
 *
 * Two independent judgements are combined here, in this order:
 *
 * 1. The package level ([GrammarPackManifestMatch]): a lyrics mismatch rejects
 *    the whole pack ([rejection] set, nothing else filled in), while a
 *    metadata-only difference produces [warnings] and [warningDetail] and needs
 *    an explicit confirmation ([decision] = [GrammarPackImportDecision.NEEDS_CONFIRMATION])
 *    unless [metadataWarningsConfirmed] was already passed in.
 * 2. The line and point level: [accepted] holds only the matched lines that kept
 *    at least one valid point (their points are already filtered to
 *    `issue == null`), [skippedLines] names every refused line and every matched
 *    line whose bad points were skipped, and [skippedPointCount] counts those
 *    points. [uncoveredCurrentLineCount] counts the current lines the import
 *    leaves without hints (T14.3's `uncovered`), and it covers exactly two kinds:
 *    a current line no pack line names at all, and a current line whose pack line
 *    did resolve to its key but was skipped for a text/language difference or as
 *    a duplicate. It is not an error — only coverage the learner should know.
 *
 * **Every MATCHED pack line appears in [accepted] or in [skippedLines].** A
 * matched line with no points at all cannot be accepted (there is nothing to
 * write) and cannot vanish (the preview would then silently drop a line the pack
 * did address), so it is recorded as a [GrammarPackLineErrorReason.POINT_INVALID]
 * entry explaining that the line carries no importable point.
 *
 * **A [READY] plan may have an empty [accepted] list** (a pack whose every point
 * was invalid, or a pack with no points at all): the spec only allows a
 * *package-level* rejection, so T14.5 never invents a refusal. T14.6 shows "0
 * valid points" in the preview and the learner cancels there if that is not what
 * they wanted.
 *
 * The invariant for the two terminal decisions: [READY] carries
 * `rejection == null`, empty [warnings] and an empty [warningDetail] — a
 * confirmed warning is not repeated as a warning. [REJECTED] carries a non-null
 * [rejection] and nothing else, because no line was judged.
 *
 * Pure data: no DAO, no I/O, no exceptions, so a rejection can never leave a
 * half-imported pack behind.
 */
data class GrammarPackImportPlan(
    val decision: GrammarPackImportDecision,
    val rejection: GrammarPackManifestMatch.Rejected?,
    val warnings: List<GrammarPackMetadataMismatch>,
    val warningDetail: String,
    val accepted: List<GrammarLinePointValidation>,
    val skippedLines: List<GrammarPackLineError>,
    val skippedPointCount: Int,
    val uncoveredCurrentLineCount: Int,
) {
    /**
     * Whether this plan imports **some but not all** of the pack.
     *
     * This is the carrier of the spec's fifth state, "partial": a [READY] plan
     * that had to skip anything — a whole line or just one point. The other
     * non-terminal spec state, "stale", is not a flag but a shape
     * ([GrammarPackImportDecision.REJECTED] with
     * [GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH]), so it never satisfies
     * `isPartial`.
     *
     * A [GrammarPackImportDecision.NEEDS_CONFIRMATION] plan is deliberately
     * `false`: it is a question, not an outcome, and the same pack becomes
     * partial (or not) only once the learner confirms it. T14.10 renders the
     * five states, and T14.6 uses this flag for the preview badge.
     */
    val isPartial: Boolean
        get() = decision == GrammarPackImportDecision.READY &&
            (skippedLines.isNotEmpty() || skippedPointCount > 0)
}

/**
 * Decides how [pack] may be imported into the song [expectation] describes.
 *
 * **Rule order is the contract** (spec: "Reject a lyrics mismatch at package
 * level. Allow metadata-only differences after an explicit warning. Allow
 * line-level invalid points to be skipped after preview."):
 *
 * 1. [matchManifest] returning [GrammarPackManifestMatch.Rejected] rejects the
 *    whole pack, **even when [metadataWarningsConfirmed] is `true`**: confirming
 *    a metadata warning is an acknowledgement of a warning, never a consent to
 *    import a pack produced for other lyrics.
 * 2. A [GrammarPackManifestMatch.Warning] with `metadataWarningsConfirmed =
 *    false` stops at [GrammarPackImportDecision.NEEDS_CONFIRMATION] *before* any
 *    line is judged — but the plan still reports the line-level outcome it would
 *    have produced, so the preview can show the confirmation prompt next to the
 *    real coverage instead of hiding it behind a second pass.
 * 3. Every pack line that did not match becomes a [GrammarPackLineError] in
 *    [GrammarPackImportPlan.skippedLines] ([lineOrder] filled from the current
 *    row of the same key when one exists).
 *    [GrammarPackImportPlan.uncoveredCurrentLineCount] is T14.3's uncovered
 *    count — current lines no attached pack line refers to. It covers two kinds
 *    of current line: those no pack line names at all, and those whose pack line
 *    resolved to the key but was skipped (text or language changed, or the key
 *    was repeated), because a skipped pack line attaches nothing.
 * 4. Matched lines go through [validateGrammarPoints]; valid points are accepted,
 *    and each line that lost points contributes exactly one
 *    [GrammarPackLineErrorReason.POINT_INVALID] entry naming how many were
 *    skipped, the first issue ([GrammarPackLineError.detail]) and every skipped
 *    point ([GrammarPackLineError.invalidPoints]). The line itself stays
 *    accepted if any point survived; a matched line whose filtered point list is
 *    empty is reported as skipped instead, so no matched line disappears.
 *
 * Nothing is deduplicated or re-ordered beyond what T14.2–T14.4 already decide:
 * lines and errors follow the pack's line order, so the preview can walk the
 * song top to bottom and the result is reproducible.
 */
fun planGrammarPackImport(
    pack: GrammarPack,
    expectation: GrammarPackExpectation,
    currentLines: List<LyricLineEntity>,
    metadataWarningsConfirmed: Boolean,
): GrammarPackImportPlan {
    val manifestMatch = matchManifest(pack.manifest, expectation)
    if (manifestMatch is GrammarPackManifestMatch.Rejected) {
        return rejectedPlan(manifestMatch)
    }
    return planLines(
        manifestMatch = manifestMatch,
        pack = pack,
        currentLines = currentLines,
        metadataWarningsConfirmed = metadataWarningsConfirmed,
    )
}

/**
 * The plan for a pack refused at package level: no line is matched, no point is
 * judged, and the counts stay at zero because they would only describe work that
 * was never done.
 */
private fun rejectedPlan(rejection: GrammarPackManifestMatch.Rejected) =
    GrammarPackImportPlan(
        decision = GrammarPackImportDecision.REJECTED,
        rejection = rejection,
        warnings = emptyList(),
        warningDetail = "",
        accepted = emptyList(),
        skippedLines = emptyList(),
        skippedPointCount = 0,
        uncoveredCurrentLineCount = 0,
    )

/**
 * Judges lines and points of a pack that already passed the package level, and
 * folds the manifest warning (if any) into the decision.
 *
 * The warning is turned into [GrammarPackImportDecision.NEEDS_CONFIRMATION] only
 * when it was not confirmed; once it is confirmed the plan is [READY] and the
 * warning is dropped, because a warning shown twice — once as a question and
 * once as a result — is how a learner learns to click through it.
 */
private fun planLines(
    manifestMatch: GrammarPackManifestMatch,
    pack: GrammarPack,
    currentLines: List<LyricLineEntity>,
    metadataWarningsConfirmed: Boolean,
): GrammarPackImportPlan {
    val warning = when (manifestMatch) {
        GrammarPackManifestMatch.Match -> null
        is GrammarPackManifestMatch.Warning -> manifestMatch
        // Unreachable by construction — [planGrammarPackImport] returns early —
        // and kept as a `when` arm so a new sealed branch fails to compile here
        // instead of silently losing its decision.
        is GrammarPackManifestMatch.Rejected ->
            error("a rejected manifest is never planned line by line")
    }
    val needsConfirmation = warning != null && !metadataWarningsConfirmed

    val matching = matchGrammarLines(pack.lines, currentLines)
    // First occurrence owns a key, mirroring T14.3: a row listed later under the
    // same key is uncovered there, so its order must not be reported here.
    val lineOrderByKey = HashMap<String, Int>()
    for (line in currentLines) {
        if (line.lineKey.isNotBlank()) lineOrderByKey.putIfAbsent(line.lineKey, line.lineOrder)
    }

    val validationsByKey = validateGrammarPoints(matching).associateBy { it.lineKey }
    val accepted = ArrayList<GrammarLinePointValidation>()
    val skippedLines = ArrayList<GrammarPackLineError>()
    var skippedPointCount = 0

    for (match in matching.matches) {
        if (match.status != GrammarLineMatchStatus.MATCHED) {
            skippedLines += lineError(match, lineOrderByKey)
            continue
        }
        // One validation per MATCHED line is T14.4's documented contract; a
        // missing entry is a programming error, not a line to drop silently.
        val validation = checkNotNull(validationsByKey[match.packLine.lineKey]) {
            "validateGrammarPoints must return one entry per MATCHED line"
        }
        val validPoints = validation.points.filter { it.issue == null }
        val invalidPoints = validation.points.filter { it.issue != null }
        skippedPointCount += invalidPoints.size
        if (validPoints.isNotEmpty()) {
            accepted += GrammarLinePointValidation(
                lineKey = validation.lineKey,
                points = validPoints,
            )
        }
        if (invalidPoints.isNotEmpty()) {
            skippedLines += GrammarPackLineError(
                lineKey = validation.lineKey,
                lineOrder = lineOrderByKey[validation.lineKey],
                reason = GrammarPackLineErrorReason.POINT_INVALID,
                detail = pointErrorDetail(invalidPoints),
                invalidPoints = invalidPoints,
            )
        } else if (validPoints.isEmpty()) {
            // A matched line that carries no points has nothing to import and
            // nothing to preview, but it must still be visible: every matched
            // pack line is either accepted or reported as skipped.
            skippedLines += GrammarPackLineError(
                lineKey = validation.lineKey,
                lineOrder = lineOrderByKey[validation.lineKey],
                reason = GrammarPackLineErrorReason.POINT_INVALID,
                detail = GrammarPackLineErrorReason.POINT_INVALID.message(),
            )
        }
    }

    return GrammarPackImportPlan(
        decision = if (needsConfirmation) {
            GrammarPackImportDecision.NEEDS_CONFIRMATION
        } else {
            GrammarPackImportDecision.READY
        },
        rejection = null,
        warnings = if (needsConfirmation) warning?.reasons.orEmpty() else emptyList(),
        warningDetail = if (needsConfirmation) warning?.detail.orEmpty() else "",
        accepted = accepted,
        skippedLines = skippedLines,
        skippedPointCount = skippedPointCount,
        uncoveredCurrentLineCount = matching.uncovered.size,
    )
}

/**
 * Translates one refused pack line into a preview entry.
 *
 * The row order is looked up by the pack's key even for a text or language
 * mismatch: the key did resolve to a row, so the learner can be pointed at the
 * exact line that was refused — only an unknown or blank key has no row.
 */
private fun lineError(
    match: GrammarLineMatch,
    lineOrderByKey: Map<String, Int>,
): GrammarPackLineError {
    val key = match.packLine.lineKey
    val reason = when (match.status) {
        GrammarLineMatchStatus.MATCHED -> error("a matched line is never a line error")
        GrammarLineMatchStatus.INVALID_LINE_KEY -> GrammarPackLineErrorReason.LINE_KEY_INVALID
        GrammarLineMatchStatus.TEXT_MISMATCH -> GrammarPackLineErrorReason.TEXT_MISMATCH
        GrammarLineMatchStatus.LANGUAGE_MISMATCH -> GrammarPackLineErrorReason.LANGUAGE_MISMATCH
        GrammarLineMatchStatus.DUPLICATE_LINE_KEY -> GrammarPackLineErrorReason.DUPLICATE_LINE_KEY
    }
    // One wording per reason, taken from the enum itself; only the blank key
    // adds a value note, because "行键不在本机歌词中" would be misleading for a
    // pack row that carries no key at all.
    val detail = if (key.isBlank()) {
        "pack 行没有行键（${reason.message()}）"
    } else {
        reason.message()
    }
    return GrammarPackLineError(
        lineKey = key,
        lineOrder = lineOrderByKey[key],
        reason = reason,
        detail = detail,
    )
}

/**
 * Names the first issue of a matched line's skipped points, so the preview can
 * show one concrete reason ("quote not in line") next to the count instead of a
 * list of every failure. [invalidPoints] is never empty when called.
 */
private fun pointErrorDetail(invalidPoints: List<GrammarPointValidation>): String {
    val firstIssue = invalidPoints.first().issue?.name.orEmpty()
    return "跳过 ${invalidPoints.size} 个非法语法点（首个问题：$firstIssue）。"
}
