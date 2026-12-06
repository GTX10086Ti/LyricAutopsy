package com.lyricautopsy.app.language

import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Detection result for a single lyric line.
 *
 * [lineLanguage] is the detected dominant language, or null when the line has no
 * decision-bearing character (empty line, punctuation or digits only). It is a
 * suggestion only: the user confirms the track's primary language separately,
 * and the confirmed value must never be copied back into per-line language.
 *
 * Occurrence language (T06/T07) is a third, independent layer stored on the
 * occurrence itself; it is intentionally neither derived from this line value
 * nor from the track's primary language. See [LanguageLayers] for the contract.
 */
data class LanguageDetection(
    val lineLanguage: SupportedLanguage?,
    val confidence: Double,
    val isMixed: Boolean,
    val scriptBreakdown: ScriptBreakdown,
) {
    /** True when the user must make an explicit choice before saving. */
    val needsManualConfirmation: Boolean
        get() = lineLanguage == null || confidence < LanguageDetector.CONFIRMATION_CONFIDENCE_THRESHOLD

    companion object {
        val None = LanguageDetection(
            lineLanguage = null,
            confidence = 0.0,
            isMixed = false,
            scriptBreakdown = ScriptBreakdown(),
        )
    }
}

/**
 * Whole-song detection aggregated from every lyric line.
 *
 * [primaryLanguage] is the detected song-level language. It is deliberately kept
 * separate from each line's [LanguageDetection.lineLanguage]: a mixed-language
 * song can have a Japanese primary language while individual lines are English.
 */
data class TrackLanguageDetection(
    val primaryLanguage: SupportedLanguage?,
    val confidence: Double,
    val isMixed: Boolean,
    val scriptBreakdown: ScriptBreakdown,
    val lines: List<LanguageDetection>,
) {
    val lineLanguages: List<String?> get() = lines.map { it.lineLanguage?.tag }

    val needsManualConfirmation: Boolean
        get() = primaryLanguage == null || confidence < LanguageDetector.CONFIRMATION_CONFIDENCE_THRESHOLD

    companion object {
        val Empty = TrackLanguageDetection(
            primaryLanguage = null,
            confidence = 0.0,
            isMixed = false,
            scriptBreakdown = ScriptBreakdown(),
            lines = emptyList(),
        )
    }
}
