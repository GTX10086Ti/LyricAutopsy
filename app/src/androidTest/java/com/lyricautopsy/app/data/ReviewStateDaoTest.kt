package com.lyricautopsy.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T11.7 persistence contract for the current scheduling value.
 *
 * AC1 is structural and behavioural here: `lexemeId` is the primary key, so a
 * second write for the same lexeme updates the same row, and the recording
 * transaction keeps `reviewCount` growing on that row. The due/new counting that
 * the review home renders is asserted against the same in-memory database, so
 * "due" can be checked on both sides of the boundary (past vs. future `dueAt`)
 * and "new" is proved to mean "no state row yet".
 */
@RunWith(AndroidJUnit4::class)
class ReviewStateDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var stateDao: ReviewStateDao
    private lateinit var recordingDao: ReviewRecordingDao
    private lateinit var lexemeDao: LexemeDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        stateDao = database.reviewStateDao()
        recordingDao = database.reviewRecordingDao()
        lexemeDao = database.lexemeDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun upsertingTwiceKeepsOneRowAndTheLaterValues() = runBlocking {
        val lexemeId = seedLexeme("linger", "en")

        stateDao.upsertState(state(lexemeId, "FUZZY", dueAt = 300L, reviewCount = 1))
        stateDao.upsertState(state(lexemeId, "KNOW", dueAt = 900L, reviewCount = 1))

        // AC1: one lexeme, one row — REPLACE on the lexemeId primary key.
        assertEquals(1, stateDao.count())
        val stored = stateDao.stateFor(lexemeId)!!
        assertEquals("KNOW", stored.lastRating)
        assertEquals(900L, stored.dueAt)
    }

    @Test
    fun recordingTheSameLexemeTwiceGrowsTheCountOnTheSameRow() = runBlocking {
        val lexemeId = seedLexeme("linger", "en")

        recordJudgement(lexemeId, "FUZZY", occurredAt = 100L)
        recordJudgement(lexemeId, "FORGET", occurredAt = 200L)

        // AC1: events accumulate, the state row does not.
        assertEquals(2, database.reviewEventDao().count())
        assertEquals(1, stateDao.count())
        val stored = stateDao.stateFor(lexemeId)!!
        assertEquals(2, stored.reviewCount)
        assertEquals("FORGET", stored.lastRating)
        assertEquals(200L, stored.lastReviewedAt)
    }

    @Test
    fun aNeverReviewedLexemeHasNoState() = runBlocking {
        val reviewed = seedLexeme("linger", "en")
        val untouched = seedLexeme("memory", "en")
        recordJudgement(reviewed, "KNOW", occurredAt = 100L)

        assertNull(stateDao.stateFor(untouched))
        assertEquals(listOf(reviewed), stateDao.states().map { it.lexemeId })
    }

    @Test
    fun deletingALexemeCascadesToItsStateOnly() = runBlocking {
        val linger = seedLexeme("linger", "en")
        val memory = seedLexeme("memory", "en")
        recordJudgement(linger, "KNOW", occurredAt = 100L)
        recordJudgement(memory, "FORGET", occurredAt = 200L)

        database.openHelper.writableDatabase.execSQL("DELETE FROM lexemes WHERE id = $linger")

        // The state and the event history of the deleted lexeme both go; the
        // other lexeme keeps both of its rows.
        assertNull(stateDao.stateFor(linger))
        assertEquals(listOf(memory), stateDao.states().map { it.lexemeId })
        assertEquals(1, database.reviewEventDao().count())
        assertEquals(0, database.reviewEventDao().eventsForLexeme(linger).size)
    }

    @Test
    fun dueAndNewCountsSplitAtTheNowBoundaryPerLanguage() = runBlocking {
        val now = 1_700_000_000_000L
        // English: one due in the past, one due exactly now, one still future,
        // one never reviewed.
        val pastDue = seedLexeme("linger", "en")
        val dueNow = seedLexeme("apple", "en")
        val future = seedLexeme("memory", "en")
        seedLexeme("bright", "en")
        // Japanese: one due, so the two languages are counted independently.
        val jaDue = seedLexeme("残る", "ja")

        stateDao.upsertState(state(pastDue, "FORGET", dueAt = now - 1, reviewCount = 1))
        stateDao.upsertState(state(dueNow, "FUZZY", dueAt = now, reviewCount = 1))
        stateDao.upsertState(state(future, "KNOW", dueAt = now + 1, reviewCount = 1))
        stateDao.upsertState(state(jaDue, "FORGET", dueAt = now - 60_000, reviewCount = 2))

        val languages = listOf("en", "ja")
        val due = lexemeDao.observeDueCounts(languages, now).first()
        val newCounts = lexemeDao.observeNewCounts(languages).first()

        // `dueAt <= now`: the past and the exact boundary count, the future one
        // does not, and a reviewed-but-not-due lexeme is never "new". A language
        // with zero matching rows simply has no row, which reads as 0.
        assertEquals(2, due.first { it.languageTag == "en" }.count)
        assertEquals(1, due.first { it.languageTag == "ja" }.count)
        assertEquals(1, newCounts.first { it.languageTag == "en" }.count)
        assertEquals(0, newCounts.firstOrNull { it.languageTag == "ja" }?.count ?: 0)

        // The raw stored-lexeme count is still available and untouched by state.
        val raw = lexemeDao.observeLexemeCounts(languages).first()
        assertEquals(4, raw.first { it.languageTag == "en" }.count)
    }

    /** One confirmed judgement through the production transaction. */
    private suspend fun recordJudgement(
        lexemeId: Long,
        rating: String,
        occurredAt: Long,
    ) {
        recordingDao.record(
            event = ReviewEventEntity(
                externalUuid = UUID.randomUUID().toString(),
                lexemeId = lexemeId,
                initialRating = rating,
                finalRating = rating,
                wasRerated = false,
                detailOpened = true,
                occurredAt = occurredAt,
                schedulerVersion = "test-v9",
            ),
            state = state(lexemeId, rating, dueAt = occurredAt + 1_000L, reviewCount = 0),
        )
    }

    private fun state(
        lexemeId: Long,
        rating: String,
        dueAt: Long,
        reviewCount: Int,
    ): ReviewStateEntity = ReviewStateEntity(
        lexemeId = lexemeId,
        lastRating = rating,
        lastReviewedAt = dueAt - 1_000L,
        dueAt = dueAt,
        reviewCount = reviewCount,
        updatedAt = 1_700_000_000_000L,
    )

    private suspend fun seedLexeme(form: String, language: String): Long {
        lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = UUID.randomUUID().toString(),
                language = language,
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = null,
                ipa = null,
                baseMeaning = null,
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
            ),
        )
        return lexemeDao.lexemes().first { it.normalizedForm == form }.lexemeId
    }
}
