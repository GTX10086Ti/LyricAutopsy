package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.lyricimport.LrcParseOutcome
import com.lyricautopsy.app.lyricimport.LrcParser
import com.lyricautopsy.app.lyricimport.ParsedLyricLine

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
 *
 * A file-level `[offset:+/-N]` header is a separate LRC line, so re-parsing a
 * single [LyricLineEntity.rawText] cannot see it. The stored raw and normalized
 * line starts do carry it. The difference between that re-parsed line start
 * and the stored raw start is the missing file offset; the difference between
 * the stored raw and normalized starts is an existing correction layer. Both
 * are folded into one shift, applied exactly once, so a `<+N>` line offset
 * already handled by [LrcParser] is never applied a second time.
 */
object EnhancedLrcWordTimingSource : PracticeWordTimingSource {
    override fun timingsFor(line: LyricLineEntity): List<PracticeWordTiming> {
        val raw = line.rawText.takeIf { it.isNotBlank() } ?: return emptyList()
        val outcome = LrcParser.parse(raw)
        if (outcome !is LrcParseOutcome.Success) return emptyList()
        val parsed = chooseSourceLine(
            candidates = outcome.result.lines.filter { it.text == line.normalizedText },
            line = line,
        ) ?: return emptyList()

        val normalizedShiftMs = line.startTimeMs - line.rawStartTimeMs
        val fileOffsetMs = line.rawStartTimeMs - parsed.startTimeMs
        val shiftMs = normalizedShiftMs + fileOffsetMs

        val ranges = parsed.inlineTextRanges?.takeIf { it.isNotEmpty() } ?: return emptyList()

        return ranges.mapIndexedNotNull { index, range ->
            val timeMs = range.timeMs + shiftMs
            val nextStart = ranges.getOrNull(index + 1)?.timeMs?.plus(shiftMs)
                ?: line.endTimeMs.takeIf { it > timeMs }
            val startMs = timeMs.coerceAtLeast(line.startTimeMs)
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

    /**
     * A source line can carry several `[mm:ss.xx]` timestamps, and a file
     * offset shifts all of them, so an exact raw-start match is not always
     * possible. The stored inline layer is the import-time record of the same
     * tags; agreeing deltas identify the right occurrence without changing any
     * stored value. Anything else stays unidentified (P05): falling back to the
     * nearest source line would silently attach another occurrence's times.
     */
    private fun chooseSourceLine(
        candidates: List<ParsedLyricLine>,
        line: LyricLineEntity,
    ): ParsedLyricLine? {
        if (candidates.isEmpty()) return null
        candidates.firstOrNull { it.startTimeMs == line.rawStartTimeMs }?.let { return it }
        val storedInline = runCatching {
            LyricLineImportMapper.deserializeInlineTimingMs(line.inlineTimingMs)
        }.getOrDefault(emptyList())
        if (storedInline.isNotEmpty()) {
            candidates.firstOrNull { candidate ->
                candidate.inlineTimingMs.size == storedInline.size &&
                    candidate.inlineTimingMs.zip(storedInline).all { (source, imported) ->
                        imported - source == line.rawStartTimeMs - candidate.startTimeMs
                    }
            }?.let { return it }
        }
        // Unsupported boundary: no timing rather than a nearest-guess attachment.
        return null
    }
}
