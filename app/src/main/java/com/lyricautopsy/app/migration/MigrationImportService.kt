package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationImportDao
import java.io.ByteArrayInputStream
import java.io.File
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

    /**
     * Applies a confirmed preview. [occurrenceChoices] carries the learner's
     * explicit decisions for previewed conflicting lyric positions, keyed by
     * [OccurrencePosition.label]; an empty map keeps every local link.
     */
    suspend fun confirm(
        prepared: MigrationImportPrepared,
        mode: MigrationImportMode,
        occurrenceChoices: Map<String, MigrationOccurrenceChoice> = emptyMap(),
    ): MigrationImportResult
}

/** Copies one verified archive entry into app-private storage and returns its locator. */
interface MigrationImportAudioStore {
    suspend fun save(entryName: String, open: () -> InputStream): String

    /**
     * Removes one file created by [save] belonging to a failed restore
     * attempt. Implementations must never touch unrelated files.
     */
    suspend fun discard(locator: String) {}
}

/** The default service: no database handle escapes into the UI or the pure reader. */
class DefaultMigrationImportService @Inject constructor(
    private val dao: MigrationImportDao,
    private val audioStore: MigrationImportAudioStore,
    private val pronunciationMediaStore: MigrationPronunciationMediaImportStore =
        NoOpMigrationPronunciationMediaImportStore,
) : MigrationImportService {
    override suspend fun preview(openStream: () -> InputStream): MigrationImportRead {
        val verification = MigrationPackageVerifier.verify(openStream)
        if (verification is MigrationPackageVerification.Rejected) {
            return MigrationImportRead.Rejected(verification.reason)
        }
        val verified = verification as MigrationPackageVerification.Verified
        val schemaVersion = verified.packageValue.manifest.schemaVersion
        return MigrationImportReader.read(
            verified,
            dao.librarySnapshot(
                includeVocabulary = schemaVersion >= MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION,
            ),
        )
    }

    override suspend fun confirm(
        prepared: MigrationImportPrepared,
        mode: MigrationImportMode,
        occurrenceChoices: Map<String, MigrationOccurrenceChoice>,
    ): MigrationImportResult {
        val ready = prepared.read
        check(!ready.preview.isBlocked) { "迁移包存在冲突，不能导入" }

        val locators = LinkedHashMap<String, String>()
        val relinkReasons = LinkedHashMap<String, String>()
        var pronunciationStaging = MigrationPronunciationMediaStaging()
        try {
            // Song audio and verified pronunciation media are staged before
            // the Room transaction; an interruption deletes only these files.
            restoreAudio(ready.snapshot, prepared.openStream, locators, relinkReasons)
            pronunciationStaging = stagePronunciationMedia(ready.snapshot, prepared.openStream)
            val result = dao.applyImport(
                ready.snapshot,
                mode,
                locators,
                relinkReasons,
                ready.expectedActiveVersions,
                ready.expectedVocabulary,
                occurrenceChoices,
                pronunciationStaging.relativePaths,
            )
            // On MERGE an existing local file may have won; delete only newly
            // created files that the restored graph did not reference.
            val unused = pronunciationStaging.copy(
                createdFiles = pronunciationStaging.createdFiles.filterNot { path ->
                    result.usedPronunciationMediaPaths.any { path.endsWith(File.separator + it) }
                },
            )
            try {
                pronunciationMediaStore.discard(unused)
            } catch (_: Throwable) {
                // Unused staged file cleanup is best-effort; the restore is committed.
            }
            return result
        } catch (failure: Throwable) {
            // The Room transaction has rolled back. Discard only the audio
            // files this attempt staged, never files from earlier restores or
            // unrelated app storage.
            for (locator in locators.values) {
                try {
                    audioStore.discard(locator)
                } catch (cleanupFailure: Throwable) {
                    failure.addSuppressed(cleanupFailure)
                }
            }
            try {
                pronunciationMediaStore.discard(pronunciationStaging)
            } catch (cleanupFailure: Throwable) {
                failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
    }

    /**
     * Stages only verified pronunciation archive entries whose recording
     * declares `mediaIncluded = true`. Missing bytes are never invented.
     */
    private suspend fun stagePronunciationMedia(
        snapshot: MigrationImportSnapshot,
        openStream: () -> InputStream,
    ): MigrationPronunciationMediaStaging {
        if (snapshot.packageValue.sections[MigrationSections.PRONUNCIATION_RECORDINGS] == null) {
            return MigrationPronunciationMediaStaging()
        }
        val recordings = snapshot.pronunciationRecordings.associateBy { it.recordingUuid }
        val requests = snapshot.audioFiles
            .filter { it.sourceKind == MigrationPronunciationMedia.SOURCE_KIND }
            .mapNotNull { entry ->
                val recording = recordings[entry.trackUuid] ?: return@mapNotNull null
                val entryName = entry.entryName ?: return@mapNotNull null
                MigrationPronunciationMediaStageRequest(
                    entryName = entryName,
                    recordingUuid = recording.recordingUuid,
                    language = "", // resolved from the pack or link owner below
                    packUuid = recording.packUuid,
                    expectedSha256 = recording.contentSha256,
                    expectedByteSize = recording.byteSize,
                )
            }
        if (requests.isEmpty()) return MigrationPronunciationMediaStaging()
        val languageByRecording = snapshot.pronunciationLinks.associate { it.recordingUuid to it.language }
            .ifEmpty { snapshot.pronunciationPacks.associate { it.packUuid to it.language } }
        val resolved = requests.map { request ->
            val language = recordings[request.recordingUuid]?.packUuid
                ?.let { packUuid -> snapshot.pronunciationPacks.firstOrNull { it.packUuid == packUuid }?.language }
                ?: languageByRecording[request.recordingUuid]
                ?: "ja"
            request.copy(language = language)
        }
        return pronunciationMediaStore.stageAll(resolved) { name ->
            readArchiveEntry(openStream, name)?.let { ByteArrayInputStream(it) }
        }
    }

    /**
     * Packed audio is copied out before the transaction; a copy that fails at
     * this point becomes a relink state rather than an error or a lost row.
     * Every entry is reopened from the original document, so memory stays flat.
     */
    private suspend fun restoreAudio(
        snapshot: MigrationImportSnapshot,
        openStream: () -> InputStream,
        locators: MutableMap<String, String>,
        reasons: MutableMap<String, String>,
    ) {
        val songAudioFiles = snapshot.audioFiles
            .filter { it.sourceKind != MigrationPronunciationMedia.SOURCE_KIND }
        val packed = songAudioFiles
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
        songAudioFiles
            .filter { it.status != MigrationAudioExport.INCLUDED || it.trackUuid !in locators }
            .forEach { file ->
                reasons.putIfAbsent(
                    file.trackUuid,
                    file.reason ?: "音频未包含在包中，导入后需要重新关联",
                )
            }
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
        // One fresh directory per staged file lets a failed attempt discard
        // exactly the bytes it wrote without touching earlier restores.
        val attemptDirectory = java.io.File(directory, "attempt-" + java.util.UUID.randomUUID())
        check(attemptDirectory.mkdirs() || attemptDirectory.isDirectory) {
            "无法创建迁移音频暂存目录：${attemptDirectory.absolutePath}"
        }
        val target = java.io.File(attemptDirectory, fileName)
        try {
            open().use { input ->
                java.io.FileOutputStream(target).use { output: OutputStream -> input.copyTo(output) }
            }
        } catch (failure: Throwable) {
            runCatching { target.delete() }
            runCatching { attemptDirectory.delete() }
            throw failure
        }
        // Locators are classified by their "file://" prefix elsewhere, so build
        // the URL by hand: File.toURI() yields the "file:/data/..." single-slash
        // form, which would not be recognised as a local file later.
        return "file://" + target.absolutePath
    }

    override suspend fun discard(locator: String) {
        if (!locator.startsWith("file://")) return
        val root = directory.canonicalFile
        val target = java.io.File(locator.removePrefix("file://")).canonicalFile
        require(target.path.startsWith(root.path + java.io.File.separator)) {
            "拒绝删除迁移音频目录之外的文件：$locator"
        }
        if (target.exists() && !target.delete()) return
        val attemptDirectory = target.parentFile
        if (attemptDirectory != null && attemptDirectory.parentFile?.canonicalFile == root) {
            if (attemptDirectory.listFiles()?.isEmpty() == true) {
                attemptDirectory.delete()
            }
        }
    }
}
