package com.lyricautopsy.app.pronunciation

import android.media.MediaCodec
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 21: record which personal-audio formats decode on this device. WAV and
 * MP3 fixtures must probe playable; optional codecs are reported, not assumed.
 */
@RunWith(AndroidJUnit4::class)
class PersonalAudioFormatProbeDeviceTest {
    private val probe = AndroidPronunciationAudioProbe()

    @Test
    fun mp3AndWavFixturesDecode() {
        val mp3 = writeFixture("probe.mp3", PronunciationPackFixtures.mp3Bytes())
        val wav = writeFixture("probe.wav", PronunciationPackFixtures.wavBytes())
        assertTrue(probe.probe(mp3) is PronunciationAudioProbeResult.Playable)
        assertTrue(probe.probe(wav) is PronunciationAudioProbeResult.Playable)
        mp3.delete()
        wav.delete()
    }

    @Test
    fun garbageBytesAreRejectedAsUndecodable() {
        val fake = writeFixture("not-audio.mp3", byteArrayOf(0, 1, 2, 3, 4))
        assertTrue(probe.probe(fake) is PronunciationAudioProbeResult.Unplayable)
        fake.delete()
    }

    @Test
    fun recordOptionalCodecAvailabilityOnDevice() {
        val formats = listOf(
            "audio/mp4a-latm" to "m4a/aac",
            "audio/opus" to "ogg/opus",
            "audio/vorbis" to "ogg/vorbis",
            "audio/flac" to "flac",
        )
        val report = buildString {
            append("ticket21-format-matrix: ")
            formats.forEach { (mime, label) ->
                val decoder = runCatching { MediaCodec.createDecoderByType(mime) }.getOrNull()
                runCatching { decoder?.release() }
                append(label)
                append('=')
                append(if (decoder != null) "decoder" else "no-decoder")
                append(';')
            }
        }
        Log.i(TAG, report)
        assertTrue(report.contains("m4a/aac="))
    }

    private fun writeFixture(name: String, bytes: ByteArray): File {
        val dir = File(System.getProperty("java.io.tmpdir") ?: "/data/local/tmp")
        return File(dir, "la-t21-$name").apply { writeBytes(bytes) }
    }

    private companion object {
        const val TAG = "PersonalAudioFormatProbe"
    }
}