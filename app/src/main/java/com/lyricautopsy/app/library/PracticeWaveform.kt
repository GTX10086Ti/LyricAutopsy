package com.lyricautopsy.app.library

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Ticket 11: a waveform is derived from the *selected* recording. The loader
 * runs off the UI thread and is cancellable, so relinking a source discards a
 * stale decode. Nothing here writes preferences, clips or lyric timings.
 */
sealed interface PracticeWaveformLoadResult {
    data class Ready(val peaks: FloatArray, val durationMs: Long) : PracticeWaveformLoadResult
    data class Failed(val failure: WaveformFailure) : PracticeWaveformLoadResult
}

fun interface PracticeWaveformLoader {
    suspend fun load(uri: String, bucketCount: Int): PracticeWaveformLoadResult
}

/** UI state; a fallback keeps the chosen layout and the manual controls. */
internal sealed interface PracticeWaveformState {
    data object Idle : PracticeWaveformState
    data object Loading : PracticeWaveformState
    data class Ready(val peaks: FloatArray, val durationMs: Long) : PracticeWaveformState
    data class Fallback(val message: String) : PracticeWaveformState
}

/**
 * Decodes real PCM amplitudes with MediaExtractor/MediaCodec. Only a fixed-size
 * peak array is retained, so long recordings never grow memory without bound.
 */
internal class AndroidPracticeWaveformLoader(
    private val context: Context,
) : PracticeWaveformLoader {

    override suspend fun load(
        uri: String,
        bucketCount: Int,
    ): PracticeWaveformLoadResult = withContext(Dispatchers.IO) {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            if (!currentCoroutineContext().isActive) {
                return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED)
            }
            val descriptor = context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")
                ?: return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.NO_SOURCE)
            descriptor.use { file ->
                extractor = MediaExtractor().apply {
                    setDataSource(file.fileDescriptor, 0L, file.statSize)
                }
                val me = extractor ?: return@withContext PracticeWaveformLoadResult.Failed(
                    WaveformFailure.DECODE_FAILED,
                )
                val trackIndex = (0 until me.trackCount).firstOrNull { index ->
                    me.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                        ?.startsWith("audio/") == true
                } ?: return@withContext PracticeWaveformLoadResult.Failed(
                    WaveformFailure.UNSUPPORTED,
                )
                val format = me.getTrackFormat(trackIndex)
                val mime = format.getString(MediaFormat.KEY_MIME)
                    ?: return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.UNSUPPORTED)
                val sampleRate = runCatching { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }
                    .getOrDefault(48_000)
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else {
                    0L
                }
                val totalFrames = if (durationUs > 0L && sampleRate > 0) {
                    durationUs * sampleRate.toLong() / 1_000_000L
                } else {
                    Long.MAX_VALUE / 4L
                }
                val peaks = FloatArray(WAVEFORM_BUCKET_COUNT.coerceAtMost(bucketCount))
                me.selectTrack(trackIndex)
                codec = MediaCodec.createDecoderByType(mime).apply {
                    configure(format, null, null, 0)
                    start()
                }
                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var framesSeen = 0L
                while (!sawOutputEos && currentCoroutineContext().isActive) {
                    if (!sawInputEos) {
                        val inputIndex = codec.dequeueInputBuffer(10_000L)
                        if (inputIndex >= 0) {
                            val input = codec.getInputBuffer(inputIndex)
                            if (input == null) {
                                sawInputEos = true
                            } else {
                                input.clear()
                                val size = me.readSampleData(input, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(
                                        inputIndex, 0, 0, 0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    sawInputEos = true
                                } else {
                                    codec.queueInputBuffer(
                                        inputIndex, 0, size, me.sampleTime, 0,
                                    )
                                    me.advance()
                                }
                            }
                        }
                    }
                    when (val outputIndex = codec.dequeueOutputBuffer(info, 10_000L)) {
                        in 0..Int.MAX_VALUE -> {
                            val output = codec.getOutputBuffer(outputIndex)
                            if (output != null && info.size >= 2 &&
                                info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                            ) {
                                output.position(info.offset)
                                output.limit(info.offset + info.size)
                                val chunk = ShortArray(info.size / 2)
                                output.asShortBuffer().get(chunk)
                                framesSeen = foldPcmIntoPeaks(
                                    pcm = chunk,
                                    peaks = peaks,
                                    totalFrames = totalFrames,
                                    framesSeen = framesSeen,
                                )
                            }
                            codec.releaseOutputBuffer(outputIndex, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                sawOutputEos = true
                            }
                        }
                        MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                        MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                        else -> Unit
                    }
                }
                if (!currentCoroutineContext().isActive) {
                    return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED)
                }
                if (framesSeen == 0L) {
                    return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED)
                }
                PracticeWaveformLoadResult.Ready(
                    peaks = peaks,
                    durationMs = durationUs / 1_000L,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED)
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
                Unit
            }
            try {
                codec?.release()
            } catch (_: Exception) {
                Unit
            }
            try {
                extractor?.release()
            } catch (_: Exception) {
                Unit
            }
        }
    }
}

/** Cancellation-safe timeout used at the call site; stale generations are dropped. */
internal suspend fun loadPracticeWaveform(
    loader: PracticeWaveformLoader,
    uri: String,
    bucketCount: Int,
): PracticeWaveformLoadResult = try {
    withTimeout(WAVEFORM_DECODE_TIMEOUT_MS) { loader.load(uri, bucketCount) }
} catch (_: TimeoutCancellationException) {
    PracticeWaveformLoadResult.Failed(WaveformFailure.TIMED_OUT)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED)
}

private const val WAVEFORM_DECODE_TIMEOUT_MS = 2_500L
