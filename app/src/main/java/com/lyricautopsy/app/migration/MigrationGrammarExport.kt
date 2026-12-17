package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.grammar.ENGLISH_GRAMMAR_TYPES
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_LEGACY_SCHEMA_VERSION
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.grammar.GrammarPackStateInput
import com.lyricautopsy.app.grammar.JAPANESE_GRAMMAR_TYPES
import com.lyricautopsy.app.grammar.deriveGrammarPackState
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue

/**
 * Provenance of one exported Grammar Pack, copied column for column from the
 * stored pack row.
 *
 * Every field is exported because a restore has to reproduce the pack as it was
 * imported: [schemaVersion] and [source] say which contract and which producer
 * the hints came from, [model] / [promptVersion] / [explanationLanguage] are the
 * provenance the detail screen shows, [lyricsFingerprint] and [trackFingerprint]
 * are what a later import re-validates against, [primaryLanguage] is the fallback
 * language for an untagged line, [batchIndex]/[batchTotal] record which slice of
 * a long song this pack was, [packGeneratedAt] is when the producer generated it
 * and [importedAt] is when this installation accepted it.
 *
 * The nullables stay nullable: "the model reported no model name" is a fact, and
 * writing `""` (or a default language) would claim provenance the import never
 * received. The pack's local row id is not here — it means nothing elsewhere.
 */
data class ExportedGrammarPackMetadata(
    val trackExternalUuid: String,
    val schemaVersion: Int,
    val source: String,
    val model: String?,
    val promptVersion: String?,
    val explanationLanguage: String?,
    val lyricsFingerprint: String,
    val trackFingerprint: String,
    val primaryLanguage: String?,
    val batchIndex: Int?,
    val batchTotal: Int?,
    val packGeneratedAt: Long?,
    val importedAt: Long,
    /** Owning lyric version UUID; v1 packs map to the deterministic legacy scope. */
    val versionUuid: String = trackExternalUuid,
)

/**
 * One exported grammar point.
 *
 * [pointKey] is the stored stable identity `<lineKey>#<type>#<quote>#<order>`
 * (see [grammarPointKey]), copied from the row rather than recomputed: it is what
 * a learner's hidden marker and a re-import de-duplication both address, so a
 * re-derivation that disagreed with the row would detach a real override. The
 * codec still *verifies* the key against [grammarPointKey] on read, so a
 * tampered or inconsistent pair is refused instead of restored.
 *
 * [quote] comes from the producer's answer and was checked against the *lyric
 * line* at import (T14.5); it is not re-checked against [ExportedGrammarLine.text]
 * here, because that field is the producer's echo rather than the lyric — see
 * [MigrationGrammarExport.rejectionReason]. [order] is the author-assigned 1-based
 * position inside that line.
 */
data class ExportedGrammarPoint(
    val type: String,
    val quote: String,
    val explanation: String,
    val order: Int,
    val pointKey: String,
)

/**
 * One exported pack line, addressed by its stable [lineKey].
 *
 * [text], [textHash] and [language] are echoed provenance and stay nullable: the
 * import accepts a pack whose model omitted them, so "not provided" is preserved
 * instead of being turned into `""`.
 *
 * [points] is an array even when empty. A first import writes only the lines that
 * kept at least one point (`grammarPackPersistenceLines` drops the others), so a
 * stored line normally has one; an empty array is still legal so that nothing is
 * fabricated on export, and such a line deliberately does not count as a covered
 * line when the state is re-derived.
 */
data class ExportedGrammarLine(
    val lineKey: String,
    val lineOrder: Int,
    val text: String?,
    val textHash: String?,
    val language: String?,
    val points: List<ExportedGrammarPoint>,
)

/**
 * One hidden-hint marker of the enclosing pack: the learner's override layer.
 *
 * The track is the enclosing pack's [ExportedGrammarPackMetadata.trackExternalUuid]
 * and is not repeated here, so one row can never disagree with its pack about
 * which song it belongs to.
 *
 * **Corrections.** There is no correction table in the schema today: T15's
 * "override" is the hide/restore marker, recorded in `hidden_grammar_points`
 * (see `GrammarHintControls`: editing an explanation in place "would need a
 * correction table of its own (a schema change this ticket may not make)"). So
 * this section preserves hidden points only, and the acceptance criterion's
 * "hidden and corrected points" is met by that marker layer. If a correction
 * table is ever added, this section must be widened with a parallel
 * `correctedPoints` array — the format is versioned by the package's
 * `schemaVersion`, not by this file.
 *
 * [pointKey] may name a point the pack no longer holds (a re-import replaced the
 * line). It is kept verbatim: the marker is the learner's data, and after a
 * restore it applies again should the same hint return, exactly as in the app.
 */
data class ExportedHiddenGrammarPoint(
    val lineKey: String,
    val pointKey: String,
    /** Marker timestamp; 0 for legacy v1 normalization (restored from pack metadata). */
    val createdAt: Long = 0L,
)

/**
 * One exported Grammar Pack: provenance, lines, points and hidden markers.
 *
 * [stateAtExport] is a **read-only observation**, not stored state. A pack's
 * learner-visible state (NONE / READY / PARTIAL / STALE) is derived at runtime
 * from the pack's `lyricsFingerprint`, the current lyric line keys and the
 * covered line keys (see `deriveGrammarPackState`), and
 * [GrammarPackState.REJECTED] describes a zero-write import attempt rather than
 * data. Exporting a state therefore means exporting enough data to *re-derive*
 * it — which is exactly what the metadata, lines and points above are — while
 * [stateAtExport] records the value observed at export time so a preview (T17)
 * can show "this pack was READY when you backed it up" without a re-import.
 *
 * Restore ignores it: [MigrationGrammarExport.rejectionReason] never reads
 * [stateAtExport], and the state after a restore is re-derived by the importing
 * side from the restored pack and *its own* lyrics. A package whose observation
 * disagrees with its data is still valid, because the observation is not data.
 */
data class ExportedGrammarPack(
    val metadata: ExportedGrammarPackMetadata,
    val lines: List<ExportedGrammarLine>,
    val hiddenPointKeys: List<ExportedHiddenGrammarPoint>,
    val stateAtExport: String,
)

/**
 * One hidden marker whose `(trackExternalUuid, versionUuid)` pair owns no
 * Grammar Pack row. v2 exports it exactly once in `unboundGrammarMarkers` with
 * its own timestamp, instead of attaching it to an unrelated pack or dropping
 * it.
 */
data class ExportedUnboundGrammarMarker(
    val trackExternalUuid: String,
    val versionUuid: String,
    val lineKey: String,
    val pointKey: String,
    val createdAt: Long,
)

/** The data sections T16.6/Ticket 16 fill: version-scoped packs and unbound markers. */
data class MigrationGrammarExportSnapshot(
    val packs: List<ExportedGrammarPack>,
    val unboundMarkers: List<ExportedUnboundGrammarMarker> = emptyList(),
)

/**
 * Pure-Kotlin codec for the `grammarPacks` migration section.
 *
 * ## Shape
 *
 * The section is a JSON **array** string with a fixed key order, as T16.1's
 * Manifest contract requires, so the same library always produces the same bytes
 * and therefore the same checksum. One array entry is one pack; its lines, its
 * points and its hidden markers are nested arrays, so a pack is restored as a
 * unit and the section's entry count is the number of packs the Manifest
 * declares. Readers reuse [MigrationJson]'s strict helpers: a missing or
 * mistyped field is rejected by name instead of defaulting, because a wrong hint
 * in a backup is worse than a refusal.
 *
 * ## What is *not* written
 *
 * No local row id (`grammar_packs.id`, `grammar_pack_lines.id`,
 * `grammar_pack_points.id`, `hidden_grammar_points.id`) and no local foreign key.
 * Line and point order is carried by the array order plus the stored numbers, so
 * nothing has to be renumbered on restore.
 *
 * ## Why the state is not a stored field
 *
 * A pack has no state column: it is derived from the pack's fingerprint, the
 * current lyrics and the lines that hold at least one point. This section
 * therefore exports the derivable inputs and one observation
 * ([ExportedGrammarPack.stateAtExport]), and [deriveState] re-runs the shared
 * derivation on either side of the round trip. That is what makes "Ready,
 * partial and stale states are preserved" provable instead of a stored label
 * that could drift from the rows beside it.
 */
object MigrationGrammarExport {
    /** The sections T16.6/Ticket 16 own, in canonical order. */
    fun sectionsOf(
        snapshot: MigrationGrammarExportSnapshot,
    ): LinkedHashMap<String, String> = linkedMapOf(
        MigrationSections.GRAMMAR_PACKS to encodeGrammarPacks(snapshot.packs),
        MigrationSections.UNBOUND_GRAMMAR_MARKERS to
            encodeUnboundGrammarMarkers(snapshot.unboundMarkers),
    )

    fun encodeGrammarPacks(packs: List<ExportedGrammarPack>): String = Json.write(
        JsonValue.Arr(packs.map(::packJson)),
    )

    fun decodeGrammarPacks(
        text: String,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): List<ExportedGrammarPack> =
        Json.parse(text).asArray(MigrationSections.GRAMMAR_PACKS).map { node ->
            val pack = node.asObject("Grammar Pack 条目")
            val trackUuid = pack.string("trackExternalUuid")
            val legacy = schemaVersion == MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION
            ExportedGrammarPack(
                metadata = ExportedGrammarPackMetadata(
                    trackExternalUuid = trackUuid,
                    schemaVersion = pack.int("schemaVersion"),
                    source = pack.string("source"),
                    model = pack.nullableString("model"),
                    promptVersion = pack.nullableString("promptVersion"),
                    explanationLanguage = pack.nullableString("explanationLanguage"),
                    lyricsFingerprint = pack.string("lyricsFingerprint"),
                    trackFingerprint = pack.string("trackFingerprint"),
                    primaryLanguage = pack.nullableString("primaryLanguage"),
                    batchIndex = pack.nullableInt("batchIndex"),
                    batchTotal = pack.nullableInt("batchTotal"),
                    packGeneratedAt = pack.nullableLong("packGeneratedAt"),
                    importedAt = pack.long("importedAt"),
                    versionUuid = if (legacy) trackUuid else pack.string("versionUuid"),
                ),
                // Read as an opaque string on purpose: it is an observation, so
                // an unknown or stale value must never fail a restore.
                stateAtExport = pack.string("stateAtExport"),
                lines = pack.array("lines").map { lineNode ->
                    val line = lineNode.asObject("语法行条目")
                    ExportedGrammarLine(
                        lineKey = line.string("lineKey"),
                        lineOrder = line.int("lineOrder"),
                        text = line.nullableString("text"),
                        textHash = line.nullableString("textHash"),
                        language = line.nullableString("language"),
                        points = line.array("points").map { pointNode ->
                            val point = pointNode.asObject("语法点条目")
                            ExportedGrammarPoint(
                                type = point.string("type"),
                                quote = point.string("quote"),
                                explanation = point.string("explanation"),
                                order = point.int("order"),
                                pointKey = point.string("pointKey"),
                            )
                        },
                    )
                },
                hiddenPointKeys = pack.array("hiddenPointKeys").map { hiddenNode ->
                    val hidden = hiddenNode.asObject("隐藏语法点条目")
                    ExportedHiddenGrammarPoint(
                        lineKey = hidden.string("lineKey"),
                        pointKey = hidden.string("pointKey"),
                        createdAt = if (legacy) 0L else hidden.long("createdAt"),
                    )
                },
            )
        }

    /**
     * Reads the section out of a decoded package and refuses an inconsistent one.
     *
     * Field-level mistakes surface from [decodeGrammarPacks]; the rules that need
     * whole rows — two packs for one track, a repeated line or point identity, a
     * point key that does not match its own fields, a quote that is not in its
     * line, a type the line's language does not allow — live in
     * [rejectionReason], which the export guard shares so export and import
     * cannot disagree.
     */
    fun encodeUnboundGrammarMarkers(
        markers: List<ExportedUnboundGrammarMarker>,
    ): String = Json.write(
        JsonValue.Arr(markers.map { marker ->
            JsonValue.Obj(
                linkedMapOf(
                    "trackExternalUuid" to JsonValue.Str(marker.trackExternalUuid),
                    "versionUuid" to JsonValue.Str(marker.versionUuid),
                    "lineKey" to JsonValue.Str(marker.lineKey),
                    "pointKey" to JsonValue.Str(marker.pointKey),
                    "createdAt" to JsonValue.Num(marker.createdAt),
                ),
            )
        }),
    )

    fun decodeUnboundGrammarMarkers(text: String): List<ExportedUnboundGrammarMarker> =
        Json.parse(text).asArray(MigrationSections.UNBOUND_GRAMMAR_MARKERS).map { node ->
            val marker = node.asObject("未绑定隐藏语法点条目")
            ExportedUnboundGrammarMarker(
                trackExternalUuid = marker.string("trackExternalUuid"),
                versionUuid = marker.string("versionUuid"),
                lineKey = marker.string("lineKey"),
                pointKey = marker.string("pointKey"),
                createdAt = marker.long("createdAt"),
            )
        }

    fun decodeSnapshot(
        sections: Map<String, String>,
        schemaVersion: Int = MIGRATION_PACKAGE_SCHEMA_VERSION,
    ): MigrationGrammarExportSnapshot {
        val text = sections[MigrationSections.GRAMMAR_PACKS]
            ?: throw JsonException(
                "迁移包缺少数据段 '${MigrationSections.GRAMMAR_PACKS}'，无法还原语法提示",
            )
        val unboundText = sections[MigrationSections.UNBOUND_GRAMMAR_MARKERS]
        val snapshot = MigrationGrammarExportSnapshot(
            packs = decodeGrammarPacks(text, schemaVersion),
            unboundMarkers = if (schemaVersion == MIGRATION_PACKAGE_LEGACY_V1_SCHEMA_VERSION ||
                unboundText == null
            ) {
                emptyList()
            } else {
                decodeUnboundGrammarMarkers(unboundText)
            },
        )
        rejectionReason(snapshot)?.let { throw JsonException(it) }
        return snapshot
    }

    /**
     * The first thing that makes [snapshot] unusable as an exported grammar layer,
     * or null when its rows are consistent.
     *
     * Every rule below is an invariant the *import itself* guarantees, never a
     * judgement about the hints' content: an empty explanation, a marker that
     * names a point the pack no longer holds, a model name this app has never seen
     * or a `stateAtExport` that disagrees with the data are all preserved as they
     * are. The reason this matters is availability: a rule the import did not
     * enforce would let a legitimately imported pack become impossible to back up.
     *
     * 1. a pack must name a non-blank track UUID, appear at most once, declare the
     *    pack schema version this app reads, carry a non-blank
     *    [ExportedGrammarPackMetadata.source], `lyricsFingerprint` and
     *    `trackFingerprint` (without them a restore could never re-validate it),
     *    and a positive `importedAt` — the app's own clock, unlike the
     *    producer-supplied timestamp and batch counters noted below. This v1
     *    section stores no `versionUuid` and therefore allows one pack per
     *    Song only: a Song with several lyric versions' packs is necessarily
     *    refused here, and backing up every version's pack belongs to Ticket
     *    16's v2 backup package;
     * 2. every line must have a non-blank, unique `lineKey` and a non-negative
     *    `lineOrder` (the document position the sink assigned);
     * 3. every point must have a non-blank `pointKey`, `type`, `quote` and
     *    `explanation`, an `order` of at least 1, a unique `pointKey`, a `pointKey`
     *    equal to [grammarPointKey]`(lineKey, type, quote, order)` (so a restore
     *    cannot attach a marker to a key the app would never produce), and a
     *    `type` this app knows at all ([ANY_GRAMMAR_TYPE]);
     * 4. a hidden marker must have a non-blank `lineKey` and `pointKey` and appear
     *    at most once.
     *
     * ## What is deliberately *not* re-checked here
     *
     * - **A quote inside its line's text.** The stored `text` is the producer's
     *   echo, not the validated lyric: `GrammarLineMatcher` states that "the
     *   pack's `text` is deliberately not compared", and T14.5 judges a quote
     *   against the *matched lyric line's* `normalizedText`, which is not part of
     *   the pack. Re-using the echo would refuse legitimately imported packs and
     *   make a backup unobtainable. `quote` and `lineKey` are therefore exported
     *   verbatim, exactly so the restoring import can run T14.5 again; a full
     *   semantic re-check belongs to that import path (T16.10 / T17), against the
     *   restored pack and the restored lyrics. What this section guarantees is the
     *   structure and identity that check needs.
     * - **Which language's whitelist a type belongs to.** The choice depends on
     *   the stored lyric's language (T14.5's second fallback), which is not pack
     *   metadata, so only membership in the union is provable from the package
     *   alone. Restricting it per language here could reject a point the import
     *   accepted for a line whose language the pack never recorded.
     * - **Producer-supplied provenance.** `model`, `promptVersion`,
     *   `explanationLanguage`, `primaryLanguage`, the batch counters and
     *   `packGeneratedAt` are copied from the producer's answer and stored
     *   leniently (`GrammarPackParser`: "one sloppy metadata field should not
     *   throw away a whole song's work"), so they are preserved verbatim instead
     *   of being range-checked here.
     *
     * [ExportedGrammarPack.stateAtExport] is deliberately not read at all: it is
     * an observation of a derived value, so it can never make a package invalid.
     */
    fun rejectionReason(snapshot: MigrationGrammarExportSnapshot): String? {
        val seenPackScopes = HashSet<Pair<String, String>>()
        for (pack in snapshot.packs) {
            val metadata = pack.metadata
            if (metadata.trackExternalUuid.isBlank()) {
                return "Grammar Pack 缺少非空 trackExternalUuid：本地 row id 不能替代稳定身份导出"
            }
            if (metadata.versionUuid.isBlank()) {
                return "Grammar Pack ${metadata.trackExternalUuid} 缺少非空 versionUuid：" +
                    "本地 row id 不能替代歌词版本身份"
            }
            if (!seenPackScopes.add(metadata.trackExternalUuid to metadata.versionUuid)) {
                return "Grammar Pack 重复：trackExternalUuid=${metadata.trackExternalUuid}，" +
                    "versionUuid=${metadata.versionUuid}" +
                    "（每个歌曲版本至多一个 Grammar Pack，合并会丢失其中一个版本的行与点）"
            }
            // Ticket 13: legacy stored packs keep their actual v1 schema value;
            // a v2 pack is also accepted. Anything else cannot be restored.
            if (metadata.schemaVersion != GRAMMAR_PACK_SCHEMA_VERSION &&
                metadata.schemaVersion != GRAMMAR_PACK_LEGACY_SCHEMA_VERSION
            ) {
                return "Grammar Pack ${metadata.trackExternalUuid} 的 schemaVersion 必须是 " +
                    "$GRAMMAR_PACK_SCHEMA_VERSION" +
                    "（兼容旧版 $GRAMMAR_PACK_LEGACY_SCHEMA_VERSION），" +
                    "收到 ${metadata.schemaVersion}" +
                    "（无法识别的 pack 版本不能恢复）"
            }
            if (metadata.source.isBlank()) {
                return "Grammar Pack ${metadata.trackExternalUuid} 缺少非空 source：来源不得凭空生成"
            }
            if (metadata.lyricsFingerprint.isBlank() || metadata.trackFingerprint.isBlank()) {
                return "Grammar Pack ${metadata.trackExternalUuid} 缺少非空 lyricsFingerprint / " +
                    "trackFingerprint：恢复后无法重新校验歌词与歌曲是否匹配"
            }
            if (metadata.importedAt <= 0L) {
                return "Grammar Pack ${metadata.trackExternalUuid} 的 importedAt 必须是正数" +
                    "（epoch 毫秒），收到 ${metadata.importedAt}"
            }
            // `model`, `promptVersion`, `explanationLanguage`, `primaryLanguage`,
            // `batchIndex`/`batchTotal` and `packGeneratedAt` are the producer's
            // own claims: the parser reads them leniently and the import stores
            // whatever it received (`GrammarPackParser` documents that a sloppy
            // metadata field must not throw away a song's work), so no range rule
            // may be imposed here — refusing one would block the backup of a pack
            // the app itself accepted. They are preserved verbatim instead.

            val seenLineKeys = HashSet<String>()
            val seenPointKeys = HashSet<String>()
            for (line in pack.lines) {
                if (line.lineKey.isBlank()) {
                    return "Grammar Pack ${metadata.trackExternalUuid} 含空白 lineKey 的语法行：" +
                        "没有稳定行身份就无法恢复提示"
                }
                if (!seenLineKeys.add(line.lineKey)) {
                    return "Grammar Pack ${metadata.trackExternalUuid} 的语法行 lineKey 重复：" +
                        line.lineKey
                }
                if (line.lineOrder < 0) {
                    return "Grammar Pack ${metadata.trackExternalUuid} 的语法行 " +
                        "${line.lineKey} 的 lineOrder 不能为负数，收到 ${line.lineOrder}"
                }
                for (point in line.points) {
                    // The label is built only after the key is known to be
                    // non-blank, so a rejection never names an empty identity.
                    val label = if (point.pointKey.isBlank()) {
                        "Grammar Pack ${metadata.trackExternalUuid} 的 lineKey ${line.lineKey} 下" +
                            "一个语法点"
                    } else {
                        "Grammar Pack ${metadata.trackExternalUuid} 的语法点 ${point.pointKey}"
                    }
                    if (point.pointKey.isBlank()) {
                        return "$label 缺少非空 pointKey"
                    }
                    if (point.type.isBlank() || point.quote.isBlank() ||
                        point.explanation.isBlank()
                    ) {
                        return "$label 的 type / quote / explanation 不能为空"
                    }
                    if (point.order < 1) {
                        return "$label 的 order 从 1 开始，收到 ${point.order}"
                    }
                    val expectedKey = grammarPointKey(
                        lineKey = line.lineKey,
                        type = point.type,
                        quote = point.quote,
                        order = point.order,
                    )
                    if (point.pointKey != expectedKey) {
                        return "$label 的 pointKey 与 (lineKey, type, quote, order) 不一致，" +
                            "按现有规则应为 \"$expectedKey\"" +
                            "（不一致的 key 会让隐藏标记挂到不存在的语法点上）"
                    }
                    if (!seenPointKeys.add(point.pointKey)) {
                        return "Grammar Pack ${metadata.trackExternalUuid} 的语法点 pointKey 重复：" +
                            point.pointKey
                    }
                    if (point.type.trim().lowercase() !in ANY_GRAMMAR_TYPE) {
                        return "$label 的 type \"${point.type}\" 不在本应用认识的语法类型内：" +
                            ANY_GRAMMAR_TYPE.sorted().joinToString(" / ")
                    }
                }
            }

            val seenHidden = HashSet<Pair<String, String>>()
            for (hidden in pack.hiddenPointKeys) {
                if (hidden.lineKey.isBlank() || hidden.pointKey.isBlank()) {
                    return "Grammar Pack ${metadata.trackExternalUuid} 含空白的隐藏语法点标记：" +
                        "lineKey 与 pointKey 都必须非空"
                }
                if (!seenHidden.add(hidden.lineKey to hidden.pointKey)) {
                    return "Grammar Pack ${metadata.trackExternalUuid} 的隐藏语法点标记重复：" +
                        "${hidden.lineKey} / ${hidden.pointKey}"
                }
            }
        }

        val seenUnbound = HashSet<List<String>>()
        for (marker in snapshot.unboundMarkers) {
            if (marker.trackExternalUuid.isBlank() || marker.versionUuid.isBlank()) {
                return "未绑定隐藏语法点标记缺少非空 trackExternalUuid / versionUuid：" +
                    "标记必须归属于明确的歌曲版本"
            }
            if (marker.lineKey.isBlank() || marker.pointKey.isBlank()) {
                return "未绑定隐藏语法点标记 ${marker.trackExternalUuid}/${marker.versionUuid} " +
                    "缺少非空 lineKey / pointKey"
            }
            if (marker.createdAt <= 0L) {
                return "未绑定隐藏语法点标记 ${marker.trackExternalUuid}/${marker.versionUuid} 的 " +
                    "createdAt 必须是正数（epoch 毫秒），收到 ${marker.createdAt}"
            }
            if (seenPackScopes.contains(marker.trackExternalUuid to marker.versionUuid)) {
                return "隐藏语法点标记 ${marker.trackExternalUuid}/${marker.versionUuid}/" +
                    "${marker.lineKey}/${marker.pointKey} 所属版本已有 Grammar Pack，" +
                    "该标记必须随 pack 导出一次，不能重复出现在未绑定标记中"
            }
            val identity = listOf(
                marker.trackExternalUuid,
                marker.versionUuid,
                marker.lineKey,
                marker.pointKey,
            )
            if (!seenUnbound.add(identity)) {
                return "未绑定隐藏语法点标记重复：${marker.trackExternalUuid}/" +
                    "${marker.versionUuid}/${marker.lineKey}/${marker.pointKey}"
            }
        }
        return null
    }

    /**
     * The line keys of [lines] that hold at least one point, i.e. the pack's own
     * coverage set.
     *
     * This is the third input of the state derivation and mirrors the app's
     * `observeCoveredLineKeys`: a line the import stored with no points (all of
     * its points were refused, or the model returned none) shows no hint and
     * therefore does not cover its lyric line.
     */
    fun coveredLineKeys(lines: List<ExportedGrammarLine>): Set<String> =
        lines.filter { it.points.isNotEmpty() }.map { it.lineKey }.toSet()

    /**
     * The pack row a re-derivation reads, rebuilt from exported metadata.
     *
     * [GrammarPackEntity]'s `id` is required by Room but is never used by
     * [deriveGrammarPackState]; it is set to `0` here (the "not yet inserted"
     * value) so this helper cannot be mistaken for something that writes a row.
     */
    fun asGrammarPackEntity(metadata: ExportedGrammarPackMetadata): GrammarPackEntity =
        GrammarPackEntity(
            id = 0L,
            trackExternalUuid = metadata.trackExternalUuid,
            schemaVersion = metadata.schemaVersion,
            source = metadata.source,
            model = metadata.model,
            promptVersion = metadata.promptVersion,
            explanationLanguage = metadata.explanationLanguage,
            lyricsFingerprint = metadata.lyricsFingerprint,
            trackFingerprint = metadata.trackFingerprint,
            primaryLanguage = metadata.primaryLanguage,
            batchIndex = metadata.batchIndex,
            batchTotal = metadata.batchTotal,
            packGeneratedAt = metadata.packGeneratedAt,
            importedAt = metadata.importedAt,
            // Read-only projection for state derivation; the owning version is
            // the pack's own version scope.
            versionUuid = metadata.versionUuid,
        )

    /**
     * Re-derives the learner-visible state of [pack] against the current lyrics.
     *
     * This is the AC1 seam: the same function runs when the export records
     * [ExportedGrammarPack.stateAtExport] and when a reader re-derives the state
     * from a decoded package, so "the states are preserved" means "the same
     * inputs give the same answer" rather than "a stored label was copied".
     * [currentLineKeys] must already exclude `INVALID_TIMING` lines, exactly like
     * `GrammarPackStateSource`; [currentLyricsFingerprint] must be computed over
     * *all* lines, exactly like the import.
     */
    fun deriveState(
        pack: ExportedGrammarPack,
        currentLyricsFingerprint: String,
        currentLineKeys: Set<String>,
    ): GrammarPackState = deriveGrammarPackState(
        GrammarPackStateInput(
            pack = asGrammarPackEntity(pack.metadata),
            currentLyricsFingerprint = currentLyricsFingerprint,
            currentLineKeys = currentLineKeys,
            coveredLineKeys = coveredLineKeys(pack.lines),
        ),
    )

    private fun packJson(pack: ExportedGrammarPack): JsonValue.Obj {
        val metadata = pack.metadata
        return JsonValue.Obj(
            linkedMapOf(
                "trackExternalUuid" to JsonValue.Str(metadata.trackExternalUuid),
                "versionUuid" to JsonValue.Str(metadata.versionUuid),
                "schemaVersion" to JsonValue.Num(metadata.schemaVersion.toLong()),
                "source" to JsonValue.Str(metadata.source),
                "model" to metadata.model.asJson(),
                "promptVersion" to metadata.promptVersion.asJson(),
                "explanationLanguage" to metadata.explanationLanguage.asJson(),
                "lyricsFingerprint" to JsonValue.Str(metadata.lyricsFingerprint),
                "trackFingerprint" to JsonValue.Str(metadata.trackFingerprint),
                "primaryLanguage" to metadata.primaryLanguage.asJson(),
                "batchIndex" to metadata.batchIndex?.toLong().asJson(),
                "batchTotal" to metadata.batchTotal?.toLong().asJson(),
                "packGeneratedAt" to metadata.packGeneratedAt.asJson(),
                "importedAt" to JsonValue.Num(metadata.importedAt),
                "stateAtExport" to JsonValue.Str(pack.stateAtExport),
                "lines" to JsonValue.Arr(pack.lines.map(::lineJson)),
                "hiddenPointKeys" to JsonValue.Arr(
                    pack.hiddenPointKeys.map { hidden ->
                        JsonValue.Obj(
                            linkedMapOf(
                                "lineKey" to JsonValue.Str(hidden.lineKey),
                                "pointKey" to JsonValue.Str(hidden.pointKey),
                                "createdAt" to JsonValue.Num(hidden.createdAt),
                            ),
                        )
                    },
                ),
            ),
        )
    }

    private fun lineJson(line: ExportedGrammarLine): JsonValue.Obj = JsonValue.Obj(
        linkedMapOf(
            "lineKey" to JsonValue.Str(line.lineKey),
            "lineOrder" to JsonValue.Num(line.lineOrder.toLong()),
            "text" to line.text.asJson(),
            "textHash" to line.textHash.asJson(),
            "language" to line.language.asJson(),
            "points" to JsonValue.Arr(
                line.points.map { point ->
                    JsonValue.Obj(
                        linkedMapOf(
                            "type" to JsonValue.Str(point.type),
                            "quote" to JsonValue.Str(point.quote),
                            "explanation" to JsonValue.Str(point.explanation),
                            "order" to JsonValue.Num(point.order.toLong()),
                            "pointKey" to JsonValue.Str(point.pointKey),
                        ),
                    )
                },
            ),
        ),
    )

    /**
     * Every grammar type this app can resolve, in either language.
     *
     * This is deliberately the **union** of [ENGLISH_GRAMMAR_TYPES] and
     * [JAPANESE_GRAMMAR_TYPES], not a per-line choice. Which of the two sets
     * applies depends on the line's language as T14.5 resolved it — its last
     * fallback is the *stored lyric* line's own language, which is not part of
     * pack metadata and may differ from the pack's `primaryLanguage` when the
     * producer omitted both. A membership test against the union is what the
     * package can prove on its own: the import never stored a type outside it.
     * The per-language verdict is re-derived by the restoring import, which has
     * the lyrics (T16.10 / T17).
     *
     * `trim().lowercase()` mirrors the validator, which accepts a type whose
     * normalized spelling is in the set while storing the producer's spelling.
     */
    private val ANY_GRAMMAR_TYPE: Set<String> = ENGLISH_GRAMMAR_TYPES + JAPANESE_GRAMMAR_TYPES
}

/**
 * A required integer field that may be absent, keeping "present" and "absent"
 * distinct while still refusing a value that would wrap in an `Int`.
 *
 * The `nullable*` helpers in `MigrationJson` cover strings and longs; a batch
 * counter is an `Int` by schema, so it is read through the range-checked reader
 * and only then made nullable. A JSON `null` and an absent key both read as
 * absent, exactly like the other optional fields.
 */
internal fun JsonValue.Obj.nullableInt(key: String): Int? = when (entries[key]) {
    null, JsonValue.Null -> null
    is JsonValue.Num -> int(key)
    else -> throw JsonException("字段 '$key' 必须是整数或 null")
}
