package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Persistence contract for lexemes and occurrences: one lexeme per head form,
 * one occurrence per (lexeme, line, offset), flat read projections.
 */
@RunWith(AndroidJUnit4::class)
class LexemeDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        lexemeDao = database.lexemeDao()
        trackDao = database.trackDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun repeatedExtractionAcrossLinesKeepsOneLexemeButBothOccurrences() = runBlocking {
        val lines = seedTrackWithLines(
            listOf("Let the last note linger after you are gone.", "I still linger in the silence."),
        )

        val first = lexemeDao.upsertLexemesForVersion(
            lines[0].trackId,
            lines[0].versionUuid,
            listOf(write("linger", lines.map { it.lyricLineId })),
        )
        // A second run (new UUID, same head form) must not duplicate anything.
        val second = lexemeDao.upsertLexemesForVersion(
            lines[0].trackId,
            lines[0].versionUuid,
            listOf(write("linger", lines.map { it.lyricLineId })),
        )

        assertEquals(2, (first as LexemeWriteOutcome.Written).newOccurrences)
        assertEquals(0, (second as LexemeWriteOutcome.Written).newOccurrences)
        assertEquals(1, lexemeDao.lexemes().size)
        assertEquals(2, lexemeDao.occurrences().size)

        val firstLineLexemes = lexemeDao.observeLineLexemes(lines.first().lyricLineId).first()
        assertEquals(1, firstLineLexemes.size)
        val projected = firstLineLexemes.single()
        assertEquals("linger", projected.normalizedForm)
        assertEquals("linger", projected.displayForm)
        assertEquals("/ˈlɪŋɡər/", projected.ipa)
        assertEquals("verb", projected.partOfSpeech)
        assertEquals("en", projected.language)
        assertEquals(lines.first().lineOrder, projected.lineOrder)
        // The base meaning comes from the lexeme; a per-line sense does not exist
        // yet, so neither occurrence field claims one.
        assertEquals("逗留；萦绕不去", projected.baseMeaning)
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, projected.meaningSource)
        assertNull(projected.contextualMeaning)
        assertNull(projected.provenance)
        assertTrue(projected.occurrenceId > 0L)
        // The card context travels with the projection: no second query per card.
        assertEquals(lines.first().normalizedText, projected.lineText)
        assertEquals(lines.first().startTimeMs, projected.lineStartMs)
        assertEquals(lines.first().endTimeMs, projected.lineEndMs)
    }

    /**
     * The lexeme card shows the original line and clips the same range playback
     * uses, so the projection must carry the *normalized* layer, never the raw
     * LRC stamp or the raw text.
     */
    @Test
    fun projectionCarriesTheNormalizedLineTextAndRange() = runBlocking {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-normalized-${System.nanoTime()}",
                title = "Midnight Static",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fingerprint-${System.nanoTime()}",
                createdAt = 1_700_000_000_000L,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 900L,
                    rawEndTimeMs = 2_900L,
                    rawLineNumber = 1,
                    rawText = "[00:00.90]Every memory seems to linger",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.RAW.storageKey,
                    normalizedText = "Every memory seems to linger",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        val line = trackDao.observeLyricLines(trackId).first().single()
        lexemeDao.upsertLexemesForVersion(
            trackId,
            line.versionUuid,
            listOf(write("linger", listOf(line.lyricLineId), offsets = listOf(22 to 28))),
        )

        val projected = lexemeDao.observeTrackLexemes(trackId).first().single()

        assertEquals("Every memory seems to linger", projected.lineText)
        assertEquals(1_000L, projected.lineStartMs)
        assertEquals(3_000L, projected.lineEndMs)
        assertEquals(
            "linger",
            projected.lineText.substring(projected.utf16Start, projected.utf16End),
        )
    }

    @Test
    fun sameOffsetInSameLineIsOneOccurrence() = runBlocking {
        val line = seedTrackWithLines(listOf("Linger, linger")).single()
        val lexeme = lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(write("linger", listOf(line.lyricLineId), offsets = listOf(0 to 6, 0 to 6))),
        )

        assertEquals(1, (lexeme as LexemeWriteOutcome.Written).newOccurrences)
        assertEquals(1, lexemeDao.occurrencesForLine(line.lyricLineId).size)
    }

    @Test
    fun trackProjectionIsFlatAndOrderedByLineThenOffset() = runBlocking {
        val lines = seedTrackWithLines(listOf("Linger now", "Still linger"))
        lexemeDao.upsertLexemesForVersion(
            lines[0].trackId,
            lines[0].versionUuid,
            listOf(
                write("linger", listOf(lines[0].lyricLineId), offsets = listOf(0 to 6)),
                write("still", listOf(lines[1].lyricLineId), offsets = listOf(0 to 5)),
                write("linger", listOf(lines[1].lyricLineId), offsets = listOf(6 to 12)),
            ),
        )

        val trackLexemes = lexemeDao.observeTrackLexemes(lines[0].trackId).first()

        assertEquals(listOf(1, 2, 2), trackLexemes.map { it.lineOrder })
        assertEquals(
            listOf("linger", "still", "linger"),
            trackLexemes.map { it.normalizedForm },
        )
        assertEquals(2, lexemeDao.lexemes().size)
    }

    @Test
    fun deletingLyricLineCascadesOccurrencesButKeepsLexeme() = runBlocking {
        val line = seedTrackWithLines(listOf("Linger here")).single()
        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(write("linger", listOf(line.lyricLineId))),
        )

        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM `lyric_lines` WHERE `id` = ${line.lyricLineId}",
        )

        assertTrue(lexemeDao.occurrences().isEmpty())
        // The lexeme itself is a review unit and survives its context.
        assertEquals(1, lexemeDao.lexemes().size)
        assertNull(lexemeDao.findLexeme("en", "missing"))
        assertNotNull(lexemeDao.findLexeme("en", "linger"))
    }

    @Test
    fun repeatedUpsertRefreshesDictionaryFieldsButKeepsLexemeIdentity() = runBlocking {
        val line = seedTrackWithLines(listOf("Linger here")).single()
        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(
                write(
                    "linger",
                    listOf(line.lyricLineId),
                    ipa = "/old/",
                    baseMeaning = "旧释义",
                ),
            ),
        )
        val stored = lexemeDao.findLexeme("en", "linger")!!

        // A pack upgrade re-extracts the same head form with corrected data.
        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(
                write(
                    "linger",
                    listOf(line.lyricLineId),
                    displayForm = "Linger",
                    partOfSpeech = "adjective",
                    ipa = "/ˈnjuː/",
                    baseMeaning = "新释义",
                ),
            ),
        )

        val refreshed = lexemeDao.findLexeme("en", "linger")!!
        assertEquals(stored.lexemeId, refreshed.lexemeId)
        // Identity and history survive a dictionary refresh.
        assertEquals(stored.externalUuid, refreshed.externalUuid)
        assertEquals(stored.createdAt, refreshed.createdAt)
        assertEquals("Linger", refreshed.displayForm)
        assertEquals("adjective", refreshed.partOfSpeech)
        assertEquals("/ˈnjuː/", refreshed.ipa)
        assertEquals("新释义", refreshed.baseMeaning)
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, refreshed.meaningSource)
        assertEquals(1, lexemeDao.lexemes().size)
        assertEquals(1, lexemeDao.occurrences().size)
    }

    @Test
    fun duplicateHeadFormInsertIsIgnoredInsteadOfThrowing() = runBlocking {
        val first = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-first",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                baseMeaning = "逗留；萦绕不去",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
            ),
        )
        // A second writer with its own UUID must be ignored, not crash the run.
        val second = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-second",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                baseMeaning = "逗留；萦绕不去",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_100_000L,
            ),
        )

        assertTrue(first > 0L)
        assertEquals(-1L, second)
        assertEquals(1, lexemeDao.lexemes().size)
    }

    @Test
    fun concurrentUpsertsOfTheSameHeadFormDoNotThrow() = runBlocking {
        val line = seedTrackWithLines(listOf("Linger here")).single()

        val inserted = coroutineScope {
            List(4) {
                async(Dispatchers.IO) {
                    lexemeDao.upsertLexemesForVersion(
                        line.trackId,
                        line.versionUuid,
                        listOf(write("linger", listOf(line.lyricLineId))),
                    )
                }
            }.awaitAll()
        }

        assertEquals(
            1,
            inserted.sumOf { (it as LexemeWriteOutcome.Written).newOccurrences },
        )
        assertEquals(1, lexemeDao.lexemes().size)
        assertEquals(1, lexemeDao.occurrences().size)
    }

    @Test
    fun japaneseLexemeKeepsItsReadingInTheProjection() = runBlocking {
        val line = seedTrackWithLines(listOf("昨日の約束が胸に残っている。")).single()

        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(
                write(
                    "残る",
                    listOf(line.lyricLineId),
                    offsets = listOf(8 to 13),
                    language = "ja",
                    displayForm = "残っている",
                    partOfSpeech = "五段動詞",
                    ipa = null,
                    reading = "のこる",
                    baseMeaning = "留下；残留",
                ),
            ),
        )

        val projected = lexemeDao.observeLineLexemes(line.lyricLineId).first().single()
        assertEquals("ja", projected.language)
        assertEquals("残る", projected.normalizedForm)
        assertEquals("残っている", projected.displayForm)
        assertEquals("のこる", projected.reading)
        // Japanese rows never borrow the English pronunciation field.
        assertNull(projected.ipa)
        assertEquals(8, projected.utf16Start)
        assertEquals(13, projected.utf16End)
        // The line-lexeme projection also carries the line itself.
        assertEquals("昨日の約束が胸に残っている。", projected.lineText)
        assertEquals(
            "残っている",
            line.normalizedText.substring(projected.utf16Start, projected.utf16End),
        )
    }

    /**
     * AC4: `(language, normalizedForm)` is the identity, so a head form that
     * happens to be spelled the same in two languages stays two review units.
     */
    @Test
    fun sameNormalizedFormInTwoLanguagesIsTwoLexemes() = runBlocking {
        val englishId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-homograph-en",
                language = "en",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "noun",
                ipa = "/test/",
                baseMeaning = "英语条目",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
            ),
        )
        val japaneseId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-homograph-ja",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "五段動詞",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下；残留",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
            ),
        )

        assertTrue(englishId > 0L)
        assertTrue(japaneseId > 0L)
        assertTrue(englishId != japaneseId)
        assertEquals(2, lexemeDao.lexemes().size)
        assertEquals("のこる", lexemeDao.findLexeme("ja", "残る")!!.reading)
        assertNull(lexemeDao.findLexeme("en", "残る")!!.reading)
        // The unique index still rejects a duplicate inside one language.
        assertEquals(
            -1L,
            lexemeDao.insertLexeme(
                LexemeEntity(
                    externalUuid = "uuid-homograph-ja-2",
                    language = "ja",
                    normalizedForm = "残る",
                    displayForm = "残る",
                    partOfSpeech = "五段動詞",
                    ipa = null,
                    reading = "のこる",
                    baseMeaning = "留下；残留",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1_700_000_100_000L,
                ),
            ),
        )
        assertEquals(2, lexemeDao.lexemes().size)
    }

    @Test
    fun twoPeersReturnOnlyTheDesignatedDefaultAndMissingDefaultFails() = runBlocking {
        val line = seedTrackWithLines(listOf("Linger here")).single()
        lexemeDao.upsertLexemesForVersion(
            line.trackId,
            line.versionUuid,
            listOf(write("linger", listOf(line.lyricLineId))),
        )
        val default = requireNotNull(lexemeDao.findLexeme("en", "linger"))
        assertEquals(1, default.recognitionDefault)

        val peerId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-peer",
                language = "en",
                normalizedForm = "linger",
                displayForm = "Linger",
                partOfSpeech = "noun",
                ipa = null,
                baseMeaning = "peer meaning",
                meaningSource = null,
                createdAt = 2L,
                recognitionDefault = null,
            ),
        )
        assertTrue(peerId > 0L)
        // Only the designated default is returned; the peer never wins by row order.
        assertEquals(default.lexemeId, lexemeDao.findLexeme("en", "linger")!!.lexemeId)
        assertEquals(2, lexemeDao.lexemesForHeadword("en", "linger").size)
        assertTrue(lexemeDao.recognitionDefaultViolations().isEmpty())

        database.openHelper.writableDatabase.execSQL(
            "UPDATE lexemes SET recognitionDefault = NULL WHERE id = ${default.lexemeId}",
        )
        assertEquals(1, lexemeDao.recognitionDefaultViolations().size)
        val failure = runCatching { lexemeDao.findLexeme("en", "linger") }.exceptionOrNull()
        assertTrue("missing default must fail: $failure", failure is IllegalStateException)
        val invariantFailure = runCatching { lexemeDao.checkRecognitionDefaultInvariant() }
            .exceptionOrNull()
        assertTrue(invariantFailure is IllegalStateException)

        // Writing the invalid marker 0 is rejected, never stored.
        val zeroFailure = runCatching {
            lexemeDao.insertLexeme(
                LexemeEntity(
                    externalUuid = "uuid-zero",
                    language = "en",
                    normalizedForm = "zero",
                    displayForm = "zero",
                    partOfSpeech = null,
                    ipa = null,
                    baseMeaning = null,
                    meaningSource = null,
                    createdAt = 3L,
                    recognitionDefault = 0,
                ),
            )
        }.exceptionOrNull()
        assertTrue(zeroFailure is IllegalArgumentException)
        assertNull(lexemeDao.findLexeme("en", "zero"))
    }

    @Test
    fun newSameRangeOccurrenceIsRejectedEvenForDifferentLexemeAndLegacySpansStayProtected() =
        runBlocking {
            val line = seedTrackWithLines(listOf("Linger, linger")).single()
            lexemeDao.upsertLexemesForVersion(
                line.trackId,
                line.versionUuid,
                listOf(write("linger", listOf(line.lyricLineId), offsets = listOf(0 to 6))),
            )
            val peerId = lexemeDao.insertLexeme(
                LexemeEntity(
                    externalUuid = "uuid-other",
                    language = "en",
                    normalizedForm = "linger",
                    displayForm = "Linger",
                    partOfSpeech = "noun",
                    ipa = null,
                    baseMeaning = null,
                    meaningSource = null,
                    createdAt = 2L,
                    recognitionDefault = null,
                ),
            )
            val colliding = lexemeDao.insertOccurrences(
                listOf(
                    OccurrenceEntity(
                        lexemeId = peerId,
                        lyricLineId = line.lyricLineId,
                        language = "en",
                        surface = "Linger",
                        utf16Start = 0,
                        utf16End = 6,
                        contextualMeaning = null,
                        provenance = null,
                        createdAt = 2L,
                    ),
                ),
            )
            assertEquals(listOf(-1L), colliding)
            assertEquals(1, lexemeDao.occurrences().size)

            val accepted = lexemeDao.insertOccurrences(
                listOf(
                    OccurrenceEntity(
                        lexemeId = peerId,
                        lyricLineId = line.lyricLineId,
                        language = "en",
                        surface = "linger",
                        utf16Start = 8,
                        utf16End = 14,
                        contextualMeaning = null,
                        provenance = null,
                        createdAt = 2L,
                    ),
                ),
            )
            assertTrue(accepted.single() > 0L)

            // A legacy collision row protects its whole span from ordinary writes.
            val original = lexemeDao.occurrences().first()
            database.openHelper.writableDatabase.execSQL(
                "UPDATE occurrences SET legacySpanSlot = 99 WHERE id = ${original.occurrenceId}",
            )
            assertEquals(
                listOf(-1L),
                lexemeDao.insertOccurrences(
                    listOf(
                        OccurrenceEntity(
                            lexemeId = peerId,
                            lyricLineId = line.lyricLineId,
                            language = "en",
                            surface = "Linger",
                            utf16Start = original.utf16Start,
                            utf16End = original.utf16End,
                            contextualMeaning = null,
                            provenance = null,
                            createdAt = 3L,
                        ),
                    ),
                ),
            )
            val slotFailure = runCatching {
                lexemeDao.insertOccurrences(
                    listOf(
                        OccurrenceEntity(
                            lexemeId = peerId,
                            lyricLineId = line.lyricLineId,
                            language = "en",
                            surface = "linger",
                            utf16Start = 8,
                            utf16End = 14,
                            contextualMeaning = null,
                            provenance = null,
                            createdAt = 3L,
                            legacySpanSlot = 7L,
                        ),
                    ),
                )
            }.exceptionOrNull()
            assertTrue(slotFailure is IllegalArgumentException)
        }

    private fun write(
        normalizedForm: String,
        lyricLineIds: List<Long>,
        offsets: List<Pair<Int, Int>> = lyricLineIds.map { 0 to 6 },
        uuid: String = "lexeme-$normalizedForm-${System.nanoTime()}",
        language: String = "en",
        displayForm: String = normalizedForm,
        partOfSpeech: String? = "verb",
        ipa: String? = "/ˈlɪŋɡər/",
        reading: String? = null,
        baseMeaning: String? = "逗留；萦绕不去",
    ): LexemeWrite = LexemeWrite(
        lexeme = LexemeEntity(
            externalUuid = uuid,
            language = language,
            normalizedForm = normalizedForm,
            displayForm = displayForm,
            partOfSpeech = partOfSpeech,
            ipa = ipa,
            reading = reading,
            baseMeaning = baseMeaning,
            meaningSource = if (baseMeaning != null) {
                LexemeProvenance.DICTIONARY.storageKey
            } else {
                null
            },
            createdAt = 1_700_000_000_000L,
        ),
        occurrences = lyricLineIds.mapIndexed { index, lineId ->
            val (start, end) = offsets[index]
            OccurrenceEntity(
                lexemeId = 0L,
                lyricLineId = lineId,
                language = language,
                surface = normalizedForm,
                utf16Start = start,
                utf16End = end,
                // The extraction pass knows no per-line sense yet.
                contextualMeaning = null,
                provenance = null,
                createdAt = 1_700_000_000_000L,
            )
        },
    )

    private suspend fun seedTrackWithLines(texts: List<String>): List<LyricLineEntity> {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-${System.nanoTime()}",
                title = "Midnight Static",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "fingerprint-${System.nanoTime()}",
                createdAt = 1_700_000_000_000L,
            ),
        )
        trackDao.insertLyricLines(
            texts.mapIndexed { index, text ->
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = index + 1,
                    rawStartTimeMs = 1_000L * (index + 1),
                    rawEndTimeMs = null,
                    rawLineNumber = index + 1,
                    rawText = text,
                    startTimeMs = 1_000L * (index + 1),
                    endTimeMs = 1_000L * (index + 2),
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                )
            },
        )
        return trackDao.observeLyricLines(trackId).first()
    }
}
