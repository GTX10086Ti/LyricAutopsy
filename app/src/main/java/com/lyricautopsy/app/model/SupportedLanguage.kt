package com.lyricautopsy.app.model

/**
 * Languages supported by the first release.
 *
 * [tag] is the persisted/storage value (ISO 639-1); [displayName] is the
 * Chinese label shown in the UI. [englishName] is kept so selection controls can
 * show both names without hard-coding them in composables.
 */
enum class SupportedLanguage(
    val tag: String,
    val displayName: String,
    val englishName: String,
) {
    ENGLISH("en", "英语", "English"),
    JAPANESE("ja", "日语", "Japanese"),
    ;

    companion object {
        /** Resolves a persisted tag, treating blank/unknown values as missing. */
        fun fromTag(tag: String?): SupportedLanguage? =
            entries.firstOrNull { it.tag == tag?.trim() }
    }
}
