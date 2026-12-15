package com.lyricautopsy.app.audioimport

import javax.inject.Inject
import com.lyricautopsy.app.library.SongDisplayName

internal const val PERSIST_PERMISSION_RECOVERY_MESSAGE =
    "无法保存音频读取权限。请从「内部存储」中的 Download 文件夹重新选择歌曲音频。"

/** MIME types offered to SAF. MP3, FLAC and other common local audio files stay local-only. */
object AudioImportMimeTypes {
    val ACCEPTED: List<String> = listOf(
        "audio/*",
        "audio/mpeg",
        "audio/mp3",
        "audio/flac",
        "audio/x-flac",
        "application/x-flac",
        "audio/aac",
        "audio/mp4",
        "audio/x-m4a",
        "audio/ogg",
        "audio/wav",
        "audio/x-wav",
        "audio/3gpp",
        "audio/amr",
    )

    fun isAccepted(mimeType: String): Boolean =
        mimeType.trim().lowercase().let { type ->
            type.startsWith("audio/") || type in setOf("application/ogg", "application/x-flac")
        }

    fun hasAudioExtension(fileName: String): Boolean = fileName.substringAfterLast('.', "")
        .lowercase() in setOf("mp3", "flac", "m4a", "mp4", "aac", "ogg", "opus", "wav", "3gp", "amr", "aiff", "aif", "wma")
}

/** The grant flags returned by SAF, kept separate from Android types for testability. */
data class UriGrantSnapshot(
    val hasReadPermission: Boolean,
    val canPersistReadPermission: Boolean,
)

sealed interface AudioUriPermissionState {
    data object Persisted : AudioUriPermissionState
    data object NotPersistable : AudioUriPermissionState
    data class Error(val message: String) : AudioUriPermissionState
}

data class AudioImportDraft(
    val uriString: String,
    val fileName: String,
    val permissionState: AudioUriPermissionState,
    /** Best-effort duration used by the guided import's file summary; null stays "未知时长". */
    val durationMs: Long? = null,
) {
    val canProceedToLyrics: Boolean
        get() = permissionState is AudioUriPermissionState.Persisted ||
            permissionState is AudioUriPermissionState.NotPersistable
}

/** Android platform calls used by [AudioImportDraftFactory], replaced by fakes in unit tests. */
interface AudioImportEnvironment {
    fun resolveDisplayName(uriString: String): String
    fun resolveMimeType(uriString: String): String? = null
    fun canRead(uriString: String): Boolean = true
    fun containsAudioTrack(uriString: String): Boolean = true
    fun resolveDurationMs(uriString: String): Long? = null
    fun persistReadPermission(uriString: String)
    fun hasPersistedReadPermission(uriString: String): Boolean
}

/** Turns an SAF result into a user-visible draft without hiding permission failures. */
class AudioImportDraftFactory @Inject constructor(
    private val environment: AudioImportEnvironment,
) {
    fun resolveDisplayName(uriString: String): String? = try {
        SongDisplayName.audioFileNameOrNull(environment.resolveDisplayName(uriString))
    } catch (_: RuntimeException) {
        null
    }

    fun createDraft(uriString: String, grant: UriGrantSnapshot): AudioImportDraft {
        val displayName = resolveDisplayName(uriString) ?: "未知文件名"

        val mimeType = try {
            environment.resolveMimeType(uriString)
        } catch (_: RuntimeException) {
            null
        }
        val trimmedMime = mimeType?.trim().orEmpty()
        val mimeIsGeneric = trimmedMime.isEmpty() ||
            trimmedMime.equals("application/octet-stream", true) ||
            trimmedMime.equals("binary/octet-stream", true) ||
            trimmedMime == "*/*"
        // Generic or missing MIME labels must not block a file whose actual
        // stream opens and decodes; known non-audio MIME types still reject before
        // probing. The stream checks below are the real gate.
        if (!mimeIsGeneric && !AudioImportMimeTypes.isAccepted(trimmedMime)) {
            return AudioImportDraft(uriString, displayName, AudioUriPermissionState.Error("所选文件不是可识别的音频文件，请重新选择音频。"))
        }

        if (!grant.hasReadPermission) {
            return AudioImportDraft(
                uriString = uriString,
                fileName = displayName,
                permissionState = AudioUriPermissionState.Error("系统未授予该文件的读取权限。"),
            )
        }

        val readable = try {
            environment.canRead(uriString)
        } catch (_: RuntimeException) {
            false
        }
        if (!readable) {
            return AudioImportDraft(uriString, displayName, AudioUriPermissionState.Error("无法读取所选音频，请检查文件权限或重新选择。"))
        }
        val hasAudioTrack = try {
            environment.containsAudioTrack(uriString)
        } catch (_: RuntimeException) {
            false
        }
        if (!hasAudioTrack) {
            return AudioImportDraft(uriString, displayName, AudioUriPermissionState.Error("所选文件没有可播放的音频内容，请重新选择音频文件。"))
        }

        val durationMs = try {
            environment.resolveDurationMs(uriString)?.takeIf { it > 0L }
        } catch (_: RuntimeException) {
            null
        }
        val state = try {
            environment.persistReadPermission(uriString)
            if (environment.hasPersistedReadPermission(uriString)) {
                AudioUriPermissionState.Persisted
            } else {
                AudioUriPermissionState.Error("系统未确认已保存的读取权限。")
            }
        } catch (exception: SecurityException) {
            if (!grant.canPersistReadPermission) {
                AudioUriPermissionState.NotPersistable
            } else {
                AudioUriPermissionState.Error(
                    PERSIST_PERMISSION_RECOVERY_MESSAGE,
                )
            }
        } catch (_: RuntimeException) {
            AudioUriPermissionState.Error(
                PERSIST_PERMISSION_RECOVERY_MESSAGE,
            )
        }

        return AudioImportDraft(uriString, displayName, state, durationMs)
    }
}
