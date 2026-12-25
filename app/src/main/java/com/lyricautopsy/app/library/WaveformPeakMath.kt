package com.lyricautopsy.app.library

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Ticket 11 and ticket 20: a waveform is a disposable 10 ms envelope derived
 * from the selected recording's real PCM amplitudes. An envelope interval maps
 * to the song clock directly (`interval * intervalMs`), so peaks, handles and
 * the playhead share one time axis. These pure functions are the seams the
 * local decoder uses and the JVM tests observe; no peak is ever invented.
 */

/** One envelope interval. Four minutes of audio yields 24,000 intervals. */
internal const val WAVEFORM_INTERVAL_MS = 10

/**
 * Memory bound: 30 minutes at 10 ms per interval is 180,000 floats (720 kB),
 * far below any recording that still fits a practice passage. A longer
 * recording fails with [WaveformFailure.TOO_LONG] instead of allocating
 * without bound.
 */
internal const val WAVEFORM_MAX_INTERVALS = 180_000

/** First capacity of a growing envelope; doubles up to the bound (20 s here). */
private const val WAVEFORM_INITIAL_INTERVALS = 2_048

/**
 * Ticket 01: display columns are independent of the envelope. This still caps
 * one drawing pass, but is raised so a wide canvas is no longer clamped at the
 * old 600-column limit.
 */
internal const val WAVEFORM_MAX_COLUMNS = 1_200

/**
 * A whole-recording amplitude envelope: the largest absolute sample across
 * channels in each [intervalMs] interval, normalized to 0..1. The final
 * partial interval is retained, so `intervalCount * intervalMs` is the
 * recording's rounded-up duration.
 */
class WaveformEnvelope(
    val peaks: FloatArray,
    val intervalMs: Int,
    val durationMs: Long,
) {
    val intervalCount: Int get() = peaks.size

    /** Start of the interval on the song clock, in milliseconds. */
    fun intervalStartMs(interval: Int): Long = interval.toLong() * intervalMs

    /** End of the covered audio on the song clock, in milliseconds. */
    val coveredMs: Long get() = intervalCount.toLong() * intervalMs
}

/** Frames in one envelope interval (10 ms) at the given sample rate. */
internal fun waveformFramesPerInterval(sampleRate: Int): Int =
    (sampleRate / (1_000 / WAVEFORM_INTERVAL_MS)).coerceAtLeast(1)

/** Intervals needed for [frames], keeping the final partial one. */
internal fun waveformIntervalCount(frames: Long, framesPerInterval: Int): Int {
    if (frames <= 0L || framesPerInterval <= 0) return 0
    val intervals = (frames + framesPerInterval - 1L) / framesPerInterval
    return intervals.coerceAtMost(WAVEFORM_MAX_INTERVALS.toLong()).toInt()
}

/**
 * Streaming fold for decoded PCM chunks: one call per audio frame (not per
 * sample), taking the largest absolute channel value, so a stereo frame moves
 * the clock exactly once. Frames past the last interval are counted but not
 * folded; the caller detects that through [WaveformEnvelopeBuilder] and fails
 * rather than drawing a truncated waveform.
 *
 * Returns the updated absolute frame counter.
 */
internal fun foldPcmIntoEnvelope(
    pcm: ShortArray,
    framesSeen: Long,
    channels: Int,
    sampleRate: Int,
    peaks: FloatArray,
): Long {
    if (channels <= 0) return framesSeen
    val frames = pcm.size / channels
    if (frames == 0) return framesSeen
    val framesPerInterval = waveformFramesPerInterval(sampleRate).toLong()
    var frame = framesSeen
    for (frameOffset in 0 until frames) {
        val sampleOffset = frameOffset * channels
        var magnitude = 0
        for (channel in 0 until channels) {
            val value = abs(pcm[sampleOffset + channel].toInt())
            if (value > magnitude) magnitude = value
        }
        val interval = frame / framesPerInterval
        if (interval < peaks.size) {
            val peak = magnitude / 32_768f
            if (peak > peaks[interval.toInt()]) peaks[interval.toInt()] = peak
        }
        frame++
    }
    return frame
}

/**
 * Grows a [WaveformEnvelope] while decoding, doubling up to
 * [WAVEFORM_MAX_INTERVALS]. [overflow] reports a recording too long for the
 * bound so the caller can fail with a clear reason instead of truncating.
 */
internal class WaveformEnvelopeBuilder(
    private val sampleRate: Int,
    private val maxIntervals: Int = WAVEFORM_MAX_INTERVALS,
) {
    private var peaks = FloatArray(
        WAVEFORM_INITIAL_INTERVALS.coerceAtMost(maxIntervals).coerceAtLeast(1),
    )
    private var capacity = peaks.size
    var frameCount: Long = 0L
        private set
    var overflow: Boolean = false
        private set

    val intervalCount: Int
        get() = waveformIntervalCount(frameCount, waveformFramesPerInterval(sampleRate))

    fun append(pcm: ShortArray, channels: Int) {
        if (overflow || pcm.isEmpty()) return
        val chunkFrames = pcm.size / channels.coerceAtLeast(1)
        if (chunkFrames <= 0) return
        val needed = waveformIntervalCount(
            frameCount + chunkFrames,
            waveformFramesPerInterval(sampleRate),
        )
        if (needed > maxIntervals) {
            overflow = true
            return
        }
        if (needed > capacity) {
            var next = capacity
            while (next < needed) next = (next * 2).coerceAtMost(maxIntervals)
            peaks = peaks.copyOf(next)
            capacity = next
        }
        frameCount = foldPcmIntoEnvelope(
            pcm = pcm,
            framesSeen = frameCount,
            channels = channels,
            sampleRate = sampleRate,
            peaks = peaks,
        )
    }

    /**
     * Trims to the intervals actually written. A missing duration is recovered
     * from decoded frames and the sample rate; [fallbackDurationMs] only covers
     * a frame count that produced no audio at all.
     */
    fun build(fallbackDurationMs: Long = 0L): WaveformEnvelope {
        val intervals = intervalCount
        val trimmed = if (intervals == peaks.size) peaks else peaks.copyOf(intervals)
        val decodedMs = if (sampleRate > 0) {
            frameCount * 1_000L / sampleRate
        } else {
            0L
        }
        val coveredMs = intervals.toLong() * WAVEFORM_INTERVAL_MS
        val durationMs = maxOf(
            decodedMs,
            coveredMs,
            if (decodedMs <= 0L && intervals > 0) fallbackDurationMs else 0L,
        )
        return WaveformEnvelope(
            peaks = trimmed,
            intervalMs = WAVEFORM_INTERVAL_MS,
            durationMs = durationMs,
        )
    }
}

/** Half-open interval range covering a visible time window. */
internal data class WaveformSlice(
    val fromInterval: Int,
    val endIntervalExclusive: Int,
) {
    val count: Int get() = endIntervalExclusive - fromInterval
}

/**
 * Slices a half-open time window: the first interval is rounded down, the
 * exclusive end up, and both are clamped to the audio that exists. The result
 * always holds at least one interval when the envelope is not empty.
 */
internal fun sliceIntervals(
    intervalCount: Int,
    intervalMs: Int,
    windowStartMs: Double,
    windowEndMs: Double,
): WaveformSlice {
    require(intervalMs > 0) { "intervalMs must be positive" }
    if (intervalCount <= 0) return WaveformSlice(0, 0)
    val start = floor(windowStartMs / intervalMs).toLong()
    val end = ceil(windowEndMs / intervalMs).toLong()
    var from = start.coerceIn(0L, intervalCount - 1L).toInt()
    var endExclusive = end.coerceIn(0L, intervalCount.toLong()).toInt()
    if (endExclusive <= from) endExclusive = from + 1
    return WaveformSlice(from, endExclusive)
}

/** Convenience overload for an envelope. */
internal fun sliceIntervals(
    envelope: WaveformEnvelope,
    windowStartMs: Double,
    windowEndMs: Double,
): WaveformSlice = sliceIntervals(
    intervalCount = envelope.intervalCount,
    intervalMs = envelope.intervalMs,
    windowStartMs = windowStartMs,
    windowEndMs = windowEndMs,
)

/**
 * Projects the visible window straight onto display columns: each column owns
 * the same share of the window that [waveformTimeToX] gives it, so a peak and
 * a handle at the same timestamp land on the same pixel. Audio outside the
 * envelope (a window with surrounding context) stays silent.
 */
internal fun projectWaveformColumns(
    envelope: WaveformEnvelope,
    windowStartMs: Double,
    windowEndMs: Double,
    columnCount: Int,
): FloatArray {
    require(columnCount > 0) { "columnCount must be positive" }
    val columns = FloatArray(columnCount)
    if (envelope.peaks.isEmpty()) return columns
    val span = (windowEndMs - windowStartMs).coerceAtLeast(1.0)
    val intervalMs = envelope.intervalMs.toDouble()
    val slice = sliceIntervals(envelope, windowStartMs, windowEndMs)
    val audioStartMs = 0.0
    val audioEndMs = envelope.coveredMs.toDouble()
    for (column in 0 until columnCount) {
        val columnStart = windowStartMs + span * column / columnCount
        val columnEnd = windowStartMs + span * (column + 1) / columnCount
        if (columnEnd <= audioStartMs || columnStart >= audioEndMs) continue
        val from = floor(columnStart / intervalMs).toInt()
            .coerceIn(slice.fromInterval, slice.endIntervalExclusive - 1)
        val end = ceil(columnEnd / intervalMs).toInt()
            .coerceIn(from + 1, slice.endIntervalExclusive)
        var peak = 0f
        for (interval in from until end) {
            if (envelope.peaks[interval] > peak) peak = envelope.peaks[interval]
        }
        columns[column] = peak
    }
    return columns
}

/**
 * The one time-to-pixel mapping: peaks, handles and the playhead all call this
 * with the same song-clock window and the same canvas width.
 */
internal fun waveformTimeToX(
    timeMs: Double,
    windowStartMs: Double,
    windowEndMs: Double,
    widthPx: Float,
): Float {
    val span = (windowEndMs - windowStartMs).coerceAtLeast(1.0)
    return ((timeMs - windowStartMs) / span * widthPx).toFloat().coerceIn(0f, widthPx)
}

/**
 * Ticket 01: pure drawing geometry consumed by the waveform canvas. A column
 * pitch of 2 dp with a 1 dp bar keeps every bar strictly narrower than its
 * column, so neighbouring bars leave a visible gap at every editor width. The
 * track is thinner than a bar and the canvas grows into the agreed 64–72 dp
 * range; the amplitude scale keeps using the canvas height.
 */
internal fun waveformColumnPitchDp(): Float = 2f

internal fun waveformBarWidthDp(): Float = waveformColumnPitchDp() / 2f

internal fun waveformTrackThicknessDp(): Float = waveformBarWidthDp() / 2f

internal fun waveformCanvasHeightDp(): Float = 68f

/**
 * Column count for a drawing pass: follows the canvas width at [columnWidthPx]
 * (the column pitch), keeps at least one column and never exceeds
 * [WAVEFORM_MAX_COLUMNS].
 */
internal fun waveformColumnCount(widthPx: Float, columnWidthPx: Float): Int =
    (widthPx / columnWidthPx.coerceAtLeast(1f)).toInt().coerceIn(1, WAVEFORM_MAX_COLUMNS)

/** Why a recording could not supply a waveform; shown with a local fallback. */
enum class WaveformFailure {
    NO_SOURCE,
    /**
     * Ticket 22 / P11: the recording exists in the library but cannot be
     * opened right now — a revoked grant or a missing document. Prepared peaks
     * must not be shown for it.
     */
    ACCESS_REVOKED,
    DECODE_FAILED,
    TIMED_OUT,
    UNSUPPORTED,
    UNSUPPORTED_ENCODING,
    NO_AUDIO,
    TOO_LONG,
    UNUSABLE_DURATION,
}

/** The chosen layout stays selected; only the visual detail is unavailable. */
internal fun waveformFallbackMessage(failure: WaveformFailure): String = when (failure) {
    WaveformFailure.NO_SOURCE -> "暂无可读取的录音，波形不可用；滑杆、时间输入和播放仍可使用。"
    WaveformFailure.ACCESS_REVOKED ->
        "录音读取权限已失效或文件暂时不可用，波形已隐藏；滑杆、时间输入、片段和播放仍可使用。"
    WaveformFailure.DECODE_FAILED -> "录音波形解码失败；滑杆、时间输入和播放仍可使用。"
    WaveformFailure.TIMED_OUT -> "波形解码较慢，已暂用普通滑杆；时间输入和播放仍可使用。"
    WaveformFailure.UNSUPPORTED -> "该录音格式无法生成波形；滑杆、时间输入和播放仍可使用。"
    WaveformFailure.UNSUPPORTED_ENCODING ->
        "该录音不是 16 位 PCM，无法生成波形；滑杆、时间输入和播放仍可使用。"
    WaveformFailure.NO_AUDIO -> "录音中没有可用的音频采样，波形不可用；滑杆、时间输入和播放仍可使用。"
    WaveformFailure.TOO_LONG ->
        "录音超过 30 分钟，超出波形上限，未能生成波形；滑杆、时间输入和播放仍可使用。"
    WaveformFailure.UNUSABLE_DURATION ->
        "无法确定录音时长，波形不可用；滑杆、时间输入和播放仍可使用。"
}
