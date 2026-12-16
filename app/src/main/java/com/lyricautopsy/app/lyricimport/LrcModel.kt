package com.lyricautopsy.app.lyricimport

/**
 * Provenance of a lyric line's end time. Ordinary LRC lines have a derived end
 * (the next line's start) that is computed in a later ticket; this enum keeps
 * the source explicit so raw and derived timing layers never get mixed.
 */
enum class LrcTimingSource {
    RAW,
    DERIVED,
}

/**
 * Kind of source marker preserved from the untouched LRC row.
 *
 * [TIMESTAMP] is a leading `[mm:ss.xx]` tag, [INLINE_TIME] is an enhanced-LRC
 * `<mm:ss.xx>` marker and [INLINE_OFFSET] is a line-level `<+/-N>` offset.
 */
enum class LrcSourceMarkerKind {
    TIMESTAMP,
    INLINE_TIME,
    INLINE_OFFSET,
}

/**
 * One recognized marker with its UTF-16 offsets into the preserved decoded
 * source document (including any leading BOM position). Offsets are half-open:
 * [sourceStartOffset] is the opening `<`/`[` and [sourceEndOffset] is one past
 * the closing `>`/`]`.
 */
data class LrcSourceMarker(
    val kind: LrcSourceMarkerKind,
    val sourceStartOffset: Int,
    val sourceEndOffset: Int,
    val rawTimeMs: Long? = null,
    val rawOffsetMs: Long? = null,
    val tagText: String = "",
)

/** A reliable timed span on the final original text (zero-based half-open UTF-16). */
data class LrcReliableSpan(
    val utf16Start: Int,
    val utf16End: Int,
    val timeMs: Long,
)

/**
 * A parsed lyric line. End time and line language are intentionally left open
 * for the metadata/timing tickets; nothing here is persisted by the preview.
 *
 * The `source*` fields preserve where this row came from in the exact decoded
 * source document, before BOM/newline handling, trimming, metadata removal or
 * multi-timestamp expansion. They are UTF-16 character offsets into that
 * document. [rawSourceLine] is the untouched row text without its line break
 * (and without the document's leading BOM).
 */
data class ParsedLyricLine(
    val startTimeMs: Long,
    val text: String,
    val rawLine: String,
    val lineNumber: Int,
    val lineLanguage: String? = null,
    val endTimeMs: Long? = null,
    val timingSource: LrcTimingSource = LrcTimingSource.RAW,
    val inlineTimingMs: List<Long> = emptyList(),
    /**
     * Text between consecutive inline tags, with UTF-16 offsets into [text].
     * A bare [inlineTimingMs] list cannot identify a repeated word; these
     * ranges can. Null means no reliable enhanced-LRC mapping exists.
     */
    val inlineTextRanges: List<LrcInlineTextRange>? = null,
    val rawSourceLine: String = rawLine,
    val sourceRowStartOffset: Int = 0,
    val sourceRowEndOffset: Int = 0,
    val sourceBodyStartOffset: Int = 0,
    val sourceBodyEndOffset: Int = 0,
    val sourceMarkers: List<LrcSourceMarker> = emptyList(),
    /** Effective start before non-negative clamping; used for SAME_TIME equality only. */
    val unclampedStartTimeMs: Long = startTimeMs,
    /** True for a nonempty source row with no timestamp (UNTIMED_NEXT pairing only). */
    val isUntimedText: Boolean = false,
)

data class LrcInlineTextRange(
    val utf16Start: Int,
    val utf16End: Int,
    val text: String,
    val timeMs: Long,
)

data class LrcParseResult(
    val lines: List<ParsedLyricLine>,
    val globalOffsetMs: Long = 0L,
    val skippedEmptyLines: Int = 0,
    val title: String? = null,
    val artist: String? = null,
)

data class LrcParseFailure(
    val lineNumber: Int,
    val reason: String,
) {
    fun describe(): String = "第 $lineNumber 行：$reason"
}

sealed interface LrcParseOutcome {
    data class Success(val result: LrcParseResult) : LrcParseOutcome
    data class Failure(val failure: LrcParseFailure) : LrcParseOutcome
}
