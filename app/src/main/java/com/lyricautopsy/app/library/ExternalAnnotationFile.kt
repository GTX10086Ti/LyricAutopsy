package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.usercontent.MAX_JSON_CHARS
import com.lyricautopsy.app.usercontent.Json
import com.lyricautopsy.app.usercontent.JsonException
import com.lyricautopsy.app.usercontent.JsonValue
import com.lyricautopsy.app.usercontent.arrayOrNull
import com.lyricautopsy.app.usercontent.boolOrNull
import com.lyricautopsy.app.usercontent.describeForError
import com.lyricautopsy.app.usercontent.longOrNull
import com.lyricautopsy.app.usercontent.stringOrNull

/** Minimum usable interval, shared with the practice editor. */
internal const val EXTERNAL_ANNOTATION_MIN_RANGE_MS = 50L

/** Envelope-level failure: nothing may be previewed. */
sealed interface ExternalAnnotationParse {
    data class Rejected(val reason: String) : ExternalAnnotationParse
    data class Preview(val rows: List<ExternalAnnotationRow>) : ExternalAnnotationParse
}

/** One exact, case-sensitive occurrence of an excerpt inside a lyric line. */
data class ExternalTextMatch(
    val utf16Start: Int,
    val utf16End: Int,
    val occurrenceInLine: Int,
    val occurrencesInLine: Int,
) {
    val label: String get() = "本句第 $occurrenceInLine/$occurrencesInLine 处"
}

/**
 * One proposed segment. Usable rows and rejected rows stay in the same list;
 * [issues] explains each rejected row without discarding the rest of the file.
 *
 * [selectedMatch] is an index into [matches], or null for a line-level clip.
 * A repeated excerpt starts null on purpose: no occurrence is bound silently.
 */
data class ExternalAnnotationRow(
    val index: Int,
    val line: Int?,
    val text: String?,
    val startMs: Long?,
    val endMs: Long?,
    val estimated: Boolean?,
    val issues: List<String>,
    val matches: List<ExternalTextMatch> = emptyList(),
    /**
     * Ticket 14a: index of the first otherwise-valid row with the same line
     * and excerpt. Rows rejected for any other issue neither set nor take
     * part in this repeat flag.
     */
    val repeatedInFileWith: Int? = null,
    val selectedMatch: Int? = null,
) {
    val usable: Boolean get() = issues.isEmpty()
    val durationMs: Long? get() = if (startMs != null && endMs != null) endMs - startMs else null
    val repeatedTextInLine: Boolean get() = matches.size > 1

    /** An omitted flag states no verification and never claims a checked time. */
    val verificationLabel: String get() = when (estimated) {
        true -> "估算 · 未核实"
        false -> "声明非估算"
        null -> "未标注（仅显示外部来源）"
    }

    val sourceLabel: String get() = "外部标注 · 本地文件"
}

/**
 * Bounded UTF-8 read for a locally chosen document. The same 5 MB ceiling as
 * the other local import paths keeps a pathological file from exhausting
 * memory before the parser can reject it.
 */
internal fun readExternalAnnotationText(stream: java.io.InputStream): String {
    val buffer = CharArray(8_192)
    val reader = stream.bufferedReader(Charsets.UTF_8)
    val text = StringBuilder()
    while (true) {
        val count = reader.read(buffer)
        if (count < 0) break
        if (text.length + count > MAX_JSON_CHARS) throw IllegalArgumentException("文件过大")
        text.append(buffer, 0, count)
    }
    return text.toString()
}

/**
 * Ticket 15 / P13: read a version 1 annotation envelope and validate every row
 * against the song's one-based original lyric lines and the recording bounds.
 *
 * Pure Kotlin with no DAO, preferences or player: parsing a local document can
 * only produce a rejection or an in-memory preview. Applying rows is Ticket 16.
 */
internal object ExternalAnnotationFileParser {
    fun parse(
        text: String,
        lines: List<LyricLineEntity>,
        durationMs: Long?,
    ): ExternalAnnotationParse {
        val root = try {
            Json.parse(text)
        } catch (exception: JsonException) {
            return ExternalAnnotationParse.Rejected(
                "无法解析标注文件：${exception.message ?: "JSON 格式错误"}",
            )
        } catch (exception: IllegalArgumentException) {
            return ExternalAnnotationParse.Rejected(
                "无法解析标注文件：${exception.message ?: "文件内容无效"}",
            )
        }
        if (root !is JsonValue.Obj) {
            return ExternalAnnotationParse.Rejected(
                "标注文件顶层必须是 JSON 对象，收到 ${root.describeForError()}",
            )
        }
        if (root.entries.containsKey("settings") && root.entries["segments"] !is JsonValue.Arr) {
            return ExternalAnnotationParse.Rejected(
                "这是练习设置文件，不是外部标注文件；标注文件需要 version: 1 与 segments 数组。",
            )
        }
        if (root.entries.containsKey("format") && root.entries["segments"] !is JsonValue.Arr) {
            return ExternalAnnotationParse.Rejected(
                "不是外部标注文件：需要 version: 1 与 segments 数组，收到 ${root.describeForError()}。",
            )
        }
        val version = root.longOrNull("version")
        if (version != 1L) {
            return ExternalAnnotationParse.Rejected(
                "不支持的标注版本：${root.entries["version"].describeForError()}，仅支持 version: 1。",
            )
        }
        val segments = root.arrayOrNull("segments")
            ?: return ExternalAnnotationParse.Rejected(
                "标注文件缺少 segments 数组，收到 ${root.entries["segments"].describeForError()}。",
            )
        if (segments.isEmpty()) {
            return ExternalAnnotationParse.Rejected("segments 不能为空：没有可预览的标注。")
        }

        val ordered = lines.sortedBy { it.lineOrder }
        val seen = LinkedHashMap<Pair<Int, String>, Int>()
        val rows = segments.mapIndexed { position, node ->
            val index = position + 1
            if (node !is JsonValue.Obj) {
                ExternalAnnotationRow(
                    index = index,
                    line = null,
                    text = null,
                    startMs = null,
                    endMs = null,
                    estimated = null,
                    issues = listOf("第 $index 条必须是 JSON 对象，收到 ${node.describeForError()}。"),
                )
            } else {
                validateRow(index, node, ordered, durationMs, seen)
            }
        }
        return ExternalAnnotationParse.Preview(rows)
    }

    private fun validateRow(
        index: Int,
        node: JsonValue.Obj,
        lines: List<LyricLineEntity>,
        durationMs: Long?,
        seen: LinkedHashMap<Pair<Int, String>, Int>,
    ): ExternalAnnotationRow {
        val issues = mutableListOf<String>()
        val rawLine = node.longOrNull("line")
        val lineNumber = when {
            rawLine == null -> {
                issues += "line 必须是一到原句总数的整数，收到 ${node.entries["line"].describeForError()}。"
                null
            }
            rawLine < 1L || rawLine > lines.size -> {
                issues += "line 超出原句范围（1–${lines.size}），收到 $rawLine；编号从 1 开始，不用源文件行号。"
                null
            }
            else -> rawLine.toInt()
        }

        val text = node.stringOrNull("text")
        val matches = mutableListOf<ExternalTextMatch>()
        if (text.isNullOrBlank()) {
            issues += "text 必须是非空的原句精确节选，收到 ${node.entries["text"].describeForError()}。"
        } else if (lineNumber != null) {
            val source = lines[lineNumber - 1].normalizedText
            val total = source.countOccurrences(text)
            if (total == 0) {
                issues += "text「${text.take(24)}」不是第 $lineNumber 句的精确节选（区分大小写与空格）。"
            } else {
                var from = 0
                repeat(total) { ordinal ->
                    val start = source.indexOf(text, from)
                    matches += ExternalTextMatch(start, start + text.length, ordinal + 1, total)
                    from = start + 1
                }
            }
        }

        val startMs = node.longOrNull("startMs")
        val endMs = node.longOrNull("endMs")
        if (startMs == null) {
            issues += "startMs 必须是非负整数毫秒，收到 ${node.entries["startMs"].describeForError()}。"
        } else if (startMs < 0L) {
            issues += "startMs 必须是从录音开头算起的非负毫秒，收到 $startMs。"
        }
        if (endMs == null) {
            issues += "endMs 必须是非负整数毫秒，收到 ${node.entries["endMs"].describeForError()}。"
        } else if (endMs < 0L) {
            issues += "endMs 必须是从录音开头算起的非负毫秒，收到 $endMs。"
        }
        if (startMs != null && endMs != null && startMs >= 0L && endMs >= 0L) {
            if (endMs - startMs < EXTERNAL_ANNOTATION_MIN_RANGE_MS) {
                issues += "时间范围至少 ${EXTERNAL_ANNOTATION_MIN_RANGE_MS} ms，收到 ${endMs - startMs} ms。"
            }
            if (durationMs != null && durationMs > 0L && endMs > durationMs) {
                issues += "结束时间超出当前录音时长 ${durationMs} ms。"
            }
        }

        val estimatedNode = node.entries["estimated"]
        val estimated = if (estimatedNode == null) null else node.boolOrNull("estimated")
        if (estimatedNode != null && estimated == null) {
            issues += "estimated 必须是布尔值，收到 ${estimatedNode.describeForError()}。"
        }

        // Ticket 14a: only a row with no other issue takes part in in-file
        // repeat detection. A rejected row (bad duration, missing line/excerpt,
        // ...) stays rejected for its own reasons and never makes a valid row
        // look like a repeat of it, in either file order.
        val repeatedKey = if (issues.isEmpty() && lineNumber != null && !text.isNullOrBlank()) {
            lineNumber to text
        } else {
            null
        }
        val repeatedInFileWith = repeatedKey?.let { key ->
            val previous = seen.putIfAbsent(key, index)
            if (previous == null) {
                null
            } else {
                issues += "文件中与第 $previous 条重复（同句同节选）；由确认步骤决定是否合并。"
                previous
            }
        }

        return ExternalAnnotationRow(
            index = index,
            line = lineNumber,
            text = text,
            startMs = startMs,
            endMs = endMs,
            estimated = estimated,
            issues = issues,
            matches = matches,
            repeatedInFileWith = repeatedInFileWith,
        )
    }

    private fun String.countOccurrences(needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var from = 0
        while (true) {
            val found = indexOf(needle, from)
            if (found < 0) return count
            count += 1
            from = found + 1
        }
    }
}
