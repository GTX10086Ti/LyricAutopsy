package com.lyricautopsy.app.lyricimport

import java.lang.Character.UnicodeScript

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
        /** Ticket 09: reliable UTF-16 spans on [normalizedOriginal], ordered. */
        val reliableSpans: List<LrcReliableSpan> = emptyList(),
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
            reliableSpans = ReliableInlineSpans.fromParsedRanges(line.text, line.inlineTextRanges),
        )
        if (rule == LyricSplitRule.NONE ||
            rule == LyricSplitRule.SAME_TIME ||
            rule == LyricSplitRule.UNTIMED_NEXT
        ) {
            return whole
        }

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
        val adjustedStart = (line.unclampedStartTimeMs - allLineOffset + originalLineOffset)
            .coerceAtLeast(0L)

        // Ticket 09: map only original-side inline TIME markers into the final
        // original. Translation-side markers (including a marker sitting at the
        // split boundary) never contribute a word span.
        val reliableSpans = ReliableInlineSpans.fromSplitView(
            view = viewText,
            markers = bodyMarkers
                .filter {
                    it.marker.kind == LrcSourceMarkerKind.INLINE_TIME &&
                        it.viewIndex < boundary.start
                }
                .mapNotNull { bodyMarker ->
                    bodyMarker.marker.rawTimeMs?.let { raw ->
                        ReliableInlineSpans.ViewTimeMarker(
                            viewIndex = bodyMarker.viewIndex,
                            timeMs = raw + globalOffsetMs + originalLineOffset,
                        )
                    }
                },
            boundaryStart = boundary.start,
            finalOriginal = originalText,
        )

        return SplitResult(
            startTimeMs = adjustedStart,
            normalizedOriginal = originalText,
            translationText = translationText,
            originalInlineTimingMs = originalInlineTimings,
            inlineTextRanges = null,
            splitApplied = true,
            reliableSpans = reliableSpans,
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
        LyricSplitRule.SPACE_BOUNDARY -> findUniqueLatinHanSpaceBoundary(view)
        LyricSplitRule.SAME_TIME, LyricSplitRule.UNTIMED_NEXT -> null
    }

    private enum class LetterScript {
        LATIN,
        HAN,
        KANA,
        OTHER,
    }

    private fun findUniqueLatinHanSpaceBoundary(view: String): Boundary? {
        val candidates = mutableListOf<Int>()
        var index = 1
        while (index < view.length) {
            if (view[index] == ' ' &&
                view[index - 1] != ' ' &&
                view.getOrNull(index + 1) != ' '
            ) {
                val leftSide = view.substring(0, index)
                val rightSide = view.substring(index + 1)
                val left = sideLetterScript(leftSide)
                val right = sideLetterScript(rightSide)
                val lastLetter = lastSignificantLetterScript(view, index - 1)
                val firstLetter = firstSignificantLetterScript(view, index + 1)
                if (left == lastLetter && right == firstLetter &&
                    isLatinHanTransition(left, right)
                ) {
                    candidates += index
                }
            }
            index += 1
        }
        if (candidates.size != 1) return null
        val at = candidates.single()
        return Boundary(at, at + 1)
    }

    private fun isLatinHanTransition(left: LetterScript?, right: LetterScript?): Boolean =
        left != null && right != null &&
            ((left == LetterScript.LATIN && right == LetterScript.HAN) ||
                (left == LetterScript.HAN && right == LetterScript.LATIN))

    /**
     * Classifies one side of a candidate space when punctuation and digits are
     * ignored. Mixed Han and kana, or Latin with either, yield null so Han-kana
     * gaps never split and ambiguous sides stay whole.
     */
    private fun lastSignificantLetterScript(view: String, start: Int): LetterScript? {
        var index = start
        while (index >= 0) {
            val char = view[index]
            when {
                char.isWhitespace() -> index -= 1
                char.isDigit() || !char.isLetter() -> index -= 1
                else -> return letterScriptOf(char)
            }
        }
        return null
    }

    private fun firstSignificantLetterScript(view: String, start: Int): LetterScript? {
        var index = start
        while (index < view.length) {
            val char = view[index]
            when {
                char.isWhitespace() -> return null
                char.isDigit() || !char.isLetter() -> index += 1
                else -> return letterScriptOf(char)
            }
        }
        return null
    }

    private fun letterScriptOf(char: Char): LetterScript? = when (UnicodeScript.of(char.code)) {
        UnicodeScript.LATIN -> LetterScript.LATIN
        UnicodeScript.HAN -> LetterScript.HAN
        UnicodeScript.HIRAGANA,
        UnicodeScript.KATAKANA,
        -> LetterScript.KANA
        else -> LetterScript.OTHER
    }

    private fun sideLetterScript(side: String): LetterScript? {
        var latin = false
        var han = false
        var kana = false
        for (char in side) {
            if (char.isWhitespace() || char.isDigit() || !char.isLetter()) continue
            when (val script = letterScriptOf(char)) {
                LetterScript.LATIN -> latin = true
                LetterScript.HAN -> han = true
                LetterScript.KANA -> kana = true
                LetterScript.OTHER, null -> return null
            }
        }
        if (!latin && !han && !kana) return null
        if (latin && han) return null
        if (latin && kana) return null
        if (han && kana) return null
        return when {
            latin -> LetterScript.LATIN
            han -> LetterScript.HAN
            else -> LetterScript.KANA
        }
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
