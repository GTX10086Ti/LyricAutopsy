package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * One exported override: which source field the learner corrected, and the value
 * shown *instead of* it.
 *
 * [field] is a [UserOverrideField] storage key (today only `MEANING`). It is
 * written next to [value] because an override is meaningless without its target:
 * a reader that saw only the text could not tell whether the learner corrected
 * the meaning, the reading or a timing field. The override never replaces the
 * source column — `lexemes.baseMeaning` stays what the dictionary pack produced —
 * so the pair (lexeme UUID, field) is what a restore re-attaches.
 *
 * [updatedAt] is copied verbatim from `user_overrides.updatedAt`; it is the
 * learner's own edit time, not a time the export invents.
 */
data class ExportedUserOverride(
    val field: String,
    val value: String,
    val updatedAt: Long,
)

/**
 * The whole user layer of one lexeme, aggregated under its stable [externalUuid].
 *
 * Everything here is the learner's own data — note, familiarity, hidden flag,
 * tags and overrides — and nothing here is generated or imported. The source
 * fields (`baseMeaning`, `partOfSpeech`, contextual meanings, lyric text) are
 * *not* repeated: an override is written with its [ExportedUserOverride.field]
 * so a restore can put it back on the right column of the right lexeme instead
 * of overwriting the dictionary layer.
 *
 * [updatedAt] is the `user_lexeme_content` row's timestamp, or `null` when the
 * lexeme has no content row at all (a tags-only or override-only lexeme). `null`
 * says "this row does not exist", which is *not* the same as a row holding
 * `note = null, familiarity = UNKNOWN, hidden = false`; preserving that
 * distinction is why the field is nullable instead of defaulted. `note = null`
 * and `note = ""` are likewise two different learner decisions and stay distinct.
 *
 * [tags] are names only (the shared `tags` row's `createdAt` belongs to the tag,
 * not to this lexeme) and are written de-duplicated in ascending order so the
 * same library always produces the same bytes and therefore the same checksum.
 */
data class ExportedUserContent(
    val externalUuid: String,
    val note: String?,
    val familiarity: String,
    val hidden: Boolean,
    val tags: List<String>,
    val overrides: List<ExportedUserOverride>,
    val updatedAt: Long?,
)

/** The one data section T16.4 fills: one aggregated row per touched lexeme. */
data class MigrationUserContentExportSnapshot(
    val entries: List<ExportedUserContent>,
)

/**
 * Pure-Kotlin codec for the `userContent` migration section.
 *
 * ## Relationship to the T09 user-content format
 *
 * T09's standalone file (`lyricautopsy-user-content` v1 in
 * `com.lyricautopsy.app.usercontent.UserContentExport`) is **absorbed** here,
 * not replaced: this section reuses its data shape (per-lexeme note /
 * familiarity / hidden / tags / meaning override) and widens it with the field
 * and `updatedAt` values the migration contract needs. T09's own export and
 * restore path stays as it was for legacy files, and **no third format is
 * introduced**: the migration package is the one *complete* backup format,
 * while a v1 user-content file remains a user-content-only subset of it.
 *
 * T09's `hiddenGrammarPoints` half is deliberately **not** absorbed: hidden
 * grammar points are a Grammar Pack override and belong to T16.6's section, so
 * exporting them here would duplicate them in two sections.
 *
 * ## Shape
 *
 * The section is a JSON **array** string with a fixed key order, exactly as
 * T16.1's Manifest contract requires. Readers reuse [MigrationJson]'s strict
 * field helpers, so a missing or mistyped field is rejected by name instead of
 * silently defaulting — a wrong value in a backup is worse than a refusal.
 * Local row ids (`lexemeId`, `tagId`, `overrideId`) are never written: they mean
 * nothing in another installation.
 */
object MigrationUserContentExport {
    /** The only section T16.4 owns; other tickets merge it with their own. */
    fun sectionsOf(
        snapshot: MigrationUserContentExportSnapshot,
    ): LinkedHashMap<String, String> = linkedMapOf(
        MigrationSections.USER_CONTENT to encodeUserContent(snapshot.entries),
    )

    fun encodeUserContent(entries: List<ExportedUserContent>): String = Json.write(
        JsonValue.Arr(
            entries.map { entry ->
                JsonValue.Obj(
                    linkedMapOf(
                        "externalUuid" to JsonValue.Str(entry.externalUuid),
                        "note" to entry.note.asJson(),
                        "familiarity" to JsonValue.Str(entry.familiarity),
                        "hidden" to JsonValue.Bool(entry.hidden),
                        "tags" to JsonValue.Arr(entry.tags.map(JsonValue::Str)),
                        "overrides" to JsonValue.Arr(entry.overrides.map(::overrideJson)),
                        "updatedAt" to entry.updatedAt.asJson(),
                    ),
                )
            },
        ),
    )

    fun decodeUserContent(text: String): List<ExportedUserContent> =
        Json.parse(text).asArray(MigrationSections.USER_CONTENT).map { node ->
            val entry = node.asObject("userContent 条目")
            ExportedUserContent(
                externalUuid = entry.string("externalUuid"),
                note = entry.nullableString("note"),
                familiarity = entry.string("familiarity"),
                hidden = entry.bool("hidden"),
                tags = entry.array("tags").map { tag ->
                    (tag as? JsonValue.Str)?.value
                        ?: throw JsonException("字段 'tags' 的条目必须是字符串")
                },
                overrides = entry.array("overrides").map { overrideNode ->
                    val override = overrideNode.asObject("覆盖层条目")
                    ExportedUserOverride(
                        field = override.string("field"),
                        value = override.string("value"),
                        updatedAt = override.long("updatedAt"),
                    )
                },
                updatedAt = entry.nullableLong("updatedAt"),
            )
        }

    /**
     * Reads the section out of a decoded package and refuses an inconsistent one.
     *
     * Field-level mistakes surface from [decodeUserContent]; the rules that need
     * whole rows (a duplicated lexeme, a duplicated field within a row, a
     * familiarity key the app does not know) live in [rejectionReason].
     */
    fun decodeSnapshot(sections: Map<String, String>): MigrationUserContentExportSnapshot {
        val text = sections[MigrationSections.USER_CONTENT]
            ?: throw JsonException(
                "迁移包缺少数据段 '${MigrationSections.USER_CONTENT}'，无法还原用户笔记与覆盖层",
            )
        val snapshot = MigrationUserContentExportSnapshot(decodeUserContent(text))
        rejectionReason(snapshot)?.let { throw JsonException(it) }
        return snapshot
    }

    /**
     * The first thing that makes [snapshot] unusable as an exported user layer,
     * or null when its rows are consistent.
     *
     * Only *structure* is checked, never the learner's words: a note of `""` and
     * an override value of `""` are the learner's decisions and are preserved
     * verbatim. The hard rules are (1) identity must be a stable, non-blank key
     * and appear once, (2) every familiarity and override field must be a key
     * this app can resolve — an unknown key would silently become `UNKNOWN` on
     * restore and lose the learner's label, (3) a row must not repeat a tag or a
     * field, and (4) a row that has no note, no tag, no override *and* no
     * `updatedAt` is a fabricated empty row and is rejected instead of restoring
     * invented content. A row with only `updatedAt` (a lexeme the learner edited
     * and then cleared back to the defaults) is a legitimate "was edited" state
     * and is kept. A timestamp must also be a positive epoch-millisecond value:
     * a zero or negative one cannot be a real edit time, mirroring T16.3's range
     * checks on occurrence offsets and byte sizes.
     */
    fun rejectionReason(snapshot: MigrationUserContentExportSnapshot): String? {
        val seenUuids = HashSet<String>()
        for (entry in snapshot.entries) {
            if (entry.externalUuid.isBlank()) {
                return "用户内容缺少非空 externalUuid：本地 row id 不能替代稳定身份导出"
            }
            if (!seenUuids.add(entry.externalUuid)) {
                return "用户内容 externalUuid 重复：${entry.externalUuid}"
            }
            if (Familiarity.entries.none { it.storageKey == entry.familiarity }) {
                return "用户内容 ${entry.externalUuid} 的 familiarity 必须是 " +
                    "${Familiarity.UNKNOWN.storageKey} / ${Familiarity.LEARNING.storageKey} / " +
                    "${Familiarity.KNOWN.storageKey}，收到 \"${entry.familiarity}\""
            }

            val hasContentFields = entry.note != null || entry.hidden ||
                entry.familiarity != Familiarity.UNKNOWN.storageKey
            if (hasContentFields && entry.updatedAt == null) {
                return "用户内容 ${entry.externalUuid} 有 note / familiarity / hidden，但缺少 " +
                    "updatedAt：内容行时间戳不能凭空生成"
            }
            if (entry.updatedAt != null && entry.updatedAt <= 0L) {
                return "用户内容 ${entry.externalUuid} 的 updatedAt 必须是正数（epoch 毫秒），" +
                    "收到 ${entry.updatedAt}"
            }
            if (!hasContentFields && entry.updatedAt == null &&
                entry.tags.isEmpty() && entry.overrides.isEmpty()
            ) {
                return "用户内容 ${entry.externalUuid} 没有任何内容：不得为无用户内容的词条伪造空行"
            }

            val seenTags = HashSet<String>()
            for (tag in entry.tags) {
                if (tag.isBlank()) {
                    return "用户内容 ${entry.externalUuid} 含空白标签"
                }
                if (!seenTags.add(tag)) {
                    return "用户内容 ${entry.externalUuid} 的标签重复：$tag"
                }
            }

            val seenFields = HashSet<String>()
            for (override in entry.overrides) {
                if (UserOverrideField.fromStorageKey(override.field) == null) {
                    return "用户内容 ${entry.externalUuid} 的覆盖层字段 " +
                        "\"${override.field}\" 不是已知的 " +
                        UserOverrideField.entries.joinToString(" / ") { it.storageKey } +
                        "，无法还原到具体字段"
                }
                if (!seenFields.add(override.field)) {
                    return "用户内容 ${entry.externalUuid} 的覆盖层字段重复：" +
                        "${override.field}（一个字段最多一条覆盖）"
                }
                if (override.updatedAt <= 0L) {
                    return "用户内容 ${entry.externalUuid} 的覆盖层字段 ${override.field} 的 " +
                        "updatedAt 必须是正数（epoch 毫秒），收到 ${override.updatedAt}"
                }
            }
        }
        return null
    }

    /**
     * The override layer a restore rebuilds: `externalUuid -> (field -> value)`.
     *
     * This is the AC4 shape on purpose — an override is re-attached by the
     * lexeme's stable UUID *and* the field it corrects, so putting it back can
     * never touch the dictionary's own meaning.
     */
    fun overridesByLexeme(
        entries: List<ExportedUserContent>,
    ): Map<String, Map<String, String>> = entries
        .filter { it.overrides.isNotEmpty() }
        .associate { entry ->
            entry.externalUuid to entry.overrides.associate { it.field to it.value }
        }

    private fun overrideJson(override: ExportedUserOverride): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "field" to JsonValue.Str(override.field),
            "value" to JsonValue.Str(override.value),
            "updatedAt" to JsonValue.Num(override.updatedAt),
        ),
    )
}
