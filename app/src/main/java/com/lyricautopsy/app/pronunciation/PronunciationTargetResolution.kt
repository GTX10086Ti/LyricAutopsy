package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.data.PronunciationTargetEntity

/** Dictionary-only pronunciation targets created on first personal write. */
const val PRONUNCIATION_DICTIONARY_BUILTIN = "BUILTIN"

suspend fun PronunciationPackDao.targetIdForOwner(owner: LexemePronunciationOwner): Long? =
    if (owner.lexemeId != 0L) {
        targetIdForLexeme(owner.lexemeId)
    } else {
        targetIdForDictionary(
            owner.language,
            owner.normalizedForm,
            PRONUNCIATION_DICTIONARY_BUILTIN,
        )
    }

suspend fun PronunciationPackDao.personalRowsForOwner(
    owner: LexemePronunciationOwner,
): List<PersonalPronunciationRow> =
    if (owner.lexemeId != 0L) {
        personalAttachmentDetails(owner.lexemeId).map { it.toPersonalRow() }
    } else {
        val targetId = targetIdForOwner(owner) ?: return emptyList()
        personalAttachmentsForTarget(targetId)
    }

suspend fun PronunciationPackDao.ensureTargetForOwner(
    owner: LexemePronunciationOwner,
    displayForm: String,
): Long {
    targetIdForOwner(owner)?.let { return it }
    return insertTarget(
        PronunciationTargetEntity(
            lexemeId = owner.lexemeId.takeIf { it != 0L },
            dictionarySource = if (owner.lexemeId == 0L) {
                PRONUNCIATION_DICTIONARY_BUILTIN
            } else {
                null
            },
            language = owner.language,
            normalizedForm = owner.normalizedForm,
            displayForm = displayForm,
            flagged = false,
            readingNote = null,
        ),
    )
}