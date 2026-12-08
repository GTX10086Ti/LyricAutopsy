package com.lyricautopsy.app.review

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** T12's read-only cross-song occurrence query against real Room. */
@RunWith(AndroidJUnit4::class)
class ReviewDetailContextsDaoTest {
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
    fun oneLexemeReturnsEveryEnglishSongContextInStableOrder() = runBlocking {
        val lexemeId = seedLexeme()
        seedSong("Song A", "Every linger in the dark.", "en", lexemeId, firstLine = false)
        seedSong("Song B", "Linger here.", "en", lexemeId, firstLine = true)
        seedSong("Song C", "残る", "ja", lexemeId, firstLine = true)

        val english = repository.observeLexemeContexts(lexemeId, "en").first()
        val japanese = repository.observeLexemeContexts(lexemeId, "ja").first()

        assertEquals(2, english.size)
        assertEquals(listOf("Song A", "Song B"), english.map { it.trackTitle })
        assertEquals(listOf("Every linger in the dark.", "Linger here."), english.map { it.lineText })
        assertTrue(english.all { it.languageTag == "en" })
        assertTrue(english[0].lineStartMs < english[1].lineStartMs)
        assertTrue(english[0].trackId != english[1].trackId)
        assertEquals("linger", english.first().normalizedForm)
        assertEquals("动词", english.first().partOfSpeech)
        assertEquals(" linger", english.first().ipa)
        assertEquals("徘徊", english.first().baseMeaning)
        assertEquals(1, japanese.size)
        assertEquals("ja", japanese.first().languageTag)
    }

    private suspend fun seedLexeme(): Long {
        lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "lexeme-linger",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "动词",
                ipa = " linger",
                reading = null,
                baseMeaning = "徘徊",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = NOW,
            ),
        )
        return lexemeDao.lexemes().single().lexemeId
    }

    private suspend fun seedSong(
        title: String,
        text: String,
        language: String,
        lexemeId: Long,
        firstLine: Boolean,
    ) {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "track-$title",
                title = title,
                artist = null,
                durationMs = null,
                primaryLanguage = language,
                sourceFingerprint = "fingerprint-$title",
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
                    rawText = text,
                    startTimeMs = 1_000L + trackId,
                    endTimeMs = 2_000L + trackId,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = language,
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        val lineId = trackDao.observeLyricLines(trackId).first().single().lyricLineId
        val start = if (firstLine) 0 else text.indexOf("linger")
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = lineId,
                    language = language,
                    surface = if (language == "en") "linger" else "残る",
                    utf16Start = if (start < 0) 0 else start,
                    utf16End = if (start < 0) 2 else start + 6,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
