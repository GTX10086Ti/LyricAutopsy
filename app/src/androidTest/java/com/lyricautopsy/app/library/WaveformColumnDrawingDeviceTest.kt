package com.lyricautopsy.app.library

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import kotlin.math.abs
import kotlin.math.floor
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 01: the drawn waveform itself is read from the editor's own bitmap.
 * A known impulse must be visible at its song-clock column and a run of tall
 * neighbours must come out as separate bars with a visible gap between them —
 * in the line window and in the full-song view alike.
 *
 * The fixture is a 4 s envelope whose only loud region is a 0.85 plateau from
 * 0.6 s to 1.4 s, with a 1.0 impulse at 1.0 s. A top row only the impulse can
 * reach proves the known sound is drawn; a lower row across the plateau proves
 * its neighbours are distinguishable.
 */
@RunWith(AndroidJUnit4::class)
class WaveformColumnDrawingDeviceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val density = context.resources.displayMetrics.density

    @Test
    fun aKnownImpulseIsVisibleWithDistinguishableNeighboursInBothWindows() {
        val envelope = patternedEnvelope()
        val fullRange = mutableStateOf(false)
        setEditor(envelope = envelope, fullRange = fullRange)

        // 本句附近 window for the 1.0–2.0 s line: 1.1 s of context on each side,
        // clamped to the 4 s recording, so [0, 3.1] s.
        assertImpulseWithDistinguishableNeighbours(
            windowStartMs = 0.0,
            windowEndMs = 3_100.0,
        )

        composeRule.runOnUiThread { fullRange.value = true }
        composeRule.waitForIdle()
        assertImpulseWithDistinguishableNeighbours(
            windowStartMs = 0.0,
            windowEndMs = 4_000.0,
        )
    }

    private fun assertImpulseWithDistinguishableNeighbours(
        windowStartMs: Double,
        windowEndMs: Double,
    ) {
        composeRule.waitForIdle()
        val bitmap = composeRule.onNodeWithTag(SLIDER_TAG)
            .captureToImage()
            .asAndroidBitmap()
        val widthPx = bitmap.width.toFloat()
        val heightPx = bitmap.height.toFloat()

        // The waveform canvas is taller than the old 48 dp slider and inside 64–72 dp.
        val heightDp = heightPx / density
        assertTrue("waveform height $heightDp dp must be at least 64 dp", heightDp >= 64f - 0.5f)
        assertTrue("waveform height $heightDp dp must be at most 72 dp", heightDp <= 72f + 0.5f)

        val pitchPx = waveformColumnPitchDp() * density
        val columns = waveformColumnCount(widthPx, pitchPx)

        // Row only a full-height bar reaches: the known impulse must sit on its
        // song-clock column, within one column pitch.
        val impulseRow = (heightPx * 0.11f).toInt().coerceIn(0, bitmap.height - 1)
        val impulseRuns = foregroundRuns(bitmap, impulseRow)
        assertTrue("the known impulse must be drawn at row $impulseRow", impulseRuns.isNotEmpty())
        val expectedColumn = floor(
            (IMPULSE_MS - windowStartMs) / (windowEndMs - windowStartMs) * columns,
        ).toInt()
        val expectedCenterX = (expectedColumn + 0.5f) / columns * widthPx
        assertTrue(
            "impulse runs $impulseRuns should sit around x=$expectedCenterX (column $expectedColumn)",
            impulseRuns.any { run ->
                run.first <= expectedCenterX + pitchPx && run.last >= expectedCenterX - pitchPx
            },
        )

        // Row across the plateau: adjacent tall columns must appear as separate
        // bars, each bar narrower than the pitch and separated by a visible gap.
        val plateauRow = (heightPx * 0.2f).toInt().coerceIn(0, bitmap.height - 1)
        val plateauRuns = foregroundRuns(bitmap, plateauRow)
        assertTrue("adjacent bars must be drawn at row $plateauRow ($plateauRuns)", plateauRuns.size >= 3)
        for (index in 1 until plateauRuns.size) {
            val previous = plateauRuns[index - 1]
            val current = plateauRuns[index]
            val gapPx = current.first - previous.last - 1
            val barWidthPx = previous.last - previous.first + 1
            val pitchBetweenBarsPx = current.first - previous.first
            assertTrue(
                "bars $previous and $current must leave a visible gap (gap $gapPx px)",
                gapPx >= 1,
            )
            assertTrue(
                "bar width $barWidthPx px must stay below the pitch $pitchBetweenBarsPx px",
                barWidthPx < pitchBetweenBarsPx,
            )
        }
    }

    private fun setEditor(
        envelope: WaveformEnvelope,
        fullRange: androidx.compose.runtime.State<Boolean>,
    ) {
        composeRule.setContent {
            MaterialTheme {
                PracticeCompactEditor(
                    line = impulseLine(),
                    startMs = 1_000L,
                    endMs = 2_000L,
                    focusEnd = false,
                    fullRange = fullRange.value,
                    draftSyncVersion = 0L,
                    draftSyncEndpoint = null,
                    dragStepMs = 50L,
                    nudgeStepMs = 50L,
                    speed = 1f,
                    repeatCount = 1,
                    gapMs = 0L,
                    onChangeSpeed = {},
                    onChangeRepeatCount = {},
                    onChangeGapMs = {},
                    pass = 1,
                    totalPasses = 1,
                    waitingGapMs = 0L,
                    onOpenSettings = {},
                    enabled = true,
                    onFocusEndChange = {},
                    onRangeChange = { _, _ -> },
                    onBoundaryEdit = { _, _, _ -> },
                    onPlay = {},
                    onLoop = {},
                    playing = false,
                    onStop = {},
                    onReset = { _, _ -> },
                    trackDurationMs = 4_000L,
                    timingUnavailable = false,
                    layout = PracticeLayout.WAVEFORM,
                    audioUri = "content://waveform-test/columns",
                    playheadMs = null,
                    waveformLoader = PracticeWaveformLoader {
                        PracticeWaveformLoadResult.Ready(envelope)
                    },
                )
            }
        }

        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("practice_waveform_status")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("practice_waveform_status").assertIsDisplayed()
        composeRule.onNodeWithTag(SLIDER_TAG).assertIsDisplayed()
    }

    /** 0.85 plateau from 0.6 s to 1.4 s with a 1.0 impulse at 1.0 s. */
    private fun patternedEnvelope(): WaveformEnvelope {
        val count = (DURATION_MS / WAVEFORM_INTERVAL_MS).toInt()
        val peaks = FloatArray(count)
        val plateauStart = (PLATEAU_START_MS / WAVEFORM_INTERVAL_MS).toInt()
        val plateauEnd = (PLATEAU_END_MS / WAVEFORM_INTERVAL_MS).toInt()
        for (interval in plateauStart until plateauEnd) {
            peaks[interval] = 0.85f
        }
        peaks[(IMPULSE_MS / WAVEFORM_INTERVAL_MS).toInt()] = 1f
        return WaveformEnvelope(
            peaks = peaks,
            intervalMs = WAVEFORM_INTERVAL_MS,
            durationMs = count.toLong() * WAVEFORM_INTERVAL_MS,
        )
    }

    /**
     * Contiguous runs of clearly drawn pixels along [row], ignoring the
     * anti-aliased fringe so neighbouring bars are read as their own cores.
     */
    private fun foregroundRuns(bitmap: Bitmap, row: Int): List<IntRange> {
        val background = bitmap.getPixel(0, row)
        val runs = mutableListOf<IntRange>()
        var start = -1
        for (x in 0 until bitmap.width) {
            val foreground = isForeground(bitmap.getPixel(x, row), background)
            if (foreground && start < 0) start = x
            if (!foreground && start >= 0) {
                runs += start until x
                start = -1
            }
        }
        if (start >= 0) runs += start until bitmap.width
        return runs
    }

    private fun isForeground(pixel: Int, background: Int): Boolean {
        if (pixel == background) return false
        val red = abs(Color.red(pixel) - Color.red(background))
        val green = abs(Color.green(pixel) - Color.green(background))
        val blue = abs(Color.blue(pixel) - Color.blue(background))
        val alpha = abs(Color.alpha(pixel) - Color.alpha(background))
        return maxOf(red, green, blue, alpha) >= FOREGROUND_THRESHOLD
    }

    private fun impulseLine() = LyricLineEntity(
        lyricLineId = 1L,
        trackId = 7L,
        lineOrder = 1,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = 2_000L,
        rawLineNumber = 1,
        rawText = "[00:01.000]impulse line",
        startTimeMs = 1_000L,
        endTimeMs = 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = "impulse line",
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|impulse line|1",
    )

    private companion object {
        const val SLIDER_TAG = "practice_range_slider"
        const val DURATION_MS = 4_000L
        const val PLATEAU_START_MS = 600L
        const val PLATEAU_END_MS = 1_400L
        const val IMPULSE_MS = 1_000L
        const val FOREGROUND_THRESHOLD = 24
    }
}
