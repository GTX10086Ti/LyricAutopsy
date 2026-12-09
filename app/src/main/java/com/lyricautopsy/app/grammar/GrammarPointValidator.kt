package com.lyricautopsy.app.grammar

/**
 * First-version whitelist of English grammar point types.
 *
 * The spec only says a point carries a *type* and that types are validated per
 * language; it does not define a vocabulary. These names are aligned with the
 * examples the T13 prompt gives a model (article, tense, modal, …) so a pack
 * produced from that prompt validates as-is. They are a **first-version
 * contract**, not a permanent one: the Language Pack is meant to own the
 * vocabulary later, and this constant is the seam it will replace. A type
 * outside the set is reported as [GrammarPointIssue.UNSUPPORTED_TYPE], never
 * guessed at.
 */
val ENGLISH_GRAMMAR_TYPES: Set<String> = setOf(
    "article",
    "tense",
    "modal",
    "preposition",
    "word-order",
    "ellipsis",
    "collocation",
    "other",
)

/**
 * First-version whitelist of Japanese grammar point types, mirrored from the
 * English set for the same reason (T13 prompt language, awaiting Language Pack
 * ownership). Japanese cannot reuse the English names: the two languages simply
 * do not share these categories, so each is validated only against its own set.
 */
val JAPANESE_GRAMMAR_TYPES: Set<String> = setOf(
    "particle",
    "conjugation",
    "sentence-final",
    "omitted-subject",
    "other",
)

/**
 * Why a single grammar point is unusable.
 *
 * This is a **closed** enum on purpose: T14.5 decides what happens to a bad
 * point (skip it after preview, or reject the line) by matching on these cases,
 * so every rejection reason the validator can emit must be named here. Adding a
 * reason is a deliberate act, not an accident of a string message.
 */
enum class GrammarPointIssue {
    /** `type`, `quote` or `explanation` is blank (empty or whitespace only). */
    EMPTY_FIELD,

    /**
     * `quote` is not an exact, contiguous substring of the line's original
     * (normalized) text. Character offsets are deliberately not part of the
     * check — the spec forbids asking a model for them, the import locates the
     * quote itself — so "located" means "found verbatim in the text".
     */
    QUOTE_NOT_IN_LINE,

    /** `type` is not one of the types allowed for the line's language. */
    UNSUPPORTED_TYPE,

    /** `order` is below 1, or repeats an order already taken in the same line. */
    INVALID_ORDER,

    /** A point with the same `(type, quote)` already passed earlier in the line. */
    DUPLICATE_POINT,

    /** `explanation` exceeds [GRAMMAR_EXPLANATION_MAX_LENGTH] UTF-16 units. */
    EXPLANATION_TOO_LONG,

    /** Any field carries markup, a script fragment, a URL or an event handler. */
    UNSAFE_CONTENT,

    /**
     * The point is the fourth (or later) point of its line, past
     * [GRAMMAR_PACK_MAX_POINTS_PER_LINE]. The prompt asks for at most that many
     * points per line, so a longer list breaks the contract however good the
     * individual points look: the surplus is flagged rather than silently
     * dropped, so a preview can show what the model over-produced.
     */
    TOO_MANY_POINTS,
}

/**
 * The learner-facing sentence for one point issue.
 *
 * It lives next to the enum, the single place that decides *which* rule broke, so
 * the wording and the rule cannot drift apart or be duplicated at a call site.
 * Pure formatting: translating or rewording it can never change what an import
 * accepts.
 *
 * Every value gets its own sentence, and no two are equal: a preview lists them
 * side by side, so "引用不是该行歌词的原文片段。" must never be shown for a point
 * that was actually refused for its type.
 */
fun GrammarPointIssue.message(): String = when (this) {
    GrammarPointIssue.EMPTY_FIELD -> "类型、引用或解释为空。"
    GrammarPointIssue.QUOTE_NOT_IN_LINE -> "引用不是该行歌词的原文片段。"
    GrammarPointIssue.UNSUPPORTED_TYPE -> "语法点类型不在该语言的允许列表内。"
    GrammarPointIssue.INVALID_ORDER -> "顺序小于 1，或与同行的另一个语法点重复。"
    GrammarPointIssue.DUPLICATE_POINT -> "同一行里已有类型和引用都相同的语法点。"
    GrammarPointIssue.EXPLANATION_TOO_LONG ->
        "解释过长（超过 $GRAMMAR_EXPLANATION_MAX_LENGTH 个字符）。"
    GrammarPointIssue.UNSAFE_CONTENT -> "内容含有标记、脚本或链接，不能安全显示。"
    GrammarPointIssue.TOO_MANY_POINTS ->
        "该行语法点超过 $GRAMMAR_PACK_MAX_POINTS_PER_LINE 个，多出的点不导入。"
}

/**
 * Maximum accepted explanation length, in UTF-16 code units (what
 * `String.length` counts). A hint explains one construction in one sentence or
 * two; anything longer is a wall of text, not a hint, and is rejected rather
 * than rendered.
 */
const val GRAMMAR_EXPLANATION_MAX_LENGTH = 280

/**
 * Substrings that make a field unsafe to render.
 *
 * Angle brackets are included although a plain lyric line *could* in principle
 * contain them: LRC inline timing is already stripped before `normalizedText`
 * is stored, so an author-supplied `<` or `>` is far more likely to be markup
 * than lyrics, and refusing it keeps the renderer free of any HTML path.
 * Matching is case-insensitive; the list is intentionally blunt (no HTML
 * parser) because rejecting a rare legitimate string is far cheaper than
 * rendering a script.
 *
 * A bare `data:` is deliberately **not** listed: it also matches ordinary
 * words such as "metadata:" in an explanation. Only the two data-URI forms a
 * renderer could fetch or display (`data:text`, `data:image`) are refused.
 */
private val UNSAFE_FRAGMENTS = listOf(
    "<",
    ">",
    "javascript:",
    "http://",
    "https://",
    "data:text",
    "data:image",
    "onerror=",
    "onclick=",
    "onload=",
    "onmouseover=",
)

/**
 * One grammar point's verdict.
 *
 * [issue] is `null` for a point that passed every check; otherwise it is the
 * **first** rule violated, in the fixed order the validator documents. Only one
 * issue is reported so a caller has a single, stable reason to act on.
 *
 * [lineKey] echoes [GrammarLine.lineKey] rather than the row id, so the verdict
 * stays valid across a re-import that renumbers the database.
 */
data class GrammarPointValidation(
    val lineKey: String,
    val point: GrammarPoint,
    val issue: GrammarPointIssue?,
)

/**
 * Every point verdict for one matched pack line, in the pack's point order.
 *
 * A line with no points still yields an entry (with an empty list) so a preview
 * can show "this line has no grammar hints" instead of dropping it silently.
 */
data class GrammarLinePointValidation(
    val lineKey: String,
    val points: List<GrammarPointValidation>,
)

/**
 * Validates the grammar points of every matched pack line against the real
 * lyric text they were matched to.
 *
 * **Scope.** Only lines whose [GrammarLineMatch.status] is
 * [GrammarLineMatchStatus.MATCHED] are validated: an unmatched pack line has no
 * trustworthy "original line" to check a quote against, and T14.3 already
 * reports it as invalid or uncovered. The result keeps the order of
 * `matching.matches`, filtered to those lines, so a caller can still align it
 * with the original list.
 *
 * **Which language's whitelist.** The pack's `language` wins when it carries
 * one (it is the author's claim about this exact line, and a matched line has
 * already been proven to agree with the stored language). If it is blank the
 * stored line's own tag is used; if that is blank too, English is assumed,
 * because the T13 prompt and the first-version packs are English-first — the
 * final fallback is documented here rather than left implicit.
 *
 * **Rule order.** Each point is judged against the rules below in order and
 * stops at the first one it breaks, so the reported issue is deterministic:
 *
 * 1. [GrammarPointIssue.EMPTY_FIELD] — any of `type` / `quote` / `explanation`
 *    [String.isBlank].
 * 2. [GrammarPointIssue.QUOTE_NOT_IN_LINE] — `quote` is not an exact substring
 *    of the line's normalized text. Case-sensitive, no trimming, no whitespace
 *    folding: an exact quote is exact, and near-misses are exactly what a
 *    hallucinated hint looks like.
 * 3. [GrammarPointIssue.UNSUPPORTED_TYPE] — `type.trim().lowercase()` is not in
 *    the line's whitelist.
 * 4. [GrammarPointIssue.INVALID_ORDER] — `order < 1`, or equal to the order of
 *    an earlier point that already **passed** in this line. First come, first
 *    kept: a point that itself failed never claims an order slot.
 * 5. [GrammarPointIssue.UNSAFE_CONTENT] — any field contains a fragment from
 *    the unsafe list (HTML angle brackets, script/URL/handler fragments,
 *    case-insensitive). Safety is judged **before** the duplicate and length
 *    rules, so a dangerous field is always reported as unsafe, never masked by
 *    a milder complaint about the same point.
 * 6. [GrammarPointIssue.TOO_MANY_POINTS] — the point is the fourth or later
 *    point of its line, i.e. its position exceeds
 *    [GRAMMAR_PACK_MAX_POINTS_PER_LINE]. Checked after the safety rule so a
 *    surplus point that is also unsafe still reports the safety issue.
 * 7. [GrammarPointIssue.DUPLICATE_POINT] — `(type.trim().lowercase(), quote)`
 *    matches an earlier point that passed. Again only passed points reserve a
 *    pair, so one bad point cannot poison the rest.
 * 8. [GrammarPointIssue.EXPLANATION_TOO_LONG] — `explanation.length` exceeds
 *    [GRAMMAR_EXPLANATION_MAX_LENGTH] (UTF-16 units).
 *
 * **Pure function.** No DAO, no I/O, no exceptions; a line with no points
 * yields an empty point list rather than being omitted.
 */
fun validateGrammarPoints(matching: GrammarLineMatching): List<GrammarLinePointValidation> =
    matching.matches
        .filter { it.status == GrammarLineMatchStatus.MATCHED }
        .map { match -> validateLinePoints(match) }

/** Validates every point of one matched line, threading the "already passed" state. */
private fun validateLinePoints(match: GrammarLineMatch): GrammarLinePointValidation {
    val lineKey = match.packLine.lineKey
    // MATCHED guarantees the line; `.orEmpty()` only keeps the function total
    // (no exception) if a caller ever hands in a hand-built, inconsistent match.
    val originalText = match.matchedLine?.normalizedText.orEmpty()
    val language = resolveLanguage(match)
    val allowedTypes = if (language == JAPANESE_LANGUAGE) {
        JAPANESE_GRAMMAR_TYPES
    } else {
        ENGLISH_GRAMMAR_TYPES
    }
    val acceptedOrders = HashSet<Int>()
    val acceptedPairs = HashSet<Pair<String, String>>()
    // The point count is positional, not "how many passed": the prompt asks for
    // at most three points per line, so the fourth point in the list is surplus
    // even when an earlier one was rejected for its own reasons.
    val verdicts = match.packLine.points.mapIndexed { index, point ->
        val issue = judgePoint(point, index, originalText, allowedTypes, acceptedOrders, acceptedPairs)
        if (issue == null) {
            acceptedOrders.add(point.order)
            acceptedPairs.add(point.type.trim().lowercase() to point.quote)
        }
        GrammarPointValidation(lineKey = lineKey, point = point, issue = issue)
    }
    return GrammarLinePointValidation(lineKey = lineKey, points = verdicts)
}

/**
 * The language whose whitelist applies: pack first, then the stored line, then
 * English. Only `ja` and `en` are distinguished today; anything else (a third
 * language such as `zh-Hant`, or a regional tag like `en-US`) is validated
 * against the **English** whitelist, so a pack for a language the app has no
 * vocabulary for still validates as English rather than rejecting every point
 * as unsupported. The Language Pack will widen this.
 */
private fun resolveLanguage(match: GrammarLineMatch): String {
    val packLanguage = match.packLine.language?.trim().orEmpty()
    if (packLanguage.isNotEmpty()) return normalizeLanguage(packLanguage)
    val lineLanguage = match.matchedLine?.language?.trim().orEmpty()
    if (lineLanguage.isNotEmpty()) return normalizeLanguage(lineLanguage)
    return ENGLISH_LANGUAGE
}

/** Collapses a tag like `ja-JP` / `JA` to the two-letter base the whitelists use. */
private fun normalizeLanguage(tag: String): String =
    tag.substringBefore('-').substringBefore('_').lowercase()

/** Judges one point and stops at the first rule it breaks. */
private fun judgePoint(
    point: GrammarPoint,
    pointIndex: Int,
    originalText: String,
    allowedTypes: Set<String>,
    acceptedOrders: Set<Int>,
    acceptedPairs: Set<Pair<String, String>>,
): GrammarPointIssue? {
    if (point.type.isBlank() || point.quote.isBlank() || point.explanation.isBlank()) {
        return GrammarPointIssue.EMPTY_FIELD
    }
    if (!originalText.contains(point.quote)) {
        return GrammarPointIssue.QUOTE_NOT_IN_LINE
    }
    val normalizedType = point.type.trim().lowercase()
    if (normalizedType !in allowedTypes) {
        return GrammarPointIssue.UNSUPPORTED_TYPE
    }
    if (point.order < 1 || point.order in acceptedOrders) {
        return GrammarPointIssue.INVALID_ORDER
    }
    // Safety before the milder duplicate/length complaints: a point carrying
    // markup must never be reported as merely too long or duplicated.
    if (containsUnsafeContent(point)) {
        return GrammarPointIssue.UNSAFE_CONTENT
    }
    if (pointIndex >= GRAMMAR_PACK_MAX_POINTS_PER_LINE) {
        return GrammarPointIssue.TOO_MANY_POINTS
    }
    if ((normalizedType to point.quote) in acceptedPairs) {
        return GrammarPointIssue.DUPLICATE_POINT
    }
    if (point.explanation.length > GRAMMAR_EXPLANATION_MAX_LENGTH) {
        return GrammarPointIssue.EXPLANATION_TOO_LONG
    }
    return null
}

/** Whether any author-supplied field carries a markup/script/URL fragment. */
private fun containsUnsafeContent(point: GrammarPoint): Boolean {
    val fields = listOf(point.type, point.quote, point.explanation)
    return fields.any { field ->
        val lowered = field.lowercase()
        UNSAFE_FRAGMENTS.any { fragment -> lowered.contains(fragment) }
    }
}

private const val ENGLISH_LANGUAGE = "en"
private const val JAPANESE_LANGUAGE = "ja"
