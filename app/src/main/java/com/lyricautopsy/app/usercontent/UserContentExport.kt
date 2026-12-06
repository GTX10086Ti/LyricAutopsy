package com.lyricautopsy.app.usercontent

import com.lyricautopsy.app.data.Familiarity

/** MIME type the SAF pickers use for the plaintext JSON export. */
const val USER_CONTENT_EXPORT_MIME_TYPE = "application/json"

/** Stable `format` marker written into every export file. */
const val USER_CONTENT_EXPORT_FORMAT = "lyricautopsy-user-content"

/** Bumped only when the on-disk shape changes incompatibly. */
const val USER_CONTENT_EXPORT_VERSION = 1

/**
 * One lexeme's user content in an export file.
 *
 * The lexeme is addressed by **[externalUuid]**, never by a local row id: the ids
 * of one installation mean nothing in another, while the UUID survives moving
 * the file and merging it back.
 */
data class ExportedLexemeContent(
    val externalUuid: String,
    val note: String? = null,
    /** [Familiarity] storage key. */
    val familiarity: String = Familiarity.UNKNOWN.storageKey,
    val hidden: Boolean = false,
    val tags: List<String> = emptyList(),
    /**
     * The learner's meaning correction, or null. Exported as `meaningOverride`
     * so it is never confused with the dictionary's own `baseMeaning`, which is
     * not part of a user-content file at all.
     */
    val meaningOverride: String? = null,
)

/** A hidden grammar point, identified by the pack's stable keys (no local ids). */
data class ExportedHiddenGrammarPoint(
    val trackExternalUuid: String,
    val lineKey: String,
    val pointKey: String,
)

/**
 * The versioned user-content document. It contains **only** user content: no
 * lyrics, lexemes, dictionary data, language-pack rows or review state, so
 * restoring a file can never overwrite generated or imported data.
 */
data class UserContentExportDocument(
    val exportedAt: Long,
    val lexemes: List<ExportedLexemeContent> = emptyList(),
    val hiddenGrammarPoints: List<ExportedHiddenGrammarPoint> = emptyList(),
    val format: String = USER_CONTENT_EXPORT_FORMAT,
    val version: Int = USER_CONTENT_EXPORT_VERSION,
)

/** Result of reading an export file. [Rejected] carries a learner-facing reason. */
sealed interface UserContentDecode {
    data class Valid(val document: UserContentExportDocument) : UserContentDecode
    data class Rejected(val reason: String) : UserContentDecode
}

/** Serializes [document] as pretty-enough, stable JSON (key order is fixed). */
fun encodeUserContent(document: UserContentExportDocument): String = Json.write(
    JsonValue.Obj(
        linkedMapOf(
            "format" to JsonValue.Str(document.format),
            "version" to JsonValue.Num(document.version.toLong()),
            "exportedAt" to JsonValue.Num(document.exportedAt),
            "lexemes" to JsonValue.Arr(
                document.lexemes.map { lexeme ->
                    JsonValue.Obj(
                        linkedMapOf(
                            "externalUuid" to JsonValue.Str(lexeme.externalUuid),
                            "note" to (lexeme.note?.let(JsonValue::Str) ?: JsonValue.Null),
                            "familiarity" to JsonValue.Str(lexeme.familiarity),
                            "hidden" to JsonValue.Bool(lexeme.hidden),
                            "tags" to JsonValue.Arr(lexeme.tags.map(JsonValue::Str)),
                            "meaningOverride" to (
                                lexeme.meaningOverride?.let(JsonValue::Str) ?: JsonValue.Null
                                ),
                        ),
                    )
                },
            ),
            "hiddenGrammarPoints" to JsonValue.Arr(
                document.hiddenGrammarPoints.map { point ->
                    JsonValue.Obj(
                        linkedMapOf(
                            "trackExternalUuid" to JsonValue.Str(point.trackExternalUuid),
                            "lineKey" to JsonValue.Str(point.lineKey),
                            "pointKey" to JsonValue.Str(point.pointKey),
                        ),
                    )
                },
            ),
        ),
    ),
)

/**
 * Parses and validates an export file.
 *
 * A malformed file, an unknown `format` or an unsupported `version` is
 * [UserContentDecode.Rejected] and the caller writes **nothing**: a partially
 * understood file must not touch the local user layer.
 */
fun decodeUserContent(text: String): UserContentDecode {
    val root = try {
        Json.parse(text)
    } catch (exception: JsonException) {
        return UserContentDecode.Rejected("无法解析用户内容文件：${exception.message}")
    }
    val obj = root as? JsonValue.Obj
        ?: return UserContentDecode.Rejected("用户内容文件必须是 JSON 对象")
    val format = obj.stringOrNull("format")
        ?: return UserContentDecode.Rejected("用户内容文件缺少 format 字段")
    if (format != USER_CONTENT_EXPORT_FORMAT) {
        return UserContentDecode.Rejected("不是 LyricAutopsy 用户内容文件（format=$format）")
    }
    val version = obj.longOrNull("version")
        ?: return UserContentDecode.Rejected("用户内容文件缺少 version 字段")
    if (version != USER_CONTENT_EXPORT_VERSION.toLong()) {
        return UserContentDecode.Rejected(
            "不支持的用户内容版本 $version（当前仅支持 $USER_CONTENT_EXPORT_VERSION）",
        )
    }
    val exportedAt = obj.longOrNull("exportedAt") ?: 0L

    val lexemes = mutableListOf<ExportedLexemeContent>()
    for (item in obj.arrayOrNull("lexemes").orEmpty()) {
        val entry = item as? JsonValue.Obj
            ?: return UserContentDecode.Rejected("lexemes 数组元素必须是对象")
        val externalUuid = entry.stringOrNull("externalUuid")?.takeIf { it.isNotBlank() }
            ?: return UserContentDecode.Rejected("lexemes 条目缺少 externalUuid")
        val tags = entry.arrayOrNull("tags").orEmpty().mapNotNull { tag ->
            (tag as? JsonValue.Str)?.value?.takeIf { it.isNotBlank() }
        }
        lexemes += ExportedLexemeContent(
            externalUuid = externalUuid,
            note = entry.stringOrNull("note"),
            familiarity = entry.stringOrNull("familiarity")
                ?.let { Familiarity.fromStorageKey(it).storageKey }
                ?: Familiarity.UNKNOWN.storageKey,
            hidden = entry.boolOrNull("hidden") ?: false,
            tags = tags,
            meaningOverride = entry.stringOrNull("meaningOverride"),
        )
    }

    val hiddenPoints = mutableListOf<ExportedHiddenGrammarPoint>()
    for (item in obj.arrayOrNull("hiddenGrammarPoints").orEmpty()) {
        val entry = item as? JsonValue.Obj
            ?: return UserContentDecode.Rejected("hiddenGrammarPoints 数组元素必须是对象")
        val trackExternalUuid = entry.stringOrNull("trackExternalUuid")
        val lineKey = entry.stringOrNull("lineKey")
        val pointKey = entry.stringOrNull("pointKey")
        if (trackExternalUuid.isNullOrBlank() || lineKey.isNullOrBlank() ||
            pointKey.isNullOrBlank()
        ) {
            return UserContentDecode.Rejected("hiddenGrammarPoints 条目缺少必要的键")
        }
        hiddenPoints += ExportedHiddenGrammarPoint(trackExternalUuid, lineKey, pointKey)
    }

    return UserContentDecode.Valid(
        UserContentExportDocument(
            exportedAt = exportedAt,
            lexemes = lexemes,
            hiddenGrammarPoints = hiddenPoints,
        ),
    )
}
