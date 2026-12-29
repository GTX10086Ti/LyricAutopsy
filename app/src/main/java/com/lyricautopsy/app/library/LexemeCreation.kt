package com.lyricautopsy.app.library

import androidx.room.withTransaction
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.StudyScopeDao
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import com.lyricautopsy.app.pronunciation.PersonalAudioImportItem
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Ticket 04 · Database guide §"Recognition and edits" 1–3 · Spec "Selection
 * and creation" 2–4.
 *
 * The editable values of a learner-created lexeme. Only [language] and
 * [headword] are required; every other field may stay blank and is stored as
 * SQL NULL so an original blank is a confirmed creation value that reset can
 * restore. [includeInStudyScope] maps to the explicit FORCE / IGNORE study
 * preference written with the new lexeme.
 */
data class NewLexemeDraft(
    val language: String = "",
    val headword: String = "",
    val meaning: String = "",
    val partOfSpeech: String = "",
    val writtenReading: String = "",
    val recallCue: String = "",
    val includeInStudyScope: Boolean = true,
)

/**
 * Ticket 05: optional prefill source for the creation form. Management creation
 * passes null (blank form); selection creation passes the literal selection as
 * the headword with the surface language and every optional field blank. The
 * learner can edit any field before saving.
 */
data class NewLexemePrefill(
    val language: String = "",
    val headword: String = "",
    val meaning: String = "",
    val partOfSpeech: String = "",
    val writtenReading: String = "",
    val recallCue: String = "",
) {
    fun toDraft(includeInStudyScope: Boolean = true): NewLexemeDraft = NewLexemeDraft(
        language = language,
        headword = headword,
        meaning = meaning,
        partOfSpeech = partOfSpeech,
        writtenReading = writtenReading,
        recallCue = recallCue,
        includeInStudyScope = includeInStudyScope,
    )
}

/** Source of one dictionary sense offered for independent creation. */
enum class LexemeSenseSource(val label: String) {
    BUILT_IN("内置词典"),
    IMPORTED("导入词典"),
}

/**
 * Ticket 06: one dictionary sense shown on a detail's sense list. The values are
 * a read-only copy; saving writes a new lexeme row with the confirmed form
 * values, so the created entry never depends on a later sense order, dictionary
 * refresh or dictionary removal.
 */
data class DictionarySenseOption(
    val source: LexemeSenseSource,
    /** Zero-based position inside its source list; display only, never stored. */
    val index: Int,
    val partOfSpeech: String? = null,
    val meaning: String? = null,
    val ipa: String? = null,
    val reading: String? = null,
) {
    /**
     * Prefills 新建词条 with the head's display form and this sense's fields.
     * Japanese kana and English IPA both go to the single written-reading field;
     * the recall cue stays blank and 加入学习范围 stays checked.
     */
    fun prefill(language: String, headword: String): NewLexemePrefill = NewLexemePrefill(
        language = SupportedLanguage.fromTag(language)?.tag.orEmpty(),
        headword = headword.trim(),
        meaning = meaning.orEmpty(),
        partOfSpeech = partOfSpeech.orEmpty(),
        writtenReading = if (language == SupportedLanguage.JAPANESE.tag) {
            reading.orEmpty()
        } else {
            ipa.orEmpty()
        },
        recallCue = "",
    )
}

/**
 * Ordered senses for one head: the built-in sense first when it carries any
 * value, then the imported senses in their stored `senseOrder`. Blank fields
 * stay null so a cleared form field is stored as a deliberate blank on save.
 */
internal fun dictionarySenseOptions(
    builtIn: BuiltInLexemeFields,
    imported: ImportedLexemeFields?,
): List<DictionarySenseOption> {
    val options = mutableListOf<DictionarySenseOption>()
    fun clean(value: String?): String? = value?.trim()?.takeIf { it.isNotEmpty() }
    val builtInOption = DictionarySenseOption(
        source = LexemeSenseSource.BUILT_IN,
        index = 0,
        partOfSpeech = clean(builtIn.partOfSpeech),
        meaning = clean(builtIn.meaning),
        ipa = clean(builtIn.ipa),
        reading = clean(builtIn.reading),
    )
    if (builtInOption.partOfSpeech != null || builtInOption.meaning != null ||
        builtInOption.ipa != null || builtInOption.reading != null
    ) {
        options += builtInOption
    }
    imported?.senses.orEmpty().forEachIndexed { index, sense ->
        options += DictionarySenseOption(
            source = LexemeSenseSource.IMPORTED,
            index = index,
            partOfSpeech = sense.partOfSpeech,
            meaning = sense.meaning,
            ipa = sense.ipa,
            reading = sense.reading,
        )
    }
    return options
}

/** Inline validation state of the creation form; blank means no error. */
data class NewLexemeValidation(
    val languageError: String? = null,
    val headwordError: String? = null,
) {
    val isValid: Boolean get() = languageError == null && headwordError == null
}

/** The confirmed values written to the lexeme row on creation. */
data class ConfirmedLexemeValues(
    val language: String,
    val displayForm: String,
    val normalizedForm: String,
    val partOfSpeech: String?,
    val baseMeaning: String?,
    val reading: String?,
    val ipa: String?,
    val recallCue: String?,
)

/** Outcome of one explicit creation write. */
sealed interface LexemeCreationOutcome {
    data class Created(
        val lexemeId: Long,
        val externalUuid: String,
        val preference: StudyPreference,
        val recognitionDefault: Int?,
        /** Ticket 22: a private personal file was bound with this save. */
        val personalAudioAttached: Boolean = false,
    ) : LexemeCreationOutcome

    /** Nothing was written; the form shows the inline errors. */
    data class Invalid(val validation: NewLexemeValidation) : LexemeCreationOutcome

    /** The transaction rolled back; nothing was written. */
    data class Failed(val reason: String) : LexemeCreationOutcome
}

/** Outcome of editing the learner-written recall cue of a created lexeme. */
sealed interface RecallCueOutcome {
    data class Saved(val lexemeId: Long, val cue: String?) : RecallCueOutcome

    data class Failed(val reason: String) : RecallCueOutcome
}

/**
 * Pure creation rules shared by the vocabulary-management form, selection
 * creation and dictionary-sense creation.
 */
object LexemeCreationPolicy {
    const val LANGUAGE_REQUIRED = "请选择语言（日语或英语）"
    const val HEADWORD_REQUIRED = "请填写词头"

    fun validate(draft: NewLexemeDraft): NewLexemeValidation {
        val languageError = if (SupportedLanguage.fromTag(draft.language) == null) {
            LANGUAGE_REQUIRED
        } else {
            null
        }
        val headwordError = if (draft.headword.trim().isEmpty()) HEADWORD_REQUIRED else null
        return NewLexemeValidation(languageError = languageError, headwordError = headwordError)
    }

    /** Checked 加入学习范围 saves FORCE; unchecked saves IGNORE, for that entry alone. */
    fun studyPreferenceFor(includeInStudyScope: Boolean): StudyPreference =
        if (includeInStudyScope) StudyPreference.FORCE else StudyPreference.IGNORE

    /** The first lexeme of a `(language, normalizedForm)` group becomes its default. */
    fun recognitionDefaultFor(groupHasPeers: Boolean): Int? = if (groupHasPeers) null else 1

    fun confirmedValues(draft: NewLexemeDraft): ConfirmedLexemeValues {
        val language = requireNotNull(SupportedLanguage.fromTag(draft.language)) {
            "Unsupported language: ${draft.language}"
        }
        val display = draft.headword.trim()
        val normalized = VocabularyHeadwordNormalizer.normalize(language, display)
        val japanese = language == SupportedLanguage.JAPANESE
        return ConfirmedLexemeValues(
            language = language.tag,
            displayForm = display,
            normalizedForm = normalized,
            partOfSpeech = clean(draft.partOfSpeech),
            baseMeaning = clean(draft.meaning),
            // One written-reading field per language: kana for Japanese, IPA for
            // English; the other column always stays NULL.
            reading = if (japanese) clean(draft.writtenReading) else null,
            ipa = if (japanese) null else clean(draft.writtenReading),
            recallCue = clean(draft.recallCue),
        )
    }

    /**
     * Builds the fresh row. Explicit creation always allocates a new UUID even
     * for an exact duplicate; `meaningSource` is NULL because a management
     * creation carries no dictionary provenance.
     */
    fun buildLexeme(
        draft: NewLexemeDraft,
        recognitionDefault: Int?,
        createdAt: Long,
        externalUuid: String,
    ): LexemeEntity {
        val values = confirmedValues(draft)
        return LexemeEntity(
            externalUuid = externalUuid,
            language = values.language,
            normalizedForm = values.normalizedForm,
            displayForm = values.displayForm,
            partOfSpeech = values.partOfSpeech,
            ipa = values.ipa,
            reading = values.reading,
            baseMeaning = values.baseMeaning,
            meaningSource = null,
            createdAt = createdAt,
            learnerCreated = true,
            recallCue = values.recallCue,
            recognitionDefault = recognitionDefault,
        )
    }

    private fun clean(raw: String): String? = raw.trim().takeIf { it.isNotEmpty() }
}

/**
 * Lexeme-library write seam for explicit creation and the learner-written
 * recall cue. Both writes touch only the lexeme row and the new entry's own
 * study preference; peers, lyrics, occurrences and dictionary rows are never
 * modified.
 */
interface LexemeLibraryRepository {
    suspend fun create(
        draft: NewLexemeDraft,
        personalAudio: NewLexemePersonalAudio? = null,
    ): LexemeCreationOutcome

    suspend fun setRecallCue(lexemeId: Long, cue: String?): RecallCueOutcome
}

/**
 * Room implementation: the new lexeme and its FORCE/IGNORE preference commit in
 * one transaction, then the designated-default invariant is checked before the
 * transaction returns. Cancellation or failure leaves no row and consumes no
 * stored identity.
 */
class RoomLexemeLibraryRepository(
    private val database: LyricAutopsyDatabase,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newExternalUuid: () -> String = { UUID.randomUUID().toString() },
    private val personalAudio: LexemeCreationPersonalAudio? = null,
) : LexemeLibraryRepository {
    private val lexemeDao: LexemeDao get() = database.lexemeDao()
    private val studyScopeDao: StudyScopeDao get() = database.studyScopeDao()
    private val pronunciationDao get() = database.pronunciationPackDao()

    override suspend fun create(
        draft: NewLexemeDraft,
        personalAudio: NewLexemePersonalAudio?,
    ): LexemeCreationOutcome {
        val validation = LexemeCreationPolicy.validate(draft)
        if (!validation.isValid) return LexemeCreationOutcome.Invalid(validation)
        val values = LexemeCreationPolicy.confirmedValues(draft)
        val staged = personalAudio?.let { request ->
            val attach = this.personalAudio
                ?: return LexemeCreationOutcome.Failed("个人发音导入不可用，请取消附加后保存词条。")
            when (val item = withContext(Dispatchers.IO) { attach.stage(request.uriString, request.displayName) }) {
                is PersonalAudioImportItem.Rejected ->
                    return LexemeCreationOutcome.Failed(item.rejection.reason)
                is PersonalAudioImportItem.Accepted -> item.file
            }
        }
        return try {
            database.withTransaction {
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
                if (staged != null) {
                    this.personalAudio!!.bindFirstPersonalRecording(
                        dao = pronunciationDao,
                        lexemeId = lexemeId,
                        language = values.language,
                        normalizedForm = values.normalizedForm,
                        reading = values.reading,
                        displayForm = values.displayForm,
                        staged = staged,
                    )
                }
                lexemeDao.checkRecognitionDefaultInvariant()
                LexemeCreationOutcome.Created(
                    lexemeId = lexemeId,
                    externalUuid = entity.externalUuid,
                    preference = preference,
                    recognitionDefault = marker,
                    personalAudioAttached = staged != null,
                )
            }
        } catch (cancellation: CancellationException) {
            staged?.let { this.personalAudio?.reclaim(it.relativePath) }
            throw cancellation
        } catch (exception: RuntimeException) {
            staged?.let { this.personalAudio?.reclaim(it.relativePath) }
            LexemeCreationOutcome.Failed(
                "保存词条失败，未写入任何更改：${
                    exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }

    override suspend fun setRecallCue(lexemeId: Long, cue: String?): RecallCueOutcome {
        val normalized = cue?.trim()?.takeIf { it.isNotEmpty() }
        return try {
            database.withTransaction {
                val lexeme = lexemeDao.lexemeById(lexemeId)
                if (lexeme == null) {
                    return@withTransaction RecallCueOutcome.Failed("词条不存在，无法保存区分提示")
                }
                // Ticket 07: the cue belongs to one lexeme id and may be written
                // for extracted same-headword peers as well as created entries.
                val updated = lexemeDao.updateRecallCue(lexemeId, normalized)
                check(updated == 1) { "无法保存区分提示" }
                RecallCueOutcome.Saved(lexemeId, normalized)
            }
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (exception: RuntimeException) {
            RecallCueOutcome.Failed(
                "保存区分提示失败，未写入任何更改：${
                    exception.message?.takeIf { it.isNotBlank() } ?: "未知错误"
                }",
            )
        }
    }
}
