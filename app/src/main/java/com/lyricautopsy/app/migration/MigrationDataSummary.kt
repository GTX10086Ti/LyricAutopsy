package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.MAX_JSON_CHARS
import com.lyricautopsy.app.usercontent.describeForError

/**
 * Counts declared by the exporter for every canonical data section.
 *
 * v2 (Ticket 16) adds [lyricVersions], [unboundGrammarMarkers] and
 * [practiceClips]. The three new fields default to zero so v1 manifests, which
 * never carried them, still decode into the same value object.
 */
data class MigrationDataSummary(
    val tracks: Int = 0,
    val lyricLines: Int = 0,
    val lexemes: Int = 0,
    val occurrences: Int = 0,
    val reviewStates: Int = 0,
    val reviewEvents: Int = 0,
    val grammarPacks: Int = 0,
    val audioFiles: Int = 0,
    val userContent: Int = 0,
    val languagePacks: Int = 0,
    val lyricVersions: Int = 0,
    val unboundGrammarMarkers: Int = 0,
    val practiceClips: Int = 0,
    val vocabularySettings: Int = 0,
    val vocabularyGroups: Int = 0,
    val vocabularyMemberships: Int = 0,
    val vocabularyEntries: Int = 0,
    val studyPreferences: Int = 0,
    val dictionaryPackageReceipts: Int = 0,
    val pronunciationPacks: Int = 0,
    val pronunciationRecordings: Int = 0,
    val pronunciationTargets: Int = 0,
    val pronunciationLinks: Int = 0,
    val pendingPronunciations: Int = 0,
) {
    /** True only when every section is declared to have no entries. */
    fun isEmpty(): Boolean = allCounts().all { it == 0 }

    /** Declared count for a canonical section, or null for an unrecognised one. */
    fun countFor(section: String): Int? = when (section) {
        MigrationSections.TRACKS -> tracks
        MigrationSections.LYRIC_VERSIONS -> lyricVersions
        MigrationSections.LYRIC_LINES -> lyricLines
        MigrationSections.LEXEMES -> lexemes
        MigrationSections.OCCURRENCES -> occurrences
        MigrationSections.REVIEW_STATES -> reviewStates
        MigrationSections.REVIEW_EVENTS -> reviewEvents
        MigrationSections.GRAMMAR_PACKS -> grammarPacks
        MigrationSections.UNBOUND_GRAMMAR_MARKERS -> unboundGrammarMarkers
        MigrationSections.PRACTICE_CLIPS -> practiceClips
        MigrationSections.AUDIO_FILES -> audioFiles
        MigrationSections.USER_CONTENT -> userContent
        MigrationSections.LANGUAGE_PACKS -> languagePacks
        MigrationSections.VOCABULARY_SETTINGS -> vocabularySettings
        MigrationSections.VOCABULARY_GROUPS -> vocabularyGroups
        MigrationSections.VOCABULARY_MEMBERSHIPS -> vocabularyMemberships
        MigrationSections.VOCABULARY_ENTRIES -> vocabularyEntries
        MigrationSections.STUDY_PREFERENCES -> studyPreferences
        MigrationSections.DICTIONARY_PACKAGE_RECEIPTS -> dictionaryPackageReceipts
        MigrationSections.PRONUNCIATION_PACKS -> pronunciationPacks
        MigrationSections.PRONUNCIATION_RECORDINGS -> pronunciationRecordings
        MigrationSections.PRONUNCIATION_TARGETS -> pronunciationTargets
        MigrationSections.PRONUNCIATION_LINKS -> pronunciationLinks
        MigrationSections.PENDING_PRONUNCIATIONS -> pendingPronunciations
        else -> null
    }

    /** Fixed-order v4 counts, also used for the stable JSON key order. */
    fun allCounts(): List<Int> = listOf(
        tracks,
        lyricVersions,
        lyricLines,
        lexemes,
        occurrences,
        reviewStates,
        reviewEvents,
        grammarPacks,
        unboundGrammarMarkers,
        practiceClips,
        audioFiles,
        userContent,
        languagePacks,
        vocabularySettings,
        vocabularyGroups,
        vocabularyMemberships,
        vocabularyEntries,
        studyPreferences,
        dictionaryPackageReceipts,
        pronunciationPacks,
        pronunciationRecordings,
        pronunciationTargets,
        pronunciationLinks,
        pendingPronunciations,
    )

    /** Fixed-order counts for [schemaVersion]; older versions keep their original keys. */
    fun countsFor(schemaVersion: Int): List<Int> = when (schemaVersion) {
        MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION -> listOf(
            tracks,
            lyricLines,
            lexemes,
            occurrences,
            reviewStates,
            reviewEvents,
            grammarPacks,
            audioFiles,
            userContent,
            languagePacks,
        )
        MIGRATION_PACKAGE_LEGACY_V2_SCHEMA_VERSION -> listOf(
            tracks,
            lyricVersions,
            lyricLines,
            lexemes,
            occurrences,
            reviewStates,
            reviewEvents,
            grammarPacks,
            unboundGrammarMarkers,
            practiceClips,
            audioFiles,
            userContent,
            languagePacks,
        )
        MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION -> listOf(
            tracks,
            lyricVersions,
            lyricLines,
            lexemes,
            occurrences,
            reviewStates,
            reviewEvents,
            grammarPacks,
            unboundGrammarMarkers,
            practiceClips,
            audioFiles,
            userContent,
            languagePacks,
            vocabularySettings,
            vocabularyGroups,
            vocabularyMemberships,
            vocabularyEntries,
            studyPreferences,
        )
        else -> allCounts()
    }

    /**
     * Rejects a Manifest whose counts disagree with the sections, naming the
     * offending section in Chinese. A declared non-zero count with no section is
     * just as inconsistent as a section with the wrong number of entries.
     */
    fun validateAgainst(
        sections: Map<String, String>,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): String? {
        val allowed = MigrationSections.forSchemaVersion(schemaVersion)
            ?: return "不支持的迁移包 schemaVersion：$schemaVersion"
        for ((section, text) in sections.toSortedMap()) {
            val expected = countFor(section)
                ?: return "迁移包包含未知数据段 '$section'，schemaVersion $schemaVersion 无法识别"
            if (section !in allowed) {
                return "迁移包包含 schemaVersion $schemaVersion 不支持的数据段 '$section'"
            }
            if (text.length > MAX_JSON_CHARS) {
                return "数据段 '$section' 超过大小上限（$MAX_JSON_CHARS 字符），无法读取"
            }
            val node = try {
                Json.parse(text)
            } catch (exception: JsonException) {
                return "数据段 '$section' 不是合法 JSON：${exception.message ?: "格式错误"}"
            }
            if (node !is JsonValue.Arr) {
                return "数据段 '$section' 必须是 JSON 数组，收到 ${node.describeForError()}"
            }
            val actual = node.items.size
            if (actual != expected) {
                return "数据段 '$section' 的摘要计数为 $expected，实际条目数为 $actual"
            }
        }
        for (section in allowed) {
            val expected = countFor(section) ?: continue
            if (expected > 0 && !sections.containsKey(section)) {
                return "数据段 '$section' 的摘要计数为 $expected，但包中缺少该段"
            }
        }
        return null
    }

    companion object {
        /**
         * Derives counts from section arrays. Returns null when a section is not
         * a JSON array, so callers can reject instead of exporting a self-
         * inconsistent package. Missing sections count as zero.
         */
        fun fromSections(
            sections: Map<String, String>,
            schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
        ): MigrationDataSummary? {
            val allowed = MigrationSections.forSchemaVersion(schemaVersion) ?: return null
            val counts = mutableMapOf<String, Int>()
            for (section in allowed) {
                val text = sections[section] ?: continue
                if (text.length > MAX_JSON_CHARS) return null
                val node = try {
                    Json.parse(text)
                } catch (exception: JsonException) {
                    return null
                }
                if (node !is JsonValue.Arr) return null
                counts[section] = node.items.size
            }
            return MigrationDataSummary(
                tracks = counts[MigrationSections.TRACKS] ?: 0,
                lyricLines = counts[MigrationSections.LYRIC_LINES] ?: 0,
                lexemes = counts[MigrationSections.LEXEMES] ?: 0,
                occurrences = counts[MigrationSections.OCCURRENCES] ?: 0,
                reviewStates = counts[MigrationSections.REVIEW_STATES] ?: 0,
                reviewEvents = counts[MigrationSections.REVIEW_EVENTS] ?: 0,
                grammarPacks = counts[MigrationSections.GRAMMAR_PACKS] ?: 0,
                audioFiles = counts[MigrationSections.AUDIO_FILES] ?: 0,
                userContent = counts[MigrationSections.USER_CONTENT] ?: 0,
                languagePacks = counts[MigrationSections.LANGUAGE_PACKS] ?: 0,
                lyricVersions = counts[MigrationSections.LYRIC_VERSIONS] ?: 0,
                unboundGrammarMarkers = counts[MigrationSections.UNBOUND_GRAMMAR_MARKERS] ?: 0,
                practiceClips = counts[MigrationSections.PRACTICE_CLIPS] ?: 0,
                vocabularySettings = counts[MigrationSections.VOCABULARY_SETTINGS] ?: 0,
                vocabularyGroups = counts[MigrationSections.VOCABULARY_GROUPS] ?: 0,
                vocabularyMemberships = counts[MigrationSections.VOCABULARY_MEMBERSHIPS] ?: 0,
                vocabularyEntries = counts[MigrationSections.VOCABULARY_ENTRIES] ?: 0,
                studyPreferences = counts[MigrationSections.STUDY_PREFERENCES] ?: 0,
                dictionaryPackageReceipts = counts[MigrationSections.DICTIONARY_PACKAGE_RECEIPTS] ?: 0,
                pronunciationPacks = counts[MigrationSections.PRONUNCIATION_PACKS] ?: 0,
                pronunciationRecordings = counts[MigrationSections.PRONUNCIATION_RECORDINGS] ?: 0,
                pronunciationTargets = counts[MigrationSections.PRONUNCIATION_TARGETS] ?: 0,
                pronunciationLinks = counts[MigrationSections.PRONUNCIATION_LINKS] ?: 0,
                pendingPronunciations = counts[MigrationSections.PENDING_PRONUNCIATIONS] ?: 0,
            )
        }
    }
}
