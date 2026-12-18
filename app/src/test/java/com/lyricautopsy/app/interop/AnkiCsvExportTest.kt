package com.lyricautopsy.app.interop

import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.review.ReviewLexemeContext
import com.lyricautopsy.app.review.ReviewRating
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T18 — the Anki/CSV file is a stable interoperability contract. These tests
 * exercise the public encoder/aggregator seam without Room or Android: the
 * header comes from one mapping table, stable identity never falls back to a
 * local row id, only `GENERATED` meanings are exported as contextual senses,
 * and the append-only event history keeps its order and every field.
 */
class AnkiCsvExportTest {
    private val lexeme = LexemeEntity(
        lexemeId = 101L,
        externalUuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
        language = "en",
        normalizedForm = "linger",
        displayForm = "linger",
        partOfSpeech = "verb",
        ipa = "/ˈlɪŋɡər/",
        reading = null,
        baseMeaning = "徘徊",
        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        createdAt = 1_000L,
    )

    @Test
    fun `header and user visible mapping come from the one column table`() {
        val expectedHeader = listOf(
            "exportKind", "notBackupNotice", "stableId", "language", "lemma", "surface", "lyricLine",
            "trackTitle", "lineOrder", "utf16Start", "utf16End", "contextualMeaning",
            "contextualMeaningProvenance", "baseMeaning", "meaningSource", "displayForm",
            "partOfSpeech", "ipa", "reading", "lastRating", "lastReviewedAt", "dueAt",
            "reviewCount", "reviewEvents",
        )

        val csv = encodeAnkiCsv(emptyList())
        val document = fieldMappingDocument()

        assertEquals(expectedHeader.joinToString(","), csv.lines().first())
        assertEquals(expectedHeader, CsvColumn.entries.map { it.header })
        CsvColumn.entries.forEach { column ->
            assertTrue("mapping misses ${column.header}", document.contains(column.header))
            assertTrue(
                "${column.header} has no source",
                document.contains(column.source),
            )
            assertTrue(
                "${column.header} has no encoding",
                document.contains(column.encoding),
            )
            assertTrue(
                "${column.header} has no user visible description",
                document.contains(column.describeSource()),
            )
        }
    }

    @Test
    fun `song scope keeps shared lexeme context only from selected song`() = kotlinx.coroutines.runBlocking {
        val otherLexeme = lexeme.copy(
            lexemeId = 202L,
            externalUuid = "bbbbbbbb-bbbb-cccc-dddd-eeeeeeeeeeee",
            normalizedForm = "depart",
        )
        val current = context(occurrenceId = 1L, lineText = "Our memory lingers")
        val otherSong = current.copy(
            occurrenceId = 2L,
            lyricLineId = 102L,
            lineText = "Other song context",
            trackId = 2L,
            trackTitle = "Song B",
        )
        val exclusive = context(occurrenceId = 3L).copy(
            lexemeId = otherLexeme.lexemeId,
            normalizedForm = otherLexeme.normalizedForm,
            trackId = 2L,
            trackTitle = "Song B",
        )
        val scoped = TrackScopedAnkiCsvExportSource(
            source = object : AnkiCsvExportSource {
                override suspend fun snapshot() = InteropExportSnapshot(
                    lexemes = listOf(lexeme, otherLexeme),
                    contexts = listOf(current, otherSong, exclusive),
                )
            },
            trackId = 1L,
        ).snapshot()

        assertEquals(listOf(lexeme.lexemeId), scoped.lexemes.map { it.lexemeId })
        assertEquals(listOf("Our memory lingers"), scoped.contexts.map { it.lineText })
        val csv = encodeAnkiCsv(buildAnkiCsvRows(scoped))
        assertTrue(csv.contains("Our memory lingers"))
        assertFalse(csv.contains("Other song context"))
        assertFalse(csv.contains("Song B"))
        assertFalse(csv.contains("depart"))
    }

    @Test
    fun `stable id lemma surface lyric line and generated sense survive`() {
        val snapshot = InteropExportSnapshot(
            lexemes = listOf(lexeme),
            contexts = listOf(
                context(
                    occurrenceId = 11L,
                    lineText = "Every memory seems to linger here",
                    contextualMeaning = "此处：久久不散",
                    provenance = LexemeProvenance.GENERATED.storageKey,
                ),
                context(
                    occurrenceId = 12L,
                    lineText = "A copied dictionary gloss",
                    contextualMeaning = "徘徊",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                ),
            ),
        )

        val csv = encodeAnkiCsv(buildAnkiCsvRows(snapshot))
        val rows = parseCsv(csv)

        assertEquals(2, rows.size)
        assertEquals(lexeme.externalUuid, rows[0]["stableId"])
        assertEquals("linger", rows[0]["lemma"])
        assertEquals("linger", rows[0]["surface"])
        assertEquals("Every memory seems to linger here", rows[0]["lyricLine"])
        assertEquals("此处：久久不散", rows[0]["contextualMeaning"])
        assertEquals(LexemeProvenance.GENERATED.storageKey, rows[0]["contextualMeaningProvenance"])
        assertEquals("徘徊", rows[0]["baseMeaning"])
        // T06's DICTIONARY copy is a base gloss, never a contextual sense.
        assertEquals("", rows[1]["contextualMeaning"])
        assertEquals("", rows[1]["contextualMeaningProvenance"])
        assertEquals("徘徊", rows[1]["baseMeaning"])
        assertFalse(csv.contains("\"lexemeId\""))
        assertFalse(csv.contains("\"occurrenceId\""))
        assertFalse(csv.contains("101"))
    }

    @Test
    fun `commas quotes newlines and CRLF inside lyric lines are escaped and restored`() {
        val tricky = "她说 \"stay\", 然后离开\r\n又回来\nagain"
        val row = buildAnkiCsvRows(
            InteropExportSnapshot(
                lexemes = listOf(lexeme),
                contexts = listOf(context(occurrenceId = 13L, lineText = tricky)),
            ),
        ).single()

        val csv = encodeAnkiCsv(listOf(row))
        val restored = parseCsv(csv).single()["lyricLine"]

        assertEquals(tricky, restored)
        assertTrue(csv.contains("\"\"stay\"\""))
        assertTrue(csv.contains("\r\n又回来"))
    }

    @Test
    fun `review state and append only events keep every field in occurredAt order`() {
        val snapshot = InteropExportSnapshot(
            lexemes = listOf(lexeme),
            contexts = listOf(context(occurrenceId = 14L)),
            states = listOf(
                ReviewStateEntity(
                    lexemeId = lexeme.lexemeId,
                    lastRating = ReviewRating.FUZZY.storageKey,
                    lastReviewedAt = 3_000L,
                    dueAt = 9_000L,
                    reviewCount = 7,
                    updatedAt = 3_100L,
                ),
            ),
            events = listOf(
                ReviewEventEntity(
                    eventId = 99L,
                    externalUuid = "event-2",
                    lexemeId = lexeme.lexemeId,
                    initialRating = ReviewRating.KNOW.storageKey,
                    finalRating = ReviewRating.FUZZY.storageKey,
                    wasRerated = true,
                    detailOpened = true,
                    occurredAt = 2_000L,
                    responseTimeMs = null,
                    schedulerVersion = "v2|beta;rc",
                ),
                ReviewEventEntity(
                    eventId = 98L,
                    externalUuid = "event-1",
                    lexemeId = lexeme.lexemeId,
                    initialRating = ReviewRating.KNOW.storageKey,
                    finalRating = ReviewRating.KNOW.storageKey,
                    wasRerated = false,
                    detailOpened = false,
                    occurredAt = 1_000L,
                    responseTimeMs = 450L,
                    schedulerVersion = "v1",
                ),
            ),
        )

        val exported = buildAnkiCsvRows(snapshot).single()
        val csv = encodeAnkiCsv(listOf(exported))
        val row = parseCsv(csv).single()

        assertEquals(ReviewRating.FUZZY.storageKey, row["lastRating"])
        assertEquals("3000", row["lastReviewedAt"])
        assertEquals("9000", row["dueAt"])
        assertEquals("7", row["reviewCount"])
        val decodedEvents = decodeReviewEvents(row["reviewEvents"]!!)
        assertEquals(listOf("event-1", "event-2"), decodedEvents.map { it.externalUuid })
        assertEquals(
            listOf(
                AnkiCsvReviewEvent(
                    externalUuid = "event-1",
                    occurredAt = 1_000L,
                    initialRating = "KNOW",
                    finalRating = "KNOW",
                    wasRerated = false,
                    detailOpened = false,
                    responseTimeMs = 450L,
                    schedulerVersion = "v1",
                ),
                AnkiCsvReviewEvent(
                    externalUuid = "event-2",
                    occurredAt = 2_000L,
                    initialRating = "KNOW",
                    finalRating = "FUZZY",
                    wasRerated = true,
                    detailOpened = true,
                    responseTimeMs = null,
                    schedulerVersion = "v2|beta;rc",
                ),
            ),
            decodedEvents,
        )
    }

    @Test
    fun `file and notice declare an interoperability snapshot not a complete backup`() {
        val csv = encodeAnkiCsv(buildAnkiCsvRows(sampleSnapshot()))

        parseCsv(csv).forEach { row ->
            assertEquals(INTEROP_EXPORT_KIND, row["exportKind"])
            assertEquals(ANKI_CSV_NOT_BACKUP_NOTICE, row["notBackupNotice"])
        }
        listOf(
            "音频", "歌词时间轴", "笔记", "标签", "隐藏标记", "释义修正", "语法提示", "语言包",
            "完整歌曲库数据", "完整迁移包",
        ).forEach { missing ->
            assertTrue(
                "非备份声明缺少 $missing",
                ANKI_CSV_NOT_BACKUP_NOTICE.contains(missing),
            )
        }
        assertTrue(ANKI_CSV_NOT_BACKUP_NOTICE.contains("不是完整备份"))
        assertTrue(ANKI_CSV_NOT_BACKUP_NOTICE.contains("换机或灾备"))
        assertFalse(ANKI_CSV_NOT_BACKUP_NOTICE.contains("T16"))
        assertFalse(ANKI_CSV_NOT_BACKUP_NOTICE.contains("lyricautopsy-migration-package"))
        assertFalse(ANKI_CSV_NOT_BACKUP_NOTICE.contains("Grammar Pack"))
        assertEquals("lyricautopsy-interop-anki-csv", ANKI_CSV_EXPORT_FORMAT)
        assertEquals(1, ANKI_CSV_EXPORT_VERSION)
        assertEquals("interop-not-backup-v1", INTEROP_EXPORT_KIND)
        // The notice names the excluded manifest, but the file has no such column.
        assertFalse(csv.lines().first().contains("manifest"))
        assertFalse(csv.contains("checksum"))
        assertFalse(csv.contains("schemaVersion"))
    }

    @Test
    fun `a lexeme with no active context still exports stable identity state and events`() {
        val state = ReviewStateEntity(
            lexemeId = lexeme.lexemeId,
            lastRating = ReviewRating.KNOW.storageKey,
            lastReviewedAt = 3_000L,
            dueAt = 9_000L,
            reviewCount = 2,
            updatedAt = 3_100L,
        )
        val event = ReviewEventEntity(
            eventId = 1L,
            externalUuid = "event-blank-context",
            lexemeId = lexeme.lexemeId,
            initialRating = ReviewRating.KNOW.storageKey,
            finalRating = ReviewRating.KNOW.storageKey,
            wasRerated = false,
            detailOpened = true,
            occurredAt = 3_000L,
            responseTimeMs = 250L,
            schedulerVersion = "simple-fixed-v1",
        )

        val row = buildAnkiCsvRows(
            InteropExportSnapshot(
                lexemes = listOf(lexeme),
                contexts = emptyList(),
                states = listOf(state),
                events = listOf(event),
            ),
        ).single()
        val exported = parseCsv(encodeAnkiCsv(listOf(row))).single()

        assertEquals(lexeme.externalUuid, exported["stableId"])
        assertEquals("linger", exported["lemma"])
        assertEquals("", exported["surface"])
        assertEquals("", exported["lyricLine"])
        assertEquals("", exported["trackTitle"])
        assertEquals("0", exported["lineOrder"])
        assertEquals("0", exported["utf16Start"])
        assertEquals("0", exported["utf16End"])
        assertEquals("KNOW", exported["lastRating"])
        assertEquals("9000", exported["dueAt"])
        assertEquals("2", exported["reviewCount"])
        val events = decodeReviewEvents(exported["reviewEvents"]!!)
        assertEquals(listOf("event-blank-context"), events.map { it.externalUuid })
    }

    @Test
    fun `a lexeme without review rows exports empty state fields`() {
        val row = buildAnkiCsvRows(
            InteropExportSnapshot(
                lexemes = listOf(lexeme),
                contexts = listOf(context(occurrenceId = 15L)),
            ),
        ).single()

        val exported = parseCsv(encodeAnkiCsv(listOf(row))).single()

        assertEquals("", exported["lastRating"])
        assertEquals("", exported["lastReviewedAt"])
        assertEquals("", exported["dueAt"])
        assertEquals("", exported["reviewCount"])
        assertEquals("", exported["reviewEvents"])
    }

    private fun sampleSnapshot() = InteropExportSnapshot(
        lexemes = listOf(lexeme),
        contexts = listOf(context(occurrenceId = 16L)),
    )

    private fun context(
        occurrenceId: Long,
        lineText: String = "Every memory seems to linger",
        contextualMeaning: String? = null,
        provenance: String? = null,
    ) = ReviewLexemeContext(
        occurrenceId = occurrenceId,
        lexemeId = lexeme.lexemeId,
        lyricLineId = occurrenceId + 100,
        lineOrder = 1,
        languageTag = lexeme.language,
        surface = lexeme.normalizedForm,
        utf16Start = 14,
        utf16End = 20,
        normalizedForm = lexeme.normalizedForm,
        displayForm = lexeme.displayForm,
        partOfSpeech = lexeme.partOfSpeech,
        ipa = lexeme.ipa,
        reading = lexeme.reading,
        baseMeaning = lexeme.baseMeaning,
        meaningSource = lexeme.meaningSource,
        contextualMeaning = contextualMeaning,
        provenance = provenance,
        lineText = lineText,
        lineStartMs = 1_000L,
        lineEndMs = 2_000L,
        trackId = 1L,
        trackTitle = "Song A",
    )

    /** Independent RFC-4180 reader: tests never call the production writer to decode. */
    private fun parseCsv(text: String): List<Map<String, String>> {
        val rows = mutableListOf<List<String>>()
        val cell = StringBuilder()
        val row = mutableListOf<String>()
        var quoted = false
        var index = 0
        fun flushCell() {
            row += cell.toString()
            cell.setLength(0)
        }
        fun flushRow() {
            flushCell()
            rows += row.toList()
            row.clear()
        }
        while (index < text.length) {
            when (val ch = text[index]) {
                '"' -> if (quoted && index + 1 < text.length && text[index + 1] == '"') {
                    cell.append('"')
                    index++
                } else {
                    quoted = !quoted
                }
                ',' -> if (!quoted) flushCell() else cell.append(ch)
                '\n' -> if (!quoted) flushRow() else cell.append(ch)
                '\r' -> if (!quoted) {
                    if (index + 1 < text.length && text[index + 1] == '\n') index++
                    flushRow()
                } else {
                    cell.append(ch)
                }
                else -> cell.append(ch)
            }
            index++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) flushRow()
        val header = rows.first()
        return rows.drop(1).map { values -> header.zip(values).toMap() }
    }
}
