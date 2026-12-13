package com.lyricautopsy.app.library

import kotlin.math.abs

/**
 * Ticket 11: a waveform is disposable, derived from the selected recording's
 * real PCM amplitudes. These pure functions are the seams the local decoder
 * uses and the JVM tests observe; no peak is ever invented at random.
 */
internal const val WAVEFORM_BUCKET_COUNT = 512

/** Largest absolute 16-bit amplitude in each equally sized bucket, 0..1. */
internal fun computeWaveformPeaks(samples: ShortArray, bucketCount: Int): FloatArray {
    require(bucketCount > 0) { "bucketCount must be positive" }
    val peaks = FloatArray(bucketCount)
    if (samples.isEmpty()) return peaks
    for (index in samples.indices) {
        val bucket = (index.toLong() * bucketCount / samples.size)
            .toInt()
            .coerceIn(0, bucketCount - 1)
        val magnitude = abs(samples[index].toInt()) / 32_768f
        if (magnitude > peaks[bucket]) peaks[bucket] = magnitude
    }
    return peaks
}

/**
 * Streaming variant for decoded chunks: the decoder never retains the whole
 * recording, it folds each chunk into a fixed-size peak array keyed by the
 * frame's position in the track. Returns the updated frame counter.
 */
internal fun foldPcmIntoPeaks(
    pcm: ShortArray,
    peaks: FloatArray,
    totalFrames: Long,
    framesSeen: Long,
): Long {
    if (peaks.isEmpty()) return framesSeen + pcm.size.toLong()
    var frame = framesSeen
    for (sample in pcm) {
        val bucket = if (totalFrames > 0L) {
            (frame * peaks.size.toLong() / totalFrames)
                .toInt()
                .coerceIn(0, peaks.lastIndex)
        } else {
            0
        }
        val magnitude = abs(sample.toInt()) / 32_768f
        if (magnitude > peaks[bucket]) peaks[bucket] = magnitude
        frame++
    }
    return frame
}

/** Why a recording could not supply a waveform; shown with a local fallback. */
enum class WaveformFailure {
    NO_SOURCE,
    DECODE_FAILED,
    TIMED_OUT,
    UNSUPPORTED,
}

/** The chosen layout stays selected; only the visual detail is unavailable. */
internal fun waveformFallbackMessage(failure: WaveformFailure): String = when (failure) {
    WaveformFailure.NO_SOURCE -> "暂无可读取的录音，波形不可用；滑杆、时间输入和播放仍可使用。"
    WaveformFailure.DECODE_FAILED -> "录音波形解码失败；滑杆、时间输入和播放仍可使用。"
    WaveformFailure.TIMED_OUT -> "波形解码较慢，已暂用普通滑杆；时间输入和播放仍可使用。"
    WaveformFailure.UNSUPPORTED -> "该录音格式无法生成波形；滑杆、时间输入和播放仍可使用。"
}
