package com.lyricautopsy.app.migration

import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * Portable v4 `pendingPronunciations` item.
 *
 * - [requestUuid] is the portable primary identity; two rows never share it,
 *   while two rows with identical [selectedText] and different UUIDs are legal.
 * - [selectedText] is stored verbatim (`isNotBlank()` is required, but leading/
 *   trailing whitespace and line breaks are never trimmed or rewritten).
 * - [lexemeExternalUuid] is an optional target *suggestion*. On restore it
 *   resolves to local `lexemeId` only if that lexeme exists (or was imported);
 *   otherwise it stores `NULL` and never creates a lexeme.
 * - [trackExternalUuid], [versionUuid], [lineKey], [contextText] are verbatim
 *   nullable source snapshots. A deleted source song is valid and never causes
 *   rejection or row removal.
 */
data class PortablePendingPronunciation(
    val requestUuid: String,
    val language: String,
    val selectedText: String,
    val lexemeExternalUuid: String? = null,
    val trackExternalUuid: String? = null,
    val versionUuid: String? = null,
    val lineKey: String? = null,
    val contextText: String? = null,
    val createdAt: Long,
)

object MigrationPendingPronunciations {
    private const val SECTION = MigrationSections.PENDING_PRONUNCIATIONS

    fun encodeSection(rows: List<PortablePendingPronunciation>): String = Json.write(
        JsonValue.Arr(rows.map { row ->
            JsonValue.Obj(
                linkedMapOf(
                    "requestUuid" to JsonValue.Str(row.requestUuid),
                    "language" to JsonValue.Str(row.language),
                    "selectedText" to JsonValue.Str(row.selectedText),
                    "lexemeExternalUuid" to row.lexemeExternalUuid.asJson(),
                    "trackExternalUuid" to row.trackExternalUuid.asJson(),
                    "versionUuid" to row.versionUuid.asJson(),
                    "lineKey" to row.lineKey.asJson(),
                    "contextText" to row.contextText.asJson(),
                    "createdAt" to JsonValue.Num(row.createdAt),
                ),
            )
        }),
    )

    fun decodeSection(text: String): List<PortablePendingPronunciation> {
        try {
            val rows = Json.parse(text).asArray(SECTION).map { node ->
                val obj = node.asObject("pendingPronunciations 条目")
                PortablePendingPronunciation(
                    requestUuid = obj.string("requestUuid"),
                    language = obj.string("language"),
                    selectedText = obj.string("selectedText"),
                    lexemeExternalUuid = obj.nullableString("lexemeExternalUuid"),
                    trackExternalUuid = obj.nullableString("trackExternalUuid"),
                    versionUuid = obj.nullableString("versionUuid"),
                    lineKey = obj.nullableString("lineKey"),
                    contextText = obj.nullableString("contextText"),
                    createdAt = obj.long("createdAt"),
                )
            }
            rejectionReason(rows)?.let { throw JsonException(it) }
            return rows
        } catch (exception: JsonException) {
            val message = exception.message.orEmpty()
            if (message.contains(SECTION)) throw exception
            throw JsonException("$SECTION 段无法读取：$message")
        }
    }

    /**
     * Structural validation shared by export, pre-preview reader and the
     * pre-write transaction guard. Neither source tracks nor optional target
     * suggestions are required to exist locally (or in the package).
     */
    fun rejectionReason(rows: List<PortablePendingPronunciation>): String? {
        val seen = HashSet<String>()
        for (row in rows) {
            if (row.requestUuid.isBlank()) return "数据段 '$SECTION' 包含空 requestUuid"
            if (!seen.add(row.requestUuid)) {
                return "数据段 '$SECTION' 包含重复 requestUuid：${row.requestUuid}"
            }
            if (SupportedLanguage.fromTag(row.language)?.tag != row.language) {
                return "数据段 '$SECTION' 包含不支持的语言标记：${row.language}"
            }
            if (row.selectedText.isBlank()) {
                return "数据段 '$SECTION' 的 selectedText 不能为空白"
            }
            if (row.lexemeExternalUuid != null && row.lexemeExternalUuid.isBlank()) {
                return "数据段 '$SECTION' 的 lexemeExternalUuid 不能为空白"
            }
        }
        return null
    }
}
