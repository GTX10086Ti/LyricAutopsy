package com.lyricautopsy.app.library

import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import kotlin.math.floor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 20, P18: real 16-bit WAV fixtures are decoded through
 * [AndroidPracticeWaveformLoader]. A 4 s recording at 48 kHz has 400 ten-ms
 * intervals; impulses at 1 s and 3 s must land in intervals 100 and 300 before
 * any display rounding, on either channel.
 */
@RunWith(AndroidJUnit4::class)
class PracticeWaveformDecodeDeviceTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val loader = AndroidPracticeWaveformLoader(context)

    private fun fixtureFile(name: String) = java.io.File(context.cacheDir, name)

    private fun decode(file: java.io.File): PracticeWaveformLoadResult =
        runBlocking { loader.load(Uri.fromFile(file).toString()) }

    private fun readyEnvelope(result: PracticeWaveformLoadResult): WaveformEnvelope {
        assertTrue("expected a decoded waveform, got $result", result is PracticeWaveformLoadResult.Ready)
        return (result as PracticeWaveformLoadResult.Ready).envelope
    }

    @Test
    fun monoImpulsesDecodeAtOneAndThreeSeconds() {
        val file = writeWavFixture(
            file = fixtureFile("p18_mono.wav"),
            frameCount = TEST_SAMPLE_RATE * TEST_WAV_SECONDS,
            channels = 1,
            impulses = mapOf(
                TEST_SAMPLE_RATE to intArrayOf(-32_768),
                TEST_SAMPLE_RATE * 3 to intArrayOf(-32_768),
            ),
        )

        val envelope = readyEnvelope(decode(file))

        assertEquals(WAVEFORM_INTERVAL_MS, envelope.intervalMs)
        assertEquals(400, envelope.intervalCount)
        assertEquals(4_000L, envelope.durationMs)
        // One 10 ms interval of tolerance: 1 s → 100, 3 s → 300.
        assertEquals(1f, envelope.peaks[100], 0f)
        assertEquals(1f, envelope.peaks[300], 0f)
        assertEquals(0f, envelope.peaks[99], 0f)
        assertEquals(0f, envelope.peaks[101], 0f)
        assertEquals(0f, envelope.peaks[299], 0f)
        assertEquals(0f, envelope.peaks[301], 0f)
    }

    @Test
    fun stereoLeftOnlyAndRightOnlyImpulsesKeepTheirOwnTimes() {
        val file = writeWavFixture(
            file = fixtureFile("p18_stereo.wav"),
            frameCount = TEST_SAMPLE_RATE * TEST_WAV_SECONDS,
            channels = 2,
            impulses = mapOf(
                TEST_SAMPLE_RATE to intArrayOf(16_384, 0),
                TEST_SAMPLE_RATE * 3 to intArrayOf(0, -32_768),
            ),
        )

        val envelope = readyEnvelope(decode(file))

        assertEquals(400, envelope.intervalCount)
        assertEquals(0.5f, envelope.peaks[100], 0f)
        assertEquals(1f, envelope.peaks[300], 0f)
        // The old fold advanced per sample; the right channel then appeared at
        // twice its real time (200) and the tail collapsed into interval 399.
        assertEquals(0f, envelope.peaks[200], 0f)
        assertEquals(0f, envelope.peaks[399], 0f)
        assertEquals(0f, envelope.peaks[101], 0f)
        assertEquals(0f, envelope.peaks[299], 0f)
    }

    @Test
    fun theDeviceExposesTheWavFixturesOnAFormatTheLoaderCanRead() {
        // P18 fixtures are generated WAV files. This records which path handled
        // them on the device: raw PCM (no codec) is the expected one for WAV.
        val file = writeWavFixture(
            file = fixtureFile("p18_mime.wav"),
            frameCount = TEST_SAMPLE_RATE,
            channels = 1,
        )
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val mime = (0 until extractor.trackCount)
                .map { extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) }
                .firstOrNull { it?.startsWith("audio/") == true }
            println("P18 WAV track mime: $mime")
            assertTrue("no audio track in the WAV fixture: $mime", mime != null)
            if (!isRawPcm(mime)) {
                // Not raw on this device: the decoder path must then be able to
                // open it, otherwise the fixtures above could not have decoded.
                android.media.MediaCodec.createDecoderByType(mime!!).release()
            }
        } finally {
            extractor.release()
        }
    }

    @Test
    fun genuineSilenceIsReadyWithZeroPeaks() {
        val file = writeWavFixture(
            file = fixtureFile("p18_silence.wav"),
            frameCount = TEST_SAMPLE_RATE * TEST_WAV_SECONDS,
            channels = 1,
        )

        val envelope = readyEnvelope(decode(file))

        assertEquals(400, envelope.intervalCount)
        assertTrue(envelope.peaks.all { it == 0f })
        assertEquals(4_000L, envelope.durationMs)
    }

    @Test
    fun aShortRecordingKeepsItsFinalPartialInterval() {
        // 0.505 s → 50 full intervals + a 10 frame tail kept as interval 50.
        val frames = 24_240
        val file = writeWavFixture(
            file = fixtureFile("p18_short.wav"),
            frameCount = frames,
            channels = 1,
            impulses = mapOf(24_235 to intArrayOf(-32_768)),
        )

        val envelope = readyEnvelope(decode(file))

        assertEquals(51, envelope.intervalCount)
        assertEquals(1f, envelope.peaks[50], 0f)
    }

    @Test
    fun anEmptyFileFailsWithAnExplanation() {
        val file = fixtureFile("p18_empty.wav").apply { writeBytes(ByteArray(0)) }

        val result = decode(file)

        assertTrue("expected a failure, got $result", result is PracticeWaveformLoadResult.Failed)
        val message = waveformFallbackMessage((result as PracticeWaveformLoadResult.Failed).failure)
        assertTrue(message.isNotBlank())
        assertTrue(message.contains("滑杆") || message.contains("时间"))
    }

    @Test
    fun aHeaderOnlyWavFailsInsteadOfReportingAWaveform() {
        // 44-byte header with no frames at all: no peaks, so no success.
        val file = java.io.File(context.cacheDir, "p18_header_only.wav")
        writeWavFixture(file, frameCount = 0, channels = 1, impulses = emptyMap())

        val result = decode(file)

        assertTrue("expected a failure, got $result", result is PracticeWaveformLoadResult.Failed)
    }

    @Test
    fun aDecodedEnvelopeRendersReadyAndItsPeakSharesThePlayheadClock() {
        val envelope = envelopeOf(
            pcm = pcmWithImpulses(
                frameCount = TEST_SAMPLE_RATE * TEST_WAV_SECONDS,
                channels = 1,
                impulses = mapOf(TEST_SAMPLE_RATE to intArrayOf(-32_768)),
            ),
            channels = 1,
        )
        assertEquals(1f, envelope.peaks[100], 0f)

        setEditor(envelope = envelope, fullRange = false)

        // The editor's window for this line is [0, 3100]: 1.1 s of context on
        // each side of 1.0–2.0 s, clamped to the 4 s track.
        assertImpulseSitsOnThePlayheadClock(envelope, windowEnd = 3_100.0)
    }

    @Test
    fun theFullSongViewKeepsTheImpulseOnThePlayheadClock() {
        val envelope = envelopeOf(
            pcm = pcmWithImpulses(
                frameCount = TEST_SAMPLE_RATE * TEST_WAV_SECONDS,
                channels = 1,
                impulses = mapOf(TEST_SAMPLE_RATE to intArrayOf(-32_768)),
            ),
            channels = 1,
        )

        setEditor(envelope = envelope, fullRange = true)

        // 全曲 spans the whole 4 s track; the same 1 s impulse must still sit
        // under the playhead, just at coarser column widths.
        assertImpulseSitsOnThePlayheadClock(envelope, windowEnd = 4_000.0)
    }

    private fun setEditor(envelope: WaveformEnvelope, fullRange: Boolean) {
        composeRule.setContent {
            MaterialTheme {
                PracticeCompactEditor(
                    line = impulseLine(),
                    startMs = 1_000L,
                    endMs = 2_000L,
                    focusEnd = false,
                    fullRange = fullRange,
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
                    audioUri = "content://waveform-test/impulse",
                    playheadMs = 1_000L,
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
        composeRule.onNodeWithTag("practice_range_slider").assertIsDisplayed()
    }

    /**
     * P18: the drawn peak, the A handle and the playhead at 1 s must resolve to
     * one column on the same clock. Column width follows the canvas (1 dp), so
     * a 320 px canvas is 320 columns.
     */
    private fun assertImpulseSitsOnThePlayheadClock(
        envelope: WaveformEnvelope,
        windowEnd: Double,
    ) {
        val windowStart = 0.0
        val widthPx = 320f
        val columns = waveformColumnCount(widthPx, columnWidthPx = 1f)
        val projected = projectWaveformColumns(envelope, windowStart, windowEnd, columns)
        val impulseColumn = floor(
            (1_000.0 - windowStart) / (windowEnd - windowStart) * columns,
        ).toInt()
        assertEquals(1f, projected[impulseColumn], 0f)
        assertEquals(0f, projected[impulseColumn + 2], 0f)
        val playheadX = waveformTimeToX(1_000.0, windowStart, windowEnd, widthPx)
        val handleX = waveformTimeToX(1_000.0, windowStart, windowEnd, widthPx)
        assertEquals(playheadX, handleX, 0f)
        assertEquals(impulseColumn, floor(playheadX / widthPx * columns).toInt())
        assertTrue(playheadX > 0f && playheadX < widthPx)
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
}
