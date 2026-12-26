package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor

/**
 * Ticket 20, P18: the visible window is sliced before drawing, reduced to one
 * maximum per display column, and mapped through the same time-to-pixel
 * function as the handles and the playhead.
 */
class WaveformProjectionTest {

    private fun envelope(peaks: FloatArray, intervalMs: Int = 10): WaveformEnvelope =
        WaveformEnvelope(
            peaks = peaks,
            intervalMs = intervalMs,
            durationMs = peaks.size.toLong() * intervalMs,
        )

    private fun flatEnvelopeOf(intervalCount: Int, amplitude: Float = 0.05f): FloatArray =
        FloatArray(intervalCount) { amplitude }

    @Test
    fun aLateShortWindowInALongRecordingKeepsItsDetail() {
        // Four minutes at 10 ms: 24,000 intervals. A 1.2 s window would be one
        // column in a whole-song view; here it gets 300 columns of 4 ms.
        val peaks = flatEnvelopeOf(24_000, amplitude = 0f).also { it[23_950] = 1f }
        val window = envelope(peaks)

        val columns = projectWaveformColumns(
            envelope = window,
            windowStartMs = 238_800.0,
            windowEndMs = 240_000.0,
            columnCount = 300,
        )

        val loud = columns.indices.filter { columns[it] > 0f }
        // One 10 ms interval covers 2.5 columns of 4 ms, so the peak lights the
        // column that owns 239,500 ms and the neighbours the interval reaches.
        assertEquals(listOf(175, 176, 177), loud)
        assertEquals(1f, columns[175], 0f)
        assertEquals((239_500 - 238_800) / 4, loud.first())
    }

    @Test
    fun theStartIntervalRoundsDownAndTheExclusiveEndRoundsUp() {
        // 105 ms is inside interval 10; 250.5 ms needs interval 25, so the
        // exclusive end is 26.
        assertEquals(WaveformSlice(10, 26), sliceIntervals(1_000, 10, 105.0, 250.5))
        // Exact boundaries do not pull in a neighbour.
        assertEquals(WaveformSlice(11, 25), sliceIntervals(1_000, 10, 110.0, 250.0))
        // A window shorter than one interval still holds that interval.
        assertEquals(WaveformSlice(10, 11), sliceIntervals(1_000, 10, 105.0, 105.0))
    }

    @Test
    fun theSliceClampsToTheAudioThatExists() {
        assertEquals(WaveformSlice(0, 100), sliceIntervals(100, 10, -5_000.0, 2_000.0))
        assertEquals(WaveformSlice(99, 100), sliceIntervals(100, 10, 5_000.0, 6_000.0))
        assertEquals(WaveformSlice(0, 0), sliceIntervals(0, 10, 0.0, 1_000.0))
    }

    @Test
    fun theFullSongWindowCoversEveryInterval() {
        val slice = sliceIntervals(24_000, 10, 0.0, 240_000.0)

        assertEquals(WaveformSlice(0, 24_000), slice)
    }

    @Test
    fun eachColumnTakesTheMaximumOfItsIntervals() {
        // 8 intervals, 4 columns: [0,1] [2,3] [4,5] [6,7].
        val peaks = floatArrayOf(0f, 0.2f, 0.9f, 0.1f, 0f, 0f, 0.4f, 0.3f)
        val columns = projectWaveformColumns(
            envelope = envelope(peaks),
            windowStartMs = 0.0,
            windowEndMs = 80.0,
            columnCount = 4,
        )

        assertEquals(listOf(0.2f, 0.9f, 0f, 0.4f), columns.toList())
    }

    @Test
    fun aSliceWithFewerIntervalsThanColumnsNeverLeavesGaps() {
        val peaks = floatArrayOf(0f, 0f, 0.7f, 0f, 0f, 0f, 0f, 0f)

        val columns = projectWaveformColumns(
            envelope = envelope(peaks),
            windowStartMs = 20.0,
            windowEndMs = 30.0,
            columnCount = 12,
        )

        // The single visible interval spreads across the whole width instead of
        // leaving empty columns between drawn bars.
        assertEquals(12, columns.size)
        assertEquals(12, columns.count { it == 0.7f })
    }

    @Test
    fun columnsBeyondTheAudioStaySilentWhenTheWindowHasContext() {
        // The editor pads the window with ±1.1 s of lyric context.
        val peaks = FloatArray(100) { 0.5f }
        val window = envelope(peaks)

        val columns = projectWaveformColumns(
            envelope = window,
            windowStartMs = -1_100.0,
            windowEndMs = 2_100.0,
            columnCount = 32,
        )

        assertEquals(0f, columns[0], 0f)
        assertEquals(0f, columns.last(), 0f)
        assertTrue(columns.any { it == 0.5f })
    }

    @Test
    fun aPeakHandleAndPlayheadAtOneTimestampShareTheSameX() {
        val peaks = FloatArray(200) { 0.3f }.also { it[100] = 1f }
        val window = envelope(peaks)
        val windowStart = 1_000.0
        val windowEnd = 3_000.0
        val widthPx = 600f
        val columnCount = 120

        val columns = projectWaveformColumns(window, windowStart, windowEnd, columnCount)
        val impulseMs = 1_000.0 // interval 100 starts where the impulse sits
        val impulseColumn = floor((impulseMs - windowStart) / (windowEnd - windowStart) * columnCount).toInt()

        assertEquals(1f, columns[impulseColumn], 0f)
        // Playhead, handle and the column centre all use waveformTimeToX.
        val playheadX = waveformTimeToX(impulseMs, windowStart, windowEnd, widthPx)
        val handleX = waveformTimeToX(impulseMs, windowStart, windowEnd, widthPx)
        val columnCenterMs = windowStart +
            (windowEnd - windowStart) * (impulseColumn + 0.5) / columnCount
        val columnX = waveformTimeToX(columnCenterMs, windowStart, windowEnd, widthPx)
        assertEquals(0f, playheadX - handleX, 0f)
        assertEquals(impulseColumn * widthPx / columnCount, playheadX, 3f)
        assertTrue(columnX >= impulseColumn * widthPx / columnCount)
        assertTrue(columnX <= (impulseColumn + 1) * widthPx / columnCount)
    }

    @Test
    fun theFrozenWindowParametersDriveTheProjectionNotTheSelection() {
        val peaks = FloatArray(400) { 0.2f }.also { it[100] = 1f }
        val window = envelope(peaks)
        // During a drag the window is frozen; repeated passes must not drift.
        val first = projectWaveformColumns(window, 0.0, 4_000.0, 100)
        val second = projectWaveformColumns(window, 0.0, 4_000.0, 100)
        val afterDrag = projectWaveformColumns(window, 0.0, 2_000.0, 100)

        assertEquals(first.toList(), second.toList())
        assertNotEquals(first.toList(), afterDrag.toList())
    }

    @Test
    fun aCrossLineSelectionProjectsBothEndsOnTheSongClock() {
        // Line at 7.2–10.8 s extended back to 2.9 s and forward to 7.3 s: the
        // window is 1.8–11.9 s, and both sounds keep their own x.
        val peaks = FloatArray(1_200) { 0f }.also {
            it[290] = 1f
            it[730] = 0.5f
        }
        val window = envelope(peaks)
        val windowStart = 1_800.0
        val windowEnd = 11_900.0
        val columns = 120

        val projected = projectWaveformColumns(window, windowStart, windowEnd, columns)

        fun columnOf(timeMs: Double) =
            floor((timeMs - windowStart) / (windowEnd - windowStart) * columns).toInt()
        assertEquals(1f, projected[columnOf(2_900.0)], 0f)
        assertEquals(0.5f, projected[columnOf(7_300.0)], 0f)
        assertEquals(0f, projected[columnOf(5_000.0)], 0f)
    }

    @Test
    fun aLongRecordingEnvelopeStaysWithinTheMemoryBound() {
        // 30 minutes of 10 ms intervals: 180,000 floats, 720 kB.
        assertEquals(180_000, WAVEFORM_MAX_INTERVALS)
        assertEquals(180_000 * 4, WAVEFORM_MAX_INTERVALS * Float.SIZE_BYTES)
    }

    @Test
    fun columnCountFollowsTheCanvasButStaysBounded() {
        assertEquals(1, waveformColumnCount(widthPx = 0f, columnWidthPx = 5f))
        assertEquals(100, waveformColumnCount(widthPx = 500f, columnWidthPx = 5f))
        assertEquals(WAVEFORM_MAX_COLUMNS, waveformColumnCount(100_000f, 5f))
    }

    @Test
    fun theColumnCapIsRaisedButStillBounded() {
        // Ticket 01: a wide canvas must no longer clamp at the old 600-column cap.
        assertTrue(WAVEFORM_MAX_COLUMNS > 600)
        assertEquals(1, waveformColumnCount(widthPx = 0f, columnWidthPx = 2f))
        assertEquals(WAVEFORM_MAX_COLUMNS, waveformColumnCount(widthPx = 100_000f, columnWidthPx = 2f))
        assertEquals(WAVEFORM_MAX_COLUMNS, waveformColumnCount(widthPx = Float.MAX_VALUE, columnWidthPx = 2f))
    }
}
