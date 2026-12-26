package com.lyricautopsy.app.lexicon

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LanguagePackDao
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.pendingRecognitionLanguages
import com.lyricautopsy.app.library.LyricVersionAddOutcome
import com.lyricautopsy.app.library.LyricVersionSwitchOutcome
import com.lyricautopsy.app.library.RoomLyricVersionManagementSource
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.FieldOrigin
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.usercontent.importedLexemeFields
import com.lyricautopsy.app.usercontent.resolveLexemeFields
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.RoomVocabularyMembershipRepository
import com.lyricautopsy.app.vocabulary.VocabularyColumnMapping
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryApplyOutcome
import com.lyricautopsy.app.vocabulary.VocabularyImportConfiguration
import com.lyricautopsy.app.vocabulary.VocabularyImportDelimiter
import com.lyricautopsy.app.vocabulary.VocabularyImportUses
import com.lyricautopsy.app.vocabulary.VocabularyMembershipApplyOutcome
import com.lyricautopsy.app.vocabulary.VocabularyValidRow
import com.lyricautopsy.app.vocabulary.previewVocabularyImport
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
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
 * Ticket 18 at the real Room seam: reference heads imported through the
 * production dictionary/membership repositories feed first recognition for new
 * English and Japanese Lyric versions only. Existing Lexemes and their history
 * are reused, imported fields stay out of built-in columns, and a stale pass
 * cannot commit or silently revise an already completed version.
 */
@RunWith(AndroidJUnit4::class)
class ImportedHeadFirstRecognitionTest {
    private lateinit var databaseName: String
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao
    private lateinit var packDao: LanguagePackDao
    private lateinit var service: LexemeExtractionService
    private lateinit var source: RoomLyricVersionManagementSource
    private lateinit var userContentRepository: UserContentRepository

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun createDatabase() {
        databaseName = "ticket18-imported-heads-${UUID.randomUUID()}.db"
        database = openDatabase()
        bindDatabase()
    }

    @After
    fun cleanUp() {
        if (::database.isInitialized) runCatching { database.close() }
        context.deleteDatabase(databaseName)
        val path = context.getDatabasePath(databaseName)
        File(path.path + "-wal").delete()
        File(path.path + "-shm").delete()
    }

    @Test
    fun importedHeadsRecognizeNewSongWhileMembershipOnlySuppliesNoCandidate() = runBlocking {
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "Quiet rain,en,,安静的雨,,\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        importMemberships(
            membershipRows(
                "headword,language\n" +
                    "harbor light,en\n" +
                    "鼓膜,ja\n",
            ),
        )
        assertEquals(listOf("quiet rain"), lexemeDao.importedHeadwordsFor("en"))
        assertEquals(listOf("心臓"), lexemeDao.importedHeadwordsFor("ja"))

        val song = importSong(
            listOf(
                spec("Quiet rain falls.", "en"),
                spec("鼓膜と心臓の音", "ja"),
            ),
        )
        assertEquals(listOf("en", "ja"), pending(song.versionUuid))

        val result = service.finishInitialPass(song.trackId, song.versionUuid)
        result as LexemeExtractionResult.Extracted
        assertTrue(result.occurrenceCount > 0)
        assertTrue(pending(song.versionUuid).isEmpty())

        val phrase = requireNotNull(lexemeDao.findLexeme("en", "quiet rain"))
        val phraseHit = lexemeDao.occurrences().single { it.lexemeId == phrase.lexemeId }
        assertEquals("Quiet rain", phraseHit.surface)
        assertEquals(0, phraseHit.utf16Start)
        assertEquals(10, phraseHit.utf16End)
        assertNull(lexemeDao.findLexeme("en", "quiet"))
        assertNull(lexemeDao.findLexeme("en", "rain"))

        val organ = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        val organHit = lexemeDao.occurrences().single { it.lexemeId == organ.lexemeId }
        assertEquals("心臓", organHit.surface)
        assertEquals(3, organHit.utf16Start)
        assertEquals(5, organHit.utf16End)
        // The longer imported match replaced the shorter built-in 心.
        assertTrue(lexemeDao.occurrences().none { it.surface == "心" })
        // Membership-only entries supply no recognition candidate.
        assertNull(lexemeDao.findLexeme("ja", "鼓膜"))
        assertNull(lexemeDao.findLexeme("en", "harbor light"))
        // Built-in fallback still recognizes ordinary words.
        assertNotNull(lexemeDao.findLexeme("en", "fall"))
    }

    @Test
    fun confirmedLineLanguageAndTextPreserveExactRangesThroughNormalization() = runBlocking {
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "ハート,ja,名詞,心,,はーと\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n" +
                    "心臓の音,ja,名詞,心脏的声音,,しんぞうのおと\n" +
                    "quiet rain,en,,安静的雨,,\n",
            ),
        )
        val song = importSong(
            listOf(
                spec("ﾊｰﾄと心臓と心臓", "ja"),
                spec("心臓の音", "ja"),
                spec("Quiet rain, quiet rain.", "en"),
                spec("Nothing here.", "en", translation = "心臓の音"),
                spec("心臓の音", null),
            ),
        )
        assertEquals(listOf("en", "ja"), pending(song.versionUuid))
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        assertTrue(pending(song.versionUuid).isEmpty())

        val lines = lexemeDao.lyricLinesForVersion(song.trackId, song.versionUuid)
        val byOrder = lines.associateBy { it.lineOrder }
        val occurrencesByLine = lexemeDao.occurrences().groupBy { it.lyricLineId }
        val lexemesById = lexemeDao.lexemes().associateBy { it.lexemeId }

        // Half-width kana, repeated occurrences and exact source ranges.
        val firstLineOccurrences = occurrencesByLine[byOrder.getValue(1).lyricLineId].orEmpty()
        val heart = lexemesById.values.single { it.language == "ja" && it.normalizedForm == "ハート" }
        val heartHit = firstLineOccurrences.single { it.lexemeId == heart.lexemeId }
        assertEquals("ﾊｰﾄ", heartHit.surface)
        assertEquals(0, heartHit.utf16Start)
        assertEquals(3, heartHit.utf16End)
        val organ = lexemesById.values.single { it.language == "ja" && it.normalizedForm == "心臓" }
        val organHits = firstLineOccurrences
            .filter { it.lexemeId == organ.lexemeId }
            .sortedBy { it.utf16Start }
        assertEquals(listOf(4 to 6, 7 to 9), organHits.map { it.utf16Start to it.utf16End })
        assertEquals(listOf("心臓", "心臓"), organHits.map { it.surface })

        // A longer Japanese imported head replaces the shorter built-in hit.
        val secondLineOccurrences = occurrencesByLine[byOrder.getValue(2).lyricLineId].orEmpty()
        val sound = lexemesById.values.single {
            it.language == "ja" && it.normalizedForm == "心臓の音"
        }
        val soundHit = secondLineOccurrences.single()
        assertEquals(sound.lexemeId, soundHit.lexemeId)
        assertEquals("心臓の音", soundHit.surface)
        assertEquals(0, soundHit.utf16Start)
        assertEquals(4, soundHit.utf16End)
        assertEquals(listOf(soundHit), secondLineOccurrences)

        // Repeated English phrase keeps both exact UTF-16 ranges.
        val thirdLineOccurrences = occurrencesByLine[byOrder.getValue(3).lyricLineId].orEmpty()
        val phrase = lexemesById.values.single {
            it.language == "en" && it.normalizedForm == "quiet rain"
        }
        val phraseHits = thirdLineOccurrences
            .filter { it.lexemeId == phrase.lexemeId }
            .sortedBy { it.utf16Start }
        assertEquals(listOf(0 to 10, 12 to 22), phraseHits.map { it.utf16Start to it.utf16End })
        assertEquals(listOf("Quiet rain", "quiet rain"), phraseHits.map { it.surface })
        assertEquals(setOf(phrase.lexemeId), thirdLineOccurrences.map { it.lexemeId }.toSet())

        // Translation text and lines without a confirmed original language contribute no hit.
        val fourthLineOccurrences = occurrencesByLine[byOrder.getValue(4).lyricLineId].orEmpty()
        assertTrue(fourthLineOccurrences.all { it.language == "en" })
        assertTrue(
            fourthLineOccurrences.none {
                it.surface.contains("心臓") || it.surface.contains("ハート")
            },
        )
        assertTrue(occurrencesByLine[byOrder.getValue(5).lyricLineId].orEmpty().isEmpty())

        // Every persisted occurrence points at the exact original substring.
        for (occurrence in lexemeDao.occurrences()) {
            val line = lines.single { it.lyricLineId == occurrence.lyricLineId }
            assertEquals(
                occurrence.surface,
                line.normalizedText.substring(occurrence.utf16Start, occurrence.utf16End),
            )
        }
    }

    @Test
    fun ambiguousImportedHeadsStayUnresolvedAndAddNoOccurrence() = runBlocking {
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "ハート,ja,名詞,心,,はーと\n" +
                    "はーと,ja,名詞,心,,はーと\n",
            ),
        )
        assertEquals(
            listOf("はーと", "ハート"),
            lexemeDao.importedHeadwordsFor("ja").sorted(),
        )
        val song = importSong(listOf(spec("ﾊｰﾄが痛む", "ja")))

        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted

        assertNull(lexemeDao.findLexeme("ja", "ハート"))
        assertNull(lexemeDao.findLexeme("ja", "はーと"))
        assertTrue(
            lexemeDao.occurrences().none { it.utf16Start == 0 && it.utf16End == 3 },
        )
        assertTrue(pending(song.versionUuid).isEmpty())
    }

    @Test
    fun existingLexemeHistorySurvivesNewVersionAndDictionaryUpdateChangesLookupOnly() = runBlocking {
        // Previously saved version recognized before the dictionary import.
        val song = importSong(listOf(spec("Harbor lights.", "en")))
        val versionA = song.versionUuid
        service.finishInitialPass(song.trackId, versionA) as LexemeExtractionResult.Extracted
        val harborBefore = requireNotNull(lexemeDao.findLexeme("en", "harbor"))
        assertNull(harborBefore.baseMeaning)
        assertNull(harborBefore.ipa)
        assertNull(harborBefore.partOfSpeech)
        assertNull(harborBefore.meaningSource)
        val lineA = lexemeDao.lyricLinesForVersion(song.trackId, versionA).single()
        val occurrenceA = lexemeDao.occurrencesForLine(lineA.lyricLineId)
            .single { it.lexemeId == harborBefore.lexemeId }
        assertEquals("Harbor", occurrenceA.surface)
        assertEquals(0, occurrenceA.utf16Start)
        assertEquals(6, occurrenceA.utf16End)

        userContentRepository.setNote(harborBefore.lexemeId, "保留笔记")
        userContentRepository.addTag(harborBefore.lexemeId, "重点")
        userContentRepository.setFamiliarity(harborBefore.lexemeId, Familiarity.LEARNING)
        val reviewState = ReviewStateEntity(
            lexemeId = harborBefore.lexemeId,
            lastRating = "FUZZY",
            lastReviewedAt = 100L,
            dueAt = 2_000L,
            reviewCount = 3,
            updatedAt = 100L,
        )
        database.reviewStateDao().upsertState(reviewState)

        val occurrencesBeforeImport = lexemeDao.occurrences()
        assertTrue(occurrencesBeforeImport.contains(occurrenceA))
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "harbor,en,noun,旧释义,/ˈhɑːrbər/,\n",
            ),
        )
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("en"))
        val harborAfterImport = requireNotNull(lexemeDao.findLexeme("en", "harbor"))
        assertEquals(harborBefore, harborAfterImport)
        // A dictionary import changes lookup data only: saved Occurrences,
        // including any other built-in hits on the same line, stay identical.
        assertEquals(occurrencesBeforeImport, lexemeDao.occurrences())
        val oldFields = importedLexemeFields(
            lexemeDao.observeImportedSenseRows("en", "harbor").first(),
        )
        assertEquals("旧释义", oldFields?.meaning)
        assertEquals("/ˈhɑːrbər/", oldFields?.ipa)
        assertEquals("noun", oldFields?.partOfSpeech)

        // New version reuses the existing Lexeme and keeps the imported data out of built-in columns.
        val added = source.addVersion(
            song.trackId,
            versionA,
            reviewed("[00:01.00]Harbor light shines.\n"),
        ) as LyricVersionAddOutcome.Added
        val versionB = added.versionUuid
        assertEquals(listOf("en"), pending(versionB))
        service.finishInitialPass(song.trackId, versionB) as LexemeExtractionResult.Extracted
        assertTrue(pending(versionB).isEmpty())

        val harbor = requireNotNull(lexemeDao.findLexeme("en", "harbor"))
        assertEquals(harborBefore.lexemeId, harbor.lexemeId)
        assertEquals(harborBefore.externalUuid, harbor.externalUuid)
        assertEquals(harborBefore.createdAt, harbor.createdAt)
        assertNull(harbor.baseMeaning)
        assertNull(harbor.ipa)
        assertNull(harbor.partOfSpeech)
        assertNull(harbor.meaningSource)
        assertEquals(1, lexemeDao.lexemes().count { it.language == "en" && it.normalizedForm == "harbor" })
        val lineB = lexemeDao.lyricLinesForVersion(song.trackId, versionB).single()
        val occurrenceB = lexemeDao.occurrencesForLine(lineB.lyricLineId)
            .single { it.lexemeId == harbor.lexemeId }
        assertEquals("Harbor", occurrenceB.surface)
        assertEquals(0, occurrenceB.utf16Start)
        assertEquals(6, occurrenceB.utf16End)
        assertEquals(reviewState, database.reviewStateDao().stateFor(harbor.lexemeId))
        assertEquals("保留笔记", userContentRepository.observeContent(harbor.lexemeId).first()?.note)
        assertEquals(
            Familiarity.LEARNING,
            userContentRepository.observeContent(harbor.lexemeId).first()?.familiarity,
        )
        assertEquals(listOf("重点"), userContentRepository.observeTags(harbor.lexemeId).first())

        // Updating the dictionary changes lookup data without moving any saved position.
        val occurrencesBeforeUpdate = lexemeDao.occurrences()
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "harbor,en,noun,新释义,/ˈhɑːrbər/,\n",
            ),
        )
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("en"))
        assertEquals(occurrencesBeforeUpdate, lexemeDao.occurrences())
        val harborAfterUpdate = requireNotNull(lexemeDao.findLexeme("en", "harbor"))
        assertEquals(harborBefore, harborAfterUpdate)
        val newFields = importedLexemeFields(
            lexemeDao.observeImportedSenseRows("en", "harbor").first(),
        )
        assertEquals("新释义", newFields?.meaning)
        val resolved = resolveLexemeFields(
            language = "en",
            builtInMeaning = harborAfterUpdate.baseMeaning,
            builtInIpa = harborAfterUpdate.ipa,
            builtInReading = harborAfterUpdate.reading,
            builtInPartOfSpeech = harborAfterUpdate.partOfSpeech,
            meaningOverride = null,
            ipaOverride = null,
            readingOverride = null,
            imported = newFields,
        )
        assertEquals("新释义", resolved.meaning.value)
        assertEquals(FieldOrigin.IMPORTED, resolved.meaning.origin)
        assertEquals("/ˈhɑːrbər/", resolved.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, resolved.pronunciation.origin)

        // Reopening completed versions never duplicates or revises their hits.
        val switchedBack = source.switchVersion(song.trackId, versionB, versionA)
        assertTrue(switchedBack is LyricVersionSwitchOutcome.Switched)
        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, versionA),
            service.finishInitialPass(song.trackId, versionA),
        )
        assertEquals(occurrencesBeforeUpdate, lexemeDao.occurrences())

        database.close()
        database = openDatabase()
        bindDatabase()
        assertEquals(occurrencesBeforeUpdate, lexemeDao.occurrences())
        assertEquals(reviewState, database.reviewStateDao().stateFor(harbor.lexemeId))
        assertEquals("保留笔记", userContentRepository.observeContent(harbor.lexemeId).first()?.note)
        assertEquals(
            Familiarity.LEARNING,
            userContentRepository.observeContent(harbor.lexemeId).first()?.familiarity,
        )
        assertEquals(listOf("重点"), userContentRepository.observeTags(harbor.lexemeId).first())
        assertEquals(listOf("harbor"), lexemeDao.importedHeadwordsFor("en"))
        assertEquals(
            "新释义",
            importedLexemeFields(
                lexemeDao.observeImportedSenseRows("en", "harbor").first(),
            )?.meaning,
        )
        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, versionA),
            service.finishInitialPass(song.trackId, versionA),
        )
    }

    @Test
    fun dictionaryUpdateRacingFirstPassRejectsStalePassAndRetrySucceeds() = runBlocking {
        val song = importSong(listOf(spec("心臓の音", "ja")))
        assertEquals(listOf("ja"), pending(song.versionUuid))

        val updateApplied = AtomicBoolean(false)
        val hooked = object : LexemeDao by lexemeDao {
            override suspend fun importedHeadwordsFor(language: String): List<String> {
                val heads = lexemeDao.importedHeadwordsFor(language)
                if (language == "ja" && updateApplied.compareAndSet(false, true)) {
                    importDictionary(
                        dictionaryRows(
                            "headword,language,pos,meaning,ipa,kana\n" +
                                "心臓,ja,名詞,心脏,,しんぞう\n",
                        ),
                    )
                }
                return heads
            }
        }
        val raced = LexemeExtractionService(
            hooked,
            LanguagePackRepositoryImpl(packDao),
            LanguagePackRegistry(),
        )

        val stale = raced.finishInitialPass(song.trackId, song.versionUuid)

        assertEquals(LexemeExtractionResult.Retryable(song.trackId, song.versionUuid), stale)
        assertTrue(updateApplied.get())
        assertEquals(1L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(listOf("ja"), pending(song.versionUuid))
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())

        val retried = service.finishInitialPass(song.trackId, song.versionUuid)
        retried as LexemeExtractionResult.Extracted
        assertTrue(retried.occurrenceCount > 0)
        val organ = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        val hit = lexemeDao.occurrences().single { it.lexemeId == organ.lexemeId }
        assertEquals("心臓", hit.surface)
        assertEquals(0, hit.utf16Start)
        assertEquals(2, hit.utf16End)
        assertTrue(lexemeDao.occurrences().none { it.surface == "心" })
        assertTrue(pending(song.versionUuid).isEmpty())
    }

    @Test
    fun versionSwitchRacingFirstPassRejectsStalePassAndBothVersionsRetrySafely() = runBlocking {
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val song = importSong(listOf(spec("心臓の音", "ja")))
        val versionA = song.versionUuid
        val versionB = database.lyricVersionDao().createVersion(
            trackId = song.trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = "ja",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            song.trackId,
            versionB,
            listOf(lineEntity(song.trackId, versionB, 1, "心臓と鼓膜", "ja")),
        )
        lexemeDao.insertPendingExtractions(
            listOf(PendingLexemeExtractionEntity(versionB, "ja")),
        )

        val switched = AtomicBoolean(false)
        val hooked = object : LexemeDao by lexemeDao {
            override suspend fun importedHeadwordsFor(language: String): List<String> {
                val heads = lexemeDao.importedHeadwordsFor(language)
                if (switched.compareAndSet(false, true)) {
                    val outcome = source.switchVersion(song.trackId, versionA, versionB)
                    assertTrue(outcome is LyricVersionSwitchOutcome.Switched)
                }
                return heads
            }
        }
        val raced = LexemeExtractionService(
            hooked,
            LanguagePackRepositoryImpl(packDao),
            LanguagePackRegistry(),
        )

        val stale = raced.finishInitialPass(song.trackId, versionA)

        assertEquals(LexemeExtractionResult.VersionNotActive(song.trackId, versionA), stale)
        assertTrue(switched.get())
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())
        assertEquals(listOf("ja"), pending(versionA))
        assertEquals(listOf("ja"), pending(versionB))

        val activeB = service.finishInitialPass(song.trackId, versionB)
        activeB as LexemeExtractionResult.Extracted
        assertTrue(activeB.occurrenceCount > 0)
        val bLines = lexemeDao.lyricLinesForVersion(song.trackId, versionB)
            .map { it.lyricLineId }
            .toSet()
        assertTrue(lexemeDao.occurrences().all { it.lyricLineId in bLines })
        assertTrue(pending(versionB).isEmpty())
        assertEquals(listOf("ja"), pending(versionA))
        val bOccurrences = lexemeDao.occurrences()

        val switchedBack = source.switchVersion(song.trackId, versionB, versionA)
        assertTrue(switchedBack is LyricVersionSwitchOutcome.Switched)
        val activeA = service.finishInitialPass(song.trackId, versionA)
        activeA as LexemeExtractionResult.Extracted
        assertTrue(activeA.occurrenceCount > 0)
        assertTrue(pending(versionA).isEmpty())
        val aLines = lexemeDao.lyricLinesForVersion(song.trackId, versionA)
            .map { it.lyricLineId }
            .toSet()
        assertTrue(lexemeDao.occurrences().any { it.lyricLineId in aLines })
        assertEquals(bOccurrences, lexemeDao.occurrences().filter { it.lyricLineId in bLines })
        assertEquals(
            lexemeDao.occurrences().size,
            lexemeDao.occurrences()
                .map { Triple(it.lexemeId, it.lyricLineId, it.utf16Start) }
                .distinct()
                .size,
        )

        // Reopening completed versions cannot duplicate their hits.
        val occurrencesAfterBoth = lexemeDao.occurrences()
        assertTrue(source.switchVersion(song.trackId, versionA, versionB) is LyricVersionSwitchOutcome.Switched)
        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, versionB),
            service.finishInitialPass(song.trackId, versionB),
        )
        assertEquals(occurrencesAfterBoth, lexemeDao.occurrences())
    }

    @Test
    fun completedVersionIsNotDuplicatedOrRevisedAfterDictionaryChangeAndReopen() = runBlocking {
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val song = importSong(listOf(spec("心臓の音", "ja")))
        val version = song.versionUuid
        service.finishInitialPass(song.trackId, version) as LexemeExtractionResult.Extracted
        assertTrue(pending(version).isEmpty())
        val occurrencesBefore = lexemeDao.occurrences()
        val lexemesBefore = lexemeDao.lexemes()
        val organ = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        val hit = occurrencesBefore.single()
        assertEquals(organ.lexemeId, hit.lexemeId)
        assertEquals("心臓", hit.surface)
        assertEquals(0, hit.utf16Start)
        assertEquals(2, hit.utf16End)
        assertNull(lexemeDao.findLexeme("ja", "心臓の音"))

        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n" +
                    "心臓の音,ja,名詞,心脏的声音,,しんぞうのおと\n",
            ),
        )
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(listOf("心臓", "心臓の音"), lexemeDao.importedHeadwordsFor("ja"))

        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, version),
            service.finishInitialPass(song.trackId, version),
        )
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertEquals(lexemesBefore, lexemeDao.lexemes())
        assertNull(lexemeDao.findLexeme("ja", "心臓の音"))

        val backfill = DefaultLibraryLexemeBackfill(trackDao, service).backfillAll()
        assertEquals(0, backfill.failedTrackCount)
        assertEquals(0, backfill.extractedTracks)
        assertEquals(occurrencesBefore, lexemeDao.occurrences())

        database.close()
        database = openDatabase()
        bindDatabase()
        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, version),
            service.finishInitialPass(song.trackId, version),
        )
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertEquals(lexemesBefore, lexemeDao.lexemes())
        assertEquals(2L, lexemeDao.dictionaryRevisionFor("ja"))
        assertEquals(listOf("心臓", "心臓の音"), lexemeDao.importedHeadwordsFor("ja"))
    }

    @Test
    fun existingJapaneseLexemeAndHistoryAreReusedWhenNewSongUsesImportedHead() = runBlocking {
        importDictionary(
            dictionaryRows(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "心臓,ja,名詞,心脏,,しんぞう\n",
            ),
        )
        val first = importSong(listOf(spec("心臓の音", "ja")))
        service.finishInitialPass(first.trackId, first.versionUuid) as LexemeExtractionResult.Extracted
        val organBefore = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        assertNull(organBefore.baseMeaning)
        assertNull(organBefore.reading)
        assertNull(organBefore.partOfSpeech)
        assertNull(organBefore.meaningSource)

        userContentRepository.setNote(organBefore.lexemeId, "保留笔记")
        userContentRepository.addTag(organBefore.lexemeId, "N2")
        userContentRepository.setFamiliarity(organBefore.lexemeId, Familiarity.LEARNING)
        userContentRepository.setOverride(organBefore.lexemeId, UserOverrideField.MEANING, "我的心脏")
        val reviewState = ReviewStateEntity(
            lexemeId = organBefore.lexemeId,
            lastRating = "KNOW",
            lastReviewedAt = 300L,
            dueAt = 3_000L,
            reviewCount = 2,
            updatedAt = 300L,
        )
        database.reviewStateDao().upsertState(reviewState)

        val second = importSong(listOf(spec("心臓と心臓", "ja")))
        service.finishInitialPass(second.trackId, second.versionUuid) as LexemeExtractionResult.Extracted

        val organAfter = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        assertEquals(organBefore.lexemeId, organAfter.lexemeId)
        assertEquals(organBefore.externalUuid, organAfter.externalUuid)
        assertEquals(organBefore.createdAt, organAfter.createdAt)
        assertEquals(1, lexemeDao.lexemes().count { it.language == "ja" && it.normalizedForm == "心臓" })
        val organOccurrences = lexemeDao.occurrences().filter { it.lexemeId == organAfter.lexemeId }
        assertEquals(3, organOccurrences.size)
        assertEquals(
            listOf(0 to 2, 0 to 2, 3 to 5),
            organOccurrences.map { it.utf16Start to it.utf16End }.sortedWith(
                compareBy({ it.first }, { it.second }),
            ),
        )
        assertTrue(organOccurrences.all { it.contextualMeaning == null && it.provenance == null })
        assertEquals(reviewState, database.reviewStateDao().stateFor(organAfter.lexemeId))
        assertEquals("保留笔记", userContentRepository.observeContent(organAfter.lexemeId).first()?.note)
        assertEquals(
            Familiarity.LEARNING,
            userContentRepository.observeContent(organAfter.lexemeId).first()?.familiarity,
        )
        assertEquals(listOf("n2"), userContentRepository.observeTags(organAfter.lexemeId).first())
        assertEquals(
            "我的心脏",
            userContentRepository.observeOverride(organAfter.lexemeId, UserOverrideField.MEANING).first(),
        )

        // Imported fields resolve as fallback without being copied into the built-in columns.
        val imported = importedLexemeFields(
            lexemeDao.observeImportedSenseRows("ja", "心臓").first(),
        )
        val resolved = resolveLexemeFields(
            language = "ja",
            builtInMeaning = organAfter.baseMeaning,
            builtInIpa = organAfter.ipa,
            builtInReading = organAfter.reading,
            builtInPartOfSpeech = organAfter.partOfSpeech,
            meaningOverride = "我的心脏",
            ipaOverride = null,
            readingOverride = null,
            imported = imported,
        )
        assertEquals(FieldOrigin.USER_CORRECTION, resolved.meaning.origin)
        assertEquals("しんぞう", resolved.pronunciation.value)
        assertEquals(FieldOrigin.IMPORTED, resolved.pronunciation.origin)
        assertEquals(FieldOrigin.IMPORTED, resolved.partOfSpeech.origin)

        database.close()
        database = openDatabase()
        bindDatabase()
        assertEquals(3, lexemeDao.occurrences().count { it.lexemeId == organAfter.lexemeId })
        assertEquals(reviewState, database.reviewStateDao().stateFor(organAfter.lexemeId))
        assertEquals("保留笔记", userContentRepository.observeContent(organAfter.lexemeId).first()?.note)
    }

    private fun openDatabase(): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()

    private fun bindDatabase() {
        lexemeDao = database.lexemeDao()
        trackDao = database.trackDao()
        packDao = database.languagePackDao()
        service = LexemeExtractionService(
            lexemeDao = lexemeDao,
            languagePackRepository = LanguagePackRepositoryImpl(packDao),
            registry = LanguagePackRegistry(),
        )
        source = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
            database,
        )
        userContentRepository = UserContentRepositoryImpl(database.userContentDao(), lexemeDao)
    }

    private fun dictionaryRows(
        source: String,
        mapping: VocabularyColumnMapping = VocabularyColumnMapping(
            headword = 0,
            language = 1,
            partOfSpeech = 2,
            meaning = 3,
            ipa = 4,
            kana = 5,
        ),
        defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    ): List<VocabularyValidRow> {
        val preview = previewVocabularyImport(
            source,
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = false),
                mapping = mapping,
                defaultLanguage = defaultLanguage,
            ),
        )
        assertTrue("unexpected preview blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertTrue("unexpected rejected rows: ${preview.rejectedRows}", preview.rejectedRows.isEmpty())
        return preview.validRows
    }

    private suspend fun importDictionary(rows: List<VocabularyValidRow>) {
        val repository = RoomVocabularyDictionaryImportRepository(database)
        val plan = repository.plan(rows)
        val outcome = repository.apply(plan)
        assertTrue(
            "dictionary import failed: $outcome",
            outcome is VocabularyDictionaryApplyOutcome.Applied,
        )
    }

    private fun membershipRows(
        source: String,
        mapping: VocabularyColumnMapping = VocabularyColumnMapping(headword = 0, language = 1),
        destinationGroup: String? = "IELTS",
        defaultLanguage: SupportedLanguage = SupportedLanguage.ENGLISH,
    ): List<VocabularyValidRow> {
        val preview = previewVocabularyImport(
            source,
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = false, membership = true),
                mapping = mapping,
                defaultLanguage = defaultLanguage,
                destinationGroup = destinationGroup,
            ),
        )
        assertTrue("unexpected preview blockers: ${preview.blockers}", preview.blockers.isEmpty())
        assertTrue("unexpected rejected rows: ${preview.rejectedRows}", preview.rejectedRows.isEmpty())
        return preview.validRows
    }

    private suspend fun importMemberships(rows: List<VocabularyValidRow>) {
        val repository = RoomVocabularyMembershipRepository(database)
        val plan = repository.plan(rows)
        val outcome = repository.apply(plan)
        assertTrue(
            "membership import failed: $outcome",
            outcome is VocabularyMembershipApplyOutcome.Applied,
        )
    }

    private data class ImportedSong(
        val trackId: Long,
        val versionUuid: String,
    )

    private data class LineSpec(
        val text: String,
        val language: String?,
        val translation: String? = null,
    )

    private fun spec(
        text: String,
        language: String?,
        translation: String? = null,
    ) = LineSpec(text, language, translation)

    private fun externalSuffix(): String = System.nanoTime().toString()

    private fun song(external: String) = TrackEntity(
        externalUuid = external,
        title = "Ticket 18 fixture",
        artist = "Fixture Artist",
        durationMs = 40_000L,
        primaryLanguage = "en",
        isMixedLanguage = false,
        sourceFingerprint = "fingerprint-$external",
        createdAt = 1_700_000_000_000L,
    )

    private fun lineEntity(
        trackId: Long,
        versionUuid: String,
        order: Int,
        text: String,
        language: String?,
        translation: String? = null,
    ) = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineOrder = order,
        rawStartTimeMs = 1_000L * order,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = text,
        startTimeMs = 1_000L * order,
        endTimeMs = 1_000L * (order + 1),
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        translationText = translation,
    )

    private suspend fun importSong(specs: List<LineSpec>): ImportedSong {
        val external = "import-${externalSuffix()}"
        val versionUuid = UUID.randomUUID().toString()
        val lines = specs.mapIndexed { index, spec ->
            lineEntity(
                trackId = 0L,
                versionUuid = versionUuid,
                order = index + 1,
                text = spec.text,
                language = spec.language,
                translation = spec.translation,
            )
        }
        val languages = pendingRecognitionLanguages(lines)
        val track = song(external).copy(
            primaryLanguage = languages.firstOrNull() ?: specs.firstOrNull()?.language,
            isMixedLanguage = languages.size > 1,
        )
        val media = MediaSourceEntity(
            trackId = 0L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = "content://fixture/$external",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "PERSISTED",
            permissionDetail = null,
            createdAt = 1_700_000_000_000L,
        )
        val version = LyricVersionEntity(
            versionUuid = versionUuid,
            trackId = 0L,
            displayName = "Imported V1",
            fileName = "v1.lrc",
            primaryLanguage = track.primaryLanguage,
            isMixedLanguage = track.isMixedLanguage,
            splitRule = LYRIC_SPLIT_RULE_NONE,
            separator = null,
            contentFingerprint = null,
            createdAt = 1_700_000_000_000L,
        )
        val outcome = trackDao.persistIfAbsentWithSource(
            track = track,
            mediaSource = media,
            lyricLines = lines,
            version = version,
            sourceText = "source-$external",
        )
        val saved = outcome as TrackPersistOutcome.Saved
        return ImportedSong(saved.trackId, versionUuid)
    }

    private fun reviewed(sourceText: String): ReviewedLyrics =
        ReviewedLyricsBuilder.build(
            sourceText = sourceText,
            audioFileName = "fixture.mp3",
            lyricsFileName = "fixture.lrc",
            primaryLanguage = "en",
            isMixedLanguage = true,
            splitRule = LYRIC_SPLIT_RULE_NONE,
            separator = null,
        )

    private suspend fun pending(versionUuid: String): List<String> =
        lexemeDao.pendingExtractionLanguages(versionUuid)
}
