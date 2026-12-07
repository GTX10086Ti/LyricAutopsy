package com.lyricautopsy.app.review

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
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
