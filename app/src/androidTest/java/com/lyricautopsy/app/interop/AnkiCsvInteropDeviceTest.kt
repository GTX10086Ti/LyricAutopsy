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
import org.junit.Assert.assertFalse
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

    /**
     * Ticket 29: the export projection must carry the original lyric's raw LRC
     * evidence, so a backup/migration consumer can recover the same timed words
     * instead of re-deriving them from the normalized layer alone. The stable
     * order and one-row-per-occurrence contract are unchanged.
     */
    @Test
    fun exportedContextCarriesTheRawLrcEvidenceWithoutDuplicateRows() = runBlocking {
        val lexemeId = seedLexeme()
        val raw = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home"
        val inlineTiming = "12500,12850,13300"
        val lineId = seedTrackAndLine(
            title = "Song LRC",
            lyricText = "go go home",
            rawText = raw,
            rawStartTimeMs = 12_500L,
            rawEndTimeMs = 14_500L,
            startTimeMs = 12_500L,
            endTimeMs = 14_500L,
            inlineTimingMs = inlineTiming,
            timingSource = LyricTimingSource.DERIVED.storageKey,
        )
        // Inserted out of text order on purpose: the projection orders by offset.
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = lineId,
                    language = "en",
                    surface = "go",
                    utf16Start = 3,
                    utf16End = 5,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = lineId,
                    language = "en",
                    surface = "go",
                    utf16Start = 0,
                    utf16End = 2,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )

        val contexts = database.interopExportDao().contexts()

        assertEquals("one row per occurrence, never duplicated", 2, contexts.size)
        assertEquals("the stable ORDER BY is unchanged", listOf(0, 3), contexts.map { it.utf16Start })
        contexts.forEach { context ->
            assertEquals(lexemeId, context.lexemeId)
            assertEquals(lineId, context.lyricLineId)
            assertEquals("the raw source line crosses the export seam", raw, context.lineRawText)
            assertEquals(12_500L, context.lineRawStartMs)
            assertEquals(14_500L, context.lineRawEndMs)
            assertEquals("the import-time inline layer crosses the export seam", inlineTiming, context.lineInlineTimingMs)
            assertEquals(LyricTimingSource.DERIVED.storageKey, context.lineTimingSource)
            assertEquals("go go home", context.lineText)
            assertEquals(12_500L, context.lineStartMs)
            assertEquals(14_500L, context.lineEndMs)
        }
    }

    @Test
    fun songScopedExportKeepsSharedLexemeOnlyInSelectedSongsContext() = runBlocking {
        val sharedLexemeId = seedLexeme()
        val firstLineId = seedTrackAndLine()
        seedOccurrences(sharedLexemeId, firstLineId)
        // Resolve the selected song through the existing database fixture.
        val selectedTrackId = database.trackDao()
            .findByExternalUuid("track-stable-uuid-Song A")!!.trackId

        val otherLineId = seedTrackAndLine(title = "Song B", lyricText = "Only in Song B")
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = sharedLexemeId,
                    lyricLineId = otherLineId,
                    language = "en",
                    surface = "linger",
                    utf16Start = 0,
                    utf16End = 6,
                    contextualMeaning = "只属于另一首歌的语境",
                    provenance = LexemeProvenance.GENERATED.storageKey,
                    createdAt = NOW,
                ),
            ),
        )
        database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "unique-to-song-b",
                language = "en",
                normalizedForm = "depart",
                displayForm = "depart",
                partOfSpeech = "verb",
                ipa = null,
                baseMeaning = null,
                meaningSource = null,
                createdAt = NOW,
            ),
        )
        val otherOnlyLexemeId = database.lexemeDao().lexemes().single { it.normalizedForm == "depart" }.lexemeId
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = otherOnlyLexemeId,
                    lyricLineId = otherLineId,
                    language = "en",
                    surface = "depart",
                    utf16Start = 0,
                    utf16End = 6,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )

        val source = TrackScopedAnkiCsvExportSource(
            RoomAnkiCsvExportSource(database.interopExportDao()),
            selectedTrackId,
        )
        val rows = parseCsv(exportAnkiCsv(source))

        assertEquals(2, rows.size)
        assertTrue(rows.all { it["trackTitle"] == "Song A" })
        assertTrue(rows.all { it["lyricLine"] != "Only in Song B" })
        assertTrue(rows.all { it["contextualMeaning"] != "只属于另一首歌的语境" })
        assertTrue(rows.none { it["lemma"] == "depart" })
        assertTrue(rows.all { it["stableId"] == STABLE_UUID })
    }

    @Test
    fun contextExportFollowsActiveVersionWhileFullBackupKeepsEveryVersion() = runBlocking {
        val lexemeId = seedLexeme()
        val activeLineId = seedTrackAndLine()
        val trackId = requireNotNull(
            database.trackDao().findByExternalUuid("track-stable-uuid-Song A"),
        ).trackId
        seedOccurrences(lexemeId, activeLineId)
        val activeVersion = requireNotNull(
            database.trackLyricStateDao().activeVersionUuid(trackId),
        )
        val inactiveVersion = database.lyricVersionDao().createVersion(
            trackId = trackId,
            displayName = "旧版本",
            fileName = "old.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = NOW + 1L,
        ).versionUuid
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            inactiveVersion,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "Inactive version lyric",
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "Inactive version lyric",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "b-key-1",
                ),
            ),
        )
        val inactiveLineId = database.lexemeDao()
            .lyricLinesForVersion(trackId, inactiveVersion).single().lyricLineId
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = inactiveLineId,
                    language = "en",
                    surface = "oldlinger",
                    utf16Start = 0,
                    utf16End = 9,
                    contextualMeaning = "旧版本语境",
                    provenance = LexemeProvenance.GENERATED.storageKey,
                    createdAt = NOW,
                ),
            ),
        )

        // Active version A is the only context the interop export sees.
        val contexts = database.interopExportDao().contexts()
        assertEquals(2, contexts.size)
        assertTrue(contexts.all { it.lineText == "她说 \"stay\", 然后离开\r\n又回来" })
        assertTrue(contexts.all { it.lyricLineId == activeLineId })
        assertTrue(contexts.all { it.versionUuid == activeVersion })
        assertTrue(contexts.none { it.surface == "oldlinger" })
        val csv = exportAnkiCsv(RoomAnkiCsvExportSource(database.interopExportDao()))
        // csvEscape quotes the cell and doubles its embedded quotes, so compare
        // the decoded lyricLine against the real active original instead of a
        // raw substring of the escaped CSV.
        assertTrue(parseCsv(csv).any { it["lyricLine"] == "她说 \"stay\", 然后离开\r\n又回来" })
        assertFalse(csv.contains("Inactive version lyric"))
        assertFalse(csv.contains("旧版本语境"))

        // Full backup DAOs deliberately keep every version.
        val backup = database.migrationLexemeExportDao().snapshot()
        assertEquals(3, backup.occurrences.size)
        assertTrue(backup.occurrences.any { it.surface == "oldlinger" })

        // Switching the active version moves the export with it, in full.
        assertEquals(1, database.trackLyricStateDao().activate(trackId, activeVersion, inactiveVersion))
        val switched = database.interopExportDao().contexts()
        assertEquals(1, switched.size)
        assertEquals("Inactive version lyric", switched.single().lineText)
        assertEquals("oldlinger", switched.single().surface)
        assertEquals(inactiveVersion, switched.single().versionUuid)
        val switchedCsv = exportAnkiCsv(RoomAnkiCsvExportSource(database.interopExportDao()))
        assertFalse(switchedCsv.contains("她说"))
        assertTrue(switchedCsv.contains("Inactive version lyric"))
        assertTrue(switchedCsv.contains("旧版本语境"))
        assertEquals(3, database.migrationLexemeExportDao().snapshot().occurrences.size)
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

    private suspend fun seedTrackAndLine(
        title: String = "Song A",
        lyricText: String = "她说 \"stay\", 然后离开\r\n又回来",
        rawText: String = lyricText,
        rawStartTimeMs: Long = 1_000L,
        rawEndTimeMs: Long? = null,
        startTimeMs: Long = 1_000L,
        endTimeMs: Long = 2_000L,
        inlineTimingMs: String? = null,
        timingSource: String = LyricTimingSource.DERIVED.storageKey,
    ): Long {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "track-stable-uuid-$title",
                title = title,
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fingerprint-$title",
                createdAt = NOW,
            ),
        )
        val lineText = lyricText
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = rawStartTimeMs,
                    rawEndTimeMs = rawEndTimeMs,
                    rawLineNumber = 1,
                    rawText = rawText,
                    startTimeMs = startTimeMs,
                    endTimeMs = endTimeMs,
                    timingSource = timingSource,
                    normalizedText = lineText,
                    language = "en",
                    inlineTimingMs = inlineTimingMs,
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
