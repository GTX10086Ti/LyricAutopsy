package com.lyricautopsy.app.migration

/**
 * Stable marker written into every local migration package.
 *
 * It is deliberately separate from the Grammar Pack and user-content formats:
 * a file that is a valid document of another contract must never be mistaken
 * for a complete backup. The name is independent of the application version so
 * files remain recognisable after the app is renamed or upgraded.
 */
const val MIGRATION_PACKAGE_FORMAT = "lyricautopsy-migration-package"

/**
 * Shape version of the migration package document.
 *
 * Unknown versions are rejected rather than guessed: a misread backup could
 * silently drop review history or attach audio to the wrong track.
 */
const val MIGRATION_PACKAGE_SCHEMA_VERSION = 1

/**
 * Canonical section names. Each section is an independent JSON *array* stored
 * as a JSON string, so a later ticket can fill it with its own entities without
 * renegotiating the Manifest contract laid down here.
 */
object MigrationSections {
    const val TRACKS = "tracks"
    const val LYRIC_LINES = "lyricLines"
    const val LEXEMES = "lexemes"
    const val OCCURRENCES = "occurrences"
    const val REVIEW_STATES = "reviewStates"
    const val REVIEW_EVENTS = "reviewEvents"
    const val GRAMMAR_PACKS = "grammarPacks"
    const val AUDIO_FILES = "audioFiles"
    /** Reserved for T16.4/T17; counted now so old backups can be absorbed later. */
    const val USER_CONTENT = "userContent"
    const val LANGUAGE_PACKS = "languagePacks"

    val ALL: List<String> = listOf(
        TRACKS,
        LYRIC_LINES,
        LEXEMES,
        OCCURRENCES,
        REVIEW_STATES,
        REVIEW_EVENTS,
        GRAMMAR_PACKS,
        AUDIO_FILES,
        USER_CONTENT,
        LANGUAGE_PACKS,
    )
}

/**
 * Versioned Manifest. `appVersionName`/`appVersionCode` are injected by the
 * exporter (in production, from the application's build version) rather than
 * hard-coded here, so this pure-Kotlin contract stays unit-testable and an
 * older app can still read a newer package's declared producer version.
 */
data class MigrationManifest(
    val exportedAt: Long,
    val appVersionName: String,
    val appVersionCode: Long,
    val checksums: Map<String, String>,
    val dataSummary: MigrationDataSummary,
    val mediaPolicy: MigrationMediaPolicy,
    val format: String = MIGRATION_PACKAGE_FORMAT,
    val schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
)

/**
 * Package skeleton: a Manifest plus opaque, independently checksummed sections.
 * No business data is defined in T16.1; later tickets only add section content.
 */
data class MigrationPackage(
    val manifest: MigrationManifest,
    val sections: Map<String, String>,
) {
    /**
     * A learner-facing "nothing to back up" predicate, shared by encode and decode.
     *
     * validateAgainst 已校验每段摘要计数与 JSON 数组实际条目数一致，因此摘要全零即权威空包判定，
     * 不再重复解析 JSON 文本语义（"[ ]"、"[\n]" 等合法空白数组同样是空包）。
     */
    fun isEmpty(): Boolean = manifest.dataSummary.isEmpty()
}

/** Result of reading a package. [Rejected] always carries a Chinese, learner-facing reason. */
sealed interface MigrationPackageDecode {
    data class Valid(val migrationPackage: MigrationPackage) : MigrationPackageDecode
    data class Rejected(val reason: String) : MigrationPackageDecode
}

/** Result of writing a package; a rejected export writes no file. */
sealed interface MigrationPackageEncode {
    data class Valid(val text: String) : MigrationPackageEncode
    data class Rejected(val reason: String) : MigrationPackageEncode
}
