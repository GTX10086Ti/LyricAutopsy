package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage

/**
 * One linguistic unit found in a lyric line.
 *
 * [utf16Start] / [utf16End] are Kotlin `String` indices, i.e. UTF-16 code units
 * of the exact text the pack was run on (the line's display text). A phrase
 * token covers every code unit between its first and last word, inner spaces
 * included, so a highlight can be drawn over the whole expression.
 *
 * [normalized] is the display-independent form the pack produces (lower case,
 * apostrophes unified); [lemma] is the dictionary head form used as the lexeme
 * identity.
 */
data class TokenSpan(
    val surface: String,
    val utf16Start: Int,
    val utf16End: Int,
    val normalized: String,
    val lemma: String,
) {
    /** True when the token covers more than one word (a phrase or fixed expression). */
    val isPhrase: Boolean get() = normalized.contains(' ')
}

/**
 * A language pack owns everything language specific: tokenization, normalization,
 * lemmatization, stop words, phrase inventory, pronunciation and a minimal
 * dictionary (head form, gloss, part of speech).
 *
 * Tokenization is not assumed to be whitespace based: each pack decides how its
 * text splits, which is what lets a Japanese pack (T07) coexist with English.
 */
interface LanguagePack {
    val language: SupportedLanguage

    /** Installed core-pack version; mirrored into the persisted pack descriptor. */
    val version: String

    /** Words that are never learning units (function words). */
    val stopWords: Set<String>

    /** Phrase inventory, matched greedily and longest-first. */
    val phrases: List<String>

    /** Splits [text] into word and phrase spans with UTF-16 offsets. */
    fun tokenize(text: String): List<TokenSpan>

    /** Display-independent form (case folding, apostrophe unification). */
    fun normalize(surface: String): String

    /** Dictionary head form for [surface]. Returns [normalize] output when unknown. */
    fun lemmatize(surface: String): String

    /** Pronunciation for a head form, or null when the core pack has no entry. */
    fun ipa(lemma: String): String?

    /** Base dictionary meaning for a head form, or null when not covered. */
    fun meaning(lemma: String): String?

    /** Coarse part of speech for a head form, or null when not covered. */
    fun partOfSpeech(lemma: String): String?

    /** True when [surface] normalizes to one of [stopWords]. */
    fun isStopWord(surface: String): Boolean = stopWords.contains(normalize(surface))
}
