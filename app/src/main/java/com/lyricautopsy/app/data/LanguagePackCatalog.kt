package com.lyricautopsy.app.data

import com.lyricautopsy.app.lexicon.EnglishLanguagePack
import com.lyricautopsy.app.model.SupportedLanguage

/**
 * Descriptors for the language packs known to the app.
 *
 * English is a real, built-in core pack: rules and a small curated vocabulary are
 * compiled into the app (see [EnglishLanguagePack]), so the row is INSTALLED and
 * its version/license/size describe that core pack. [ENGLISH_CORE_SIZE_BYTES] is
 * an approximate size of the rules and word lists in this repository, not a
 * measured download artifact — [CORE_SIZE_NOTE] says so in the UI.
 *
 * Japanese has no assets yet, so it stays a MISSING placeholder with an explicit
 * placeholder version/license; AC4 (a missing pack is an explicit state) is
 * proven by this row.
 */
object LanguagePackCatalog {
    /** Version of the built-in English core pack (single source of truth). */
    const val ENGLISH_CORE_VERSION: String = EnglishLanguagePack.CORE_VERSION

    /** Self-authored core pack released under CC0; no third-party dictionary bytes. */
    const val ENGLISH_CORE_LICENSE: String = "CC0-1.0（自建核心包）"

    /**
     * Approximate byte size of the compiled rules and core word lists (~16 KB of
     * Kotlin source and word tables). Not a measured asset size and not a
     * dictionary download; the UI labels it with [CORE_SIZE_NOTE].
     */
    const val ENGLISH_CORE_SIZE_BYTES: Long = 16_384L

    const val PLACEHOLDER_VERSION: String = "0.1.0-placeholder"
    const val PLACEHOLDER_LICENSE: String = "CC-BY-SA-4.0（占位，待真实词典发布时确认）"

    /** Shown next to the size so an approximate core-pack size is never read as measured. */
    const val CORE_SIZE_NOTE: String = "内置核心包规则/词表近似体积（约 16 KB），非真实词典资产"

    /** Shown next to the size of a still-missing pack. */
    const val PLACEHOLDER_SIZE_NOTE: String = "示例值，真实词典资产发布后更新"

    const val JAPANESE_SIZE_BYTES: Long = 11_010_048L

    /** Picks the honest size caveat for the pack's version. */
    fun sizeNote(version: String): String =
        if (version == ENGLISH_CORE_VERSION) CORE_SIZE_NOTE else PLACEHOLDER_SIZE_NOTE

    fun descriptors(now: Long): List<LanguagePackEntity> = listOf(
        LanguagePackEntity(
            language = SupportedLanguage.ENGLISH.tag,
            version = ENGLISH_CORE_VERSION,
            sizeBytes = ENGLISH_CORE_SIZE_BYTES,
            license = ENGLISH_CORE_LICENSE,
            installationState = LanguagePackInstallationState.INSTALLED.storageKey,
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
