package com.lyricautopsy.app.library

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/** A highlight range on a lyric line's display text (UTF-16 code units). */
data class LexemeHighlightSpan(val utf16Start: Int, val utf16End: Int)

/**
 * Clamps and orders occurrence ranges against the exact text they were extracted
 * from. Ranges that cannot be drawn (empty, negative, past the end) are dropped
 * instead of throwing, because a persisted offset may outlive an edited line.
 */
fun validHighlightRanges(text: String, spans: List<LexemeHighlightSpan>): List<IntRange> {
    if (text.isEmpty()) return emptyList()
    return spans
        .map { it.utf16Start to it.utf16End }
        .filter { (start, end) -> start >= 0 && end > start && start < text.length }
        .map { (start, end) -> start..(end.coerceAtMost(text.length) - 1) }
        .distinct()
        .sortedBy { it.first }
}

/**
 * Builds the current line's [AnnotatedString] with one [SpanStyle] per lexeme
 * occurrence, so a phrase highlight covers the whole multi-word span.
 *
 * Pure: no theme lookup, no database access — the caller passes the style.
 */
fun buildHighlightedLine(
    text: String,
    spans: List<LexemeHighlightSpan>,
    style: SpanStyle,
): AnnotatedString = buildAnnotatedString {
    append(text)
    for (range in validHighlightRanges(text, spans)) {
        addStyle(style, range.first, range.last + 1)
    }
}
