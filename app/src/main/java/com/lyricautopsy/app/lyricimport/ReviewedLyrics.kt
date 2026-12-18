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
    sealed interface BuildOutcome {
        data class Success(val reviewed: ReviewedLyrics) : BuildOutcome
        data class RecoverableError(val message: String) : BuildOutcome
    }

    fun buildOutcome(
        sourceText: String,
        audioFileName: String,
        lyricsFileName: String?,
        primaryLanguage: String? = null,
        isMixedLanguage: Boolean = false,
        splitRule: String = LYRIC_SPLIT_RULE_NONE,
        separator: String? = null,
    ): BuildOutcome {
        val rule = LyricSplitRule.fromStorageKey(splitRule)
            ?: return BuildOutcome.RecoverableError("不支持的拆分规则：$splitRule")
        LyricSplitRules.validationError(rule.storageKey, separator)?.let { reason ->
            return BuildOutcome.RecoverableError(reason)
        }
        return when (val rows = buildRows(sourceText, rule, separator)) {
            is RowBuild.Success -> BuildOutcome.Success(
                finishReviewed(
                    sourceText = sourceText,
                    audioFileName = audioFileName,
                    lyricsFileName = lyricsFileName,
                    primaryLanguage = primaryLanguage,
                    isMixedLanguage = isMixedLanguage,
                    rule = rule,
                    separator = separator,
                    parseResult = rows.parseResult,
                    rows = rows.rows,
                ),
            )
            is RowBuild.RecoverableError -> BuildOutcome.RecoverableError(rows.message)
        }
    }

    fun build(
        sourceText: String,
        audioFileName: String,
        lyricsFileName: String?,
        primaryLanguage: String? = null,
        isMixedLanguage: Boolean = false,
        splitRule: String = LYRIC_SPLIT_RULE_NONE,
        separator: String? = null,
    ): ReviewedLyrics = when (
        val outcome = buildOutcome(
            sourceText = sourceText,
            audioFileName = audioFileName,
            lyricsFileName = lyricsFileName,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = isMixedLanguage,
            splitRule = splitRule,
            separator = separator,
        )
    ) {
        is BuildOutcome.Success -> outcome.reviewed
        is BuildOutcome.RecoverableError -> throw IllegalArgumentException(outcome.message)
    }

    private sealed interface RowBuild {
        data class Success(val parseResult: LrcParseResult, val rows: List<ReviewedLyricRow>) : RowBuild
        data class RecoverableError(val message: String) : RowBuild
    }

    private fun buildRows(
        sourceText: String,
        rule: LyricSplitRule,
        separator: String?,
    ): RowBuild {
        val effectiveSeparator = if (rule == LyricSplitRule.CUSTOM) separator else null
        val retainUntimed = rule == LyricSplitRule.UNTIMED_NEXT
        val parseResult = when (val outcome = LrcParser.parse(sourceText, retainUntimedTextRows = retainUntimed)) {
            is LrcParseOutcome.Success -> outcome.result
            is LrcParseOutcome.Failure ->
                return RowBuild.RecoverableError("无法解析 LRC：${outcome.failure.describe()}")
        }
        val splitRows = parseResult.lines.map { line ->
            LyricRowPairer.SplitRow(
                line = line,
                split = LrcRuleSplitter.split(
                    sourceText = sourceText,
                    line = line,
                    globalOffsetMs = parseResult.globalOffsetMs,
                    rule = rule,
                    separator = effectiveSeparator,
                ),
            )
        }
        val paired = when (val outcome = LyricRowPairer.pair(rule, parseResult.globalOffsetMs, splitRows)) {
            is LyricRowPairer.Outcome.Success -> outcome.rows
            is LyricRowPairer.Outcome.Error -> return RowBuild.RecoverableError(outcome.message)
        }
        val rows = paired.mapIndexed { index, entry ->
            val line = entry.line
            val split = entry.split
            val translationRow = entry.translationLineNumber
                ?: if (split.translationText != null) line.lineNumber else null
            ReviewedLyricRow(
                lineOrder = index + 1,
                startTimeMs = split.startTimeMs,
                explicitEndTimeMs = line.endTimeMs,
                normalizedOriginal = split.normalizedOriginal,
                translationText = split.translationText,
                translationRow = translationRow,
                originalInlineTimingMs = split.originalInlineTimingMs,
                reliableSpans = split.reliableSpans,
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
        return RowBuild.Success(parseResult, rows)
    }

    private fun finishReviewed(
        sourceText: String,
        audioFileName: String,
        lyricsFileName: String?,
        primaryLanguage: String?,
        isMixedLanguage: Boolean,
        rule: LyricSplitRule,
        separator: String?,
        parseResult: LrcParseResult,
        rows: List<ReviewedLyricRow>,
    ): ReviewedLyrics {
        val effectiveSeparator = if (rule == LyricSplitRule.CUSTOM) separator else null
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
