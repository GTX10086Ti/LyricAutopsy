package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ticket 11: waveform peaks come from real PCM amplitudes. These are the pure
 * math seams behind the local decoder; bar counts and drawing stay private to
 * the composable, but the mapping from samples to amplitudes has a known answer.
 */
class WaveformPeakMathTest {

    @Test
    fun peakOfEachBucketIsTheLargestAbsoluteAmplitude() {
        // 16-bit PCM: silence, quarter scale, full negative scale, silence.
        val samples = shortArrayOf(0, 8_192, -32_768, 0)

        val peaks = computeWaveformPeaks(samples, bucketCount = 2)

        // Independent worked values: max(0, 8192)/32768 = 0.25;
        // max(32768, 0)/32768 = 1.0.
        assertEquals(2, peaks.size)
        assertEquals(0.25f, peaks[0], 0f)
        assertEquals(1f, peaks[1], 0f)
    }

    @Test
    fun silentRecordingHasNoAmplitudeAndSilentBucketsStayZero() {
        val peaks = computeWaveformPeaks(shortArrayOf(0, 0, 0, 0), bucketCount = 3)

        assertEquals(floatArrayOf(0f, 0f, 0f).toList(), peaks.toList())
    }

    @Test
    fun moreBucketsThanSamplesLeaveUnusedBucketsSilent() {
        val peaks = computeWaveformPeaks(shortArrayOf(16_384), bucketCount = 4)

        assertEquals(0.5f, peaks[0], 0f)
        assertEquals(0f, peaks[1], 0f)
        assertEquals(0f, peaks[2], 0f)
        assertEquals(0f, peaks[3], 0f)
    }

    @Test
    fun streamingFoldAssignsSamplesToTheSameBucketsAsBatchPeaks() {
        val samples = shortArrayOf(0, 16_384, -32_768, 0)
        val batch = computeWaveformPeaks(samples, bucketCount = 2)
        val streamed = FloatArray(2)

        val frames = foldPcmIntoPeaks(
            pcm = samples,
            peaks = streamed,
            totalFrames = samples.size.toLong(),
            framesSeen = 0L,
        )

        assertEquals(samples.size.toLong(), frames)
        assertEquals(batch.toList(), streamed.toList())
    }

    @Test
    fun streamingFoldContinuesFromThePreviousChunkWithoutAFrameGap() {
        val peaks = FloatArray(2)
        val first = foldPcmIntoPeaks(
            shortArrayOf(0, 16_384), peaks, totalFrames = 4L, framesSeen = 0L,
        )
        val second = foldPcmIntoPeaks(
            shortArrayOf(-32_768, 0), peaks, totalFrames = 4L, framesSeen = first,
        )

        assertEquals(4L, second)
        assertEquals(0.5f, peaks[0], 0f)
        assertEquals(1f, peaks[1], 0f)
    }

    @Test
    fun everyFallbackReasonExplainsThatManualEditingStillWorks() {
        WaveformFailure.entries.forEach { failure ->
            val message = waveformFallbackMessage(failure)
            assertEquals(true, message.contains("滑杆") || message.contains("时间"))
            assertEquals(true, message.isNotBlank())
        }
    }
}
