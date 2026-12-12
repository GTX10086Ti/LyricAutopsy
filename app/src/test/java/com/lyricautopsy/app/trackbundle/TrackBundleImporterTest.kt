package com.lyricautopsy.app.trackbundle

import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackBundleImporterTest {
    private class FakeAudioMetadataReader(
        private val outcome: AudioMetadataReadOutcome = AudioMetadataReadOutcome.Success(
            AudioMetadata(title = "Midnight Static", artist = "Paper Satellites", durationMs = 225_000L),
        ),
    ) : AudioMetadataReader {
        var lastUri: String? = null
            private set

        override fun read(uriString: String): AudioMetadataReadOutcome {
            lastUri = uriString
            return outcome
        }
    }

    @Test
    fun `reads metadata and preserves media locator and raw lyric lines`() {
        val reader = FakeAudioMetadataReader()
        val importer = TrackBundleImporter(reader)
        val audioDraft = audioDraft()
        val lrcResult = lrcResult()

        val bundle = importer.createBundle(audioDraft, "Midnight Static.lrc", lrcResult)

        assertEquals("content://provider/audio/17", reader.lastUri)
        assertEquals("Midnight Static", bundle.title)
        assertEquals("Paper Satellites", bundle.artist)
        assertEquals(225_000L, bundle.durationMs)
        assertEquals(audioDraft.uriString, bundle.mediaLocator.uriString)
        assertEquals(AudioUriPermissionState.Persisted, bundle.mediaLocator.permissionState)
        assertEquals(listOf("[00:03.00]Hello", "[00:05.00]World"), bundle.rawLyricLines)
        assertEquals(lrcResult.lines, bundle.lyrics.parseResult.lines)
        assertEquals("Midnight Static.lrc", bundle.lyrics.fileName)
        assertTrue(bundle.missingFields.isEmpty())
        assertNull(bundle.metadata.readError)
    }

    @Test
    fun `same inputs produce a stable draft id and fingerprint`() {
        val importer = TrackBundleImporter(FakeAudioMetadataReader())

        val first = importer.createBundle(audioDraft(), "Midnight Static.lrc", lrcResult())
        val second = importer.createBundle(audioDraft(), "Midnight Static.lrc", lrcResult())

        assertEquals(first, second)
        assertEquals(first.draftId, second.draftId)
        assertEquals(first.sourceFingerprint, second.sourceFingerprint)
        assertTrue(first.draftId.startsWith("track-bundle-"))
        assertEquals(64, first.sourceFingerprint.length)
    }

    @Test
    fun `different audio uri or lyrics produce different fingerprints`() {
        val fromAudio = TrackBundleFingerprint.calculate("content://provider/audio/1", listOf("[00:01.00]Hi"))
        val otherAudio = TrackBundleFingerprint.calculate("content://provider/audio/2", listOf("[00:01.00]Hi"))
        val otherLyrics = TrackBundleFingerprint.calculate("content://provider/audio/1", listOf("[00:02.00]Bye"))

        assertNotEquals(fromAudio, otherAudio)
        assertNotEquals(fromAudio, otherLyrics)
    }

    @Test
    fun `blank and negative metadata become explicit missing fields`() {
        val reader = FakeAudioMetadataReader(
            AudioMetadataReadOutcome.Success(
                AudioMetadata(title = "  ", artist = "", durationMs = -1L),
            ),
        )

        val bundle = TrackBundleImporter(reader).createBundle(audioDraft(), "lrc", lrcResult())

        assertEquals(
            setOf(TrackMetadataField.ARTIST, TrackMetadataField.DURATION),
            bundle.missingFields,
        )
        assertEquals("缺失字段：歌手、时长", bundle.toSummary().missingFields)
    }

    @Test
    fun `metadata read failure surfaces as explicit missing fields`() {
        val reader = FakeAudioMetadataReader(AudioMetadataReadOutcome.Failure("文件已移动"))

        val bundle = TrackBundleImporter(reader).createBundle(audioDraft(), "lrc", lrcResult())

        assertEquals(
            setOf(TrackMetadataField.ARTIST, TrackMetadataField.DURATION),
            bundle.missingFields,
        )
        assertTrue(bundle.metadata.readError!!.contains("文件已移动"))
        assertEquals("部分音频信息无法读取；歌曲仍可保存。", bundle.toSummary().metadataError)
    }

    @Test
    fun `LRC title and artist fill only missing audio metadata and beat the audio filename for title`() {
        val reader = FakeAudioMetadataReader(
            AudioMetadataReadOutcome.Success(AudioMetadata.from(null, "   ", 225_000L)),
        )
        val taggedLyrics = lrcResult().copy(title = "LRC Song", artist = "LRC Artist")

        val bundle = TrackBundleImporter(reader).createBundle(audioDraft(), "Different file.lrc", taggedLyrics)

        assertEquals("LRC Song", bundle.title)
        assertEquals("LRC Artist", bundle.artist)
        assertTrue(bundle.missingFields.isEmpty())
    }

    @Test
    fun `audio filename supplies title when audio and LRC title are missing`() {
        val reader = FakeAudioMetadataReader(
            AudioMetadataReadOutcome.Success(AudioMetadata.from("  ", null, 225_000L)),
        )

        val bundle = TrackBundleImporter(reader).createBundle(audioDraft(), "Lyrics.lrc", lrcResult())

        assertEquals("Midnight Static", bundle.title)
        assertNull(bundle.artist)
    }

    @Test
    fun `summary shows readable title artist duration and lyric line count`() {
        val bundle = TrackBundleImporter(FakeAudioMetadataReader())
            .createBundle(audioDraft(), "lrc", lrcResult())

        val summary = bundle.toSummary()

        assertEquals("标题：Midnight Static", summary.title)
        assertEquals("歌手：Paper Satellites", summary.artist)
        assertEquals("时长：3:45", summary.duration)
        assertEquals("歌词行数：2 行", summary.lyricLines)
        assertEquals("缺失字段：无", summary.missingFields)
        assertTrue(summary.draftId.startsWith("track-bundle-"))
        assertFalse(summary.draftId.contains("track-bundle-track-bundle"))
    }

    private fun audioDraft() = AudioImportDraft(
        uriString = "content://provider/audio/17",
        fileName = "Midnight Static.flac",
        permissionState = AudioUriPermissionState.Persisted,
    )

    private fun lrcResult() = LrcParseResult(
        lines = listOf(
            ParsedLyricLine(startTimeMs = 3_000L, text = "Hello", rawLine = "[00:03.00]Hello", lineNumber = 1),
            ParsedLyricLine(startTimeMs = 5_000L, text = "World", rawLine = "[00:05.00]World", lineNumber = 2),
        ),
    )
}
