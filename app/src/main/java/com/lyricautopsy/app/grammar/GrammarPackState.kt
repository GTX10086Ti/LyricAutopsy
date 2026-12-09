package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GrammarPackEntity

/**
 * The learner-visible state of the one Grammar Pack attached to a song (T14.10).
 *
 * This is derived, never stored: the database keeps only the pack and its
 * lines/points, and the screen recomputes the state from the current lyrics, so
 * the state can never drift from the rows that produced it. [label] is the
 * text a screen shows verbatim, so two screens cannot word the same state two
 * different ways.
 *
 * [REJECTED] is the only state that describes an *attempt* rather than stored
 * data. A rejected import writes nothing (T14.9), so it can never be derived
 * from rows; it is produced by [stateAfterRejectedImport] at the moment the
 * screen receives a [GrammarPackAtomicImportResult.Rejected].
 */
enum class GrammarPackState(val label: String) {
    /**
     * No usable hint for this song: either no pack was ever imported, or a pack
     * exists but covers none of the lines the learner can read. Both look the
     * same on screen — nothing to show — so they share one state.
     */
    NONE("暂无语法提示"),

    /** A pack exists, matches the current lyrics, and covers every lyric line. */
    READY("语法提示已就绪"),

    /** A pack exists and matches the current lyrics, but covers only some lines. */
    PARTIAL("语法提示部分覆盖"),

    /**
     * A pack exists but was produced for another revision of the lyrics. Shown
     * as a normal, visible warning state — stale hints are still readable, they
     * are only known to be out of date.
     */
    STALE("语法提示已过期（歌词已变化）"),

    /** An import attempt was rejected and no pack has ever been stored. */
    REJECTED("语法提示导入被拒绝"),
}

/**
 * Everything [deriveGrammarPackState] needs, already read from storage.
 *
 * Keeping this a plain data class (no Android, no DAO, no Flow) is what makes
 * the rule set unit-testable and keeps the screen free of query logic: the
 * [GrammarPackStateSource] assembles it, the derivation reads it.
 */
data class GrammarPackStateInput(
    /** The stored pack attached to this track, or `null` when none was imported. */
    val pack: GrammarPackEntity?,
    /** `lyricsFingerprintOf(currentLines)` — over *all* lines, the import's mapping. */
    val currentLyricsFingerprint: String,
    /** `lineKey` of every readable line: invalid-timing lines are excluded. */
    val currentLineKeys: Set<String>,
    /** The `lineKey`s of the pack that actually hold at least one point. */
    val coveredLineKeys: Set<String>,
)

/**
 * Derives the state from storage, in this fixed order:
 *
 * 1. `pack == null` → [GrammarPackState.NONE]. Nothing was imported, so there
 *    is nothing to be stale or partial about.
 * 2. `pack.lyricsFingerprint != currentLyricsFingerprint` → [GrammarPackState.STALE].
 *    Staleness is decided **before** coverage: if the lyrics changed, talking
 *    about which lines are covered is meaningless, because the pack's lines may
 *    now point at text that no longer exists.
 * 3. No covered current line → [GrammarPackState.NONE]. This covers both "no
 *    readable line at all" and "readable lines exist but none is covered": in
 *    either case the learner would see no hint anywhere, so calling the pack
 *    "ready" or even "partial" would promise something the screen cannot show.
 *    The prototype words this as "暂无提示", which is exactly [GrammarPackState.NONE].
 * 4. Covered == current lines → [GrammarPackState.READY].
 * 5. Anything else (0 < covered < all) → [GrammarPackState.PARTIAL]. Only now is
 *    a pack row with a matching fingerprint still worth flagging as incomplete,
 *    because some readable line does carry a hint.
 *
 * Coverage uses [GrammarPackStateInput.coveredLineKeys], i.e. lines with at least
 * one point: an imported line with every point refused by validation holds no
 * hint and therefore does not cover its lyric line.
 *
 * Coverage counts only the lines a learner can actually read: the source drops
 * `INVALID_TIMING` lines from [GrammarPackStateInput.currentLineKeys], because
 * the detail screen never renders them. The fingerprint is the asymmetric case —
 * it is computed over *all* lines, exactly as the import computes it, so a pack
 * produced for the same song still matches; it is never filtered.
 *
 * Staleness and timestamps: [pack]'s `lyricsFingerprint` is produced by
 * [lyricsFingerprintOf], which hashes only line key (normalized text + ordinal),
 * language and line order — never a timestamp. Re-timing a line (LRC offset
 * edit) leaves the fingerprint identical and therefore does **not** mark the
 * pack stale, exactly as the spec requires. Only changed text, changed order or
 * changed language do. `importedAt` / `packGeneratedAt` are provenance only and
 * play no part in this decision.
 */
fun deriveGrammarPackState(input: GrammarPackStateInput): GrammarPackState {
    val pack = input.pack ?: return GrammarPackState.NONE
    if (pack.lyricsFingerprint != input.currentLyricsFingerprint) {
        return GrammarPackState.STALE
    }
    val covered = input.currentLineKeys intersect input.coveredLineKeys
    if (covered.isEmpty()) {
        return GrammarPackState.NONE
    }
    return if (covered.size == input.currentLineKeys.size) {
        GrammarPackState.READY
    } else {
        GrammarPackState.PARTIAL
    }
}

/**
 * The state a screen shows right after an import attempt was rejected (or needs
 * confirmation, which is also a zero-write outcome in T14.9).
 *
 * A rejection never writes, so the stored data is unchanged:
 * - with no existing pack, the rejection is the only information available, so
 *   the screen says [GrammarPackState.REJECTED];
 * - with an existing pack, the old pack is still there and still usable, so the
 *   screen keeps showing *its* derived state; a new rejected attempt must never
 *   contaminate the display of a pack that still works. That derived state can
 *   itself be [GrammarPackState.NONE] (a stored pack with no usable hint), and
 *   then the screen says NONE — the old pack really does show nothing.
 *
 * This lives here, not in the UI, so both screens decide identically and the
 * rule is pinned by a unit test.
 */
fun stateAfterRejectedImport(
    existingPack: GrammarPackEntity?,
    input: GrammarPackStateInput,
): GrammarPackState = if (existingPack == null) {
    GrammarPackState.REJECTED
} else {
    deriveGrammarPackState(input.copy(pack = existingPack))
}
