package com.lyricautopsy.app.library

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Ticket 20: shared fixtures for waveform UI fakes and real PCM decoding.
 * Envelopes here come from the same pure math the decoder uses, and WAV files
 * are written as genuine RIFF/PCM16 so the device path is exercised for real.
 */

/** A flat envelope used by UI fakes that only need "some peaks". */
internal fun flatEnvelope(
    amplitude: Float = 0.25f,
    durationMs: Long = 18_000L,
): WaveformEnvelope {
    val intervals = (durationMs / WAVEFORM_INTERVAL_MS).toInt().coerceAtLeast(1)
    return WaveformEnvelope(
        peaks = FloatArray(intervals) { amplitude },
        intervalMs = WAVEFORM_INTERVAL_MS,
        durationMs = intervals.toLong() * WAVEFORM_INTERVAL_MS,
    )
}

/**
 * Builds an envelope by folding synthetic PCM, so a fixture's peaks follow the
 * decoder's arithmetic rather than a hand-written array.
 */
internal fun envelopeOf(
    pcm: ShortArray,
    channels: Int,
    sampleRate: Int = TEST_SAMPLE_RATE,
): WaveformEnvelope = WaveformEnvelopeBuilder(sampleRate)
    .apply { append(pcm, channels) }
    .build()

/** Mono/stereo PCM with impulses at [impulses]: frame index to per-channel amplitude. */
internal fun pcmWithImpulses(
    frameCount: Int,
    channels: Int,
    impulses: Map<Int, IntArray>,
): ShortArray {
    val pcm = ShortArray(frameCount * channels)
    impulses.forEach { (frame, amplitudes) ->
        for (channel in 0 until channels) {
            pcm[frame * channels + channel] = amplitudes[channel].toShort()
        }
    }
    return pcm
}

internal const val TEST_SAMPLE_RATE = 48_000
internal const val TEST_WAV_SECONDS = 4

/**
 * Writes a real 16-bit PCM WAV file. [impulses] maps a frame index to the
 * amplitude written on every channel that is not zero.
 */
internal fun writeWavFixture(
    file: File,
    frameCount: Int,
    channels: Int,
    sampleRate: Int = TEST_SAMPLE_RATE,
    impulses: Map<Int, IntArray> = emptyMap(),
): File {
    val pcm = pcmWithImpulses(frameCount, channels, impulses)
    val dataBytes = pcm.size * 2
    val buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
    buffer.putInt(36 + dataBytes)
    buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
    buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
    buffer.putInt(16)
    buffer.putShort(1) // PCM
    buffer.putShort(channels.toShort())
    buffer.putInt(sampleRate)
    buffer.putInt(sampleRate * channels * 2)
    buffer.putShort((channels * 2).toShort())
    buffer.putShort(16)
    buffer.put("data".toByteArray(Charsets.US_ASCII))
    buffer.putInt(dataBytes)
    pcm.forEach { buffer.putShort(it) }
    file.writeBytes(buffer.array())
    return file
}
