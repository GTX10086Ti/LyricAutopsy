package com.lyricautopsy.app.usercontent

import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyImportedSenseRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Where the effective value of one lexeme field came from.
 *
 * Ticket 10 keeps each field independent: the learner's correction wins for its
 * own field only, then the built-in value, then (once dictionary import lands)
 * an imported dictionary fallback, then an explicit missing state. The label is
 * the learner-facing provenance shown beside the value.
 */
enum class FieldOrigin(val label: String?) {
    /** A stored `user_overrides` entry for this exact field. */
    USER_CORRECTION("我的纠正"),

    /** The built-in dictionary value stored on the lexeme row. */
    BUILT_IN("内置词典"),

    /** The imported dictionary's value, kept out of the built-in columns. */
    IMPORTED("导入词典"),

    /** No value exists in any layer; the UI says 暂无… explicitly. */
    MISSING(null),
}

/** One effective field value together with its source. */
data class ResolvedLexemeField(
    val value: String?,
    val origin: FieldOrigin,
) {
    val isMissing: Boolean get() = origin == FieldOrigin.MISSING
}

/**
 * One ordered imported sense tuple exactly as paired in storage. The detail
 * view lists these alternatives with their source; the effective summary still
 * takes the first nonblank value per field from the ordered list.
 */
data class ImportedLexemeSense(
    val partOfSpeech: String? = null,
    val meaning: String? = null,
    val ipa: String? = null,
    val reading: String? = null,
) {
    val isBlank: Boolean
        get() = partOfSpeech == null && meaning == null && ipa == null && reading == null
}

/**
 * Imported dictionary fields passed into the resolver by a later ticket.
 *
 * No dictionary table is read here; callers that have imported senses supply
 * the applicable fallback values. Passing `null` keeps built-in behavior.
 * [senses] preserves the full ordered paired tuples for detail displays.
 */
data class ImportedLexemeFields(
    val meaning: String? = null,
    val ipa: String? = null,
    val reading: String? = null,
    val partOfSpeech: String? = null,
    val senses: List<ImportedLexemeSense> = emptyList(),
)

/**
 * Reactive lookup of the imported dictionary's fallback fields for one K.
 *
 * Implementations observe Room so an import update or removal re-resolves the
 * effective fields without promoting imported values into built-in columns.
 */
fun interface ImportedFieldsLookup {
    fun fields(language: String, normalizedForm: String): Flow<ImportedLexemeFields?>
}

/**
 * Summary of one head's ordered imported senses: each field independently takes
 * the first nonblank value in `senseOrder`. Head-only entries (zero senses) and
 * blank cells yield no fallback for that field.
 */
fun importedLexemeFields(rows: List<VocabularyImportedSenseRow>): ImportedLexemeFields? {
    if (rows.isEmpty()) return null
    fun first(selector: (VocabularyImportedSenseRow) -> String?): String? =
        rows.asSequence()
            .mapNotNull { selector(it)?.trim()?.takeIf { value -> value.isNotEmpty() } }
            .firstOrNull()
    val fields = ImportedLexemeFields(
        meaning = first { it.meaning },
        ipa = first { it.ipa },
        reading = first { it.reading },
        partOfSpeech = first { it.partOfSpeech },
    )
    if (fields.meaning == null && fields.ipa == null && fields.reading == null &&
        fields.partOfSpeech == null
    ) {
        return null
    }
    val senses = rows.map { row ->
        ImportedLexemeSense(
            partOfSpeech = present(row.partOfSpeech),
            meaning = present(row.meaning),
            ipa = present(row.ipa),
            reading = present(row.reading),
        )
    }.filter { !it.isBlank }
    return fields.copy(senses = senses)
}

/** Room-backed [ImportedFieldsLookup] over the shared lexeme/dictionary DAO. */
class RoomImportedFieldsLookup(
    private val lexemeDao: LexemeDao,
) : ImportedFieldsLookup {
    override fun fields(language: String, normalizedForm: String): Flow<ImportedLexemeFields?> =
        lexemeDao.observeImportedSenseRows(language, normalizedForm)
            .map { rows -> importedLexemeFields(rows) }
}

/** Effective fields for one lexeme, each resolved independently. */
data class ResolvedLexemeFields(
    val language: String,
    val meaning: ResolvedLexemeField,
    /** English IPA or Japanese kana reading, whichever the language uses. */
    val pronunciation: ResolvedLexemeField,
    val partOfSpeech: ResolvedLexemeField,
) {
    /** IPA for English, kana reading for Japanese. */
    val pronunciationField: UserOverrideField
        get() = if (language == "ja") UserOverrideField.READING else UserOverrideField.IPA

    /** Prefix used by detail/review pronunciation lines. */
    val pronunciationPrefix: String
        get() = if (language == "ja") "读音（假名）：" else "IPA："
}

/** Trims a candidate value; blank/absent is not a value. */
private fun present(value: String?): String? =
    value?.trim()?.takeIf { it.isNotEmpty() }

/**
 * Per-field precedence: correction → built-in → imported → missing.
 *
 * Pure and side-effect free: a correction never mutates the built-in source and
 * removing it simply reveals the latest fallback on the next read.
 */
fun resolveLexemeField(
    correction: String?,
    builtIn: String?,
    imported: String? = null,
): ResolvedLexemeField {
    present(correction)?.let { return ResolvedLexemeField(it, FieldOrigin.USER_CORRECTION) }
    present(builtIn)?.let { return ResolvedLexemeField(it, FieldOrigin.BUILT_IN) }
    present(imported)?.let { return ResolvedLexemeField(it, FieldOrigin.IMPORTED) }
    return ResolvedLexemeField(null, FieldOrigin.MISSING)
}

/**
 * Resolves meaning, pronunciation and part of speech independently for [language].
 *
 * Only the language's own pronunciation field is consulted: an IPA correction
 * on a Japanese lexeme (or a reading correction on an English one) is ignored
 * even if a damaged row exists. Part of speech has no learner correction today;
 * it still follows built-in → imported → missing.
 */
fun resolveLexemeFields(
    language: String,
    builtInMeaning: String?,
    builtInIpa: String?,
    builtInReading: String?,
    builtInPartOfSpeech: String?,
    meaningOverride: String?,
    ipaOverride: String?,
    readingOverride: String?,
    imported: ImportedLexemeFields? = null,
): ResolvedLexemeFields {
    val japanese = language == "ja"
    val meaning = resolveLexemeField(
        correction = meaningOverride,
        builtIn = builtInMeaning,
        imported = imported?.meaning,
    )
    val pronunciation = if (japanese) {
        resolveLexemeField(
            correction = readingOverride,
            builtIn = builtInReading,
            imported = imported?.reading,
        )
    } else {
        resolveLexemeField(
            correction = ipaOverride,
            builtIn = builtInIpa,
            imported = imported?.ipa,
        )
    }
    val partOfSpeech = resolveLexemeField(
        correction = null,
        builtIn = builtInPartOfSpeech,
        imported = imported?.partOfSpeech,
    )
    return ResolvedLexemeFields(
        language = language,
        meaning = meaning,
        pronunciation = pronunciation,
        partOfSpeech = partOfSpeech,
    )
}
