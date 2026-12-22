package com.lyricautopsy.app.library

import com.lyricautopsy.app.lexicon.LanguagePackRegistry
import com.lyricautopsy.app.model.SupportedLanguage

/** Built-in pack values for a headword when no learning-record columns exist. */
internal data class BuiltInLexemeFields(
    val meaning: String?,
    val ipa: String?,
    val reading: String?,
    val partOfSpeech: String?,
)

internal fun builtInLexemeFields(language: String, normalizedForm: String): BuiltInLexemeFields {
    val pack = LanguagePackRegistry().packFor(SupportedLanguage.fromTag(language))
    return BuiltInLexemeFields(
        meaning = pack?.meaning(normalizedForm),
        ipa = pack?.ipa(normalizedForm),
        reading = pack?.reading(normalizedForm),
        partOfSpeech = pack?.partOfSpeech(normalizedForm),
    )
}