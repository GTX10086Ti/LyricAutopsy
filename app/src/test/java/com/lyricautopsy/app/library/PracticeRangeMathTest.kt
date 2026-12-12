package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure timing math for Ticket 02: no composables, no clock, explicit millisecond values. */
class PracticeRangeMathTest {

    @Test
    fun `drag is quantized relative to its start value and keeps the fractional part`() {
        val anchor = 12_450L

        assertEquals(13_450L, quantizeDragValue(rawValue = 13_100L, anchorMs = anchor, stepMs = 1_000L))
        assertEquals(12_450L, quantizeDragValue(rawValue = 12_900L, anchorMs = anchor, stepMs = 1_000L))
        assertEquals(11_450L, quantizeDragValue(rawValue = 11_700L, anchorMs = anchor, stepMs = 1_000L))
    }

    @Test
    fun `one default drag forward then one nudge back follows P06 exactly`() {
        val start = 12_450L
        val afterDrag = setPracticeEndpoint(
            range = PracticeRange(start, 14_000L),
            focusEnd = false,
            valueMs = quantizeDragValue(13_100L, start, PRACTICE_DEFAULT_STEPS.dragMs),
            maxMs = 90_000L,
        )
        assertEquals(PracticeRange(13_450L, 14_000L), afterDrag)

        val afterMinus = stepPracticeRange(
            range = afterDrag,
            focusEnd = false,
            steps = -1,
            stepMs = PRACTICE_DEFAULT_STEPS.nudgeMs,
            maxMs = 90_000L,
        )
        assertEquals(PracticeRange(13_250L, 14_000L), afterMinus)
    }

    @Test
    fun `nudge moves only the focused endpoint`() {
        val range = PracticeRange(13_250L, 14_000L)

        assertEquals(
            PracticeRange(13_250L, 14_200L),
            stepPracticeRange(range, focusEnd = true, steps = 1, stepMs = 200L, maxMs = 90_000L),
        )
        assertEquals(
            PracticeRange(13_050L, 14_000L),
            stepPracticeRange(range, focusEnd = false, steps = -1, stepMs = 200L, maxMs = 90_000L),
        )
    }

    @Test
    fun `clamps keep zero the known track end and the minimum without swapping endpoints`() {
        assertEquals(0L, clampPracticeStart(-500L, endMs = 3_000L, maxMs = 40_000L))
        assertEquals(2_950L, clampPracticeStart(9_999L, endMs = 3_000L, maxMs = 40_000L))
        assertEquals(39_950L, clampPracticeStart(99_999L, endMs = 40_000L, maxMs = 40_000L))
        assertEquals(40_000L, clampPracticeEnd(99_999L, startMs = 2_000L, maxMs = 40_000L))
        assertEquals(250L, clampPracticeEnd(100L, startMs = 200L, maxMs = 40_000L))
        assertEquals(2_040L, clampPracticeStart(2_040L, endMs = 2_100L, maxMs = 40_000L))
        assertEquals(2_050L, clampPracticeStart(2_500L, endMs = 2_100L, maxMs = 40_000L))
        assertEquals(0L, clampPracticeStart(10L, endMs = 30L, maxMs = 20L))
    }

    @Test
    fun `accepts elapsed seconds and minutes with seconds up to three fractional digits`() {
        assertEquals(12_450L, parsePracticeTime("12.450"))
        assertEquals(72_450L, parsePracticeTime("1:12.450"))
        assertEquals(72_450L, parsePracticeTime("01:12.45"))
        assertEquals(72_004L, parsePracticeTime("1:12.004"))
        assertEquals(90_000L, parsePracticeTime("1:30"))
        assertEquals(12_450L, parsePracticeTime("12,45"))
        assertEquals(0L, parsePracticeTime("0"))

        assertNull(parsePracticeTime("12.4567"))
        assertNull(parsePracticeTime("1:2:3"))
        assertNull(parsePracticeTime("1:75"))
        assertNull(parsePracticeTime("abc"))
        assertNull(parsePracticeTime(""))
    }

    @Test
    fun `invalid exact input explains the problem and leaves the previous range usable`() {
        val range = PracticeRange(7_945L, 8_625L)

        val exact = applyPracticeTimeInput(range, focusEnd = true, input = "1:29.680", maxMs = 90_000L)
        assertTrue(exact is PracticeInputResult.Accepted)
        assertEquals(PracticeRange(7_945L, 89_680L), (exact as PracticeInputResult.Accepted).range)

        val malformed = applyPracticeTimeInput(range, true, "twelve", 90_000L) as PracticeInputResult.Rejected
        assertTrue(malformed.message.contains("有效时间"))

        val reversed = applyPracticeTimeInput(range, true, "7.000", 90_000L) as PracticeInputResult.Rejected
        assertTrue(reversed.message.contains("终点"))

        val outOfTrack = applyPracticeTimeInput(range, false, "2:00.000", 90_000L) as PracticeInputResult.Rejected
        assertTrue(outOfTrack.message.contains("录音"))
    }

    @Test
    fun `an unusable lyric line can be bounded manually once the track end is known`() {
        assertEquals(PracticeRange(1_000L, 3_000L), initialPracticeRange(1_000L, 3_000L, null))
        assertEquals(PracticeRange(500L, 2_000L), initialPracticeRange(2_000L, 500L, 40_000L))
        assertEquals(PracticeRange(500L, 1_000L), initialPracticeRange(2_000L, 500L, 1_000L))
        assertEquals(PracticeRange(2_000L, 2_050L), initialPracticeRange(2_000L, 2_000L, 40_000L))
    }
}
