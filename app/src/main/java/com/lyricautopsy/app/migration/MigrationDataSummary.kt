package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.describeForError

/**
 * Counts declared by the exporter for every canonical data section.
 *
 * [userContent] is counted from day one even though T16.1 writes no such data:
 * the T09 user-content format can then be absorbed by T16.4/T17 without
 * changing the Manifest schema. [languagePacks] likewise reserves the
 * language-pack version information the interoperability spec requires.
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
) {
    /** True only when every section is declared to have no entries. */
    fun isEmpty(): Boolean = allCounts().all { it == 0 }

    /** Declared count for a canonical section, or null for an unrecognised one. */
    fun countFor(section: String): Int? = when (section) {
        MigrationSections.TRACKS -> tracks
        MigrationSections.LYRIC_LINES -> lyricLines
        MigrationSections.LEXEMES -> lexemes
        MigrationSections.OCCURRENCES -> occurrences
        MigrationSections.REVIEW_STATES -> reviewStates
        MigrationSections.REVIEW_EVENTS -> reviewEvents
        MigrationSections.GRAMMAR_PACKS -> grammarPacks
        MigrationSections.AUDIO_FILES -> audioFiles
        MigrationSections.USER_CONTENT -> userContent
        MigrationSections.LANGUAGE_PACKS -> languagePacks
        else -> null
    }

    /** Fixed-order counts, also used for the stable JSON key order. */
    fun allCounts(): List<Int> = listOf(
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

    /**
     * Rejects a Manifest whose counts disagree with the sections, naming the
     * offending section in Chinese. A declared non-zero count with no section is
     * just as inconsistent as a section with the wrong number of entries.
     */
    fun validateAgainst(sections: Map<String, String>): String? {
        for ((section, text) in sections.toSortedMap()) {
            val expected = countFor(section)
                ?: return "迁移包包含未知数据段 '$section'，schemaVersion $MIGRATION_PACKAGE_SCHEMA_VERSION 无法识别"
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
        for (section in MigrationSections.ALL) {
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
        fun fromSections(sections: Map<String, String>): MigrationDataSummary? {
            val counts = mutableMapOf<String, Int>()
            for (section in MigrationSections.ALL) {
                val text = sections[section] ?: continue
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
            )
        }
    }
}
