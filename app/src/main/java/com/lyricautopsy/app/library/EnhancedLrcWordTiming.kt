package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.lyricimport.LrcParseOutcome
import com.lyricautopsy.app.lyricimport.LrcParser

internal const val ENHANCED_LRC_SOURCE = "增强 LRC"

/**
 * Recovers word timings for an existing song from its immutable raw LRC line.
 *
 * Nothing is stored, rewritten or reimported: [LyricLineEntity.rawText] already
 * contains the inline tags. Recovery is accepted only when re-parsing that raw
 * source produces exactly the text the learner is looking at
 * ([LyricLineEntity.normalizedText]). A mismatch, a legacy timestamp list with
 * no text boundaries, or a partially timed line yields no fabricated timing.
 *
 * Each inline time marks the start of the text that follows it. Its end is the
 * next inline time; only the last segment may borrow the line's normalized end,
 * and only when that end is a real boundary after the segment starts.
 */
object EnhancedLrcWordTimingSource : PracticeWordTimingSource {
    override fun timingsFor(line: LyricLineEntity): List<PracticeWordTiming> {
        val raw = line.rawText.takeIf { it.isNotBlank() } ?: return emptyList()
        val outcome = LrcParser.parse(raw)
        if (outcome !is LrcParseOutcome.Success) return emptyList()
        val parsed = outcome.result.lines.firstOrNull { it.startTimeMs == line.rawStartTimeMs }
            ?: outcome.result.lines.firstOrNull()
            ?: return emptyList()
        // The displayed original must agree with the source, including spelling.
        if (parsed.text != line.normalizedText) return emptyList()
        val ranges = parsed.inlineTextRanges?.takeIf { it.isNotEmpty() } ?: return emptyList()

        return ranges.mapIndexedNotNull { index, range ->
            val nextStart = ranges.getOrNull(index + 1)?.timeMs
                ?: line.endTimeMs.takeIf { it > range.timeMs }
            val startMs = (range.timeMs).coerceAtLeast(line.startTimeMs)
            val endMs = nextStart?.coerceAtLeast(startMs) ?: return@mapIndexedNotNull null
            if (endMs <= startMs) return@mapIndexedNotNull null
            PracticeWordTiming(
                utf16Start = range.utf16Start,
                utf16End = range.utf16End.coerceAtMost(line.normalizedText.length),
                startMs = startMs,
                endMs = endMs,
                source = ENHANCED_LRC_SOURCE,
                candidateId = "enhanced-lrc-$index",
            )
        }
    }
}
