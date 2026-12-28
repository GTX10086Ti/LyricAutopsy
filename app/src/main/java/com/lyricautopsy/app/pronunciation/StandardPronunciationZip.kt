package com.lyricautopsy.app.pronunciation

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/**
 * Ticket 12: explicit bounds for one standard pronunciation ZIP. Every limit is
 * enforced while reading; a malformed or oversized archive is rejected before
 * it can touch installed content.
 */
data class StandardPronunciationZipLimits(
    val maxArchiveBytes: Long = 512L * 1024 * 1024,
    val maxEntries: Int = 20_000,
    val maxExpandedBytes: Long = 1024L * 1024 * 1024,
    val maxCentralDirectoryBytes: Int = 16 * 1024 * 1024,
    val maxManifestBytes: Int = 64 * 1024,
    val maxTableBytes: Int = 8 * 1024 * 1024,
    val maxDictionaryBytes: Int = 8 * 1024 * 1024,
    val maxRecordingRows: Int = 20_000,
    val maxSingleEntryBytes: Long = 128L * 1024 * 1024,
    val maxSingleAudioBytes: Long = 64L * 1024 * 1024,
    val maxPathLength: Int = 1024,
) {
    companion object {
        val DEFAULT = StandardPronunciationZipLimits()
    }
}

internal class ZipFormatException(message: String) : Exception(message)

internal class ArchiveEntryMissingException(val path: String) :
    Exception("压缩包缺少文件：$path")

/** Seekable, bounded access to the archive bytes; never loads the archive in memory. */
interface ZipByteSource : Closeable {
    val size: Long

    fun readFully(offset: Long, length: Int): ByteArray

    fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int
}

class FileZipByteSource(file: File) : ZipByteSource {
    private val randomAccess = RandomAccessFile(file, "r")
    private val length = randomAccess.length()

    override val size: Long get() = length

    override fun readFully(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset + length > size) {
            throw ZipFormatException("压缩包数据不完整")
        }
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val count = readAt(offset + read, bytes, read, length - read)
            if (count <= 0) throw ZipFormatException("压缩包数据不完整")
            read += count
        }
        return bytes
    }

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
        if (offset < 0 || offset >= size || length <= 0) return 0
        randomAccess.seek(offset)
        return randomAccess.read(buffer, bufferOffset, length)
    }

    override fun close() {
        randomAccess.close()
    }
}

internal data class StandardZipEntry(
    val path: String,
    val rawName: String,
    val flags: Int,
    val compressionMethod: Int,
    val crc32: Long,
    val compressedSize: Long,
    val uncompressedSize: Long,
    val dataOffset: Long,
)

internal data class EntryDigest(
    val sha256: String,
    val byteSize: Long,
)

/**
 * Minimal, strict ZIP reader for standard pronunciation packs.
 *
 * Supports single-disk archives with STORED or DEFLATED entries and UTF-8
 * names. ZIP64, encrypted entries, multi-disk archives, unsupported
 * compression methods, path traversal, duplicate/conflicting paths, excessive
 * entry counts and excessive expanded bytes are rejected with a reason.
 */
internal class StandardZipArchive private constructor(
    private val source: ZipByteSource,
    private val limits: StandardPronunciationZipLimits,
    val entries: Map<String, StandardZipEntry>,
    val totalDeclaredExpandedBytes: Long,
) : Closeable {
    fun readEntryBytes(path: String, maxBytes: Long, label: String): ByteArray {
        val entry = entries[path] ?: throw ArchiveEntryMissingException(path)
        if (entry.uncompressedSize > maxBytes) {
            throw ZipFormatException("${label}超过大小上限")
        }
        val output = ByteArrayOutputStream(entry.uncompressedSize.coerceAtMost(maxBytes).toInt())
        streamEntry(entry, maxBytes) { buffer, count -> output.write(buffer, 0, count) }
        return output.toByteArray()
    }

    fun copyEntryTo(path: String, destination: File, maxBytes: Long): EntryDigest {
        val entry = entries[path] ?: throw ArchiveEntryMissingException(path)
        if (entry.uncompressedSize > maxBytes) {
            throw ZipFormatException("音频文件超过大小上限：$path")
        }
        destination.parentFile?.mkdirs()
        val digest = FileOutputStream(destination).use { output ->
            streamEntry(entry, maxBytes) { buffer, count -> output.write(buffer, 0, count) }
        }
        return EntryDigest(sha256 = digest.sha256, byteSize = digest.byteSize)
    }

    private data class StreamDigest(val sha256: String, val byteSize: Long)

    private fun streamEntry(
        entry: StandardZipEntry,
        maxBytes: Long,
        sink: (ByteArray, Int) -> Unit,
    ): StreamDigest {
        val crc = CRC32()
        val sha = MessageDigest.getInstance("SHA-256")
        var total = 0L
        val output = ByteArray(64 * 1024)
        val emit: (Int) -> Unit = { count ->
            total += count
            if (total > entry.uncompressedSize || total > maxBytes) {
                throw ZipFormatException("条目展开大小与声明不符：${entry.path}")
            }
            crc.update(output, 0, count)
            sha.update(output, 0, count)
            sink(output, count)
        }
        when (entry.compressionMethod) {
            METHOD_STORED -> {
                var remaining = entry.compressedSize
                var offset = entry.dataOffset
                val buffer = ByteArray(64 * 1024)
                while (remaining > 0L) {
                    val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                    val read = readCompressed(offset, buffer, toRead)
                    if (read <= 0) throw ZipFormatException("压缩数据不完整：${entry.path}")
                    offset += read
                    remaining -= read
                    total += read
                    if (total > entry.uncompressedSize || total > maxBytes) {
                        throw ZipFormatException("条目展开大小与声明不符：${entry.path}")
                    }
                    crc.update(buffer, 0, read)
                    sha.update(buffer, 0, read)
                    sink(buffer, read)
                }
            }

            METHOD_DEFLATED -> {
                val inflater = Inflater(true)
                try {
                    val input = ByteArray(64 * 1024)
                    var remaining = entry.compressedSize
                    var consumed = 0L
                    var iterations = 0
                    while (!inflater.finished()) {
                        iterations += 1
                        if (iterations > MAX_INFLATE_ITERATIONS) {
                            throw ZipFormatException("压缩数据异常：${entry.path}")
                        }
                        if (inflater.needsInput()) {
                            if (remaining <= 0L) {
                                throw ZipFormatException("压缩数据不完整：${entry.path}")
                            }
                            val toRead = minOf(input.size.toLong(), remaining).toInt()
                            val read = readCompressed(entry.dataOffset + consumed, input, toRead)
                            if (read <= 0) throw ZipFormatException("压缩数据不完整：${entry.path}")
                            consumed += read
                            remaining -= read
                            inflater.setInput(input, 0, read)
                        }
                        val produced = try {
                            inflater.inflate(output)
                        } catch (_: DataFormatException) {
                            throw ZipFormatException("压缩数据损坏：${entry.path}")
                        }
                        if (produced > 0) {
                            emit(produced)
                        } else if (inflater.needsDictionary()) {
                            throw ZipFormatException("压缩数据损坏：${entry.path}")
                        }
                    }
                    if (remaining != 0L) {
                        throw ZipFormatException("压缩数据长度与声明不符：${entry.path}")
                    }
                } finally {
                    inflater.end()
                }
            }

            else -> throw ZipFormatException("不支持的压缩方式：${entry.compressionMethod}")
        }
        if (total != entry.uncompressedSize) {
            throw ZipFormatException("条目展开大小与声明不符：${entry.path}")
        }
        if (crc.value != entry.crc32) {
            throw ZipFormatException("条目校验和不匹配：${entry.path}")
        }
        return StreamDigest(
            sha256 = sha.digest().toHexLower(),
            byteSize = total,
        )
    }

    private fun readCompressed(offset: Long, buffer: ByteArray, length: Int): Int {
        var read = 0
        while (read < length) {
            val count = source.readAt(offset + read, buffer, read, length - read)
            if (count <= 0) break
            read += count
        }
        return read
    }

    override fun close() {
        source.close()
    }

    companion object {
        private const val METHOD_STORED = 0
        private const val METHOD_DEFLATED = 8
        private const val EOCD_SIGNATURE = 0x06054b50
        private const val ZIP64_LOCATOR_SIGNATURE = 0x07064b50
        private const val CENTRAL_SIGNATURE = 0x02014b50
        private const val LOCAL_SIGNATURE = 0x04034b50
        private const val MAX_EOCD_SEARCH = 65_557
        private const val MAX_INFLATE_ITERATIONS = 1_000_000

        fun open(
            source: ZipByteSource,
            limits: StandardPronunciationZipLimits,
        ): StandardZipOpenResult = try {
            openUnsafe(source, limits)
        } catch (exception: ZipFormatException) {
            StandardZipOpenResult.Rejected(exception.message ?: "压缩包格式无效")
        } catch (exception: RuntimeException) {
            StandardZipOpenResult.Rejected("无法读取压缩包：${exception.message ?: "未知错误"}")
        }

        private fun openUnsafe(
            source: ZipByteSource,
            limits: StandardPronunciationZipLimits,
        ): StandardZipOpenResult {
            val size = source.size
            if (size <= 0L) return StandardZipOpenResult.Rejected("压缩包为空")
            if (size > limits.maxArchiveBytes) {
                return StandardZipOpenResult.Rejected(
                    "压缩包超过大小上限（${formatByteSize(limits.maxArchiveBytes)}）",
                )
            }
            val tailLength = minOf(size, MAX_EOCD_SEARCH.toLong()).toInt()
            val tailOffset = size - tailLength
            val tail = source.readFully(tailOffset, tailLength)
            var eocdIndex = -1
            for (index in tailLength - 22 downTo 0) {
                if (readU32(tail, index) != EOCD_SIGNATURE.toLong()) continue
                val commentLength = readU16(tail, index + 20)
                if (index + 22 + commentLength == tailLength) {
                    eocdIndex = index
                    break
                }
            }
            if (eocdIndex < 0) {
                return StandardZipOpenResult.Rejected("不是有效的 ZIP 压缩包")
            }
            val eocdOffset = tailOffset + eocdIndex
            val diskNumber = readU16(tail, eocdIndex + 4)
            val centralDisk = readU16(tail, eocdIndex + 6)
            val entriesOnDisk = readU16(tail, eocdIndex + 8)
            val totalEntries = readU16(tail, eocdIndex + 10)
            val centralSize = readU32(tail, eocdIndex + 12)
            val centralOffset = readU32(tail, eocdIndex + 16)
            if (totalEntries == 0xFFFF || centralSize == 0xFFFFFFFFL ||
                centralOffset == 0xFFFFFFFFL
            ) {
                return StandardZipOpenResult.Rejected("不支持 ZIP64 压缩包")
            }
            if (diskNumber != 0 || centralDisk != 0 || entriesOnDisk != totalEntries) {
                return StandardZipOpenResult.Rejected("不支持分卷 ZIP 压缩包")
            }
            if (eocdOffset >= 20L) {
                val locator = source.readFully(eocdOffset - 20L, 4)
                if (readU32(locator, 0) == ZIP64_LOCATOR_SIGNATURE.toLong()) {
                    return StandardZipOpenResult.Rejected("不支持 ZIP64 压缩包")
                }
            }
            if (totalEntries == 0) {
                return StandardZipOpenResult.Rejected("压缩包为空")
            }
            if (totalEntries > limits.maxEntries) {
                return StandardZipOpenResult.Rejected(
                    "压缩包条目过多：$totalEntries（上限 ${limits.maxEntries}）",
                )
            }
            if (centralSize > limits.maxCentralDirectoryBytes.toLong()) {
                return StandardZipOpenResult.Rejected("压缩包中央目录过大")
            }
            if (centralOffset + centralSize > eocdOffset) {
                return StandardZipOpenResult.Rejected("压缩包中央目录损坏")
            }
            if (centralSize < totalEntries.toLong() * 46L) {
                return StandardZipOpenResult.Rejected("压缩包中央目录损坏")
            }
            val central = source.readFully(centralOffset, centralSize.toInt())
            val parsed = ArrayList<ParsedCentralEntry>(totalEntries)
            var position = 0
            var declaredExpanded = 0L
            val seenPaths = HashSet<String>()
            for (index in 0 until totalEntries) {
                if (position + 46 > central.size) {
                    return StandardZipOpenResult.Rejected("压缩包中央目录损坏")
                }
                if (readU32(central, position) != CENTRAL_SIGNATURE.toLong()) {
                    return StandardZipOpenResult.Rejected("压缩包中央目录损坏")
                }
                val flags = readU16(central, position + 8)
                val method = readU16(central, position + 10)
                val crc = readU32(central, position + 16)
                val compressedSize = readU32(central, position + 20)
                val uncompressedSize = readU32(central, position + 24)
                val nameLength = readU16(central, position + 28)
                val extraLength = readU16(central, position + 30)
                val commentLength = readU16(central, position + 32)
                val diskStart = readU16(central, position + 34)
                val localOffset = readU32(central, position + 42)
                val next = position + 46 + nameLength + extraLength + commentLength
                if (next > central.size) {
                    return StandardZipOpenResult.Rejected("压缩包中央目录损坏")
                }
                if (flags and FLAG_ENCRYPTED != 0) {
                    return StandardZipOpenResult.Rejected("不支持加密 ZIP 压缩包")
                }
                if (method != METHOD_STORED && method != METHOD_DEFLATED) {
                    return StandardZipOpenResult.Rejected("不支持的压缩方式：$method")
                }
                if (diskStart != 0) {
                    return StandardZipOpenResult.Rejected("不支持分卷 ZIP 压缩包")
                }
                if (compressedSize == 0xFFFFFFFFL || uncompressedSize == 0xFFFFFFFFL ||
                    localOffset == 0xFFFFFFFFL
                ) {
                    return StandardZipOpenResult.Rejected("不支持 ZIP64 压缩包")
                }
                val extraStart = position + 46 + nameLength
                if (hasZip64Extra(central, extraStart, extraLength)) {
                    return StandardZipOpenResult.Rejected("不支持 ZIP64 压缩包")
                }
                val rawName = decodeEntryName(central, position + 46, nameLength)
                val pathResult = normalizeEntryPath(rawName, limits.maxPathLength)
                if (pathResult is EntryPathResult.Invalid) {
                    return StandardZipOpenResult.Rejected(pathResult.reason)
                }
                val normalized = pathResult as EntryPathResult.Valid
                if (!seenPaths.add(normalized.path)) {
                    return StandardZipOpenResult.Rejected(
                        "压缩包包含重复或冲突的路径：${normalized.path}",
                    )
                }
                if (method == METHOD_STORED && compressedSize != uncompressedSize) {
                    return StandardZipOpenResult.Rejected("压缩包条目大小不一致：${normalized.path}")
                }
                if (uncompressedSize > limits.maxSingleEntryBytes) {
                    return StandardZipOpenResult.Rejected(
                        "压缩包条目展开后超过大小上限：${normalized.path}",
                    )
                }
                declaredExpanded += uncompressedSize
                if (declaredExpanded > limits.maxExpandedBytes) {
                    return StandardZipOpenResult.Rejected(
                        "压缩包展开后超过大小上限（${formatByteSize(limits.maxExpandedBytes)}）",
                    )
                }
                if (compressedSize > size) {
                    return StandardZipOpenResult.Rejected("压缩包条目损坏：${normalized.path}")
                }
                parsed += ParsedCentralEntry(
                    path = normalized.path,
                    rawName = rawName,
                    flags = flags,
                    method = method,
                    crc = crc,
                    compressedSize = compressedSize,
                    uncompressedSize = uncompressedSize,
                    localOffset = localOffset,
                    isDirectory = normalized.isDirectory,
                )
                position = next
            }
            if (position != central.size) {
                return StandardZipOpenResult.Rejected("压缩包中央目录损坏")
            }
            val entries = LinkedHashMap<String, StandardZipEntry>()
            for (entry in parsed) {
                if (entry.localOffset + 30L > centralOffset) {
                    return StandardZipOpenResult.Rejected("压缩包条目位置无效：${entry.path}")
                }
                val local = source.readFully(entry.localOffset, 30)
                if (readU32(local, 0) != LOCAL_SIGNATURE.toLong()) {
                    return StandardZipOpenResult.Rejected("压缩包条目头损坏：${entry.path}")
                }
                val localFlags = readU16(local, 6)
                val localMethod = readU16(local, 8)
                val localNameLength = readU16(local, 26)
                val localExtraLength = readU16(local, 28)
                if (localFlags and FLAG_ENCRYPTED != 0) {
                    return StandardZipOpenResult.Rejected("不支持加密 ZIP 压缩包")
                }
                if (localMethod != entry.method) {
                    return StandardZipOpenResult.Rejected("压缩包条目头不一致：${entry.path}")
                }
                val localNameStart = entry.localOffset + 30L
                val localNameEnd = localNameStart + localNameLength
                val dataOffset = localNameEnd + localExtraLength
                if (localNameEnd > centralOffset || dataOffset + entry.compressedSize > centralOffset) {
                    return StandardZipOpenResult.Rejected("压缩包条目数据越界：${entry.path}")
                }
                val localName = decodeEntryName(
                    source.readFully(localNameStart, localNameLength),
                    0,
                    localNameLength,
                )
                if (localName != entry.rawName) {
                    return StandardZipOpenResult.Rejected("压缩包条目名称不一致：${entry.path}")
                }
                if (!entry.isDirectory) {
                    entries[entry.path] = StandardZipEntry(
                        path = entry.path,
                        rawName = entry.rawName,
                        flags = entry.flags,
                        compressionMethod = entry.method,
                        crc32 = entry.crc,
                        compressedSize = entry.compressedSize,
                        uncompressedSize = entry.uncompressedSize,
                        dataOffset = dataOffset,
                    )
                }
            }
            return StandardZipOpenResult.Opened(
                StandardZipArchive(
                    source = source,
                    limits = limits,
                    entries = entries,
                    totalDeclaredExpandedBytes = declaredExpanded,
                ),
            )
        }

        private data class ParsedCentralEntry(
            val path: String,
            val rawName: String,
            val flags: Int,
            val method: Int,
            val crc: Long,
            val compressedSize: Long,
            val uncompressedSize: Long,
            val localOffset: Long,
            val isDirectory: Boolean,
        )

        private const val FLAG_ENCRYPTED = 0x0001

        private fun hasZip64Extra(bytes: ByteArray, start: Int, length: Int): Boolean {
            var offset = start
            val end = start + length
            while (offset + 4 <= end) {
                val id = readU16(bytes, offset)
                val size = readU16(bytes, offset + 2)
                if (id == 0x0001) return true
                offset += 4 + size
            }
            return false
        }

        private fun decodeEntryName(bytes: ByteArray, offset: Int, length: Int): String {
            if (length == 0) throw ZipFormatException("压缩包包含空白文件名")
            val slice = if (offset == 0 && length == bytes.size) {
                bytes
            } else {
                bytes.copyOfRange(offset, offset + length)
            }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(slice)).toString()
            } catch (_: CharacterCodingException) {
                throw ZipFormatException("压缩包文件名不是有效的 UTF-8")
            }
        }

        private fun readU16(bytes: ByteArray, offset: Int): Int =
            (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8)

        private fun readU32(bytes: ByteArray, offset: Int): Long =
            (bytes[offset].toLong() and 0xFF) or
                ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
                ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
                ((bytes[offset + 3].toLong() and 0xFF) shl 24)
    }
}

internal sealed interface StandardZipOpenResult {
    data class Opened(val archive: StandardZipArchive) : StandardZipOpenResult
    data class Rejected(val reason: String) : StandardZipOpenResult
}

internal sealed interface EntryPathResult {
    data class Valid(val path: String, val isDirectory: Boolean) : EntryPathResult
    data class Invalid(val reason: String) : EntryPathResult
}

internal sealed interface ArchivePathCheck {
    data class Valid(
        val path: String,
        val isDirectory: Boolean = false,
    ) : ArchivePathCheck
    data class Blank(val reason: String) : ArchivePathCheck
    data class Malformed(val reason: String) : ArchivePathCheck
    data class Traversal(val reason: String) : ArchivePathCheck
}

/**
 * Normalizes one archive-relative path. Backslashes, absolute paths, drive
 * prefixes and `..` segments are traversal attempts; empty, `.` and repeated
 * separators are folded so conflicting destinations collide.
 */
internal fun checkArchivePath(raw: String, maxLength: Int, allowDirectory: Boolean): ArchivePathCheck {
    if (raw.isBlank()) return ArchivePathCheck.Blank("路径为空")
    if (raw.length > maxLength) return ArchivePathCheck.Malformed("路径过长")
    if (raw.any { it == '\u0000' || it < ' ' }) {
        return ArchivePathCheck.Malformed("路径包含控制字符")
    }
    if (raw.contains('\\')) {
        return ArchivePathCheck.Traversal("路径不能包含反斜杠：$raw")
    }
    if (raw.startsWith('/')) {
        return ArchivePathCheck.Traversal("路径不能是绝对路径：$raw")
    }
    if (raw.length >= 2 && raw[0].isLetter() && raw[1] == ':') {
        return ArchivePathCheck.Traversal("路径不能包含盘符：$raw")
    }
    var candidate = raw
    var isDirectory = false
    if (candidate.endsWith('/')) {
        if (!allowDirectory) return ArchivePathCheck.Malformed("音频路径不能是目录：$raw")
        isDirectory = true
        candidate = candidate.trimEnd('/')
        if (candidate.isEmpty()) return ArchivePathCheck.Traversal("路径不能是绝对路径：$raw")
    }
    val segments = candidate.split('/')
    if (segments.any { it == ".." }) {
        return ArchivePathCheck.Traversal("路径不能超出压缩包范围：$raw")
    }
    val normalized = segments
        .filter { it.isNotEmpty() && it != "." }
        .joinToString("/")
    if (normalized.isEmpty()) return ArchivePathCheck.Malformed("路径为空")
    if (normalized.length > maxLength) return ArchivePathCheck.Malformed("路径过长")
    return ArchivePathCheck.Valid(normalized, isDirectory)
}


private fun normalizeEntryPath(raw: String, maxLength: Int): EntryPathResult =
    when (val check = checkArchivePath(raw, maxLength, allowDirectory = true)) {
        is ArchivePathCheck.Valid -> EntryPathResult.Valid(check.path, check.isDirectory)
        is ArchivePathCheck.Blank -> EntryPathResult.Invalid("压缩包包含空白文件名")
        is ArchivePathCheck.Malformed -> EntryPathResult.Invalid("压缩包条目路径无效：${check.reason}")
        is ArchivePathCheck.Traversal -> EntryPathResult.Invalid(check.reason)
    }

internal fun ByteArray.toHexLower(): String {
    val hex = "0123456789abcdef"
    val builder = StringBuilder(size * 2)
    for (byte in this) {
        val value = byte.toInt() and 0xFF
        builder.append(hex[value ushr 4])
        builder.append(hex[value and 0x0F])
    }
    return builder.toString()
}

fun formatByteSize(bytes: Long): String {
    if (bytes < 0L) return "0 B"
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble() / 1024.0
    var index = 0
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index += 1
    }
    val rounded = if (value >= 100.0) {
        value.toLong().toString()
    } else {
        String.format(java.util.Locale.ROOT, "%.1f", value)
    }
    return "$rounded ${units[index]}"
}
