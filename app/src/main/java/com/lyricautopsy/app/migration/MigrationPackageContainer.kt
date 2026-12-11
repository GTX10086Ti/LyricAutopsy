package com.lyricautopsy.app.migration

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** A container that cannot be written or understood safely. Reason is learner-facing. */
class MigrationContainerException(reason: String) : Exception(reason)

/**
 * A ZIP package still being written.
 *
 * T16.9 needs to hand one audio file at a time to the writer while cancellation
 * is still possible, so it opens the archive with [MigrationPackageContainer.openZip]
 * instead of buffering every file into a list first. The manifest is committed
 * before this object is returned: an abandoned writer can never produce a
 * package with data entries but no authoritative manifest.
 */
class MigrationPackageZipWriter internal constructor(
    private val zip: ZipOutputStream,
) : Closeable {
    private val names = HashSet<String>()
    private var closed = false

    @Throws(IOException::class)
    fun writeAudio(name: String, bytes: ByteArray) {
        check(!closed) { "迁移包写入器已关闭" }
        MigrationPackageContainer.requireSafeEntryName(name)
        if (name == MigrationPackageContainer.MANIFEST_ENTRY) {
            throw MigrationContainerException(
                "音频条目不得命名为 ${MigrationPackageContainer.MANIFEST_ENTRY}，" +
                    "${MigrationPackageContainer.MANIFEST_ENTRY} 只能存放迁移包数据",
            )
        }
        if (!names.add(name)) {
            throw MigrationContainerException("压缩包内音频条目名重复：$name")
        }
        MigrationPackageContainer.writeEntry(zip, name, bytes)
    }

    override fun close() {
        if (closed) return
        closed = true
        zip.close()
    }
}

/**
 * The on-disk shape of an audio-inclusive migration package.
 *
 * T16.1 defined the package as a **single JSON text**, and that stays the
 * metadata-only format: a plain text package is read verbatim by [readManifest],
 * so every T16.1–T16.6 package keeps importing. When the user chooses to include
 * audio the same JSON text becomes `manifest.json` inside a ZIP whose audio
 * entries live under `audio/`, because a JSON string cannot carry binary files
 * without inflating them by a third and losing their exact bytes.
 *
 * Determinism: entries are written in a fixed order with a fixed timestamp, so
 * the same manifest and the same files always produce the same archive. Entry
 * names are validated on both write and read, so a package can never extract
 * outside its own directory.
 */
object MigrationPackageContainer {
    const val MANIFEST_ENTRY = "manifest.json"

    private val ZIP_SIGNATURES: List<IntArray> = listOf(
        // Local file header: a normal, non-empty archive.
        intArrayOf(0x50, 0x4B, 0x03, 0x04),
        // Empty archive (end-of-central-directory only).
        intArrayOf(0x50, 0x4B, 0x05, 0x06),
        // Spanned archive marker.
        intArrayOf(0x50, 0x4B, 0x07, 0x08),
    )

    /**
     * Writes the manifest first, then the audio entries sorted by name.
     *
     * The manifest is complete before any audio is written, and each audio item
     * arrives as a whole [ByteArray] from [MigrationAudioPackager.copyIncluded],
     * so a failure can never leave a half-written entry behind.
     */
    fun write(
        output: OutputStream,
        manifestText: String,
        audio: List<Pair<String, ByteArray>>,
    ) {
        val names = audio.map { it.first }
        names.forEach { name ->
            requireSafeEntryName(name)
            if (name == MANIFEST_ENTRY) {
                throw MigrationContainerException(
                    "音频条目不得命名为 $MANIFEST_ENTRY，$MANIFEST_ENTRY 只能存放迁移包数据",
                )
            }
        }
        if (names.toSet().size != names.size) {
            throw MigrationContainerException(
                "压缩包内音频条目名重复：${names.groupBy { it }.filterValues { it.size > 1 }.keys.joinToString("、")}",
            )
        }

        openZip(output, manifestText).use { writer ->
            for ((name, bytes) in audio.sortedBy { it.first }) {
                writer.writeAudio(name, bytes)
            }
        }
    }

    /**
     * Starts a container with only [manifestText] committed. Callers must close
     * the returned writer; on cancellation they close it and delete the whole
     * temp file, so no half-written archive is ever published.
     */
    @Throws(IOException::class)
    fun openZip(output: OutputStream, manifestText: String): MigrationPackageZipWriter {
        val zip = ZipOutputStream(output)
        try {
            writeEntry(zip, MANIFEST_ENTRY, manifestText.toByteArray(Charsets.UTF_8))
        } catch (failure: Throwable) {
            runCatching { zip.close() }
            throw failure
        }
        return MigrationPackageZipWriter(zip)
    }

    /**
     * Whether [input] is a ZIP container.
     *
     * The signature is peeked at and rewound, so the caller can keep reading the
     * same stream. T16.8's verifier uses this to decide whether declared audio
     * entries must be present as archive entries: a metadata-only package is
     * plain JSON, while any package with copied files is a ZIP.
     */
    fun isZipPackage(input: InputStream): Boolean = isZip(buffered(input))

    /**
     * Returns the manifest text of a package, whether it is a ZIP or plain JSON.
     *
     * A non-ZIP stream is read **verbatim** as UTF-8, which is what keeps the
     * T16.1–T16.6 plain-text packages readable. A ZIP must contain exactly one
     * [MANIFEST_ENTRY]: a missing one is not a package, and a second one makes
     * "which manifest is authoritative?" unanswerable, so both are rejected.
     */
    fun readManifest(input: InputStream): String {
        val buffered = buffered(input)
        if (!isZip(buffered)) return buffered.readBytes().toString(Charsets.UTF_8)

        var manifest: String? = null
        ZipInputStream(buffered).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == MANIFEST_ENTRY) {
                    if (manifest != null) {
                        throw MigrationContainerException(
                            "压缩包内包含多个 $MANIFEST_ENTRY，无法确定以哪一份为准",
                        )
                    }
                    manifest = zip.readBytes().toString(Charsets.UTF_8)
                } else {
                    requireSafeEntryName(entry.name)
                }
            }
        }
        return manifest ?: throw MigrationContainerException(
            "压缩包内缺少 $MANIFEST_ENTRY，不是 LyricAutopsy 迁移包",
        )
    }

    /**
     * Entry names in stored order, for tests and for T17's import preview.
     *
     * A plain-text package has no entries, so the list is empty rather than an
     * error: the caller decides what a package without audio means.
     */
    fun listEntryNames(input: InputStream): List<String> {
        val buffered = buffered(input)
        if (!isZip(buffered)) return emptyList()

        val names = mutableListOf<String>()
        ZipInputStream(buffered).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                requireSafeEntryName(entry.name)
                names += entry.name
            }
        }
        return names
    }

    private fun buffered(input: InputStream): BufferedInputStream =
        input as? BufferedInputStream ?: BufferedInputStream(input)

    /** Peeks at the four-byte header and rewinds, so both shapes share one reader. */
    private fun isZip(input: BufferedInputStream): Boolean {
        input.mark(4)
        val head = ByteArray(4)
        var read = 0
        while (read < head.size) {
            val count = input.read(head, read, head.size - read)
            if (count < 0) break
            read += count
        }
        input.reset()
        if (read < head.size) return false
        val header = head.map { it.toInt() and 0xFF }
        return ZIP_SIGNATURES.any { signature -> signature.indices.all { header[it] == signature[it] } }
    }

    /**
     * Rejects names that could escape the extraction directory: absolute paths,
     * `..` segments and Windows separators. [MANIFEST_ENTRY] is handled by the
     * caller, because the manifest itself is a legal entry.
     */
    internal fun requireSafeEntryName(name: String) {
        if (name.isBlank()) {
            throw MigrationContainerException("压缩包内存在空白条目名")
        }
        if (name.startsWith("/") || name.contains("..") || name.contains("\\")) {
            throw MigrationContainerException(
                "压缩包条目名不得是绝对路径或包含 \"..\"、\"\\\\\"：$name",
            )
        }
    }

    internal fun writeEntry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name)
        // A fixed timestamp keeps two exports of the same library byte-identical.
        entry.time = 0L
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }
}
