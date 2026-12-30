package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * One entry of the `audioFiles` migration section.
 *
 * The record is deliberately **not** just a file name: [sourceLocator] keeps the
 * local locator together with its non-portability labels, so a reader cannot
 * mistake the archive for a portable library and knows relinking is required. On
 * read, the locator kind is re-derived from the value and `portable` /
 * `relinkRequired` are forced to "not portable / relink needed"; only the
 * export-time note is kept verbatim.
 * [originalFileName] is the display name the device reported and is metadata
 * only — it is never used to name the archive entry, because a document
 * provider's display name may contain path separators or `..`.
 *
 * [status] is one of [MigrationAudioExport.INCLUDED], [MISSING] or
 * [UNCOPYABLE]. Only an [INCLUDED] entry describes a file that is really in the
 * archive ([entryName], [byteSize] > 0, [sha256]); a missing or uncopyable
 * source is recorded with its [reason] so the learner sees what was left out,
 * and carries no file identity at all.
 */
data class ExportedAudioFile(
    val trackUuid: String,
    val sourceLocator: ExportedLocator,
    val sourceKind: String,
    val originalFileName: String?,
    val entryName: String?,
    val byteSize: Long,
    val sha256: String?,
    val status: String,
    val reason: String?,
)

/**
 * Pure-Kotlin codec for the `audioFiles` migration section.
 *
 * The section is a JSON **array** string with a fixed key order, exactly as
 * T16.1's Manifest contract requires, so the same library always produces the
 * same bytes and therefore the same checksum. Readers reuse [MigrationJson]'s
 * strict helpers: a missing or mistyped field is rejected by name instead of
 * silently defaulting, because a wrong audio record could make an import claim a
 * file that was never written.
 *
 * The whole section is written even when no audio is included: an empty array
 * `[]` is the truthful "metadata only" statement, and T16.1's summary count then
 * agrees with the section.
 */
object MigrationAudioExport {
    /** The audio file itself is inside the archive under [ExportedAudioFile.entryName]. */
    const val INCLUDED = "INCLUDED"

    /** The locator no longer resolves: the document was deleted or unmounted. */
    const val MISSING = "MISSING"

    /** The locator exists but could not be read (permission, provider error, empty file). */
    const val UNCOPYABLE = "UNCOPYABLE"

    /** Every archive entry lives under this directory, so no entry can pose as the manifest. */
    const val ENTRY_DIRECTORY = "audio/"

    private val STATUSES = setOf(INCLUDED, MISSING, UNCOPYABLE)

    /** The only section T16.7 owns, in canonical order. */
    fun sectionsOf(files: List<ExportedAudioFile>): LinkedHashMap<String, String> =
        linkedMapOf(MigrationSections.AUDIO_FILES to encodeAudioFiles(files))

    /**
     * Serialises the entries in a stable order, so the section text (and its
     * checksum) does not depend on the order the database happened to return.
     */
    fun encodeAudioFiles(files: List<ExportedAudioFile>): String = Json.write(
        JsonValue.Arr(
            files.sortedWith(ENTRY_ORDER).map { file ->
                JsonValue.Obj(
                    linkedMapOf(
                        "trackUuid" to JsonValue.Str(file.trackUuid),
                        "sourceKind" to JsonValue.Str(file.sourceKind),
                        "sourceLocator" to JsonValue.Obj(
                            linkedMapOf(
                                "value" to JsonValue.Str(file.sourceLocator.value),
                                "locatorKind" to JsonValue.Str(file.sourceLocator.locatorKind),
                                "portable" to JsonValue.Bool(file.sourceLocator.portable),
                                "relinkRequired" to JsonValue.Bool(
                                    file.sourceLocator.relinkRequired,
                                ),
                                "note" to JsonValue.Str(file.sourceLocator.note),
                            ),
                        ),
                        "originalFileName" to file.originalFileName.asJson(),
                        "entryName" to file.entryName.asJson(),
                        "byteSize" to JsonValue.Num(file.byteSize),
                        "sha256" to file.sha256.asJson(),
                        "status" to JsonValue.Str(file.status),
                        "reason" to file.reason.asJson(),
                    ),
                )
            },
        ),
    )

    /** Reads the section field by field; structural rules live in [rejectionReason]. */
    fun decodeAudioFiles(text: String): List<ExportedAudioFile> =
        Json.parse(text).asArray(MigrationSections.AUDIO_FILES).map { node ->
            val file = node.asObject("音频条目")
            ExportedAudioFile(
                trackUuid = file.string("trackUuid"),
                sourceKind = file.string("sourceKind"),
                sourceLocator = file.obj("sourceLocator").readLocator(),
                originalFileName = file.nullableString("originalFileName"),
                entryName = file.nullableString("entryName"),
                byteSize = file.long("byteSize"),
                sha256 = file.nullableString("sha256"),
                status = file.string("status"),
                reason = file.nullableString("reason"),
            )
        }

    /** Reads the whole component from a decoded package and refuses an inconsistent one. */
    fun decodeSection(sections: Map<String, String>): List<ExportedAudioFile> {
        val text = sections[MigrationSections.AUDIO_FILES]
            ?: throw JsonException(
                "迁移包缺少数据段 '${MigrationSections.AUDIO_FILES}'，无法确认音频是否已打包",
            )
        val files = decodeAudioFiles(text)
        rejectionReason(files)?.let { throw JsonException(it) }
        return files
    }

    /**
     * The first thing that makes [files] unusable as an audio record, or null.
     *
     * The rules exist so an entry can never lie about the archive:
     * (1) an INCLUDED entry must name a real archive entry under `audio/`, carry
     * a positive byte size and a canonical SHA-256, and must not also carry a
     * failure reason; (2) a MISSING/UNCOPYABLE entry must not claim a file at
     * all — no entry name, no digest, zero bytes — and must say why; (3) no
     * archive entry name may be duplicated inside one package, because ZIP entry
     * names are globally unique and a package whose section names one entry
     * twice could not be restored unambiguously; (4) no entry name may be
     * absolute or contain `..`, so a package cannot write outside the extraction
     * directory.
     */
    fun rejectionReason(files: List<ExportedAudioFile>): String? {
        val seenEntryNames = HashSet<String>()
        for (file in files) {
            if (file.trackUuid.isBlank()) {
                return "音频条目缺少非空 trackUuid：本地 row id 不能替代稳定身份导出"
            }
            if (file.status !in STATUSES) {
                return "音频条目 ${file.trackUuid} 的 status 必须是 " +
                    "INCLUDED / MISSING / UNCOPYABLE，收到 \"${file.status}\""
            }
            val entryName = file.entryName
            if (entryName != null) {
                if (entryName.startsWith("/") || entryName.contains("..")) {
                    return "音频条目 ${file.trackUuid} 的 entryName 不得是绝对路径或包含 \"..\"：" +
                        "$entryName"
                }
                if (!seenEntryNames.add(entryName)) {
                    return "音频条目名重复：$entryName" +
                        "（同一个压缩包内不能有两份同名音频，条目名在整个包内唯一）"
                }
            }
            val isPronunciation = file.sourceKind == MigrationPronunciationMedia.SOURCE_KIND ||
                entryName?.startsWith(MigrationPronunciationMedia.ENTRY_DIRECTORY) == true
            if (file.sourceKind == MigrationPronunciationMedia.SOURCE_KIND &&
                entryName?.startsWith(MigrationPronunciationMedia.ENTRY_DIRECTORY) != true
            ) {
                return "发音媒体条目 ${file.trackUuid} 的 entryName 必须以 " +
                    "\"${MigrationPronunciationMedia.ENTRY_DIRECTORY}\" 开头，收到 ${entryName ?: "null"}"
            }
            if (isPronunciation && file.sourceKind != MigrationPronunciationMedia.SOURCE_KIND) {
                return "发音媒体条目 ${file.trackUuid} 的 sourceKind 必须是 " +
                    "\"${MigrationPronunciationMedia.SOURCE_KIND}\""
            }
            if (isPronunciation && entryName != null) {
                val embedded = entryName
                    .removePrefix(MigrationPronunciationMedia.ENTRY_DIRECTORY)
                    .substringBefore('.')
                if (embedded != file.trackUuid) {
                    return "发音媒体条目 ${file.trackUuid} 的 entryName 与录音身份不一致：$entryName"
                }
            }
            if (file.status == INCLUDED) {
                if (entryName.isNullOrBlank() ||
                    (!entryName.startsWith(ENTRY_DIRECTORY) &&
                        !entryName.startsWith(MigrationPronunciationMedia.ENTRY_DIRECTORY))
                ) {
                    return "已打包的音频条目 ${file.trackUuid} 必须有以 " +
                        "\"$ENTRY_DIRECTORY\" 或 \"${MigrationPronunciationMedia.ENTRY_DIRECTORY}\" " +
                        "开头的 entryName，收到 ${entryName ?: "null"}"
                }
                if (file.byteSize <= 0L) {
                    return "已打包的音频条目 ${file.trackUuid} 的 byteSize 必须大于 0，" +
                        "收到 ${file.byteSize}（0 字节文件应记为 UNCOPYABLE）"
                }
                val sha256 = file.sha256
                if (sha256 == null || !MigrationChecksums.isValidHex(sha256)) {
                    return "已打包的音频条目 ${file.trackUuid} 的 sha256 必须是 64 位小写十六进制，" +
                        "收到 ${sha256 ?: "null"}"
                }
                if (file.reason != null) {
                    return "已打包的音频条目 ${file.trackUuid} 不能再带 reason（失败原因），" +
                        "收到 \"${file.reason}\""
                }
            } else {
                if (!entryName.isNullOrBlank()) {
                    return "未打包的音频条目 ${file.trackUuid}（${file.status}）不得带 entryName：" +
                        "$entryName（记录一个并不存在的文件会让导入去提取不存在的内容）"
                }
                if (file.sha256 != null) {
                    return "未打包的音频条目 ${file.trackUuid}（${file.status}）不得带 sha256：" +
                        "${file.sha256}"
                }
                if (file.byteSize != 0L) {
                    return "未打包的音频条目 ${file.trackUuid}（${file.status}）不得带文件大小：" +
                        "${file.byteSize}（应写 0）"
                }
                if (file.reason.isNullOrBlank()) {
                    return "未打包的音频条目 ${file.trackUuid}（${file.status}）必须说明原因，" +
                        "否则学习者无法知道哪种音频缺失"
                }
            }
        }
        return null
    }

    private val ENTRY_ORDER: Comparator<ExportedAudioFile> = compareBy(
        { it.trackUuid },
        { it.entryName.orEmpty() },
        { it.status },
    )

    /**
     * Reads a locator without trusting the portability labels written in the
     * document, exactly like [MigrationTrackExport] does for the track section.
     *
     * A backup can be hand-edited or produced by an older build, so a
     * `content://…` value could arrive declared `portable: true`. Believing it
     * would let a future import treat a device-bound URI as a path that survives
     * a device change. The kind is therefore recomputed from the value, a local
     * kind declared portable is a hard rejection, and every locator is handed
     * back non-portable and relink-required. The export-time `note` is free text
     * and stays verbatim.
     */
    private fun JsonValue.Obj.readLocator(): ExportedLocator {
        val value = string("value")
        val kind = MigrationTrackExport.locatorKind(value)
        if (kind in LOCAL_KINDS && bool("portable")) {
            throw JsonException(
                "音频条目的本地 locator 不得声明为可移植：kind=$kind，该值仅在此设备有效，" +
                    "迁移后必须复制音频或重新关联（relink）",
            )
        }
        return ExportedLocator(
            value = value,
            locatorKind = kind,
            portable = false,
            relinkRequired = true,
            note = string("note"),
        )
    }

    private val LOCAL_KINDS = setOf(
        MigrationTrackExport.LOCAL_CONTENT_URI_KIND,
        MigrationTrackExport.LOCAL_FILE_URI_KIND,
        MigrationTrackExport.LOCAL_PATH_KIND,
    )
}
