package com.lyricautopsy.app.language

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageDetectorTest {
    @Test
    fun `english line is detected with full confidence`() {
        val detection = LanguageDetector.detectLine("Hello world")

        assertEquals(SupportedLanguage.ENGLISH, detection.lineLanguage)
        assertEquals(1.0, detection.confidence, 0.0001)
        assertFalse(detection.isMixed)
        assertEquals(10, detection.scriptBreakdown.latin)
        assertEquals(0, detection.scriptBreakdown.kana)
        assertEquals(0, detection.scriptBreakdown.han)
        assertFalse(detection.needsManualConfirmation)
    }

    @Test
    fun `japanese kana line is detected as japanese`() {
        val detection = LanguageDetector.detectLine("こんにちは世界")

        assertEquals(SupportedLanguage.JAPANESE, detection.lineLanguage)
        assertEquals(1.0, detection.confidence, 0.0001)
        assertEquals(5, detection.scriptBreakdown.kana)
        assertEquals(2, detection.scriptBreakdown.han)
        assertFalse(detection.isMixed)
    }

    @Test
    fun `han only line is treated as japanese`() {
        val detection = LanguageDetector.detectLine("东京塔")

        assertEquals(SupportedLanguage.JAPANESE, detection.lineLanguage)
        assertEquals(1.0, detection.confidence, 0.0001)
        assertEquals(3, detection.scriptBreakdown.han)
        assertEquals(0, detection.scriptBreakdown.latin)
    }

    @Test
    fun `mixed line reports the dominant script and is marked mixed`() {
        val detection = LanguageDetector.detectLine("Hello 世界")

        assertEquals(SupportedLanguage.ENGLISH, detection.lineLanguage)
        assertEquals(5.0 / 7.0, detection.confidence, 0.0001)
        assertTrue(detection.isMixed)
        assertEquals(5, detection.scriptBreakdown.latin)
        assertEquals(2, detection.scriptBreakdown.han)
    }

    @Test
    fun `balanced mixed line needs manual confirmation`() {
        val detection = LanguageDetector.detectLine("こんにちはHello")

        assertEquals(SupportedLanguage.JAPANESE, detection.lineLanguage)
        assertEquals(0.5, detection.confidence, 0.0001)
        assertTrue(detection.isMixed)
        assertTrue(detection.needsManualConfirmation)
    }

    @Test
    fun `empty and punctuation only lines have no language`() {
        listOf("", "   ", "123 !!! ???").forEach { text ->
            val detection = LanguageDetector.detectLine(text)
            assertNull(text, detection.lineLanguage)
            assertEquals(0.0, detection.confidence, 0.0001)
            assertFalse(detection.isMixed)
            assertTrue(detection.needsManualConfirmation)
        }
    }

    @Test
    fun `tiny minority script does not mark a line as mixed`() {
        val detection = LanguageDetector.detectLine("abcdefghijklmnopqrs世")

        assertEquals(SupportedLanguage.ENGLISH, detection.lineLanguage)
        assertEquals(0.95, detection.confidence, 0.0001)
        assertFalse(detection.isMixed)
    }

    @Test
    fun `track aggregates lines and keeps per line languages distinct from primary`() {
        val detection = LanguageDetector.detect(listOf("Hello world", "こんにちは"))

        assertEquals(SupportedLanguage.ENGLISH, detection.primaryLanguage)
        assertTrue(detection.isMixed)
        assertEquals(
            listOf(SupportedLanguage.ENGLISH, SupportedLanguage.JAPANESE),
            detection.lines.map { it.lineLanguage },
        )
        assertEquals(listOf("en", "ja"), detection.lineLanguages)
        assertEquals(10, detection.scriptBreakdown.latin)
        assertEquals(5, detection.scriptBreakdown.kana)
    }

    @Test
    fun `song with one foreign line is mixed even when the primary share is large`() {
        val detection = LanguageDetector.detect(
            listOf(
                "Hello world",
                "Hello world",
                "Hello world",
                "Hello world",
                "こんにちは",
            ),
        )

        assertEquals(SupportedLanguage.ENGLISH, detection.primaryLanguage)
        assertTrue(detection.isMixed)
    }

    @Test
    fun `song with only english lines is not mixed`() {
        val detection = LanguageDetector.detect(listOf("Hello", "Good morning"))

        assertEquals(SupportedLanguage.ENGLISH, detection.primaryLanguage)
        assertFalse(detection.isMixed)
        assertEquals(1.0, detection.confidence, 0.0001)
    }
}
