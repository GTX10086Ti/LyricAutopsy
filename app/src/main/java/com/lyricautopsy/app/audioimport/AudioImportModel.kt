package com.lyricautopsy.app.audioimport

import javax.inject.Inject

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
        ACCEPTED.any { it.equals(mimeType.trim(), ignoreCase = true) }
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
) {
    val canProceedToLyrics: Boolean
        get() = permissionState is AudioUriPermissionState.Persisted ||
            permissionState is AudioUriPermissionState.NotPersistable
}

/** Android platform calls used by [AudioImportDraftFactory], replaced by fakes in unit tests. */
interface AudioImportEnvironment {
    fun resolveDisplayName(uriString: String): String
    fun persistReadPermission(uriString: String)
    fun hasPersistedReadPermission(uriString: String): Boolean
}

/** Turns an SAF result into a user-visible draft without hiding permission failures. */
class AudioImportDraftFactory @Inject constructor(
    private val environment: AudioImportEnvironment,
) {
    fun createDraft(uriString: String, grant: UriGrantSnapshot): AudioImportDraft {
        val displayName = try {
            environment.resolveDisplayName(uriString)
        } catch (_: RuntimeException) {
            "未知文件名"
        }

        if (!grant.hasReadPermission) {
            return AudioImportDraft(
                uriString = uriString,
                fileName = displayName,
                permissionState = AudioUriPermissionState.Error("系统未授予该文件的读取权限。"),
            )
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
                    "无法持久保存读取权限：${exception.message ?: "系统拒绝"}",
                )
            }
        } catch (exception: RuntimeException) {
            AudioUriPermissionState.Error(
                "无法持久保存读取权限：${exception.message ?: "未知错误"}",
            )
        }

        return AudioImportDraft(
            uriString = uriString,
            fileName = displayName,
            permissionState = state,
        )
    }
}
