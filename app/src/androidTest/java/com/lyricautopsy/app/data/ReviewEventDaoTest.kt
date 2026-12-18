package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.room.Update
import androidx.room.Delete
import androidx.room.Insert
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * T11.6 persistence contract for the append-only review history.
 *
 * AC1–AC3 at the row level (lexeme, both ratings, rerating/detail flags,
 * timestamp all stored), AC4 by structure: completing the same lexeme twice
 * leaves two rows and the first one is field-for-field unchanged, while the DAO
 * itself exposes no update or delete.
 */
@RunWith(AndroidJUnit4::class)
class ReviewEventDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var dao: ReviewEventDao
    private lateinit var recordingDao: ReviewRecordingDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.reviewEventDao()
        recordingDao = database.reviewRecordingDao()
        lexemeDao = database.lexemeDao()
        trackDao = database.trackDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun twoConfirmationsOfOneLexemeAreBothKeptInOrderWithAllFields() = runBlocking {
        val lexemeId = seedLexeme("linger")

        recordingDao.insertEvent(event(lexemeId, "FUZZY", "FORGET", wasRerated = true, occurredAt = 200L))
        recordingDao.insertEvent(event(lexemeId, "KNOW", "KNOW", wasRerated = false, occurredAt = 100L))

        // AC4: two rows, not one overwritten row.
        assertEquals(2, dao.count())
        val stored = dao.eventsForLexeme(lexemeId)
        assertEquals(2, stored.size)
        // Ordered by occurredAt even though the rows were written in the other order.
        assertEquals(listOf(100L, 200L), stored.map { it.occurredAt })
        val second = stored.last()
        assertEquals(lexemeId, second.lexemeId)
        assertEquals("FUZZY", second.initialRating)
        assertEquals("FORGET", second.finalRating)
        assertTrue(second.wasRerated)
        assertTrue(second.detailOpened)
        // AC1 line read back by lexeme: rating + timestamp + a stable identity.
        assertEquals(lexemeId, stored.first().lexemeId)
        assertEquals("KNOW", stored.first().finalRating)
        assertEquals(UUID.fromString(second.externalUuid).toString(), second.externalUuid)
    }

    @Test
    fun theWholeHistoryIsReadableAndThePerLexemeReadMatchesIt() = runBlocking {
        val linger = seedLexeme("linger")
        val memory = seedLexeme("memory")
        recordingDao.insertEvent(event(linger, "KNOW", "KNOW", false, 10L))
        recordingDao.insertEvent(event(memory, "FUZZY", "FUZZY", false, 20L))
        recordingDao.insertEvent(event(linger, "FORGET", "FORGET", false, 30L))

        assertEquals(3, dao.events().size)
        assertEquals(listOf(10L, 30L), dao.eventsForLexeme(linger).map { it.occurredAt })
    }

    @Test
    fun theDaoProvidesNoWayToUpdateOrDeleteAnEvent() {
        val methods = ReviewEventDao::class.java.declaredMethods

        // Structural AC4: neither a room @Update nor a @Delete method exists on
        // the seam at all, and since T11.7 not even an @Insert: writing an event
        // only happens through `ReviewRecordingDao.record`, which also updates
        // the lexeme's Review State in the same transaction. Behavioural evidence
        // (two rows for one lexeme, the older row unchanged) lives in the first
        // test; no reflection over method names, which would false-alarm when a
        // read method is added.
        assertTrue(
            methods.none { it.isAnnotationPresent(Update::class.java) },
        )
        assertTrue(
            methods.none { it.isAnnotationPresent(Delete::class.java) },
        )
        assertTrue(
            methods.none { it.isAnnotationPresent(Insert::class.java) },
        )
    }

    @Test
    fun deletingALexemeCascadesToItsEventsOnly() = runBlocking {
        val linger = seedLexeme("linger")
        val memory = seedLexeme("memory")
        recordingDao.insertEvent(event(linger, "KNOW", "KNOW", false, 1L))
        recordingDao.insertEvent(event(memory, "FORGET", "FORGET", false, 2L))

        database.openHelper.writableDatabase.execSQL("DELETE FROM lexemes WHERE id = $linger")

        assertEquals(0, dao.eventsForLexeme(linger).size)
        assertEquals(1, dao.eventsForLexeme(memory).size)
        assertEquals(1, dao.count())
    }

    // --- fixtures -----------------------------------------------------------

    private fun event(
        lexemeId: Long,
        initial: String,
        final: String,
        wasRerated: Boolean,
        occurredAt: Long,
    ): ReviewEventEntity = ReviewEventEntity(
        externalUuid = UUID.randomUUID().toString(),
        lexemeId = lexemeId,
        initialRating = initial,
        finalRating = final,
        wasRerated = wasRerated,
        detailOpened = true,
        occurredAt = occurredAt,
        schedulerVersion = "test-v9",
    )

    /** A lexeme row behind the foreign key; text and timing are irrelevant here. */
    private suspend fun seedLexeme(form: String): Long {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "track-${System.nanoTime()}",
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
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = form,
                    startTimeMs = 1_000L,
                    endTimeMs = 2_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = form,
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        val insertedLineId = trackDao.observeLyricLines(trackId).first().single().lyricLineId
        val activeLine = trackDao.observeLyricLines(trackId).first().single()
        lexemeDao.upsertLexemesForVersion(
            trackId,
            activeLine.versionUuid,
            listOf(
                LexemeWrite(
                    lexeme = LexemeEntity(
                        externalUuid = "lexeme-${System.nanoTime()}",
                        language = "en",
                        normalizedForm = form,
                        displayForm = form,
                        partOfSpeech = "verb",
                        ipa = null,
                        baseMeaning = "逗留；萦绕不去",
                        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                        createdAt = 1_700_000_000_000L,
                    ),
                    occurrences = listOf(
                        OccurrenceEntity(
                            lexemeId = 0L,
                            lyricLineId = insertedLineId,
                            language = "en",
                            surface = form,
                            utf16Start = 0,
                            utf16End = form.length,
                            contextualMeaning = null,
                            provenance = null,
                            createdAt = 1_700_000_000_000L,
                        ),
                    ),
                ),
            ),
        )
        return lexemeDao.lexemes().first { it.normalizedForm == form }.lexemeId
    }
}
