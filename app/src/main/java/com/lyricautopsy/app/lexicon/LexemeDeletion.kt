package com.lyricautopsy.app.lexicon

import androidx.room.withTransaction
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.library.SongDisplayName
import java.io.File
import kotlinx.coroutines.CancellationException

/** One lyric occurrence that would lose its link before the lexeme is deleted. */
data class DeletionOccurrenceImpact(
    val occurrenceId: Long,
    val lexemeId: Long,
    val lyricLineId: Long,
    val trackId: Long,
    val songTitle: String,
    val versionUuid: String,
    val versionDisplayName: String?,
    val versionActive: Boolean,
    val lineKey: String,
    val lineOrder: Int,
    val lineText: String,
    val translationText: String?,
    val lineStartMs: Long,
    val lineEndMs: Long,
    val utf16Start: Int,
    val utf16End: Int,
    val surface: String,
    val language: String,
    val manuallyAssigned: Boolean,
    val legacySpanSlot: Long,
    val contextualMeaning: String?,
    val provenance: String?,
    val clipIds: List<Long> = emptyList(),
)

/** A saved practice clip anchored to one affected occurrence; text and timing survive. */
data class DeletionClipImpact(
    val clipId: Long,
    val externalUuid: String,
    val name: String,
    val occurrenceId: Long?,
    val trackId: Long,
    val lineKey: String,
    val contextText: String,
    val selectedText: String?,
    val startMs: Long,
    val endMs: Long,
    val source: String,
)

/** One affected song with active and inactive version counts and labels. */
data class DeletionSongImpact(
    val trackId: Long,
    val songTitle: String,
    val occurrenceCount: Int,
    val activeOccurrenceCount: Int,
    val inactiveOccurrenceCount: Int,
    val versionLabels: List<String>,
)

data class DeletionCorrectionImpact(
    val field: String,
    val value: String,
)

/** Personal annotations and the study preference deleted with the lexeme. */
data class DeletionPersonalImpact(
    val note: String?,
    val familiarity: String?,
    val hidden: Boolean,
    val tags: List<String>,
    val corrections: List<DeletionCorrectionImpact>,
    val studyPreference: String?,
    val pronunciationFlagged: Boolean,
    val readingNote: String?,
    val pendingRequestCount: Int,
)

data class DeletionReviewStateImpact(
    val lastRating: String,
    val reviewCount: Int,
    val lastReviewedAt: Long,
    val dueAt: Long,
)

/** Review history of the deleted lexeme only; other histories stay intact. */
data class DeletionHistoryImpact(
    val reviewEventCount: Int,
    val ratingSummary: List<String>,
    val state: DeletionReviewStateImpact?,
)

/** One pronunciation link removed with its target; shared files stay. */
data class DeletionAudioImpact(
    val recordingUuid: String,
    val label: String,
    val kind: String,
    val customLabel: String?,
    val durationMs: Long,
    val packUuid: String?,
    val packDisplayName: String?,
    val relativePath: String?,
    val preferred: Boolean,
    val sharedWithOtherTargets: Boolean,
    val reclaimsPersonalRecording: Boolean,
)

/** Complete read-only impact snapshot shown before any deletion write. */
data class LexemeDeletionPreview(
    val lexemeId: Long,
    val externalUuid: String,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val partOfSpeech: String?,
    val reading: String?,
    val ipa: String?,
    val meaning: String?,
    val recallCue: String?,
    val learnerCreated: Boolean,
    val isRecognitionDefault: Boolean,
    val currentDefaultExternalUuid: String?,
    val peers: List<ReassignmentPeer>,
    val requiresSuccessor: Boolean,
    val occurrences: List<DeletionOccurrenceImpact>,
    val affectedSongs: List<DeletionSongImpact>,
    val clips: List<DeletionClipImpact>,
    val activeOccurrenceCount: Int,
    val inactiveOccurrenceCount: Int,
    val personal: DeletionPersonalImpact,
    val history: DeletionHistoryImpact,
    val pronunciationTargetExists: Boolean,
    val audio: List<DeletionAudioImpact>,
    val impactSignature: String = "",
) {
    val occurrenceCount: Int get() = occurrences.size

    val reclaimablePersonalFileCount: Int
        get() = audio.count { it.reclaimsPersonalRecording }
}

/** How the deleted lexeme's affected lyric positions are handled. */
sealed interface LexemeDeletionLinkPlan {
    /** Explicitly remove every affected occurrence link; clips stay playable. */
    data object UnlinkAll : LexemeDeletionLinkPlan

    /** Move every affected occurrence to another same-headword lexeme. */
    data class ReassignAll(val targetLexemeId: Long) : LexemeDeletionLinkPlan
}

/** One confirmed deletion request: preview, explicit link handling and optional successor. */
data class LexemeDeletionRequest(
    val preview: LexemeDeletionPreview,
    val linkPlan: LexemeDeletionLinkPlan,
    val successorLexemeId: Long? = null,
)

sealed interface LexemeDeletionPreviewOutcome {
    data class Ready(val preview: LexemeDeletionPreview) : LexemeDeletionPreviewOutcome
    data class Rejected(val message: String) : LexemeDeletionPreviewOutcome
    data class Unavailable(val message: String) : LexemeDeletionPreviewOutcome
}

sealed interface LexemeDeletionApplyOutcome {
    data class Deleted(
        val lexemeId: Long,
        val externalUuid: String,
        val unlinkedOccurrences: Int,
        val reassignedOccurrences: Int,
        val successorLexemeId: Long?,
        val defaultTransferred: Boolean,
        val reclaimedPersonalFiles: Int,
    ) : LexemeDeletionApplyOutcome

    /** The live impact changed after preview; nothing was written. */
    data class Stale(val message: String) : LexemeDeletionApplyOutcome

    /** The request itself is invalid; nothing was written. */
    data class Rejected(val message: String) : LexemeDeletionApplyOutcome

    data class Failed(val message: String) : LexemeDeletionApplyOutcome
}

/** Pure deletion validation, impact signature and managed-path safety rules. */
object LexemeDeletionPolicy {
    sealed interface RequestValidation {
        data object Valid : RequestValidation
        data class Invalid(val reason: String) : RequestValidation
    }

    fun requiresSuccessor(isRecognitionDefault: Boolean, survivorCount: Int): Boolean =
        isRecognitionDefault && survivorCount > 0

    fun validateRequest(
        preview: LexemeDeletionPreview,
        linkPlan: LexemeDeletionLinkPlan,
        successorLexemeId: Long?,
    ): RequestValidation {
        if (!preview.learnerCreated) {
            return RequestValidation.Invalid("只能删除自建词条。")
        }
        val peerIds = preview.peers.map { it.lexemeId }.toSet()
        if (preview.requiresSuccessor) {
            if (successorLexemeId == null) {
                return RequestValidation.Invalid("删除默认匹配词条前必须选择同名词条继任者。")
            }
            if (successorLexemeId == preview.lexemeId || successorLexemeId !in peerIds) {
                return RequestValidation.Invalid("所选继任者不在同名词条中，请重新预览。")
            }
        } else if (successorLexemeId != null) {
            return RequestValidation.Invalid("该词条无需指定默认匹配继任者。")
        }
        if (preview.occurrences.isEmpty()) {
            if (linkPlan != LexemeDeletionLinkPlan.UnlinkAll) {
                return RequestValidation.Invalid("没有歌词关联可改关联，请重新预览。")
            }
            return RequestValidation.Valid
        }
        return when (linkPlan) {
            LexemeDeletionLinkPlan.UnlinkAll -> RequestValidation.Valid
            is LexemeDeletionLinkPlan.ReassignAll -> {
                if (linkPlan.targetLexemeId == preview.lexemeId ||
                    linkPlan.targetLexemeId !in peerIds
                ) {
                    RequestValidation.Invalid("所选改关联词条不在同名词条中，请重新预览。")
                } else {
                    RequestValidation.Valid
                }
            }
        }
    }

    /** Stable signature over every preview field; changes invalidate a stale preview. */
    fun signatureOf(preview: LexemeDeletionPreview): String =
        preview.copy(impactSignature = "").toString()

    /**
     * Resolves a stored app-relative managed path below [root]. Paths that are
     * blank, absolute, escape the root or resolve to the root itself are refused.
     */
    fun resolveManagedFile(root: File?, relativePath: String?): File? {
        if (root == null) return null
        val relative = relativePath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (relative.startsWith("/") || relative.startsWith("\\")) return null
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null
        val target = runCatching { File(canonicalRoot, relative).canonicalFile }.getOrNull()
            ?: return null
        if (target == canonicalRoot) return null
        val prefix = canonicalRoot.path + File.separator
        return target.takeIf { it.path.startsWith(prefix) && it.isFile }
    }
}

interface LexemeDeletionRepository {
    suspend fun preview(lexemeId: Long): LexemeDeletionPreviewOutcome

    suspend fun delete(request: LexemeDeletionRequest): LexemeDeletionApplyOutcome
}

private class StaleDeletionException(message: String) : RuntimeException(message)

/**
 * Room-backed deletion over the shared v16 database. The preview is read from
 * every song/version and all personal/history/audio stores; commit re-reads the
 * same impact inside one transaction, refuses stale requests, handles every
 * occurrence explicitly, transfers the recognition default and deletes only the
 * selected learner-created lexeme. Unreferenced personal files are reclaimed
 * from managed storage after commit.
 */
class RoomLexemeDeletionRepository(
    private val database: LyricAutopsyDatabase,
    private val managedFileRoot: File? = null,
    private val failureHook: () -> Unit = {},
) : LexemeDeletionRepository {
    private val lexemeDao get() = database.lexemeDao()
    private val deletionDao get() = database.lexemeDeletionDao()
    private val userContentDao get() = database.userContentDao()

    override suspend fun preview(lexemeId: Long): LexemeDeletionPreviewOutcome {
        if (lexemeId <= 0L) {
            return LexemeDeletionPreviewOutcome.Rejected("找不到该词条，请重新打开。")
        }
        return try {
            database.withTransaction {
                val lexeme = lexemeDao.lexemeById(lexemeId)
                    ?: return@withTransaction LexemeDeletionPreviewOutcome.Rejected(
                        "该词条已不存在，请重新打开。",
                    )
                if (!lexeme.learnerCreated) {
                    return@withTransaction LexemeDeletionPreviewOutcome.Rejected(
                        "只能删除自建词条；系统或词典词条不可删除。",
                    )
                }
                val designated = lexemeDao.findDesignatedLexeme(
                    lexeme.language,
                    lexeme.normalizedForm,
                ) ?: return@withTransaction LexemeDeletionPreviewOutcome.Rejected(
                    "同名词条组缺少默认匹配词条，暂不能预览删除。",
                )
                LexemeDeletionPreviewOutcome.Ready(buildPreview(lexeme, designated))
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            LexemeDeletionPreviewOutcome.Unavailable(
                "无法读取删除预览：${error.message ?: "本机数据不可用"}",
            )
        }
    }

    override suspend fun delete(request: LexemeDeletionRequest): LexemeDeletionApplyOutcome {
        when (
            val validation = LexemeDeletionPolicy.validateRequest(
                request.preview,
                request.linkPlan,
                request.successorLexemeId,
            )
        ) {
            is LexemeDeletionPolicy.RequestValidation.Invalid ->
                return LexemeDeletionApplyOutcome.Rejected(validation.reason)
            LexemeDeletionPolicy.RequestValidation.Valid -> Unit
        }
        val preview = request.preview
        val reclaimedPaths = mutableListOf<String>()
        val outcome = try {
            database.withTransaction {
                val lexeme = lexemeDao.lexemeById(preview.lexemeId)
                    ?: throw StaleDeletionException("该词条已不存在，此预览已失效，未删除任何内容。")
                if (!lexeme.learnerCreated) {
                    throw StaleDeletionException("只能删除自建词条，未删除任何内容。")
                }
                val designated = lexemeDao.findDesignatedLexeme(
                    lexeme.language,
                    lexeme.normalizedForm,
                ) ?: throw StaleDeletionException(
                    "同名词条组缺少默认匹配词条，此预览已失效，未删除任何内容。",
                )
                val fresh = buildPreview(lexeme, designated)
                if (fresh.impactSignature != preview.impactSignature) {
                    throw StaleDeletionException("删除影响范围已变化，请重新预览后再确认。")
                }
                val requiresSuccessor = fresh.requiresSuccessor
                val successorId = request.successorLexemeId
                if (requiresSuccessor && successorId == null) {
                    throw StaleDeletionException("删除默认匹配词条前必须选择同名词条继任者。")
                }
                val verifiedLinkPlan = request.linkPlan
                var unlinked = 0
                var reassigned = 0
                when (verifiedLinkPlan) {
                    LexemeDeletionLinkPlan.UnlinkAll -> {
                        for (occurrence in fresh.occurrences) {
                            database.practiceClipDao().detachOccurrence(occurrence.occurrenceId)
                            val deleted = deletionDao.deleteOccurrenceGuarded(
                                occurrenceId = occurrence.occurrenceId,
                                fromId = lexeme.lexemeId,
                                lineId = occurrence.lyricLineId,
                                start = occurrence.utf16Start,
                                end = occurrence.utf16End,
                                surface = occurrence.surface,
                                expectedManual = occurrence.manuallyAssigned,
                                expectedLegacySlot = occurrence.legacySpanSlot,
                            )
                            if (deleted != 1) {
                                throw StaleDeletionException(
                                    "歌词关联已变化，此预览已失效，未删除任何内容。",
                                )
                            }
                            unlinked += 1
                        }
                    }
                    is LexemeDeletionLinkPlan.ReassignAll -> {
                        val target = lexemeDao.lexemeById(verifiedLinkPlan.targetLexemeId)
                            ?: throw StaleDeletionException(
                                "所选改关联词条已不存在，请重新预览。",
                            )
                        if (target.lexemeId == lexeme.lexemeId ||
                            target.language != lexeme.language ||
                            target.normalizedForm != lexeme.normalizedForm
                        ) {
                            throw StaleDeletionException(
                                "所选改关联词条不在同名词条中，请重新预览。",
                            )
                        }
                        for (occurrence in fresh.occurrences) {
                            val updated = deletionDao.reassignOccurrenceGuarded(
                                occurrenceId = occurrence.occurrenceId,
                                fromId = lexeme.lexemeId,
                                lineId = occurrence.lyricLineId,
                                start = occurrence.utf16Start,
                                end = occurrence.utf16End,
                                surface = occurrence.surface,
                                expectedManual = occurrence.manuallyAssigned,
                                expectedLegacySlot = occurrence.legacySpanSlot,
                                toId = target.lexemeId,
                            )
                            if (updated != 1) {
                                throw StaleDeletionException(
                                    "歌词关联已变化，此预览已失效，未删除任何内容。",
                                )
                            }
                            reassigned += 1
                        }
                    }
                }
                if (deletionDao.countOccurrencesForLexeme(lexeme.lexemeId) != 0) {
                    throw StaleDeletionException("仍有歌词关联未处理，请重新预览。")
                }
                var defaultTransferred = false
                if (requiresSuccessor) {
                    val successor = requireNotNull(successorId)
                    val cleared = deletionDao.clearRecognitionDefault(lexeme.lexemeId)
                    val set = deletionDao.setRecognitionDefault(successor)
                    check(cleared == 1 && set == 1) { "无法转移默认匹配词条" }
                    defaultTransferred = true
                }
                val reclaimable = deletionDao.reclaimablePersonalRecordings(lexeme.lexemeId)
                val deleted = deletionDao.deleteLearnerCreatedLexeme(lexeme.lexemeId)
                if (deleted != 1) {
                    throw StaleDeletionException("删除自建词条失败，未删除任何内容。")
                }
                var reclaimedCount = 0
                for (recording in reclaimable) {
                    val removed = deletionDao.deleteUnreferencedPersonalRecording(
                        recording.recordingUuid,
                    )
                    if (removed == 1) {
                        reclaimedCount += 1
                        recording.relativePath?.takeIf { it.isNotBlank() }?.let {
                            reclaimedPaths += it
                        }
                    }
                }
                lexemeDao.checkRecognitionDefaultInvariant()
                failureHook()
                LexemeDeletionApplyOutcome.Deleted(
                    lexemeId = lexeme.lexemeId,
                    externalUuid = lexeme.externalUuid,
                    unlinkedOccurrences = unlinked,
                    reassignedOccurrences = reassigned,
                    successorLexemeId = if (requiresSuccessor) successorId else null,
                    defaultTransferred = defaultTransferred,
                    reclaimedPersonalFiles = reclaimedCount,
                )
            }
        } catch (stale: StaleDeletionException) {
            return LexemeDeletionApplyOutcome.Stale(
                stale.message ?: "删除影响范围已变化，请重新预览后再确认。",
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            return LexemeDeletionApplyOutcome.Failed(
                "删除自建词条失败，未删除任何内容：${
                    error.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
        for (path in reclaimedPaths) {
            val file = LexemeDeletionPolicy.resolveManagedFile(managedFileRoot, path)
            runCatching {
                if (file != null) file.delete()
            }
        }
        return outcome
    }

    private suspend fun buildPreview(
        lexeme: LexemeEntity,
        designated: LexemeEntity,
    ): LexemeDeletionPreview {
        val occurrenceRows = deletionDao.occurrenceImpactRows(lexeme.lexemeId)
        val clipRows = deletionDao.clipsForLexeme(lexeme.lexemeId)
        val clips = clipRows.map { row ->
            DeletionClipImpact(
                clipId = row.clipId,
                externalUuid = row.externalUuid,
                name = row.name,
                occurrenceId = row.occurrenceId,
                trackId = row.trackId,
                lineKey = row.lineKey,
                contextText = row.contextText,
                selectedText = row.selectedText,
                startMs = row.startMs,
                endMs = row.endMs,
                source = row.source,
            )
        }
        val clipIdsByOccurrence = clipRows
            .mapNotNull { row -> row.occurrenceId?.let { it to row.clipId } }
            .groupBy({ it.first }, { it.second })
        val occurrences = occurrenceRows.map { row ->
            DeletionOccurrenceImpact(
                occurrenceId = row.occurrenceId,
                lexemeId = row.lexemeId,
                lyricLineId = row.lyricLineId,
                trackId = row.trackId,
                songTitle = SongDisplayName.title(row.trackTitle),
                versionUuid = row.versionUuid,
                versionDisplayName = row.versionDisplayName,
                versionActive = row.versionIsActive,
                lineKey = row.lineKey,
                lineOrder = row.lineOrder,
                lineText = row.lineText,
                translationText = row.translationText,
                lineStartMs = row.lineStartMs,
                lineEndMs = row.lineEndMs,
                utf16Start = row.utf16Start,
                utf16End = row.utf16End,
                surface = row.surface,
                language = row.language,
                manuallyAssigned = row.manuallyAssigned,
                legacySpanSlot = row.legacySpanSlot,
                contextualMeaning = row.contextualMeaning,
                provenance = row.provenance,
                clipIds = clipIdsByOccurrence[row.occurrenceId].orEmpty(),
            )
        }
        val songs = occurrences
            .groupBy { it.trackId }
            .toSortedMap()
            .map { (trackId, rows) ->
                val labels = rows.map { row ->
                    val versionLabel = row.versionDisplayName
                        ?.takeIf { it.isNotBlank() }
                        ?: "未命名歌词"
                    val activeLabel = if (row.versionActive) "当前版本" else "非当前版本"
                    "$activeLabel · $versionLabel"
                }.distinct()
                DeletionSongImpact(
                    trackId = trackId,
                    songTitle = rows.first().songTitle,
                    occurrenceCount = rows.size,
                    activeOccurrenceCount = rows.count { it.versionActive },
                    inactiveOccurrenceCount = rows.count { !it.versionActive },
                    versionLabels = labels,
                )
            }
        val content = userContentDao.content(lexeme.lexemeId)
        val familiarity = content?.familiarity?.let { raw ->
            if (Familiarity.fromStorageKey(raw) == Familiarity.UNKNOWN) null else raw
        }
        val overrides = userContentDao.overridesFor(lexeme.lexemeId)
            .sortedBy { it.field }
            .map { DeletionCorrectionImpact(it.field, it.value) }
        val tags = deletionDao.tagNames(lexeme.lexemeId)
        val studyPreference = deletionDao.studyPreference(lexeme.lexemeId)
            ?.takeIf { it == "FORCE" || it == "IGNORE" }
        val target = deletionDao.pronunciationTarget(lexeme.lexemeId)
        val audioLinks = deletionDao.audioLinksForLexeme(lexeme.lexemeId)
        val audio = audioLinks.map { row ->
            val shared = row.otherLinkCount > 0
            DeletionAudioImpact(
                recordingUuid = row.recordingUuid,
                label = row.recordingLabel,
                kind = row.kind,
                customLabel = row.customLabel,
                durationMs = row.durationMs,
                packUuid = row.packUuid,
                packDisplayName = row.packDisplayName,
                relativePath = row.relativePath,
                preferred = row.preferred == 1,
                sharedWithOtherTargets = shared,
                reclaimsPersonalRecording = row.packUuid == null && !shared,
            )
        }
        val pendingCount = deletionDao.pendingPronunciationCount(lexeme.lexemeId)
        val events = database.reviewEventDao().eventsForLexeme(lexeme.lexemeId)
        val state = database.reviewStateDao().stateFor(lexeme.lexemeId)
        val ratingSummary = events
            .groupingBy { it.finalRating }
            .eachCount()
            .toSortedMap()
            .map { (rating, count) -> "$rating×$count" }
        val history = DeletionHistoryImpact(
            reviewEventCount = events.size,
            ratingSummary = ratingSummary,
            state = state?.let {
                DeletionReviewStateImpact(
                    lastRating = it.lastRating,
                    reviewCount = it.reviewCount,
                    lastReviewedAt = it.lastReviewedAt,
                    dueAt = it.dueAt,
                )
            },
        )
        val group = lexemeDao.lexemesForHeadword(lexeme.language, lexeme.normalizedForm)
        val peers = OccurrenceReassignmentPolicy.eligiblePeers(group, lexeme)
            .map(OccurrenceReassignmentPolicy::peerOf)
        val preview = LexemeDeletionPreview(
            lexemeId = lexeme.lexemeId,
            externalUuid = lexeme.externalUuid,
            language = lexeme.language,
            normalizedForm = lexeme.normalizedForm,
            displayForm = lexeme.displayForm,
            partOfSpeech = lexeme.partOfSpeech,
            reading = lexeme.reading,
            ipa = lexeme.ipa,
            meaning = lexeme.baseMeaning,
            recallCue = lexeme.recallCue,
            learnerCreated = lexeme.learnerCreated,
            isRecognitionDefault = lexeme.recognitionDefault == 1,
            currentDefaultExternalUuid = designated.externalUuid,
            peers = peers,
            requiresSuccessor = LexemeDeletionPolicy.requiresSuccessor(
                isRecognitionDefault = lexeme.recognitionDefault == 1,
                survivorCount = peers.size,
            ),
            occurrences = occurrences,
            affectedSongs = songs,
            clips = clips,
            activeOccurrenceCount = occurrences.count { it.versionActive },
            inactiveOccurrenceCount = occurrences.count { !it.versionActive },
            personal = DeletionPersonalImpact(
                note = content?.note?.trim()?.takeIf { it.isNotEmpty() },
                familiarity = familiarity,
                hidden = content?.hidden == true,
                tags = tags,
                corrections = overrides,
                studyPreference = studyPreference,
                pronunciationFlagged = target?.flagged == true,
                readingNote = target?.readingNote?.trim()?.takeIf { it.isNotEmpty() },
                pendingRequestCount = pendingCount,
            ),
            history = history,
            pronunciationTargetExists = target != null,
            audio = audio,
            impactSignature = "",
        )
        return preview.copy(impactSignature = LexemeDeletionPolicy.signatureOf(preview))
    }
}
