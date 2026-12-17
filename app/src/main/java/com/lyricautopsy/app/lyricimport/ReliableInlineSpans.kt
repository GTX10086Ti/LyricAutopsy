package com.lyricautopsy.app.lyricimport

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.longOrNull

/**
 * Ticket 09: maps original inline-LRC markers to reliable, zero-based half-open
 * UTF-16 spans on the FINAL original text and stores them as compact ordered
 * JSON in `lyric_lines.inlineRangesJson`.
 *
 * A span is kept only when the marker's own text segment agrees exactly with
 * the corresponding substring of the final original. Nothing is guessed from
 * token counts, translation markers or text similarity: every accepted span
 * comes from a real source marker whose text survived cleanup. Offsets are
 * already applied by [LrcParser] exactly once; this layer never shifts time.
 */
internal object ReliableInlineSpans {

    /** An original-side inline time marker placed in the marker-removed view. */
    data class ViewTimeMarker(val viewIndex: Int, val timeMs: Long)

    /**
     * Non-split rows: the parser already validated that each range's text is
     * exactly the displayed original substring and applied offsets once. Keep
     * those ranges, rejecting anything out of bounds, reversed, overlapping or
     * splitting a UTF-16 surrogate pair.
     */
    fun fromParsedRanges(text: String, ranges: List<LrcInlineTextRange>?): List<LrcReliableSpan> {
        if (ranges.isNullOrEmpty()) return emptyList()
        val spans = mutableListOf<LrcReliableSpan>()
        var cursor = 0
        ranges.forEach { range ->
            val start = range.utf16Start
            val end = range.utf16End
            if (start < cursor || start < 0 || end <= start || end > text.length) return emptyList()
            if (splitsSurrogate(text, start) || splitsSurrogate(text, end)) return emptyList()
            if (text.substring(start, end) != range.text) return emptyList()
            spans += LrcReliableSpan(start, end, range.timeMs)
            cursor = end
        }
        return spans
    }

    /**
     * Split rows: [view] is the source body with every recognized inline marker
     * removed and whitespace intact (the same view [LrcRuleSplitter] uses).
     * [markers] are the original-side inline TIME markers in that view with
     * their already offset-adjusted times. [boundaryStart] is the view index
     * where the translation side begins; a marker at or after it belongs only
     * to the translation and is dropped.
     *
     * Each marker owns the view text up to the next original-side marker or the
     * split boundary. Cleanup mirrors the original side (collapse runs of
     * spaces/tabs, trim), and the marker's source position is mapped through
     * that cleanup so repeated words keep their own occurrence. A
     * segment that is empty, absent, out of bounds or surrogate-splitting is
     * rejected without inventing a boundary.
     */
    fun fromSplitView(
        view: String,
        markers: List<ViewTimeMarker>,
        boundaryStart: Int,
        finalOriginal: String,
    ): List<LrcReliableSpan> {
        val originalSide = markers
            .filter { it.viewIndex >= 0 && it.viewIndex < boundaryStart }
            .sortedBy { it.viewIndex }
        if (originalSide.isEmpty()) return emptyList()

        val spans = mutableListOf<LrcReliableSpan>()
        val cleanedPositions = IntArray(view.length + 1)
        var cleanedLength = 0
        var hasContent = false
        var previousWasWhitespace = false
        view.forEachIndexed { sourceIndex, char ->
            cleanedPositions[sourceIndex] = cleanedLength
            if (char == ' ' || char == '\t') {
                if (hasContent && !previousWasWhitespace) cleanedLength++
                previousWasWhitespace = true
            } else {
                cleanedLength++
                hasContent = true
                previousWasWhitespace = false
            }
        }
        cleanedPositions[view.length] = cleanedLength
        originalSide.forEachIndexed { index, marker ->
            val segmentEnd = originalSide.getOrNull(index + 1)?.viewIndex?.coerceAtMost(boundaryStart)
                ?: boundaryStart
            if (segmentEnd <= marker.viewIndex || marker.viewIndex > view.length || segmentEnd > view.length) {
                return@forEachIndexed
            }
            val cleaned = view.substring(marker.viewIndex, segmentEnd)
                .replace(Regex("[ \t]{2,}"), " ")
                .trim()
            if (cleaned.isEmpty()) return@forEachIndexed
            // Preserve the source position through whitespace cleanup. A
            // text search can bind a repeated word to an earlier untimed one.
            val segmentText = view.substring(marker.viewIndex, segmentEnd)
            val firstTextOffset = segmentText.indexOfFirst { it != ' ' && it != '\t' }
            if (firstTextOffset < 0) return@forEachIndexed
            val found = cleanedPositions[marker.viewIndex + firstTextOffset]
            val end = found + cleaned.length
            if (found < 0 || end > finalOriginal.length) return@forEachIndexed
            if (splitsSurrogate(finalOriginal, found) || splitsSurrogate(finalOriginal, end)) {
                return@forEachIndexed
            }
            if (finalOriginal.substring(found, end) != cleaned) return@forEachIndexed
            spans += LrcReliableSpan(found, end, marker.timeMs)
        }
        return spans
    }

    /** Compact ordered JSON; null when nothing reliable can be stored. */
    fun serialize(spans: List<LrcReliableSpan>): String? = spans.takeIf { it.isNotEmpty() }?.let {
        Json.write(
            JsonValue.Arr(
                it.map { span ->
                    JsonValue.Obj(
                        linkedMapOf(
                            "utf16Start" to JsonValue.Num(span.utf16Start.toLong()),
                            "utf16End" to JsonValue.Num(span.utf16End.toLong()),
                            "timeMs" to JsonValue.Num(span.timeMs),
                        ),
                    )
                },
            ),
        )
    }

    /**
     * Reads stored spans back. Malformed JSON, non-integer fields or out-of-Int
     * offsets yield null so a reopened row can fall back instead of fabricating
     * a word boundary.
     */
    fun deserialize(value: String?): List<LrcReliableSpan>? {
        if (value.isNullOrBlank()) return null
        val root = runCatching { Json.parse(value) }.getOrNull() as? JsonValue.Arr ?: return null
        val spans = mutableListOf<LrcReliableSpan>()
        root.items.forEach { item ->
            val obj = item as? JsonValue.Obj ?: return null
            val start = obj.longOrNull("utf16Start") ?: return null
            val end = obj.longOrNull("utf16End") ?: return null
            val time = obj.longOrNull("timeMs") ?: return null
            if (start < 0 || start > Int.MAX_VALUE || end < 0 || end > Int.MAX_VALUE) return null
            spans += LrcReliableSpan(start.toInt(), end.toInt(), time)
        }
        return spans
    }

    /** Structural trust check against the reopened final original text. */
    fun structurallyValid(spans: List<LrcReliableSpan>, text: String): Boolean {
        var cursor = 0
        spans.forEach { span ->
            if (span.utf16Start < cursor || span.utf16Start < 0 ||
                span.utf16End <= span.utf16Start || span.utf16End > text.length
            ) {
                return false
            }
            if (splitsSurrogate(text, span.utf16Start) || splitsSurrogate(text, span.utf16End)) {
                return false
            }
            cursor = span.utf16End
        }
        return true
    }

    /** True when [index] sits between the two halves of a surrogate pair. */
    fun splitsSurrogate(text: String, index: Int): Boolean =
        index > 0 && index < text.length &&
            Character.isHighSurrogate(text[index - 1]) && Character.isLowSurrogate(text[index])
}
