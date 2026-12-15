package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket 12: the two-tap gesture is pure so it can be pinned without a device. */
class PracticeWordGestureTest {
    private val line = "remember your name"
    private val tokens = listOf(
        PracticeWordToken("remember", 0, 8, 1L, 7_945L, 8_625L, source = "增强 LRC"),
        PracticeWordToken("your", 9, 13, 2L, 8_625L, 9_150L, source = "增强 LRC"),
        PracticeWordToken("name", 14, 18, 3L, 9_150L, 9_680L, source = "增强 LRC"),
    )

    @Test
    fun firstTapSelectsAndAuditionsOnlyThatUnit() {
        val result = applyPracticeWordTap(PracticeWordGesture(), 0, tokens, line)

        assertEquals(7_945L, result.startMs)
        assertEquals(8_625L, result.endMs)
        assertTrue(result.audition)
        assertEquals(0, result.gesture.anchorTokenIndex)
        assertEquals("remember", result.gesture.selection?.text)
    }

    @Test
    fun twoTapsInEitherOrderSpanFromTheEarlierStartToTheLaterEnd() {
        val forward = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 0, tokens, line).gesture,
            2,
            tokens,
            line,
        )
        assertEquals(7_945L, forward.startMs)
        assertEquals(9_680L, forward.endMs)
        assertEquals("remember your name", forward.gesture.selection?.text)
        assertEquals(-1, forward.gesture.anchorTokenIndex)
        assertTrue(forward.audition)

        val reverse = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 2, tokens, line).gesture,
            0,
            tokens,
            line,
        )
        assertEquals(7_945L, reverse.startMs)
        assertEquals(9_680L, reverse.endMs)
        assertEquals("remember your name", reverse.gesture.selection?.text)
    }

    @Test
    fun sameUnitTwiceCompletesOneUnitAndTheNextTapStartsOver() {
        val once = applyPracticeWordTap(PracticeWordGesture(), 1, tokens, line)
        val twice = applyPracticeWordTap(once.gesture, 1, tokens, line)

        assertEquals(8_625L, twice.startMs)
        assertEquals(9_150L, twice.endMs)
        assertEquals(-1, twice.gesture.anchorTokenIndex)
        assertEquals("your", twice.gesture.selection?.text)

        val next = applyPracticeWordTap(twice.gesture, 2, tokens, line)
        assertEquals(9_150L, next.startMs)
        assertEquals(9_680L, next.endMs)
        assertEquals(2, next.gesture.anchorTokenIndex)
    }

    @Test
    fun untimedTextKeepsTheCurrentRangeAndInvitesManualAdjustment() {
        val untimed = listOf(PracticeWordToken("は", 2, 3, null, null, null))
        val result = applyPracticeWordTap(PracticeWordGesture(), 0, untimed, "私 は 残って")

        assertNull("no time is invented for untimed text", result.startMs)
        assertNull(result.endMs)
        assertFalse(result.audition)
        assertEquals("は", result.gesture.selection?.text)
        assertTrue(result.hint.contains("手动"))
    }

    @Test
    fun aManualEditEndsTheGestureAndTheNextTapStartsAFreshUnit() {
        val anchored = applyPracticeWordTap(PracticeWordGesture(), 0, tokens, line).gesture
        val edited = anchored.afterManualEdit()

        assertEquals(-1, edited.anchorTokenIndex)
        assertNotNull(edited.selection)
        assertTrue(edited.selection!!.rangeOverridden)
        val next = applyPracticeWordTap(edited, 2, tokens, line)
        assertEquals(9_150L, next.startMs)
        assertEquals(9_680L, next.endMs)
    }

    @Test
    fun phraseTimingIsUsedAsTheActualBounds() {
        val phrase = PracticeWordToken(
            text = "remember your name", utf16Start = 0, utf16End = 18,
            startMs = 7_945L, endMs = 9_680L, source = "外部标注",
        )
        val result = applyPracticeWordTap(PracticeWordGesture(), 0, listOf(phrase), line)

        assertEquals(7_945L, result.startMs)
        assertEquals(9_680L, result.endMs)
        assertEquals(phrase.text, result.gesture.selection?.text)
    }

    @Test
    fun changingLayoutClearsOnlyTheUnfinishedTap() {
        val anchored = applyPracticeWordTap(PracticeWordGesture(), 0, tokens, line).gesture
        val switched = anchored.clearAnchor()

        assertEquals(-1, switched.anchorTokenIndex)
        assertEquals("remember", switched.selection?.text)
        assertEquals(7_945L, switched.selection?.startMs)
    }

    @Test
    fun anEstimateIsLabelledInTheHint() {
        val estimated = listOf(
            PracticeWordToken("maybe", 0, 5, 9L, 1_000L, 2_000L, true, "估计"),
        )
        val result = applyPracticeWordTap(PracticeWordGesture(), 0, estimated, "maybe")

        assertTrue(result.hint.contains("估计"))
        assertTrue(result.gesture.selection!!.estimated)
    }

    // ---- Ticket 28: order two taps by original lyric position ------------

    /** tokenizePracticeWords appends the phrase chip AFTER the word chips. */
    private fun oneTwoThreeTokens() = listOf(
        PracticeWordToken("one", 0, 3, 1L, source = "增强 LRC"),
        PracticeWordToken("two", 4, 7, 2L, source = "增强 LRC"),
        PracticeWordToken("three", 8, 13, 3L, 2_100L, 2_800L, source = "增强 LRC"),
        PracticeWordToken("one two", 0, 7, null, 1_000L, 2_000L, source = "外部标注"),
    )

    @Test
    fun phraseChipAndWordInEitherOrderSpanThePhraseStartThroughTheWordEnd() {
        val line = "one two three"
        val tokens = oneTwoThreeTokens()

        val phraseThenWord = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 3, tokens, line).gesture,
            2,
            tokens,
            line,
        )
        assertEquals("one two three", phraseThenWord.gesture.selection?.text)
        assertEquals(0, phraseThenWord.gesture.selection?.utf16Start)
        assertEquals(13, phraseThenWord.gesture.selection?.utf16End)
        assertEquals(1_000L, phraseThenWord.startMs)
        assertEquals(2_800L, phraseThenWord.endMs)
        assertTrue(phraseThenWord.audition)

        val wordThenPhrase = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 2, tokens, line).gesture,
            3,
            tokens,
            line,
        )
        assertEquals("one two three", wordThenPhrase.gesture.selection?.text)
        assertEquals(1_000L, wordThenPhrase.startMs)
        assertEquals(2_800L, wordThenPhrase.endMs)
        assertTrue(wordThenPhrase.audition)
    }

    @Test
    fun twoTapsOnOnePhraseCompleteOneUnitAndDoNotCreateAFallbackRange() {
        val line = "one two three"
        val tokens = oneTwoThreeTokens()

        val result = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 3, tokens, line).gesture,
            3,
            tokens,
            line,
        )
        assertEquals("one two", result.gesture.selection?.text)
        assertEquals(1_000L, result.startMs)
        assertEquals(2_000L, result.endMs)
        assertEquals(-1, result.gesture.anchorTokenIndex)
        assertFalse(result.gesture.selection!!.rangeOverridden)
    }

    @Test
    fun overlappingUnitsUseTheOuterTextBoundariesAndTheirSupportedTimes() {
        val line = "one two three"
        val tokens = listOf(
            PracticeWordToken("one", 0, 3),
            PracticeWordToken("two", 4, 7, 2L, 1_500L, 1_800L, source = "增强 LRC"),
            PracticeWordToken("three", 8, 13),
            PracticeWordToken("one two three", 0, 13, null, 1_000L, 3_000L, source = "外部标注"),
        )

        val result = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 3, tokens, line).gesture,
            1,
            tokens,
            line,
        )
        assertEquals("one two three", result.gesture.selection?.text)
        assertEquals(0, result.gesture.selection?.utf16Start)
        assertEquals(13, result.gesture.selection?.utf16End)
        assertEquals(1_000L, result.startMs)
        assertEquals("the outer end comes from the phrase, not the contained word", 3_000L, result.endMs)
    }

    @Test
    fun repeatedWordsAreCombinedByPositionEvenWhenThePhraseChipIsLast() {
        val line = "go go home"
        val tokens = listOf(
            PracticeWordToken("go", 0, 2, 1L, 1_000L, 1_500L, source = "增强 LRC"),
            PracticeWordToken("go", 3, 5, 2L, 1_600L, 2_000L, source = "增强 LRC"),
            PracticeWordToken("home", 6, 10, 3L, 2_100L, 2_800L, source = "增强 LRC"),
            PracticeWordToken("go go", 0, 5, null, 1_000L, 2_000L, source = "外部标注"),
        )

        val result = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 1, tokens, line).gesture,
            3,
            tokens,
            line,
        )
        assertEquals("go go", result.gesture.selection?.text)
        assertEquals(0, result.gesture.selection?.utf16Start)
        assertEquals(5, result.gesture.selection?.utf16End)
        assertEquals(1_000L, result.startMs)
        assertEquals(2_000L, result.endMs)
    }

    @Test
    fun missingOrContradictoryBoundsReturnNullTimesAndInviteManualEditing() {
        val line = "one two three"
        val untimed = listOf(
            PracticeWordToken("one", 0, 3),
            PracticeWordToken("two", 4, 7, 2L, 1_500L, 1_800L, source = "增强 LRC"),
        )
        val missing = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 0, untimed, line).gesture,
            1,
            untimed,
            line,
        )
        assertNull("a missing start boundary invents no time", missing.startMs)
        assertNull(missing.endMs)
        assertFalse(missing.audition)
        assertEquals("one two", missing.gesture.selection?.text)
        assertTrue(missing.hint.contains("手动"))

        val contradictory = listOf(
            PracticeWordToken("one two", 0, 7, null, 2_100L, 2_800L, source = "外部标注"),
            PracticeWordToken("three", 8, 13, 3L, 1_000L, 2_000L, source = "增强 LRC"),
        )
        val inverted = applyPracticeWordTap(
            applyPracticeWordTap(PracticeWordGesture(), 0, contradictory, line).gesture,
            1,
            contradictory,
            line,
        )
        assertNull("a start after the end is contradictory, not a 50 ms clip", inverted.startMs)
        assertNull(inverted.endMs)
        assertFalse(inverted.audition)
        assertTrue(inverted.hint.contains("手动"))
    }

    // ---- Ticket 31: choose a competing timing ---------------------------

    private val alternative = PracticeWordCandidate(
        id = "annotation-b", startMs = 7_900L, endMs = 8_700L,
        estimated = true, source = "外部标注",
    )

    @Test
    fun choosingACandidateUpdatesOnlyTheSelectedTiming() {
        val original = applyPracticeWordTap(PracticeWordGesture(), 0, tokens, line).gesture

        val chosen = applyPracticeWordCandidate(original, alternative).selection!!

        assertEquals(7_900L, chosen.startMs)
        assertEquals(8_700L, chosen.endMs)
        assertTrue(chosen.estimated)
        assertEquals("外部标注", chosen.source)
        assertEquals("annotation-b", chosen.candidateId)
        // The occurrence and the UTF-16 text span are the learner's selection,
        // not the candidate's; choosing a time must not move either.
        assertEquals(original.selection!!.utf16Start, chosen.utf16Start)
        assertEquals(original.selection!!.utf16End, chosen.utf16End)
        assertEquals("remember", chosen.text)
        assertEquals(1L, chosen.occurrenceId)
    }

    @Test
    fun choosingACandidateIsPureAndEndsThePendingSecondTap() {
        val original = applyPracticeWordTap(PracticeWordGesture(), 0, tokens, line).gesture
        val unchangedCandidate = alternative.copy()

        val chosen = applyPracticeWordCandidate(original, alternative)

        assertEquals(unchangedCandidate, alternative)
        assertEquals(7_945L, original.selection!!.startMs)
        assertEquals(0, original.anchorTokenIndex)
        assertNotSame(original, chosen)
        assertEquals(-1, chosen.anchorTokenIndex)
    }

    @Test
    fun aManualEditAfterChoosingKeepsTheChosenTimingAndText() {
        val chosen = applyPracticeWordCandidate(
            applyPracticeWordTap(PracticeWordGesture(), 0, tokens, line).gesture,
            alternative,
        )

        val edited = chosen.afterManualEdit()

        assertTrue(edited.selection!!.rangeOverridden)
        assertEquals(7_900L, edited.selection!!.startMs)
        assertEquals(8_700L, edited.selection!!.endMs)
        assertEquals("annotation-b", edited.selection!!.candidateId)
        assertEquals("remember", edited.selection!!.text)
    }

    @Test
    fun choosingWithoutASelectionKeepsTheGestureUntouched() {
        val empty = PracticeWordGesture()

        assertEquals(empty, applyPracticeWordCandidate(empty, alternative))
    }

    // ---- Ticket 36: word times against the chosen recording's duration ----

    @Test
    fun aWordBeyondAKnownDurationHasNoPlayableRangeAndExplainsWhy() {
        // Import a 12.000–13.000 s word, then relink to an 8.000 s recording.
        val check = checkPracticeWordRangeAgainstDuration(12_000L, 13_000L, 8_000L)

        assertFalse("no playable range may remain", check.available)
        assertNotNull(check.reason)
        assertTrue(check.reason!!.contains("超出"))
        assertTrue("the explanation names the current recording", check.reason!!.contains("00:08.000"))
        assertTrue("the explanation keeps the original time visible", check.reason!!.contains("00:13.000"))
    }

    @Test
    fun aClampedEdgeIsNeverTreatedAsAPlayableRange() {
        // The 12–13 s word must not be trimmed to 7.950–8.000 s and sounded.
        val check = checkPracticeWordRangeAgainstDuration(12_000L, 13_000L, 8_000L)

        assertFalse("a clamped 7.950–8.000 edge must never play", check.available)
    }

    @Test
    fun aRangeEndingExactlyAtTheKnownDurationStaysAvailableAndExact() {
        val check = checkPracticeWordRangeAgainstDuration(7_500L, 8_000L, 8_000L)

        assertTrue(check.available)
        assertNull(check.reason)
    }

    @Test
    fun anAlternativeCrossingTheKnownDurationIsUnavailableWhileTheValidOnePlays() {
        val alternative = checkPracticeWordRangeAgainstDuration(7_800L, 8_200L, 8_000L)
        val valid = checkPracticeWordRangeAgainstDuration(7_600L, 8_000L, 8_000L)

        assertFalse("7.800–8.200 cannot be auditioned or applied", alternative.available)
        assertNotNull(alternative.reason)
        assertTrue(valid.available)
        assertNull(valid.reason)
    }

    @Test
    fun anUnknownDurationKeepsTheCurrentBoundedManuallyBehaviour() {
        val check = checkPracticeWordRangeAgainstDuration(12_000L, 13_000L, null)

        assertTrue("unknown duration is not a reason to block", check.available)
        assertNull(check.reason)
    }

    @Test
    fun restoringTheLongerRecordingMakesTheStoredTimingUsableAgain() {
        val shorter = checkPracticeWordRangeAgainstDuration(12_000L, 13_000L, 8_000L)
        val restored = checkPracticeWordRangeAgainstDuration(12_000L, 13_000L, 13_500L)

        assertFalse(shorter.available)
        assertTrue("no reimport and no rewrite: the same times become valid", restored.available)
        assertNull(restored.reason)
    }

    @Test
    fun aStartBeyondTheDurationAndAnUntimedTextAreHandled() {
        assertFalse(checkPracticeWordRangeAgainstDuration(9_000L, 10_000L, 8_000L).available)

        val untimed = checkPracticeWordRangeAgainstDuration(null, null, 8_000L)
        assertFalse(untimed.available)
        assertNull("untimed text keeps the existing manual hint, not a range error", untimed.reason)
    }
}
