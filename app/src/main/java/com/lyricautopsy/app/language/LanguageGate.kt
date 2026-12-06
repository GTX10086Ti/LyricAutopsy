package com.lyricautopsy.app.language

import com.lyricautopsy.app.model.SupportedLanguage

/**
 * The user-confirmed language that gates saving an import.
 *
 * [primaryLanguage] is the track-level language and is null until the user has
 * picked one. [confirmed] records an *explicit* user action (tapping a language
 * chip or the confirm button). Detection only produces a suggestion and never
 * sets [confirmed], so even a high-confidence result cannot be saved without a
 * deliberate confirmation.
 *
 * [lineLanguages] is the per-line detection, kept as a separate layer so a mixed
 * song can store different language tags per line and no line value is ever
 * derived from [primaryLanguage].
 */
data class LanguageGate(
    val primaryLanguage: SupportedLanguage?,
    val isMixedLanguage: Boolean,
    val lineLanguages: List<String?>? = null,
    val confirmed: Boolean = false,
) {
    /** Saving is allowed only after an explicit confirmation of a chosen language. */
    val isConfirmed: Boolean get() = confirmed && primaryLanguage != null

    companion object {
        val Unconfirmed = LanguageGate(
            primaryLanguage = null,
            isMixedLanguage = false,
            confirmed = false,
        )
    }
}
