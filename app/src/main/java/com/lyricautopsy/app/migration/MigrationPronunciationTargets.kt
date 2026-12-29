package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * Portable v4 row for one annotated pronunciation target (flag or note).
 *
 * Owner identity is portable and exclusive:
 * - Lexeme target: [lexemeExternalUuid] is the owning lexeme's external UUID and
 *   [dictionarySource] is null. Local database ids never travel in the backup.
 * - Dictionary-only target: [lexemeExternalUuid] is null and
 *   [dictionarySource] names the reference source (`BUILTIN` for now); it
 *   resolves by `(dictionarySource, language, normalizedForm)` on restore.
 *
 * JSON `flagged` is written strictly as integer `0` or `1` (never boolean or
 * other integers); `readingNote` is string or explicit `null`.
 */
data class ExportedPronunciationTarget(
    val lexemeExternalUuid: String? = null,
    val dictionarySource: String? = null,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val flagged: Boolean,
    val readingNote: String?,
) {
    /** Key used for in-package duplicate identity checks. */
    internal fun identityKey(): String =
        if (lexemeExternalUuid != null) {
            "lexeme:$lexemeExternalUuid"
        } else {
            "dict:$dictionarySource:$language:$normalizedForm"
        }
}

object MigrationPronunciationTargets {
    fun encodeSection(rows: List<ExportedPronunciationTarget>): String = Json.write(
        JsonValue.Arr(rows.map { row ->
            JsonValue.Obj(
                linkedMapOf(
                    "lexemeExternalUuid" to row.lexemeExternalUuid.asJson(),
                    "dictionarySource" to row.dictionarySource.asJson(),
                    "language" to JsonValue.Str(row.language),
                    "normalizedForm" to JsonValue.Str(row.normalizedForm),
                    "displayForm" to JsonValue.Str(row.displayForm),
                    "flagged" to JsonValue.Num(if (row.flagged) 1L else 0L),
                    "readingNote" to row.readingNote.asJson(),
                ),
            )
        }),
    )

    fun decodeSection(text: String): List<ExportedPronunciationTarget> {
        try {
            val rows = Json.parse(text).asArray(MigrationSections.PRONUNCIATION_TARGETS).map { node ->
                val obj = node.asObject("pronunciationTargets 条目")
                val flagNode = obj.entries["flagged"] as? JsonValue.Num
                    ?: throw JsonException("字段 'flagged' 必须是整数 0 或 1")
                if (flagNode.value != 0L && flagNode.value != 1L) {
                    throw JsonException("字段 'flagged' 只能是 0 或 1，收到 ${flagNode.value}")
                }
                ExportedPronunciationTarget(
                    lexemeExternalUuid = obj.nullableString("lexemeExternalUuid"),
                    dictionarySource = obj.nullableString("dictionarySource"),
                    language = obj.string("language"),
                    normalizedForm = obj.string("normalizedForm"),
                    displayForm = obj.string("displayForm"),
                    flagged = flagNode.value == 1L,
                    readingNote = obj.nullableString("readingNote"),
                )
            }
            val structural = rejectionReason(rows, allowedLexemeUuids = null)
            if (structural != null) throw JsonException(structural)
            return rows
        } catch (exception: JsonException) {
            val message = exception.message.orEmpty()
            if (message.contains(MigrationSections.PRONUNCIATION_TARGETS)) throw exception
            throw JsonException("pronunciationTargets 段无法读取：$message")
        }
    }

    /**
     * Pre-write validation shared by preview reader and transactional apply.
     * When [allowedLexemeUuids] is non-null (package lexemes ∪ local lexemes),
     * every referenced lexeme UUID must exist in that set.
     */
    fun rejectionReason(
        rows: List<ExportedPronunciationTarget>,
        allowedLexemeUuids: Set<String>?,
    ): String? {
        val seen = HashSet<String>()
        for (row in rows) {
            if (row.language.isBlank() || row.normalizedForm.isBlank()) {
                return "数据段 'pronunciationTargets' 包含空 language 或 normalizedForm"
            }
            val lexemeUuid = row.lexemeExternalUuid
            val source = row.dictionarySource
            if (!lexemeUuid.isNullOrBlank() && !source.isNullOrBlank()) {
                return "数据段 'pronunciationTargets' 的词条目标不能同时指定 dictionarySource"
            }
            if (lexemeUuid.isNullOrBlank() && source.isNullOrBlank()) {
                return "数据段 'pronunciationTargets' 的目标缺少词条 externalUuid 或 dictionarySource"
            }
            if (lexemeUuid != null && lexemeUuid.isBlank()) {
                return "数据段 'pronunciationTargets' 的 lexemeExternalUuid 不能为空白"
            }
            if (source != null && source.isBlank()) {
                return "数据段 'pronunciationTargets' 的 dictionarySource 不能为空白"
            }
            if (!seen.add(row.identityKey())) {
                return "数据段 'pronunciationTargets' 包含重复目标身份：${row.identityKey()}"
            }
            if (allowedLexemeUuids != null && lexemeUuid != null && lexemeUuid !in allowedLexemeUuids) {
                return "数据段 'pronunciationTargets' 引用的词条 $lexemeUuid 不在备份或本机词库中，导入已取消"
            }
        }
        return null
    }
}
