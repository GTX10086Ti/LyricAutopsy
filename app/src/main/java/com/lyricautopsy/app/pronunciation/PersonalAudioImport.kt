package com.lyricautopsy.app.pronunciation

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import com.lyricautopsy.app.audioimport.AudioImportMimeTypes
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

data class PersonalAudioImportRejection(
    val displayName: String,
    val reason: String,
)

data class PersonalAudioImportAccepted(
    val recordingUuid: String,
    val relativePath: String,
    val label: String,
    val contentSha256: String,
    val byteSize: Long,
    val durationMs: Long,
)

sealed interface PersonalAudioImportItem {
    data class Accepted(val file: PersonalAudioImportAccepted) : PersonalAudioImportItem
    data class Rejected(val rejection: PersonalAudioImportRejection) : PersonalAudioImportItem
}

/**
 * Ticket 21: stream a picked URI into private storage, probe decodability, preserve
 * the source encoding in the destination filename, and never delete the learner file.
 */
class PersonalAudioImport(
    private val context: Context,
    private val environment: PronunciationPackEnvironment,
    private val maxBytes: Long = StandardPronunciationZipLimits.DEFAULT.maxSingleAudioBytes,
) {
    fun importUri(uriString: String, displayName: String): PersonalAudioImportItem {
        val uri = Uri.parse(uriString)
        val mimeType = resolveMimeType(uri)
        val trimmedMime = mimeType?.trim().orEmpty()
        val mimeIsGeneric = trimmedMime.isEmpty() ||
            trimmedMime.equals("application/octet-stream", true) ||
            trimmedMime == "*/*"
        if (!mimeIsGeneric && !AudioImportMimeTypes.isAccepted(trimmedMime)) {
            return PersonalAudioImportItem.Rejected(
                PersonalAudioImportRejection(displayName, "所选文件不是可识别的音频文件"),
            )
        }
        val root = environment.pronunciationRoot()
        val stagingRoot = File(environment.cacheWorkRoot(), "personal-import").apply { mkdirs() }
        val staging = File(stagingRoot, "${java.util.UUID.randomUUID()}.tmp")
        return try {
            val digest = copyUri(uri, staging)
            if (digest.byteSize <= 0L) {
                return PersonalAudioImportItem.Rejected(
                    PersonalAudioImportRejection(displayName, "音频文件为空"),
                )
            }
            if (digest.byteSize > maxBytes) {
                return PersonalAudioImportItem.Rejected(
                    PersonalAudioImportRejection(
                        displayName,
                        "文件超过大小上限（${formatByteSize(maxBytes)}）",
                    ),
                )
            }
            when (val probe = environment.audioProbe().probe(staging)) {
                is PronunciationAudioProbeResult.Unplayable -> {
                    PersonalAudioImportItem.Rejected(
                        PersonalAudioImportRejection(displayName, probe.reason),
                    )
                }
                is PronunciationAudioProbeResult.Playable -> {
                    val ext = extensionFor(displayName, mimeType, staging)
                    val recordingUuid = java.util.UUID.randomUUID().toString()
                    val relativePath = "personal/$recordingUuid.$ext"
                    val managed = File(root, relativePath)
                    managed.parentFile?.mkdirs()
                    if (!staging.renameTo(managed)) {
                        staging.copyTo(managed, overwrite = true)
                        staging.delete()
                    }
                    val label = defaultLabel(displayName)
                    PersonalAudioImportItem.Accepted(
                        PersonalAudioImportAccepted(
                            recordingUuid = recordingUuid,
                            relativePath = relativePath,
                            label = label,
                            contentSha256 = digest.sha256,
                            byteSize = digest.byteSize,
                            durationMs = probe.durationMs,
                        ),
                    )
                }
            }
        } catch (_: SecurityException) {
            PersonalAudioImportItem.Rejected(
                PersonalAudioImportRejection(displayName, "没有读取该文件的权限，请重新选择"),
            )
        } catch (exception: IOException) {
            PersonalAudioImportItem.Rejected(
                PersonalAudioImportRejection(
                    displayName,
                    "读取音频失败：${exception.message ?: "I/O 错误"}",
                ),
            )
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    private fun copyUri(uri: Uri, destination: File): StreamDigest {
        val input = if (uri.scheme == "file") {
            val path = uri.path
            if (path.isNullOrEmpty()) throw IOException("无法打开所选文件")
            val file = File(path)
            if (!file.isFile) throw IOException("无法打开所选文件")
            file.inputStream()
        } else {
            context.contentResolver.openInputStream(uri)
                ?: throw IOException("无法打开所选文件")
        }
        val sha = MessageDigest.getInstance("SHA-256")
        var total = 0L
        input.use { stream ->
            FileOutputStream(destination).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) throw IOException("文件过大")
                    sha.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                }
            }
        }
        return StreamDigest(
            sha256 = sha.digest().joinToString("") { "%02x".format(it) },
            byteSize = total,
        )
    }

    private fun resolveMimeType(uri: Uri): String? =
        context.contentResolver.getType(uri)
            ?: MimeTypeMap.getFileExtensionFromUrl(uri.toString())
                ?.takeIf { it.isNotBlank() }
                ?.let { ext -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) }

    private fun extensionFor(displayName: String, mimeType: String?, @Suppress("UNUSED_PARAMETER") staged: File): String {
        val fromName = displayName.substringAfterLast('.', "").lowercase()
        if (fromName in EXTENSIONS) return fromName
        val fromMime = mimeType?.substringAfter('/')?.lowercase()
        if (fromMime in EXTENSIONS) return fromMime!!
        return when (fromMime) {
            "mpeg", "mp3" -> "mp3"
            "mp4", "x-m4a" -> "m4a"
            "x-flac", "flac" -> "flac"
            "x-wav", "wav" -> "wav"
            else -> "mp3"
        }
    }

    private fun defaultLabel(displayName: String): String {
        val base = displayName.substringAfterLast('/').substringAfterLast('\\')
        val dot = base.lastIndexOf('.')
        return if (dot > 0) base.substring(0, dot) else base.ifBlank { "个人录音" }
    }

    private data class StreamDigest(val sha256: String, val byteSize: Long)

    private companion object {
        val EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "3gp", "amr")
    }
}