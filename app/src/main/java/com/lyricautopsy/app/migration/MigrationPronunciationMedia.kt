package com.lyricautopsy.app.migration

import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.pronunciation.RoomLexemePronunciationPreferences
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * Portable v4 pronunciation media sections.
 *
 * Local integer ids (`lexemeId`, `targetId`) and private managed relative paths
 * (`personal/<uuid>.<ext>`, `packs/<language>/<generation>/<file>`) never travel
 * in a backup. Pack identity is `(language, packageId)` plus the portable
 * `packUuid`; recording identity is `recordingUuid` with `(packUuid, sourceId)`
 * for compatible pack reconciliation; owner identity is either the lexeme's
 * external UUID or `(dictionarySource, language, normalizedForm)` with
 * `dictionarySource = 'BUILTIN'` for dictionary-only targets.
 *
 * Media bytes themselves travel as verified ZIP entries declared in
 * `audioFiles` (see [MigrationPronunciationMedia.SOURCE_KIND]) and are staged
 * into private managed storage before the verified graph is applied. Omitted
 * media carries only metadata with `mediaIncluded = false`; the restore never
 * invents a playable relative path for it.
 */
object MigrationPronunciationMedia {
    const val ENTRY_DIRECTORY = "pronunciation/"
    const val SOURCE_KIND = "PRONUNCIATION_MEDIA"

    fun entryName(recordingUuid: String, extension: String): String =
        "$ENTRY_DIRECTORY$recordingUuid.$extension"
}

/** One installed pronunciation pack, without its private generation directory. */
data class ExportedPronunciationPack(
    val packUuid: String,
    val language: String,
    val packageId: String?,
    val version: String?,
    val displayName: String,
    val enabled: Boolean,
    val priority: Int,
)

/** One managed recording; [mediaIncluded] means its bytes are in the archive. */
data class ExportedPronunciationRecording(
    val recordingUuid: String,
    val packUuid: String?,
    val sourceId: String?,
    val normalizedForm: String?,
    val readingKey: String?,
    val label: String,
    val sourceOrder: Int,
    val contentSha256: String,
    val byteSize: Long,
    val durationMs: Long,
    val mediaIncluded: Boolean,
)

/** One owner-to-recording link with portable owner identity and preferences. */
data class ExportedPronunciationLink(
    val lexemeExternalUuid: String? = null,
    val dictionarySource: String? = null,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val recordingUuid: String,
    val kind: String,
    val customLabel: String? = null,
    val sortOrder: Int = 0,
    /** Strictly `1` or `null`; `0` is never valid. */
    val preferred: Int? = null,
) {
    internal fun ownerKey(): String = if (lexemeExternalUuid != null) {
        "lexeme:$lexemeExternalUuid"
    } else {
        "dict:$dictionarySource:$language:$normalizedForm"
    }

    internal fun identityKey(): String = "${ownerKey()}|$recordingUuid"
}

private val LINK_KINDS = setOf(
    RoomLexemePronunciationPreferences.KIND_PERSONAL,
    RoomLexemePronunciationPreferences.KIND_CONFIRMED,
    RoomLexemePronunciationPreferences.KIND_AUTO_STAR,
)

object MigrationPronunciationPacks {
    private const val SECTION = MigrationSections.PRONUNCIATION_PACKS

    fun encodeSection(rows: List<ExportedPronunciationPack>): String = Json.write(
        JsonValue.Arr(rows.sortedWith(compareBy({ it.language }, { it.packUuid })).map { row ->
            JsonValue.Obj(
                linkedMapOf(
                    "packUuid" to JsonValue.Str(row.packUuid),
                    "language" to JsonValue.Str(row.language),
                    "packageId" to row.packageId.asJson(),
                    "version" to row.version.asJson(),
                    "displayName" to JsonValue.Str(row.displayName),
                    "enabled" to JsonValue.Bool(row.enabled),
                    "priority" to JsonValue.Num(row.priority.toLong()),
                ),
            )
        }),
    )

    fun decodeSection(text: String): List<ExportedPronunciationPack> {
        try {
            val rows = Json.parse(text).asArray(SECTION).map { node ->
                val obj = node.asObject("$SECTION 条目")
                ExportedPronunciationPack(
                    packUuid = obj.string("packUuid"),
                    language = obj.string("language"),
                    packageId = obj.nullableString("packageId"),
                    version = obj.nullableString("version"),
                    displayName = obj.string("displayName"),
                    enabled = obj.bool("enabled"),
                    priority = obj.int("priority"),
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

    fun rejectionReason(rows: List<ExportedPronunciationPack>): String? {
        val uuids = HashSet<String>()
        val identities = HashSet<Pair<String, String>>()
        for (row in rows) {
            if (row.packUuid.isBlank()) return "数据段 '$SECTION' 包含空 packUuid"
            if (SupportedLanguage.fromTag(row.language)?.tag != row.language) {
                return "数据段 '$SECTION' 包含不支持的语言标记：${row.language}"
            }
            if (row.displayName.isBlank()) return "数据段 '$SECTION' 包含空 displayName"
            if (!uuids.add(row.packUuid)) return "数据段 '$SECTION' 包含重复 packUuid：${row.packUuid}"
            if (row.packageId != null) {
                if (row.packageId.isBlank()) return "数据段 '$SECTION' 的 packageId 不能为空白"
                if (!identities.add(row.language to row.packageId)) {
                    return "数据段 '$SECTION' 包含重复发音包身份：${row.language}|${row.packageId}"
                }
            }
        }
        return null
    }
}

object MigrationPronunciationRecordings {
    private const val SECTION = MigrationSections.PRONUNCIATION_RECORDINGS

    fun encodeSection(rows: List<ExportedPronunciationRecording>): String = Json.write(
        JsonValue.Arr(rows.sortedBy { it.recordingUuid }.map { row ->
            JsonValue.Obj(
                linkedMapOf(
                    "recordingUuid" to JsonValue.Str(row.recordingUuid),
                    "packUuid" to row.packUuid.asJson(),
                    "sourceId" to row.sourceId.asJson(),
                    "normalizedForm" to row.normalizedForm.asJson(),
                    "readingKey" to row.readingKey.asJson(),
                    "label" to JsonValue.Str(row.label),
                    "sourceOrder" to JsonValue.Num(row.sourceOrder.toLong()),
                    "contentSha256" to JsonValue.Str(row.contentSha256),
                    "byteSize" to JsonValue.Num(row.byteSize),
                    "durationMs" to JsonValue.Num(row.durationMs),
                    "mediaIncluded" to JsonValue.Bool(row.mediaIncluded),
                ),
            )
        }),
    )

    fun decodeSection(text: String): List<ExportedPronunciationRecording> {
        try {
            val rows = Json.parse(text).asArray(SECTION).map { node ->
                val obj = node.asObject("$SECTION 条目")
                ExportedPronunciationRecording(
                    recordingUuid = obj.string("recordingUuid"),
                    packUuid = obj.nullableString("packUuid"),
                    sourceId = obj.nullableString("sourceId"),
                    normalizedForm = obj.nullableString("normalizedForm"),
                    readingKey = obj.nullableString("readingKey"),
                    label = obj.string("label"),
                    sourceOrder = obj.int("sourceOrder"),
                    contentSha256 = obj.string("contentSha256"),
                    byteSize = obj.long("byteSize"),
                    durationMs = obj.long("durationMs"),
                    mediaIncluded = obj.bool("mediaIncluded"),
                )
            }
            rejectionReason(rows, allowedPackUuids = null)?.let { throw JsonException(it) }
            return rows
        } catch (exception: JsonException) {
            val message = exception.message.orEmpty()
            if (message.contains(SECTION)) throw exception
            throw JsonException("$SECTION 段无法读取：$message")
        }
    }

    /**
     * When [allowedPackUuids] is non-null every pack reference must resolve to
     * a pack in the same backup (or a compatible local pack already reconciled).
     */
    fun rejectionReason(
        rows: List<ExportedPronunciationRecording>,
        allowedPackUuids: Set<String>?,
    ): String? {
        val seen = HashSet<String>()
        val sourceIdentities = HashSet<Pair<String, String>>()
        for (row in rows) {
            if (row.recordingUuid.isBlank()) return "数据段 '$SECTION' 包含空 recordingUuid"
            if (row.label.isBlank()) return "数据段 '$SECTION' 包含空 label"
            if (!seen.add(row.recordingUuid)) {
                return "数据段 '$SECTION' 包含重复 recordingUuid：${row.recordingUuid}"
            }
            if (!MigrationChecksums.isValidHex(row.contentSha256)) {
                return "数据段 '$SECTION' 的 recordingUuid ${row.recordingUuid} " +
                    "sha256 必须是 64 位小写十六进制"
            }
            if (row.byteSize < 0L || row.durationMs < 0L) {
                return "数据段 '$SECTION' 的 recordingUuid ${row.recordingUuid} 大小或时长为负数"
            }
            if (row.packUuid != null) {
                if (row.packUuid.isBlank()) return "数据段 '$SECTION' 的 packUuid 不能为空白"
                if (allowedPackUuids != null && row.packUuid !in allowedPackUuids) {
                    return "数据段 '$SECTION' 的录音 ${row.recordingUuid} 引用了备份外的发音包 ${row.packUuid}"
                }
                if (row.sourceId != null && !sourceIdentities.add(row.packUuid to row.sourceId)) {
                    return "数据段 '$SECTION' 包含重复 (packUuid, sourceId)：${row.packUuid}|${row.sourceId}"
                }
            }
        }
        return null
    }
}

object MigrationPronunciationLinks {
    private const val SECTION = MigrationSections.PRONUNCIATION_LINKS

    fun encodeSection(rows: List<ExportedPronunciationLink>): String = Json.write(
        JsonValue.Arr(rows.sortedWith(compareBy({ it.ownerKey() }, { it.sortOrder }, { it.recordingUuid })).map { row ->
            JsonValue.Obj(
                linkedMapOf(
                    "lexemeExternalUuid" to row.lexemeExternalUuid.asJson(),
                    "dictionarySource" to row.dictionarySource.asJson(),
                    "language" to JsonValue.Str(row.language),
                    "normalizedForm" to JsonValue.Str(row.normalizedForm),
                    "displayForm" to JsonValue.Str(row.displayForm),
                    "recordingUuid" to JsonValue.Str(row.recordingUuid),
                    "kind" to JsonValue.Str(row.kind),
                    "customLabel" to row.customLabel.asJson(),
                    "sortOrder" to JsonValue.Num(row.sortOrder.toLong()),
                    "preferred" to row.preferred?.toLong().asJson(),
                ),
            )
        }),
    )

    fun decodeSection(text: String): List<ExportedPronunciationLink> {
        try {
            val rows = Json.parse(text).asArray(SECTION).map { node ->
                val obj = node.asObject("$SECTION 条目")
                ExportedPronunciationLink(
                    lexemeExternalUuid = obj.nullableString("lexemeExternalUuid"),
                    dictionarySource = obj.nullableString("dictionarySource"),
                    language = obj.string("language"),
                    normalizedForm = obj.string("normalizedForm"),
                    displayForm = obj.string("displayForm"),
                    recordingUuid = obj.string("recordingUuid"),
                    kind = obj.string("kind"),
                    customLabel = obj.nullableString("customLabel"),
                    sortOrder = obj.int("sortOrder"),
                    preferred = obj.nullableLong("preferred")?.toInt(),
                )
            }
            rejectionReason(rows, allowedRecordingUuids = null, allowedLexemeUuids = null)
                ?.let { throw JsonException(it) }
            return rows
        } catch (exception: JsonException) {
            val message = exception.message.orEmpty()
            if (message.contains(SECTION)) throw exception
            throw JsonException("$SECTION 段无法读取：$message")
        }
    }

    fun rejectionReason(
        rows: List<ExportedPronunciationLink>,
        allowedRecordingUuids: Set<String>?,
        allowedLexemeUuids: Set<String>?,
    ): String? {
        val identities = HashSet<String>()
        val preferredOwners = HashSet<String>()
        for (row in rows) {
            if (row.language.isBlank() || row.normalizedForm.isBlank() || row.displayForm.isBlank()) {
                return "数据段 '$SECTION' 包含空语言、词形或显示词形"
            }
            val lexemeUuid = row.lexemeExternalUuid
            val source = row.dictionarySource
            if (!lexemeUuid.isNullOrBlank() && !source.isNullOrBlank()) {
                return "数据段 '$SECTION' 的链接不能同时指定词条 UUID 与 dictionarySource"
            }
            if (lexemeUuid.isNullOrBlank() && source.isNullOrBlank()) {
                return "数据段 '$SECTION' 的链接缺少词条 externalUuid 或 dictionarySource"
            }
            if (lexemeUuid != null && lexemeUuid.isBlank()) {
                return "数据段 '$SECTION' 的 lexemeExternalUuid 不能为空白"
            }
            if (source != null && source.isBlank()) {
                return "数据段 '$SECTION' 的 dictionarySource 不能为空白"
            }
            if (row.recordingUuid.isBlank()) return "数据段 '$SECTION' 包含空 recordingUuid"
            if (row.kind !in LINK_KINDS) {
                return "数据段 '$SECTION' 包含不支持的链接类型：${row.kind}"
            }
            if (row.preferred != null && row.preferred != 1) {
                return "数据段 '$SECTION' 的 preferred 只能是 1 或 null，收到 ${row.preferred}"
            }
            if (!identities.add(row.identityKey())) {
                return "数据段 '$SECTION' 包含重复链接身份：${row.identityKey()}"
            }
            if (row.preferred == 1 && !preferredOwners.add(row.ownerKey())) {
                return "数据段 '$SECTION' 的目标 ${row.ownerKey()} 有多个默认发音"
            }
            if (allowedRecordingUuids != null && row.recordingUuid !in allowedRecordingUuids) {
                return "数据段 '$SECTION' 的链接引用了备份外的录音 ${row.recordingUuid}"
            }
            if (allowedLexemeUuids != null && lexemeUuid != null && lexemeUuid !in allowedLexemeUuids) {
                return "数据段 '$SECTION' 的链接引用的词条 $lexemeUuid 不在备份或本机词库中"
            }
        }
        return null
    }
}
