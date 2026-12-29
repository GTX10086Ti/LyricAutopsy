package com.lyricautopsy.app.pronunciation

import android.content.Context
import androidx.room.withTransaction
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ManagedPersonalAttachmentRow(
    val recordingUuid: String,
    val displayLabel: String,
    val durationMs: Long,
    val relativePath: String?,
    val playable: Boolean,
    val sortOrder: Int,
    val preferred: Boolean,
    val sharedWithOtherTargets: Boolean,
    val readingKey: String?,
)

data class PersonalPronunciationManagementState(
    val owner: LexemePronunciationOwner,
    val headword: String,
    val effectiveReading: String?,
    val attachments: List<ManagedPersonalAttachmentRow>,
)

data class PersonalImportBatchResult(
    val accepted: List<String>,
    val rejected: List<PersonalAudioImportRejection>,
)

sealed interface PersonalPronunciationOutcome {
    data object Updated : PersonalPronunciationOutcome
    data class Failed(val reason: String) : PersonalPronunciationOutcome
}

/**
 * Ticket 21: copy, attach, reorder, rename, star, replace, unlink and share personal
 * recordings. Bytes are reclaimed only when no link references a personal file.
 * Backup v4 personal media round-trip is Ticket 28; this writer persists locally only.
 */
class PersonalPronunciationRepository(
    private val database: LyricAutopsyDatabase,
    private val dao: PronunciationPackDao,
    private val lexemeDao: LexemeDao,
    private val environment: PronunciationPackEnvironment,
    context: Context,
) {
    private val importer = PersonalAudioImport(context, environment)
    private val mutex = Mutex()

    suspend fun loadManagementState(
        owner: LexemePronunciationOwner,
        displayForm: String,
        effectiveReading: String?,
    ): PersonalPronunciationManagementState = withContext(Dispatchers.IO) {
        val root = environment.pronunciationRoot()
        val details = dao.personalRowsForOwner(owner)
        val rows = details.map { row ->
            val file = row.relativePath?.let { File(root, it) }
            val playable = file != null && file.isFile && file.length() > 0L
            val linkCount = dao.countLinksForRecording(row.recordingUuid)
            ManagedPersonalAttachmentRow(
                recordingUuid = row.recordingUuid,
                displayLabel = row.customLabel?.takeIf { it.isNotBlank() } ?: row.label,
                durationMs = dao.recordingByUuid(row.recordingUuid)?.durationMs ?: 0L,
                relativePath = row.relativePath,
                playable = playable,
                sortOrder = row.sortOrder,
                preferred = row.preferred,
                sharedWithOtherTargets = linkCount > 1,
                readingKey = row.readingKey,
            )
        }
        PersonalPronunciationManagementState(
            owner = owner,
            headword = displayForm,
            effectiveReading = effectiveReading,
            attachments = rows,
        )
    }

    suspend fun listShareableRecordings(
        owner: LexemePronunciationOwner,
    ): List<ShareablePersonalRecordingRow> = withContext(Dispatchers.IO) {
        dao.shareablePersonalRecordings(dao.targetIdForOwner(owner))
    }

    suspend fun importFromUris(
        owner: LexemePronunciationOwner,
        displayForm: String,
        uriStrings: List<String>,
        resolveName: (String) -> String,
    ): PersonalImportBatchResult = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (uriStrings.isEmpty()) {
                return@withContext PersonalImportBatchResult(emptyList(), emptyList())
            }
            val staged = mutableListOf<PersonalAudioImportAccepted>()
            val rejected = mutableListOf<PersonalAudioImportRejection>()
            for (uri in uriStrings) {
                val name = resolveName(uri)
                when (val item = importer.importUri(uri, name)) {
                    is PersonalAudioImportItem.Rejected -> rejected += item.rejection
                    is PersonalAudioImportItem.Accepted -> staged += item.file
                }
            }
            if (staged.isEmpty()) {
                return@withContext PersonalImportBatchResult(emptyList(), rejected)
            }
            val root = environment.pronunciationRoot()
            val acceptedUuids = mutableListOf<String>()
            try {
                database.withTransaction {
                    val targetId = dao.ensureTargetForOwner(owner, displayForm)
                    var nextOrder = dao.personalRowsForOwner(owner).maxOfOrNull { it.sortOrder } ?: -1
                    for (file in staged) {
                        nextOrder += 1
                        val readingKey = pronunciationReadingKey(owner.reading)
                        dao.insertRecordings(
                            listOf(
                                PronunciationRecordingEntity(
                                    recordingUuid = file.recordingUuid,
                                    packUuid = null,
                                    sourceId = null,
                                    normalizedForm = owner.normalizedForm,
                                    readingKey = readingKey,
                                    label = file.label,
                                    sourceOrder = 0,
                                    contentSha256 = file.contentSha256,
                                    byteSize = file.byteSize,
                                    durationMs = file.durationMs,
                                    relativePath = file.relativePath,
                                ),
                            ),
                        )
                        dao.insertLink(
                            PronunciationLinkEntity(
                                targetId = targetId,
                                recordingUuid = file.recordingUuid,
                                kind = RoomLexemePronunciationPreferences.KIND_PERSONAL,
                                customLabel = null,
                                sortOrder = nextOrder,
                                preferred = null,
                            ),
                        )
                        acceptedUuids += file.recordingUuid
                    }
                }
            } catch (exception: RuntimeException) {
                staged.forEach { file ->
                    runCatching { File(root, file.relativePath).delete() }
                }
                rejected += PersonalAudioImportRejection(
                    displayName = staged.first().label,
                    reason = exception.message ?: "无法保存导入结果",
                )
                return@withContext PersonalImportBatchResult(emptyList(), rejected)
            }
            PersonalImportBatchResult(acceptedUuids, rejected)
        }
    }

    suspend fun renameLabel(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
        label: String,
    ): PersonalPronunciationOutcome = mutateLink(owner, recordingUuid) { targetId ->
        val trimmed = label.trim()
        if (trimmed.isEmpty()) {
            return@mutateLink PersonalPronunciationOutcome.Failed("名称不能为空")
        }
        dao.updateLinkCustomLabel(targetId, recordingUuid, trimmed)
        PersonalPronunciationOutcome.Updated
    }

    suspend fun moveToPosition(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
        newIndex: Int,
    ): PersonalPronunciationOutcome = mutex.withLock {
        try {
            database.withTransaction {
                val targetId = dao.targetIdForOwner(owner)
                    ?: return@withTransaction PersonalPronunciationOutcome.Failed("尚未添加个人录音")
                val rows = dao.personalRowsForOwner(owner).toMutableList()
                val currentIndex = rows.indexOfFirst { it.recordingUuid == recordingUuid }
                if (currentIndex < 0) {
                    return@withTransaction PersonalPronunciationOutcome.Failed("录音不存在")
                }
                val clamped = newIndex.coerceIn(0, rows.lastIndex)
                if (clamped == currentIndex) return@withTransaction PersonalPronunciationOutcome.Updated
                val moved = rows.removeAt(currentIndex)
                rows.add(clamped, moved)
                rows.forEachIndexed { index, row ->
                    dao.updateLinkSortOrder(targetId, row.recordingUuid, index)
                }
                PersonalPronunciationOutcome.Updated
            }
        } catch (exception: RuntimeException) {
            PersonalPronunciationOutcome.Failed(exception.message ?: "无法调整顺序")
        }
    }

    suspend fun unlink(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
    ): PersonalPronunciationOutcome = mutex.withLock {
        withContext(Dispatchers.IO) {
            val reclaimPath = try {
                database.withTransaction {
                    val targetId = dao.targetIdForOwner(owner)
                        ?: return@withTransaction null
                    dao.deleteLink(targetId, recordingUuid)
                    if (dao.countLinksForRecording(recordingUuid) == 0) {
                        val path = dao.recordingByUuid(recordingUuid)?.relativePath
                        dao.deleteRecording(recordingUuid)
                        path
                    } else {
                        null
                    }
                }
            } catch (exception: RuntimeException) {
                return@withContext PersonalPronunciationOutcome.Failed(
                    exception.message ?: "无法解除绑定",
                )
            }
            reclaimPath?.let { relative ->
                runCatching { File(environment.pronunciationRoot(), relative).delete() }
            }
            PersonalPronunciationOutcome.Updated
        }
    }

    /**
     * Shares an existing managed file with another owner by adding a PERSONAL link.
     * The bytes stay at the original path.
     */
    suspend fun shareExistingRecording(
        owner: LexemePronunciationOwner,
        displayForm: String,
        recordingUuid: String,
        customLabel: String? = null,
    ): PersonalPronunciationOutcome = mutex.withLock {
        try {
            database.withTransaction {
                dao.recordingByUuid(recordingUuid)
                    ?: return@withTransaction PersonalPronunciationOutcome.Failed("录音不存在")
                val targetId = dao.ensureTargetForOwner(owner, displayForm)
                if (dao.linkForTarget(targetId, recordingUuid) != null) {
                    return@withTransaction PersonalPronunciationOutcome.Failed("该录音已绑定到此词条")
                }
                val nextOrder = dao.personalRowsForOwner(owner).maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
                dao.insertLink(
                    PronunciationLinkEntity(
                        targetId = targetId,
                        recordingUuid = recordingUuid,
                        kind = RoomLexemePronunciationPreferences.KIND_PERSONAL,
                        customLabel = customLabel?.trim()?.takeIf { it.isNotEmpty() },
                        sortOrder = nextOrder,
                        preferred = null,
                    ),
                )
                PersonalPronunciationOutcome.Updated
            }
        } catch (exception: RuntimeException) {
            PersonalPronunciationOutcome.Failed(exception.message ?: "无法共享录音")
        }
    }

    suspend fun replaceAttachment(
        owner: LexemePronunciationOwner,
        displayForm: String,
        recordingUuid: String,
        newUri: String,
        resolveName: (String) -> String,
    ): PersonalPronunciationOutcome = mutex.withLock {
        withContext(Dispatchers.IO) {
            val oldUuid = recordingUuid
            when (val item = importer.importUri(newUri, resolveName(newUri))) {
                is PersonalAudioImportItem.Rejected ->
                    return@withContext PersonalPronunciationOutcome.Failed(item.rejection.reason)
                is PersonalAudioImportItem.Accepted -> {
                    val newFile = item.file
                    val root = environment.pronunciationRoot()
                    val transaction = try {
                        database.withTransaction {
                            val targetId = dao.targetIdForOwner(owner)
                                ?: return@withTransaction TransactionReplace.Failed("尚未添加个人录音")
                            val oldLink = dao.linkForTarget(targetId, oldUuid)
                                ?: return@withTransaction TransactionReplace.Failed("录音不存在")
                            val readingKey = pronunciationReadingKey(owner.reading)
                            dao.insertRecordings(
                                listOf(
                                    PronunciationRecordingEntity(
                                        recordingUuid = newFile.recordingUuid,
                                        packUuid = null,
                                        sourceId = null,
                                        normalizedForm = owner.normalizedForm,
                                        readingKey = readingKey,
                                        label = newFile.label,
                                        sourceOrder = 0,
                                        contentSha256 = newFile.contentSha256,
                                        byteSize = newFile.byteSize,
                                        durationMs = newFile.durationMs,
                                        relativePath = newFile.relativePath,
                                    ),
                                ),
                            )
                            dao.insertLink(
                                PronunciationLinkEntity(
                                    targetId = targetId,
                                    recordingUuid = newFile.recordingUuid,
                                    kind = oldLink.kind,
                                    customLabel = oldLink.customLabel,
                                    sortOrder = oldLink.sortOrder,
                                    preferred = oldLink.preferred,
                                ),
                            )
                            dao.deleteLink(targetId, oldUuid)
                            val reclaim = if (dao.countLinksForRecording(oldUuid) == 0) {
                                val path = dao.recordingByUuid(oldUuid)?.relativePath
                                dao.deleteRecording(oldUuid)
                                path
                            } else {
                                null
                            }
                            TransactionReplace.Success(reclaim)
                        }
                    } catch (exception: RuntimeException) {
                        runCatching { File(root, newFile.relativePath).delete() }
                        return@withContext PersonalPronunciationOutcome.Failed(
                            exception.message ?: "无法替换录音",
                        )
                    }
                    when (transaction) {
                        is TransactionReplace.Failed ->
                            return@withContext PersonalPronunciationOutcome.Failed(transaction.reason)
                        is TransactionReplace.Success -> {
                            transaction.reclaimRelativePath?.let { relative ->
                                runCatching { File(environment.pronunciationRoot(), relative).delete() }
                            }
                            PersonalPronunciationOutcome.Updated
                        }
                    }
                }
            }
        }
    }

    suspend fun setPreferred(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
        starred: Boolean,
        preferences: LexemePronunciationPreferences,
    ): PersonalPronunciationOutcome = withContext(Dispatchers.IO) {
        val result = if (starred) {
            preferences.setPreferred(owner, recordingUuid)
        } else {
            preferences.clearPreferred(owner, recordingUuid)
        }
        when (result) {
            PreferenceMutationResult.Updated -> PersonalPronunciationOutcome.Updated
            is PreferenceMutationResult.Failed -> PersonalPronunciationOutcome.Failed(result.reason)
        }
    }

    private sealed interface TransactionReplace {
        data class Success(val reclaimRelativePath: String?) : TransactionReplace
        data class Failed(val reason: String) : TransactionReplace
    }

    private suspend fun mutateLink(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
        block: suspend (Long) -> PersonalPronunciationOutcome,
    ): PersonalPronunciationOutcome = mutex.withLock {
        try {
            database.withTransaction {
                val targetId = dao.targetIdForOwner(owner)
                    ?: return@withTransaction PersonalPronunciationOutcome.Failed("尚未添加个人录音")
                if (dao.linkForTarget(targetId, recordingUuid) == null) {
                    return@withTransaction PersonalPronunciationOutcome.Failed("录音不存在")
                }
                block(targetId)
            }
        } catch (exception: RuntimeException) {
            PersonalPronunciationOutcome.Failed(exception.message ?: "操作失败")
        }
    }
}