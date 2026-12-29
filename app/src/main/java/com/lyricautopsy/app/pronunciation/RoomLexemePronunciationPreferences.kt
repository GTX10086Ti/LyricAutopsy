package com.lyricautopsy.app.pronunciation

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase

/**
 * Ticket 19: one explicit star per lexeme target. Pack stars use [AUTO_STAR]
 * links; personal attachments only flip [preferred]. Unstarring an automatic
 * match deletes its link so normal ordering resumes.
 */
class RoomLexemePronunciationPreferences(
    private val database: LyricAutopsyDatabase,
    private val pronunciationDao: PronunciationPackDao,
    private val lexemeDao: LexemeDao,
) : LexemePronunciationPreferences {
    override suspend fun setPreferred(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
    ): PreferenceMutationResult = mutate(owner, recordingUuid, star = true)

    override suspend fun clearPreferred(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
    ): PreferenceMutationResult = mutate(owner, recordingUuid, star = false)

    override suspend fun preferredRecordingUuid(
        owner: LexemePronunciationOwner,
    ): String? = database.withTransaction {
        val targetId = pronunciationDao.targetIdForOwner(owner)
            ?: return@withTransaction null
        pronunciationDao.preferredLinkForTarget(targetId)?.recordingUuid
    }

    override suspend fun confirmPackRecording(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
        displayForm: String,
    ): PreferenceMutationResult = runCatching {
        database.withTransaction {
            val recording = pronunciationDao.recordingByUuid(recordingUuid)
                ?: return@withTransaction PreferenceMutationResult.Failed("录音不存在")
            if (recording.packUuid == null) {
                return@withTransaction PreferenceMutationResult.Failed("只能确认发音包录音")
            }
            if (!ownerMatchesTargetIdentity(owner)) {
                return@withTransaction PreferenceMutationResult.Failed("词条身份不匹配")
            }
            val targetId = pronunciationDao.ensureTargetForOwner(owner, displayForm)
            if (pronunciationDao.linkForTarget(targetId, recordingUuid) == null) {
                pronunciationDao.insertLink(
                    PronunciationLinkEntity(
                        targetId = targetId,
                        recordingUuid = recordingUuid,
                        kind = KIND_CONFIRMED,
                        customLabel = null,
                        sortOrder = 0,
                        preferred = null,
                    ),
                )
            }
            PreferenceMutationResult.Updated
        }
    }.getOrElse { PreferenceMutationResult.Failed(it.message ?: "无法确认发音") }

    private suspend fun ownerMatchesTargetIdentity(owner: LexemePronunciationOwner): Boolean {
        if (owner.lexemeId == 0L) return true
        val lexeme = lexemeDao.lexemeById(owner.lexemeId) ?: return false
        return lexeme.language == owner.language &&
            lexeme.normalizedForm == normalizeOwnerForm(owner, lexeme.normalizedForm)
    }

    private fun normalizeOwnerForm(owner: LexemePronunciationOwner, storedForm: String): String {
        // Lexeme targets persist the canonical normalizedForm; accept callers that
        // pass the raw display headword for the same entry.
        return if (owner.normalizedForm.trim() == storedForm) {
            storedForm
        } else {
            com.lyricautopsy.app.model.SupportedLanguage.fromTag(owner.language)
                ?.let { language ->
                    runCatching {
                        com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
                            .normalize(language, owner.normalizedForm)
                    }.getOrNull()
                } ?: owner.normalizedForm
        }
    }

    private suspend fun mutate(
        owner: LexemePronunciationOwner,
        recordingUuid: String,
        star: Boolean,
    ): PreferenceMutationResult = runCatching {
        database.withTransaction {
            if (!ownerMatchesTargetIdentity(owner)) {
                val exists = owner.lexemeId != 0L && lexemeDao.lexemeById(owner.lexemeId) != null
                return@withTransaction PreferenceMutationResult.Failed(
                    if (exists) "词条身份不匹配" else "词条不存在",
                )
            }
            pronunciationDao.recordingByUuid(recordingUuid)
                ?: return@withTransaction PreferenceMutationResult.Failed("录音不存在")
            val existingTargetId = pronunciationDao.targetIdForOwner(owner)
            if (!star && existingTargetId == null) {
                return@withTransaction PreferenceMutationResult.Updated
            }
            val targetId = pronunciationDao.ensureTargetForOwner(owner, owner.normalizedForm)
            val existing = pronunciationDao.linkForTarget(targetId, recordingUuid)
            if (!star) {
                when (existing?.kind) {
                    KIND_AUTO_STAR -> pronunciationDao.deleteLink(targetId, recordingUuid)
                    null -> Unit
                    else -> pronunciationDao.clearPreferredOnLink(targetId, recordingUuid)
                }
                return@withTransaction PreferenceMutationResult.Updated
            }
            pronunciationDao.deleteAutoStarLinks(targetId)
            pronunciationDao.clearAllPreferred(targetId)
            // deleteAutoStarLinks also removed an existing star on this same
            // recording; read again so re-starring never updates a deleted row.
            when (pronunciationDao.linkForTarget(targetId, recordingUuid)?.kind) {
                KIND_PERSONAL, KIND_CONFIRMED -> {
                    pronunciationDao.setPreferredOnLink(targetId, recordingUuid)
                }
                else -> {
                    pronunciationDao.insertLink(
                        PronunciationLinkEntity(
                            targetId = targetId,
                            recordingUuid = recordingUuid,
                            kind = KIND_AUTO_STAR,
                            customLabel = null,
                            sortOrder = 0,
                            preferred = 1,
                        ),
                    )
                }
            }
            PreferenceMutationResult.Updated
        }
    }.getOrElse { PreferenceMutationResult.Failed(it.message ?: "无法更新默认发音") }

    companion object {
        const val KIND_PERSONAL = "PERSONAL"
        const val KIND_CONFIRMED = "CONFIRMED"
        const val KIND_AUTO_STAR = "AUTO_STAR"
    }
}