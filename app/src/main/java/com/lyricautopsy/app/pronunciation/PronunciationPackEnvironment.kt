package com.lyricautopsy.app.pronunciation

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import com.lyricautopsy.app.library.isRawPcm
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

/** Result of making a picked archive readable without holding it in memory. */
sealed interface PronunciationPackArchiveLoad {
    data class Ready(
        val file: File,
        val displayName: String,
        val privateCopy: Boolean,
        val byteSize: Long,
    ) : PronunciationPackArchiveLoad

    data class Failed(
        val displayName: String?,
        val reason: String,
    ) : PronunciationPackArchiveLoad
}

/**
 * Android boundary for picking and reading a local pronunciation ZIP. Tests
 * supply a temp root and can replace the picker without touching SAF.
 */
interface PronunciationPackEnvironment {
    fun resolveDisplayName(uriString: String): String
    fun openArchive(uriString: String, maxBytes: Long): PronunciationPackArchiveLoad
    fun deletePrivateArchive(file: File)
    fun pronunciationRoot(): File
    fun cacheWorkRoot(): File
    fun usableBytes(root: File): Long
    fun audioProbe(): PronunciationAudioProbe
}

class AndroidPronunciationPackEnvironment(
    private val context: Context,
    private val rootDir: File = File(context.filesDir, "pronunciation"),
    private val workRootDir: File = File(context.cacheDir, "pronunciation-pack-work"),
    private val probe: PronunciationAudioProbe = AndroidPronunciationAudioProbe(),
) : PronunciationPackEnvironment {
    override fun resolveDisplayName(uriString: String): String {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") {
            return uri.path?.let { File(it).name }?.takeIf { it.isNotBlank() } ?: "未知文件名"
        }
        val cursor = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )
        }.getOrNull()
        return cursor?.use { result ->
            val column = result.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && result.moveToFirst()) {
                result.getString(column).takeIf { it.isNotBlank() }
            } else {
                null
            }
        } ?: uri.lastPathSegment?.takeIf { it.isNotBlank() } ?: "未知文件名"
    }

    override fun openArchive(uriString: String, maxBytes: Long): PronunciationPackArchiveLoad {
        val uri = Uri.parse(uriString)
        val displayName = resolveDisplayName(uriString)
        if (uri.scheme == "file") {
            val path = uri.path
            if (path.isNullOrEmpty()) {
                return PronunciationPackArchiveLoad.Failed(displayName, "无法打开所选压缩包，请重新选择。")
            }
            val file = File(path)
            if (!file.isFile) {
                return PronunciationPackArchiveLoad.Failed(displayName, "无法打开所选压缩包，请检查文件是否存在。")
            }
            if (!file.canRead()) {
                return PronunciationPackArchiveLoad.Failed(displayName, "没有读取该压缩包的权限，请重新选择。")
            }
            val size = file.length()
            if (size > maxBytes) {
                return PronunciationPackArchiveLoad.Failed(
                    displayName,
                    "压缩包超过大小上限（${formatByteSize(maxBytes)}）",
                )
            }
            return PronunciationPackArchiveLoad.Ready(
                file = file,
                displayName = displayName,
                privateCopy = false,
                byteSize = size,
            )
        }
        val stream = try {
            context.contentResolver.openInputStream(uri)
                ?: return PronunciationPackArchiveLoad.Failed(
                    displayName,
                    "无法打开所选压缩包，请检查文件是否存在或重新选择。",
                )
        } catch (_: SecurityException) {
            return PronunciationPackArchiveLoad.Failed(displayName, "没有读取该压缩包的权限，请重新选择。")
        } catch (_: IOException) {
            return PronunciationPackArchiveLoad.Failed(displayName, "无法打开所选压缩包，请检查文件是否存在或重新选择。")
        }
        val archiveDir = File(workRootDir, "archives").apply { mkdirs() }
        val target = File(archiveDir, "${UUID.randomUUID()}.zip")
        try {
            stream.use { input ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) {
                            target.delete()
                            return PronunciationPackArchiveLoad.Failed(
                                displayName,
                                "压缩包超过大小上限（${formatByteSize(maxBytes)}）",
                            )
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
        } catch (_: SecurityException) {
            target.delete()
            return PronunciationPackArchiveLoad.Failed(displayName, "没有读取该压缩包的权限，请重新选择。")
        } catch (exception: IOException) {
            target.delete()
            return PronunciationPackArchiveLoad.Failed(
                displayName,
                "读取压缩包失败：${exception.message ?: "I/O 错误"}",
            )
        }
        return PronunciationPackArchiveLoad.Ready(
            file = target,
            displayName = displayName,
            privateCopy = true,
            byteSize = target.length(),
        )
    }

    override fun deletePrivateArchive(file: File) {
        runCatching { file.delete() }
        runCatching {
            val parent = file.parentFile
            if (parent != null && parent.name == "archives" && parent.listFiles()?.isEmpty() == true) {
                parent.delete()
            }
        }
    }

    override fun pronunciationRoot(): File = rootDir.apply { mkdirs() }

    override fun cacheWorkRoot(): File = workRootDir.apply { mkdirs() }

    override fun usableBytes(root: File): Long =
        runCatching { root.usableSpace }.getOrDefault(0L)

    override fun audioProbe(): PronunciationAudioProbe = probe
}

/** MIME types offered for a standard pronunciation ZIP. */
object PronunciationPackMimeTypes {
    val ACCEPTED: List<String> = listOf(
        "application/zip",
        "application/x-zip-compressed",
        "application/x-zip",
        "application/octet-stream",
    )
}

data class PronunciationPackSelection(
    val uriString: String,
    val hasReadGrant: Boolean,
)

class OpenPronunciationPackDocument : ActivityResultContract<Unit, PronunciationPackSelection?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, PronunciationPackMimeTypes.ACCEPTED.toTypedArray())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): PronunciationPackSelection? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        val grant = intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        return PronunciationPackSelection(uri.toString(), grant)
    }
}

/** Injectable picker seam; production uses the SAF contract above. */
fun interface PronunciationPackPicker {
    fun pick(onResult: (PronunciationPackSelection?) -> Unit)
}

internal fun launchPronunciationPackPicker(
    registry: ActivityResultRegistry,
    key: String,
    handler: Handler,
    onResult: (PronunciationPackSelection?) -> Unit,
): Boolean {
    var launcher: ActivityResultLauncher<Unit>? = null
    return try {
        launcher = registry.register(key, OpenPronunciationPackDocument()) { result ->
            onResult(result)
            launcher?.let { registered -> handler.post { registered.unregister() } }
        }
        launcher.launch(Unit)
        true
    } catch (_: RuntimeException) {
        runCatching { launcher?.unregister() }
        false
    }
}

/**
 * Verifies that a file contains a real decodable audio track and returns its
 * duration. It never trusts a filename extension or MIME claim.
 */
class AndroidPronunciationAudioProbe : PronunciationAudioProbe {
    override fun probe(file: File): PronunciationAudioProbeResult {
        if (!file.isFile || file.length() <= 0L) {
            return PronunciationAudioProbeResult.Unplayable("音频文件为空")
        }
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        try {
            val mediaExtractor = MediaExtractor().also { extractor = it }
            mediaExtractor.setDataSource(file.absolutePath)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (index in 0 until mediaExtractor.trackCount) {
                val candidate = mediaExtractor.getTrackFormat(index)
                val mime = candidate.getString(MediaFormat.KEY_MIME)
                if (mime?.startsWith("audio/") == true) {
                    trackIndex = index
                    format = candidate
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                return PronunciationAudioProbeResult.Unplayable("没有音频轨道")
            }
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: return PronunciationAudioProbeResult.Unplayable("没有音频轨道")
            mediaExtractor.selectTrack(trackIndex)
            if (isRawPcm(mime)) {
                val capacity = maxOf(format.intOr(MediaFormat.KEY_MAX_INPUT_SIZE, 0), 64 * 1024)
                val buffer = ByteBuffer.allocateDirect(capacity)
                val size = mediaExtractor.readSampleData(buffer, 0)
                if (size <= 0) {
                    return PronunciationAudioProbeResult.Unplayable("没有可播放的音频内容")
                }
            } else {
                val decoder = try {
                    MediaCodec.createDecoderByType(mime)
                } catch (_: Exception) {
                    return PronunciationAudioProbeResult.Unplayable("不支持的音频编码：$mime")
                }
                codec = decoder
                decoder.configure(format, null, null, 0)
                decoder.start()
                val info = MediaCodec.BufferInfo()
                var inputEos = false
                var outputEos = false
                var decoded = false
                var attempts = 0
                val deadline = SystemClock.elapsedRealtime() + DECODE_TIMEOUT_MS
                while (!decoded && !outputEos && attempts < MAX_DECODE_ATTEMPTS &&
                    SystemClock.elapsedRealtime() < deadline
                ) {
                    attempts += 1
                    if (!inputEos) {
                        val inputIndex = decoder.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                        if (inputIndex >= 0) {
                            val input = decoder.getInputBuffer(inputIndex)
                            if (input == null) {
                                inputEos = true
                            } else {
                                input.clear()
                                val size = mediaExtractor.readSampleData(input, 0)
                                if (size < 0) {
                                    decoder.queueInputBuffer(
                                        inputIndex,
                                        0,
                                        0,
                                        0L,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    inputEos = true
                                } else {
                                    decoder.queueInputBuffer(
                                        inputIndex,
                                        0,
                                        size,
                                        mediaExtractor.sampleTime,
                                        0,
                                    )
                                    mediaExtractor.advance()
                                }
                            }
                        }
                    }
                    val outputIndex = decoder.dequeueOutputBuffer(info, DEQUEUE_TIMEOUT_US)
                    if (outputIndex >= 0) {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            decoded = true
                        }
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputEos = true
                        }
                    }
                }
                if (!decoded) {
                    return PronunciationAudioProbeResult.Unplayable("无法解码音频")
                }
            }
            val trackDurationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                runCatching { format.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
            } else {
                0L
            }
            var durationMs = trackDurationUs / 1_000L
            if (durationMs <= 0L) {
                durationMs = readDurationMsWithRetriever(file)
            }
            if (durationMs <= 0L) {
                return PronunciationAudioProbeResult.Unplayable("无法读取音频时长")
            }
            return PronunciationAudioProbeResult.Playable(durationMs)
        } catch (_: Exception) {
            return PronunciationAudioProbeResult.Unplayable("无法解码音频")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }

    private fun readDurationMsWithRetriever(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.trim()
                ?.toLongOrNull()
                ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    retriever.close()
                } else {
                    @Suppress("DEPRECATION")
                    retriever.release()
                }
            } catch (_: Exception) {
                Unit
            }
        }
    }

    private fun MediaFormat.intOr(key: String, fallback: Int): Int =
        if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(fallback) else fallback

    private companion object {
        const val DEQUEUE_TIMEOUT_US = 10_000L
        const val DECODE_TIMEOUT_MS = 5_000L
        const val MAX_DECODE_ATTEMPTS = 400
    }
}
