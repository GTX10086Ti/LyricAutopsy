package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.lyricimport.LrcParseOutcome
import com.lyricautopsy.app.lyricimport.LrcParser
import com.lyricautopsy.app.lyricimport.LrcReliableSpan
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.lyricimport.ReliableInlineSpans

internal const val ENHANCED_LRC_SOURCE = "增强 LRC"

/**
 * Recovers word timings for an existing song from its immutable raw LRC line.
 *
 * Ticket 09 gives a freshly imported line its own reliable spans in
 * [LyricLineEntity.inlineRangesJson]. Those spans are already mapped to the
 * final original (zero-based half-open UTF-16) with offsets applied exactly
 * once at import, so they are used directly when they still agree with the
 * stored text and raw source. A stored span that cannot be trusted after
 * reopen (adjusted text, surrogate split, translation-only marker, disagreeing
 * offsets/times) never fabricates a word: the row falls back to the V1.1
 * behavior, which itself returns empty timing unless re-parsing the raw source
 * reproduces exactly the text the learner is looking at.
 *
 * V1.1 recovery remains the source of truth for legacy/unreliable rows: reparse
 * the raw line, require exact [LyricLineEntity.normalizedText] agreement, fold
 * file and line offsets once, and fall back to empty rather than guessing.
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

        // V1.1 selection: exact normalized-text agreement identifies which
        // occurrence of a repeated/multi-timestamp source line this row is.
        val candidate = chooseSourceLine(
            candidates = outcome.result.lines.filter { it.text == line.normalizedText },
            line = line,
        )
        val legacy = legacyTimings(candidate, line)

        val stored = ReliableInlineSpans.deserialize(line.inlineRangesJson)
        if (stored.isNullOrEmpty()) return legacy
        // Stored offsets are zero-based UTF-16 spans into the final original.
        // Structural failure or a disagreement with the reopened text/time must
        // never fabricate a word boundary: V1.1 fallback yields empty timing.
        if (!ReliableInlineSpans.structurallyValid(stored, line.normalizedText)) return emptyList()
        val trusted = if (legacy.isNotEmpty()) {
            // Both layers exist: they must agree on text spans and final times.
            // No shift is applied again to the stored values.
            stored.size == legacy.size && stored.zip(legacy).all { (span, recovered) ->
                span.utf16Start == recovered.utf16Start &&
                    span.utf16End == recovered.utf16End &&
                    span.timeMs == recovered.startMs
            }
        } else {
            // Split/row-paired rows have no V1.1 reparse candidate (the raw row
            // still holds the translation). Trust the stored span only when its
            // text and offset-adjusted time match a real raw inline marker.
            rawRangesAgree(line, stored, outcome.result.lines)
        }
        if (!trusted) return emptyList()
        return storedToTimings(stored, line)
    }

    /**
     * V1.1 timing from a re-parsed source line. `fileOffsetMs` is the `[offset:]`
     * header that a single raw row cannot see; `normalizedShiftMs` is an
     * existing correction layer. Their sum collapses to
     * `line.startTimeMs - candidate.startTimeMs`, applied exactly once, so a
     * `<+N>` line offset already handled by [LrcParser] is never applied twice.
     */
    private fun legacyTimings(
        parsed: ParsedLyricLine?,
        line: LyricLineEntity,
    ): List<PracticeWordTiming> {
        if (parsed == null) return emptyList()
        val shiftMs = line.startTimeMs - parsed.startTimeMs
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
     * A raw source line can carry several `[mm:ss.xx]` timestamps, and a file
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

    /**
     * For rows whose final original is a split/paired view of the raw source,
     * there is no exact reparse candidate. Each stored span still has to match
     * a genuine raw inline marker by its text and its already-offset time.
     */
    private fun rawRangesAgree(
        line: LyricLineEntity,
        spans: List<LrcReliableSpan>,
        parsedLines: List<ParsedLyricLine>,
    ): Boolean {
        return parsedLines.any { parsed ->
            // The raw parsed row must begin with the complete saved original side;
            // this check is row-level, not repeated for each timed segment.
            if (!parsed.text.startsWith(line.normalizedText)) return@any false
            val ranges = parsed.inlineTextRanges.orEmpty()
            val shiftMs = line.startTimeMs - parsed.unclampedStartTimeMs
            spans.all { span ->
                val text = runCatching {
                    line.normalizedText.substring(span.utf16Start, span.utf16End)
                }.getOrNull() ?: return@all false
                ranges.any { range ->
                    // A split row stores only the original side, while the raw
                    // source range can continue through an unmarked translation.
                    // Match exact position, text and marker time in source order.
                    range.utf16Start == span.utf16Start &&
                        span.utf16End <= line.normalizedText.length &&
                        span.utf16End == range.utf16End.coerceAtMost(line.normalizedText.length) &&
                        range.text.take(span.utf16End - span.utf16Start) == text &&
                        range.timeMs + shiftMs == span.timeMs
                }
            }
        }
    }

    private fun storedToTimings(
        spans: List<LrcReliableSpan>,
        line: LyricLineEntity,
    ): List<PracticeWordTiming> = spans.mapIndexedNotNull { index, span ->
        val timeMs = span.timeMs
        val nextStart = spans.getOrNull(index + 1)?.timeMs
            ?: line.endTimeMs.takeIf { it > timeMs }
        val startMs = timeMs.coerceAtLeast(line.startTimeMs)
        val endMs = nextStart?.coerceAtLeast(startMs) ?: return@mapIndexedNotNull null
        if (endMs <= startMs) return@mapIndexedNotNull null
        PracticeWordTiming(
            utf16Start = span.utf16Start,
            utf16End = span.utf16End,
            startMs = startMs,
            endMs = endMs,
            source = ENHANCED_LRC_SOURCE,
            candidateId = "inline-$index",
        )
    }
}
