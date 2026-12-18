package com.lyricautopsy.app.usercontent

import com.lyricautopsy.app.data.Familiarity

/**
 * Everything the learner owns about one lexeme, in one immutable value.
 *
 * This is a **view** of the user-content layer only: the dictionary meaning,
 * the part of speech and the lyrics stay in their own source tables and are
 * never copied here, so reading this model can never be mistaken for generated
 * data and writing it can never overwrite one.
 */
data class LexemeUserContent(
    val lexemeId: Long,
    val note: String? = null,
    val familiarity: Familiarity = Familiarity.UNKNOWN,
    val hidden: Boolean = false,
    /** Normalized tag names, sorted for a stable rendering order. */
    val tags: List<String> = emptyList(),
    /** The learner's meaning correction, or null when the source meaning is shown. */
    val meaningOverride: String? = null,
    /** The learner's English IPA correction, or null. */
    val ipaOverride: String? = null,
    /** The learner's Japanese kana correction, or null. */
    val readingOverride: String? = null,
) {
    /** The pronunciation correction that applies to [language] (IPA vs kana). */
    fun pronunciationOverride(language: String): String? =
        if (language == "ja") readingOverride else ipaOverride

    /**
     * True when anything is actually set; an untouched lexeme has no content row.
     *
     * Read-side helper (the UI and the tests use it to tell "empty" from "owned"):
     * it counts every user field, including tags and corrections, so it never
     * reports an lexeme with only a tag as empty.
     */
    val hasAnyContent: Boolean
        get() = note != null || familiarity != Familiarity.UNKNOWN || hidden ||
            tags.isNotEmpty() || meaningOverride != null ||
            ipaOverride != null || readingOverride != null
}

/**
 * The one tag identity rule in the app: trim, collapse inner whitespace to a
 * single space, and lowercase; a blank name is no tag at all ([null]).
 *
 * It is shared (not duplicated) so "Noun", " noun" and "NOUN" are one tag in the
 * repository, in restore and in the tests that assert the stored name.
 */
internal fun normalizeTag(raw: String): String? =
    raw.trim().replace(TAG_WHITESPACE, " ").takeIf { it.isNotEmpty() }?.lowercase()

private val TAG_WHITESPACE = Regex("\\s+")

/** Where the meaning shown on a lexeme card came from. */
enum class MeaningOrigin(val label: String) {
    /** A user correction; the source meaning still exists untouched. */
    USER_OVERRIDE("我的纠正"),
    DICTIONARY("词典基义"),
    NONE("暂无释义"),
}

/**
 * Pure precedence rule for a displayed meaning: a **non-blank user override
 * wins** and is labelled [MeaningOrigin.USER_OVERRIDE]; otherwise the source
 * meaning is shown with [MeaningOrigin.DICTIONARY]; with neither the state is
 * [MeaningOrigin.NONE].
 *
 * The function never writes anything — the source `lexemes.baseMeaning` is
 * untouched, so clearing the override restores the dictionary text exactly.
 */
fun effectiveMeaning(
    baseMeaning: String?,
    override: String?,
): Pair<String?, MeaningOrigin> {
    val corrected = override?.trim()?.takeIf { it.isNotEmpty() }
    if (corrected != null) return corrected to MeaningOrigin.USER_OVERRIDE
    val base = baseMeaning?.takeIf { it.isNotBlank() }
    return if (base != null) base to MeaningOrigin.DICTIONARY else null to MeaningOrigin.NONE
}
