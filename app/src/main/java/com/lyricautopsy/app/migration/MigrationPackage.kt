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
 * Shape version of the migration package document written by this build.
 *
 * v2 (Ticket 16) adds version-scoped lyrics, sources, occurrence identities,
 * grammar packs, unbound hidden markers and practice clips. v3 (Ticket 21)
 * appends vocabulary settings, groups, memberships, imported dictionary entries
 * and effective study preferences. v4 (Ticket 03, V1.4) adds lexeme identity
 * fields (creation origin, recall cue, recognition-default marker), occurrence
 * manual-assignment flags and reserved optional pronunciation sections. v1, v2
 * and v3 stay readable through their own unchanged section/field contracts.
 *
 * Unknown versions are rejected rather than guessed: a misread backup could
 * silently drop review history or attach audio to the wrong track.
 */
const val MIGRATION_PACKAGE_SCHEMA_VERSION = 4

/** The original package shape, still read and restored by Ticket 15's path. */
const val MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION = 1

/** The v2 package shape, still read and restored by the existing restore path. */
const val MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION = 2

/** The v3 package shape with vocabulary and study preferences, still readable. */
const val MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION = 3

/**
 * Canonical section names. Each section is an independent JSON *array* stored
 * as a JSON string, so a later ticket can fill it with its own entities without
 * renegotiating the Manifest contract laid down here.
 */
object MigrationSections {
    const val TRACKS = "tracks"
    const val LYRIC_VERSIONS = "lyricVersions"
    const val LYRIC_LINES = "lyricLines"
    const val LEXEMES = "lexemes"
    const val OCCURRENCES = "occurrences"
    const val REVIEW_STATES = "reviewStates"
    const val REVIEW_EVENTS = "reviewEvents"
    const val GRAMMAR_PACKS = "grammarPacks"
    const val UNBOUND_GRAMMAR_MARKERS = "unboundGrammarMarkers"
    const val PRACTICE_CLIPS = "practiceClips"
    const val AUDIO_FILES = "audioFiles"
    /** Reserved for T16.4/T17; counted now so old backups can be absorbed later. */
    const val USER_CONTENT = "userContent"
    const val LANGUAGE_PACKS = "languagePacks"

    /** v3 (Ticket 21) portable vocabulary and study settings. */
    const val VOCABULARY_SETTINGS = "vocabularySettings"
    const val VOCABULARY_GROUPS = "vocabularyGroups"
    const val VOCABULARY_MEMBERSHIPS = "vocabularyMemberships"
    const val VOCABULARY_ENTRIES = "vocabularyEntries"
    const val STUDY_PREFERENCES = "studyPreferences"

    /**
     * v4 (Ticket 03) optional pronunciation sections. Ticket 24 writes
     * [PRONUNCIATION_TARGETS] flag/note rows; the remaining five stay empty until
     * their own features land. Readers tolerate their absence so older or partial
     * v4 backups never erase newer local data during merge.
     */
    const val DICTIONARY_PACKAGE_RECEIPTS = "dictionaryPackageReceipts"
    const val PRONUNCIATION_PACKS = "pronunciationPacks"
    const val PRONUNCIATION_RECORDINGS = "pronunciationRecordings"
    const val PRONUNCIATION_TARGETS = "pronunciationTargets"
    const val PRONUNCIATION_LINKS = "pronunciationLinks"
    const val PENDING_PRONUNCIATIONS = "pendingPronunciations"

    /** Original v1 section list and order; required verbatim when reading v1. */
    val ALL_V1: List<String> = listOf(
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

    /** Current v2 section list and order. */
    val ALL_V2: List<String> = listOf(
        TRACKS,
        LYRIC_VERSIONS,
        LYRIC_LINES,
        LEXEMES,
        OCCURRENCES,
        REVIEW_STATES,
        REVIEW_EVENTS,
        GRAMMAR_PACKS,
        UNBOUND_GRAMMAR_MARKERS,
        PRACTICE_CLIPS,
        AUDIO_FILES,
        USER_CONTENT,
        LANGUAGE_PACKS,
    )

    /** Current v3 section list and order: v2 plus the five portable vocabulary sections. */
    val ALL_V3: List<String> = ALL_V2 + listOf(
        VOCABULARY_SETTINGS,
        VOCABULARY_GROUPS,
        VOCABULARY_MEMBERSHIPS,
        VOCABULARY_ENTRIES,
        STUDY_PREFERENCES,
    )

    /** Reserved v4 optional sections; absent sections mean "no data" on read. */
    val OPTIONAL_V4: List<String> = listOf(
        DICTIONARY_PACKAGE_RECEIPTS,
        PRONUNCIATION_PACKS,
        PRONUNCIATION_RECORDINGS,
        PRONUNCIATION_TARGETS,
        PRONUNCIATION_LINKS,
        PENDING_PRONUNCIATIONS,
    )

    /** v4 section list and order: v3 plus the reserved optional sections. */
    val ALL_V4: List<String> = ALL_V3 + OPTIONAL_V4

    /** Current canonical sections; older packages are checked against their own list. */
    val ALL: List<String> = ALL_V4

    /** Sections belonging to [schemaVersion], or null for an unsupported one. */
    fun forSchemaVersion(schemaVersion: Int): List<String>? = when (schemaVersion) {
        MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION -> ALL_V1
        MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION -> ALL_V2
        MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION -> ALL_V3
        MIGRATION_PACKAGE_SCHEMA_VERSION -> ALL_V4
        else -> null
    }

    /** Canonical section order for the given supported [schemaVersion]. */
    fun orderFor(schemaVersion: Int): List<String> = when (schemaVersion) {
        MIGRATION_PACKAGE_SCHEMA_VERSION -> ALL_V4
        MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION -> ALL_V3
        MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION -> ALL_V2
        MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION -> ALL_V1
        else -> ALL_V4
    }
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
     * v3 的语言设置总是为每个支持的语言写一行，因此只有设置、没有任何个人或词典数据时仍视为空包。
     * v4 的保留可选段在功能落地前总是空数组，因此不会改变空包判定。
     */
    fun isEmpty(): Boolean =
        manifest.dataSummary.copy(vocabularySettings = 0).isEmpty()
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
