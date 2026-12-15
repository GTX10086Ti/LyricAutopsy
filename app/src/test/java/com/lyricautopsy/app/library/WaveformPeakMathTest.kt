package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 20: the waveform is a 10 ms envelope of absolute channel maxima, one
 * interval per `sampleRate / 100` frames. These tests pin the frame clock, the
 * boundary rounding and the bounded builder; the drawing side is covered by
 * [WaveformProjectionTest].
 */
class WaveformPeakMathTest {

    private val sampleRate = 48_000
    private val stereo = 2

    /** Same fixture shape as the device tests: impulses at chosen frame indices. */
    private fun pcmOf(frameCount: Int, channels: Int, impulses: Map<Int, IntArray>): ShortArray {
        val pcm = ShortArray(frameCount * channels)
        impulses.forEach { (frame, amplitudes) ->
            for (channel in 0 until channels) {
                pcm[frame * channels + channel] = amplitudes[channel].toShort()
            }
        }
        return pcm
    }

    private fun foldAll(pcm: ShortArray, channels: Int, intervalCount: Int): FloatArray {
        val peaks = FloatArray(intervalCount)
        val frames = foldPcmIntoEnvelope(pcm, 0L, channels, sampleRate, peaks)
        assertEquals(pcm.size.toLong() / channels, frames)
        return peaks
    }

    @Test
    fun tenMillisecondIntervalsFollowTheSampleRate() {
        // 48 kHz / 100 = 480 frames per interval; 44.1 kHz truncates to 441.
        assertEquals(480, waveformFramesPerInterval(48_000))
        assertEquals(441, waveformFramesPerInterval(44_100))
        assertEquals(1, waveformFramesPerInterval(50))
    }

    @Test
    fun monoImpulseLandsInTheIntervalThatOwnsItsFrame() {
        // 1 s at 48 kHz → 100 intervals. Interval 10 starts at frame 4800;
        // frame 4799 still belongs to interval 9.
        val peaks = FloatArray(100)
        val pcm = pcmOf(
            frameCount = 48_000,
            channels = 1,
            impulses = mapOf(
                0 to intArrayOf(8_192),
                4_799 to intArrayOf(16_384),
                4_800 to intArrayOf(-32_768),
            ),
        )

        val seen = foldPcmIntoEnvelope(pcm, 0L, 1, sampleRate, peaks)

        assertEquals(48_000L, seen)
        assertEquals(0.25f, peaks[0], 0f)
        assertEquals(0.5f, peaks[9], 0f)
        assertEquals(1f, peaks[10], 0f)
        assertEquals(0f, peaks[11], 0f)
    }

    @Test
    fun stereoFoldAdvancesOncePerFrameSoLaterSoundStaysAtItsOwnTime() {
        // Regression of the JShell experiment in the source review: a stereo
        // impulse at 1 s must be interval 100 of 400, never 200, and never
        // collapsed into the last interval.
        val peaks = FloatArray(400)
        val pcm = pcmOf(
            frameCount = 192_000,
            channels = stereo,
            impulses = mapOf(48_000 to intArrayOf(-32_768, -32_768)),
        )

        foldPcmIntoEnvelope(pcm, 0L, stereo, sampleRate, peaks)

        assertEquals(1f, peaks[100], 0f)
        assertEquals(0f, peaks[200], 0f)
        assertEquals(0f, peaks[399], 0f)
    }

    @Test
    fun bothChannelMaximaBecomeOneIntervalPeak() {
        // Left 0.5 at frame 0, right full scale at frame 479: one interval.
        val pcm = pcmOf(
            frameCount = 960,
            channels = stereo,
            impulses = mapOf(0 to intArrayOf(16_384, 0), 479 to intArrayOf(0, -32_768)),
        )

        val peaks = foldAll(pcm, stereo, intervalCount = 2)

        assertEquals(1f, peaks[0], 0f)
        assertEquals(0f, peaks[1], 0f)
    }

    @Test
    fun leftOnlyAndRightOnlyImpulsesKeepTheirOwnTimes() {
        val pcm = pcmOf(
            frameCount = 192_000,
            channels = stereo,
            impulses = mapOf(
                48_000 to intArrayOf(16_384, 0),
                144_000 to intArrayOf(0, -32_768),
            ),
        )

        val peaks = foldAll(pcm, stereo, intervalCount = 400)

        assertEquals(0.5f, peaks[100], 0f)
        assertEquals(1f, peaks[300], 0f)
        assertEquals(0f, peaks[101], 0f)
        assertEquals(0f, peaks[301], 0f)
        assertEquals(0f, peaks[200], 0f)
    }

    @Test
    fun silenceIsAValidEnvelopeOfZeroPeaks() {
        val peaks = foldAll(ShortArray(48_000), channels = 1, intervalCount = 100)

        assertTrue(peaks.all { it == 0f })
    }

    @Test
    fun emptyInputKeepsTheFrameCounterAndThePeaks() {
        val peaks = FloatArray(3) { 0.1f }

        val frames = foldPcmIntoEnvelope(ShortArray(0), 7L, stereo, sampleRate, peaks)

        assertEquals(7L, frames)
        assertEquals(listOf(0.1f, 0.1f, 0.1f), peaks.toList())
    }

    @Test
    fun aChunkBoundaryMidIntervalDoesNotShiftTheClock() {
        // Frames 0..599 then 600..191_999: the 1 s impulse is still interval 100.
        val first = pcmOf(600, stereo, emptyMap())
        val second = pcmOf(
            frameCount = 191_400,
            channels = stereo,
            impulses = mapOf(48_000 - 600 to intArrayOf(0, -32_768)),
        )
        val peaks = FloatArray(400)

        val afterFirst = foldPcmIntoEnvelope(first, 0L, stereo, sampleRate, peaks)
        foldPcmIntoEnvelope(second, afterFirst, stereo, sampleRate, peaks)

        assertEquals(1f, peaks[100], 0f)
        assertEquals(0f, peaks[99], 0f)
    }

    @Test
    fun theFinalPartialIntervalIsRetained() {
        // 4.005 s at 48 kHz → 192,240 frames → 400 full intervals + 10 frames.
        val builder = WaveformEnvelopeBuilder(sampleRate)
        val pcm = pcmOf(
            frameCount = 192_240,
            channels = 1,
            impulses = mapOf(192_230 to intArrayOf(-32_768)),
        )

        builder.append(pcm, 1)
        val envelope = builder.build()

        assertEquals(401, envelope.intervalCount)
        assertEquals(1f, envelope.peaks[400], 0f)
        assertEquals(0f, envelope.peaks[399], 0f)
        // The declared duration covers the partial interval, so nothing is cut.
        assertEquals(4_010L, envelope.durationMs)
        assertEquals(10, envelope.intervalMs)
        assertEquals(4_010L, envelope.coveredMs)
    }

    @Test
    fun aMissingDurationIsRecoveredFromDecodedFrames() {
        val builder = WaveformEnvelopeBuilder(sampleRate)

        builder.append(pcmOf(96_000, stereo, mapOf(48_000 to intArrayOf(1_000, 0))), stereo)
        val envelope = builder.build(fallbackDurationMs = 0L)

        assertEquals(2_000L, envelope.durationMs)
        assertEquals(200, envelope.intervalCount)
    }

    @Test
    fun aRecordingBeyondTheBoundFailsInsteadOfGrowingWithoutLimit() {
        // A tiny bound stands in for 30 minutes: 2 intervals of 480 frames.
        val builder = WaveformEnvelopeBuilder(sampleRate = 48_000, maxIntervals = 2)

        builder.append(ShortArray(480 * stereo * 3), channels = stereo)

        assertTrue(builder.overflow)
        assertEquals(0, builder.build().peaks.size)
    }

    @Test
    fun growingEnvelopeKeepsEarlierPeaks() {
        // Growth past the first 2,048 intervals must copy, not drop, detail.
        val builder = WaveformEnvelopeBuilder(sampleRate = 48_000, maxIntervals = 6_000)
        builder.append(pcmOf(480 * 2_048, 1, mapOf(0 to intArrayOf(-32_768))), 1)
        builder.append(pcmOf(480 * 1_024, 1, mapOf(480 * 900 to intArrayOf(16_384))), 1)

        val envelope = builder.build()

        assertEquals(3_072, envelope.intervalCount)
        assertEquals(1f, envelope.peaks[0], 0f)
        assertEquals(0.5f, envelope.peaks[2_948], 0f)
    }

    @Test
    fun aTrailingSampleWithoutItsWholeFrameIsIgnored() {
        // A truncated stereo buffer: 5 samples are 2 frames plus one stray
        // sample; the clock must not advance for the stray.
        val peaks = FloatArray(1)
        val frames = foldPcmIntoEnvelope(
            pcm = shortArrayOf(-32_768, 0, 0, 0, 8_192),
            framesSeen = 0L,
            channels = stereo,
            sampleRate = sampleRate,
            peaks = peaks,
        )

        assertEquals(2L, frames)
        assertEquals(1f, peaks[0], 0f)
    }

    @Test
    fun everyFallbackReasonExplainsThatManualEditingStillWorks() {
        WaveformFailure.entries.forEach { failure ->
            val message = waveformFallbackMessage(failure)
            assertTrue(message.isNotBlank())
            assertTrue(message.contains("滑杆") || message.contains("时间"))
        }
    }
}
