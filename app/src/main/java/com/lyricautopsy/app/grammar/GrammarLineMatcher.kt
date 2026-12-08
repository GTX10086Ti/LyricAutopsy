package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity

/**
 * Outcome of trying to attach one pack line to a line of the current lyrics.
 *
 * [MATCHED] is the only success; every other value is a distinct reason the pack
 * line cannot carry hints here. They are kept apart because the import reports
 * them differently (T14.5): an unknown key means the pack was produced for other
 * lyrics, a text or language difference means the line was edited after the
 * pack was produced, and a duplicated key means the pack document itself is
 * malformed.
 */
enum class GrammarLineMatchStatus {
    /** Key, text hash and language agree; the line was attached. */
    MATCHED,

    /** The pack line carries no key, or a key no current line has. */
    INVALID_LINE_KEY,

    /** The key exists, but the current text no longer hashes to `textHash`. */
    TEXT_MISMATCH,

    /** The key exists, but the pack's language differs from the line's. */
    LANGUAGE_MISMATCH,

    /** An earlier pack line already used this key; only the first one counts. */
    DUPLICATE_LINE_KEY,
}

/**
 * One judged pack line.
 *
 * [matchedLine] is non-null **only** for [GrammarLineMatchStatus.MATCHED]. When
 * it is set it is a local reference for joining hints to a row (playback,
 * highlighting) and never the reason the line was accepted: identity came from
 * [GrammarLine.lineKey], which a fresh import reproduces, while the row's
 * auto-increment id changes with every re-import.
 *
 * [currentIndex] is non-null **only** for [GrammarLineMatchStatus.MATCHED] as
 * well, and is purely local bookkeeping for one matching run: it is the
 * position of [matchedLine] in the `current` list the caller passed in, so the
 * same run can tell which rows it already consumed even when two rows hold
 * equal values. It is not identity, is not persisted, and means nothing outside
 * the call that produced it.
 */
data class GrammarLineMatch(
    val packLine: GrammarLine,
    val matchedLine: LyricLineEntity?,
    val status: GrammarLineMatchStatus,
    val currentIndex: Int? = null,
)

/**
 * Result of matching a pack's lines against the current lyrics.
 *
 * [matches] follows the order of the pack's lines, so a renderer can zip the two
 * lists. [uncovered] holds the current lines that no attached pack line refers
 * to, in `lineOrder` order — lyric lines the pack did not speak about, which the
 * import presents rather than silently leaving blank (T14.5).
 */
data class GrammarLineMatching(
    val matches: List<GrammarLineMatch>,
    val uncovered: List<LyricLineEntity>,
)

/**
 * Attaches every pack line to the current lyric line it addresses.
 *
 * **The stable [GrammarLine.lineKey] is the only identity.** Current lines are
 * indexed by their key and nothing else, so the result is reproducible across a
 * re-import, an app restart or a database migration — all of which renumber
 * `lyricLineId`. The id is never an input to the decision; it only breaks ties
 * when ordering [GrammarLineMatching.uncovered], purely so the output is stable.
 *
 * The list index of a current row is used for one local purpose only: recording
 * which row of the list a [GrammarLineMatch] consumed (see
 * [GrammarLineMatch.currentIndex]), so that [GrammarLineMatching.uncovered] can
 * be derived without leaning on reference equality or on the row id. Because
 * that bookkeeping is positional, the **first** row in `current` that carries a
 * key owns it: when the caller passes two rows with the same key, the first one
 * is the match target and the second is reported as uncovered. The duplicate
 * never displaces the first, and it never changes the first's verdict — a
 * later-listed row cannot out-vote an earlier one no matter what it contains.
 *
 * Besides the key, two independent echoes are cross-checked, because a matching
 * key alone cannot prove the pack still describes this text:
 *
 * - `textHash`, when the pack provides one, must equal the hash of the current
 *   normalized text ([textHash]). The pack's `text` is deliberately not compared
 *   character by character: the hash is the contract the export and the import
 *   share, and a pack that copied the hash correctly is accepted even if its
 *   `text` field was omitted. A missing or blank hash only skips that check —
 *   T14.1 accepts a pack without it.
 * - `language`, when the pack provides a non-blank one, must equal the line's
 *   stored language. Both sides are trimmed before comparing, so the padding a
 *   hand-edited pack or a padded source column may carry does not read as a
 *   difference; the key itself is *not* trimmed, because it is exact. A blank or
 *   absent language means "this line carries no language of its own" (the
 *   request exports exactly that for untagged lines), so there is nothing to
 *   compare; the stored column is nullable and the key writes it as `""`, so
 *   both sides use `""` for "untagged".
 *
 * A pack that repeats a key is malformed: the first occurrence owns the match and
 * every later one is [GrammarLineMatchStatus.DUPLICATE_LINE_KEY], which is
 * decided before the text and language checks so the repeat can never displace
 * or re-judge the first verdict.
 *
 * Two identical lyric lines are *not* merged. Their keys differ in the duplicate
 * ordinal segment (`...|1` and `...|2`), so two pack lines address them
 * separately and land on two different rows.
 *
 * Pure function: no DAO, no I/O, no exceptions. Empty [packLines] leaves every
 * current line uncovered; empty [current] marks every pack line
 * [GrammarLineMatchStatus.INVALID_LINE_KEY].
 */
fun matchGrammarLines(
    packLines: List<GrammarLine>,
    current: List<LyricLineEntity>,
): GrammarLineMatching {
    // Keyed by the content-derived key, never by `lyricLineId`. The first row
    // listed for a key keeps it: the map is filled with the earliest index only,
    // so a later duplicate stays in `current` (and ends up uncovered) without
    // overwriting the owner.
    val byKey = HashMap<String, IndexedValue<LyricLineEntity>>()
    for (entry in current.withIndex()) {
        byKey.putIfAbsent(entry.value.lineKey, entry)
    }
    val seenKeys = HashSet<String>()
    val matches = packLines.map { packLine -> classify(packLine, byKey, seenKeys) }
    return GrammarLineMatching(
        matches = matches,
        uncovered = uncoveredLines(current, matches),
    )
}

/**
 * Judges one pack line against the key index.
 *
 * [seenKeys] is shared across one matching run and is only extended for a key
 * that actually resolved to a line, so a blank key — which carries no identity —
 * stays [GrammarLineMatchStatus.INVALID_LINE_KEY] however often it appears.
 */
private fun classify(
    packLine: GrammarLine,
    byKey: Map<String, IndexedValue<LyricLineEntity>>,
    seenKeys: MutableSet<String>,
): GrammarLineMatch {
    val key = packLine.lineKey
    val entry = if (key.isBlank()) null else byKey[key]
    if (entry == null) {
        return unattached(packLine, GrammarLineMatchStatus.INVALID_LINE_KEY)
    }
    if (!seenKeys.add(key)) {
        return unattached(packLine, GrammarLineMatchStatus.DUPLICATE_LINE_KEY)
    }
    if (textDiffers(packLine, entry.value)) {
        return unattached(packLine, GrammarLineMatchStatus.TEXT_MISMATCH)
    }
    if (languageDiffers(packLine, entry.value)) {
        return unattached(packLine, GrammarLineMatchStatus.LANGUAGE_MISMATCH)
    }
    return GrammarLineMatch(
        packLine = packLine,
        matchedLine = entry.value,
        status = GrammarLineMatchStatus.MATCHED,
        currentIndex = entry.index,
    )
}

/** A judged pack line that keeps no local row: every kind of failure. */
private fun unattached(
    packLine: GrammarLine,
    status: GrammarLineMatchStatus,
): GrammarLineMatch = GrammarLineMatch(packLine, matchedLine = null, status = status)

/**
 * Whether the pack's text hash contradicts the current text. Only a provided
 * hash can: an absent or blank one is "not supplied", not "wrong".
 */
private fun textDiffers(packLine: GrammarLine, line: LyricLineEntity): Boolean {
    val expected = packLine.textHash?.takeIf { it.isNotBlank() } ?: return false
    return expected != textHash(line.normalizedText)
}

/**
 * Whether the pack contradicts the line's language. Both sides are trimmed so
 * the comparison is symmetric; a blank pack language is "not tagged on its own",
 * never a difference.
 */
private fun languageDiffers(packLine: GrammarLine, line: LyricLineEntity): Boolean {
    val packLanguage = packLine.language?.trim().orEmpty()
    if (packLanguage.isEmpty()) return false
    return packLanguage != line.language?.trim().orEmpty()
}

/**
 * The current lines no attached pack line refers to, ordered by `lineOrder` and
 * then by `lyricLineId` so the output is stable.
 *
 * "Referred to" is the positions the matches recorded in
 * [GrammarLineMatch.currentIndex]: each attached match consumes exactly one slot
 * of [current], so two rows holding equal values are still told apart, and no
 * row id — nor reference equality — is needed to know which one was consumed.
 * The id appears here only as a sort tie-break, never as identity.
 */
private fun uncoveredLines(
    current: List<LyricLineEntity>,
    matches: List<GrammarLineMatch>,
): List<LyricLineEntity> {
    val matchedIndexes = matches.mapNotNullTo(HashSet()) { it.currentIndex }
    return current
        .filterIndexed { index, _ -> index !in matchedIndexes }
        .sortedWith(compareBy({ it.lineOrder }, { it.lyricLineId }))
}
