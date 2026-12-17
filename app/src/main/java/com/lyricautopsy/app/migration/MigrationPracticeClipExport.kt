package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * One saved practice clip in the v2 backup.
 *
 * The clip's snapshot fields (context, line key/order, selection offsets,
 * selected text, name, source, estimated flag, absolute interval and creation
 * time) are preserved verbatim. [status] is explicit: [STATUS_ATTACHED] means
 * the clip still has a live lyric line reference, identified portably by
 * [liveLineVersionUuid] plus the clip's track UUID and line key; the optional
 * live Occurrence is identified by [liveLexemeUuid] and [liveOccurrenceStart]
 * (the occurrence's own UTF-16 start, distinct from the clip selection offsets
 * [utf16Start]/[utf16End]). [STATUS_DETACHED] means both live pointers are null
 * and the saved snapshot still plays by its absolute interval; its
 * [sourceVersionUuid] may cite a version that no longer exists.
 */
data class ExportedPracticeClip(
    val externalUuid: String,
    val trackUuid: String,
    val sourceVersionUuid: String?,
    val lineKey: String,
    val lineOrder: Int,
    val contextText: String,
    val utf16Start: Int?,
    val utf16End: Int?,
    val selectedText: String?,
    val name: String,
    val source: String,
    val estimated: Boolean,
    val startMs: Long,
    val endMs: Long,
    val createdAt: Long,
    val status: String,
    val liveLineVersionUuid: String? = null,
    val liveLexemeUuid: String? = null,
    val liveOccurrenceStart: Int? = null,
)

/** The one data section Ticket 16 adds for saved practice clips. */
data class MigrationPracticeClipExportSnapshot(
    val clips: List<ExportedPracticeClip>,
)

/**
 * Pure-Kotlin codec for the `practiceClips` migration section (v2).
 *
 * Fixed key order makes the section text (and checksum) deterministic. No
 * local row id (`practice_clips.id`, `lyricLineId`, `occurrenceId`) is ever
 * written: live references are transported as stable identities and resolved
 * again on restore.
 */
object MigrationPracticeClipExport {
    const val STATUS_ATTACHED = "ATTACHED"
    const val STATUS_DETACHED = "DETACHED"
    private val STATUSES = setOf(STATUS_ATTACHED, STATUS_DETACHED)

    fun sectionsOf(
        snapshot: MigrationPracticeClipExportSnapshot,
    ): LinkedHashMap<String, String> = linkedMapOf(
        MigrationSections.PRACTICE_CLIPS to encodePracticeClips(snapshot.clips),
    )

    fun encodePracticeClips(clips: List<ExportedPracticeClip>): String = Json.write(
        JsonValue.Arr(clips.map { clip ->
            JsonValue.Obj(
                linkedMapOf(
                    "externalUuid" to JsonValue.Str(clip.externalUuid),
                    "trackUuid" to JsonValue.Str(clip.trackUuid),
                    "sourceVersionUuid" to clip.sourceVersionUuid.asJson(),
                    "lineKey" to JsonValue.Str(clip.lineKey),
                    "lineOrder" to JsonValue.Num(clip.lineOrder.toLong()),
                    "contextText" to JsonValue.Str(clip.contextText),
                    "utf16Start" to clip.utf16Start?.toLong().asJson(),
                    "utf16End" to clip.utf16End?.toLong().asJson(),
                    "selectedText" to clip.selectedText.asJson(),
                    "name" to JsonValue.Str(clip.name),
                    "source" to JsonValue.Str(clip.source),
                    "estimated" to JsonValue.Bool(clip.estimated),
                    "startMs" to JsonValue.Num(clip.startMs),
                    "endMs" to JsonValue.Num(clip.endMs),
                    "createdAt" to JsonValue.Num(clip.createdAt),
                    "status" to JsonValue.Str(clip.status),
                    "liveLineVersionUuid" to clip.liveLineVersionUuid.asJson(),
                    "liveLexemeUuid" to clip.liveLexemeUuid.asJson(),
                    "liveOccurrenceStart" to clip.liveOccurrenceStart?.toLong().asJson(),
                ),
            )
        }),
    )

    fun decodePracticeClips(text: String): List<ExportedPracticeClip> =
        Json.parse(text).asArray(MigrationSections.PRACTICE_CLIPS).map { node ->
            val clip = node.asObject("练习片段条目")
            ExportedPracticeClip(
                externalUuid = clip.string("externalUuid"),
                trackUuid = clip.string("trackUuid"),
                sourceVersionUuid = clip.nullableString("sourceVersionUuid"),
                lineKey = clip.string("lineKey"),
                lineOrder = clip.int("lineOrder"),
                contextText = clip.string("contextText"),
                utf16Start = clip.nullableInt("utf16Start"),
                utf16End = clip.nullableInt("utf16End"),
                selectedText = clip.nullableString("selectedText"),
                name = clip.string("name"),
                source = clip.string("source"),
                estimated = clip.bool("estimated"),
                startMs = clip.long("startMs"),
                endMs = clip.long("endMs"),
                createdAt = clip.long("createdAt"),
                status = clip.string("status"),
                liveLineVersionUuid = clip.nullableString("liveLineVersionUuid"),
                liveLexemeUuid = clip.nullableString("liveLexemeUuid"),
                liveOccurrenceStart = clip.nullableInt("liveOccurrenceStart"),
            )
        }

    fun decodeSnapshot(sections: Map<String, String>): MigrationPracticeClipExportSnapshot {
        val text = sections[MigrationSections.PRACTICE_CLIPS]
            ?: throw JsonException(
                "迁移包缺少数据段 '${MigrationSections.PRACTICE_CLIPS}'，无法还原练习片段",
            )
        val snapshot = MigrationPracticeClipExportSnapshot(decodePracticeClips(text))
        rejectionReason(snapshot)?.let { throw JsonException(it) }
        return snapshot
    }

    /** Structural rules shared by export, preview and restore. */
    fun rejectionReason(snapshot: MigrationPracticeClipExportSnapshot): String? {
        val seenUuids = HashSet<String>()
        for (clip in snapshot.clips) {
            if (clip.externalUuid.isBlank()) {
                return "练习片段缺少非空 externalUuid：本地 row id 不能替代稳定身份导出"
            }
            if (!seenUuids.add(clip.externalUuid)) {
                return "练习片段 externalUuid 重复：${clip.externalUuid}"
            }
            if (clip.trackUuid.isBlank()) {
                return "练习片段 ${clip.externalUuid} 缺少非空 trackUuid"
            }
            if (clip.lineKey.isBlank()) {
                return "练习片段 ${clip.externalUuid} 缺少非空 lineKey"
            }
            if (clip.lineOrder < 0) {
                return "练习片段 ${clip.externalUuid} 的 lineOrder 不能为负数，收到 ${clip.lineOrder}"
            }
            if (clip.sourceVersionUuid != null && clip.sourceVersionUuid.isBlank()) {
                return "练习片段 ${clip.externalUuid} 的 sourceVersionUuid 不能为空字符串"
            }
            if ((clip.utf16Start == null) != (clip.utf16End == null)) {
                return "练习片段 ${clip.externalUuid} 的 utf16Start 与 utf16End 必须同时存在或同时为 null"
            }
            if (clip.utf16Start != null && clip.utf16End != null &&
                (clip.utf16Start < 0 || clip.utf16End < clip.utf16Start)
            ) {
                return "练习片段 ${clip.externalUuid} 的选择偏移非法：" +
                    "utf16Start=${clip.utf16Start}，utf16End=${clip.utf16End}"
            }
            if (clip.startMs < 0L || clip.endMs < clip.startMs) {
                return "练习片段 ${clip.externalUuid} 的区间非法：" +
                    "startMs=${clip.startMs}，endMs=${clip.endMs}"
            }
            if (clip.createdAt <= 0L) {
                return "练习片段 ${clip.externalUuid} 的 createdAt 必须是正数（epoch 毫秒），" +
                    "收到 ${clip.createdAt}"
            }
            if (clip.status !in STATUSES) {
                return "练习片段 ${clip.externalUuid} 的 status 必须是 " +
                    "$STATUS_ATTACHED 或 $STATUS_DETACHED，收到 \"${clip.status}\""
            }
            val hasLiveOccurrence = clip.liveLexemeUuid != null || clip.liveOccurrenceStart != null
            if (clip.status == STATUS_ATTACHED) {
                val version = clip.liveLineVersionUuid
                if (version.isNullOrBlank()) {
                    return "已附加的练习片段 ${clip.externalUuid} 缺少非空 liveLineVersionUuid"
                }
                if ((clip.liveLexemeUuid == null) != (clip.liveOccurrenceStart == null)) {
                    return "已附加的练习片段 ${clip.externalUuid} 的 liveLexemeUuid 与 " +
                        "liveOccurrenceStart 必须同时存在或同时为 null"
                }
                if (clip.liveLexemeUuid != null && clip.liveLexemeUuid.isBlank()) {
                    return "已附加的练习片段 ${clip.externalUuid} 的 liveLexemeUuid 不能为空白"
                }
                if (hasLiveOccurrence && clip.liveOccurrenceStart!! < 0) {
                    return "已附加的练习片段 ${clip.externalUuid} 的 liveOccurrenceStart 不能为负数"
                }
            } else {
                if (clip.liveLineVersionUuid != null || hasLiveOccurrence) {
                    return "已分离的练习片段 ${clip.externalUuid} 的 live 引用必须全部为 null：" +
                        "分离快照只保留绝对区间与来源版本"
                }
            }
        }
        return null
    }
}
