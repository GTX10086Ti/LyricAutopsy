package com.lyricautopsy.app.migration

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * A local media locator exported as a **labelled value**, never as a bare path.
 *
 * The database stores an Android `content://` URI that is only meaningful on the
 * device that produced it. Keeping its text is useful for relinking on that same
 * device, but writing it as a plain "locator" would invite a future importer (or
 * a human reading the backup) to treat it as a path that survives a device
 * change. The three extra fields make the non-portability explicit in the data
 * itself.
 */
data class ExportedLocator(
    val value: String,
    val locatorKind: String,
    val portable: Boolean,
    val relinkRequired: Boolean,
    val note: String,
)

/** Media source of an exported track. No local `mediaSourceId` is ever written. */
data class ExportedMediaSource(
    val sourceKind: String,
    val locator: ExportedLocator,
    val healthState: String,
    val permissionState: String,
    val permissionDetail: String?,
    val createdAt: Long,
)

/**
 * One exported song. Identity is [externalUuid] only: local row ids are join
 * keys inside the app and must not leak into a portable backup.
 *
 * v2 also carries the Song's active version choice and translation visibility
 * preference ([activeVersionUuid], [showTranslations]) from its single
 * `track_lyric_state` row. Defaults mirror the deterministic legacy scope so a
 * v1 fixture normalized into this shape behaves like an upgraded Song.
 */
data class ExportedTrack(
    val externalUuid: String,
    val title: String?,
    val artist: String?,
    val durationMs: Long?,
    val primaryLanguage: String?,
    val isMixedLanguage: Boolean,
    val sourceFingerprint: String,
    val createdAt: Long,
    val mediaSources: List<ExportedMediaSource>,
    val activeVersionUuid: String = externalUuid,
    val showTranslations: Boolean = true,
)

/**
 * One lyric version of a Song (v2). [sourceText] is the exact decoded LRC text
 * from `lyric_version_sources`, or `null` when that row does not exist. It is
 * copied verbatim — never trimmed, normalized or reconstructed from lines.
 */
data class ExportedLyricVersion(
    val trackUuid: String,
    val versionUuid: String,
    val displayName: String,
    val fileName: String?,
    val primaryLanguage: String?,
    val isMixedLanguage: Boolean,
    val splitRule: String,
    val separator: String?,
    val contentFingerprint: String?,
    val createdAt: Long,
    val sourceText: String?,
)

/**
 * One exported lyric line. The `raw*` fields and the normalized fields are
 * independent layers: neither is derived from the other during export, and
 * neither may overwrite the other on a round trip.
 *
 * v2 binds each line to its owning [versionUuid] and adds the secondary
 * translation, its one-based source row and the reliable inline word-timing
 * ranges. Defaults keep v1-shaped fixtures on the deterministic legacy scope.
 */
data class ExportedLyricLine(
    /** Stable track identity; the local `trackId` is deliberately absent. */
    val trackUuid: String,
    val lineKey: String,
    val language: String?,
    val lineOrder: Int,
    val rawText: String,
    val rawStartTimeMs: Long,
    val rawEndTimeMs: Long?,
    val rawLineNumber: Int,
    val normalizedText: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val timingSource: String,
    val validityState: String,
    val inlineTimingMs: String?,
    val versionUuid: String = trackUuid,
    val translationText: String? = null,
    val translationRow: Int? = null,
    val inlineRangesJson: String? = null,
)

/** The three track-owned data sections (v2) filled by this codec. */
data class MigrationTrackExportSnapshot(
    val tracks: List<ExportedTrack>,
    val lyricLines: List<ExportedLyricLine>,
    val lyricVersions: List<ExportedLyricVersion> = emptyList(),
)

/**
 * Pure-Kotlin codec for the `tracks`, `lyricVersions` and `lyricLines` migration
 * sections.
 *
 * Each section is a JSON array string, exactly as T16.1's Manifest contract
 * requires. Key order is fixed so section text (and therefore its checksum) is
 * deterministic for the same input.
 */
object MigrationTrackExport {
    const val LOCAL_CONTENT_URI_KIND = "LOCAL_CONTENT_URI"
    const val LOCAL_FILE_URI_KIND = "LOCAL_FILE_URI"
    const val LOCAL_PATH_KIND = "LOCAL_PATH"

    /**
     * A remote resource (`https://…`, `ftp://…`, …). Recorded truthfully so a
     * reader is not told that the Web is a path on this device. Being remote
     * does **not** make it portable: no download happened, so it still needs a
     * relink just like a local locator.
     */
    const val REMOTE_URI_KIND = "REMOTE_URI"

    /** Written verbatim into every locator so a reader sees the relink duty. */
    const val RELOCATE_NOTE =
        "本地 locator 仅在当前设备有效；迁移后需复制音频或重新关联（relink），不能当作可移植路径使用"

    /**
     * Classifies a stored locator without inventing a portable path. Anything
     * that is not an explicitly portable scheme stays non-portable.
     *
     * A remote scheme is recognised as such instead of being folded into
     * `LOCAL_PATH`: calling `https://…` a local path would mislead both a
     * reader and any future import logic that branches on the kind.
     */
    fun locatorKind(locator: String): String = when {
        locator.startsWith("content://", ignoreCase = true) -> LOCAL_CONTENT_URI_KIND
        locator.startsWith("file://", ignoreCase = true) -> LOCAL_FILE_URI_KIND
        locator.contains("://") -> REMOTE_URI_KIND
        else -> LOCAL_PATH_KIND
    }

    /** Wraps a database locator with its portability metadata. */
    fun exportedLocator(value: String): ExportedLocator = ExportedLocator(
        value = value,
        locatorKind = locatorKind(value),
        portable = false,
        relinkRequired = true,
        note = RELOCATE_NOTE,
    )

    /** The three sections owned by T16.2/Ticket 16, in canonical order. */
    fun sectionsOf(snapshot: MigrationTrackExportSnapshot): LinkedHashMap<String, String> =
        linkedMapOf(
            MigrationSections.TRACKS to encodeTracks(snapshot.tracks),
            MigrationSections.LYRIC_VERSIONS to encodeLyricVersions(snapshot.lyricVersions),
            MigrationSections.LYRIC_LINES to encodeLyricLines(snapshot.lyricLines),
        )

    /**
     * Whole-section consistency rules shared by export, preview and restore.
     * Only identity, ownership and active-choice references are checked; text
     * and fingerprints are data and are preserved verbatim.
     */
    fun rejectionReason(snapshot: MigrationTrackExportSnapshot): String? {
        val tracksByUuid = LinkedHashMap<String, ExportedTrack>()
        val fingerprints = HashSet<String>()
        for (track in snapshot.tracks) {
            if (track.externalUuid.isBlank()) {
                return "歌曲缺少非空 externalUuid：本地 row id 不能替代稳定身份导出"
            }
            if (track.sourceFingerprint.isBlank()) {
                return "歌曲 ${track.externalUuid} 缺少非空 sourceFingerprint，无法保持内容指纹"
            }
            if (tracksByUuid.put(track.externalUuid, track) != null) {
                return "迁移包内歌曲 externalUuid 重复：${track.externalUuid}"
            }
            if (!fingerprints.add(track.sourceFingerprint)) {
                return "迁移包内歌曲 sourceFingerprint 重复：${track.externalUuid}"
            }
        }

        val versionsByUuid = LinkedHashMap<String, ExportedLyricVersion>()
        for (version in snapshot.lyricVersions) {
            if (version.trackUuid.isBlank()) {
                return "歌词版本 ${version.versionUuid} 缺少非空 trackUuid"
            }
            if (version.versionUuid.isBlank()) {
                return "歌词版本缺少非空 versionUuid"
            }
            if (version.displayName.isBlank()) {
                return "歌词版本 ${version.versionUuid} 缺少非空 displayName"
            }
            if (version.splitRule.isBlank()) {
                return "歌词版本 ${version.versionUuid} 缺少非空 splitRule"
            }
            if (version.trackUuid !in tracksByUuid) {
                return "歌词版本 ${version.versionUuid} 引用了包内不存在的歌曲 ${version.trackUuid}"
            }
            if (versionsByUuid.put(version.versionUuid, version) != null) {
                return "歌词版本 versionUuid 重复：${version.versionUuid}"
            }
        }

        for (track in snapshot.tracks) {
            val active = track.activeVersionUuid
            if (active.isBlank()) {
                return "歌曲 ${track.externalUuid} 缺少非空 activeVersionUuid（当前歌词选择）"
            }
            val version = versionsByUuid[active]
                ?: return "歌曲 ${track.externalUuid} 的 activeVersionUuid $active 不存在于歌词版本中"
            if (version.trackUuid != track.externalUuid) {
                return "歌曲 ${track.externalUuid} 的 activeVersionUuid $active 不属于该歌曲"
            }
        }

        val seenVersionLineKeys = HashSet<Pair<String, String>>()
        for (line in snapshot.lyricLines) {
            if (line.trackUuid.isBlank()) {
                return "歌词行 ${line.lineKey} 缺少非空 trackUuid"
            }
            if (line.versionUuid.isBlank()) {
                return "歌词行 ${line.lineKey} 缺少非空 versionUuid"
            }
            if (line.lineKey.isBlank()) {
                return "歌词版本 ${line.versionUuid} 含空白 lineKey 的歌词行"
            }
            if (line.lineOrder < 0) {
                return "歌词行 ${line.lineKey} 的 lineOrder 不能为负数，收到 ${line.lineOrder}"
            }
            val version = versionsByUuid[line.versionUuid]
                ?: return "歌词行 ${line.lineKey} 引用了包内不存在的歌词版本 ${line.versionUuid}"
            if (version.trackUuid != line.trackUuid) {
                return "歌词行 ${line.lineKey} 的歌曲 ${line.trackUuid} " +
                    "与歌词版本 ${line.versionUuid} 的归属歌曲 ${version.trackUuid} 不一致"
            }
            if (!seenVersionLineKeys.add(line.versionUuid to line.lineKey)) {
                return "歌词版本 ${line.versionUuid} 内 lineKey 重复：${line.lineKey}"
            }
        }
        return null
    }

    fun encodeTracks(tracks: List<ExportedTrack>): String = Json.write(
        JsonValue.Arr(tracks.map { track ->
            JsonValue.Obj(
                linkedMapOf(
                    "externalUuid" to JsonValue.Str(track.externalUuid),
                    "title" to track.title.asJson(),
                    "artist" to track.artist.asJson(),
                    "durationMs" to track.durationMs.asJson(),
                    "primaryLanguage" to track.primaryLanguage.asJson(),
                    "isMixedLanguage" to JsonValue.Bool(track.isMixedLanguage),
                    "sourceFingerprint" to JsonValue.Str(track.sourceFingerprint),
                    "createdAt" to JsonValue.Num(track.createdAt),
                    "activeVersionUuid" to JsonValue.Str(track.activeVersionUuid),
                    "showTranslations" to JsonValue.Bool(track.showTranslations),
                    "mediaSources" to JsonValue.Arr(track.mediaSources.map { source ->
                        JsonValue.Obj(
                            linkedMapOf(
                                "sourceKind" to JsonValue.Str(source.sourceKind),
                                "locator" to JsonValue.Obj(
                                    linkedMapOf(
                                        "value" to JsonValue.Str(source.locator.value),
                                        "locatorKind" to JsonValue.Str(source.locator.locatorKind),
                                        "portable" to JsonValue.Bool(source.locator.portable),
                                        "relinkRequired" to JsonValue.Bool(source.locator.relinkRequired),
                                        "note" to JsonValue.Str(source.locator.note),
                                    ),
                                ),
                                "healthState" to JsonValue.Str(source.healthState),
                                "permissionState" to JsonValue.Str(source.permissionState),
                                "permissionDetail" to source.permissionDetail.asJson(),
                                "createdAt" to JsonValue.Num(source.createdAt),
                            ),
                        )
                    }),
                ),
            )
        }),
    )

    /**
     * Reads tracks. A v1 document has no active-choice fields, so it is mapped
     * to the deterministic legacy state (the Song UUID names the one version,
     * translations visible). A v2 document must carry both fields.
     */
    fun decodeTracks(
        text: String,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): List<ExportedTrack> = Json.parse(text).asArray(MigrationSections.TRACKS).map { node ->
        val track = node.asObject("track")
        val externalUuid = track.string("externalUuid")
        val legacy = schemaVersion == MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION
        val mediaSources = track.array("mediaSources").map { sourceNode ->
            val source = sourceNode.asObject("mediaSource")
            val locator = source.obj("locator").readLocator()
            ExportedMediaSource(
                sourceKind = source.string("sourceKind"),
                locator = locator,
                healthState = source.string("healthState"),
                permissionState = source.string("permissionState"),
                permissionDetail = source.nullableString("permissionDetail"),
                createdAt = source.long("createdAt"),
            )
        }
        ExportedTrack(
            externalUuid = externalUuid,
            title = track.nullableString("title"),
            artist = track.nullableString("artist"),
            durationMs = track.nullableLong("durationMs"),
            primaryLanguage = track.nullableString("primaryLanguage"),
            isMixedLanguage = track.bool("isMixedLanguage"),
            sourceFingerprint = track.string("sourceFingerprint"),
            createdAt = track.long("createdAt"),
            mediaSources = mediaSources,
            activeVersionUuid = if (legacy) {
                externalUuid
            } else {
                track.string("activeVersionUuid")
            },
            showTranslations = if (legacy) true else track.bool("showTranslations"),
        )
    }

    /**
     * Kinds whose target only this device (or this URI grant) can resolve.
     * Declaring any of them portable would repeat the AC4 bug.
     */
    private val LOCAL_KINDS = setOf(LOCAL_CONTENT_URI_KIND, LOCAL_FILE_URI_KIND, LOCAL_PATH_KIND)

    /**
     * Reads one locator without trusting the portability labels written in the
     * document.
     */
    private fun JsonValue.Obj.readLocator(): ExportedLocator {
        val value = string("value")
        val kind = locatorKind(value)
        if (kind in LOCAL_KINDS && bool("portable")) {
            throw JsonException(
                "本地 locator 不得声明为可移植：kind=$kind，该值仅在此设备有效，" +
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

    fun encodeLyricVersions(versions: List<ExportedLyricVersion>): String = Json.write(
        JsonValue.Arr(versions.map { version ->
            JsonValue.Obj(
                linkedMapOf(
                    "trackUuid" to JsonValue.Str(version.trackUuid),
                    "versionUuid" to JsonValue.Str(version.versionUuid),
                    "displayName" to JsonValue.Str(version.displayName),
                    "fileName" to version.fileName.asJson(),
                    "primaryLanguage" to version.primaryLanguage.asJson(),
                    "isMixedLanguage" to JsonValue.Bool(version.isMixedLanguage),
                    "splitRule" to JsonValue.Str(version.splitRule),
                    "separator" to version.separator.asJson(),
                    "contentFingerprint" to version.contentFingerprint.asJson(),
                    "createdAt" to JsonValue.Num(version.createdAt),
                    "sourceText" to version.sourceText.asJson(),
                ),
            )
        }),
    )

    fun decodeLyricVersions(text: String): List<ExportedLyricVersion> =
        Json.parse(text).asArray(MigrationSections.LYRIC_VERSIONS).map { node ->
            val version = node.asObject("lyricVersion")
            ExportedLyricVersion(
                trackUuid = version.string("trackUuid"),
                versionUuid = version.string("versionUuid"),
                displayName = version.string("displayName"),
                fileName = version.nullableString("fileName"),
                primaryLanguage = version.nullableString("primaryLanguage"),
                isMixedLanguage = version.bool("isMixedLanguage"),
                splitRule = version.string("splitRule"),
                separator = version.nullableString("separator"),
                contentFingerprint = version.nullableString("contentFingerprint"),
                createdAt = version.long("createdAt"),
                sourceText = version.nullableString("sourceText"),
            )
        }

    fun encodeLyricLines(lines: List<ExportedLyricLine>): String = Json.write(
        JsonValue.Arr(lines.map { line ->
            JsonValue.Obj(
                linkedMapOf(
                    "trackUuid" to JsonValue.Str(line.trackUuid),
                    "lineKey" to JsonValue.Str(line.lineKey),
                    "language" to line.language.asJson(),
                    "lineOrder" to JsonValue.Num(line.lineOrder.toLong()),
                    "rawText" to JsonValue.Str(line.rawText),
                    "rawStartTimeMs" to JsonValue.Num(line.rawStartTimeMs),
                    "rawEndTimeMs" to line.rawEndTimeMs.asJson(),
                    "rawLineNumber" to JsonValue.Num(line.rawLineNumber.toLong()),
                    "normalizedText" to JsonValue.Str(line.normalizedText),
                    "startTimeMs" to JsonValue.Num(line.startTimeMs),
                    "endTimeMs" to JsonValue.Num(line.endTimeMs),
                    "timingSource" to JsonValue.Str(line.timingSource),
                    "validityState" to JsonValue.Str(line.validityState),
                    "inlineTimingMs" to line.inlineTimingMs.asJson(),
                    "versionUuid" to JsonValue.Str(line.versionUuid),
                    "translationText" to line.translationText.asJson(),
                    "translationRow" to line.translationRow?.toLong().asJson(),
                    "inlineRangesJson" to line.inlineRangesJson.asJson(),
                ),
            )
        }),
    )

    fun decodeLyricLines(
        text: String,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): List<ExportedLyricLine> =
        Json.parse(text).asArray(MigrationSections.LYRIC_LINES).map { node ->
            val line = node.asObject("lyricLine")
            val trackUuid = line.string("trackUuid")
            val legacy = schemaVersion == MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION
            ExportedLyricLine(
                trackUuid = trackUuid,
                lineKey = line.string("lineKey"),
                language = line.nullableString("language"),
                lineOrder = line.int("lineOrder"),
                rawText = line.string("rawText"),
                rawStartTimeMs = line.long("rawStartTimeMs"),
                rawEndTimeMs = line.nullableLong("rawEndTimeMs"),
                rawLineNumber = line.int("rawLineNumber"),
                normalizedText = line.string("normalizedText"),
                startTimeMs = line.long("startTimeMs"),
                endTimeMs = line.long("endTimeMs"),
                timingSource = line.string("timingSource"),
                validityState = line.string("validityState"),
                inlineTimingMs = line.nullableString("inlineTimingMs"),
                versionUuid = if (legacy) trackUuid else line.string("versionUuid"),
                translationText = if (legacy) null else line.nullableString("translationText"),
                translationRow = if (legacy) null else line.nullableInt("translationRow"),
                inlineRangesJson = if (legacy) null else line.nullableString("inlineRangesJson"),
            )
        }
}
