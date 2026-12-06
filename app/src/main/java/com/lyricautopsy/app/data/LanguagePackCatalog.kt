package com.lyricautopsy.app.data

import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Placeholder descriptors for the English and Japanese language packs.
 *
 * The first release does not bundle real dictionary assets, so:
 * - [PLACEHOLDER_VERSION] and [PLACEHOLDER_LICENSE] are explicitly marked placeholders;
 * - [ENGLISH_SIZE_BYTES] / [JAPANESE_SIZE_BYTES] are example byte counts, not
 *   measured asset sizes, and the UI labels them with [PLACEHOLDER_SIZE_NOTE];
 * - every seeded row starts as [LanguagePackInstallationState.MISSING].
 *
 * Replace these constants (and set INSTALLED) when real assets ship.
 */
object LanguagePackCatalog {
    const val PLACEHOLDER_VERSION: String = "0.1.0-placeholder"
    const val PLACEHOLDER_LICENSE: String = "CC-BY-SA-4.0（占位，待真实词典发布时确认）"

    /** Shown next to the size so a placeholder byte count is never read as measured. */
    const val PLACEHOLDER_SIZE_NOTE: String = "示例值，真实词典资产发布后更新"

    const val ENGLISH_SIZE_BYTES: Long = 9_437_184L
    const val JAPANESE_SIZE_BYTES: Long = 11_010_048L

    fun descriptors(now: Long): List<LanguagePackEntity> = listOf(
        LanguagePackEntity(
            language = SupportedLanguage.ENGLISH.tag,
            version = PLACEHOLDER_VERSION,
            sizeBytes = ENGLISH_SIZE_BYTES,
            license = PLACEHOLDER_LICENSE,
            installationState = LanguagePackInstallationState.MISSING.storageKey,
            updatedAt = now,
        ),
        LanguagePackEntity(
            language = SupportedLanguage.JAPANESE.tag,
            version = PLACEHOLDER_VERSION,
            sizeBytes = JAPANESE_SIZE_BYTES,
            license = PLACEHOLDER_LICENSE,
            installationState = LanguagePackInstallationState.MISSING.storageKey,
            updatedAt = now,
        ),
    )
}
