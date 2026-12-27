package com.lyricautopsy.app.pronunciation

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Ticket 12: inspect a standard pronunciation ZIP without touching installed
 * content, then stage accepted audio into a fresh private generation directory
 * and publish the new index in one Room transaction.
 */
class PronunciationPackRepository(
    private val database: LyricAutopsyDatabase,
    private val environment: PronunciationPackEnvironment,
    val limits: StandardPronunciationZipLimits = StandardPronunciationZipLimits.DEFAULT,
    private val failureHook: () -> Unit = {},
) {
    private val dao get() = database.pronunciationPackDao()
    private val mutex = Mutex()
    private val inspector = StandardPronunciationPackInspector(environment.audioProbe(), limits)

    suspend fun inspect(
        archiveFile: File,
        archiveFileName: String,
        archivePrivateBytes: Long,
    ): PronunciationPackInspectionOutcome = withContext(Dispatchers.IO) {
        val root = environment.pronunciationRoot()
        val workDir = File(environment.cacheWorkRoot(), "inspect-${UUID.randomUUID()}")
        workDir.mkdirs()
        val source = try {
            FileZipByteSource(archiveFile)
        } catch (exception: RuntimeException) {
            workDir.deleteRecursively()
            return@withContext PronunciationPackInspectionOutcome.Rejected(
                "无法读取压缩包：${exception.message ?: "文件不可读"}",
            )
        }
        try {
            when (val opened = openStandardPronunciationPack(source, limits)) {
                is PronunciationPackOpenOutcome.Rejected -> {
                    runCatching { source.close() }
                    PronunciationPackInspectionOutcome.Rejected(opened.reason)
                }
                is PronunciationPackOpenOutcome.Opened -> {
                    val pack = opened.pack
                    try {
                        val manifest = pack.manifest
                        val existingPack = dao.findStandardPack(manifest.language, manifest.packageId)
                        val existing = existingPack?.let {
                            ExistingInstalledPack(
                                pack = it,
                                recordings = dao.recordingsForPack(it.packUuid),
                                rootDir = root,
                            )
                        }
                        inspector.inspect(
                            opened = pack,
                            archiveFileName = archiveFileName,
                            archivePath = archiveFile.absolutePath,
                            archivePrivateBytes = archivePrivateBytes,
                            workDir = workDir,
                            existing = existing,
                            availableBytes = environment.usableBytes(root),
                        )
                    } finally {
                        runCatching { pack.archive.close() }
                    }
                }
            }
        } catch (exception: ZipFormatException) {
            PronunciationPackInspectionOutcome.Rejected(
                exception.message ?: "压缩包格式无效",
            )
        } catch (exception: RuntimeException) {
            PronunciationPackInspectionOutcome.Rejected(
                "无法检查压缩包：${exception.message ?: "未知错误"}",
            )
        } finally {
            workDir.deleteRecursively()
        }
    }

    suspend fun install(
        preview: PronunciationPackPreview,
        acknowledged: Boolean,
    ): PronunciationPackInstallOutcome {
        if (preview.spaceBlocked) {
            return PronunciationPackInstallOutcome.Failed(
                "存储空间不足，需要 ${formatByteSize(preview.spaceRequiredBytes)}",
            )
        }
        if (preview.requiresAcknowledgement && !acknowledged) {
            return PronunciationPackInstallOutcome.Failed(
                "请先确认跳过 ${preview.rejectedCount} 个错误文件",
            )
        }
        if (!preview.canInstall) {
            return PronunciationPackInstallOutcome.Failed("没有可安装的录音文件")
        }
        return mutex.withLock {
            withContext(Dispatchers.IO) { installLocked(preview) }
        }
    }

    private suspend fun installLocked(
        preview: PronunciationPackPreview,
    ): PronunciationPackInstallOutcome {
        val root = environment.pronunciationRoot()
        root.mkdirs()
        val manifest = preview.manifest
        val generation = preview.generation
        var stagingDir: File? = null
        var promotedDir: File? = null
        try {
            val stagedBytes = preview.spaceRequiredBytes
            if (stagedBytes > 0L && environment.usableBytes(root) < stagedBytes) {
                return PronunciationPackInstallOutcome.Failed(
                    "存储空间不足，需要 ${formatByteSize(stagedBytes)}",
                )
            }
            val finalDir = if (preview.needsNewGeneration) {
                if (generation == null) {
                    return PronunciationPackInstallOutcome.Failed("缺少目标存储目录")
                }
                File(root, "packs/${manifest.language}/$generation")
            } else {
                null
            }
            if (finalDir != null) {
                if (finalDir.exists()) {
                    return PronunciationPackInstallOutcome.Failed("目标存储目录已存在，请重新预览")
                }
                val staging = File(root, "staging/${UUID.randomUUID()}")
                stagingDir = staging
                staging.mkdirs()
                val sourceFile = File(preview.archivePath)
                if (!sourceFile.isFile) {
                    return PronunciationPackInstallOutcome.Failed("源压缩包不可用，请重新选择。")
                }
                val stageOutcome = stageFiles(
                    sourceFile = sourceFile,
                    preview = preview,
                    stagingDir = staging,
                    finalDir = finalDir,
                )
                if (stageOutcome != null) {
                    stagingDir?.deleteRecursively()
                    stagingDir = null
                    return stageOutcome
                }
                stagingDir = null
                promotedDir = finalDir
            }
            val outcome: PronunciationPackInstallOutcome = try {
                database.withTransaction {
                    if (isStale(preview)) {
                        PronunciationPackInstallOutcome.Stale(
                            "发音库在预览后已发生变化，请重新预览。",
                        )
                    } else {
                        val summary = applyPlan(preview)
                        failureHook()
                        PronunciationPackInstallOutcome.Applied(summary)
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                PronunciationPackInstallOutcome.Failed(
                    "安装发音包失败，未写入任何更改：" +
                        (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
                )
            }
            if (outcome is PronunciationPackInstallOutcome.Applied) {
                promotedDir = null
                val oldGeneration = preview.existingPack?.generation
                if (oldGeneration != null && oldGeneration != preview.generation) {
                    val active = runCatching { dao.activeGenerations().toSet() }
                        .getOrDefault(emptySet())
                    if (oldGeneration !in active) {
                        runCatching {
                            File(root, "packs/${manifest.language}/$oldGeneration")
                                .deleteRecursively()
                        }
                    }
                }
                return outcome
            }
            promotedDir?.deleteRecursively()
            stagingDir?.deleteRecursively()
            return outcome
        } catch (cancellation: CancellationException) {
            promotedDir?.deleteRecursively()
            stagingDir?.deleteRecursively()
            throw cancellation
        } catch (exception: RuntimeException) {
            promotedDir?.deleteRecursively()
            stagingDir?.deleteRecursively()
            return PronunciationPackInstallOutcome.Failed(
                "安装发音包失败，未写入任何更改：" +
                    (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
            )
        }
    }

    /**
     * Streams accepted audio into [stagingDir], verifies bytes, digest, duration
     * and readability, then promotes the directory to [finalDir]. Returns null on
     * success or the failure outcome.
     */
    private fun stageFiles(
        sourceFile: File,
        preview: PronunciationPackPreview,
        stagingDir: File,
        finalDir: File,
    ): PronunciationPackInstallOutcome? {
        val source = try {
            FileZipByteSource(sourceFile)
        } catch (exception: RuntimeException) {
            return PronunciationPackInstallOutcome.Failed(
                "无法读取源压缩包：${exception.message ?: "文件不可读"}",
            )
        }
        try {
            when (val opened = openStandardPronunciationPack(source, limits)) {
                is PronunciationPackOpenOutcome.Rejected -> {
                    runCatching { source.close() }
                    return PronunciationPackInstallOutcome.Failed(
                        "源压缩包不可用：${opened.reason}",
                    )
                }
                is PronunciationPackOpenOutcome.Opened -> {
                    val pack = opened.pack
                    try {
                        if (pack.manifest != preview.manifest) {
                            return PronunciationPackInstallOutcome.Failed(
                                "源压缩包内容已变化，请重新预览。",
                            )
                        }
                        val probe = environment.audioProbe()
                        for (planned in preview.plannedRecordings) {
                            val accepted = planned.accepted
                            val fileName = planned.relativePath.substringAfterLast('/')
                            val stagedFile = File(stagingDir, fileName)
                            val digest = try {
                                pack.archive.copyEntryTo(
                                    accepted.audioPath,
                                    stagedFile,
                                    limits.maxSingleAudioBytes,
                                )
                            } catch (exception: ZipFormatException) {
                                return PronunciationPackInstallOutcome.Failed(
                                    "读取音频失败：${exception.message ?: accepted.audioPath}",
                                )
                            } catch (_: ArchiveEntryMissingException) {
                                return PronunciationPackInstallOutcome.Failed(
                                    "源压缩包缺少音频文件：${accepted.audioPath}",
                                )
                            }
                            if (digest.sha256 != accepted.contentSha256 ||
                                digest.byteSize != accepted.byteSize
                            ) {
                                return PronunciationPackInstallOutcome.Failed(
                                    "源压缩包内容已变化，请重新预览。",
                                )
                            }
                            if (!stagedFile.isFile || !stagedFile.canRead() ||
                                stagedFile.length() != accepted.byteSize
                            ) {
                                return PronunciationPackInstallOutcome.Failed(
                                    "暂存音频校验失败：文件不可读",
                                )
                            }
                            when (val probeResult = probe.probe(stagedFile)) {
                                is PronunciationAudioProbeResult.Unplayable ->
                                    return PronunciationPackInstallOutcome.Failed(
                                        "暂存音频无法解码：${probeResult.reason}",
                                    )
                                is PronunciationAudioProbeResult.Playable -> {
                                    if (probeResult.durationMs != accepted.durationMs) {
                                        return PronunciationPackInstallOutcome.Failed(
                                            "暂存音频校验失败：时长不一致",
                                        )
                                    }
                                }
                            }
                        }
                        val stagedCount = stagingDir.listFiles()?.count { it.isFile } ?: 0
                        if (stagedCount != preview.plannedRecordings.size) {
                            return PronunciationPackInstallOutcome.Failed("暂存文件数量不一致")
                        }
                        finalDir.parentFile?.mkdirs()
                        if (finalDir.exists()) {
                            return PronunciationPackInstallOutcome.Failed("目标存储目录已存在，请重新预览")
                        }
                        if (!stagingDir.renameTo(finalDir)) {
                            return PronunciationPackInstallOutcome.Failed("无法发布暂存文件")
                        }
                        return null
                    } finally {
                        runCatching { pack.archive.close() }
                    }
                }
            }
        } catch (exception: ZipFormatException) {
            return PronunciationPackInstallOutcome.Failed(
                "源压缩包不可用：${exception.message ?: "格式无效"}",
            )
        } catch (exception: RuntimeException) {
            return PronunciationPackInstallOutcome.Failed(
                "安装发音包失败，未写入任何更改：" +
                    (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
            )
        } finally {
            runCatching { source.close() }
        }
    }

    private suspend fun isStale(preview: PronunciationPackPreview): Boolean {
        val manifest = preview.manifest
        val currentPack = dao.findStandardPack(manifest.language, manifest.packageId)
        val expected = preview.existingPack
        if (expected == null) {
            return currentPack != null
        }
        if (currentPack != expected) return true
        val currentRows = dao.recordingsForPack(expected.packUuid)
        return currentRows.sortedBy { it.recordingUuid } !=
            preview.existingRecordings.sortedBy { it.recordingUuid }
    }

    private suspend fun applyPlan(
        preview: PronunciationPackPreview,
    ): PronunciationPackAppliedSummary {
        val manifest = preview.manifest
        val existing = preview.existingPack
        val generation = preview.generation
            ?: error("Missing target generation")
        val pack = if (existing == null) {
            val priority = dao.maxPriority(manifest.language) + 1
            PronunciationPackEntity(
                packUuid = preview.proposedPackUuid,
                language = manifest.language,
                packageId = manifest.packageId,
                version = manifest.version,
                displayName = manifest.name,
                enabled = true,
                priority = priority,
                generation = generation,
            )
        } else {
            existing.copy(
                version = manifest.version,
                displayName = manifest.name,
                generation = generation,
            )
        }
        if (existing == null) {
            dao.insertPack(pack)
        } else {
            dao.updatePack(pack)
        }
        for (recordingUuid in preview.removedRecordingUuids) {
            dao.deleteRecording(recordingUuid)
        }
        val existingByUuid = preview.existingRecordings.associateBy { it.recordingUuid }
        val newRows = ArrayList<PronunciationRecordingEntity>()
        for (planned in preview.plannedRecordings) {
            val accepted = planned.accepted
            val entity = PronunciationRecordingEntity(
                recordingUuid = planned.recordingUuid,
                packUuid = pack.packUuid,
                sourceId = accepted.sourceId,
                normalizedForm = accepted.normalizedForm,
                readingKey = accepted.readingKey,
                label = accepted.label,
                sourceOrder = accepted.sourceOrder,
                contentSha256 = accepted.contentSha256,
                byteSize = accepted.byteSize,
                durationMs = accepted.durationMs,
                relativePath = planned.relativePath,
            )
            val old = existingByUuid[planned.recordingUuid]
            if (planned.preservedExisting && old != null) {
                dao.updateRecording(entity)
            } else {
                newRows += entity
            }
        }
        if (newRows.isNotEmpty()) {
            dao.insertRecordings(newRows)
        }
        return PronunciationPackAppliedSummary(
            language = manifest.language,
            packageId = manifest.packageId,
            version = manifest.version,
            displayName = manifest.name,
            packUuid = pack.packUuid,
            generation = generation,
            recordingCount = preview.accepted.size,
            installedBytes = preview.installedBytes,
            removedRecordings = preview.removedRecordingUuids.size,
            rejectedCount = preview.rejectedCount,
            noChange = preview.isIdentical,
        )
    }

    /** Discards unreferenced staging and retired generation directories on restart. */
    suspend fun cleanupUnreferencedFiles() {
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val root = environment.pronunciationRoot()
                val staging = File(root, "staging")
                staging.listFiles()?.forEach { entry ->
                    runCatching { entry.deleteRecursively() }
                }
                val active = runCatching { dao.activeGenerations().toSet() }
                    .getOrDefault(emptySet())
                val packsDir = File(root, "packs")
                packsDir.listFiles()?.forEach { languageDir ->
                    if (languageDir.isDirectory) {
                        languageDir.listFiles()?.forEach { generationDir ->
                            if (generationDir.name !in active) {
                                runCatching { generationDir.deleteRecursively() }
                            }
                        }
                        if (languageDir.listFiles()?.isEmpty() == true) {
                            runCatching { languageDir.delete() }
                        }
                    }
                }
                val workRoot = runCatching { environment.cacheWorkRoot() }.getOrNull()
                workRoot?.let { cacheRoot ->
                    File(cacheRoot, "archives").listFiles()?.forEach { archive ->
                        runCatching { archive.deleteRecursively() }
                    }
                    cacheRoot.listFiles()?.forEach { entry ->
                        if (entry.isDirectory && entry.name.startsWith("inspect-")) {
                            runCatching { entry.deleteRecursively() }
                        }
                    }
                }
            }
        }
    }
}
