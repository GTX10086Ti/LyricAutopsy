package com.lyricautopsy.app.pronunciation

import androidx.room.withTransaction
import com.lyricautopsy.app.data.DictionaryPackageReceiptEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryPlan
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
 *
 * Ticket 13 extends the same seam to `dictionary` and `combined` editions: the
 * dictionary table is planned with the existing V1.3 merge rules, each
 * component is selected independently, and text plus audio commit together with
 * the applied edition and post-merge dictionary revision.
 *
 * Ticket 16 adds management: per-language ordering, disabling, re-enabling and
 * removal of audio packs and/or the language's entire imported dictionary.
 */
class PronunciationPackRepository(
    private val database: LyricAutopsyDatabase,
    private val environment: PronunciationPackEnvironment,
    val limits: StandardPronunciationZipLimits = StandardPronunciationZipLimits.DEFAULT,
    private val failureHook: () -> Unit = {},
) : PronunciationPackManagement {
    private val dao get() = database.pronunciationPackDao()
    private val dictionaryDao get() = database.vocabularyDictionaryDao()
    private val dictionaryRepository = RoomVocabularyDictionaryImportRepository(database)
    private val mutex = Mutex()
    private val inspector = StandardPronunciationPackInspector(environment.audioProbe(), limits)
    private val simpleInspector = SimplePronunciationPackInspector(environment.audioProbe(), limits)

    suspend fun inspect(
        archiveFile: File,
        archiveFileName: String,
        archivePrivateBytes: Long,
        simpleLanguage: SupportedLanguage? = null,
        simpleTargetPackUuid: String? = null,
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
            when (val opened = openPronunciationArchive(source, limits, simpleLanguage)) {
                is PronunciationArchiveOpenOutcome.Rejected -> {
                    runCatching { source.close() }
                    PronunciationPackInspectionOutcome.Rejected(opened.reason)
                }
                // Ticket 14: a simple ZIP waits for the language chosen during
                // preview; nothing was probed and nothing is written.
                is PronunciationArchiveOpenOutcome.NeedsLanguage -> {
                    runCatching { source.close() }
                    PronunciationPackInspectionOutcome.NeedsLanguage(
                        archiveFileName = archiveFileName,
                        fileCount = opened.fileCount,
                        recognizedCount = opened.recognizedCount,
                    )
                }
                is PronunciationArchiveOpenOutcome.Simple -> {
                    val pack = opened.pack
                    try {
                        simpleInspector.inspect(
                            opened = pack,
                            archiveFileName = archiveFileName,
                            archivePath = archiveFile.absolutePath,
                            archivePrivateBytes = archivePrivateBytes,
                            workDir = workDir,
                            candidates = simpleCandidates(pack.language, root),
                            availableBytes = environment.usableBytes(root),
                            targetPackUuid = simpleTargetPackUuid,
                        )
                    } finally {
                        runCatching { pack.archive.close() }
                    }
                }
                is PronunciationArchiveOpenOutcome.Standard -> {
                    val pack = opened.pack
                    try {
                        val manifest = pack.manifest
                        val existingPack = if (manifest.hasAudioComponent) {
                            dao.findStandardPack(manifest.language, manifest.packageId)
                        } else {
                            null
                        }
                        val existing = existingPack?.let {
                            ExistingInstalledPack(
                                pack = it,
                                recordings = dao.recordingsForPack(it.packUuid),
                                rootDir = root,
                            )
                        }
                        // Ticket 13: plan the text merge from the current
                        // imported dictionary; nothing is written here.
                        val dictionaryPlan = pack.dictionary
                            ?.validRows
                            ?.takeIf { it.isNotEmpty() }
                            ?.let { rows -> dictionaryRepository.plan(rows) }
                        val receipt = dao.findDictionaryReceipt(
                            manifest.language,
                            manifest.packageId,
                        )
                        inspector.inspect(
                            opened = pack,
                            archiveFileName = archiveFileName,
                            archivePath = archiveFile.absolutePath,
                            archivePrivateBytes = archivePrivateBytes,
                            workDir = workDir,
                            existing = existing,
                            availableBytes = environment.usableBytes(root),
                            dictionary = pack.dictionary,
                            dictionaryPlan = dictionaryPlan,
                            dictionaryReceipt = receipt,
                            dictionaryRevision = dictionaryDao.dictionaryRevision(
                                manifest.language,
                            ) ?: 0L,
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

    private suspend fun simpleCandidates(
        language: SupportedLanguage,
        root: File,
    ): List<ExistingInstalledPack> = dao.simplePacks(language.tag).map { pack ->
        ExistingInstalledPack(
            pack = pack,
            recordings = dao.recordingsForPack(pack.packUuid),
            rootDir = root,
        )
    }

    /**
     * Ticket 15: a simple archive has no package identity, so the replacement
     * target is chosen explicitly. Re-planning reuses the probed rows and writes
     * nothing, so retained, changed, removed and lost counts follow the choice.
     */
    suspend fun selectSimpleTarget(
        preview: PronunciationPackPreview,
        targetPackUuid: String?,
    ): PronunciationPackInspectionOutcome = withContext(Dispatchers.IO) {
        val simple = preview.simple
            ?: return@withContext PronunciationPackInspectionOutcome.Rejected(
                "当前预览不是简单 ZIP，无法选择替换目标。",
            )
        val root = environment.pronunciationRoot()
        val candidates = simpleCandidates(simple.language, root)
        if (targetPackUuid != null && candidates.none { it.pack.packUuid == targetPackUuid }) {
            return@withContext PronunciationPackInspectionOutcome.Rejected(
                "所选发音包已不存在，请重新预览。",
            )
        }
        PronunciationPackInspectionOutcome.Preview(
            buildSimplePreview(
                language = simple.language,
                archiveFileName = preview.archiveFileName,
                archivePath = preview.archivePath,
                archivePrivateBytes = preview.archivePrivateBytes,
                fileCount = simple.fileCount,
                accepted = preview.accepted,
                rejected = preview.rejected,
                candidates = candidates,
                targetPackUuid = targetPackUuid,
                availableBytes = environment.usableBytes(root),
                generateUuid = { UUID.randomUUID().toString() },
            ),
        )
    }

    /** Installs the edition's preselected components (Ticket 12 call site). */
    suspend fun install(
        preview: PronunciationPackPreview,
        acknowledged: Boolean,
    ): PronunciationPackInstallOutcome =
        install(preview, preview.defaultSelection, acknowledged)

    /** Ticket 15: same preselected components with the whole-pack confirmation. */
    suspend fun install(
        preview: PronunciationPackPreview,
        acknowledged: Boolean,
        replaceConfirmed: Boolean,
    ): PronunciationPackInstallOutcome =
        install(preview, preview.defaultSelection, acknowledged, replaceConfirmed)

    /**
     * Ticket 13: installs exactly the selected components. An empty selection,
     * a missing component, unacknowledged skips or an unconfirmed whole-pack
     * replacement are rejected before anything is staged.
     */
    suspend fun install(
        preview: PronunciationPackPreview,
        selection: ResourceComponentSelection,
        acknowledged: Boolean,
        replaceConfirmed: Boolean = false,
    ): PronunciationPackInstallOutcome {
        val blocker = preview.selectionBlocker(selection)
        if (blocker != null) {
            return PronunciationPackInstallOutcome.Failed(blocker)
        }
        if (preview.requiresAcknowledgement(selection) && !acknowledged) {
            return PronunciationPackInstallOutcome.Failed(
                "请先确认跳过 ${preview.rejectedCount} 个错误文件",
            )
        }
        if (preview.requiresWholePackConfirmation(selection) && !replaceConfirmed) {
            return PronunciationPackInstallOutcome.Failed(
                "请先确认整包替换现有发音包：将失去 ${preview.lostRecordings} 条此前可播放的录音",
            )
        }
        return mutex.withLock {
            withContext(Dispatchers.IO) { installLocked(preview, selection) }
        }
    }

    private suspend fun installLocked(
        preview: PronunciationPackPreview,
        selection: ResourceComponentSelection,
    ): PronunciationPackInstallOutcome {
        val root = environment.pronunciationRoot()
        root.mkdirs()
        val languageTag = preview.language.tag
        val generation = preview.generation
        val stageAudio = selection.audio && preview.needsNewGeneration
        var stagingDir: File? = null
        var promotedDir: File? = null
        try {
            val stagedBytes = if (stageAudio) preview.spaceRequiredBytes else 0L
            if (stagedBytes > 0L && environment.usableBytes(root) < stagedBytes) {
                return PronunciationPackInstallOutcome.Failed(
                    "存储空间不足，需要 ${formatByteSize(stagedBytes)}",
                )
            }
            val finalDir = if (stageAudio) {
                if (generation == null) {
                    return PronunciationPackInstallOutcome.Failed("缺少目标存储目录")
                }
                File(root, "packs/$languageTag/$generation")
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
                    when {
                        isAudioStale(preview, selection) -> {
                            PronunciationPackInstallOutcome.Stale(
                                "发音库在预览后已发生变化，请重新预览。",
                            )
                        }
                        isDictionaryStale(preview, selection) -> {
                            PronunciationPackInstallOutcome.Stale(
                                "词库在预览后已发生变化，请重新预览。",
                            )
                        }
                        else -> {
                            val summary = applyPlan(preview, selection)
                            failureHook()
                            PronunciationPackInstallOutcome.Applied(summary)
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (exception: RuntimeException) {
                PronunciationPackInstallOutcome.Failed(
                    "安装资源包失败，未写入任何更改：" +
                        (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
                )
            }
            if (outcome is PronunciationPackInstallOutcome.Applied) {
                promotedDir = null
                val oldGeneration = preview.existingPack?.generation
                if (selection.audio && oldGeneration != null &&
                    oldGeneration != preview.generation
                ) {
                    val active = runCatching { dao.activeGenerations().toSet() }
                        .getOrDefault(emptySet())
                    if (oldGeneration !in active) {
                        runCatching {
                            File(root, "packs/$languageTag/$oldGeneration")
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
                "安装资源包失败，未写入任何更改：" +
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
            val archive = when (
                val opened = openPronunciationArchive(source, limits, preview.simple?.language)
            ) {
                is PronunciationArchiveOpenOutcome.Rejected -> {
                    runCatching { source.close() }
                    return PronunciationPackInstallOutcome.Failed(
                        "源压缩包不可用：${opened.reason}",
                    )
                }
                is PronunciationArchiveOpenOutcome.NeedsLanguage -> {
                    runCatching { source.close() }
                    return PronunciationPackInstallOutcome.Failed(
                        "源压缩包内容已变化，请重新预览。",
                    )
                }
                is PronunciationArchiveOpenOutcome.Standard -> {
                    if (opened.pack.manifest != preview.manifest) {
                        runCatching { opened.pack.archive.close() }
                        return PronunciationPackInstallOutcome.Failed(
                            "源压缩包内容已变化，请重新预览。",
                        )
                    }
                    opened.pack.archive
                }
                is PronunciationArchiveOpenOutcome.Simple -> {
                    if (preview.simple == null ||
                        opened.pack.language != preview.simple.language
                    ) {
                        runCatching { opened.pack.archive.close() }
                        return PronunciationPackInstallOutcome.Failed(
                            "源压缩包内容已变化，请重新预览。",
                        )
                    }
                    opened.pack.archive
                }
            }
            try {
                val probe = environment.audioProbe()
                for (planned in preview.plannedRecordings) {
                    val accepted = planned.accepted
                    val fileName = planned.relativePath.substringAfterLast('/')
                    val stagedFile = File(stagingDir, fileName)
                    val digest = try {
                        archive.copyEntryTo(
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
                runCatching { archive.close() }
            }
        } catch (exception: ZipFormatException) {
            return PronunciationPackInstallOutcome.Failed(
                "源压缩包不可用：${exception.message ?: "格式无效"}",
            )
        } catch (exception: RuntimeException) {
            return PronunciationPackInstallOutcome.Failed(
                "安装资源包失败，未写入任何更改：" +
                    (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
            )
        } finally {
            runCatching { source.close() }
        }
    }

    private suspend fun isAudioStale(
        preview: PronunciationPackPreview,
        selection: ResourceComponentSelection,
    ): Boolean {
        if (!selection.audio || !preview.hasAudioComponent) return false
        if (preview.simple != null) return isSimpleAudioStale(preview)
        val manifest = requireNotNull(preview.manifest) { "Standard preview without manifest" }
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

    /**
     * Ticket 15: a simple archive keeps no package identity, so an explicit
     * target is rechecked against its installed rows. Without a target the
     * install must not duplicate an inventory that appeared since the preview.
     */
    private suspend fun isSimpleAudioStale(preview: PronunciationPackPreview): Boolean {
        val expected = preview.existingPack
        if (expected == null) {
            val identityKeys = simpleInventory(preview.accepted.map { it.simpleIdentity() })
            return dao.simplePacks(preview.language.tag).any { pack ->
                simpleInventory(dao.recordingsForPack(pack.packUuid).map { it.simpleIdentity() }) ==
                    identityKeys
            }
        }
        val currentPack = dao.simplePacks(preview.language.tag)
            .firstOrNull { it.packUuid == expected.packUuid }
            ?: return true
        if (currentPack != expected) return true
        val currentRows = dao.recordingsForPack(expected.packUuid)
        return currentRows.sortedBy { it.recordingUuid } !=
            preview.existingRecordings.sortedBy { it.recordingUuid }
    }

    private suspend fun isDictionaryStale(
        preview: PronunciationPackPreview,
        selection: ResourceComponentSelection,
    ): Boolean {
        if (!selection.dictionary) return false
        val plan = preview.dictionaryPlan ?: return false
        return dictionaryRepository.isStale(plan)
    }

    private suspend fun applyPlan(
        preview: PronunciationPackPreview,
        selection: ResourceComponentSelection,
    ): PronunciationPackAppliedSummary {
        val manifest = preview.manifest
        val plan = preview.dictionaryPlan
        val applyDictionary = selection.dictionary && plan != null && manifest != null
        var dictionaryRevision: Long? = null
        if (applyDictionary) {
            dictionaryRepository.writeChanges(plan!!)
            dictionaryRepository.bumpRevisions(plan)
            dictionaryRevision = dictionaryDao.dictionaryRevision(manifest!!.language) ?: 0L
            dao.upsertDictionaryReceipt(
                DictionaryPackageReceiptEntity(
                    language = manifest.language,
                    packageId = manifest.packageId,
                    version = manifest.version,
                    appliedRevision = dictionaryRevision,
                ),
            )
        }
        val audioSummary = if (selection.audio && preview.accepted.isNotEmpty()) {
            applyAudio(preview)
        } else {
            null
        }
        return PronunciationPackAppliedSummary(
            language = preview.language.tag,
            packageId = manifest?.packageId,
            version = manifest?.version,
            displayName = preview.displayName,
            packUuid = audioSummary?.pack?.packUuid,
            generation = audioSummary?.pack?.generation,
            recordingCount = if (audioSummary != null) preview.accepted.size else 0,
            installedBytes = if (audioSummary != null) preview.installedBytes else 0L,
            removedRecordings = audioSummary?.removed ?: 0,
            lostRecordings = if (audioSummary != null) preview.lostRecordings else 0,
            rejectedCount = if (selection.audio) preview.rejectedCount else 0,
            noChange = preview.isIdentical,
            audioApplied = audioSummary != null,
            isSimpleArchive = preview.isSimpleArchive,
            dictionaryApplied = applyDictionary,
            dictionaryAdditions = if (applyDictionary) plan!!.additions else 0,
            dictionaryUpdated = if (applyDictionary) plan!!.updated else 0,
            dictionaryRetained = if (applyDictionary) plan!!.retained else 0,
            dictionaryUnresolved = if (applyDictionary) {
                plan!!.unresolved + plan.unresolvedBindings
            } else {
                0
            },
            dictionaryRejectedCount = if (applyDictionary) preview.dictionaryRejectedCount else 0,
            appliedDictionaryRevision = dictionaryRevision,
        )
    }

    private class AppliedAudio(
        val pack: PronunciationPackEntity,
        val removed: Int,
    )

    private suspend fun applyAudio(preview: PronunciationPackPreview): AppliedAudio {
        val manifest = preview.manifest
        val languageTag = preview.language.tag
        val existing = preview.existingPack
        val generation = preview.generation
            ?: error("Missing target generation")
        val pack = if (existing == null) {
            val priority = dao.maxPriority(languageTag) + 1
            PronunciationPackEntity(
                packUuid = preview.proposedPackUuid,
                language = languageTag,
                // A simple ZIP carries no authoritative package ID or version.
                packageId = manifest?.packageId,
                version = manifest?.version,
                displayName = preview.displayName,
                enabled = true,
                priority = priority,
                generation = generation,
            )
        } else {
            existing.copy(
                version = manifest?.version ?: existing.version,
                // A repeat of the same inventory keeps its installed name.
                displayName = if (preview.isIdentical) existing.displayName else preview.displayName,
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
        return AppliedAudio(pack = pack, removed = preview.removedRecordingUuids.size)
    }

    /**
     * Ticket 16: finishes an interrupted update on startup or when the library
     * opens. Staging is always unreferenced; a retired generation is reclaimed
     * only when no pack row and no recording path still points into it, so an
     * active, shared or user-owned file is never deleted.
     */
    suspend fun cleanupUnreferencedFiles() {
        mutex.withLock {
            withContext(Dispatchers.IO) { cleanupLocked() }
        }
    }

    /**
     * Ticket 16: renumbers only [language]'s installed packs. The caller passes
     * the complete ordered uuid list it was shown; a list that no longer matches
     * the installed set is rejected before anything is written, so another
     * language's order and every other pack field stay untouched.
     */
    override suspend fun reorderPacks(
        language: String,
        orderedPackUuids: List<String>,
    ): PackManagementOutcome {
        if (orderedPackUuids.isEmpty() ||
            orderedPackUuids.distinct().size != orderedPackUuids.size
        ) {
            return PackManagementOutcome.Failed("发音包顺序无效，请重新打开发音库。")
        }
        return try {
            database.withTransaction {
                val live = dao.installedPacks(language)
                if (live.map { it.packUuid }.toSet() != orderedPackUuids.toSet()) {
                    return@withTransaction PackManagementOutcome.Failed(
                        "发音包列表已发生变化，请重新打开发音库。",
                    )
                }
                val entities = dao.packsForLanguage(language).associateBy { it.packUuid }
                orderedPackUuids.forEachIndexed { index, packUuid ->
                    val pack = entities[packUuid]
                        ?: return@withTransaction PackManagementOutcome.Failed(
                            "发音包列表已发生变化，请重新打开发音库。",
                        )
                    if (pack.priority != index) {
                        dao.updatePack(pack.copy(priority = index))
                    }
                }
                PackManagementOutcome.Updated
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            PackManagementOutcome.Failed(
                "保存发音包顺序失败，未修改任何内容：" +
                    (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
            )
        }
    }

    /**
     * Ticket 16: disabling suspends the pack's candidates and keeps its priority
     * and every stored preference; enabling restores the same state.
     */
    override suspend fun setPackEnabled(
        packUuid: String,
        enabled: Boolean,
    ): PackManagementOutcome = try {
        database.withTransaction {
            val pack = dao.findPack(packUuid)
                ?: return@withTransaction PackManagementOutcome.Failed(
                    "该发音包已不存在，请重新打开发音库。",
                )
            if (pack.enabled != enabled) dao.updatePack(pack.copy(enabled = enabled))
            PackManagementOutcome.Updated
        }
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (exception: RuntimeException) {
        PackManagementOutcome.Failed(
            "保存发音包状态失败，未修改任何内容：" +
                (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
        )
    }

    /** Ticket 16: read-only snapshot behind every removal preview. */
    override suspend fun removalInventory(language: String): PackRemovalInventory =
        withContext(Dispatchers.IO) {
            PackRemovalInventory(
                language = language,
                languageName = languageDisplayName(language),
                dictionaryEntries = dictionaryDao.countEntriesForLanguage(language),
                dictionaryTextBytes = dictionaryDao.dictionaryTextBytes(language),
                dictionaryReceipts = dao.dictionaryReceipts(language).size,
                dictionaryRevision = dictionaryDao.dictionaryRevision(language) ?: 0L,
                personalRecordings = dao.personalRecordingsForLanguage(language),
                packs = dao.installedPacks(language),
            )
        }

    /**
     * Ticket 16: removes exactly the previewed scopes in one transaction. Audio
     * removal keeps the merged dictionary; dictionary removal keeps the audio
     * and clears only that language's package receipts. A changed inventory is
     * rejected as stale, and only files no row still references are reclaimed
     * after the commit.
     */
    override suspend fun removeSelection(plan: PackRemovalPlan): PackRemovalOutcome {
        plan.blocker?.let { return PackRemovalOutcome.Failed(it) }
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val outcome = try {
                    database.withTransaction {
                        if (isRemovalStale(plan)) {
                            PackRemovalOutcome.Stale(
                                "发音库或词典在预览后已发生变化，请重新打开移除预览。",
                            )
                        } else {
                            applyRemoval(plan)
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (exception: RuntimeException) {
                    PackRemovalOutcome.Failed(
                        "移除资源失败，未修改任何内容：" +
                            (exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"),
                    )
                }
                if (outcome is PackRemovalOutcome.Removed) {
                    runCatching { cleanupLocked() }
                }
                outcome
            }
        }
    }

    private suspend fun applyRemoval(plan: PackRemovalPlan): PackRemovalOutcome {
        val packUuids = plan.selectedPacks.map { it.packUuid }
        val recordings = if (packUuids.isEmpty()) 0 else dao.countRecordingsForPacks(packUuids)
        val removedPacks = if (packUuids.isEmpty()) 0 else dao.deletePacks(packUuids)
        var removedEntries = 0
        var clearedReceipts = 0
        if (plan.namesDictionary) {
            removedEntries = dictionaryDao.deleteEntriesForLanguage(plan.inventory.language)
            // Failure injection point: the rows are gone, the revision and the
            // receipts are not written yet. Throwing rolls back every deletion.
            failureHook()
            dictionaryDao.ensureLanguageState(plan.inventory.language)
            dictionaryDao.bumpDictionaryRevision(plan.inventory.language)
            clearedReceipts = dao.deleteDictionaryReceipts(plan.inventory.language)
        } else {
            failureHook()
        }
        return PackRemovalOutcome.Removed(
            PackRemovalSummary(
                language = plan.inventory.language,
                removedPacks = removedPacks,
                removedRecordings = recordings,
                removedDictionaryEntries = removedEntries,
                clearedDictionaryReceipts = clearedReceipts,
                releasedBytes = plan.estimatedSavingsBytes,
                personalRecordingsRetained = plan.inventory.personalRecordings,
            ),
        )
    }

    private suspend fun isRemovalStale(plan: PackRemovalPlan): Boolean {
        if (plan.selectedPacks.isNotEmpty()) {
            val live = dao.installedPacks(plan.inventory.language).associateBy { it.packUuid }
            for (selected in plan.selectedPacks) {
                val current = live[selected.packUuid] ?: return true
                if (current.generation != selected.generation ||
                    current.displayName != selected.displayName ||
                    current.priority != selected.priority ||
                    current.enabled != selected.enabled ||
                    current.recordingCount != selected.recordingCount ||
                    current.totalBytes != selected.totalBytes
                ) {
                    return true
                }
            }
        }
        if (plan.namesDictionary) {
            if ((dictionaryDao.dictionaryRevision(plan.inventory.language) ?: 0L) !=
                plan.inventory.dictionaryRevision
            ) {
                return true
            }
            if (dictionaryDao.countEntriesForLanguage(plan.inventory.language) !=
                plan.inventory.dictionaryEntries
            ) {
                return true
            }
        }
        return false
    }

    private suspend fun cleanupLocked() {
        val root = environment.pronunciationRoot()
        val staging = File(root, "staging")
        staging.listFiles()?.forEach { entry ->
            runCatching { entry.deleteRecursively() }
        }
        val active = runCatching { dao.activeGenerations().toSet() }
            .getOrDefault(emptySet())
        val referenced = runCatching {
            dao.referencedPaths().mapNotNull { generationDirectoryKey(it) }.toSet()
        }.getOrDefault(emptySet())
        val packsDir = File(root, "packs")
        packsDir.listFiles()?.forEach { languageDir ->
            if (languageDir.isDirectory) {
                languageDir.listFiles()?.forEach { generationDir ->
                    val keep = generationDir.isDirectory && (
                        generationDir.name in active ||
                            (languageDir.name to generationDir.name) in referenced
                        )
                    if (!keep) {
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

/**
 * `packs/<language>/<generation>/<file>` → the generation directory it belongs
 * to. Anything else is not a managed pack file and is never reclaimed.
 */
internal fun generationDirectoryKey(relativePath: String): Pair<String, String>? {
    val parts = relativePath.split('/')
    if (parts.size < 4 || parts[0] != "packs") return null
    val language = parts[1]
    val generation = parts[2]
    if (language.isBlank() || generation.isBlank()) return null
    return language to generation
}
