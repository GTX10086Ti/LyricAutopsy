package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.arrayOrNull
import com.lyricautopsy.app.usercontent.describeForError
import com.lyricautopsy.app.usercontent.longOrNull
import com.lyricautopsy.app.usercontent.stringOrNull

/**
 * Reads a returned Grammar Pack into [GrammarPack], or explains why it cannot.
 *
 * The parser is pure Kotlin and takes no DAO or repository: parsing a document
 * must never touch the database, so an invalid file can only ever produce a
 * [GrammarPackParse.Rejected]. Persisting an accepted pack is a later ticket's
 * job, which keeps this contract — and its test — honest.
 *
 * Strictness policy:
 * - At most one Markdown code fence is tolerated: a model may wrap its JSON in
 *   ```` ``` ```` / ```` ```json ```` even though the prompt forbids it. Only the
 *   outer fence is stripped; whatever remains must still be valid JSON. A second
 *   fence, or prose around the fence, still fails.
 * - The document must be JSON, an object, carry
 *   [GRAMMAR_PACK_FORMAT] and schema version [GRAMMAR_PACK_SCHEMA_VERSION] (or
 *   the legacy [GRAMMAR_PACK_LEGACY_SCHEMA_VERSION]); anything else is rejected
 *   with the received value in the reason. A v2 pack must also carry a
 *   non-blank `manifest.versionUuid`; a legacy v1 pack leaves it absent (or
 *   JSON `null`) — a v1 document carrying any non-null `versionUuid` is
 *   rejected as a whole.
 * - Manifest `trackExternalUuid`, `trackFingerprint` and `lyricsFingerprint`
 *   are required non-blank strings (a whitespace-only string is as missing as an
 *   absent one). The optional manifest fields (language, prompt version, model,
 *   explanation language, generatedAt, batch index and total) are read
 *   leniently: a missing field, or one whose JSON type does not match, is
 *   treated as absent rather than as a reason to reject the pack. A hint is
 *   still usable when its model name is missing, and one sloppy metadata field
 *   should not throw away a whole song's work. The same leniency applies to a
 *   line's `text`/`textHash`/`language`. A batch index or total outside the
 *   `Int` range is treated as absent for the same reason.
 * - Structure only is strict: `lines` must be an array, every entry an object,
 *   every `points` an array (possibly empty), and every point an object.
 *   Content legality is *not* decided here: an empty or blank `lineKey` is kept
 *   as-is (T14.3 marks it unmatched), a point's `type`/`quote`/`explanation`
 *   default to `""` when missing or blank, and a missing `order`, an `order`
 *   below 1 or one past the `Int` range is recorded as `0`. T14.4/T14.5 judge
 *   each point and skip the invalid ones instead of failing the whole pack, so
 *   one bad point never blocks a song's other lines.
 * - Unknown fields are ignored everywhere, so a newer producer may add data
 *   without breaking this reader.
 */
object GrammarPackParser {
    fun parse(text: String): GrammarPackParse {
        val root = try {
            Json.parse(stripOneFence(text))
        } catch (exception: JsonException) {
            // Malformed JSON is a rejection, never an exception: the caller (an
            // import screen) must be able to show the reason and stay alive.
            return reject("无法解析 Grammar Pack：${exception.message ?: "JSON 格式错误"}")
        }
        if (root !is JsonValue.Obj) {
            return reject("Grammar Pack 顶层必须是 JSON 对象，收到 ${root.describeForError()}")
        }

        val format = root.stringOrNull("format")
        if (format != GRAMMAR_PACK_FORMAT) {
            return reject(
                "不是 Grammar Pack：format 为 ${root.entries["format"].describeForError()}，" +
                    "期望 \"$GRAMMAR_PACK_FORMAT\"",
            )
        }

        val schemaVersion = root.longOrNull("schemaVersion")
        if (schemaVersion != GRAMMAR_PACK_SCHEMA_VERSION.toLong() &&
            schemaVersion != GRAMMAR_PACK_LEGACY_SCHEMA_VERSION.toLong()
        ) {
            return reject(
                "不支持的 Grammar Pack schemaVersion：" +
                    "${root.entries["schemaVersion"].describeForError()}，" +
                    "仅支持 $GRAMMAR_PACK_SCHEMA_VERSION（并兼容旧版 $GRAMMAR_PACK_LEGACY_SCHEMA_VERSION）",
            )
        }

        val manifestNode = root.entries["manifest"]
        if (manifestNode !is JsonValue.Obj) {
            return reject("Grammar Pack 的 manifest 必须是 JSON 对象，收到 ${manifestNode.describeForError()}")
        }
        val manifest = try {
            parseManifest(manifestNode, schemaVersion)
        } catch (exception: PackRejection) {
            return reject(exception.reason)
        }

        val lineNodes = root.arrayOrNull("lines")
            ?: return reject(
                "Grammar Pack 的 lines 必须是 JSON 数组，收到 ${root.entries["lines"].describeForError()}",
            )
        val lines = try {
            lineNodes.mapIndexed { index, node -> parseLine(index, node) }
        } catch (exception: PackRejection) {
            return reject(exception.reason)
        }

        return GrammarPackParse.Parsed(
            GrammarPack(
                // The value read from the document, already checked above; the
                // parser never rewrites the producer's declared version.
                schemaVersion = schemaVersion.toInt(),
                manifest = manifest,
                lines = lines,
            ),
        )
    }

    private fun parseManifest(node: JsonValue.Obj, schemaVersion: Long): GrammarPackManifest {
        // v2 binds the pack to one lyric version: a missing or blank
        // versionUuid cannot be guessed from the lyrics (two versions may
        // share identical originals), so it rejects the whole pack.
        // Legacy v1 never carried the field; it stays null and is matched
        // under the strict legacy rule in [matchManifest]. A v1 document that
        // nevertheless carries a non-null versionUuid is rejected outright:
        // accepting it under the legacy rule could bind a version-marked pack
        // to the wrong version.
        val versionUuid = if (schemaVersion == GRAMMAR_PACK_SCHEMA_VERSION.toLong()) {
            node.requiredString("versionUuid", "manifest")
        } else {
            val raw = node.entries["versionUuid"]
            if (raw != null && raw != JsonValue.Null) {
                throw PackRejection(
                    "旧版 Grammar Pack（schemaVersion $GRAMMAR_PACK_LEGACY_SCHEMA_VERSION）的 manifest " +
                        "不能携带 versionUuid，收到 ${raw.describeForError()}（请重新导出 v2 请求）",
                )
            }
            null
        }
        return GrammarPackManifest(
            trackExternalUuid = node.requiredString("trackExternalUuid", "manifest"),
            trackFingerprint = node.requiredString("trackFingerprint", "manifest"),
            lyricsFingerprint = node.requiredString("lyricsFingerprint", "manifest"),
            versionUuid = versionUuid,
            primaryLanguage = node.stringOrNull("primaryLanguage"),
            promptVersion = node.stringOrNull("promptVersion"),
            model = node.stringOrNull("model"),
            explanationLanguage = node.stringOrNull("explanationLanguage"),
            generatedAt = node.longOrNull("generatedAt"),
            // Out-of-range counts are treated as absent, like any other unreadable
            // optional field: batching is metadata, not an identity of the pack.
            batchIndex = node.longOrNull("batchIndex")?.takeIf { it in INT_RANGE }?.toInt(),
            batchTotal = node.longOrNull("batchTotal")?.takeIf { it in INT_RANGE }?.toInt(),
        )
    }

    private fun parseLine(index: Int, node: JsonValue): GrammarLine {
        val label = "第 ${index + 1} 个 line"
        if (node !is JsonValue.Obj) {
            throw PackRejection("Grammar Pack 的 $label 必须是 JSON 对象，收到 ${node.describeForError()}")
        }
        val pointNodes = node.arrayOrNull("points")
            ?: throw PackRejection(
                "Grammar Pack 的 $label 缺少 points 数组，收到 ${node.entries["points"].describeForError()}",
            )
        return GrammarLine(
            // Kept verbatim, even when blank: T14.3 decides whether it matched.
            lineKey = node.stringOrNull("lineKey") ?: "",
            text = node.stringOrNull("text"),
            textHash = node.stringOrNull("textHash"),
            language = node.stringOrNull("language"),
            points = pointNodes.mapIndexed { pointIndex, pointNode ->
                parsePoint("$label 的第 ${pointIndex + 1} 个 point", pointNode)
            },
        )
    }

    private fun parsePoint(label: String, node: JsonValue): GrammarPoint {
        if (node !is JsonValue.Obj) {
            throw PackRejection("$label 必须是 JSON 对象，收到 ${node.describeForError()}")
        }
        return GrammarPoint(
            type = node.stringOrNull("type") ?: "",
            quote = node.stringOrNull("quote") ?: "",
            explanation = node.stringOrNull("explanation") ?: "",
            // 0 is the "invalid order" marker T14.4/T14.5 look for; the parser
            // does not clamp a too-large value into a plausible one.
            order = node.longOrNull("order")
                ?.takeIf { it in 1..Int.MAX_VALUE.toLong() }
                ?.toInt()
                ?: 0,
        )
    }

    /**
     * A required, non-blank string. A blank string is rejected as firmly as a
     * missing one: a whitespace-only line key or fingerprint can never match
     * anything, so accepting it would only move the failure to a later, less
     * obvious place.
     */
    private fun JsonValue.Obj.requiredString(key: String, label: String): String {
        val value = stringOrNull(key)
        if (value.isNullOrBlank()) {
            throw PackRejection(
                "Grammar Pack 的 $label 缺少非空字符串 $key，收到 ${entries[key].describeForError()}",
            )
        }
        return value
    }

    private fun reject(reason: String): GrammarPackParse = GrammarPackParse.Rejected(reason)
}

/** Internal signal used to short-circuit the nested walk; never escapes [GrammarPackParser]. */
private class PackRejection(val reason: String) : Exception(reason)

/** Values a batch counter may take; anything else is read as "not provided". */
private val INT_RANGE = Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()

/** Opening/closing Markdown fence of a single wrapped answer. */
private const val FENCE = "```"

/**
 * Removes one Markdown fence from a model answer, if the answer is fenced.
 *
 * Prototype note: a model may wrap the JSON in ```` ```json ```` despite the
 * prompt. Only the outer fence is removed — the first line must be the fence
 * opening (```` ``` ```` optionally followed by a language tag) and the answer
 * must end with a closing fence. A document without a fence, or with prose
 * around it, is returned unchanged so it still fails as invalid JSON.
 */
private fun stripOneFence(text: String): String {
    val trimmed = text.trim()
    if (!trimmed.startsWith(FENCE)) return text
    val firstLineEnd = trimmed.indexOf('\n')
    // A fence that never opens a new line is not a fence block.
    if (firstLineEnd < 0) return text
    var body = trimmed.substring(firstLineEnd + 1).trim()
    if (body.endsWith(FENCE)) {
        body = body.dropLast(FENCE.length).trim()
    }
    return body
}
