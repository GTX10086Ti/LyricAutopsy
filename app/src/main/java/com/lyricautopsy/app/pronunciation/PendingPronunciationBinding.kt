package com.lyricautopsy.app.pronunciation

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.library.LexemeCreationPersonalAudio
import com.lyricautopsy.app.library.LexemeCreationPolicy
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.NewLexemePersonalAudio
import com.lyricautopsy.app.model.SupportedLanguage
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One existing lexeme offered as a binding target for a pending request. */
data class PendingBindingTarget(
    val lexemeId: Long,
    val language: String,
    val displayForm: String,
    val normalizedForm: String,
    val reading: String?,
    val meaning: String?,
    val recallCue: String?,
    val recognitionDefault: Int?,
) {
    val secondaryLabel: String
        get() = listOfNotNull(
            reading?.takeIf { it.isNotBlank() },
            meaning?.takeIf { it.isNotBlank() },
            recallCue?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
}

/** Pure target derivation: identity is the lexeme id, never a spelling or row position. */
object PendingBindingPolicy {
    fun targetsFor(
        language: String,
        lexemes: List<LexemeEntity>,
    ): List<PendingBindingTarget> = lexemes
        .filter { it.language == language }
        .map { lexeme ->
            PendingBindingTarget(
                lexemeId = lexeme.lexemeId,
                language = lexeme.language,
                displayForm = lexeme.displayForm,
                normalizedForm = lexeme.normalizedForm,
                reading = effectiveReading(lexeme),
                meaning = lexeme.baseMeaning,
                recallCue = lexeme.recallCue,
                recognitionDefault = lexeme.recognitionDefault,
            )
        }

    fun effectiveReading(lexeme: LexemeEntity): String? =
        if (lexeme.language == SupportedLanguage.JAPANESE.tag) {
            lexeme.reading
        } else {
            lexeme.ipa
        }
}

/** Outcome of one completed pending-request binding. */
sealed interface PendingBindingOutcome {
    data class Bound(
        val lexemeId: Long,
        val recordingUuid: String,
        val newLexemeCreated: Boolean,
        val displayForm: String,
    ) : PendingBindingOutcome

    data class Invalid(val reason: String) : PendingBindingOutcome
    data class Failed(val reason: String) : PendingBindingOutcome
}

/**
 * Ticket 27 · Stories 49, 50 · Check 15/38: complete exactly one pending
 * pronunciation request by staging a personal recording and committing the
 * attachment, any newly created lexeme and the removal of that one
 * `requestUuid` inside a single Room transaction.
 *
 * Decoding happens during staging; on staging, commit or cancellation failure
 * the staged file is reclaimed and no partial link, lexeme or request deletion
 * remains. Identical pending requests, flags, notes and other lexemes are never
 * touched.
 */
interface PendingPronunciationBindingRepository {
    suspend fun bindToExisting(
        requestUuid: String,
        lexemeId: Long,
        audio: NewLexemePersonalAudio,
    ): PendingBindingOutcome

    suspend fun bindToNewLexeme(
        requestUuid: String,
        draft: NewLexemeDraft,
        audio: NewLexemePersonalAudio,
    ): PendingBindingOutcome
}

class RoomPendingPronunciationBindingRepository(
    private val database: LyricAutopsyDatabase,
    private val personalAudio: LexemeCreationPersonalAudio,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newExternalUuid: () -> String = { UUID.randomUUID().toString() },
) : PendingPronunciationBindingRepository {
    private val pronunciationDao get() = database.pronunciationPackDao()
    private val lexemeDao: LexemeDao get() = database.lexemeDao()
    private val studyScopeDao get() = database.studyScopeDao()

    override suspend fun bindToExisting(
        requestUuid: String,
        lexemeId: Long,
        audio: NewLexemePersonalAudio,
    ): PendingBindingOutcome {
        val request = pronunciationDao.pendingByRequestUuid(requestUuid)
            ?: return PendingBindingOutcome.Failed("该待补充请求已不存在，请重试")
        val lexeme = lexemeDao.lexemeById(lexemeId)
            ?: return PendingBindingOutcome.Failed("所选词条已不存在，请重新选择")
        if (lexeme.language != request.language) {
            return PendingBindingOutcome.Invalid("所选词条语言与待补充请求不一致")
        }
        val staged = when (val item = stage(audio)) {
            is PersonalAudioImportItem.Accepted -> item.file
            is PersonalAudioImportItem.Rejected ->
                return PendingBindingOutcome.Failed(item.rejection.reason)
        }
        return commit(
            stagedRelativePath = staged.relativePath,
            requestUuid = requestUuid,
        ) {
            val freshRequest = pronunciationDao.pendingByRequestUuid(requestUuid)
                ?: error("该待补充请求已不存在，请重试")
            val freshLexeme = lexemeDao.lexemeById(lexemeId)
                ?: error("所选词条已不存在，请重新选择")
            check(freshLexeme.language == freshRequest.language) {
                "所选词条语言与待补充请求不一致"
            }
            val reading = PendingBindingPolicy.effectiveReading(freshLexeme)
            val recordingUuid = personalAudio.bindPersonalRecording(
                dao = pronunciationDao,
                lexemeId = freshLexeme.lexemeId,
                language = freshLexeme.language,
                normalizedForm = freshLexeme.normalizedForm,
                reading = reading,
                displayForm = freshLexeme.displayForm,
                staged = staged,
            )
            deleteExactlyThisRequest(requestUuid)
            lexemeDao.checkRecognitionDefaultInvariant()
            PendingBindingOutcome.Bound(
                lexemeId = freshLexeme.lexemeId,
                recordingUuid = recordingUuid,
                newLexemeCreated = false,
                displayForm = freshLexeme.displayForm,
            )
        }
    }

    override suspend fun bindToNewLexeme(
        requestUuid: String,
        draft: NewLexemeDraft,
        audio: NewLexemePersonalAudio,
    ): PendingBindingOutcome {
        val validation = LexemeCreationPolicy.validate(draft)
        if (!validation.isValid) {
            return PendingBindingOutcome.Invalid(validation.headwordError ?: validation.languageError!!)
        }
        val request = pronunciationDao.pendingByRequestUuid(requestUuid)
            ?: return PendingBindingOutcome.Failed("该待补充请求已不存在，请重试")
        if (draft.language != request.language) {
            return PendingBindingOutcome.Invalid("新词条语言与待补充请求不一致")
        }
        val values = LexemeCreationPolicy.confirmedValues(draft)
        val staged = when (val item = stage(audio)) {
            is PersonalAudioImportItem.Accepted -> item.file
            is PersonalAudioImportItem.Rejected ->
                return PendingBindingOutcome.Failed(item.rejection.reason)
        }
        return commit(
            stagedRelativePath = staged.relativePath,
            requestUuid = requestUuid,
        ) {
            check(pronunciationDao.pendingByRequestUuid(requestUuid) != null) {
                "该待补充请求已不存在，请重试"
            }
            val peers = lexemeDao.lexemesForHeadword(values.language, values.normalizedForm)
            val marker = LexemeCreationPolicy.recognitionDefaultFor(peers.isNotEmpty())
            val entity = LexemeCreationPolicy.buildLexeme(
                draft = draft,
                recognitionDefault = marker,
                createdAt = now(),
                externalUuid = newExternalUuid(),
            )
            val lexemeId = lexemeDao.insertLexeme(entity)
            check(lexemeId > 0L) { "无法保存新词条" }
            val preference = LexemeCreationPolicy.studyPreferenceFor(draft.includeInStudyScope)
            studyScopeDao.upsertPreference(lexemeId, preference.storageKey)
            val recordingUuid = personalAudio.bindPersonalRecording(
                dao = pronunciationDao,
                lexemeId = lexemeId,
                language = values.language,
                normalizedForm = values.normalizedForm,
                reading = values.reading,
                displayForm = values.displayForm,
                staged = staged,
                sortOrder = 0,
            )
            deleteExactlyThisRequest(requestUuid)
            lexemeDao.checkRecognitionDefaultInvariant()
            PendingBindingOutcome.Bound(
                lexemeId = lexemeId,
                recordingUuid = recordingUuid,
                newLexemeCreated = true,
                displayForm = values.displayForm,
            )
        }
    }

    private suspend fun stage(audio: NewLexemePersonalAudio): PersonalAudioImportItem =
        withContext(Dispatchers.IO) {
            personalAudio.stage(audio.uriString, audio.displayName)
        }

    private suspend fun deleteExactlyThisRequest(requestUuid: String) {
        check(pronunciationDao.deletePendingByUuid(requestUuid) == 1) {
            "无法清除已绑定的待补充请求"
        }
    }

    private suspend fun commit(
        stagedRelativePath: String,
        requestUuid: String,
        block: suspend () -> PendingBindingOutcome,
    ): PendingBindingOutcome = try {
        database.withTransaction { block() }
    } catch (cancellation: CancellationException) {
        personalAudio.reclaim(stagedRelativePath)
        throw cancellation
    } catch (exception: RuntimeException) {
        personalAudio.reclaim(stagedRelativePath)
        PendingBindingOutcome.Failed(
            "绑定失败，未写入任何更改且请求已保留：${
                exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
            }",
        )
    }
}
