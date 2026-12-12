package com.lyricautopsy.app.lyricimport

/**
 * Pure-Kotlin LRC parser. It only reads text: no Android APIs, no persistence.
 *
 * Supported:
 * - multiple timestamps per line, each producing its own lyric line
 * - [offset:+/-N] global offset and <+/-N> line-level offset
 * - enhanced LRC <mm:ss.xx> inline timing, kept as a separate timing layer
 * - metadata tags such as [ti:] [ar:] [al:] [by:], which are skipped
 * - empty lines, which are skipped and counted
 * - failures carrying a line number and a human-readable cause
 */
object LrcParser {
    private val TIMESTAMP = Regex("^(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?$")
    private val OFFSET_TAG = Regex("^offset:(.*)$", RegexOption.IGNORE_CASE)
    private val METADATA_TAG = Regex("^[A-Za-z][A-Za-z0-9_-]*:(.*)$")
    private val INLINE_TAG = Regex("<([^<>]*)>")
    private val SIGNED_MILLIS = Regex("^[+-]?\\d+$")

    fun parse(rawText: String): LrcParseOutcome {
        val normalized = rawText.removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .removeSuffix("\n")

        val lines = normalized.split('\n')
        var globalOffsetMs = 0L

        // First pass: [offset:] is global, so resolve it before any lyric line is finalized.
        lines.forEachIndexed { index, originalLine ->
            val line = originalLine.trim()
            var cursor = 0
            while (true) {
                val nextBracket = line.indexOf('[', cursor)
                if (nextBracket < 0 || line.substring(cursor, nextBracket).any { !it.isWhitespace() }) {
                    break
                }
                cursor = nextBracket
                val close = line.indexOf(']', cursor + 1)
                if (close < 0) {
                    // The main pass reports the malformed bracket with its original rule.
                    break
                }
                val content = line.substring(cursor + 1, close).trim()
                cursor = close + 1
                val value = OFFSET_TAG.matchEntire(content)?.groupValues?.get(1)?.trim() ?: continue
                globalOffsetMs = value.toLongOrNull()
                    ?: return LrcParseOutcome.Failure(
                        LrcParseFailure(
                            index + 1,
                            "offset 必须是整数毫秒（可带 +/-），实际为「$value」",
                        ),
                    )
            }
        }

        val parsedLines = mutableListOf<ParsedLyricLine>()
        var skippedEmptyLines = 0
        var title: String? = null
        var artist: String? = null

        lines.forEachIndexed { index, originalLine ->
            val lineNumber = index + 1
            val line = originalLine.trim()
            if (line.isEmpty()) {
                skippedEmptyLines += 1
                return@forEachIndexed
            }

            val timestamps = mutableListOf<Long>()
            var cursor = 0

            while (true) {
                val nextBracket = line.indexOf('[', cursor)
                if (nextBracket < 0 || line.substring(cursor, nextBracket).any { !it.isWhitespace() }) {
                    break
                }
                cursor = nextBracket
                val close = line.indexOf(']', cursor + 1)
                if (close < 0) {
                    return LrcParseOutcome.Failure(
                        LrcParseFailure(lineNumber, "方括号标签缺少右括号 ]"),
                    )
                }
                val content = line.substring(cursor + 1, close).trim()
                cursor = close + 1

                if (OFFSET_TAG.matchEntire(content) != null) continue

                val metadata = METADATA_TAG.matchEntire(content)
                if (metadata != null) {
                    when (content.substringBefore(':').lowercase()) {
                        "ti" -> title = metadata.groupValues[1].trim().takeIf(String::isNotEmpty) ?: title
                        "ar" -> artist = metadata.groupValues[1].trim().takeIf(String::isNotEmpty) ?: artist
                    }
                    continue
                }

                when (val parsed = parseTimestamp(content)) {
                    is TimestampParse.Valid -> timestamps += parsed.startTimeMs
                    is TimestampParse.Invalid -> return LrcParseOutcome.Failure(
                        LrcParseFailure(lineNumber, parsed.reason),
                    )
                }
            }

            val inlineTimingMs = mutableListOf<Long>()
            var lineOffsetMs: Long? = null
            var removedInlineTag = false
            val cleanedText = INLINE_TAG.replace(line.substring(cursor).trim()) { match ->
                val content = match.groupValues[1].trim()
                when (val parsed = parseTimestamp(content)) {
                    is TimestampParse.Valid -> {
                        inlineTimingMs += parsed.startTimeMs + globalOffsetMs
                        removedInlineTag = true
                        ""
                    }
                    is TimestampParse.Invalid -> {
                        val inlineOffset = content.toLongOrNull()
                        if (SIGNED_MILLIS.matches(content) && inlineOffset != null) {
                            lineOffsetMs = inlineOffset
                            removedInlineTag = true
                            ""
                        } else {
                            // Unsupported inline markers stay literal; lyrics often contain <3> etc.
                            match.value
                        }
                    }
                }
            }
            val text = if (removedInlineTag) {
                cleanedText.replace(Regex("[ \t]{2,}"), " ").trim()
            } else {
                cleanedText.trim()
            }

            if (text.isEmpty()) {
                // Metadata-only or tag-only lines are ignored, not "empty lyric lines".
                return@forEachIndexed
            }
            if (timestamps.isEmpty()) {
                return LrcParseOutcome.Failure(
                    LrcParseFailure(lineNumber, "歌词行缺少 [mm:ss.xx] 时间戳"),
                )
            }

            timestamps.forEach { timestampMs ->
                parsedLines += ParsedLyricLine(
                    startTimeMs = (timestampMs + globalOffsetMs + (lineOffsetMs ?: 0L)).coerceAtLeast(0L),
                    text = text,
                    rawLine = line,
                    lineNumber = lineNumber,
                    inlineTimingMs = inlineTimingMs.toList(),
                )
            }
        }

        if (parsedLines.isEmpty()) {
            return LrcParseOutcome.Failure(
                LrcParseFailure(1, "文件中没有可解析的歌词行"),
            )
        }

        return LrcParseOutcome.Success(
            LrcParseResult(
                lines = parsedLines.toList(),
                globalOffsetMs = globalOffsetMs,
                skippedEmptyLines = skippedEmptyLines,
                title = title,
                artist = artist,
            ),
        )
    }

    private sealed interface TimestampParse {
        data class Valid(val startTimeMs: Long) : TimestampParse
        data class Invalid(val reason: String) : TimestampParse
    }

    private fun parseTimestamp(content: String): TimestampParse {
        val match = TIMESTAMP.matchEntire(content)
            ?: return TimestampParse.Invalid("时间戳「$content」格式无效；期望 mm:ss.xx")
        val seconds = match.groupValues[2].toInt()
        if (seconds > 59) {
            return TimestampParse.Invalid("时间戳秒数超出范围（00–59）：$content")
        }
        val fraction = match.groupValues[3]
        val fractionMs = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100L
            2 -> fraction.toLong() * 10L
            else -> fraction.toLong()
        }
        return TimestampParse.Valid(
            match.groupValues[1].toLong() * 60_000L + seconds * 1_000L + fractionMs,
        )
    }
}
