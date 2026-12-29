package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.data.PronunciationTargetEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer

/** Dictionary-only pronunciation targets created on first personal write. */
const val PRONUNCIATION_DICTIONARY_BUILTIN = "BUILTIN"

internal fun canonicalTargetForm(owner: LexemePronunciationOwner): String =
    SupportedLanguage.fromTag(owner.language)
        ?.let { language ->
            runCatching {
                VocabularyHeadwordNormalizer.normalize(language, owner.normalizedForm)
            }.getOrDefault(owner.normalizedForm)
        } ?: owner.normalizedForm

suspend fun PronunciationPackDao.targetIdForOwner(owner: LexemePronunciationOwner): Long? =
    if (owner.lexemeId != 0L) {
        targetIdForLexeme(owner.lexemeId)
    } else {
        targetIdForDictionary(
            owner.language,
            canonicalTargetForm(owner),
            PRONUNCIATION_DICTIONARY_BUILTIN,
        ) ?: owner.normalizedForm
            .takeIf { it != canonicalTargetForm(owner) }
            ?.let { legacyForm ->
                targetIdForDictionary(
                    owner.language,
                    legacyForm,
                    PRONUNCIATION_DICTIONARY_BUILTIN,
                )
            }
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
            normalizedForm = canonicalTargetForm(owner),
            displayForm = displayForm,
            flagged = false,
            readingNote = null,
        ),
    )
}