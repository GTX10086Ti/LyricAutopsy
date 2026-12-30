package com.lyricautopsy.app.migration

import com.lyricautopsy.app.pronunciation.PronunciationPackEnvironment
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/** One verified pronunciation media entry to stage before applying the graph. */
data class MigrationPronunciationMediaStageRequest(
    val entryName: String,
    val recordingUuid: String,
    val language: String,
    val packUuid: String?,
    val expectedSha256: String,
    val expectedByteSize: Long,
)

/** Result of staging verified bytes into private managed storage. */
data class MigrationPronunciationMediaStaging(
    /** recordingUuid -> managed relativePath to reference from the DB. */
    val relativePaths: Map<String, String> = emptyMap(),
    /** Absolute paths newly created by this attempt; deleted on rollback or disuse. */
    val createdFiles: List<String> = emptyList(),
    /** Attempt directories that should not survive the restore. */
    val attemptDirectories: List<String> = emptyList(),
)

/**
 * Stages verified pronunciation bytes before the Room transaction. Nothing is
 * ever deleted except files this very attempt created under the private
 * pronunciation root, so a cancelled or failed restore cannot remove existing
 * local files.
 */
interface MigrationPronunciationMediaImportStore {
    suspend fun stageAll(
        requests: List<MigrationPronunciationMediaStageRequest>,
        openEntry: (entryName: String) -> InputStream?,
    ): MigrationPronunciationMediaStaging

    suspend fun discard(staging: MigrationPronunciationMediaStaging)
}

/** No-op seam for previews and legacy JVM tests. */
object NoOpMigrationPronunciationMediaImportStore : MigrationPronunciationMediaImportStore {
    override suspend fun stageAll(
        requests: List<MigrationPronunciationMediaStageRequest>,
        openEntry: (entryName: String) -> InputStream?,
    ): MigrationPronunciationMediaStaging = MigrationPronunciationMediaStaging()

    override suspend fun discard(staging: MigrationPronunciationMediaStaging) = Unit
}

/**
 * Copies verified ZIP entries into the app's private `filesDir/pronunciation`
 * generations. Personal files land at `personal/<recordingUuid>.<ext>`; pack
 * files land in a fresh `packs/<language>/<attemptId>/<recordingUuid>.<ext>`
 * generation so compatible pack identities can be reconciled without touching
 * an existing generation's files.
 */
class FileMigrationPronunciationMediaImportStore(
    private val environment: PronunciationPackEnvironment,
) : MigrationPronunciationMediaImportStore {
    override suspend fun stageAll(
        requests: List<MigrationPronunciationMediaStageRequest>,
        openEntry: (entryName: String) -> InputStream?,
    ): MigrationPronunciationMediaStaging {
        if (requests.isEmpty()) return MigrationPronunciationMediaStaging()
        val root = environment.pronunciationRoot().canonicalFile
        val attemptId = UUID.randomUUID().toString()
        val attemptDirectory = File(root, "$ATTEMPT_PREFIX$attemptId")
        check(attemptDirectory.mkdirs() || attemptDirectory.isDirectory) {
            "无法创建发音媒体暂存目录：${attemptDirectory.absolutePath}"
        }
        val relativePaths = LinkedHashMap<String, String>()
        val createdFiles = mutableListOf<String>()
        try {
            for (request in requests) {
                val input = openEntry(request.entryName)
                    ?: throw MigrationContainerException("发音媒体条目 ${request.entryName} 不在压缩包内")
                val ext = request.entryName.substringAfterLast('.', "")
                    .lowercase()
                    .takeIf { it.isNotBlank() && it.all { char -> char.isLetterOrDigit() } }
                    ?: "bin"
                val relativePath = if (request.packUuid == null) {
                    "personal/${request.recordingUuid}.$ext"
                } else {
                    "packs/${request.language}/$attemptId/${request.recordingUuid}.$ext"
                }
                val target = File(root, relativePath)
                require(target.canonicalFile.path.startsWith(root.path + File.separator)) {
                    "拒绝写入发音根目录之外的文件：$relativePath"
                }
                val staged = File(attemptDirectory, "${request.recordingUuid}.$ext")
                val digest = copyAndVerify(input, staged, request.expectedByteSize)
                check(digest.first == request.expectedByteSize && digest.second == request.expectedSha256) {
                    "发音媒体条目 ${request.entryName} 校验失败，导入已取消"
                }
                if (target.isFile && sha256Of(target) == request.expectedSha256) {
                    // Keep the existing local file byte-for-byte on merge.
                    relativePaths[request.recordingUuid] = relativePath
                    continue
                }
                target.parentFile?.mkdirs()
                staged.copyTo(target, overwrite = true)
                createdFiles += target.absolutePath
                relativePaths[request.recordingUuid] = relativePath
            }
            return MigrationPronunciationMediaStaging(
                relativePaths = relativePaths,
                createdFiles = createdFiles,
                attemptDirectories = listOf(attemptDirectory.absolutePath),
            )
        } catch (failure: Throwable) {
            createdFiles.forEach { path -> runCatching { File(path).delete() } }
            runCatching { attemptDirectory.deleteRecursively() }
            throw failure
        }
    }

    override suspend fun discard(staging: MigrationPronunciationMediaStaging) {
        val root = environment.pronunciationRoot().canonicalFile
        for (path in staging.createdFiles) {
            val target = File(path).canonicalFile
            if (target.path.startsWith(root.path + File.separator)) {
                runCatching { target.delete() }
                // Remove an emptied fresh pack generation directory.
                val parent = target.parentFile
                val grandParent = parent?.parentFile
                if (parent != null && grandParent != null &&
                    grandParent.canonicalFile == File(root, "packs").canonicalFile &&
                    parent.listFiles()?.isEmpty() == true
                ) {
                    runCatching { parent.delete() }
                }
            }
        }
        for (path in staging.attemptDirectories) {
            val directory = File(path).canonicalFile
            if (directory.name.startsWith(ATTEMPT_PREFIX) &&
                directory.parentFile?.canonicalFile == root
            ) {
                runCatching { directory.deleteRecursively() }
            }
        }
    }

    private fun copyAndVerify(
        input: InputStream,
        destination: File,
        expectedByteSize: Long,
    ): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        input.use { source ->
            FileOutputStream(destination).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                    output.write(buffer, 0, read)
                    size += read
                    check(size <= expectedByteSize) { "发音媒体条目字节数超过记录值" }
                }
            }
        }
        return size to digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val ATTEMPT_PREFIX = "migration-restore-attempt-"
    }
}
