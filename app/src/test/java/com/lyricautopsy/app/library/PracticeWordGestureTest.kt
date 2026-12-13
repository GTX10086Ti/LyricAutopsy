package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
}
