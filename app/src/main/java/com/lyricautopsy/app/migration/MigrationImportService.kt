package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationImportDao
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream
import javax.inject.Inject

/** A prepared import: the verified preview plus the reopenable document it came from. */
data class MigrationImportPrepared(
    val read: MigrationImportRead.Ready,
    val openStream: () -> InputStream,
)

/**
 * T17's local migration service.
 *
 * [preview] is the only path that reads a package, and it verifies the whole
 * document — checksums **and** every packed audio entry — before it builds a
 * preview. [confirm] is the only path that writes, and it requires an explicit
 * [MigrationImportMode]; cancel simply drops the prepared value.
 */
interface MigrationImportService {
    suspend fun preview(openStream: () -> InputStream): MigrationImportRead
    suspend fun confirm(
        prepared: MigrationImportPrepared,
        mode: MigrationImportMode,
    ): MigrationImportResult
}

/** Copies one verified archive entry into app-private storage and returns its locator. */
interface MigrationImportAudioStore {
    suspend fun save(entryName: String, open: () -> InputStream): String
}

/** The default service: no database handle escapes into the UI or the pure reader. */
class DefaultMigrationImportService @Inject constructor(
    private val dao: MigrationImportDao,
    private val audioStore: MigrationImportAudioStore,
) : MigrationImportService {
    override suspend fun preview(openStream: () -> InputStream): MigrationImportRead {
        val verification = MigrationPackageVerifier.verify(openStream)
        if (verification is MigrationPackageVerification.Rejected) {
            return MigrationImportRead.Rejected(verification.reason)
        }
        val verified = verification as MigrationPackageVerification.Verified
        return MigrationImportReader.read(verified, dao.librarySnapshot())
    }

    override suspend fun confirm(
        prepared: MigrationImportPrepared,
        mode: MigrationImportMode,
    ): MigrationImportResult {
        val ready = prepared.read
        check(!ready.preview.isBlocked) { "迁移包存在冲突，不能导入" }

        val (locators, relinkReasons) = restoreAudio(ready.snapshot, prepared.openStream)
        return dao.applyImport(ready.snapshot, mode, locators, relinkReasons)
    }

    /**
     * Packed audio is copied out before the transaction; a copy that fails at
     * this point becomes a relink state rather than an error or a lost row.
     * Every entry is reopened from the original document, so memory stays flat.
     */
    private suspend fun restoreAudio(
        snapshot: MigrationImportSnapshot,
        openStream: () -> InputStream,
    ): Pair<Map<String, String>, Map<String, String>> {
        val locators = LinkedHashMap<String, String>()
        val reasons = LinkedHashMap<String, String>()
        val packed = snapshot.audioFiles
            .filter { it.status == MigrationAudioExport.INCLUDED }
            .mapNotNull { file -> file.entryName?.let { it to file.trackUuid } }
        for ((entryName, trackUuid) in packed) {
            val bytes = try {
                readArchiveEntry(openStream, entryName)
            } catch (failure: Throwable) {
                reasons[trackUuid] = "音频 $entryName 读取失败：${failure.message ?: "未知错误"}，需要重新关联"
                continue
            }
            if (bytes == null) {
                reasons[trackUuid] = "音频 $entryName 不在压缩包内，需要重新关联"
                continue
            }
            runCatching {
                audioStore.save(entryName) { ByteArrayInputStream(bytes) }
            }.onSuccess { locator -> locators[trackUuid] = locator }
                .onFailure { failure ->
                    reasons[trackUuid] = "音频 $entryName 无法保存：${failure.message ?: "未知错误"}，需要重新关联"
                }
        }
        // A metadata-only export has no INCLUDED records at all, so every
        // imported track with a non-portable locator gets a relink reason.
        snapshot.audioFiles
            .filter { it.status != MigrationAudioExport.INCLUDED || it.trackUuid !in locators }
            .forEach { file ->
                reasons.putIfAbsent(
                    file.trackUuid,
                    file.reason ?: "音频未包含在包中，导入后需要重新关联",
                )
            }
        return locators to reasons
    }

    /** Reads one entry from a reopened document; a missing entry returns null. */
    private fun readArchiveEntry(openStream: () -> InputStream, entryName: String): ByteArray? =
        openStream().use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name == entryName) return zip.readBytes()
                }
            }
            null
        }
}

/**
 * A no-op store used by previews/tests: it produces a stable, app-private
 * locator without touching a real file. Production binding lives in
 * [MigrationImportModule].
 */
class InMemoryMigrationImportAudioStore : MigrationImportAudioStore {
    override suspend fun save(entryName: String, open: () -> InputStream): String =
        "migration-audio://$entryName"
}

/** Writes the verified bytes below the app's own files directory. */
class FileMigrationImportAudioStore(
    private val directory: java.io.File,
) : MigrationImportAudioStore {
    override suspend fun save(entryName: String, open: () -> InputStream): String {
        directory.mkdirs()
        // T16.7 already rejects absolute names and ".."; flattening the one
        // directory separator keeps the resulting local file name predictable.
        val fileName = entryName.replace('/', '_')
        require(fileName.isNotBlank() && !fileName.contains("..")) { "不安全的音频条目名：$entryName" }
        val target = java.io.File(directory, fileName)
        open().use { input ->
            java.io.FileOutputStream(target).use { output: OutputStream -> input.copyTo(output) }
        }
        // Locators are classified by their "file://" prefix elsewhere, so build
        // the URL by hand: File.toURI() yields the "file:/data/..." single-slash
        // form, which would not be recognised as a local file later.
        return "file://" + target.absolutePath
    }
}
