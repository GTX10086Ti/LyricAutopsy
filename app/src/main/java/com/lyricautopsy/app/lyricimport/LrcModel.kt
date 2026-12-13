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
 * A parsed lyric line. End time and line language are intentionally left open
 * for the metadata/timing tickets; nothing here is persisted by the preview.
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
