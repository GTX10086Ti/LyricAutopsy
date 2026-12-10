package com.lyricautopsy.app.interop

private const val EVENT_GROUP_SEPARATOR = ";;"
private const val EVENT_FIELD_SEPARATOR = "|"

/**
 * RFC-4180 quoting. A field is quoted only when it contains a comma, a double
 * quote, CR or LF; embedded quotes are doubled. The writer always uses `\n`
 * between records, so a lyric line's own CRLF stays inside its quoted cell.
 */
internal fun csvEscape(value: String): String {
    val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
    return if (needsQuotes) {
        "\"" + value.replace("\"", "\"\"") + "\""
    } else {
        value
    }
}

/**
 * Packs one lexeme's append-only history in one CSV cell. Ratings and the
 * scheduler version are strings from the database, so `%`, `|`, `;`, CR and LF
 * are escaped before joining; numbers and booleans need no escaping. `;;` is
 * the group separator and cannot collide with an empty response-time field.
 */
fun encodeReviewEvents(events: List<AnkiCsvReviewEvent>): String {
    // Stable sort: ties in occurredAt keep the DAO's `occurredAt, id` order.
    return events.sortedBy { it.occurredAt }.joinToString(EVENT_GROUP_SEPARATOR) { event ->
        listOf(
            escapeEventText(event.externalUuid),
            event.occurredAt.toString(),
            escapeEventText(event.initialRating),
            escapeEventText(event.finalRating),
            event.wasRerated.toString(),
            event.detailOpened.toString(),
            event.responseTimeMs?.toString().orEmpty(),
            escapeEventText(event.schedulerVersion),
        ).joinToString(EVENT_FIELD_SEPARATOR)
    }
}

/** Inverse of [encodeReviewEvents], used by consumers and contract tests. */
fun decodeReviewEvents(text: String): List<AnkiCsvReviewEvent> {
    if (text.isEmpty()) return emptyList()
    return text.split(EVENT_GROUP_SEPARATOR).map { group ->
        val fields = group.split(EVENT_FIELD_SEPARATOR)
        require(fields.size == 8) { "reviewEvents 字段数错误：${fields.size}" }
        AnkiCsvReviewEvent(
            externalUuid = unescapeEventText(fields[0]),
            occurredAt = fields[1].toLong(),
            initialRating = unescapeEventText(fields[2]),
            finalRating = unescapeEventText(fields[3]),
            wasRerated = fields[4].toBooleanStrictOrNull() ?: error("wasRerated 编码错误"),
            detailOpened = fields[5].toBooleanStrictOrNull() ?: error("detailOpened 编码错误"),
            responseTimeMs = fields[6].takeIf { it.isNotEmpty() }?.toLong(),
            schedulerVersion = unescapeEventText(fields[7]),
        )
    }
}

private fun escapeEventText(value: String): String = value
    .replace("%", "%25")
    .replace("|", "%7C")
    .replace(";", "%3B")
    .replace("\r", "%0D")
    .replace("\n", "%0A")

private fun unescapeEventText(value: String): String = value
    .replace("%7C", "|")
    .replace("%3B", ";")
    .replace("%0D", "\r")
    .replace("%0A", "\n")
    .replace("%25", "%")

/**
 * Encodes the flat interoperability row set. The first line is the fixed
 * header from [CsvColumn]; every following line is one occurrence context with
 * its Review State and full event history. No manifest, checksum, media,
 * timeline, user content or Grammar Pack data is included — that is the job of
 * T16's complete migration package.
 */
fun encodeAnkiCsv(rows: List<AnkiCsvRow>): String = buildString {
    append(CsvColumn.entries.joinToString(",") { csvEscape(it.header) })
    rows.forEach { row ->
        append('\n')
        append(CsvColumn.entries.joinToString(",") { column -> csvEscape(column.value(row)) })
    }
}
