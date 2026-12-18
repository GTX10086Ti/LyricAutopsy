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

    fun parse(rawText: String, retainUntimedTextRows: Boolean = false): LrcParseOutcome {
        // Rows are located in the exact decoded source so every lyric line keeps
        // its one-based raw row, untouched row text, character offsets and
        // marker positions before any cleanup or timestamp expansion.
        val bomOffset = if (rawText.startsWith("\uFEFF")) 1 else 0
        val sourceRows = sourceRows(rawText, bomOffset)
        var globalOffsetMs = 0L

        // First pass: [offset:] is global, so resolve it before any lyric line is finalized.
        sourceRows.forEach { row ->
            val line = row.text.trim()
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
                            row.number,
                            "offset 必须是整数毫秒（可带 +/-），实际为「$value」",
                        ),
                    )
            }
        }

        val parsedLines = mutableListOf<ParsedLyricLine>()
        var skippedEmptyLines = 0
        var title: String? = null
        var artist: String? = null

        sourceRows.forEach { row ->
            val lineNumber = row.number
            val originalLine = row.text
            val line = originalLine.trim()
            if (line.isEmpty()) {
                skippedEmptyLines += 1
                return@forEach
            }
            val leadingTrim = originalLine.indexOfFirst { !it.isWhitespace() }
            val lineSourceStart = row.start + if (leadingTrim >= 0) leadingTrim else 0

            val timestamps = mutableListOf<Long>()
            val timestampMarkers = mutableListOf<LrcSourceMarker>()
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
                val bracketStart = cursor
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
                    is TimestampParse.Valid -> {
                        timestamps += parsed.startTimeMs
                        val markerStart = lineSourceStart + bracketStart
                        val markerEnd = lineSourceStart + close + 1
                        timestampMarkers += LrcSourceMarker(
                            kind = LrcSourceMarkerKind.TIMESTAMP,
                            sourceStartOffset = markerStart,
                            sourceEndOffset = markerEnd,
                            rawTimeMs = parsed.startTimeMs,
                            tagText = rawText.substring(markerStart, markerEnd),
                        )
                    }
                    is TimestampParse.Invalid -> return LrcParseOutcome.Failure(
                        LrcParseFailure(lineNumber, parsed.reason),
                    )
                }
            }

            val inlineTimingMs = mutableListOf<Long>()
            val inlineMarks = mutableListOf<Pair<IntRange, Long>>()
            val removedInlineRanges = mutableListOf<IntRange>()
            val inlineSourceMarkers = mutableListOf<LrcSourceMarker>()
            var lineOffsetMs: Long? = null
            var removedInlineTag = false
            val rawBodyUntrimmed = line.substring(cursor)
            val rawBody = rawBodyUntrimmed.trim()
            val bodyLeading = rawBodyUntrimmed.indexOfFirst { !it.isWhitespace() }
            val rawBodyOffsetInLine = cursor + if (bodyLeading >= 0) bodyLeading else 0
            val sourceBodyStart = lineSourceStart + rawBodyOffsetInLine
            val bodyLastNonWhitespace = rawBodyUntrimmed.indexOfLast { !it.isWhitespace() }
            val sourceBodyEnd = if (bodyLastNonWhitespace >= 0) {
                lineSourceStart + cursor + bodyLastNonWhitespace + 1
            } else {
                sourceBodyStart
            }
            val cleanedText = INLINE_TAG.replace(rawBody) { match ->
                val content = match.groupValues[1].trim()
                when (val parsed = parseTimestamp(content)) {
                    is TimestampParse.Valid -> {
                        val time = parsed.startTimeMs + globalOffsetMs
                        inlineTimingMs += time
                        inlineMarks += match.range to time
                        removedInlineRanges += match.range
                        removedInlineTag = true
                        val markerStart = sourceBodyStart + match.range.first
                        val markerEnd = sourceBodyStart + match.range.last + 1
                        inlineSourceMarkers += LrcSourceMarker(
                            kind = LrcSourceMarkerKind.INLINE_TIME,
                            sourceStartOffset = markerStart,
                            sourceEndOffset = markerEnd,
                            rawTimeMs = parsed.startTimeMs,
                            tagText = rawText.substring(markerStart, markerEnd),
                        )
                        ""
                    }
                    is TimestampParse.Invalid -> {
                        val inlineOffset = content.toLongOrNull()
                        if (SIGNED_MILLIS.matches(content) && inlineOffset != null) {
                            lineOffsetMs = inlineOffset
                            removedInlineRanges += match.range
                            removedInlineTag = true
                            val markerStart = sourceBodyStart + match.range.first
                            val markerEnd = sourceBodyStart + match.range.last + 1
                            inlineSourceMarkers += LrcSourceMarker(
                                kind = LrcSourceMarkerKind.INLINE_OFFSET,
                                sourceStartOffset = markerStart,
                                sourceEndOffset = markerEnd,
                                rawOffsetMs = inlineOffset,
                                tagText = rawText.substring(markerStart, markerEnd),
                            )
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
            // A line-level inline offset shifts the whole line, so apply it
            // after the replacement regardless of where <+N> appeared.
            val adjustedInlineMs = inlineTimingMs.map { it + (lineOffsetMs ?: 0L) }
            val inlineTextRanges = recoverInlineTextRanges(
                rawBody = rawBody,
                removedRanges = removedInlineRanges,
                marks = inlineMarks.map { it.first to (it.second + (lineOffsetMs ?: 0L)) },
                text = text,
                collapsedWhitespace = removedInlineTag,
            )

            if (text.isEmpty()) {
                // Metadata-only or tag-only lines are ignored, not "empty lyric lines".
                return@forEach
            }
            if (timestamps.isEmpty()) {
                if (retainUntimedTextRows) {
                    parsedLines += ParsedLyricLine(
                        startTimeMs = 0L,
                        text = text,
                        rawLine = line,
                        lineNumber = lineNumber,
                        inlineTimingMs = adjustedInlineMs,
                        inlineTextRanges = inlineTextRanges,
                        rawSourceLine = originalLine,
                        sourceRowStartOffset = row.start,
                        sourceRowEndOffset = row.end,
                        sourceBodyStartOffset = sourceBodyStart,
                        sourceBodyEndOffset = sourceBodyEnd,
                        sourceMarkers = (timestampMarkers + inlineSourceMarkers)
                            .sortedBy { it.sourceStartOffset },
                        unclampedStartTimeMs = 0L,
                        isUntimedText = true,
                    )
                } else {
                    return LrcParseOutcome.Failure(
                        LrcParseFailure(lineNumber, "歌词行缺少 [mm:ss.xx] 时间戳"),
                    )
                }
                return@forEach
            }

            val sourceMarkers = (timestampMarkers + inlineSourceMarkers)
                .sortedBy { it.sourceStartOffset }
            timestamps.forEach { timestampMs ->
                val unclamped = timestampMs + globalOffsetMs + (lineOffsetMs ?: 0L)
                parsedLines += ParsedLyricLine(
                    startTimeMs = unclamped.coerceAtLeast(0L),
                    text = text,
                    rawLine = line,
                    lineNumber = lineNumber,
                    inlineTimingMs = adjustedInlineMs,
                    inlineTextRanges = inlineTextRanges,
                    rawSourceLine = originalLine,
                    sourceRowStartOffset = row.start,
                    sourceRowEndOffset = row.end,
                    sourceBodyStartOffset = sourceBodyStart,
                    sourceBodyEndOffset = sourceBodyEnd,
                    sourceMarkers = sourceMarkers,
                    unclampedStartTimeMs = unclamped,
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

    /** One source row with its exact row text and UTF-16 offsets in the decoded source. */
    private data class SourceRow(
        val number: Int,
        val text: String,
        val start: Int,
        val end: Int,
    )

    /**
     * Splits the decoded source into rows exactly like
     * `removePrefix(BOM).replace(CRLF/CR -> LF).removeSuffix("\n").split('\n')`
     * while retaining each row's offsets in the untouched original string.
     */
    private fun sourceRows(rawText: String, startOffset: Int): List<SourceRow> {
        val rows = mutableListOf<SourceRow>()
        var cursor = startOffset
        var rowStart = startOffset
        var number = 1
        var endedWithBreak = false
        while (cursor < rawText.length) {
            val character = rawText[cursor]
            if (character == '\r' || character == '\n') {
                rows += SourceRow(
                    number = number++,
                    text = rawText.substring(rowStart, cursor),
                    start = rowStart,
                    end = cursor,
                )
                cursor += if (character == '\r' && cursor + 1 < rawText.length &&
                    rawText[cursor + 1] == '\n'
                ) {
                    2
                } else {
                    1
                }
                rowStart = cursor
                endedWithBreak = true
            } else {
                cursor += 1
                endedWithBreak = false
            }
        }
        rows += SourceRow(
            number = number,
            text = rawText.substring(rowStart, rawText.length),
            start = rowStart,
            end = rawText.length,
        )
        // removeSuffix("\n") drops exactly one trailing empty row.
        if (endedWithBreak) rows.removeAt(rows.size - 1)
        return rows
    }

    /**
     * Maps each inline time to the text that follows it, in the final displayed
     * [text]. Returns null unless the raw body and displayed text agree exactly
     * after removing recognized tags and known-whitespace normalization. That
     * prevents a legacy timestamp list from inventing word boundaries.
     */
    private fun recoverInlineTextRanges(
        rawBody: String,
        removedRanges: List<IntRange>,
        marks: List<Pair<IntRange, Long>>,
        text: String,
        collapsedWhitespace: Boolean,
    ): List<LrcInlineTextRange>? {
        if (marks.isEmpty()) return null
        // Reconstruct the exact source text the app displays: every recognized
        // inline tag (timestamp or signed offset) is removed here too.
        val sorted = removedRanges.sortedBy { it.first }
        if (sorted.zipWithNext().any { (first, second) -> second.first <= first.last }) return null
        var reconstructed = ""
        var cursor = 0
        val markStartByRaw = marks.associateBy { it.first.first }
        val segmentStarts = mutableListOf<Int>()
        sorted.forEach { range ->
            if (range.first < cursor) return null
            reconstructed += rawBody.substring(cursor, range.first)
            markStartByRaw[range.first]?.let { segmentStarts += reconstructed.length }
            cursor = range.last + 1
        }
        reconstructed += rawBody.substring(cursor)
        if (segmentStarts.size != marks.size) return null
        val expected = if (collapsedWhitespace) {
            reconstructed.replace(Regex("[ \t]{2,}"), " ").trim()
        } else {
            reconstructed.trim()
        }
        if (expected != text) return null

        // Normalization is byte-for-byte reversible in coordinates: every
        // retained character is copied once, so walk both strings together and
        // translate each raw offset through equal characters. Whitespace runs
        // collapsed into one space map only when the raw run's first space is
        // the retained one.
        val rawToFinal = IntArray(reconstructed.length + 1) { -1 }
        var rawIndex = 0
        var finalIndex = 0
        while (rawIndex < reconstructed.length && finalIndex < text.length) {
            val rawChar = reconstructed[rawIndex]
            if (rawChar == text[finalIndex]) {
                rawToFinal[rawIndex] = finalIndex
                rawIndex++
                finalIndex++
                continue
            }
            if (collapsedWhitespace && rawChar == ' ' && reconstructed[rawIndex + 1] == text[finalIndex]) {
                rawIndex++
                continue
            }
            return null
        }
        while (rawIndex < reconstructed.length && (collapsedWhitespace && reconstructed[rawIndex] == ' ')) {
            rawIndex++
        }
        if (rawIndex != reconstructed.length || finalIndex != text.length) return null
        rawToFinal[reconstructed.length] = text.length

        return marks.mapIndexedNotNull { index, (_, time) ->
            val startRaw = segmentStarts[index].coerceIn(0, reconstructed.length)
            val endRaw = if (index + 1 < marks.size) {
                segmentStarts[index + 1].coerceIn(startRaw, reconstructed.length)
            } else {
                reconstructed.length
            }
            val mappedStart = rawToFinal[startRaw].takeIf { it >= 0 }
                ?: rawToFinal.firstOrNullFrom(startRaw)
                ?: return@mapIndexedNotNull null
            val mappedEnd = rawToFinal[endRaw].takeIf { it >= 0 }
                ?: rawToFinal.lastOrNullBefore(endRaw)
                ?: return@mapIndexedNotNull null
            // A tag marks the beginning of the following text, not the spaces
            // before the next word. Trim them so "go " maps to the word [3,5).
            val segment = text.substring(mappedStart, mappedEnd)
            val leading = segment.length - segment.trimStart().length
            val trailing = segment.length - segment.trimEnd().length
            val start = mappedStart + leading
            val end = mappedEnd - trailing
            if (start >= end) return@mapIndexedNotNull null
            LrcInlineTextRange(
                utf16Start = start,
                utf16End = end,
                text = text.substring(start, end),
                timeMs = time,
            )
        }
    }

    private fun IntArray.firstOrNullFrom(index: Int): Int? =
        (index until size).firstOrNull { this[it] >= 0 }?.let { this[it] }

    private fun IntArray.lastOrNullBefore(index: Int): Int? =
        (0 until minOf(index + 1, size)).lastOrNull { this[it] >= 0 }?.let { this[it] }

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
