package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 12: word chips are addressed by UTF-16 position in the ORIGINAL lyric
 * line, never by text equality and never by the translation. These are the pure
 * mapping seams the card and the song editor both consume.
 */
class PracticeWordTokensTest {
    @Test
    fun repeatedWordsAreIdentifiedByPositionAndTheSecondGoKeepsItsOwnTiming() {
        val text = "go go home"
        val first = PracticeWordOccurrence(11L, 0, 2, "go")
        val second = PracticeWordOccurrence(12L, 3, 5, "go")
        val timing = PracticeWordTiming(3, 5, 12_350L, 12_800L, source = "增强 LRC")

        val result = tokenizePracticeWords(text, listOf(first, second), listOf(timing))

        assertEquals(3, result.tokens.size)
        assertEquals("go", result.tokens[0].text)
        assertEquals(0, result.tokens[0].utf16Start)
        assertEquals(11L, result.tokens[0].occurrenceId)
        assertNull("the first go is not timed by the second one's timing", result.tokens[0].startMs)
        assertEquals("go", result.tokens[1].text)
        assertEquals(3, result.tokens[1].utf16Start)
        assertEquals(5, result.tokens[1].utf16End)
        assertEquals(12L, result.tokens[1].occurrenceId)
        assertEquals(12_350L, result.tokens[1].startMs)
        assertEquals(12_800L, result.tokens[1].endMs)
        assertEquals("home", result.tokens[2].text)
        assertFalse("translations never enter the chips", result.tokens.any { it.text.contains("去") })
    }

    @Test
    fun inflectedJapaneseFormKeepsTheSungSpellingNotTheHeadForm() {
        val text = "残ってしまう"
        val result = tokenizePracticeWords(
            text,
            listOf(PracticeWordOccurrence(21L, 0, 3, "残って")),
            listOf(PracticeWordTiming(0, 3, 7_945L, 8_625L, source = "外部标注")),
        )

        val sung = result.tokens.first { it.occurrenceId == 21L }
        assertEquals("残って", sung.text)
        assertEquals("残る", "残る") // head form is deliberately not used as chip text
        assertEquals(0, sung.utf16Start)
        assertEquals(3, sung.utf16End)
        assertEquals(7_945L, sung.startMs)
        assertFalse(result.tokens.any { it.text == "残る" })
    }

    @Test
    fun unlistedParticleRemainsSelectableInsideTheOriginalLine() {
        val text = "私 は 残って"
        val result = tokenizePracticeWords(
            text,
            listOf(PracticeWordOccurrence(31L, 4, 7, "残って")),
        )

        val particle = result.tokens.single { it.text == "は" }
        assertEquals(2, particle.utf16Start)
        assertEquals(3, particle.utf16End)
        assertNull(particle.occurrenceId)
        assertNull(particle.startMs)
        assertTrue("untimed text is reported so the UI invites manual adjustment", result.hasUntimedText)
    }

    @Test
    fun supplementaryCharactersUseUtf16Offsets() {
        val text = "🎵 go"
        val result = tokenizePracticeWords(
            text,
            listOf(PracticeWordOccurrence(41L, 3, 5, "go")),
        )

        assertEquals("🎵", result.tokens[0].text)
        assertEquals(0, result.tokens[0].utf16Start)
        assertEquals(2, result.tokens[0].utf16End)
        assertEquals(3, result.tokens[1].utf16Start)
        assertEquals(5, result.tokens[1].utf16End)
    }

    @Test
    fun phraseWithOnlyPhraseTimingUsesItsActualBoundsWithoutEvenDivision() {
        val text = "remember your name"
        val result = tokenizePracticeWords(
            text,
            listOf(
                PracticeWordOccurrence(51L, 0, 8, "remember"),
                PracticeWordOccurrence(52L, 9, 13, "your"),
                PracticeWordOccurrence(53L, 14, 18, "name"),
            ),
            listOf(PracticeWordTiming(0, 18, 7_945L, 9_680L, source = "外部标注")),
        )

        val phrase = result.tokens.single { it.text == "remember your name" }
        assertEquals(7_945L, phrase.startMs)
        assertEquals(9_680L, phrase.endMs)
        assertEquals(0, phrase.utf16Start)
        assertEquals(18, phrase.utf16End)
        assertTrue("single words stay untimed when only the phrase is timed", result.tokens.none {
            it !== phrase && it.startMs != null
        })
        assertFalse("a phrase timing is not an even division", result.tokens.any {
            it !== phrase && it.startMs == 7_945L
        })
    }

    @Test
    fun partialEvidenceKeepsTheAudioRangeUntouchedAndIsReported() {
        val result = tokenizePracticeWords(
            "ab cd",
            emptyList(),
            listOf(PracticeWordTiming(1, 4, 1_000L, 2_000L, source = "部分证据")),
        )

        assertTrue(result.partialEvidence)
        assertTrue(result.tokens.none { it.startMs != null })
    }

    @Test
    fun competingCandidatesStayAuditionableAndEstimatesAreLabelled() {
        val timing = PracticeWordTiming(0, 3, 7_945L, 8_625L, true, "估计", "a")
        val competing = PracticeWordTiming(0, 3, 7_900L, 8_700L, true, "估计", "b")
        val result = tokenizePracticeWords(
            "cat",
            listOf(PracticeWordOccurrence(61L, 0, 3, "cat")),
            listOf(timing, competing),
        )

        val token = result.tokens.single { it.occurrenceId == 61L }
        assertTrue(token.estimated)
        assertEquals("估计", token.source)
        assertEquals(7_945L, token.startMs)
        assertEquals(1, token.candidates.size)
        assertEquals(7_900L, token.candidates[0].startMs)
        assertEquals(8_700L, token.candidates[0].endMs)
    }

    @Test
    fun mismatchedSourceTextNeverBindsToADifferentOriginal() {
        val result = tokenizePracticeWords(
            "go go home",
            listOf(PracticeWordOccurrence(71L, 3, 5, "GO")),
        )

        assertNull("a source form that disagrees with the original is ignored", result.tokens[1].occurrenceId)
        assertEquals("go", result.tokens[1].text)
    }
}
