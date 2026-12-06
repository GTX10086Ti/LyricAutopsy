package com.lyricautopsy.app.language

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Guards the AC3 contract: track primary, line language and occurrence language
 * are three independent layers that must never be derived from each other.
 */
class LanguageLayersTest {
    @Test
    fun `all three layers can hold different values at the same time`() {
        val layers = LanguageLayers(
            trackPrimary = SupportedLanguage.JAPANESE,
            lineLanguage = SupportedLanguage.ENGLISH,
            occurrenceLanguage = SupportedLanguage.ENGLISH,
        )

        assertEquals(SupportedLanguage.JAPANESE, layers.trackPrimary)
        assertEquals(SupportedLanguage.ENGLISH, layers.lineLanguage)
        assertEquals(SupportedLanguage.ENGLISH, layers.occurrenceLanguage)
        // The occurrence keeps its own value; it is not rewritten to the track.
        assertNotEquals(SupportedLanguage.JAPANESE, layers.occurrenceLanguage)
    }

    @Test
    fun `null occurrence language never falls back to line or track`() {
        val layers = LanguageLayers(
            trackPrimary = SupportedLanguage.ENGLISH,
            lineLanguage = SupportedLanguage.JAPANESE,
            occurrenceLanguage = null,
        )

        assertNull(layers.occurrenceLanguage)
        assertEquals(SupportedLanguage.JAPANESE, layers.lineLanguage)
        assertEquals(SupportedLanguage.ENGLISH, layers.trackPrimary)
    }

    @Test
    fun `null line language never falls back to the track primary`() {
        val layers = LanguageLayers(
            trackPrimary = SupportedLanguage.JAPANESE,
            lineLanguage = null,
            occurrenceLanguage = null,
        )

        assertNull(layers.lineLanguage)
        assertNull(layers.occurrenceLanguage)
        assertEquals(SupportedLanguage.JAPANESE, layers.trackPrimary)
    }

    @Test
    fun `mixed song keeps per-line languages independent from the track primary`() {
        val detection = LanguageDetector.detect(
            listOf("夜の街を歩いてゆく", "また明日ね", "Hello world"),
        )
        val trackPrimary = detection.primaryLanguage
        val layersPerLine = detection.lines.map { line ->
            LanguageLayers(
                trackPrimary = trackPrimary,
                lineLanguage = line.lineLanguage,
                occurrenceLanguage = null,
            )
        }

        assertEquals(SupportedLanguage.JAPANESE, trackPrimary)
        assertEquals(
            listOf(
                SupportedLanguage.JAPANESE,
                SupportedLanguage.JAPANESE,
                SupportedLanguage.ENGLISH,
            ),
            layersPerLine.map { it.lineLanguage },
        )
        // The English line keeps its own value instead of the Japanese track primary.
        assertEquals(SupportedLanguage.ENGLISH, layersPerLine[2].lineLanguage)
        assertEquals(SupportedLanguage.JAPANESE, layersPerLine[2].trackPrimary)
    }
}
