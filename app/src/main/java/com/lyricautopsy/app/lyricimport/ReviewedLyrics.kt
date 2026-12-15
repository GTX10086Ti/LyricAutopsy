package com.lyricautopsy.app.lyricimport

import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_CUSTOM
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.language.LanguageDetector

/**
 * One playback-order original row of an immutable reviewed import.
 *
 * It is built from the preserved source and the selected file-wide rule before
 * any persistence, then handed to the repository unchanged. Raw source fields
 * keep the untouched row, one-based source row number, offsets and markers.
 * [translationText] is display-only; it never enters study material.
 */
data class ReviewedLyricRow(
    val lineOrder: Int,
    val startTimeMs: Long,
    val explicitEndTimeMs: Long?,
    val normalizedOriginal: String,
    val translationText: String? = null,
    val translationRow: Int? = null,
    val originalInlineTimingMs: List<Long> = emptyList(),
    val reliableSpans: List<LrcReliableSpan> = emptyList(),
    val rawLineNumber: Int,
    val rawSourceRow: String,
    val sourceRowStartOffset: Int,
    val sourceRowEndOffset: Int,
    val sourceBodyStartOffset: Int,
    val sourceBodyEndOffset: Int,
    val sourceMarkers: List<LrcSourceMarker> = emptyList(),
    val inlineTextRanges: List<LrcInlineTextRange>? = null,
) {
    fun toDigestRow(): LyricsDigestRow = LyricsDigestRow(
        startTimeMs = startTimeMs,
        explicitEndTimeMs = explicitEndTimeMs,
        normalizedOriginal = normalizedOriginal,
        translationText = translationText,
        originalInlineTimingMs = originalInlineTimingMs,
        reliableSpans = reliableSpans,
    )
}

/**
 * Immutable reviewed result for one file-wide split rule.
 *
 * It carries the exact decoded source, ordered original rows with optional
 * inline translations, per-line languages detected from originals only, both
 * filenames, the selected rule and its literal separator (CUSTOM only), the
 * confirmed primary language/mixed flag and the `lyrics-v1` content digest.
 * The same instance is reused through saving and retry; changing language
 * returns a copy that keeps rows, line languages, source and digest untouched.
 */
data class ReviewedLyrics(
    val sourceText: String,
    val audioFileName: String,
    val lyricsFileName: String?,
    val splitRule: String,
    val separator: String? = null,
    val rows: List<ReviewedLyricRow>,
    val lineLanguages: List<String?>,
    val primaryLanguage: String?,
    val isMixedLanguage: Boolean,
    val contentFingerprint: String,
    val parseResult: LrcParseResult,
) {
    fun withLanguageConfirmation(primaryLanguage: String?, isMixedLanguage: Boolean): ReviewedLyrics =
        if (this.primaryLanguage == primaryLanguage && this.isMixedLanguage == isMixedLanguage) {
            this
        } else {
            copy(primaryLanguage = primaryLanguage, isMixedLanguage = isMixedLanguage)
        }
}

/**
 * Builds the reviewed result from the preserved source for one file-wide rule.
 *
 * Splitting happens on the untouched source view before whitespace cleanup, so
 * unmatched timed originals stay whole and translation-only markers never enter
 * original timing. Rows, line languages and the digest come from originals (and
 * display translation text for the digest) only.
 */
object ReviewedLyricsBuilder {
    fun build(
        sourceText: String,
        audioFileName: String,
        lyricsFileName: String?,
        primaryLanguage: String? = null,
        isMixedLanguage: Boolean = false,
        splitRule: String = LYRIC_SPLIT_RULE_NONE,
        separator: String? = null,
    ): ReviewedLyrics {
        val rule = LyricSplitRule.fromStorageKey(splitRule)
            ?: throw IllegalArgumentException("不支持的拆分规则：$splitRule")
        LyricSplitRules.validationError(rule.storageKey, separator)?.let { reason ->
            throw IllegalArgumentException(reason)
        }
        val effectiveSeparator = if (rule == LyricSplitRule.CUSTOM) separator else null
        val parseResult = when (val outcome = LrcParser.parse(sourceText)) {
            is LrcParseOutcome.Success -> outcome.result
            is LrcParseOutcome.Failure ->
                throw IllegalArgumentException("无法解析 LRC：${outcome.failure.describe()}")
        }
        val rows = parseResult.lines.mapIndexed { index, line ->
            val split = LrcRuleSplitter.split(
                sourceText = sourceText,
                line = line,
                globalOffsetMs = parseResult.globalOffsetMs,
                rule = rule,
                separator = effectiveSeparator,
            )
            ReviewedLyricRow(
                lineOrder = index + 1,
                startTimeMs = split.startTimeMs,
                explicitEndTimeMs = line.endTimeMs,
                normalizedOriginal = split.normalizedOriginal,
                translationText = split.translationText,
                translationRow = if (split.translationText != null) line.lineNumber else null,
                originalInlineTimingMs = split.originalInlineTimingMs,
                reliableSpans = emptyList(),
                rawLineNumber = line.lineNumber,
                rawSourceRow = line.rawSourceLine,
                sourceRowStartOffset = line.sourceRowStartOffset,
                sourceRowEndOffset = line.sourceRowEndOffset,
                sourceBodyStartOffset = line.sourceBodyStartOffset,
                sourceBodyEndOffset = line.sourceBodyEndOffset,
                sourceMarkers = line.sourceMarkers,
                inlineTextRanges = split.inlineTextRanges,
            )
        }
        // Language detection uses originals only, never translations or metadata.
        val detection = LanguageDetector.detect(rows.map { it.normalizedOriginal })
        val fingerprint = LyricsContentFingerprint.calculate(
            sourceText = sourceText,
            rows = rows.map { it.toDigestRow() },
        )
        return ReviewedLyrics(
            sourceText = sourceText,
            audioFileName = audioFileName,
            lyricsFileName = lyricsFileName,
            splitRule = rule.storageKey,
            separator = effectiveSeparator,
            rows = rows,
            lineLanguages = detection.lineLanguages,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = isMixedLanguage,
            contentFingerprint = fingerprint,
            parseResult = parseResult,
        )
    }
}
