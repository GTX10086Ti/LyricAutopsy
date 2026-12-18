package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.grammarPointKey

/**
 * One grammar point named by its **stable** identity, as the replacement diff
 * spells it (T14.12).
 *
 * [pointKey] is [grammarPointKey] (`lineKey` + `type` + `quote` + `order`), the
 * same identity the Room sink stores and the batch merge de-duplicates by. It is
 * deliberately not a row id: a re-import renumbers `grammar_pack_points`, so a
 * diff keyed by ids would report every point as removed-and-added even when
 * nothing the learner can see changed.
 *
 * [explanation] is the only field that may differ while the identity survives —
 * a model rewording one hint is a *replacement*, not an add plus a remove — so
 * it is carried separately and compared by [diffGrammarPack].
 */
data class GrammarPointRef(
    val lineKey: String,
    val pointKey: String,
    val type: String,
    val quote: String,
    val explanation: String,
    val order: Int,
)

/** A point whose identity survived but whose explanation changed. */
data class GrammarPointReplacement(val before: GrammarPointRef, val after: GrammarPointRef)

/**
 * What a re-import would change about the points a song already holds.
 *
 * [added] are points the incoming pack names and the song does not have,
 * [replaced] are points whose stable identity survives with new wording, and
 * [removed] are points the incoming pack drops **from a line it still names**
 * (see [untouchedLineCount] for the other case). [unchangedCount] is every point
 * identity that would survive untouched, so a caller can say "12 unchanged"
 * without diffing the lists itself.
 *
 * [untouchedLineCount] is the number of lines that hold hints today but that the
 * incoming pack leaves with **no importable point**, which happens two ways: the
 * pack never names the line at all, or it names it but every point was refused
 * by validation (so nothing of it would be written). Those lines are not
 * removals: `GrammarPackDao.applyImportForVersion` replaces only the lines it is given, so
 * their existing hints stay exactly as they are (T14.7 AC1). Reporting them as
 * "removed" would promise a deletion the write path never performs, so they are
 * counted here instead — the panel shows them as "kept" rather than as a change.
 *
 * [isEmpty] is true when nothing the learner would notice changes: an import
 * with an empty diff may still rewrite the same points, but its visible result is
 * identical, so the panel can say so.
 *
 * Pure data: no DAO, no I/O, no exceptions.
 */
data class GrammarPackDiff(
    val added: List<GrammarPointRef>,
    val removed: List<GrammarPointRef>,
    val replaced: List<GrammarPointReplacement>,
    val unchangedCount: Int,
    val untouchedLineCount: Int,
) {
    val isEmpty: Boolean
        get() = added.isEmpty() && removed.isEmpty() && replaced.isEmpty()
}

/**
 * Compares the points a song holds now with the points an incoming pack would
 * import.
 *
 * @param existing the points the track holds now, grouped by lineKey
 * @param plan the import plan for the incoming pack (accepted points only are
 * considered)
 *
 * **Which lines are compared.** Only the lines the incoming pack would actually
 * write — the keys of [GrammarPackImportPlan.accepted] — participate in the
 * per-point comparison. Lines the pack never mentions (or mentions only through
 * a line the plan skipped for a text/language difference, a duplicate key, or an
 * empty point list) are **not** compared, because T14.8's write path does not
 * touch them: their old hints survive. Those keys are counted in
 * [GrammarPackDiff.untouchedLineCount] instead of being reported as
 * [GrammarPackDiff.removed]. A key the pack names but has no current points for
 * is simply the "all added" case: its old side is empty.
 *
 * **Which points are compared.** The incoming set is
 * `plan.accepted.flatMap { it.points.filter { issue == null } }` — refused points
 * are never imported, so they can neither add nor remove anything. Identity is
 * [grammarPointKey]; a repeated identity inside one incoming line keeps its first
 * occurrence, mirroring the validator's "first come, first kept" order rule.
 *
 * With identity fixed, exactly one of four things is true for each new point:
 * the old side has no such key → [GrammarPackDiff.added]; the old side has it
 * with the same explanation → counted in [GrammarPackDiff.unchangedCount]; the
 * old side has it with a different explanation → [GrammarPackDiff.replaced]
 * (`before` = stored, `after` = incoming). Every old point of a compared line
 * whose key the incoming line no longer carries → [GrammarPackDiff.removed].
 *
 * **Ordering is stable and independent of input order**: `added`, `removed` and
 * `replaced` are sorted by `lineKey`, then `order`, then `pointKey`, so a reader
 * scanning the panel sees the same list whatever order the DAO or the plan
 * happened to produce.
 *
 * **Pure function.** No DAO, no Android, no I/O, and it cannot throw: a diff can
 * be computed, shown and thrown away without any risk of a half-replaced pack.
 */
fun diffGrammarPack(
    existing: Map<String, List<GrammarPointRef>>,
    plan: GrammarPackImportPlan,
): GrammarPackDiff {
    val incomingByLine = LinkedHashMap<String, MutableList<GrammarPointRef>>()
    for (accepted in plan.accepted) {
        val refs = incomingByLine.getOrPut(accepted.lineKey) { mutableListOf() }
        accepted.points
            .filter { it.issue == null }
            .mapTo(refs) { validation -> grammarPointRef(accepted.lineKey, validation.point) }
    }

    val added = ArrayList<GrammarPointRef>()
    val removed = ArrayList<GrammarPointRef>()
    val replaced = ArrayList<GrammarPointReplacement>()
    var unchangedCount = 0

    for ((lineKey, incomingPoints) in incomingByLine) {
        // First occurrence of an identity wins on both sides, so a hand-built
        // map with a repeated key cannot turn one point into two verdicts.
        val beforeByKey = firstByPointKey(existing[lineKey].orEmpty())
        val afterByKey = firstByPointKey(incomingPoints)
        for ((pointKey, after) in afterByKey) {
            val before = beforeByKey[pointKey]
            when {
                before == null -> added += after
                before.explanation != after.explanation ->
                    replaced += GrammarPointReplacement(before = before, after = after)
                else -> unchangedCount++
            }
        }
        for ((pointKey, before) in beforeByKey) {
            if (pointKey !in afterByKey) removed += before
        }
    }

    val untouchedLineCount = existing.count { (lineKey, points) ->
        points.isNotEmpty() && lineKey !in incomingByLine
    }

    return GrammarPackDiff(
        added = added.sortedWith(POINT_REF_ORDER),
        removed = removed.sortedWith(POINT_REF_ORDER),
        replaced = replaced.sortedWith(
            compareBy(
                { it.after.lineKey },
                { it.after.order },
                { it.after.pointKey },
            ),
        ),
        unchangedCount = unchangedCount,
        untouchedLineCount = untouchedLineCount,
    )
}

/**
 * Builds the diff-side identity of one incoming [point].
 *
 * The key comes from [grammarPointKey] and nowhere else, so the diff, the stored
 * `pointKey` column and the batch merge can never disagree about what "the same
 * point" means.
 */
internal fun grammarPointRef(lineKey: String, point: GrammarPoint): GrammarPointRef =
    GrammarPointRef(
        lineKey = lineKey,
        pointKey = grammarPointKey(lineKey, point.type, point.quote, point.order),
        type = point.type,
        quote = point.quote,
        explanation = point.explanation,
        order = point.order,
    )

/** Keeps each key's first occurrence, the same rule the validator applies. */
private fun firstByPointKey(points: List<GrammarPointRef>): Map<String, GrammarPointRef> {
    val byKey = LinkedHashMap<String, GrammarPointRef>(points.size)
    for (point in points) byKey.putIfAbsent(point.pointKey, point)
    return byKey
}

/** Line, then author order, then identity: the order every diff list is shown in. */
private val POINT_REF_ORDER: Comparator<GrammarPointRef> =
    compareBy({ it.lineKey }, { it.order }, { it.pointKey })
