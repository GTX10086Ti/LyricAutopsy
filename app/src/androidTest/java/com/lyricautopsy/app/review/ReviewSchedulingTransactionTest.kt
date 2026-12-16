package com.lyricautopsy.app.review

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T11.7 AC2/AC3/AC4 on real Room: the Review Event and the lexeme's Review State
 * are written by one transaction, so they are either both visible or both absent.
 *
 * AC3 is proved by making the *second* statement of the transaction fail (a
 * temporary trigger aborts any `review_states` insert) and checking that the
 * already-inserted event is rolled back with it. AC4 is proved by recording a
 * judgement for a lexeme that occurs in two different songs' lyric lines: the
 * track/occurrence spread must not multiply the state row.
 */
@RunWith(AndroidJUnit4::class)
class ReviewSchedulingTransactionTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var writer: ReviewEventWriter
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
        writer = ReviewEventWriterImpl(
            dao = database.reviewRecordingDao(),
            schedulePolicy = RecordingPolicy,
            now = { NOW },
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun aConfirmedJudgementWritesEventAndStateTogether() = runBlocking {
        val lexemeId = seedLexeme("linger")

        writer.record(
            ReviewFinalResult(lexemeId, ReviewRating.KNOW, ReviewRating.FUZZY),
            detailOpened = true,
            occurredAt = NOW,
        )

        // AC2: both tables show the same judgement, through separate read paths.
        val event = database.reviewEventDao().eventsForLexeme(lexemeId).single()
        val state = database.reviewStateDao().stateFor(lexemeId)!!
        assertEquals("FUZZY", event.finalRating)
        assertEquals(event.finalRating, state.lastRating)
        assertEquals(event.occurredAt, state.lastReviewedAt)
        assertEquals(NOW + 30L, state.dueAt)
        assertEquals("recording-test-v1", event.schedulerVersion)
        assertEquals(1, state.reviewCount)
    }

    @Test
    fun aReplacedPolicyWritesItsOwnDueTimeAndVersion() = runBlocking {
        val lexemeId = seedLexeme("linger")
        val replacementWriter = ReviewEventWriterImpl(
            dao = database.reviewRecordingDao(),
            schedulePolicy = ReplacementPolicy,
            now = { NOW },
        )

        replacementWriter.record(
            ReviewFinalResult(lexemeId, ReviewRating.KNOW, ReviewRating.FUZZY),
            detailOpened = true,
            occurredAt = NOW,
        )

        // T11.9 on real Room: changing only the injected strategy changes both
        // the durable schedule and the algorithm identity on the event.
        val event = database.reviewEventDao().eventsForLexeme(lexemeId).single()
        val state = database.reviewStateDao().stateFor(lexemeId)!!
        assertEquals("replacement-device-v2", event.schedulerVersion)
        assertEquals(NOW + 60L, state.dueAt)
        assertEquals(event.occurredAt, state.lastReviewedAt)
    }

    @Test
    fun aFailingStateWriteRollsBackTheEventInsteadOfLeavingHalfAJudgement() = runBlocking {
        val lexemeId = seedLexeme("linger")
        val result = ReviewFinalResult(lexemeId, ReviewRating.KNOW, ReviewRating.KNOW)
        // A real judgement first, so the rollback has something to leave intact.
        writer.record(result, detailOpened = true, occurredAt = NOW - 1_000L)

        val eventsBefore = database.reviewEventDao().count()
        val stateBefore = database.reviewStateDao().stateFor(lexemeId)!!

        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_state_write BEFORE INSERT ON `review_states` " +
                "BEGIN SELECT RAISE(ABORT, 'state write refused'); END",
        )
        try {
            writer.record(result, detailOpened = true, occurredAt = NOW)
            fail("A failing state write must surface to the caller, not be swallowed.")
        } catch (expected: Exception) {
            // The writer never hides a failed write; the app turns it into the
            // "not recorded" notice at the call site.
            assertTrue(expected.message?.contains("state write refused") == true)
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_state_write")
        }

        // AC3: the event appended inside the same transaction is gone again, and
        // the earlier state is byte-for-byte what it was.
        assertEquals(eventsBefore, database.reviewEventDao().count())
        assertEquals(stateBefore, database.reviewStateDao().stateFor(lexemeId))

        // The database is still usable: dropping the trigger makes the same write
        // succeed, proving the rollback did not poison the connection.
        writer.record(result, detailOpened = true, occurredAt = NOW + 1_000L)
        assertEquals(eventsBefore + 1, database.reviewEventDao().count())
        assertEquals(2, database.reviewStateDao().stateFor(lexemeId)!!.reviewCount)
    }

    @Test
    fun aLexemeInTwoSongsStillHasExactlyOneState() = runBlocking {
        // The same head form extracted from two different tracks: two
        // occurrences, two lyric lines, one lexeme.
        val lexemeId = seedLexemeInTwoSongs("linger")

        writer.record(
            ReviewFinalResult(lexemeId, ReviewRating.KNOW, ReviewRating.KNOW),
            detailOpened = true,
            occurredAt = NOW,
        )
        writer.record(
            ReviewFinalResult(lexemeId, ReviewRating.FUZZY, ReviewRating.FUZZY),
            detailOpened = true,
            occurredAt = NOW + 1_000L,
        )

        // AC4: two occurrences and two events, but one state row keyed by lexeme.
        assertEquals(2, lexemeDao.occurrences().size)
        assertEquals(2, database.reviewEventDao().eventsForLexeme(lexemeId).size)
        assertEquals(1, database.reviewStateDao().count())
        val state = database.reviewStateDao().stateFor(lexemeId)!!
        assertEquals(2, state.reviewCount)
        assertEquals("FUZZY", state.lastRating)
        assertEquals(NOW + 1_000L + 30L, state.dueAt)
        assertEquals(listOf(lexemeId), database.reviewStateDao().states().map { it.lexemeId })
    }

    @Test
    fun aPolicyFailureWritesNothing() = runBlocking {
        val lexemeId = seedLexeme("linger")
        // The policy is asked for the due time *before* the transaction opens, so
        // a policy that throws must leave the database exactly as it was — not an
        // event without a state, and not a state with a made-up due time.
        val throwingWriter = ReviewEventWriterImpl(
            dao = database.reviewRecordingDao(),
            schedulePolicy = object : ReviewSchedulePolicy {
                override val version: String = "throwing-test-v1"

                override fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision =
                    error("policy unavailable")
            },
            now = { NOW },
        )

        val thrown = runCatching {
            throwingWriter.record(
                ReviewFinalResult(lexemeId, ReviewRating.KNOW, ReviewRating.KNOW),
                detailOpened = true,
                occurredAt = NOW,
            )
        }.exceptionOrNull()

        // The writer never swallows it: the caller turns it into the "not
        // recorded" notice.
        assertTrue(thrown is IllegalStateException)
        assertEquals(0, database.reviewEventDao().count())
        assertEquals(0, database.reviewStateDao().count())
    }

    @Test
    fun aStateThatBelongsToAnotherLexemeIsRejectedBeforeAnythingIsWritten() = runBlocking {
        val first = seedLexeme("linger")
        val second = seedLexeme("memory")

        val thrown = runCatching {
            database.reviewRecordingDao().record(
                event = ReviewEventEntity(
                    externalUuid = java.util.UUID.randomUUID().toString(),
                    lexemeId = first,
                    initialRating = "KNOW",
                    finalRating = "KNOW",
                    wasRerated = false,
                    detailOpened = true,
                    occurredAt = NOW,
                    schedulerVersion = "recording-test-v1",
                ),
                state = ReviewStateEntity(
                    lexemeId = second,
                    lastRating = "KNOW",
                    lastReviewedAt = NOW,
                    dueAt = NOW + 1L,
                    reviewCount = 0,
                    updatedAt = NOW,
                ),
            )
        }.exceptionOrNull()

        assertTrue(thrown is IllegalArgumentException)
        assertEquals(0, database.reviewEventDao().count())
        assertEquals(0, database.reviewStateDao().count())
    }

    // --- fixtures -----------------------------------------------------------

    /** Deterministic policy: the tests must not depend on the real intervals. */
    private object RecordingPolicy : ReviewSchedulePolicy {
        override val version: String = "recording-test-v1"

        override fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision =
            ReviewScheduleDecision(
                dueAt = request.reviewedAt + when (request.rating) {
                    ReviewRating.KNOW -> 70L
                    ReviewRating.FUZZY -> 30L
                    ReviewRating.FORGET -> 10L
                },
                version = version,
            )
    }

    /** A different strategy with a different interval and version. */
    private object ReplacementPolicy : ReviewSchedulePolicy {
        override val version: String = "replacement-device-v2"

        override fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision =
            ReviewScheduleDecision(request.reviewedAt + 60L, version)
    }

    /** One lexeme, one occurrence, one track around it. */
    private suspend fun seedLexeme(form: String): Long =
        seedLexemeInTwoSongs(form, songs = 1)

    private suspend fun seedLexemeInTwoSongs(form: String, songs: Int = 2): Long {
        repeat(songs) { index ->
            val trackId = trackDao.insertTrack(
                TrackEntity(
                    externalUuid = "track-$form-$index-${System.nanoTime()}",
                    title = "Song $index",
                    artist = null,
                    durationMs = null,
                    primaryLanguage = "en",
                    sourceFingerprint = "fingerprint-$form-$index-${System.nanoTime()}",
                    createdAt = NOW,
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
                        rawText = "Every $form in the dark.",
                        startTimeMs = 1_000L,
                        endTimeMs = 2_000L,
                        timingSource = LyricTimingSource.DERIVED.storageKey,
                        normalizedText = "Every $form in the dark.",
                        language = "en",
                        inlineTimingMs = null,
                        validityState = LyricLineValidityState.VALID.storageKey,
                    ),
                ),
            )
            val activeLine = trackDao.observeLyricLines(trackId).first().single()
            val lineId = activeLine.lyricLineId
            lexemeDao.upsertLexemesForVersion(
                trackId,
                activeLine.versionUuid,
                listOf(
                    LexemeWrite(
                        lexeme = LexemeEntity(
                            externalUuid = "lexeme-$form-${System.nanoTime()}",
                            language = "en",
                            normalizedForm = form,
                            displayForm = form,
                            partOfSpeech = "verb",
                            ipa = null,
                            baseMeaning = "萦绕",
                            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                            createdAt = NOW,
                        ),
                        occurrences = listOf(
                            OccurrenceEntity(
                                lexemeId = 0L,
                                lyricLineId = lineId,
                                language = "en",
                                surface = form,
                                utf16Start = 6,
                                utf16End = 6 + form.length,
                                contextualMeaning = null,
                                provenance = null,
                                createdAt = NOW,
                            ),
                        ),
                    ),
                ),
            )
        }
        val lexeme = lexemeDao.lexemes().single { it.normalizedForm == form }
        assertNotEquals(0L, lexeme.lexemeId)
        return lexeme.lexemeId
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
