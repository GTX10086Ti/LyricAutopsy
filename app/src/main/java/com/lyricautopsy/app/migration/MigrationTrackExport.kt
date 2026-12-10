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
)

/**
 * One exported lyric line. The `raw*` fields and the normalized fields are
 * independent layers: neither is derived from the other during export, and
 * neither may overwrite the other on a round trip.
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
)

/** The two data sections this ticket fills; later tickets add their own. */
data class MigrationTrackExportSnapshot(
    val tracks: List<ExportedTrack>,
    val lyricLines: List<ExportedLyricLine>,
)

/**
 * Pure-Kotlin codec for the `tracks` and `lyricLines` migration sections.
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

    /** The only two sections owned by T16.2, in canonical order. */
    fun sectionsOf(snapshot: MigrationTrackExportSnapshot): LinkedHashMap<String, String> = linkedMapOf(
        MigrationSections.TRACKS to encodeTracks(snapshot.tracks),
        MigrationSections.LYRIC_LINES to encodeLyricLines(snapshot.lyricLines),
    )

    fun encodeTracks(tracks: List<ExportedTrack>): String = Json.write(
        JsonValue.Arr(tracks.map { track ->
            JsonValue.Obj(
                linkedMapOf(
                    "externalUuid" to JsonValue.Str(track.externalUuid),
                    "title" to track.title.toJson(),
                    "artist" to track.artist.toJson(),
                    "durationMs" to track.durationMs.toJson(),
                    "primaryLanguage" to track.primaryLanguage.toJson(),
                    "isMixedLanguage" to JsonValue.Bool(track.isMixedLanguage),
                    "sourceFingerprint" to JsonValue.Str(track.sourceFingerprint),
                    "createdAt" to JsonValue.Num(track.createdAt),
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
                                "permissionDetail" to source.permissionDetail.toJson(),
                                "createdAt" to JsonValue.Num(source.createdAt),
                            ),
                        )
                    }),
                ),
            )
        }),
    )

    fun decodeTracks(text: String): List<ExportedTrack> = Json.parse(text).asArray("tracks").map { node ->
        val track = node.asObject("track")
        ExportedTrack(
            externalUuid = track.string("externalUuid"),
            title = track.nullableString("title"),
            artist = track.nullableString("artist"),
            durationMs = track.nullableLong("durationMs"),
            primaryLanguage = track.nullableString("primaryLanguage"),
            isMixedLanguage = track.bool("isMixedLanguage"),
            sourceFingerprint = track.string("sourceFingerprint"),
            createdAt = track.long("createdAt"),
            mediaSources = track.array("mediaSources").map { sourceNode ->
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
            },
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
     *
     * A backup can be hand-edited, or produced by an older build, so a
     * `content://…` URI could arrive declared `portable: true`. Believing it
     * would let a future importer treat a device-bound URI as a path that
     * survives a device change — exactly the bug AC4 exists to prevent. The
     * kind is therefore recomputed from [ExportedLocator.value], a *local* kind
     * declared portable is a hard rejection, and every locator is handed back
     * non-portable and relink-required. `note` is free text and stays verbatim.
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

    fun encodeLyricLines(lines: List<ExportedLyricLine>): String = Json.write(
        JsonValue.Arr(lines.map { line ->
            JsonValue.Obj(
                linkedMapOf(
                    "trackUuid" to JsonValue.Str(line.trackUuid),
                    "lineKey" to JsonValue.Str(line.lineKey),
                    "language" to line.language.toJson(),
                    "lineOrder" to JsonValue.Num(line.lineOrder.toLong()),
                    "rawText" to JsonValue.Str(line.rawText),
                    "rawStartTimeMs" to JsonValue.Num(line.rawStartTimeMs),
                    "rawEndTimeMs" to line.rawEndTimeMs.toJson(),
                    "rawLineNumber" to JsonValue.Num(line.rawLineNumber.toLong()),
                    "normalizedText" to JsonValue.Str(line.normalizedText),
                    "startTimeMs" to JsonValue.Num(line.startTimeMs),
                    "endTimeMs" to JsonValue.Num(line.endTimeMs),
                    "timingSource" to JsonValue.Str(line.timingSource),
                    "validityState" to JsonValue.Str(line.validityState),
                    "inlineTimingMs" to line.inlineTimingMs.toJson(),
                ),
            )
        }),
    )

    fun decodeLyricLines(text: String): List<ExportedLyricLine> =
        Json.parse(text).asArray("lyricLines").map { node ->
            val line = node.asObject("lyricLine")
            ExportedLyricLine(
                trackUuid = line.string("trackUuid"),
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
            )
        }
}

private fun String?.toJson(): JsonValue = this?.let { JsonValue.Str(it) } ?: JsonValue.Null
private fun Long?.toJson(): JsonValue = this?.let { JsonValue.Num(it) } ?: JsonValue.Null

