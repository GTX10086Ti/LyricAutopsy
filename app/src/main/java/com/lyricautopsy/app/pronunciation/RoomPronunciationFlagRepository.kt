package com.lyricautopsy.app.pronunciation

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.library.builtInLexemeFields
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Ticket 24: Room-backed independent flag and reading note store.
 *
 * Flags and notes touch only `pronunciation_targets.flagged` and
 * `pronunciation_targets.readingNote` inside one transaction; links, stars,
 * written readings, corrections, study preferences and review schedules are
 * never read-modified or rewritten.
 */
class RoomPronunciationFlagRepository(
    private val database: LyricAutopsyDatabase,
    private val pronunciationDao: PronunciationPackDao,
    private val lexemeDao: LexemeDao,
) : PronunciationFlagRepository {
    override fun observeFlag(owner: LexemePronunciationOwner): Flow<PronunciationFlagState> =
        if (owner.lexemeId != 0L) {
            pronunciationDao.observeFlagRowForLexeme(owner.lexemeId)
                .map { row -> row?.let { PronunciationFlagState(it.flagged, it.readingNote) } ?: PronunciationFlagState() }
        } else {
            pronunciationDao.observeFlagRowForDictionary(
                language = owner.language,
                dictionarySource = PRONUNCIATION_DICTIONARY_BUILTIN,
                canonicalForm = canonicalTargetForm(owner),
                rawForm = owner.normalizedForm,
            ).map { row -> row?.let { PronunciationFlagState(it.flagged, it.readingNote) } ?: PronunciationFlagState() }
        }

    override fun observeFlaggedTargets(): Flow<List<FlaggedPronunciationEntry>> =
        pronunciationDao.observeFlaggedTargetRows().map { rows ->
            rows.map { entry ->
                if (entry.isDictionaryOnly && !entry.sourceRemoved) {
                    val builtin = builtInLexemeFields(entry.language, entry.normalizedForm)
                    entry.copy(
                        reading = entry.reading?.takeIf { it.isNotBlank() } ?: builtin.reading ?: builtin.ipa,
                        meaning = entry.meaning?.takeIf { it.isNotBlank() } ?: builtin.meaning,
                    )
                } else {
                    entry
                }
            }
        }

    override suspend fun saveFlagAndNote(
        owner: LexemePronunciationOwner,
        displayForm: String,
        flagged: Boolean,
        readingNote: String?,
    ): PreferenceMutationResult = runCatching {
        database.withTransaction {
            if (!ownerMatchesTargetIdentity(owner)) {
                val exists = owner.lexemeId != 0L && lexemeDao.lexemeById(owner.lexemeId) != null
                return@withTransaction PreferenceMutationResult.Failed(
                    if (exists) "词条身份不匹配" else "词条不存在",
                )
            }
            val note = normalizeReadingNote(readingNote)
            val existingId = pronunciationDao.targetIdForOwner(owner)
            if (existingId == null) {
                if (!flagged && note == null) return@withTransaction PreferenceMutationResult.Updated
                val targetId = pronunciationDao.ensureTargetForOwner(
                    owner = owner,
                    displayForm = displayForm.ifBlank { owner.normalizedForm },
                )
                pronunciationDao.updateFlagAndNote(targetId, flagged, note)
            } else {
                pronunciationDao.updateFlagAndNote(existingId, flagged, note)
            }
            PreferenceMutationResult.Updated
        }
    }.getOrElse { PreferenceMutationResult.Failed(it.message ?: "无法保存发音存疑标记") }

    private suspend fun ownerMatchesTargetIdentity(owner: LexemePronunciationOwner): Boolean {
        if (owner.lexemeId == 0L) return true
        val lexeme = lexemeDao.lexemeById(owner.lexemeId) ?: return false
        val normalized = if (owner.normalizedForm.trim() == lexeme.normalizedForm) {
            lexeme.normalizedForm
        } else {
            SupportedLanguage.fromTag(owner.language)
                ?.let { language ->
                    runCatching {
                        VocabularyHeadwordNormalizer.normalize(language, owner.normalizedForm)
                    }.getOrNull()
                } ?: owner.normalizedForm
        }
        return lexeme.language == owner.language && lexeme.normalizedForm == normalized
    }
}
