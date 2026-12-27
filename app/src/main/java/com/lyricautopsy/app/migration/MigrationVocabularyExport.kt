package com.lyricautopsy.app.migration

import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.study.ScopeMode
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * One language's portable vocabulary settings (v3).
 *
 * `dictionaryIncluded = false` deliberately marks an **omitted** imported
 * dictionary, which is different from an included dictionary that currently
 * has zero entries. `dictionaryRevision` is local bookkeeping and never
 * travels; a restore recomputes revisions from what actually changed.
 */
data class ExportedVocabularySettings(
    val language: String,
    val scopeMode: String,
    val dictionaryIncluded: Boolean,
)

/** One persisted group, including empty groups. [groupKey] is the portable identity. */
data class ExportedVocabularyGroup(
    val language: String,
    val groupKey: String,
    val displayName: String,
    val selected: Boolean,
)

/**
 * One group membership keyed by `(language, groupKey, normalizedForm)`.
 * Unmatched heads are valid: membership never requires a dictionary entry or a
 * learning record.
 */
data class ExportedVocabularyMembership(
    val language: String,
    val groupKey: String,
    val normalizedForm: String,
)

/**
 * One ordered sense tuple. Fields are nullable and kept paired exactly as
 * stored; `searchKey` and `senseOrder` are local derived values and are rebuilt
 * on restore instead of exported.
 */
data class ExportedVocabularySense(
    val partOfSpeech: String? = null,
    val meaning: String? = null,
    val ipa: String? = null,
    val reading: String? = null,
)

/**
 * One imported dictionary head keyed by K `(language, normalizedForm)`.
 * [senses] is the full ordered sense list; a head with zero senses is a valid
 * recognition-only entry.
 */
data class ExportedVocabularyEntry(
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val senses: List<ExportedVocabularySense>,
)

/**
 * One learning record's effective study preference. Every exported learning
 * record carries its effective value, including FOLLOW, so a replacement
 * restore can reset a previous FORCE/IGNORE exception.
 */
data class ExportedStudyPreference(
    val lexemeUuid: String,
    val preference: String,
)

/** The five v3 sections, in canonical order. */
data class MigrationVocabularyExportSnapshot(
    val settings: List<ExportedVocabularySettings> = emptyList(),
    val groups: List<ExportedVocabularyGroup> = emptyList(),
    val memberships: List<ExportedVocabularyMembership> = emptyList(),
    val entries: List<ExportedVocabularyEntry> = emptyList(),
    val studyPreferences: List<ExportedStudyPreference> = emptyList(),
) {
    fun isEmpty(): Boolean =
        settings.isEmpty() && groups.isEmpty() && memberships.isEmpty() &&
            entries.isEmpty() && studyPreferences.isEmpty()
}

/**
 * Pure-Kotlin codec for the five v3 vocabulary sections.
 *
 * Canonical row order is enforced by the export source (and stated in the
 * tests); the decoder validates identity, modes and portable references instead
 * of trusting row order. Unknown local details such as revisions, pending jobs
 * and derived lookup overlays are never part of this contract.
 */
object MigrationVocabularyExport {
    /** The five sections Ticket 21 owns, in [MigrationSections.ALL_V3] order. */
    fun sectionsOf(
        snapshot: MigrationVocabularyExportSnapshot,
    ): LinkedHashMap<String, String> = linkedMapOf(
        MigrationSections.VOCABULARY_SETTINGS to encodeSettings(snapshot.settings),
        MigrationSections.VOCABULARY_GROUPS to encodeGroups(snapshot.groups),
        MigrationSections.VOCABULARY_MEMBERSHIPS to encodeMemberships(snapshot.memberships),
        MigrationSections.VOCABULARY_ENTRIES to encodeEntries(snapshot.entries),
        MigrationSections.STUDY_PREFERENCES to encodeStudyPreferences(snapshot.studyPreferences),
    )

    fun encodeSettings(settings: List<ExportedVocabularySettings>): String = Json.write(
        JsonValue.Arr(settings.map { setting ->
            JsonValue.Obj(
                linkedMapOf(
                    "language" to JsonValue.Str(setting.language),
                    "scopeMode" to JsonValue.Str(setting.scopeMode),
                    "dictionaryIncluded" to JsonValue.Bool(setting.dictionaryIncluded),
                ),
            )
        }),
    )

    fun decodeSettings(text: String): List<ExportedVocabularySettings> =
        Json.parse(text).asArray(MigrationSections.VOCABULARY_SETTINGS).map { node ->
            val setting = node.asObject("vocabularySettings 条目")
            ExportedVocabularySettings(
                language = setting.string("language"),
                scopeMode = setting.string("scopeMode"),
                dictionaryIncluded = setting.bool("dictionaryIncluded"),
            )
        }

    fun encodeGroups(groups: List<ExportedVocabularyGroup>): String = Json.write(
        JsonValue.Arr(groups.map { group ->
            JsonValue.Obj(
                linkedMapOf(
                    "language" to JsonValue.Str(group.language),
                    "groupKey" to JsonValue.Str(group.groupKey),
                    "displayName" to JsonValue.Str(group.displayName),
                    "selected" to JsonValue.Bool(group.selected),
                ),
            )
        }),
    )

    fun decodeGroups(text: String): List<ExportedVocabularyGroup> =
        Json.parse(text).asArray(MigrationSections.VOCABULARY_GROUPS).map { node ->
            val group = node.asObject("vocabularyGroups 条目")
            ExportedVocabularyGroup(
                language = group.string("language"),
                groupKey = group.string("groupKey"),
                displayName = group.string("displayName"),
                selected = group.bool("selected"),
            )
        }

    fun encodeMemberships(memberships: List<ExportedVocabularyMembership>): String = Json.write(
        JsonValue.Arr(memberships.map { membership ->
            JsonValue.Obj(
                linkedMapOf(
                    "language" to JsonValue.Str(membership.language),
                    "groupKey" to JsonValue.Str(membership.groupKey),
                    "normalizedForm" to JsonValue.Str(membership.normalizedForm),
                ),
            )
        }),
    )

    fun decodeMemberships(text: String): List<ExportedVocabularyMembership> =
        Json.parse(text).asArray(MigrationSections.VOCABULARY_MEMBERSHIPS).map { node ->
            val membership = node.asObject("vocabularyMemberships 条目")
            ExportedVocabularyMembership(
                language = membership.string("language"),
                groupKey = membership.string("groupKey"),
                normalizedForm = membership.string("normalizedForm"),
            )
        }

    fun encodeEntries(entries: List<ExportedVocabularyEntry>): String = Json.write(
        JsonValue.Arr(entries.map { entry ->
            JsonValue.Obj(
                linkedMapOf(
                    "language" to JsonValue.Str(entry.language),
                    "normalizedForm" to JsonValue.Str(entry.normalizedForm),
                    "displayForm" to JsonValue.Str(entry.displayForm),
                    "senses" to JsonValue.Arr(entry.senses.map(::senseJson)),
                ),
            )
        }),
    )

    fun decodeEntries(text: String): List<ExportedVocabularyEntry> =
        Json.parse(text).asArray(MigrationSections.VOCABULARY_ENTRIES).map { node ->
            val entry = node.asObject("vocabularyEntries 条目")
            ExportedVocabularyEntry(
                language = entry.string("language"),
                normalizedForm = entry.string("normalizedForm"),
                displayForm = entry.string("displayForm"),
                senses = entry.array("senses").map { senseNode ->
                    val sense = senseNode.asObject("词典释义条目")
                    ExportedVocabularySense(
                        partOfSpeech = sense.nullableString("partOfSpeech"),
                        meaning = sense.nullableString("meaning"),
                        ipa = sense.nullableString("ipa"),
                        reading = sense.nullableString("reading"),
                    )
                },
            )
        }

    fun encodeStudyPreferences(preferences: List<ExportedStudyPreference>): String = Json.write(
        JsonValue.Arr(preferences.map { preference ->
            JsonValue.Obj(
                linkedMapOf(
                    "lexemeUuid" to JsonValue.Str(preference.lexemeUuid),
                    "preference" to JsonValue.Str(preference.preference),
                ),
            )
        }),
    )

    fun decodeStudyPreferences(text: String): List<ExportedStudyPreference> =
        Json.parse(text).asArray(MigrationSections.STUDY_PREFERENCES).map { node ->
            val preference = node.asObject("studyPreferences 条目")
            ExportedStudyPreference(
                lexemeUuid = preference.string("lexemeUuid"),
                preference = preference.string("preference"),
            )
        }

    /**
     * Reads the v3 sections. A v1/v2 package predates vocabulary sections and
     * normalizes to empty vocabulary (ALL scope, FOLLOW, no imported data).
     */
    fun decodeSnapshot(
        sections: Map<String, String>,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
        lexemeUuids: Set<String>? = null,
    ): MigrationVocabularyExportSnapshot {
        if (schemaVersion < MIGRATION_PACKAGE_LEGACY_V3_SCHEMA_VERSION) {
            return MigrationVocabularyExportSnapshot()
        }
        fun section(name: String): String =
            sections[name] ?: throw JsonException(
                "迁移包缺少数据段 '$name'，无法还原词汇与学习设置",
            )
        val snapshot = MigrationVocabularyExportSnapshot(
            settings = decodeSettings(section(MigrationSections.VOCABULARY_SETTINGS)),
            groups = decodeGroups(section(MigrationSections.VOCABULARY_GROUPS)),
            memberships = decodeMemberships(section(MigrationSections.VOCABULARY_MEMBERSHIPS)),
            entries = decodeEntries(section(MigrationSections.VOCABULARY_ENTRIES)),
            studyPreferences = decodeStudyPreferences(section(MigrationSections.STUDY_PREFERENCES)),
        )
        rejectionReason(snapshot, lexemeUuids = lexemeUuids)?.let { throw JsonException(it) }
        return snapshot
    }

    /**
     * The first structural rule [snapshot] breaks, or null when it is portable.
     *
     * Rejects duplicate portable keys, unsupported modes, dangling group
     * references, orphan preferences, incompatible language/field pairs and
     * dictionary rows that contradict an omission flag. Learner content itself
     * (meanings, labels, unmatched members) is preserved verbatim.
     */
    fun rejectionReason(
        snapshot: MigrationVocabularyExportSnapshot,
        lexemeUuids: Set<String>? = null,
        vocabularyRequired: Boolean = true,
    ): String? {
        if (!vocabularyRequired && snapshot.isEmpty()) return null
        val supportedTags = SupportedLanguage.entries.map { it.tag }.toSet()

        val settingsByLanguage = LinkedHashMap<String, ExportedVocabularySettings>()
        for (setting in snapshot.settings) {
            if (setting.language !in supportedTags) {
                return "词汇设置包含不支持的语言：${setting.language}"
            }
            if (settingsByLanguage.put(setting.language, setting) != null) {
                return "词汇设置的 language 重复：${setting.language}"
            }
            if (setting.scopeMode != ScopeMode.ALL.storageKey &&
                setting.scopeMode != ScopeMode.SELECTED.storageKey
            ) {
                return "语言 ${setting.language} 的 scopeMode 不支持：" +
                    "\"${setting.scopeMode}\"（仅支持 ${ScopeMode.ALL.storageKey} 或 " +
                    "${ScopeMode.SELECTED.storageKey}）"
            }
        }
        for (language in SupportedLanguage.entries.map { it.tag }.sorted()) {
            if (language !in settingsByLanguage) {
                return "词汇设置缺少语言 $language 的设置（每个支持的语言都必须有一条）"
            }
        }

        val groupKeys = HashSet<Pair<String, String>>()
        for (group in snapshot.groups) {
            if (group.language !in supportedTags) {
                return "词汇分组包含不支持的语言：${group.language}"
            }
            if (group.groupKey.isBlank()) {
                return "词汇分组缺少非空 groupKey（语言 ${group.language}）"
            }
            if (group.displayName.isBlank()) {
                return "词汇分组 ${group.language}/${group.groupKey} 缺少非空 displayName"
            }
            if (!groupKeys.add(group.language to group.groupKey)) {
                return "词汇分组重复：${group.language}/${group.groupKey}"
            }
        }

        val seenMemberships = HashSet<Triple<String, String, String>>()
        for (membership in snapshot.memberships) {
            if (membership.language !in supportedTags) {
                return "词汇成员包含不支持的语言：${membership.language}"
            }
            if (membership.groupKey.isBlank() || membership.normalizedForm.isBlank()) {
                return "词汇成员缺少非空 groupKey 或 normalizedForm：" +
                    "${membership.language}/${membership.groupKey}/${membership.normalizedForm}"
            }
            if ((membership.language to membership.groupKey) !in groupKeys) {
                return "词汇成员引用了不存在的分组 ${membership.language}/${membership.groupKey}" +
                    "（成员 ${membership.normalizedForm}）"
            }
            val triple = Triple(
                membership.language,
                membership.groupKey,
                membership.normalizedForm,
            )
            if (!seenMemberships.add(triple)) {
                return "词汇成员重复：${membership.language}/${membership.groupKey}/" +
                    membership.normalizedForm
            }
        }

        val seenHeads = HashSet<Pair<String, String>>()
        for (entry in snapshot.entries) {
            if (entry.language !in supportedTags) {
                return "词典条目包含不支持的语言：${entry.language}"
            }
            if (entry.normalizedForm.isBlank()) {
                return "词典条目缺少非空 normalizedForm（语言 ${entry.language}）"
            }
            if (entry.displayForm.isBlank()) {
                return "词典条目 ${entry.language}/${entry.normalizedForm} 缺少非空 displayForm"
            }
            if (!seenHeads.add(entry.language to entry.normalizedForm)) {
                return "词典条目重复：language=${entry.language}，" +
                    "normalizedForm=${entry.normalizedForm}"
            }
            val included = settingsByLanguage[entry.language]?.dictionaryIncluded
            if (included == false) {
                return "词典条目 ${entry.language}/${entry.normalizedForm} 与 " +
                    "dictionaryIncluded=false 矛盾：省略的词典不得包含条目"
            }
            for (sense in entry.senses) {
                if (entry.language == SupportedLanguage.ENGLISH.tag && sense.reading != null) {
                    return "词典条目 ${entry.language}/${entry.normalizedForm} 是英语词条，" +
                        "不接受假名读音 reading"
                }
                if (entry.language == SupportedLanguage.JAPANESE.tag && sense.ipa != null) {
                    return "词典条目 ${entry.language}/${entry.normalizedForm} 是日语词条，" +
                        "不接受 IPA 读音"
                }
            }
        }

        val seenPreferences = HashSet<String>()
        for (preference in snapshot.studyPreferences) {
            if (preference.lexemeUuid.isBlank()) {
                return "学习偏好缺少非空 lexemeUuid"
            }
            if (!seenPreferences.add(preference.lexemeUuid)) {
                return "学习偏好 lexemeUuid 重复：${preference.lexemeUuid}"
            }
            if (StudyPreference.entries.none { it.storageKey == preference.preference }) {
                return "词条 ${preference.lexemeUuid} 的学习偏好不支持：" +
                    "\"${preference.preference}\"（仅支持 " +
                    StudyPreference.entries.joinToString(" / ") { it.storageKey } + "）"
            }
            if (lexemeUuids != null && preference.lexemeUuid !in lexemeUuids) {
                return "学习偏好引用了包内不存在的词条 ${preference.lexemeUuid}"
            }
        }
        return null
    }

    private fun senseJson(sense: ExportedVocabularySense): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "partOfSpeech" to sense.partOfSpeech.asJson(),
            "meaning" to sense.meaning.asJson(),
            "ipa" to sense.ipa.asJson(),
            "reading" to sense.reading.asJson(),
        ),
    )
}
