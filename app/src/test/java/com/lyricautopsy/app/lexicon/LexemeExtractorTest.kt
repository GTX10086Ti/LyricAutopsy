package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure extraction: stop words out, repeated hits grouped, dictionary fields copied. */
class LexemeExtractorTest {
    private val pack = EnglishLanguagePack.INSTANCE

    @Test
    fun `stop words never become lexemes`() {
        val line = LexemeExtractor.extract(pack, "Let the last note linger after you are gone.")

        assertEquals(
            listOf("let", "last", "note", "linger", "after", "go"),
            line.lexemes.map { it.normalizedForm },
        )
        assertFalse(line.lexemes.any { it.normalizedForm in pack.stopWords })
        // The surface stays exactly as written; the head form is the identity.
        assertEquals("gone", line.lexemes.last().displayForm)
        assertEquals(SupportedLanguage.ENGLISH, line.language)
    }

    @Test
    fun `dictionary fields come from the pack`() {
        val line = LexemeExtractor.extract(pack, "Let the last note linger after you are gone.")
        val linger = line.lexemes.single { it.normalizedForm == "linger" }

        assertEquals("/ˈlɪŋɡər/", linger.ipa)
        assertEquals("verb", linger.partOfSpeech)
        assertNotNull(linger.meaning)
        // Out-of-vocabulary words carry no invented gloss or pronunciation.
        val let = line.lexemes.single { it.normalizedForm == "let" }
        assertNull(let.ipa)
        assertNull(let.meaning)
    }

    @Test
    fun `repeated hits in one line stay one lexeme with several occurrences`() {
        val line = LexemeExtractor.extract(pack, "Linger, linger")

        val lexeme = line.lexemes.single()
        assertEquals("linger", lexeme.normalizedForm)
        assertEquals(
            listOf(0 to 6, 8 to 14),
            lexeme.occurrences.map { it.utf16Start to it.utf16End },
        )
        assertEquals(listOf("Linger", "linger"), lexeme.occurrences.map { it.surface })
    }

    @Test
    fun `phrase becomes one lexeme with a spanning occurrence`() {
        val text = "Every memory seems to linger in the dark."
        val line = LexemeExtractor.extract(pack, text)

        assertEquals(
            listOf("every", "memory", "seem", "linger", "in the dark"),
            line.lexemes.map { it.normalizedForm },
        )
        val phrase = line.lexemes.single { it.normalizedForm == "in the dark" }
        val occurrence = phrase.occurrences.single()
        assertEquals("in the dark", occurrence.surface)
        assertEquals(29, occurrence.utf16Start)
        assertEquals(40, occurrence.utf16End)
        assertEquals("in the dark", text.substring(occurrence.utf16Start, occurrence.utf16End))
        assertNotNull(phrase.ipa)
        assertNotNull(phrase.meaning)
        // The inner words of the phrase are not extracted again.
        assertFalse(line.lexemes.any { it.normalizedForm == "dark" })
    }

    @Test
    fun `blank text produces nothing`() {
        assertTrue(LexemeExtractor.extract(pack, "   ").lexemes.isEmpty())
    }
}
