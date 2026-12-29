package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PendingPronunciationEntity

const val PENDING_CSV_MIME_TYPE = "text/csv"
const val PENDING_CSV_FILE_NAME = "pending-pronunciations.csv"
private const val UTF8_BOM = "\uFEFF"
private const val CRLF = "\r\n"

/**
 * RFC-4180 CSV matching the Storyboard A 08 export contract: UTF-8 BOM, header
 * `language,headword`, `language` tag (`ja`/`en`) and `selectedText` always
 * double-quoted with internal quotes doubled. Literal newlines (LF or CRLF)
 * inside `selectedText` are preserved verbatim inside the quoted field so a
 * strict RFC-4180 reader round-trips the exact selection.
 */
fun buildPendingPronunciationsCsv(rows: List<PendingPronunciationEntity>): String = buildString {
    append(UTF8_BOM)
    append("language,headword").append(CRLF)
    for (row in rows) {
        append(csvUnquotedSafeField(row.language))
        append(',')
        append(csvAlwaysQuotedField(row.selectedText))
        append(CRLF)
    }
}

private fun csvAlwaysQuotedField(value: String): String =
    "\"" + value.replace("\"", "\"\"") + "\""

private fun csvUnquotedSafeField(value: String): String =
    if (value.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
        csvAlwaysQuotedField(value)
    } else {
        value
    }

/** Batch copy format: selected literal texts in row order joined by `\n` (no trailing newline). */
fun buildPendingPronunciationsCopyText(rows: List<PendingPronunciationEntity>): String =
    rows.joinToString("\n") { it.selectedText }

fun togglePendingSelection(selectedIds: Set<String>, requestUuid: String): Set<String> =
    if (requestUuid in selectedIds) selectedIds - requestUuid else selectedIds + requestUuid

/** Returns `allIds` when a strict subset/none is selected; returns empty when everything is selected. */
fun pendingSelectAllTarget(currentSelected: Set<String>, allIds: Set<String>): Set<String> =
    if (allIds.isNotEmpty() && currentSelected.containsAll(allIds)) emptySet() else allIds

data class PendingCsvExportResult(
    val statusMessage: String,
    val exportedCount: Int,
)

/**
 * Shared result handler for SAF `CreateDocument` (and the test sink). Cancellation
 * (`uri == null`) writes nothing and never touches database rows or selection
 * state; failures also leave every request intact.
 */
suspend fun <T> performPendingCsvSafWrite(
    uri: T?,
    rows: List<PendingPronunciationEntity>,
    writeCsv: suspend (T, ByteArray) -> Unit,
): PendingCsvExportResult {
    if (uri == null) return PendingCsvExportResult("已取消导出", exportedCount = 0)
    return runCatching {
        val bytes = buildPendingPronunciationsCsv(rows).toByteArray(Charsets.UTF_8)
        writeCsv(uri, bytes)
    }.fold(
        onSuccess = { PendingCsvExportResult("已导出 ${rows.size} 条待补充发音", exportedCount = rows.size) },
        onFailure = { PendingCsvExportResult("导出失败，请重试。请求已保留", exportedCount = 0) },
    )
}
