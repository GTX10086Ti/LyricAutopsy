package com.lyricautopsy.app.lyricimport

/**
 * Splits one parsed lyric line from its preserved source before cleanup.
 *
 * The raw body is read as a view of the exact decoded source with recognized
 * inline markers removed and all whitespace kept intact. A boundary is accepted
 * only when both sides are nonblank, so unmatched timed originals stay whole.
 * Translation-only markers are never kept in the original's inline timing.
 */
internal object LrcRuleSplitter {
    data class SplitResult(
        val startTimeMs: Long,
        val normalizedOriginal: String,
        val translationText: String?,
        val originalInlineTimingMs: List<Long>,
        val inlineTextRanges: List<LrcInlineTextRange>?,
        val splitApplied: Boolean,
    )

    private data class BodyMarker(
        val marker: LrcSourceMarker,
        val viewIndex: Int,
    )

    private data class Boundary(val start: Int, val end: Int)

    fun split(
        sourceText: String,
        line: ParsedLyricLine,
        globalOffsetMs: Long,
        rule: LyricSplitRule,
        separator: String?,
    ): SplitResult {
        val whole = SplitResult(
            startTimeMs = line.startTimeMs,
            normalizedOriginal = line.text,
            translationText = null,
            originalInlineTimingMs = line.inlineTimingMs,
            inlineTextRanges = line.inlineTextRanges,
            splitApplied = false,
        )
        if (rule == LyricSplitRule.NONE) return whole

        val markersInBody = line.sourceMarkers
            .filter { marker ->
                (marker.kind == LrcSourceMarkerKind.INLINE_TIME ||
                    marker.kind == LrcSourceMarkerKind.INLINE_OFFSET) &&
                    marker.sourceStartOffset >= line.sourceBodyStartOffset &&
                    marker.sourceEndOffset <= line.sourceBodyEndOffset
            }
            .sortedBy { it.sourceStartOffset }
        val view = StringBuilder()
        val bodyMarkers = mutableListOf<BodyMarker>()
        var sourceIndex = line.sourceBodyStartOffset
        var markerIndex = 0
        while (sourceIndex < line.sourceBodyEndOffset) {
            val marker = markersInBody.getOrNull(markerIndex)
            if (marker != null && marker.sourceStartOffset == sourceIndex) {
                bodyMarkers += BodyMarker(marker, view.length)
                sourceIndex = marker.sourceEndOffset
                markerIndex += 1
            } else {
                view.append(sourceText[sourceIndex])
                sourceIndex += 1
            }
        }
        val viewText = view.toString()
        val boundary = findBoundary(viewText, rule, separator) ?: return whole
        val leftRaw = viewText.substring(0, boundary.start)
        val rightRaw = viewText.substring(boundary.end)
        if (leftRaw.isBlank() || rightRaw.isBlank()) return whole

        val originalRemovedMarker = bodyMarkers.any { it.viewIndex <= boundary.start }
        val translationRemovedMarker = bodyMarkers.any { it.viewIndex >= boundary.end }
        val originalText = cleanupSide(leftRaw, originalRemovedMarker)
        val translationText = cleanupSide(rightRaw, translationRemovedMarker)
        if (originalText.isBlank() || translationText.isBlank()) return whole

        val allLineOffset = bodyMarkers
            .lastOrNull { it.marker.kind == LrcSourceMarkerKind.INLINE_OFFSET }
            ?.marker?.rawOffsetMs ?: 0L
        val originalLineOffset = bodyMarkers
            .lastOrNull {
                it.marker.kind == LrcSourceMarkerKind.INLINE_OFFSET &&
                    it.viewIndex <= boundary.start
            }
            ?.marker?.rawOffsetMs ?: 0L
        val originalInlineTimings = bodyMarkers
            .filter {
                it.marker.kind == LrcSourceMarkerKind.INLINE_TIME &&
                    it.viewIndex <= boundary.start
            }
            .mapNotNull { bodyMarker ->
                bodyMarker.marker.rawTimeMs?.let { raw ->
                    raw + globalOffsetMs + originalLineOffset
                }
            }

        // If a line-level offset lived only on the translation side, it must
        // not shift the original's start either.
        val adjustedStart = (line.startTimeMs - allLineOffset + originalLineOffset)
            .coerceAtLeast(0L)

        return SplitResult(
            startTimeMs = adjustedStart,
            normalizedOriginal = originalText,
            translationText = translationText,
            originalInlineTimingMs = originalInlineTimings,
            inlineTextRanges = null,
            splitApplied = true,
        )
    }

    private fun cleanupSide(raw: String, removedMarker: Boolean): String =
        if (removedMarker) {
            raw.replace(Regex("[ \t]{2,}"), " ").trim()
        } else {
            raw.trim()
        }

    private fun findBoundary(
        view: String,
        rule: LyricSplitRule,
        separator: String?,
    ): Boundary? = when (rule) {
        LyricSplitRule.NONE -> null
        LyricSplitRule.TAB -> findTabBoundary(view)
        LyricSplitRule.SPACES -> findSpaceRunBoundary(view)
        LyricSplitRule.CUSTOM -> findLiteralBoundary(view, separator.orEmpty())
    }

    private fun findTabBoundary(view: String): Boundary? {
        var index = view.indexOf('\t')
        while (index >= 0) {
            if (view.substring(0, index).isNotBlank() &&
                view.substring(index + 1).isNotBlank()
            ) {
                return Boundary(index, index + 1)
            }
            index = view.indexOf('\t', index + 1)
        }
        return null
    }

    private fun findSpaceRunBoundary(view: String): Boundary? {
        var index = 0
        while (index < view.length) {
            if (view[index] != ' ' || view.getOrNull(index + 1) != ' ') {
                index += 1
                continue
            }
            var end = index + 2
            while (end < view.length && view[end] == ' ') end += 1
            if (view.substring(0, index).isNotBlank() &&
                view.substring(end).isNotBlank()
            ) {
                return Boundary(index, end)
            }
            index = end
        }
        return null
    }

    private fun findLiteralBoundary(view: String, separator: String): Boundary? {
        if (separator.isEmpty()) return null
        var from = 0
        while (from <= view.length - separator.length) {
            val start = view.indexOf(separator, from)
            if (start < 0) return null
            val end = start + separator.length
            if (view.substring(0, start).isNotBlank() &&
                view.substring(end).isNotBlank()
            ) {
                return Boundary(start, end)
            }
            from = start + 1
        }
        return null
    }
}
