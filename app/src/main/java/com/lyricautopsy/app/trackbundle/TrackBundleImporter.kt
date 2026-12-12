package com.lyricautopsy.app.trackbundle

import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.library.SongDisplayName
import javax.inject.Inject

/** Common Track Importer contract: read and combine only, never persist. */
interface TrackImporter {
    fun createBundle(
        audioDraft: AudioImportDraft,
        lrcFileName: String?,
        lrcResult: LrcParseResult,
    ): TrackBundle
}

/** Combines an audio draft, read metadata and an LRC parse result into a stable bundle. */
class TrackBundleImporter @Inject constructor(
    private val metadataReader: AudioMetadataReader,
) : TrackImporter {
    override fun createBundle(
        audioDraft: AudioImportDraft,
        lrcFileName: String?,
        lrcResult: LrcParseResult,
    ): TrackBundle {
        val metadata = readMetadata(audioDraft.uriString)
        val rawLines = lrcResult.lines.map { it.rawLine }
        val fingerprint = TrackBundleFingerprint.calculate(audioDraft.uriString, rawLines)

        return TrackBundle(
            draftId = "track-bundle-$fingerprint",
            metadata = metadata.copy(
                title = SongDisplayName.titleOrNull(metadata.title, lrcResult.title, audioDraft.fileName),
                artist = SongDisplayName.artistOrNull(metadata.artist, lrcResult.artist),
            ),
            mediaLocator = TrackMediaLocator.from(audioDraft),
            lyrics = TrackLyrics(
                fileName = lrcFileName,
                parseResult = lrcResult,
                rawLines = rawLines,
            ),
            sourceFingerprint = fingerprint,
        )
    }

    private fun readMetadata(uriString: String): AudioMetadata = try {
        when (val outcome = metadataReader.read(uriString)) {
            is AudioMetadataReadOutcome.Success -> normalize(outcome.metadata)
            is AudioMetadataReadOutcome.Failure -> AudioMetadata.missing(outcome.reason)
        }
    } catch (exception: RuntimeException) {
        AudioMetadata.missing("无法读取音频元数据：${exception.message ?: "未知错误"}")
    }

    private fun normalize(metadata: AudioMetadata): AudioMetadata = AudioMetadata.from(
        title = metadata.title,
        artist = metadata.artist,
        durationMs = metadata.durationMs,
    ).copy(readError = metadata.readError)
}
