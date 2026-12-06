package com.lyricautopsy.app.lexicon

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LanguagePackCatalog
import com.lyricautopsy.app.data.LanguagePackDao
import com.lyricautopsy.app.data.LanguagePackInstallationState
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.model.SupportedLanguage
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

/** End-to-end extraction against real Room, no network. */
@RunWith(AndroidJUnit4::class)
class LexemeExtractionServiceTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao
    private lateinit var packDao: LanguagePackDao
    private lateinit var service: LexemeExtractionService

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        lexemeDao = database.lexemeDao()
        trackDao = database.trackDao()
        packDao = database.languagePackDao()
        service = LexemeExtractionService(
            lexemeDao = lexemeDao,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun englishLinesProduceSharedLexemesAndReExtractionIsIdempotent() = runBlocking {
        val lines = seedTrack(
            listOf(
                "Every memory seems to linger in the dark." to "en",
                "Let the last note linger after you are gone." to "en",
            ),
        )

        val first = service.extractTrack(lines[0].trackId, now = 1_700_000_000_000L)
        assertTrue(first is LexemeExtractionResult.Extracted)
        first as LexemeExtractionResult.Extracted
        assertEquals(2, first.lineCount)
        assertEquals(10, first.lexemeCount)
        assertTrue(first.occurrenceCount > 0)

        // Cross-song / cross-line sharing: one "linger" review unit, two hits.
        val linger = lexemeDao.findLexeme("en", "linger")!!
        assertEquals("linger", linger.displayForm)
        assertEquals("/ˈlɪŋɡər/", linger.ipa)
        assertEquals("verb", linger.partOfSpeech)
        // The lexeme keeps the dictionary base meaning and says where it came from.
        assertNotNull(linger.baseMeaning)
        assertTrue(linger.baseMeaning!!.contains("萦绕"))
        assertEquals(LexemeProvenance.DICTIONARY.storageKey, linger.meaningSource)
        val lingerHits = lexemeDao.occurrences().filter { it.lexemeId == linger.lexemeId }
        assertEquals(2, lingerHits.size)
        assertEquals(listOf("linger", "linger"), lingerHits.map { it.surface })
        // Each hit carries the best available meaning (the dictionary gloss)
        // and says it came from the dictionary, not from context generation.
        assertTrue(lingerHits.all { it.contextualMeaning == linger.baseMeaning })
        assertTrue(
            lingerHits.all {
                it.provenance == LexemeProvenance.DICTIONARY.storageKey
            },
        )

        // An out-of-dictionary word has no meaning and therefore no source.
        val let = lexemeDao.findLexeme("en", "let")!!
        assertNull(let.baseMeaning)
        assertNull(let.meaningSource)

        // Phrase occurrence covers the whole expression and keeps its offsets.
        val phrase = lexemeDao.findLexeme("en", "in the dark")!!
        val phraseHit = lexemeDao.occurrences().single { it.lexemeId == phrase.lexemeId }
        assertEquals(29, phraseHit.utf16Start)
        assertEquals(40, phraseHit.utf16End)
        val firstLineText = lines.first().normalizedText
        assertEquals(
            "in the dark",
            firstLineText.substring(phraseHit.utf16Start, phraseHit.utf16End),
        )

        // Re-running the same track adds nothing: no duplicate review units.
        val second = service.extractTrack(lines[0].trackId, now = 1_700_000_100_000L)
        second as LexemeExtractionResult.Extracted
        assertEquals(2, second.lineCount)
        assertEquals(0, second.occurrenceCount)
        assertEquals(10, lexemeDao.lexemes().size)
        assertEquals(11, lexemeDao.observeTrackLexemes(lines[0].trackId).first().size)
    }

    @Test
    fun secondSongReusesTheExistingLexeme() = runBlocking {
        val firstTrack = seedTrack(
            listOf("Every memory seems to linger in the dark." to "en"),
        )[0].trackId
        val secondTrack = seedTrack(
            listOf("Let the last note linger after you are gone." to "en"),
        )[0].trackId

        service.extractTrack(firstTrack)
        service.extractTrack(secondTrack)

        val linger = lexemeDao.findLexeme("en", "linger")!!
        assertEquals(
            2,
            lexemeDao.occurrences().count { it.lexemeId == linger.lexemeId },
        )
        assertEquals(1, lexemeDao.lexemes().count { it.normalizedForm == "linger" })
    }

    @Test
    fun missingEnglishPackReportsExplicitlyAndWritesNothing() = runBlocking {
        // An existing MISSING row wins over seeding (INSERT OR IGNORE).
        packDao.insertIfAbsent(
            LanguagePackCatalog.descriptors(1L).map { pack ->
                if (pack.language == "en") {
                    pack.copy(installationState = LanguagePackInstallationState.MISSING.storageKey)
                } else {
                    pack
                }
            },
        )
        val lines = seedTrack(listOf("Every memory seems to linger in the dark." to "en"))

        val result = service.extractTrack(lines[0].trackId)

        assertEquals(
            LexemeExtractionResult.LanguagePackNotInstalled(SupportedLanguage.ENGLISH),
            result,
        )
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())
    }

    @Test
    fun japaneseLinesAreSkippedWithoutBlockingTheEnglishLines() = runBlocking {
        val lines = seedTrack(
            listOf(
                "Every memory seems to linger in the dark." to "en",
                "君の声がまだ心に残っている。" to "ja",
            ),
        )
        val japaneseLine = lines.first { it.language == "ja" }

        val result = service.extractTrack(lines[0].trackId)
        result as LexemeExtractionResult.Extracted

        // The missing Japanese pack must not silence the English line: the mixed
        // song still yields English lexemes, and the Japanese line is untouched.
        assertEquals(1, result.lineCount)
        assertEquals(listOf(SupportedLanguage.JAPANESE), result.skippedLanguages)
        assertTrue(lexemeDao.occurrences().all { it.language == "en" })
        assertTrue(lexemeDao.lexemes().all { it.language == "en" })
        assertTrue(lexemeDao.occurrencesForLine(japaneseLine.lyricLineId).isEmpty())
        assertTrue(
            lexemeDao.observeTrackLexemes(lines[0].trackId).first()
                .none { it.lyricLineId == japaneseLine.lyricLineId },
        )
    }

    private suspend fun seedTrack(lines: List<Pair<String, String>>): List<LyricLineEntity> {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-${System.nanoTime()}",
                title = "Midnight Static",
                artist = "Paper Satellites",
                durationMs = 225_000L,
                primaryLanguage = lines.first().second,
                sourceFingerprint = "fingerprint-${System.nanoTime()}",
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
        return trackDao.observeLyricLines(trackId).first()
    }
}
