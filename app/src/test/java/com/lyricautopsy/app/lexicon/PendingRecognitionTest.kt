package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.pendingRecognitionLanguages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket 02 JVM contract: pending scheduling and pure imported-head recognition. */
class PendingRecognitionTest {
    private val english = EnglishLanguagePack.INSTANCE
    private val japanese = JapaneseLanguagePack.INSTANCE

    @Test
    fun `pending languages count only supported original line languages`() {
        val lines = listOf(
            line(language = "en", translation = "日本語の訳"),
            line(language = " en ", translation = null),
            line(language = null, translation = "日本語の訳"),
            line(language = "fr", translation = null),
            line(language = "ja", translation = null),
            line(language = "ja", translation = null),
        )

        assertEquals(listOf("en", "ja"), pendingRecognitionLanguages(lines))
        assertEquals(
            listOf("en"),
            pendingRecognitionLanguages(listOf(line(language = "en", translation = "日本語の訳"))),
        )
        assertTrue(pendingRecognitionLanguages(listOf(line(language = null, translation = "日本語"))).isEmpty())
    }

    @Test
    fun `built-in extraction is unchanged when no imported heads exist`() {
        val text = "Every memory seems to linger in the dark."
        val plain = LexemeExtractor.extract(english, text)
        val explicitEmpty = LexemeExtractor.extract(english, text, emptyList())

        assertEquals(plain, explicitEmpty)
        assertEquals(
            listOf("every", "memory", "seem", "linger", "in the dark"),
            plain.lexemes.map { it.normalizedForm },
        )
    }

    @Test
    fun `longer imported japanese head replaces contained shorter built-in hit`() {
        val line = LexemeExtractor.extract(japanese, "心臓の音", listOf("心臓"))

        assertFalse(line.lexemes.any { it.normalizedForm == "心" })
        val heart = line.lexemes.single { it.normalizedForm == "心臓" }
        assertEquals("心臓", heart.displayForm)
        val hit = heart.occurrences.single()
        assertEquals("心臓", hit.surface)
        assertEquals(0, hit.utf16Start)
        assertEquals(2, hit.utf16End)
        assertEquals("心臓", "心臓の音".substring(hit.utf16Start, hit.utf16End))
    }

    @Test
    fun `imported head matching preserves original offsets through width normalization`() {
        val text = "ﾊｰﾄが痛む"
        val line = LexemeExtractor.extract(japanese, text, listOf("ハート"))

        val heart = line.lexemes.single { it.normalizedForm == "ハート" }
        val hit = heart.occurrences.single()
        assertEquals("ﾊｰﾄ", hit.surface)
        assertEquals(0, hit.utf16Start)
        assertEquals(3, hit.utf16End)
        assertEquals("ﾊｰﾄ", text.substring(hit.utf16Start, hit.utf16End))
    }

    @Test
    fun `ambiguous equal-range homograph keeps the existing binding and stop words stay skipped`() {
        // Built-in English lemmatizes saw -> see; imported saw is the same span
        // with a different identity, so the existing binding is retained.
        val saw = LexemeExtractor.extract(english, "saw", listOf("saw"))
        assertTrue(saw.lexemes.any { it.normalizedForm == "see" })
        assertFalse(saw.lexemes.any { it.normalizedForm == "saw" })

        val stop = LexemeExtractor.extract(english, "the rain", listOf("the"))
        assertFalse(stop.lexemes.any { it.normalizedForm == "the" })
        assertTrue(stop.lexemes.any { it.normalizedForm == "rain" })
    }

    private fun line(
        language: String?,
        translation: String?,
    ) = LyricLineEntity(
        trackId = 1L,
        versionUuid = "version-a",
        lineOrder = 1,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = 1,
        rawText = "text",
        startTimeMs = 1_000L,
        endTimeMs = 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = "text",
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        translationText = translation,
    )
}
