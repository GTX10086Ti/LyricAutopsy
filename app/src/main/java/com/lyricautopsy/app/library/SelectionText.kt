package com.lyricautopsy.app.library

import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Ticket 05 · Spec "Selection and creation" 1–4 · Stories 37–39, 42.
 *
 * One recognized occurrence projected into the exact text the learner can
 * select. [headword] is the learning identity (e.g. 残る) and [reading] is the
 * effective written reading (kana for Japanese, IPA for English); both may be
 * blank and are then simply not offered as separate copy actions.
 */
data class RecognizedSelectionSpan(
    val lexemeId: Long,
    val occurrenceId: Long?,
    val surface: String,
    val utf16Start: Int,
    val utf16End: Int,
    val headword: String,
    val reading: String? = null,
)

/** Explicit actions offered for one active text selection. */
enum class SelectionActionKind(val label: String) {
    COPY_SELECTION("复制"),
    COPY_HEADWORD("复制词头"),
    COPY_READING("复制读音"),
    ADD_PENDING("待补充发音"),
    CREATE_LEXEME("新建词条"),
}

/**
 * The active selection over one displayed text surface. [start] and [end] are
 * UTF-16 offsets in [text] as reported by Compose's selection container.
 */
data class SelectionSnapshot(
    val text: String,
    val languageTag: String?,
    val start: Int,
    val end: Int,
    val recognized: List<RecognizedSelectionSpan> = emptyList(),
) {
    val rangeStart: Int get() = minOf(start, end).coerceIn(0, text.length)
    val rangeEnd: Int get() = maxOf(start, end).coerceIn(0, text.length)
    val hasSelection: Boolean get() = rangeEnd > rangeStart

    /** The literal selected substring, including an inflected form such as 残って. */
    val selectedText: String
        get() = if (hasSelection) text.substring(rangeStart, rangeEnd) else ""

    /**
     * The recognized lexeme the selection maps to, if any. An exact range wins;
     * otherwise a selection wholly inside one occurrence maps to it. Ambiguous
     * matches (two different lexemes) never pick a winner.
     */
    val matched: RecognizedSelectionSpan?
        get() = matchRecognizedSelection(recognized, text, rangeStart, rangeEnd)
}

/**
 * Resolves the recognized lexeme for [start]..[end) inside [text]. Only spans
 * that still agree with the displayed surface are trusted.
 */
fun matchRecognizedSelection(
    spans: List<RecognizedSelectionSpan>,
    text: String,
    start: Int,
    end: Int,
): RecognizedSelectionSpan? {
    if (end <= start || start < 0 || end > text.length) return null
    val valid = spans.filter { span ->
        span.utf16Start in 0 until span.utf16End &&
            span.utf16End <= text.length &&
            (span.surface.isBlank() ||
                text.substring(span.utf16Start, span.utf16End) == span.surface)
    }
    if (valid.isEmpty()) return null
    val exact = valid.filter { it.utf16Start == start && it.utf16End == end }
    val candidates = exact.ifEmpty {
        valid.filter { it.utf16Start <= start && it.utf16End >= end }
    }
    val distinctLexemes = candidates.map { it.lexemeId }.distinct()
    return if (distinctLexemes.size == 1) candidates.first() else null
}

/**
 * Actions for the current selection. A plain selection only offers copying the
 * exact text (and 新建词条 when creation is available); recognized headword and
 * reading copy actions appear only when the selection maps to one lexeme.
 */
fun selectionActions(
    snapshot: SelectionSnapshot?,
    allowCreate: Boolean,
    allowPending: Boolean = false,
): List<SelectionActionKind> {
    if (snapshot == null || !snapshot.hasSelection) return emptyList()
    val match = snapshot.matched
    return buildList {
        add(SelectionActionKind.COPY_SELECTION)
        if (match != null) {
            if (match.headword.isNotBlank()) add(SelectionActionKind.COPY_HEADWORD)
            if (!match.reading.isNullOrBlank()) add(SelectionActionKind.COPY_READING)
        }
        if (allowPending) add(SelectionActionKind.ADD_PENDING)
        if (allowCreate) add(SelectionActionKind.CREATE_LEXEME)
    }
}

/** The exact value one explicit copy action writes; never a combined label. */
fun selectionCopyValue(
    snapshot: SelectionSnapshot?,
    action: SelectionActionKind,
): String? {
    if (snapshot == null || !snapshot.hasSelection) return null
    return when (action) {
        SelectionActionKind.COPY_SELECTION ->
            snapshot.selectedText.takeIf { it.isNotEmpty() }
        SelectionActionKind.COPY_HEADWORD ->
            snapshot.matched?.headword?.trim()?.takeIf { it.isNotEmpty() }
        SelectionActionKind.COPY_READING ->
            snapshot.matched?.reading?.trim()?.takeIf { it.isNotEmpty() }
        SelectionActionKind.ADD_PENDING -> null
        SelectionActionKind.CREATE_LEXEME -> null
    }
}

/**
 * Draft prefill for 新建词条 from a selection: the literal selection becomes the
 * headword, language comes from the surface (or [fallbackLanguage]), and every
 * optional field stays blank so the learner can edit before saving.
 */
fun selectionPrefill(
    snapshot: SelectionSnapshot?,
    fallbackLanguage: String? = null,
): NewLexemePrefill? {
    if (snapshot == null || !snapshot.hasSelection) return null
    val literal = snapshot.selectedText
    if (literal.isBlank()) return null
    val language = SupportedLanguage.fromTag(snapshot.languageTag)?.tag
        ?: SupportedLanguage.fromTag(fallbackLanguage)?.tag
        ?: ""
    return NewLexemePrefill(language = language, headword = literal)
}

/** UTF-16 bounds of one long-press selection, end exclusive. */
data class SelectionBounds(val start: Int, val end: Int)

/**
 * The word or phrase a long press at [offset] selects. A recognized occurrence
 * under the press wins so 残って selects its exact occurrence span; otherwise a
 * contiguous run of the same script class (CJK run, Latin word, single
 * punctuation/whitespace code point) is selected. Returns null for empty text.
 */
fun selectionWordBounds(
    text: String,
    offset: Int,
    recognized: List<RecognizedSelectionSpan> = emptyList(),
): SelectionBounds? {
    val length = text.length
    if (length == 0) return null
    val safe = offset.coerceIn(0, length - 1)
    val span = recognized.firstOrNull { candidate ->
        safe >= candidate.utf16Start && safe < candidate.utf16End &&
            candidate.utf16End <= length &&
            (candidate.surface.isBlank() ||
                text.substring(candidate.utf16Start, candidate.utf16End) == candidate.surface)
    }
    if (span != null) return SelectionBounds(span.utf16Start, span.utf16End)

    val codePointStart = if (safe > 0 && text[safe].isLowSurrogate() && text[safe - 1].isHighSurrogate()) {
        safe - 1
    } else {
        safe
    }
    val codePointEnd = text.offsetByCodePoints(codePointStart, 1)
    val charClass = selectionCharClass(text[codePointStart])
    if (charClass == CLASS_SPACE || charClass == CLASS_OTHER) {
        return SelectionBounds(codePointStart, codePointEnd)
    }
    var start = codePointStart
    while (start > 0) {
        val previous = text.offsetByCodePoints(start, -1)
        if (selectionCharClass(text[previous]) != charClass) break
        start = previous
    }
    var end = codePointEnd
    while (end < length) {
        if (selectionCharClass(text[end]) != charClass) break
        end = text.offsetByCodePoints(end, 1)
    }
    return SelectionBounds(start, end)
}

private const val CLASS_SPACE = 0
private const val CLASS_CJK = 1
private const val CLASS_WORD = 2
private const val CLASS_OTHER = 3

private fun selectionCharClass(char: Char): Int = when {
    char.isWhitespace() -> CLASS_SPACE
    char in '\u3040'..'\u30ff' ||
        char in '\u3400'..'\u4dbf' ||
        char in '\u4e00'..'\u9fff' ||
        char in '\uf900'..'\ufaff' -> CLASS_CJK
    char.isLetterOrDigit() || char == '\'' || char == '’' -> CLASS_WORD
    else -> CLASS_OTHER
}

/** Builds recognized spans from the reader's version-filtered line lexemes. */
fun recognizedSpansOf(
    lexemes: List<com.lyricautopsy.app.data.LineLexeme>,
): List<RecognizedSelectionSpan> = lexemes.map { lexeme ->
    RecognizedSelectionSpan(
        lexemeId = lexeme.lexemeId,
        occurrenceId = lexeme.occurrenceId,
        surface = lexeme.surface,
        utf16Start = lexeme.utf16Start,
        utf16End = lexeme.utf16End,
        headword = lexeme.normalizedForm.takeIf { it.isNotBlank() }
            ?: lexeme.displayForm,
        reading = effectiveReading(lexeme.language, lexeme.reading, lexeme.ipa),
    )
}

/** Japanese uses kana, English uses IPA; the other column is ignored. */
fun effectiveReading(languageTag: String?, reading: String?, ipa: String?): String? {
    val raw = if (SupportedLanguage.fromTag(languageTag) == SupportedLanguage.JAPANESE) {
        reading
    } else {
        ipa
    }
    return raw?.trim()?.takeIf { it.isNotEmpty() }
}
