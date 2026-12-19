package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 18 pure contract: confirmed imported heads extend recognition in both
 * languages with exact UTF-16 ranges through pack normalization, repeated
 * occurrences, phrases, half-width kana and longer Japanese matches, while
 * ambiguous overlaps and stop words stay skipped.
 */
class ImportedHeadExtractionTest {
    private val english = EnglishLanguagePack.INSTANCE
    private val japanese = JapaneseLanguagePack.INSTANCE

    @Test
    fun `english imported phrase replaces inner tokens and preserves repeated offsets`() {
        val text = "Quiet rain, quiet rain."
        val line = LexemeExtractor.extract(english, text, listOf("quiet rain"))

        assertEquals(listOf("quiet rain"), line.lexemes.map { it.normalizedForm })
        val phrase = line.lexemes.single()
        assertEquals(
            listOf(0 to 10, 12 to 22),
            phrase.occurrences.map { it.utf16Start to it.utf16End },
        )
        assertEquals(listOf("Quiet rain", "quiet rain"), phrase.occurrences.map { it.surface })
        for (occurrence in phrase.occurrences) {
            assertEquals(
                occurrence.surface,
                text.substring(occurrence.utf16Start, occurrence.utf16End),
            )
        }
    }

    @Test
    fun `english imported head outside ascii tokenizer is recognized without losing neighbours`() {
        val text = "A café dream"
        val plain = LexemeExtractor.extract(english, text)
        assertEquals(listOf("caf", "dream"), plain.lexemes.map { it.normalizedForm })

        val line = LexemeExtractor.extract(english, text, listOf("café"))

        assertEquals(listOf("café", "dream"), line.lexemes.map { it.normalizedForm })
        val cafe = line.lexemes.first()
        val hit = cafe.occurrences.single()
        assertEquals("café", hit.surface)
        assertEquals(2, hit.utf16Start)
        assertEquals(6, hit.utf16End)
        assertEquals("café", text.substring(hit.utf16Start, hit.utf16End))
    }

    @Test
    fun `longer imported japanese head replaces only the built-in hits it fully covers`() {
        val text = "心と心臓"
        val line = LexemeExtractor.extract(japanese, text, listOf("心臓"))

        assertEquals(listOf("心", "心臓"), line.lexemes.map { it.normalizedForm })
        val kokoro = line.lexemes.first()
        assertEquals(listOf(0 to 1), kokoro.occurrences.map { it.utf16Start to it.utf16End })
        val organ = line.lexemes.last()
        val hit = organ.occurrences.single()
        assertEquals("心臓", hit.surface)
        assertEquals(2, hit.utf16Start)
        assertEquals(4, hit.utf16End)
        assertEquals("心臓", text.substring(hit.utf16Start, hit.utf16End))
    }

    @Test
    fun `repeated imported japanese head keeps both occurrences on one lexeme`() {
        val text = "心臓と心臓"
        val line = LexemeExtractor.extract(japanese, text, listOf("心臓"))

        val organ = line.lexemes.single { it.normalizedForm == "心臓" }
        assertEquals(
            listOf(0 to 2, 3 to 5),
            organ.occurrences.map { it.utf16Start to it.utf16End },
        )
        assertEquals(listOf("心臓", "心臓"), organ.occurrences.map { it.surface })
        assertFalse(line.lexemes.any { it.normalizedForm == "心" })
    }

    @Test
    fun `half-width kana with dakuten maps back to exact utf16 range`() {
        val text = "ｶﾞｷと心臓"
        val line = LexemeExtractor.extract(japanese, text, listOf("ガキ", "心臓"))

        assertEquals(listOf("ガキ", "心臓"), line.lexemes.map { it.normalizedForm })
        val gaki = line.lexemes.first().occurrences.single()
        assertEquals("ｶﾞｷ", gaki.surface)
        assertEquals(0, gaki.utf16Start)
        assertEquals(3, gaki.utf16End)
        assertEquals("ｶﾞｷ", text.substring(gaki.utf16Start, gaki.utf16End))
        val organ = line.lexemes.last().occurrences.single()
        assertEquals("心臓", organ.surface)
        assertEquals(4, organ.utf16Start)
        assertEquals(6, organ.utf16End)
    }

    @Test
    fun `longer imported japanese phrase replaces a contained built-in phrase`() {
        val text = "心の中の声"
        val line = LexemeExtractor.extract(japanese, text, listOf("心の中の"))

        assertEquals(listOf("心の中の", "声"), line.lexemes.map { it.normalizedForm })
        val phrase = line.lexemes.first().occurrences.single()
        assertEquals("心の中の", phrase.surface)
        assertEquals(0, phrase.utf16Start)
        assertEquals(4, phrase.utf16End)
        assertEquals("心の中の", text.substring(phrase.utf16Start, phrase.utf16End))
    }

    @Test
    fun `ambiguous imported heads folding to the same range are skipped`() {
        val text = "ﾊｰﾄが痛む"
        val line = LexemeExtractor.extract(japanese, text, listOf("ハート", "はーと"))

        assertTrue(
            line.lexemes.none {
                it.normalizedForm == "ハート" || it.normalizedForm == "はーと"
            },
        )
        assertTrue(
            line.lexemes.none { lexeme ->
                lexeme.occurrences.any { it.utf16Start == 0 && it.utf16End == 3 }
            },
        )
    }

    @Test
    fun `imported head partially overlapping a built-in phrase is skipped`() {
        val text = "in the dark"
        val line = LexemeExtractor.extract(english, text, listOf("dark", "in the"))

        assertEquals(listOf("in the dark"), line.lexemes.map { it.normalizedForm })
        val hit = line.lexemes.single().occurrences.single()
        assertEquals(0, hit.utf16Start)
        assertEquals(text.length, hit.utf16End)
    }

    @Test
    fun `imported stop words and non-matching heads leave built-in extraction unchanged`() {
        val text = "Every memory seems to linger in the dark."
        val plain = LexemeExtractor.extract(english, text)
        val withHeads = LexemeExtractor.extract(english, text, listOf("the", "absent", "memory"))

        assertEquals(plain, withHeads)
    }

    @Test
    fun `imported head after a surrogate pair keeps utf16 offsets`() {
        val text = "🎵心臓"
        val line = LexemeExtractor.extract(japanese, text, listOf("心臓"))

        val organ = line.lexemes.single { it.normalizedForm == "心臓" }
        val hit = organ.occurrences.single()
        assertEquals(2, hit.utf16Start)
        assertEquals(4, hit.utf16End)
        assertEquals("心臓", text.substring(hit.utf16Start, hit.utf16End))
    }

    @Test
    fun `normalized imported heads from the vocabulary normalizer are recognized`() {
        val phrase = VocabularyHeadwordNormalizer.normalize(
            SupportedLanguage.ENGLISH,
            "  Quiet   Rain ",
        )
        assertEquals("quiet rain", phrase)
        val englishLine = LexemeExtractor.extract(english, "Quiet rain falls.", listOf(phrase))
        assertTrue(englishLine.lexemes.any { it.normalizedForm == "quiet rain" })

        val head = VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "ﾊｰﾄ")
        assertEquals("ハート", head)
        val japaneseLine = LexemeExtractor.extract(japanese, "ﾊｰﾄが痛む", listOf(head))
        val heart = japaneseLine.lexemes.single { it.normalizedForm == "ハート" }
        val hit = heart.occurrences.single()
        assertEquals("ﾊｰﾄ", hit.surface)
        assertEquals(0, hit.utf16Start)
        assertEquals(3, hit.utf16End)
    }
}
