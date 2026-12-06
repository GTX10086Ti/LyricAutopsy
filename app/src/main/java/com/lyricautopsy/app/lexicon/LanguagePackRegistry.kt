package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The packs compiled into the app, keyed by language.
 *
 * A missing entry is an explicit answer (`null`), not a silent fallback to
 * English: a Japanese line must not be tokenized with English rules.
 */
@Singleton
class LanguagePackRegistry @Inject constructor() {
    fun packFor(language: SupportedLanguage?): LanguagePack? = when (language) {
        SupportedLanguage.ENGLISH -> EnglishLanguagePack.INSTANCE
        // T07 adds the Japanese pack; until then the language is explicitly unsupported.
        SupportedLanguage.JAPANESE -> null
        null -> null
    }
}
