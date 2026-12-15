package com.lyricautopsy.app.lyricimport

import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.language.LanguageDetector

/**
 * One playback-order original row of an immutable reviewed import.
 *
 * It is built from the preserved source and the selected file-wide rule before
 * any persistence, then handed to the repository unchanged. Raw source fields
 * keep the untouched row, one-based source row number, offsets and markers.
 */
data class ReviewedLyricRow(
    val lineOrder: Int,
    val startTimeMs: Long,
    val explicitEndTimeMs: Long?,
    val normalizedOriginal: String,
    val translationText: String? = null,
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
 * Immutable reviewed result for one unsplit (NONE) import.
 *
 * It carries the exact decoded source, ordered original rows, per-line
 * languages detected from originals only, both filenames, the confirmed primary
 * language/mixed flag and the `lyrics-v1` content digest. The same instance is
 * reused through saving and retry; changing language returns a copy that keeps
 * rows, line languages, source and digest untouched.
 */
data class ReviewedLyrics(
    val sourceText: String,
    val audioFileName: String,
    val lyricsFileName: String?,
    val splitRule: String,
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
 * Builds the reviewed result for the NONE rule from the preserved source.
 *
 * NONE keeps each timed original intact: one row per expanded timestamp,
 * metadata and blank rows skipped, multi-timestamp lines expanded as the
 * parser already does. Translations and reliable spans stay empty until their
 * own tickets land.
 */
object ReviewedLyricsBuilder {
    fun build(
        sourceText: String,
        audioFileName: String,
        lyricsFileName: String?,
        primaryLanguage: String? = null,
        isMixedLanguage: Boolean = false,
    ): ReviewedLyrics {
        val parseResult = when (val outcome = LrcParser.parse(sourceText)) {
            is LrcParseOutcome.Success -> outcome.result
            is LrcParseOutcome.Failure ->
                throw IllegalArgumentException("无法解析 LRC：${outcome.failure.describe()}")
        }
        // Language detection uses originals only, never metadata or filenames.
        val detection = LanguageDetector.detect(parseResult.lines.map { it.text })
        val rows = parseResult.lines.mapIndexed { index, line ->
            ReviewedLyricRow(
                lineOrder = index + 1,
                startTimeMs = line.startTimeMs,
                explicitEndTimeMs = line.endTimeMs,
                normalizedOriginal = line.text,
                translationText = null,
                originalInlineTimingMs = line.inlineTimingMs,
                reliableSpans = emptyList(),
                rawLineNumber = line.lineNumber,
                rawSourceRow = line.rawSourceLine,
                sourceRowStartOffset = line.sourceRowStartOffset,
                sourceRowEndOffset = line.sourceRowEndOffset,
                sourceBodyStartOffset = line.sourceBodyStartOffset,
                sourceBodyEndOffset = line.sourceBodyEndOffset,
                sourceMarkers = line.sourceMarkers,
                inlineTextRanges = line.inlineTextRanges,
            )
        }
        val fingerprint = LyricsContentFingerprint.calculate(
            sourceText = sourceText,
            rows = rows.map { it.toDigestRow() },
        )
        return ReviewedLyrics(
            sourceText = sourceText,
            audioFileName = audioFileName,
            lyricsFileName = lyricsFileName,
            splitRule = LYRIC_SPLIT_RULE_NONE,
            rows = rows,
            lineLanguages = detection.lineLanguages,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = isMixedLanguage,
            contentFingerprint = fingerprint,
            parseResult = parseResult,
        )
    }
}
