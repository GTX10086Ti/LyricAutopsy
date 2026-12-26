package com.lyricautopsy.app.review

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.lexicon.DefaultLibraryLexemeBackfill
import com.lyricautopsy.app.lexicon.LanguagePackRegistry
import com.lyricautopsy.app.lexicon.LexemeExtractionService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Read-only review counts against real Room, including the startup backfill path. */
@RunWith(AndroidJUnit4::class)
class ReviewLexemeCountsDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao
    private lateinit var repository: ReviewRepositoryImpl

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        lexemeDao = database.lexemeDao()
        trackDao = database.trackDao()
        repository = ReviewRepositoryImpl(lexemeDao)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun countsAndEntriesAreGroupedBySupportedLanguageOnly() = runBlocking {
        lexemeDao.insertLexeme(lexeme("en-memory", "en", "memory"))
        lexemeDao.insertLexeme(lexeme("en-linger", "en", "linger"))
        lexemeDao.insertLexeme(lexeme("ja-nokoru", "ja", "残る"))
        lexemeDao.insertLexeme(lexeme("fr-bonjour", "fr", "bonjour"))

        val summaries = repository.observeLanguageSummaries().first()

        assertEquals(listOf("en", "ja"), summaries.map { it.tag })
        assertEquals(2, summaries.first { it.tag == "en" }.newCount)
        assertEquals(1, summaries.first { it.tag == "ja" }.newCount)
        assertTrue(summaries.all { it.due == 0 })

        val entries = repository.observeLexemeEntries().first()
        assertEquals(3, entries.size)
        assertEquals(setOf("en", "ja"), entries.map { it.languageTag }.toSet())
    }

    @Test
    fun countsAndBothQueueSourcesShareEligibilityAtOneInstant() = runBlocking {
        val now = 1_700_000_000_000L
        val fresh = lexemeDao.insertLexeme(lexeme("fresh", "en", "fresh"))
        val masteredNew = lexemeDao.insertLexeme(lexeme("known-new", "en", "known"))
        val learningNew = lexemeDao.insertLexeme(lexeme("learning-new", "en", "learning"))
        val dueAtBoundary = lexemeDao.insertLexeme(lexeme("boundary", "en", "boundary"))
        val dueMastered = lexemeDao.insertLexeme(lexeme("known-due", "en", "mastered"))
        val future = lexemeDao.insertLexeme(lexeme("future", "en", "future"))
        val hidden = lexemeDao.insertLexeme(lexeme("hidden", "en", "hidden"))

        val content = database.userContentDao()
        content.upsertContent(UserLexemeContentEntity(masteredNew, familiarity = Familiarity.KNOWN.storageKey, updatedAt = now))
        content.upsertContent(UserLexemeContentEntity(learningNew, familiarity = Familiarity.LEARNING.storageKey, updatedAt = now))
        content.upsertContent(UserLexemeContentEntity(dueMastered, familiarity = Familiarity.KNOWN.storageKey, updatedAt = now))
        content.upsertContent(UserLexemeContentEntity(hidden, hidden = true, updatedAt = now))
        val states = database.reviewStateDao()
        states.upsertState(ReviewStateEntity(dueAtBoundary, "KNOW", now - 100, now, 1, now))
        states.upsertState(ReviewStateEntity(dueMastered, "KNOW", now - 100, now, 1, now))
        states.upsertState(ReviewStateEntity(future, "KNOW", now - 100, now + 1, 1, now))

        val summary = repository.observeLanguageSummaries(now).first().first { it.tag == "en" }
        val queueIds = repository.observeLexemeEntries(now).first().map { it.lexemeId }.toSet()

        assertEquals(2, summary.due)
        assertEquals(3, summary.newCount) // fresh, learning, hidden
        assertEquals(7, summary.inScope)
        assertEquals(setOf(fresh, learningNew, dueAtBoundary, dueMastered, hidden), queueIds)
        assertTrue(masteredNew !in queueIds)
        assertTrue(future !in queueIds)
        assertTrue(hidden in queueIds) // hidden controls visibility, not eligibility
    }

    @Test
    fun backfillMakesEveryImportedTrackVisibleAndStaysIdempotent() = runBlocking {
        seedTrack(listOf("Every memory seems to linger in the dark." to "en"))
        seedTrack(listOf("昨日の約束が胸に残っている。" to "ja"))
        assertTrue(repository.observeLanguageSummaries().first().all { it.newCount == 0 })

        val extraction = LexemeExtractionService(
            lexemeDao = lexemeDao,
            languagePackRepository = LanguagePackRepositoryImpl(database.languagePackDao()),
            registry = LanguagePackRegistry(),
        )
        val backfill = DefaultLibraryLexemeBackfill(trackDao, extraction)

        val first = backfill.backfillAll()
        val afterFirst = repository.observeLanguageSummaries().first()

        assertEquals(2, first.totalTracks)
        assertEquals(2, first.extractedTracks)
        assertEquals(0, first.failedTrackCount)
        assertTrue(afterFirst.first { it.tag == "en" }.newCount > 0)
        assertTrue(afterFirst.first { it.tag == "ja" }.newCount > 0)
        assertTrue(lexemeDao.occurrences().isNotEmpty())
        val lexemeCount = lexemeDao.lexemes().size
        val occurrenceCount = lexemeDao.occurrences().size

        val second = backfill.backfillAll()
        val afterSecond = repository.observeLanguageSummaries().first()

        assertEquals(0, second.failedTrackCount)
        assertEquals(afterFirst, afterSecond)
        assertEquals(lexemeCount, lexemeDao.lexemes().size)
        assertEquals(occurrenceCount, lexemeDao.occurrences().size)
    }

    private suspend fun seedTrack(lines: List<Pair<String, String>>) {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-$stamp",
                title = "Fixture",
                artist = null,
                durationMs = null,
                primaryLanguage = lines.first().second,
                sourceFingerprint = "fingerprint-$stamp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        trackDao.insertLyricLines(
            lines.mapIndexed { index, (text, language) ->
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
                    language = language,
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                )
            },
        )
        // Ticket 02: these fixtures represent newly imported Songs, so the new
        // version owns pending first-recognition work for its original languages.
        val versionUuid = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        lexemeDao.insertPendingExtractions(
            lines.map { PendingLexemeExtractionEntity(versionUuid, it.second) }
                .distinctBy { it.language },
        )
    }

    private fun lexeme(uuid: String, language: String, form: String) = LexemeEntity(
        externalUuid = uuid,
        language = language,
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = null,
        ipa = null,
        baseMeaning = null,
        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        createdAt = 1_700_000_000_000L,
    )
}
