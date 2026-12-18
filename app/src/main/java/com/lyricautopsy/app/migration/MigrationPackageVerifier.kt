package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.JsonException
import java.io.BufferedInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * One data section that was re-hashed and counted during verification.
 *
 * [entryCount] is the Manifest's declared count, which [MigrationDataSummary]
 * has already proven equal to the array length; [sha256] is recomputed from the
 * exact section text, not copied from the Manifest, so a report can never echo
 * a forged digest.
 */
data class VerifiedSection(
    val name: String,
    val entryCount: Int,
    val sha256: String,
)

/** One archive entry whose bytes matched its `audioFiles` record exactly. */
data class VerifiedAudioEntry(
    val entryName: String,
    val byteSize: Long,
    val sha256: String,
)

/**
 * Result of checking a package before it may be imported.
 *
 * [Verified] is the only state an importer may act on; it lists every section
 * that was hashed and every archive entry that was byte-compared. [Rejected]
 * always carries a learner-facing Chinese reason, naming the section or entry
 * that failed.
 */
sealed interface MigrationPackageVerification {
    data class Verified(
        val packageValue: MigrationPackage,
        val sections: List<VerifiedSection>,
        val audioEntries: List<VerifiedAudioEntry>,
    ) : MigrationPackageVerification

    data class Rejected(val reason: String) : MigrationPackageVerification
}

/**
 * Verifies a migration package completely — checksums, versions and provenance
 * — **before** any database write.
 *
 * T16.1's codec already rejects a tampered section when it decodes; this object
 * turns that into an explicit pre-import gate and extends it to the bytes the
 * codec cannot see:
 *
 * - every data section is re-hashed and reported with its count and digest;
 * - the Manifest's `format`, `schemaVersion`, `exportedAt`, `appVersionName`
 *   and `appVersionCode` are decoded, so the reader knows exactly which
 *   contract and which build produced the package;
 * - when the package is a ZIP, every `audioFiles` `INCLUDED` entry must exist
 *   exactly once, and its length and SHA-256 must match the recorded values;
 *   an undeclared entry is refused rather than silently ignored.
 *
 * A package that only carries sections (plain JSON) is verified too, but it may
 * not *claim* packed audio: that would be a manifest lying about files no
 * reader can find.
 *
 * ## Reading a stream twice
 *
 * [verify] on a stream asks the supplier for the bytes twice: the first pass
 * reads the manifest, and the second verifies the archive entries. This keeps
 * memory flat for large audio packages instead of buffering gigabytes; a SAF
 * document can be reopened, and an in-memory test supplies a fresh
 * `ByteArrayInputStream` per call.
 */
object MigrationPackageVerifier {
    /** Verifies already-decoded package text. Packed audio always needs [verify] with a stream. */
    fun verify(text: String): MigrationPackageVerification = try {
        when (val decoded = MigrationManifestCodec.decode(text)) {
            is MigrationPackageDecode.Rejected -> MigrationPackageVerification.Rejected(decoded.reason)
            is MigrationPackageDecode.Valid -> verifyPackage(decoded.migrationPackage)
        }
    } catch (exception: JsonException) {
        MigrationPackageVerification.Rejected(
            exception.message ?: "迁移包的音频数据段格式错误",
        )
    } catch (exception: Exception) {
        MigrationPackageVerification.Rejected(
            "迁移包校验失败：${exception.message ?: "未知错误"}",
        )
    }

    /** Verifies an in-memory package; a package declaring packed audio is refused. */
    fun verify(packageValue: MigrationPackage): MigrationPackageVerification = try {
        verifyPackage(packageValue)
    } catch (exception: JsonException) {
        MigrationPackageVerification.Rejected(
            exception.message ?: "迁移包的音频数据段格式错误",
        )
    } catch (exception: Exception) {
        MigrationPackageVerification.Rejected(
            "迁移包校验失败：${exception.message ?: "未知错误"}",
        )
    }

    /**
     * Verifies the whole document, including audio bytes when the package is a ZIP.
     *
     * [openStream] must return a fresh stream positioned at the start of the
     * same document on every call.
     */
    fun verify(openStream: () -> InputStream): MigrationPackageVerification =
        verifyStream(openStream) { false }

    /** Cancellable variant used by the T16.9 export pipeline. */
    fun verifyStream(
        openStream: () -> InputStream,
        isCancelled: () -> Boolean,
    ): MigrationPackageVerification = try {
        verifyStreamInternal(openStream, isCancelled)
    } catch (exception: MigrationExportCancelled) {
        throw exception
    } catch (exception: MigrationContainerException) {
        MigrationPackageVerification.Rejected(
            exception.message ?: "迁移包容器已损坏，无法读取",
        )
    } catch (exception: JsonException) {
        MigrationPackageVerification.Rejected(
            exception.message ?: "迁移包的音频数据段格式错误",
        )
    } catch (exception: Exception) {
        MigrationPackageVerification.Rejected(
            "迁移包校验失败：${exception.message ?: "未知错误"}",
        )
    }

    private fun verifyPackage(packageValue: MigrationPackage): MigrationPackageVerification {
        // Encoding re-runs the whole contract: format, schemaVersion, app
        // version, exportedAt, checksum/section parity, per-section digests,
        // summary counts and the non-empty rule. A package that passes here can
        // be described truthfully by its own Manifest.
        val encoded = MigrationManifestCodec.encode(packageValue)
        if (encoded is MigrationPackageEncode.Rejected) {
            return MigrationPackageVerification.Rejected(encoded.reason)
        }

        val included = includedAudio(packageValue.sections)
        if (included.isNotEmpty()) {
            return MigrationPackageVerification.Rejected(
                "迁移包声明包含 ${included.size} 个已打包音频文件，" +
                    "必须按压缩包整体校验；当前只有 Manifest 与数据段，无法核对音频字节",
            )
        }
        return MigrationPackageVerification.Verified(
            packageValue = packageValue,
            sections = sectionReports(packageValue),
            audioEntries = emptyList(),
        )
    }

    private fun verifyStreamInternal(
        openStream: () -> InputStream,
        isCancelled: () -> Boolean,
    ): MigrationPackageVerification {
        if (isCancelled()) throw MigrationExportCancelled()
        val manifestText = openStream().use { MigrationPackageContainer.readManifest(it) }
        if (isCancelled()) throw MigrationExportCancelled()
        val packageValue = when (val decoded = MigrationManifestCodec.decode(manifestText)) {
            is MigrationPackageDecode.Rejected -> return MigrationPackageVerification.Rejected(
                decoded.reason,
            )
            is MigrationPackageDecode.Valid -> decoded.migrationPackage
        }
        val sections = sectionReports(packageValue)
        val included = includedAudio(packageValue.sections)

        // Always close the second stream: T16.9 writes into a temp file, and on
        // Windows an unclosed FileInputStream would stop that file being
        // deleted after a cancel or a failed publish.
        BufferedInputStream(openStream()).use { stream ->
            if (!MigrationPackageContainer.isZipPackage(stream)) {
                if (included.isNotEmpty()) {
                    return MigrationPackageVerification.Rejected(
                        "迁移包声明包含 ${included.size} 个已打包音频文件，" +
                            "但文件不是压缩包，音频已经丢失",
                    )
                }
                // A plain-JSON package has no entries to compare; its sections
                // were verified above, which is exactly what it claims.
                return MigrationPackageVerification.Verified(
                    packageValue = packageValue,
                    sections = sections,
                    audioEntries = emptyList(),
                )
            }

            return when (val check = verifyArchive(stream, manifestText, included, isCancelled)) {
                is ArchiveCheck.Failed -> MigrationPackageVerification.Rejected(check.reason)
                is ArchiveCheck.Ok -> MigrationPackageVerification.Verified(
                    packageValue = packageValue,
                    sections = sections,
                    audioEntries = check.entries,
                )
            }
        }
    }

    /**
     * Section reports in [MigrationSections.ALL] order. A package written before
     * a section existed simply has fewer entries; nothing is invented for it.
     */
    private fun sectionReports(packageValue: MigrationPackage): List<VerifiedSection> =
        MigrationSections.orderFor(packageValue.manifest.schemaVersion).mapNotNull { section ->
            val text = packageValue.sections[section] ?: return@mapNotNull null
            VerifiedSection(
                name = section,
                entryCount = packageValue.manifest.dataSummary.countFor(section) ?: 0,
                sha256 = MigrationChecksums.sha256(text),
            )
        }

    /**
     * The `INCLUDED` audio records, after [MigrationAudioExport]'s structural
     * rules have been applied. A package that predates T16.7 has no audio
     * section at all, which is not an error: it simply carries no audio claims.
     */
    private fun includedAudio(sections: Map<String, String>): List<ExportedAudioFile> {
        if (!sections.containsKey(MigrationSections.AUDIO_FILES)) return emptyList()
        val files = MigrationAudioExport.decodeSection(sections)
        return files.filter { it.status == MigrationAudioExport.INCLUDED }
    }

    private sealed interface ArchiveCheck {
        data class Ok(val entries: List<VerifiedAudioEntry>) : ArchiveCheck
        data class Failed(val reason: String) : ArchiveCheck
    }

    /**
     * Walks the archive once, hashing each entry as it flows.
     *
     * The manifest entry must be byte-identical to the text decoded in the first
     * pass, every declared audio entry must be present exactly once with the
     * recorded size and digest, and no undeclared file entry may exist. Any
     * mismatch is a corrupted (or forged) package and is named in the reason.
     */
    private fun verifyArchive(
        input: InputStream,
        manifestText: String,
        included: List<ExportedAudioFile>,
        isCancelled: () -> Boolean,
    ): ArchiveCheck {
        val expected = included.associateBy { it.entryName!! }
        val seen = HashSet<String>(expected.size)
        val verified = mutableListOf<VerifiedAudioEntry>()

        ZipInputStream(input).use { zip ->
            while (true) {
                if (isCancelled()) throw MigrationExportCancelled()
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue

                if (entry.name == MigrationPackageContainer.MANIFEST_ENTRY) {
                    val text = zip.readBytes().toString(Charsets.UTF_8)
                    if (text != manifestText) {
                        return ArchiveCheck.Failed(
                            "压缩包内的 ${MigrationPackageContainer.MANIFEST_ENTRY} " +
                                "与读取到的 Manifest 不一致，包已损坏",
                        )
                    }
                    continue
                }

                val declared = expected[entry.name]
                    ?: return ArchiveCheck.Failed(
                        "压缩包包含未在 ${MigrationSections.AUDIO_FILES} 中声明的条目：" +
                            "${entry.name}，无法确认这份数据的来源",
                    )
                if (!seen.add(entry.name)) {
                    return ArchiveCheck.Failed(
                        "压缩包内条目重复：${entry.name}，无法确定以哪一份为准",
                    )
                }

                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    if (isCancelled()) throw MigrationExportCancelled()
                    val read = zip.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    size += read
                }
                val sha256 = hexOf(digest.digest())
                if (size != declared.byteSize || sha256 != declared.sha256) {
                    return ArchiveCheck.Failed(
                        "音频条目 ${entry.name} 的大小或 SHA-256 与 " +
                            "${MigrationSections.AUDIO_FILES} 记录不一致，包已损坏",
                    )
                }
                verified += VerifiedAudioEntry(
                    entryName = entry.name,
                    byteSize = size,
                    sha256 = sha256,
                )
            }
        }

        val missing = expected.keys - seen
        if (missing.isNotEmpty()) {
            return ArchiveCheck.Failed(
                "压缩包缺少 ${MigrationSections.AUDIO_FILES} 声明的音频条目：" +
                    missing.sorted().joinToString("、"),
            )
        }
        return ArchiveCheck.Ok(verified.sortedBy { it.entryName })
    }

    private fun hexOf(digest: ByteArray): String = buildString(digest.size * 2) {
        digest.forEach { byte ->
            val value = byte.toInt() and 0xFF
            append(HEX[value ushr 4])
            append(HEX[value and 0x0F])
        }
    }

    private const val HEX = "0123456789abcdef"
}
