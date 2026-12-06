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
    fun japaneseLinesProduceLexemesWithKanaReadings() = runBlocking {
        val lines = seedTrack(
            listOf(
                "君の声がまだ心に残っている。" to "ja",
                "昨日の約束が胸に残っている。" to "ja",
                "言葉が胸に残って、消えない。" to "ja",
            ),
        )

        val first = service.extractTrack(lines[0].trackId, now = 1_700_000_000_000L)
        first as LexemeExtractionResult.Extracted
        // No whitespace anywhere: the Japanese pack still segmented every line.
        assertEquals(3, first.lineCount)
        assertEquals(emptyList<SupportedLanguage>(), first.skippedLanguages)
        assertTrue(first.occurrenceCount > 0)

        // AC2 + AC3: 残っている and 残って share the head form 残る, and the kana
        // reading is persisted next to it.
        val nokoru = lexemeDao.findLexeme("ja", "残る")!!
        assertEquals("残る", nokoru.normalizedForm)
        val nokoruHits = lexemeDao.occurrences().filter { it.lexemeId == nokoru.lexemeId }
        assertEquals(listOf("残っている", "残っている", "残って"), nokoruHits.map { it.surface })
        // The lexeme is shown by its dictionary form; the surface (which changes
        // with every inflection) stays on the occurrence.
        assertEquals("残る", nokoru.displayForm)
        assertEquals("のこる", nokoru.reading)
        assertEquals("五段動詞", nokoru.partOfSpeech)
        // Japanese never borrows the English pronunciation field.
        assertNull(nokoru.ipa)
        assertNotNull(nokoru.baseMeaning)
        assertTrue(nokoru.baseMeaning!!.contains("留"))
        assertTrue(nokoruHits.all { it.language == "ja" })

        // Offsets index the stored line text, so a highlight lands on the word.
        val second = lines.first { it.lineOrder == 2 }
        val secondHit = nokoruHits.single { it.lyricLineId == second.lyricLineId }
        assertEquals(
            "残っている",
            second.normalizedText.substring(secondHit.utf16Start, secondHit.utf16End),
        )
        val third = lines.first { it.lineOrder == 3 }
        val thirdHit = nokoruHits.single { it.lyricLineId == third.lyricLineId }
        assertEquals(
            "残って",
            third.normalizedText.substring(thirdHit.utf16Start, thirdHit.utf16End),
        )

        // 消えない is the same lexeme as its head form 消える.
        val kieru = lexemeDao.findLexeme("ja", "消える")!!
        assertEquals("きえる", kieru.reading)

        // Phrase extraction is covered by JapaneseLanguagePackTest; this fixture
        // deliberately keeps the prototype's exact lines, where 残る is a word.
        // Particles are never lexemes.
        assertNull(lexemeDao.findLexeme("ja", "の"))
        assertNull(lexemeDao.findLexeme("ja", "まだ"))

        // Re-extraction is idempotent: no duplicate lexemes or occurrences.
        val again = service.extractTrack(lines[0].trackId, now = 1_700_000_100_000L)
        again as LexemeExtractionResult.Extracted
        assertEquals(0, again.occurrenceCount)
        assertEquals(first.lexemeCount, again.lexemeCount)
        assertEquals(
            nokoruHits.size,
            lexemeDao.occurrences().count { it.lexemeId == nokoru.lexemeId },
        )
    }

    @Test
    fun mixedSongExtractsBothLanguagesWithoutMergingThem() = runBlocking {
        val lines = seedTrack(
            listOf(
                "昨日の約束が胸に残っている。" to "ja",
                "I still linger in the silence." to "en",
            ),
        )

        val result = service.extractTrack(lines[0].trackId)
        result as LexemeExtractionResult.Extracted

        assertEquals(2, result.lineCount)
        assertEquals(emptyList<SupportedLanguage>(), result.skippedLanguages)
        // Both packs ran, each on its own lines only.
        assertNotNull(lexemeDao.findLexeme("ja", "残る"))
        assertNotNull(lexemeDao.findLexeme("en", "linger"))
        assertTrue(lexemeDao.lexemes().any { it.language == "en" })
        assertTrue(lexemeDao.lexemes().any { it.language == "ja" })
        // English rows carry IPA and no reading; Japanese rows the reverse.
        val english = lexemeDao.lexemes().filter { it.language == "en" }
        assertTrue(english.all { it.reading == null })
        assertTrue(english.all { it.ipa != null })
        val japanese = lexemeDao.lexemes().filter { it.language == "ja" }
        assertTrue(japanese.all { it.ipa == null })
        assertTrue(japanese.all { it.reading != null })
        // Every occurrence belongs to the line language it came from.
        for (occurrence in lexemeDao.occurrences()) {
            val line = lines.single { it.lyricLineId == occurrence.lyricLineId }
            assertEquals(line.language, occurrence.language)
        }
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
