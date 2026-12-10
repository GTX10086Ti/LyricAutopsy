package com.lyricautopsy.app.interop

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T18 end-to-end against real Room: seed one lexeme with two contexts (one
 * GENERATED sense and one DICTIONARY copy) plus a real state/event pair, then
 * assert the exact CSV handed to Anki or a spreadsheet. The export is read-only
 * and uses the same stable UUID rather than any local row id.
 */
@RunWith(AndroidJUnit4::class)
class AnkiCsvInteropDeviceTest {
    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun seededLexemeContextsAndReviewHistoryBecomeOneStableCsvRowSet() = runBlocking {
        val lexemeId = seedLexeme()
        val lineId = seedTrackAndLine()
        seedOccurrences(lexemeId, lineId)
        seedReviewHistory(lexemeId)
        val stateCountBefore = database.reviewStateDao().states().size
        val eventCountBefore = database.reviewEventDao().events().size

        val source = RoomAnkiCsvExportSource(database.interopExportDao())
        val csv = exportAnkiCsv(source)
        val rows = parseCsv(csv)

        assertEquals(CsvColumn.entries.map { it.header }, rows.first().keys.toList())
        assertEquals(2, rows.size)
        rows.forEach { row ->
            assertEquals(INTEROP_EXPORT_KIND, row["exportKind"])
            assertEquals(STABLE_UUID, row["stableId"])
            assertEquals("linger", row["lemma"])
            assertEquals("linger", row["surface"])
            assertEquals("徘徊", row["baseMeaning"])
        }
        assertEquals("她说 \"stay\", 然后离开\r\n又回来", rows[0]["lyricLine"])
        assertEquals("此处：久久不散", rows[0]["contextualMeaning"])
        assertEquals(LexemeProvenance.GENERATED.storageKey, rows[0]["contextualMeaningProvenance"])
        assertEquals("", rows[1]["contextualMeaning"])
        assertEquals("", rows[1]["contextualMeaningProvenance"])
        assertEquals("KNOW", rows[0]["lastRating"])
        assertEquals("2000", rows[0]["lastReviewedAt"])
        assertEquals("9000", rows[0]["dueAt"])
        assertEquals("2", rows[0]["reviewCount"])
        val events = decodeReviewEvents(rows[0]["reviewEvents"]!!)
        assertEquals(2, events.size)
        assertEquals(listOf(1000L, 2000L), events.map { it.occurredAt })
        assertEquals(listOf("FORGET", "KNOW"), events.map { it.finalRating })
        assertEquals(listOf(null, 320L), events.map { it.responseTimeMs })
        assertTrue(events.all { it.schedulerVersion == "simple-v1" })
        // Exporting must never write to either review table.
        assertEquals(stateCountBefore, database.reviewStateDao().states().size)
        assertEquals(eventCountBefore, database.reviewEventDao().events().size)
    }

    private suspend fun seedLexeme(): Long {
        database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = STABLE_UUID,
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                reading = null,
                baseMeaning = "徘徊",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = NOW,
            ),
        )
        return database.lexemeDao().lexemes().single().lexemeId
    }

    private suspend fun seedTrackAndLine(): Long {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "track-stable-uuid",
                title = "Song A",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fingerprint-a",
                createdAt = NOW,
            ),
        )
        val lineText = "她说 \"stay\", 然后离开\r\n又回来"
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = lineText,
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = lineText,
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        return database.trackDao().observeLyricLines(trackId).first().single().lyricLineId
    }

    private suspend fun seedOccurrences(lexemeId: Long, lineId: Long) {
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = lineId,
                    language = "en",
                    surface = "linger",
                    utf16Start = 0,
                    utf16End = 6,
                    contextualMeaning = "此处：久久不散",
                    provenance = LexemeProvenance.GENERATED.storageKey,
                    createdAt = NOW,
                ),
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = lineId,
                    language = "en",
                    surface = "linger",
                    utf16Start = 12,
                    utf16End = 18,
                    contextualMeaning = "徘徊",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = NOW,
                ),
            ),
        )
    }

    private suspend fun seedReviewHistory(lexemeId: Long) {
        val writer = database.reviewRecordingDao()
        writer.record(
            event = ReviewEventEntity(
                externalUuid = "event-1",
                lexemeId = lexemeId,
                initialRating = "FORGET",
                finalRating = "FORGET",
                wasRerated = false,
                detailOpened = true,
                occurredAt = 1_000L,
                responseTimeMs = null,
                schedulerVersion = "simple-v1",
            ),
            state = ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "FORGET",
                lastReviewedAt = 1_000L,
                dueAt = 4_000L,
                reviewCount = 1,
                updatedAt = 1_000L,
            ),
        )
        writer.record(
            event = ReviewEventEntity(
                externalUuid = "event-2",
                lexemeId = lexemeId,
                initialRating = "FORGET",
                finalRating = "KNOW",
                wasRerated = true,
                detailOpened = true,
                occurredAt = 2_000L,
                responseTimeMs = 320L,
                schedulerVersion = "simple-v1",
            ),
            state = ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "KNOW",
                lastReviewedAt = 2_000L,
                dueAt = 9_000L,
                reviewCount = 2,
                updatedAt = 2_000L,
            ),
        )
    }

    /** Independent CSV reader so the contract is not decoded by its own writer. */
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

    private companion object {
        const val STABLE_UUID = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
        const val NOW = 1_700_000_000_000L
    }
}
