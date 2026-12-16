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

        val first = service.extractTrack(lines[0].trackId, lines[0].versionUuid, now = 1_700_000_000_000L)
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
        val second = service.extractTrack(lines[0].trackId, lines[0].versionUuid, now = 1_700_000_100_000L)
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

        service.extractTrack(firstTrack, requireNotNull(trackDao.activeVersionUuidFor(firstTrack)))
        service.extractTrack(secondTrack, requireNotNull(trackDao.activeVersionUuidFor(secondTrack)))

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

        val result = service.extractTrack(lines[0].trackId, lines[0].versionUuid)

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

        val first = service.extractTrack(lines[0].trackId, lines[0].versionUuid, now = 1_700_000_000_000L)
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
        val again = service.extractTrack(lines[0].trackId, lines[0].versionUuid, now = 1_700_000_100_000L)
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

        val result = service.extractTrack(lines[0].trackId, lines[0].versionUuid)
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

    @Test
    fun extractionTargetsOneVersionAndFollowsSwitchesIdempotently() = runBlocking {
        val fixture = seedTwoVersionTrack()
        val versionA = fixture.versionA
        val versionB = fixture.versionB
        val linesA = lexemeDao.lyricLinesForVersion(fixture.trackId, versionA)
        val linesB = lexemeDao.lyricLinesForVersion(fixture.trackId, versionB)

        val firstA = service.extractTrack(fixture.trackId, versionA, now = 1_000L)
        firstA as LexemeExtractionResult.Extracted
        assertTrue(firstA.occurrenceCount > 0)
        assertEquals(
            setOf(linesA[0].lyricLineId),
            lexemeDao.occurrences().map { it.lyricLineId }.toSet(),
        )

        // Switch through the guarded activation, then extract the new version.
        assertEquals(
            1,
            database.trackLyricStateDao().activate(fixture.trackId, versionA, versionB),
        )
        val firstB = service.extractTrack(fixture.trackId, versionB, now = 2_000L)
        firstB as LexemeExtractionResult.Extracted
        assertTrue(firstB.occurrenceCount > 0)
        // A's extracted Occurrences are kept, B's were added on B's own lines.
        assertTrue(lexemeDao.occurrences().any { it.lyricLineId == linesA[0].lyricLineId })
        assertTrue(lexemeDao.occurrences().any { it.lyricLineId == linesB[0].lyricLineId })
        // Active-only track read shows only B rows, tagged with B.
        val projectedB = lexemeDao.observeTrackLexemes(fixture.trackId).first()
        assertTrue(projectedB.isNotEmpty())
        assertTrue(projectedB.all { it.versionUuid == versionB })
        assertTrue(projectedB.all { it.lyricLineId == linesB[0].lyricLineId })
        // Shared head form "linger" stays one review unit across versions.
        assertEquals(1, lexemeDao.lexemes().count { it.normalizedForm == "linger" })

        val totalAfterB = lexemeDao.occurrences().size
        // A -> B -> A -> B switches never duplicate Occurrences.
        assertEquals(
            1,
            database.trackLyricStateDao().activate(fixture.trackId, versionB, versionA),
        )
        val againA = service.extractTrack(fixture.trackId, versionA, now = 3_000L)
        againA as LexemeExtractionResult.Extracted
        assertEquals(0, againA.occurrenceCount)
        assertEquals(
            1,
            database.trackLyricStateDao().activate(fixture.trackId, versionA, versionB),
        )
        val againB = service.extractTrack(fixture.trackId, versionB, now = 4_000L)
        againB as LexemeExtractionResult.Extracted
        assertEquals(0, againB.occurrenceCount)
        assertEquals(totalAfterB, lexemeDao.occurrences().size)
        // No cross-version contamination: every Occurrence points at a line of
        // one of the two owned versions, and B's rows target only B lines.
        val allLineIds = (linesA + linesB).map { it.lyricLineId }.toSet()
        assertTrue(lexemeDao.occurrences().all { it.lyricLineId in allLineIds })
        assertTrue(projectedB.all { it.lyricLineId in linesB.map { line -> line.lyricLineId } })
    }

    @Test
    fun lateWriteAfterSupersededVersionIsRejectedWithoutWrites() = runBlocking {
        val fixture = seedTwoVersionTrack()
        val hooked = HookedLexemeDao(lexemeDao) {
            database.trackLyricStateDao().activate(
                fixture.trackId,
                fixture.versionA,
                fixture.versionB,
            )
        }
        val raced = LexemeExtractionService(
            lexemeDao = hooked,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )

        val result = raced.extractTrack(fixture.trackId, fixture.versionA, now = 1_000L)

        assertEquals(
            LexemeExtractionResult.VersionNotActive(fixture.trackId, fixture.versionA),
            result,
        )
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())
    }

    @Test
    fun lateWriteAfterDeletedVersionIsRejectedWithoutWrites() = runBlocking {
        val fixture = seedTwoVersionTrack()
        val hooked = HookedLexemeDao(lexemeDao) {
            database.trackLyricStateDao().activate(
                fixture.trackId,
                fixture.versionA,
                fixture.versionB,
            )
            database.lyricVersionDao().deleteInactive(fixture.trackId, fixture.versionA)
        }
        val raced = LexemeExtractionService(
            lexemeDao = hooked,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )

        val result = raced.extractTrack(fixture.trackId, fixture.versionA, now = 1_000L)

        assertEquals(
            LexemeExtractionResult.VersionNotActive(fixture.trackId, fixture.versionA),
            result,
        )
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())
    }

    @Test
    fun missingEnglishPackRetrySucceedsAfterInstallation() = runBlocking {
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
        val version = lines[0].versionUuid

        val blocked = service.extractTrack(lines[0].trackId, version, now = 1_000L)
        assertEquals(
            LexemeExtractionResult.LanguagePackNotInstalled(SupportedLanguage.ENGLISH),
            blocked,
        )
        assertTrue(lexemeDao.occurrences().isEmpty())

        database.openHelper.writableDatabase.execSQL(
            "UPDATE language_packs SET installationState = 'INSTALLED' WHERE language = 'en'",
        )
        val retried = service.extractTrack(lines[0].trackId, version, now = 2_000L)
        retried as LexemeExtractionResult.Extracted
        assertTrue(retried.occurrenceCount > 0)
        assertTrue(lexemeDao.occurrences().isNotEmpty())
    }

    private data class TwoVersionFixture(
        val trackId: Long,
        val versionA: String,
        val versionB: String,
    )

    /** Same line key in both versions; different language, timing and text. */
    private suspend fun seedTwoVersionTrack(): TwoVersionFixture {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-$stamp",
                title = "Two Versions",
                artist = "Paper Satellites",
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fingerprint-$stamp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionA = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        val versionB = database.lyricVersionDao().createVersion(
            trackId = trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionA,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = versionA,
                    lineKey = "shared-key",
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "Every memory seems to linger in the dark.",
                    startTimeMs = 1_000L,
                    endTimeMs = 4_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "Every memory seems to linger in the dark.",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionB,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = versionB,
                    lineKey = "shared-key",
                    lineOrder = 1,
                    rawStartTimeMs = 2_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "I still linger in the silence.",
                    startTimeMs = 2_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "I still linger in the silence.",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        return TwoVersionFixture(trackId = trackId, versionA = versionA, versionB = versionB)
    }

    /** Real Room DAO with a hook that fires after the target lines were read. */
    private class HookedLexemeDao(
        private val delegate: LexemeDao,
        private val afterRead: suspend () -> Unit,
    ) : LexemeDao by delegate {
        override suspend fun lyricLinesForVersion(
            trackId: Long,
            versionUuid: String,
        ): List<LyricLineEntity> {
            val lines = delegate.lyricLinesForVersion(trackId, versionUuid)
            afterRead()
            return lines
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
