package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PendingPronunciationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingPronunciationExportTest {
    private fun row(
        uuid: String,
        text: String,
        language: String = "ja",
    ) = PendingPronunciationEntity(
        requestUuid = uuid,
        language = language,
        selectedText = text,
        lexemeId = null,
        trackExternalUuid = "song-1",
        versionUuid = "ver-1",
        lineKey = "line-1",
        contextText = "context",
        createdAt = 100L,
    )

    /** Strict RFC-4180 parser preserving every character inside quoted fields. */
    private fun parseRfc4180(csv: String): List<List<String>> {
        val text = csv.removePrefix("\uFEFF")
        val records = mutableListOf<List<String>>()
        var index = 0
        while (index < text.length) {
            val fields = mutableListOf<String>()
            while (true) {
                val field = StringBuilder()
                if (index < text.length && text[index] == '"') {
                    index++
                    var closed = false
                    while (index < text.length) {
                        val c = text[index]
                        if (c == '"') {
                            if (index + 1 < text.length && text[index + 1] == '"') {
                                field.append('"')
                                index += 2
                            } else {
                                index++
                                closed = true
                                break
                            }
                        } else {
                            field.append(c)
                            index++
                        }
                    }
                    check(closed) { "unclosed quoted field" }
                    check(index == text.length || text[index] == ',' || text[index] == '\r' || text[index] == '\n')
                } else {
                    while (index < text.length && text[index] != ',' && text[index] != '\r' && text[index] != '\n') {
                        field.append(text[index])
                        index++
                    }
                }
                fields += field.toString()
                when {
                    index >= text.length -> break
                    text[index] == ',' -> { index++; continue }
                    text[index] == '\r' -> {
                        index += if (index + 1 < text.length && text[index + 1] == '\n') 2 else 1
                        break
                    }
                    text[index] == '\n' -> { index++; break }
                    else -> error("unexpected char ${text[index]}")
                }
            }
            records += fields
        }
        return records
    }

    @Test
    fun emptyRowsEmitBomHeaderOnly() {
        val csv = buildPendingPronunciationsCsv(emptyList())
        assertEquals("\uFEFFlanguage,headword\r\n", csv)
        assertEquals(listOf(listOf("language", "headword")), parseRfc4180(csv))
    }

    @Test
    fun trickyLiteralSelectionsRoundTripExactTextAndSubsetOrder() {
        val tricky = listOf(
            row("u1", "简单,带逗号"),
            row("u2", "he said \"hi\" and \"\" doubled"),
            row("u3", "line one\nline two\r\nline three\r尾"),
            row("u4", "  前后空格保留  ", language = "en"),
            row("u5", "🎤🎶 カラオケ・é"),
        )
        val selected = listOf(tricky[4], tricky[0], tricky[2], tricky[3], tricky[1])
        val csv = buildPendingPronunciationsCsv(selected)
        assertTrue(csv.startsWith("\uFEFFlanguage,headword\r\n"))
        assertEquals(csv.count { it == '\n' }, csv.count { it == '\r' })
        val parsed = parseRfc4180(csv)
        assertEquals(listOf("language", "headword"), parsed.first())
        assertEquals(6, parsed.size)
        assertTrue(parsed.drop(1).all { it.size == 2 })
        assertEquals(selected.map { it.language }, parsed.drop(1).map { it[0] })
        assertEquals(selected.map { it.selectedText }, parsed.drop(1).map { it[1] })
    }

    @Test
    fun batchCopyJoinsOnlySelectedLiteralTextsWithNewline() {
        val first = row("u1", "残って")
        val duplicate = row("u2", "残って")
        val third = row("u3", "line A\nline B")
        assertEquals("残って", buildPendingPronunciationsCopyText(listOf(first)))
        assertEquals(
            "残って\nline A\nline B",
            buildPendingPronunciationsCopyText(listOf(first, third)),
        )
        assertEquals(
            "残って\n残って",
            buildPendingPronunciationsCopyText(listOf(first, duplicate)),
        )
    }

    @Test
    fun safCancelSuccessAndFailureNeverMutateRequestsAndReportStatus() = kotlinx.coroutines.runBlocking {
        val rows = listOf(row("u1", "甲,乙"), row("u2", "\"引号\"\n换行"))
        var written: ByteArray? = null
        val cancel = performPendingCsvSafWrite<String>(null, rows) { _, _ ->
            error("must not write on cancel")
        }
        assertEquals("已取消导出", cancel.statusMessage)
        assertEquals(0, cancel.exportedCount)

        val ok = performPendingCsvSafWrite("content://local/doc", rows) { _, bytes ->
            written = bytes
        }
        assertEquals("已导出 2 条待补充发音", ok.statusMessage)
        val text = String(requireNotNull(written), Charsets.UTF_8)
        assertEquals(rows.map { it.selectedText }, parseRfc4180(text).drop(1).map { it[1] })

        val failed = performPendingCsvSafWrite("content://local/doc", rows) { _, _ ->
            throw java.io.IOException("disk full")
        }
        assertEquals("导出失败，请重试。请求已保留", failed.statusMessage)
        assertEquals(2, rows.size)
    }

    @Test
    fun subsetSelectionTogglesByUuidNeverByText() {
        val rows = listOf(
            row("uuid-a", "同じ文字"),
            row("uuid-b", "同じ文字"),
            row("uuid-c", "別の言葉"),
        )
        val ids = rows.map { it.requestUuid }.toSet()
        var selected: Set<String> = emptySet()
        selected = togglePendingSelection(selected, "uuid-b")
        assertEquals(setOf("uuid-b"), selected)
        selected = togglePendingSelection(selected, "uuid-a")
        assertEquals(setOf("uuid-b", "uuid-a"), selected)
        assertEquals(setOf("uuid-b", "uuid-a"), rows.filter { it.requestUuid in selected }.map { it.requestUuid }.toSet())
        assertEquals(ids, pendingSelectAllTarget(selected.filter { false }.toSet(), ids))
        assertEquals(emptySet<String>(), pendingSelectAllTarget(ids, ids))
    }
}
