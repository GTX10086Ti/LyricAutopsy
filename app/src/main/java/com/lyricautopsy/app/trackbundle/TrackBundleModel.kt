package com.lyricautopsy.app.trackbundle

import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.lyricimport.LrcParseResult

/** Metadata fields whose absence must stay visible instead of becoming invented text. */
enum class TrackMetadataField {
    TITLE,
    ARTIST,
    DURATION,
}

/**
 * Local-only audio metadata. Blank strings, negative durations and read failures
 * are normalized to null plus [missingFields] so callers cannot mistake them for
 * real values.
 */
data class AudioMetadata(
    val title: String?,
    val artist: String?,
    val durationMs: Long?,
    val readError: String? = null,
) {
    val missingFields: Set<TrackMetadataField>
        get() = linkedSetOf<TrackMetadataField>().apply {
            if (title.isNullOrBlank()) add(TrackMetadataField.TITLE)
            if (artist.isNullOrBlank()) add(TrackMetadataField.ARTIST)
            if (durationMs == null || durationMs < 0L) add(TrackMetadataField.DURATION)
        }

    companion object {
        fun from(title: String?, artist: String?, durationMs: Long?): AudioMetadata = AudioMetadata(
            title = title?.trim()?.takeIf { it.isNotEmpty() },
            artist = artist?.trim()?.takeIf { it.isNotEmpty() },
            durationMs = durationMs?.takeIf { it >= 0L },
        )

        fun missing(readError: String? = null): AudioMetadata = AudioMetadata(
            title = null,
            artist = null,
            durationMs = null,
            readError = readError,
        )
    }
}

/** Explicit read boundary; the Android implementation uses a content URI path. */
sealed interface AudioMetadataReadOutcome {
    data class Success(val metadata: AudioMetadata) : AudioMetadataReadOutcome
    data class Failure(val reason: String) : AudioMetadataReadOutcome
}

interface AudioMetadataReader {
    fun read(uriString: String): AudioMetadataReadOutcome
}

/** The media locator stays a URI string because the first release is SAF/local only. */
data class TrackMediaLocator(
    val uriString: String,
    val permissionState: AudioUriPermissionState,
) {
    companion object {
        fun from(draft: AudioImportDraft): TrackMediaLocator = TrackMediaLocator(
            uriString = draft.uriString,
            permissionState = draft.permissionState,
        )
    }
}

/** Raw lines are kept alongside parsed lines; later layers may normalize them separately. */
data class TrackLyrics(
    val fileName: String?,
    val parseResult: LrcParseResult,
    val rawLines: List<String> = parseResult.lines.map { it.rawLine },
)

/**
 * Standard import intermediate representation. It contains only read/normalized
 * data: no repository, no DAO and no database identity.
 */
data class TrackBundle(
    val draftId: String,
    val metadata: AudioMetadata,
    val mediaLocator: TrackMediaLocator,
    val lyrics: TrackLyrics,
    val sourceFingerprint: String,
) {
    val title: String? get() = metadata.title
    val artist: String? get() = metadata.artist
    val durationMs: Long? get() = metadata.durationMs
    val missingFields: Set<TrackMetadataField> get() = metadata.missingFields
    val rawLyricLines: List<String> get() = lyrics.rawLines
    val lyricLineCount: Int get() = lyrics.parseResult.lines.size
}
