package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.LanguagePackInstallationState
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * One exported lexeme: the learning/review unit as it must survive a migration.
 *
 * Identity is [externalUuid] only. The local `lexemeId` is a join key inside one
 * database and would attach review history to an unrelated word after a merge,
 * so it is never written. [language] and [normalizedForm] are the *pair* that
 * identifies the head form inside a library: two languages may legitimately use
 * the same written form, and the export keeps both rows instead of merging them
 * by form.
 *
 * [ipa] belongs to English lexemes and [reading] to Japanese ones; the two are
 * never filled with each other's data and neither is derived from the language
 * during export. [meaningSource] is the provenance storage key of
 * [baseMeaning], which is the dictionary gloss of the head form and identical
 * for every occurrence.
 */
data class ExportedLexeme(
    val externalUuid: String,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val partOfSpeech: String?,
    val ipa: String?,
    val reading: String?,
    val baseMeaning: String?,
    val meaningSource: String?,
    val createdAt: Long,
    /** v4: true for entries the learner created explicitly, false for extracted rows. */
    val learnerCreated: Boolean = false,
    /** v4: optional learner-written recall cue; never derived from gloss or reading. */
    val recallCue: String? = null,
    /** v4: designated recognition default marker; 1 or null only, never 0. */
    val recognitionDefault: Int? = 1,
)

/**
 * One exported occurrence: a lexeme's hit inside one lyric line.
 *
 * The association is written as a stable reference, never as local ids:
 * [lexemeUuid] names the word and [trackUuid] + [lineKey] name the line. A line
 * key is unique only within its track, so the two halves are exported together.
 *
 * [utf16Start]/[utf16End] are UTF-16 offsets into the line's *normalized* display
 * text and are copied verbatim — recomputing them would move the highlight.
 * [contextualMeaning] is the occurrence's own best meaning with [provenance] as
 * its source key; it is kept separate from [ExportedLexeme.baseMeaning] so a
 * learned sense never overwrites the dictionary layer on a round trip.
 * [language] is the occurrence's own language, independent of the track's
 * primary language.
 */
data class ExportedOccurrence(
    val lexemeUuid: String,
    val trackUuid: String,
    val lineKey: String,
    val language: String,
    val surface: String,
    val utf16Start: Int,
    val utf16End: Int,
    val contextualMeaning: String?,
    val provenance: String?,
    val createdAt: Long,
    /** Owning lyric version; v1 fixtures default to the legacy Song-UUID scope. */
    val versionUuid: String = trackUuid,
    /** v4: true when the learner explicitly chose this occurrence's lexeme. */
    val manuallyAssigned: Boolean = false,
)

/**
 * One exported language-pack descriptor.
 *
 * A backup records which dictionary assets the library was built with: [version],
 * [sizeBytes] and [license] say what produced the meanings, and
 * [installationState] says whether the pack was actually installed (`MISSING`
 * stays visible instead of being smoothed over). No asset bytes are exported.
 * These fields are copied verbatim — a licence text is data, not a value the
 * exporter may repair.
 */
data class ExportedLanguagePack(
    val language: String,
    val version: String,
    val sizeBytes: Long,
    val license: String,
    val installationState: String,
    val updatedAt: Long,
)

/** The three data sections T16.3 fills, in canonical order. */
data class MigrationLexemeExportSnapshot(
    val lexemes: List<ExportedLexeme>,
    val occurrences: List<ExportedOccurrence>,
    val languagePacks: List<ExportedLanguagePack>,
)

/**
 * Pure-Kotlin codec for the `lexemes`, `occurrences` and `languagePacks`
 * migration sections.
 *
 * Each section is a JSON array string with a fixed key order, exactly as T16.1's
 * Manifest contract requires, so the same library always produces the same text
 * and therefore the same checksum. Readers reuse [MigrationJson]'s strict field
 * helpers: a missing or mistyped field is rejected by name instead of silently
 * defaulting to null, because a wrong value in a backup is worse than a refusal.
 */
object MigrationLexemeExport {
    /** The only three sections owned by T16.3, in canonical order. */
    fun sectionsOf(snapshot: MigrationLexemeExportSnapshot): LinkedHashMap<String, String> =
        linkedMapOf(
            MigrationSections.LEXEMES to encodeLexemes(snapshot.lexemes),
            MigrationSections.OCCURRENCES to encodeOccurrences(snapshot.occurrences),
            MigrationSections.LANGUAGE_PACKS to encodeLanguagePacks(snapshot.languagePacks),
        )

    /**
     * Both halves of the package T16.2 and T16.3 own, in [MigrationSections.ALL]
     * order. T16.2's own `sectionsOf(tracks)` is left untouched: a caller that
     * only needs tracks and lyric lines keeps exactly what it had.
     */
    fun sectionsOf(
        tracks: MigrationTrackExportSnapshot,
        lexemes: MigrationLexemeExportSnapshot,
    ): LinkedHashMap<String, String> = MigrationTrackExport.sectionsOf(tracks).apply {
        putAll(sectionsOf(lexemes))
    }

    fun encodeLexemes(lexemes: List<ExportedLexeme>): String = Json.write(
        JsonValue.Arr(lexemes.map { lexeme ->
            JsonValue.Obj(
                linkedMapOf(
                    "externalUuid" to JsonValue.Str(lexeme.externalUuid),
                    "language" to JsonValue.Str(lexeme.language),
                    "normalizedForm" to JsonValue.Str(lexeme.normalizedForm),
                    "displayForm" to JsonValue.Str(lexeme.displayForm),
                    "partOfSpeech" to lexeme.partOfSpeech.asJson(),
                    "ipa" to lexeme.ipa.asJson(),
                    "reading" to lexeme.reading.asJson(),
                    "baseMeaning" to lexeme.baseMeaning.asJson(),
                    "meaningSource" to lexeme.meaningSource.asJson(),
                    "createdAt" to JsonValue.Num(lexeme.createdAt),
                    "learnerCreated" to JsonValue.Bool(lexeme.learnerCreated),
                    "recallCue" to lexeme.recallCue.asJson(),
                    "recognitionDefault" to (
                        lexeme.recognitionDefault?.let { JsonValue.Num(it.toLong()) }
                            ?: JsonValue.Null
                        ),
                ),
            )
        }),
    )

    fun decodeLexemes(
        text: String,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): List<ExportedLexeme> = Json.parse(text).asArray("lexemes")
        .map { node ->
            val lexeme = node.asObject("lexeme")
            val v4 = schemaVersion >= MIGRATION_PACKAGE_SCHEMA_VERSION
            val externalUuid = lexeme.string("externalUuid")
            ExportedLexeme(
                externalUuid = externalUuid,
                language = lexeme.string("language"),
                normalizedForm = lexeme.string("normalizedForm"),
                displayForm = lexeme.string("displayForm"),
                partOfSpeech = lexeme.nullableString("partOfSpeech"),
                ipa = lexeme.nullableString("ipa"),
                reading = lexeme.nullableString("reading"),
                baseMeaning = lexeme.nullableString("baseMeaning"),
                meaningSource = lexeme.nullableString("meaningSource"),
                createdAt = lexeme.long("createdAt"),
                learnerCreated = if (v4) lexeme.bool("learnerCreated") else false,
                recallCue = if (v4) lexeme.nullableString("recallCue") else null,
                recognitionDefault = if (v4) {
                    lexeme.recognitionDefaultMarker(externalUuid)
                } else {
                    1
                },
            )
        }

    private fun JsonValue.Obj.recognitionDefaultMarker(uuid: String): Int? =
        when (val node = entries["recognitionDefault"]) {
            null -> throw JsonException(
                "词条 $uuid 缺少字段 'recognitionDefault'（只能为 1 或 null）",
            )
            JsonValue.Null -> null
            is JsonValue.Num -> when (node.value) {
                1L -> 1
                else -> throw JsonException(
                    "词条 $uuid 的 recognitionDefault 只能是 1 或 null，收到 ${node.value}",
                )
            }
            else -> throw JsonException(
                "词条 $uuid 的 recognitionDefault 必须是整数 1 或 null",
            )
        }

    fun encodeOccurrences(occurrences: List<ExportedOccurrence>): String = Json.write(
        JsonValue.Arr(occurrences.map { occurrence ->
            JsonValue.Obj(
                linkedMapOf(
                    "lexemeUuid" to JsonValue.Str(occurrence.lexemeUuid),
                    "trackUuid" to JsonValue.Str(occurrence.trackUuid),
                    "lineKey" to JsonValue.Str(occurrence.lineKey),
                    "language" to JsonValue.Str(occurrence.language),
                    "surface" to JsonValue.Str(occurrence.surface),
                    "utf16Start" to JsonValue.Num(occurrence.utf16Start.toLong()),
                    "utf16End" to JsonValue.Num(occurrence.utf16End.toLong()),
                    "contextualMeaning" to occurrence.contextualMeaning.asJson(),
                    "provenance" to occurrence.provenance.asJson(),
                    "createdAt" to JsonValue.Num(occurrence.createdAt),
                    "versionUuid" to JsonValue.Str(occurrence.versionUuid),
                    "manuallyAssigned" to JsonValue.Bool(occurrence.manuallyAssigned),
                ),
            )
        }),
    )

    fun decodeOccurrences(
        text: String,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): List<ExportedOccurrence> =
        Json.parse(text).asArray(MigrationSections.OCCURRENCES).map { node ->
            val occurrence = node.asObject("occurrence")
            val trackUuid = occurrence.string("trackUuid")
            val legacy = schemaVersion == MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION
            val v4 = schemaVersion >= MIGRATION_PACKAGE_SCHEMA_VERSION
            ExportedOccurrence(
                lexemeUuid = occurrence.string("lexemeUuid"),
                trackUuid = trackUuid,
                lineKey = occurrence.string("lineKey"),
                language = occurrence.string("language"),
                surface = occurrence.string("surface"),
                utf16Start = occurrence.int("utf16Start"),
                utf16End = occurrence.int("utf16End"),
                contextualMeaning = occurrence.nullableString("contextualMeaning"),
                provenance = occurrence.nullableString("provenance"),
                createdAt = occurrence.long("createdAt"),
                versionUuid = if (legacy) trackUuid else occurrence.string("versionUuid"),
                manuallyAssigned = if (v4) occurrence.bool("manuallyAssigned") else false,
            )
        }

    fun encodeLanguagePacks(packs: List<ExportedLanguagePack>): String = Json.write(
        JsonValue.Arr(packs.map { pack ->
            JsonValue.Obj(
                linkedMapOf(
                    "language" to JsonValue.Str(pack.language),
                    "version" to JsonValue.Str(pack.version),
                    "sizeBytes" to JsonValue.Num(pack.sizeBytes),
                    "license" to JsonValue.Str(pack.license),
                    "installationState" to JsonValue.Str(pack.installationState),
                    "updatedAt" to JsonValue.Num(pack.updatedAt),
                ),
            )
        }),
    )

    fun decodeLanguagePacks(text: String): List<ExportedLanguagePack> =
        Json.parse(text).asArray("languagePacks").map { node ->
            val pack = node.asObject("languagePack")
            ExportedLanguagePack(
                language = pack.string("language"),
                version = pack.string("version"),
                sizeBytes = pack.long("sizeBytes"),
                license = pack.string("license"),
                installationState = pack.string("installationState"),
                updatedAt = pack.long("updatedAt"),
            )
        }

    /**
     * Reads all three T16.3 sections out of a decoded package and refuses an
     * inconsistent one.
     *
     * A section on its own can only be read field by field, so the checks that
     * need more than one row — a duplicate stable id, an occurrence pointing at a
     * word that is not in the package, an occurrence that claims another
     * language than its lexeme — live here and are shared with the export guard
     * via [rejectionReason].
     */
    fun decodeSnapshot(
        sections: Map<String, String>,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): MigrationLexemeExportSnapshot {
        fun section(name: String): String =
            sections[name] ?: throw JsonException("迁移包缺少数据段 '$name'，无法还原词条与出现位置")
        val snapshot = MigrationLexemeExportSnapshot(
            lexemes = decodeLexemes(
                section(MigrationSections.LEXEMES),
                schemaVersion,
            ),
            occurrences = decodeOccurrences(
                section(MigrationSections.OCCURRENCES),
                schemaVersion,
            ),
            languagePacks = decodeLanguagePacks(section(MigrationSections.LANGUAGE_PACKS)),
        )
        rejectionReason(snapshot, schemaVersion)
            ?.let { throw JsonException(it) }
        return snapshot
    }

    /**
     * The first thing that makes [snapshot] unusable as an exported library, or
     * null when its rows are consistent. It takes the whole snapshot because
     * the three sections are only meaningful together — a cross-row rule cannot
     * be stated over one list alone.
     *
     * Only *identity* is checked. A licence text, a display form or a meaning is
     * data: an empty one is preserved verbatim, because the export may not
     * invent a value a reader would then trust. The three hard rules are
     * (1) an exported reference must be a stable, non-blank key, (2) no two rows
     * may claim the same identity, and (3) a row must not cross languages,
     * since that is exactly the merge AC4 forbids.
     */
    fun rejectionReason(
        snapshot: MigrationLexemeExportSnapshot,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): String? {
        val legacyUniqueHeadForm = schemaVersion < MIGRATION_PACKAGE_SCHEMA_VERSION
        val lexemeByHeadForm = LinkedHashMap<Pair<String, String>, ExportedLexeme>()
        val lexemeByUuid = LinkedHashMap<String, ExportedLexeme>()
        val seenUuids = HashSet<String>()
        val defaultCountsByGroup = LinkedHashMap<Pair<String, String>, Int>()
        val groups = LinkedHashSet<Pair<String, String>>()
        for (lexeme in snapshot.lexemes) {
            if (lexeme.externalUuid.isBlank()) {
                return "词条缺少非空 externalUuid：本地 row id 不能替代稳定身份导出"
            }
            if (!seenUuids.add(lexeme.externalUuid)) {
                return "词条 externalUuid 重复：${lexeme.externalUuid}"
            }
            if (lexeme.language.isBlank()) {
                return "词条 ${lexeme.externalUuid} 缺少非空 language，无法区分语言"
            }
            if (lexeme.normalizedForm.isBlank()) {
                return "词条 ${lexeme.externalUuid} 缺少非空 normalizedForm"
            }
            val marker = lexeme.recognitionDefault
            if (marker != null && marker != 1) {
                return "词条 ${lexeme.externalUuid} 的 recognitionDefault 只能是 1 或 null，收到 $marker"
            }
            val headForm = lexeme.language to lexeme.normalizedForm
            groups += headForm
            if (marker == 1) {
                defaultCountsByGroup[headForm] = (defaultCountsByGroup[headForm] ?: 0) + 1
            }
            if (legacyUniqueHeadForm) {
                val existing = lexemeByHeadForm.put(headForm, lexeme)
                if (existing != null) {
                    return "同一语言下的词条重复：language=${lexeme.language}，" +
                        "normalizedForm=${lexeme.normalizedForm}"
                }
            }
            lexemeByUuid[lexeme.externalUuid] = lexeme
        }
        for (group in groups) {
            val count = defaultCountsByGroup[group] ?: 0
            if (count != 1) {
                val reason = if (count == 0) {
                    "没有声明 recognitionDefault=1 的识别默认词条"
                } else {
                    "有 $count 个词条同时声明 recognitionDefault=1，只能有一个识别默认词条"
                }
                return "词条组 language=${group.first}，normalizedForm=${group.second} $reason"
            }
        }

        val seenIdentities = HashSet<List<Any>>()
        for (occurrence in snapshot.occurrences) {
            if (occurrence.lexemeUuid.isBlank()) {
                return "出现位置缺少非空 lexemeUuid：没有本地 lexemeId 可替代"
            }
            if (occurrence.trackUuid.isBlank()) {
                return "出现位置 ${occurrence.lexemeUuid} 缺少非空 trackUuid"
            }
            if (occurrence.lineKey.isBlank()) {
                return "出现位置（词条 ${occurrence.lexemeUuid}，歌曲 ${occurrence.trackUuid}）" +
                    "缺少非空 lineKey，无法指向具体歌词行"
            }
            if (occurrence.versionUuid.isBlank()) {
                return "出现位置（词条 ${occurrence.lexemeUuid}，歌曲 ${occurrence.trackUuid}）" +
                    "缺少非空 versionUuid，无法指向具体歌词版本"
            }
            if (occurrence.language.isBlank()) {
                return "出现位置（词条 ${occurrence.lexemeUuid}）缺少非空 language"
            }
            if (occurrence.utf16Start < 0 || occurrence.utf16End < occurrence.utf16Start) {
                return "出现位置（词条 ${occurrence.lexemeUuid}）的 UTF-16 偏移非法：" +
                    "utf16Start=${occurrence.utf16Start}，utf16End=${occurrence.utf16End}"
            }
            val lexeme = lexemeByUuid[occurrence.lexemeUuid]
                ?: return "出现位置引用了不存在的词条 externalUuid=${occurrence.lexemeUuid}"
            if (occurrence.language != lexeme.language) {
                return "出现位置（词条 ${occurrence.lexemeUuid}）的语言为 " +
                    "${occurrence.language}，与其词条语言 ${lexeme.language} 不一致：" +
                    "不同语言的数据不得混为一条"
            }
            // Position identity is the song, version, line key and exact UTF-16
            // range. The lexeme UUID is deliberately excluded: a legacy
            // same-range collision must be detected and reported, never
            // collapsed or exported as two rows for one position.
            val identity = listOf<Any>(
                occurrence.trackUuid,
                occurrence.versionUuid,
                occurrence.lineKey,
                occurrence.utf16Start,
                occurrence.utf16End,
            )
            if (!seenIdentities.add(identity)) {
                return "同一歌词行中的出现位置重复（同一歌曲/版本/歌词行/UTF-16 范围）：" +
                    "词条 ${occurrence.lexemeUuid}，歌曲 ${occurrence.trackUuid}，" +
                    "versionUuid=${occurrence.versionUuid}，lineKey=${occurrence.lineKey}，" +
                    "范围=${occurrence.utf16Start}–${occurrence.utf16End}"
            }
        }

        val seenPackLanguages = HashSet<String>()
        for (pack in snapshot.languagePacks) {
            if (pack.language.isBlank()) return "语言包缺少非空 language"
            if (!seenPackLanguages.add(pack.language)) {
                return "语言包 language 重复：${pack.language}"
            }
            if (LanguagePackInstallationState.fromStorageKey(pack.installationState) == null) {
                return "语言包 ${pack.language} 的 installationState 必须是 " +
                    "${LanguagePackInstallationState.INSTALLED.storageKey} 或 " +
                    "${LanguagePackInstallationState.MISSING.storageKey}，收到 " +
                    "\"${pack.installationState}\""
            }
            if (pack.sizeBytes < 0L) {
                return "语言包 ${pack.language} 的 sizeBytes 不能为负数，收到 ${pack.sizeBytes}"
            }
        }
        return null
    }
}
