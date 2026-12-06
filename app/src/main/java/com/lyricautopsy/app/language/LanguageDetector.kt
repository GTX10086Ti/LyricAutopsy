package com.lyricautopsy.app.language

import com.lyricautopsy.app.model.SupportedLanguage
import kotlin.math.max
import kotlin.math.min

/**
 * Offline, heuristic language detector. No network, no model, no LLM.
 *
 * Rules:
 * - Kana is decisive for Japanese; Han without kana or Latin is also Japanese.
 * - Latin only is English.
 * - Both English and Japanese evidence present, with the minority script at or
 *   above [MIXED_THRESHOLD], marks the line/song as mixed.
 * - A line with no decision-bearing character (empty, punctuation, digits) is
 *   null with confidence 0 so the UI must ask the user.
 *
 * Confidence is the dominant decisive script's share of all decisive characters.
 */
object LanguageDetector {
    /** Share of decisive characters after which the minority script counts as mixed. */
    const val MIXED_THRESHOLD: Double = 0.2

    /** Below this confidence the detected language is not preselected for the user. */
    const val CONFIRMATION_CONFIDENCE_THRESHOLD: Double = 0.6

    fun detectLine(text: String): LanguageDetection = decide(ScriptBreakdown.count(text))

    /**
     * Detects every line and aggregates a primary language.
     *
     * A song is mixed when any line is internally mixed or when lines of both
     * languages occur (for example a Japanese song with an English chorus).
     */
    fun detect(lines: List<String>): TrackLanguageDetection {
        val lineDetections = lines.map { detectLine(it) }
        val aggregate = lineDetections.fold(ScriptBreakdown()) { total, line ->
            total + line.scriptBreakdown
        }
        val songDecision = decide(aggregate)
        val hasBothLanguages =
            lineDetections.any { it.lineLanguage == SupportedLanguage.ENGLISH } &&
                lineDetections.any { it.lineLanguage == SupportedLanguage.JAPANESE }
        return TrackLanguageDetection(
            primaryLanguage = songDecision.lineLanguage,
            confidence = songDecision.confidence,
            isMixed = hasBothLanguages || songDecision.isMixed,
            scriptBreakdown = aggregate,
            lines = lineDetections,
        )
    }

    private fun decide(breakdown: ScriptBreakdown): LanguageDetection {
        val englishScore = breakdown.latin.toDouble()
        val japaneseScore = (breakdown.kana + breakdown.han).toDouble()
        val decisive = englishScore + japaneseScore
        if (decisive <= 0.0) {
            return LanguageDetection(
                lineLanguage = null,
                confidence = 0.0,
                isMixed = false,
                scriptBreakdown = breakdown,
            )
        }
        val language = if (japaneseScore >= englishScore) {
            SupportedLanguage.JAPANESE
        } else {
            SupportedLanguage.ENGLISH
        }
        val confidence = max(englishScore, japaneseScore) / decisive
        val minorityShare = min(englishScore, japaneseScore) / decisive
        val isMixed = englishScore > 0.0 && japaneseScore > 0.0 &&
            minorityShare >= MIXED_THRESHOLD
        return LanguageDetection(
            lineLanguage = language,
            confidence = confidence,
            isMixed = isMixed,
            scriptBreakdown = breakdown,
        )
    }
}
