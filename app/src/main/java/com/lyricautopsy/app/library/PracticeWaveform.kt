package com.lyricautopsy.app.library

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Ticket 11 and ticket 20: a waveform is derived from the *selected* recording.
 * The loader runs off the UI thread and is cancellable, so relinking a source
 * discards a stale decode. Nothing here writes preferences, clips or lyric
 * timings.
 *
 * One decode produces a whole-recording 10 ms [WaveformEnvelope]; the editor
 * slices it per visible window, so a short late passage keeps its detail.
 */
sealed interface PracticeWaveformLoadResult {
    data class Ready(val envelope: WaveformEnvelope) : PracticeWaveformLoadResult
    data class Failed(val failure: WaveformFailure) : PracticeWaveformLoadResult
}

fun interface PracticeWaveformLoader {
    suspend fun load(uri: String): PracticeWaveformLoadResult
}

/**
 * UI state; a fallback keeps the chosen layout and the manual controls.
 *
 * Ticket 21: [Loading] carries its continued phase, so a decode that is simply
 * slow is still a loading state. Only [Fallback] ends the waiting.
 */
internal sealed interface PracticeWaveformState {
    data object Idle : PracticeWaveformState
    data class Loading(val continued: Boolean = false) : PracticeWaveformState
    data class Ready(val envelope: WaveformEnvelope) : PracticeWaveformState
    data class Fallback(val message: String) : PracticeWaveformState
}

/**
 * Decodes real PCM amplitudes with MediaExtractor/MediaCodec. Only the bounded
 * 10 ms envelope is retained, so long recordings never grow memory without
 * bound.
 *
 * The output format is read from the decoder (`INFO_OUTPUT_FORMAT_CHANGED`),
 * including channel count, sample rate and PCM encoding. Buffers are read in
 * native byte order. Raw PCM (`audio/raw`, e.g. WAV) cannot be sent through a
 * decoder, so those extractor samples are folded directly.
 */
internal class AndroidPracticeWaveformLoader(
    private val context: Context,
) : PracticeWaveformLoader {

    override suspend fun load(uri: String): PracticeWaveformLoadResult = withContext(Dispatchers.IO) {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            if (!currentCoroutineContext().isActive) {
                return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED)
            }
            val descriptor = context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")
                ?: return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.NO_SOURCE)
            descriptor.use { file ->
                val me = MediaExtractor().also { extractor = it }
                me.setDataSource(file.fileDescriptor, 0L, file.statSize)
                val trackIndex = (0 until me.trackCount).firstOrNull { index ->
                    me.getTrackFormat(index).getString(MediaFormat.KEY_MIME)
                        ?.startsWith("audio/") == true
                } ?: return@withContext PracticeWaveformLoadResult.Failed(
                    WaveformFailure.UNSUPPORTED,
                )
                val trackFormat = me.getTrackFormat(trackIndex)
                val mime = trackFormat.getString(MediaFormat.KEY_MIME)
                    ?: return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.UNSUPPORTED)
                val metadataDurationMs = trackFormat.longOr(MediaFormat.KEY_DURATION) / 1_000L
                me.selectTrack(trackIndex)

                // The decoded output, not the container, decides these values.
                // They start from the track format and are replaced by the
                // engine's output format before the first buffer is folded.
                var outputSampleRate = trackFormat.intOr(MediaFormat.KEY_SAMPLE_RATE, 0)
                var outputChannels = trackFormat.intOr(MediaFormat.KEY_CHANNEL_COUNT, 0)
                var outputEncoding = trackFormat.intOr(
                    MediaFormat.KEY_PCM_ENCODING,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                var builder: WaveformEnvelopeBuilder? = null
                var encodingFailure: WaveformFailure? = null
                var sawPcmBytes = false

                fun sink(): WaveformEnvelopeBuilder? {
                    builder?.let { return it }
                    if (encodingFailure != null) return null
                    if (outputSampleRate <= 0 || outputChannels <= 0) return null
                    if (outputEncoding != AudioFormat.ENCODING_PCM_16BIT) {
                        encodingFailure = WaveformFailure.UNSUPPORTED_ENCODING
                        return null
                    }
                    return WaveformEnvelopeBuilder(outputSampleRate).also { builder = it }
                }

                fun consume(buffer: ByteBuffer, size: Int) {
                    if (size < 2) return
                    sawPcmBytes = true
                    val target = sink() ?: return
                    val byteCount = size - (size % 2)
                    buffer.order(ByteOrder.nativeOrder())
                    val shorts = ShortArray(byteCount / 2)
                    buffer.asShortBuffer().get(shorts)
                    target.append(shorts, outputChannels)
                }

                if (isRawPcm(mime)) {
                    val capacity = maxOf(
                        trackFormat.intOr(MediaFormat.KEY_MAX_INPUT_SIZE, 0),
                        RAW_SAMPLE_BUFFER_BYTES,
                    )
                    val input = ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder())
                    while (currentCoroutineContext().isActive) {
                        input.clear()
                        val size = me.readSampleData(input, 0)
                        if (size < 0) break
                        input.position(0)
                        input.limit(size)
                        consume(input, size)
                        if (builder?.overflow == true) break
                        me.advance()
                    }
                } else {
                    codec = MediaCodec.createDecoderByType(mime).apply {
                        configure(trackFormat, null, null, 0)
                        start()
                    }
                    val decoder = codec
                        ?: return@withContext PracticeWaveformLoadResult.Failed(
                            WaveformFailure.DECODE_FAILED,
                        )
                    val info = MediaCodec.BufferInfo()
                    var sawInputEos = false
                    var sawOutputEos = false
                    while (!sawOutputEos && currentCoroutineContext().isActive &&
                        builder?.overflow != true
                    ) {
                        if (!sawInputEos) {
                            val inputIndex = decoder.dequeueInputBuffer(10_000L)
                            if (inputIndex >= 0) {
                                val input = decoder.getInputBuffer(inputIndex)
                                if (input == null) {
                                    sawInputEos = true
                                } else {
                                    input.clear()
                                    val size = me.readSampleData(input, 0)
                                    if (size < 0) {
                                        decoder.queueInputBuffer(
                                            inputIndex, 0, 0, 0L,
                                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                        )
                                        sawInputEos = true
                                    } else {
                                        decoder.queueInputBuffer(
                                            inputIndex, 0, size, me.sampleTime, 0,
                                        )
                                        me.advance()
                                    }
                                }
                            }
                        }
                        when (val outputIndex = decoder.dequeueOutputBuffer(info, 10_000L)) {
                            MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                // Only the first format counts: every later
                                // buffer must be folded with the same channel
                                // count it was decoded with.
                                if (builder == null && encodingFailure == null) {
                                    val outputFormat = decoder.outputFormat
                                    outputSampleRate = outputFormat.intOr(
                                        MediaFormat.KEY_SAMPLE_RATE,
                                        outputSampleRate,
                                    )
                                    outputChannels = outputFormat.intOr(
                                        MediaFormat.KEY_CHANNEL_COUNT,
                                        outputChannels,
                                    )
                                    outputEncoding = outputFormat.intOr(
                                        MediaFormat.KEY_PCM_ENCODING,
                                        outputEncoding,
                                    )
                                }
                            }
                            in 0..Int.MAX_VALUE -> {
                                val output = decoder.getOutputBuffer(outputIndex)
                                if (output != null && info.size >= 2 &&
                                    info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                                ) {
                                    output.position(info.offset)
                                    output.limit(info.offset + info.size)
                                    consume(output, info.size)
                                }
                                decoder.releaseOutputBuffer(outputIndex, false)
                                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                    sawOutputEos = true
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                if (!currentCoroutineContext().isActive) {
                    return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED)
                }
                encodingFailure?.let {
                    return@withContext PracticeWaveformLoadResult.Failed(it)
                }
                val envelopeBuilder = builder
                    ?: return@withContext PracticeWaveformLoadResult.Failed(
                        if (sawPcmBytes) WaveformFailure.UNUSABLE_DURATION
                        else WaveformFailure.NO_AUDIO,
                    )
                if (envelopeBuilder.overflow) {
                    return@withContext PracticeWaveformLoadResult.Failed(WaveformFailure.TOO_LONG)
                }
                if (envelopeBuilder.frameCount <= 0L) {
                    // Genuine silence still has frames; no frames means no audio.
                    return@withContext PracticeWaveformLoadResult.Failed(
                        WaveformFailure.NO_AUDIO,
                    )
                }
                val envelope = envelopeBuilder.build(fallbackDurationMs = metadataDurationMs)
                if (envelope.peaks.isEmpty() || envelope.durationMs <= 0L) {
                    return@withContext PracticeWaveformLoadResult.Failed(
                        WaveformFailure.UNUSABLE_DURATION,
                    )
                }
                PracticeWaveformLoadResult.Ready(envelope)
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

/** Container mimes whose samples are already PCM and must bypass the codec. */
internal fun isRawPcm(mime: String?): Boolean = when (mime) {
    "audio/raw", "audio/pcm", "audio/x-pcm", "audio/wav", "audio/x-wav" -> true
    else -> false
}

private fun MediaFormat.intOr(key: String, fallback: Int): Int =
    if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(fallback) else fallback

private fun MediaFormat.longOr(key: String): Long =
    if (containsKey(key)) runCatching { getLong(key) }.getOrDefault(0L) else 0L

/** A whole raw sample must fit one read; WAV chunks are far smaller. */
private const val RAW_SAMPLE_BUFFER_BYTES = 1 shl 20

/**
 * Ticket 21: waiting is not failing.
 *
 * [WAVEFORM_CONTINUED_LOADING_MS] of waiting only reports through
 * [onContinuedLoading] that the decode is still running; the decode itself
 * keeps going and may still deliver usable peaks. [WAVEFORM_STALLED_TIMEOUT_MS]
 * is the separate, much later bound: a decoder that never completes is
 * cancelled (so its codec and extractor are released) and reported as
 * [WaveformFailure.TIMED_OUT]. A failure keeps its own reason, and cancelling
 * the caller — a layout switch or a relinked recording — is never reported as a
 * failure, so a superseded decode cannot answer for the current one.
 */
internal suspend fun loadPracticeWaveform(
    loader: PracticeWaveformLoader,
    uri: String,
    onContinuedLoading: () -> Unit = {},
): PracticeWaveformLoadResult = try {
    withTimeout(WAVEFORM_STALLED_TIMEOUT_MS) {
        coroutineScope {
            val notice = launch {
                delay(WAVEFORM_CONTINUED_LOADING_MS)
                onContinuedLoading()
            }
            try {
                loader.load(uri)
            } finally {
                // The notice dies with the wait, in both directions: a result
                // that arrived first must not be overwritten by "still loading".
                notice.cancel()
            }
        }
    }
} catch (_: TimeoutCancellationException) {
    PracticeWaveformLoadResult.Failed(WaveformFailure.TIMED_OUT)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED)
}

/** Ticket 21: after this long the editor says the waveform is still coming. */
internal const val WAVEFORM_CONTINUED_LOADING_MS = 2_500L

/**
 * Ticket 21: the stalled bound, deliberately separate from the notice above.
 *
 * A whole-recording 10 ms envelope for a four-minute song decodes in a few
 * seconds, so 30 s is 12× the notice threshold and far beyond any progressing
 * decode; it exists only to stop a wedged MediaCodec/MediaExtractor, release
 * its native resources and explain the fallback.
 */
internal const val WAVEFORM_STALLED_TIMEOUT_MS = 30_000L
