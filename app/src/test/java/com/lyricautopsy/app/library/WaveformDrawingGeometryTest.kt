package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 01: drawing geometry is a pure decision beside the projection
 * functions, so the canvas composable only consumes it. Bars stay strictly
 * narrower than the column pitch, the track stays thinner than a bar, the
 * canvas stays inside the agreed 64–72 dp range and the column count follows
 * the canvas width up to a raised, bounded cap.
 */
class WaveformDrawingGeometryTest {

    @Test
    fun aBarIsStrictlyNarrowerThanTheColumnPitch() {
        val pitchDp = waveformColumnPitchDp()
        val barDp = waveformBarWidthDp()

        assertEquals(2f, pitchDp, 0f)
        assertEquals(1f, barDp, 0f)
        assertTrue("bar $barDp dp must be strictly narrower than pitch $pitchDp dp", barDp < pitchDp)
    }

    @Test
    fun theSelectionTrackAndBaselineStayThinnerThanADrawnBar() {
        val trackDp = waveformTrackThicknessDp()
        assertTrue("track $trackDp dp must stay thinner than a bar", trackDp < waveformBarWidthDp())
        assertTrue("track $trackDp dp must stay visible", trackDp > 0f)
    }

    @Test
    fun theCanvasHeightStaysInsideTheAgreedRange() {
        val heightDp = waveformCanvasHeightDp()
        assertTrue("canvas height $heightDp dp must be at least 64 dp", heightDp >= 64f)
        assertTrue("canvas height $heightDp dp must be at most 72 dp", heightDp <= 72f)
    }

    @Test
    fun theColumnCountFollowsTheCanvasWidthAtThePitch() {
        val pitchPx = 5f
        assertEquals(1, waveformColumnCount(widthPx = 0f, columnWidthPx = pitchPx))
        assertEquals(1, waveformColumnCount(widthPx = 3f, columnWidthPx = pitchPx))
        assertEquals(100, waveformColumnCount(widthPx = 500f, columnWidthPx = pitchPx))
        assertEquals(150, waveformColumnCount(widthPx = 750f, columnWidthPx = pitchPx))
    }

    @Test
    fun theRaisedCapKeepsAWideCanvasScalingPastTheOldLimit() {
        assertTrue(
            "the cap must be raised above the old 600-column limit",
            WAVEFORM_MAX_COLUMNS > 600,
        )
        val pitchPx = 4f
        val justBelowCapPx = (WAVEFORM_MAX_COLUMNS - 1) * pitchPx
        val beyondCapPx = WAVEFORM_MAX_COLUMNS * pitchPx * 2f

        assertEquals(WAVEFORM_MAX_COLUMNS - 1, waveformColumnCount(justBelowCapPx, pitchPx))
        assertEquals(WAVEFORM_MAX_COLUMNS, waveformColumnCount(beyondCapPx, pitchPx))
        assertEquals(WAVEFORM_MAX_COLUMNS, waveformColumnCount(100_000f, pitchPx))
    }

    @Test
    fun adjacentBarsLeaveAVisibleGapAtEveryEditorWidth() {
        val pitchPx = 5.25f
        val barWidthPx = waveformBarWidthDp() / waveformColumnPitchDp() * pitchPx
        assertTrue("bar $barWidthPx px must stay narrower than pitch $pitchPx px", barWidthPx < pitchPx)
        val widths = listOf(64f, 160f, 320f, 480f, 720f, 1080f, 1440f, 2560f, 3840f, 5120f)
        for (widthPx in widths) {
            val columns = waveformColumnCount(widthPx, pitchPx)
            // The composer places column centres at (column + 0.5) / columns * width.
            val spacingPx = widthPx / columns
            assertTrue(
                "width $widthPx px: spacing $spacingPx px must leave a gap beside a $barWidthPx px bar",
                spacingPx > barWidthPx,
            )
        }
    }
}
