package com.lyricautopsy.app.migration

import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject

private const val KIBIBYTE = 1024L
private const val MEBIBYTE = 1024L * 1024L

/** A short human-readable size, so the estimate can say "约 2.0 MB". */
private fun humanBytes(bytes: Long): String = when {
    bytes >= MEBIBYTE -> String.format(Locale.US, "%.1f MB", bytes / MEBIBYTE.toDouble())
    bytes >= KIBIBYTE -> String.format(Locale.US, "%.1f KB", bytes / KIBIBYTE.toDouble())
    else -> "$bytes B"
}

/**
 * What an audio-inclusive (or metadata-only) export will cost, in learner terms.
 *
 * [candidateCount] is every stored media source, [fileCount] the sources whose
 * size is known, [totalBytes] their sum and [unknownSizeCount] the rest. The
 * estimate never opens a file: it is built from provider metadata so the warning
 * can be shown before the user decides.
 */
data class MigrationAudioEstimate(
    val copiesAudio: Boolean,
    val candidateCount: Int,
    val fileCount: Int,
    val totalBytes: Long,
    val unknownSizeCount: Int,
) {
    /**
     * The sentence shown next to the two export choices.
     *
     * AC3 asks for a *visible* size; the UI is T16.9, so the text lives here and
     * is proven by a unit test. A metadata-only export states plainly that no
     * audio is copied instead of showing a misleading "0 B".
     */
    fun describe(): String = if (!copiesAudio) {
        "仅导出元数据：不会复制音频文件（库中有 $candidateCount 个音频来源），" +
            "导入后需要重新关联（relink）音频。"
    } else {
        buildString {
            append("连同音频导出：$fileCount 个文件，约 ${humanBytes(totalBytes)}。")
            if (unknownSizeCount > 0) {
                append("另有 $unknownSizeCount 个音频未获取到大小，实际体积可能更大。")
            }
            append("音频以独立文件打包，导入后仍需按来源重新关联（relink）。")
        }
    }
}

/** One file that really is inside the archive, tied back to its library source. */
data class IncludedAudio(
    val trackUuid: String,
    val locator: String,
    val entryName: String,
    val sha256: String,
    val byteSize: Long,
)

/**
 * Result of [MigrationAudioPackager.collect]: the `audioFiles` records, the
 * files that must be copied into the archive, and the actual size of those
 * files. [estimate] describes what the package *will* contain, so a caller can
 * show the pre-flight estimate with [MigrationAudioPackager.estimate] and the
 * outcome here.
 */
data class MigrationAudioCollection(
    val entries: List<ExportedAudioFile>,
    val included: List<IncludedAudio>,
    val estimate: MigrationAudioEstimate,
)

/** A file changed or vanished between [MigrationAudioPackager.collect] and the copy. */
class MigrationAudioCopyException(reason: String) : Exception(reason)

/**
 * Builds the audio part of a migration package.
 *
 * Two modes, kept strictly apart so AC1 cannot regress:
 * - [MigrationMediaPolicy.METADATA_ONLY] never calls the reader at all: no
 *   size query, no open, no hash. The section is the empty array.
 * - [MigrationMediaPolicy.WITH_AUDIO] hashes every source once, records the
 *   sources it could not read, and names every archive entry from the **track
 *   UUID plus an extension whitelist** — never from the provider's display name,
 *   which may contain `/` or `..` and would let a package escape the archive
 *   directory.
 */
class MigrationAudioPackager @Inject constructor(
    private val source: MigrationAudioExportSource,
    private val reader: MigrationAudioReader,
) {
    /**
     * A size estimate without copying anything.
     *
     * METADATA_ONLY returns zero files and touches no file; WITH_AUDIO asks only
     * for provider sizes. An unknown or negative size is counted as unknown
     * rather than guessed, so the warning can say "可能更大".
     */
    suspend fun estimate(policy: MigrationMediaPolicy): MigrationAudioEstimate {
        val candidates = source.candidates()
        if (policy == MigrationMediaPolicy.METADATA_ONLY) {
            return MigrationAudioEstimate(
                copiesAudio = false,
                candidateCount = candidates.size,
                fileCount = 0,
                totalBytes = 0L,
                unknownSizeCount = 0,
            )
        }
        var fileCount = 0
        var totalBytes = 0L
        var unknownSizeCount = 0
        for (candidate in candidates) {
            val size = reader.byteSize(candidate.locator)
            if (size == null || size < 0L) {
                unknownSizeCount++
            } else {
                fileCount++
                totalBytes += size
            }
        }
        return MigrationAudioEstimate(
            copiesAudio = true,
            candidateCount = candidates.size,
            fileCount = fileCount,
            totalBytes = totalBytes,
            unknownSizeCount = unknownSizeCount,
        )
    }

    /**
     * Reads every candidate once and produces the section records.
     *
     * A source that no longer opens is MISSING, an unreadable or empty one is
     * UNCOPYABLE, and both are recorded with a Chinese reason; the remaining
     * files are still included, because losing one song's audio must not lose
     * the backup. Nothing here holds more than one file's bytes: the stream is
     * hashed while it flows, so memory stays flat even for a large library.
     */
    suspend fun collect(
        policy: MigrationMediaPolicy,
        onProgress: (label: String, completed: Int, total: Int) -> Unit = { _, _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): MigrationAudioCollection {
        fun checkCancelled() {
            if (isCancelled()) throw MigrationExportCancelled()
        }

        checkCancelled()
        val candidates = source.candidates()
        if (policy == MigrationMediaPolicy.METADATA_ONLY) {
            return MigrationAudioCollection(
                entries = emptyList(),
                included = emptyList(),
                estimate = MigrationAudioEstimate(
                    copiesAudio = false,
                    candidateCount = candidates.size,
                    fileCount = 0,
                    totalBytes = 0L,
                    unknownSizeCount = 0,
                ),
            )
        }

        val entries = mutableListOf<ExportedAudioFile>()
        val included = mutableListOf<IncludedAudio>()
        val usesPerTrack = mutableMapOf<String, Int>()
        for ((index, candidate) in candidates.withIndex()) {
            checkCancelled()
            onProgress("正在检查音频文件", index + 1, candidates.size)
            val locator = MigrationTrackExport.exportedLocator(candidate.locator)
            val displayName = reader.displayName(candidate.locator)
            val stream = try {
                reader.open(candidate.locator)
            } catch (failure: IOException) {
                entries += skipped(
                    candidate = candidate,
                    locator = locator,
                    displayName = displayName,
                    status = MigrationAudioExport.UNCOPYABLE,
                    reason = "无法读取音频文件（${failure.message ?: "未知错误"}），" +
                        "未打包；请检查文件权限后重试",
                )
                continue
            }
            if (stream == null) {
                entries += skipped(
                    candidate = candidate,
                    locator = locator,
                    displayName = displayName,
                    status = MigrationAudioExport.MISSING,
                    reason = "音频文件已不存在或无法访问，未打包；导入后需要重新关联（relink）音频",
                )
                continue
            }

            val read = digestOf(stream, isCancelled)
            if (read.size <= 0L) {
                entries += skipped(
                    candidate = candidate,
                    locator = locator,
                    displayName = displayName,
                    status = MigrationAudioExport.UNCOPYABLE,
                    reason = "音频文件为 0 字节，未打包；请检查文件是否完整",
                )
                continue
            }

            val entryName = entryName(
                trackUuid = candidate.trackExternalUuid,
                extension = extensionFor(displayName, candidate.locator),
                usesPerTrack = usesPerTrack,
            )
            entries += ExportedAudioFile(
                trackUuid = candidate.trackExternalUuid,
                sourceLocator = locator,
                sourceKind = candidate.sourceKind,
                originalFileName = displayName,
                entryName = entryName,
                byteSize = read.size,
                sha256 = read.sha256,
                status = MigrationAudioExport.INCLUDED,
                reason = null,
            )
            included += IncludedAudio(
                trackUuid = candidate.trackExternalUuid,
                locator = candidate.locator,
                entryName = entryName,
                sha256 = read.sha256,
                byteSize = read.size,
            )
        }

        checkCancelled()
        onProgress("音频检查完成", candidates.size, candidates.size)
        val sortedIncluded = included.sortedWith(compareBy({ it.trackUuid }, { it.entryName }))
        return MigrationAudioCollection(
            entries = entries,
            included = sortedIncluded,
            estimate = MigrationAudioEstimate(
                copiesAudio = true,
                candidateCount = candidates.size,
                fileCount = sortedIncluded.size,
                totalBytes = sortedIncluded.sumOf { it.byteSize },
                unknownSizeCount = 0,
            ),
        )
    }

    /**
     * Re-reads every included file and hands one **complete** file at a time to
     * [sink], which writes it as one archive entry.
     *
     * The bytes are read again instead of being remembered from [collect], both
     * to keep memory flat and because the file may have changed in between: the
     * digest and length are compared with the recorded ones, and any difference
     * aborts with [MigrationAudioCopyException] (T16.9 deletes the half-written
     * archive and offers a retry) rather than writing an entry the section would
     * mis-describe.
     */
    suspend fun copyIncluded(
        collection: MigrationAudioCollection,
        sink: (entryName: String, bytes: ByteArray) -> Unit,
        onProgress: (copied: Long, total: Long) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ) {
        val total = collection.included.sumOf { it.byteSize }
        var copied = 0L
        for (file in collection.included) {
            if (isCancelled()) throw MigrationExportCancelled()
            val stream = try {
                reader.open(file.locator)
            } catch (failure: IOException) {
                throw MigrationAudioCopyException(
                    "复制音频时无法读取 ${file.entryName}（${failure.message ?: "未知错误"}），" +
                        "请检查文件权限后重试",
                )
            } ?: throw MigrationAudioCopyException(
                "复制音频时文件已不存在：${file.entryName}，请重新关联音频后重试",
            )
            val bytes = stream.use { it.readBytes() }
            val digest = hexOf(MessageDigest.getInstance("SHA-256").digest(bytes))
            if (bytes.size.toLong() != file.byteSize || digest != file.sha256) {
                throw MigrationAudioCopyException(
                    "音频文件在导出过程中发生了变化：${file.entryName}，" +
                        "已重新读取的字节数与导出时不符，请重试导出",
                )
            }
            sink(file.entryName, bytes)
            copied += bytes.size
            onProgress(copied, total)
            if (isCancelled()) throw MigrationExportCancelled()
        }
    }

    private fun skipped(
        candidate: ExportedAudioCandidate,
        locator: ExportedLocator,
        displayName: String?,
        status: String,
        reason: String,
    ): ExportedAudioFile = ExportedAudioFile(
        trackUuid = candidate.trackExternalUuid,
        sourceLocator = locator,
        sourceKind = candidate.sourceKind,
        originalFileName = displayName,
        entryName = null,
        byteSize = 0L,
        sha256 = null,
        status = status,
        reason = reason,
    )

    /**
     * `audio/<trackUuid>.<ext>`, with `-2`, `-3`, … for further sources of the
     * same track. A counter keeps the name reproducible: it follows the
     * candidate order, not a random id or a timestamp.
     */
    private fun entryName(
        trackUuid: String,
        extension: String,
        usesPerTrack: MutableMap<String, Int>,
    ): String {
        val use = (usesPerTrack[trackUuid] ?: 0) + 1
        usesPerTrack[trackUuid] = use
        val suffix = if (use == 1) "" else "-$use"
        return "${MigrationAudioExport.ENTRY_DIRECTORY}$trackUuid$suffix.$extension"
    }

    /** Display name first, then the locator's own last segment, then `bin`. */
    private fun extensionFor(displayName: String?, locator: String): String =
        extensionOf(displayName)
            ?: extensionOf(locator.substringBefore('?').substringBefore('#').substringAfterLast('/'))
            ?: DEFAULT_EXTENSION

    private fun extensionOf(name: String?): String? = name
        ?.substringAfterLast('.', "")
        ?.lowercase(Locale.US)
        ?.takeIf { it.isNotEmpty() && it in AUDIO_EXTENSIONS }

    private data class DigestRead(val size: Long, val sha256: String)

    private fun digestOf(stream: InputStream, isCancelled: () -> Boolean): DigestRead {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var size = 0L
        stream.use { input ->
            while (true) {
                if (isCancelled()) throw MigrationExportCancelled()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                size += read
            }
        }
        if (isCancelled()) throw MigrationExportCancelled()
        return DigestRead(size = size, sha256 = hexOf(digest.digest()))
    }

    private fun hexOf(digest: ByteArray): String = buildString(digest.size * 2) {
        digest.forEach { byte ->
            val value = byte.toInt() and 0xFF
            append(HEX[value ushr 4])
            append(HEX[value and 0x0F])
        }
    }

    private companion object {
        const val DEFAULT_EXTENSION = "bin"
        const val HEX = "0123456789abcdef"

        /**
         * Extensions this app is willing to write into an archive entry name.
         * A display name is only allowed to contribute one of these, so a name
         * such as `../../evil` or `x.apk` can never become the entry's suffix.
         */
        val AUDIO_EXTENSIONS = setOf(
            "mp3",
            "flac",
            "m4a",
            "m4b",
            "mp4",
            "aac",
            "ogg",
            "oga",
            "opus",
            "wav",
            "wma",
            "ape",
            "aiff",
            "aif",
            "alac",
            "amr",
        )
    }
}
