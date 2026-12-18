package com.lyricautopsy.app.lexicon

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LanguagePackCatalog
import com.lyricautopsy.app.data.LanguagePackDao
import com.lyricautopsy.app.data.LanguagePackInstallationState
import com.lyricautopsy.app.data.LanguagePackRepositoryImpl
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LexemeWriteOutcome
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PendingLexemeExtractionEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.pendingRecognitionLanguages
import com.lyricautopsy.app.library.LyricVersionAddOutcome
import com.lyricautopsy.app.library.LyricVersionSwitchOutcome
import com.lyricautopsy.app.library.RoomLyricVersionManagementSource
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.model.SupportedLanguage
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 02 · T09/T12 · Database §5: first recognition runs once per new Lyric
 * version and original line language, automatic callers consume only explicit
 * pending work, and a stale or competing pass can never revise committed
 * Occurrences, clips or schedules.
 */
@RunWith(AndroidJUnit4::class)
class LexemeFirstRecognitionTest {
    private lateinit var databaseName: String
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var lexemeDao: LexemeDao
    private lateinit var trackDao: TrackDao
    private lateinit var packDao: LanguagePackDao
    private lateinit var service: LexemeExtractionService
    private lateinit var source: RoomLyricVersionManagementSource

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun createDatabase() {
        databaseName = "ticket02-${UUID.randomUUID()}.db"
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
    fun firstImportSchedulesPendingRowsPerOriginalLanguageAndIgnoresTranslations() = runBlocking {
        val translated = importSong(
            listOf(
                spec("Every memory seems to linger in the dark.", "en", translation = "日语译文"),
                spec("日本語だけの訳", null, translation = "日语译文"),
                spec("Ceci est une ligne", "fr", translation = "日语译文"),
            ),
        )
        assertEquals(listOf("en"), pending(translated.versionUuid))
        assertEquals(listOf(translated.versionUuid to "en"), allPendingRows())

        val first = service.finishInitialPass(translated.trackId, translated.versionUuid)
        first as LexemeExtractionResult.Extracted
        assertTrue(first.occurrenceCount > 0)
        assertTrue(lexemeDao.occurrences().all { it.language == "en" })
        assertNull(lexemeDao.findLexeme("ja", "日本語だけの訳"))
        assertTrue(pending(translated.versionUuid).isEmpty())

        val mixed = importSong(
            listOf(
                spec("I still linger in the silence.", "en"),
                spec("君の声がまだ心に残っている。", "ja"),
            ),
        )
        assertEquals(listOf("en", "ja"), pending(mixed.versionUuid))
        assertEquals(
            listOf(mixed.versionUuid to "en", mixed.versionUuid to "ja"),
            allPendingRows().filter { it.first == mixed.versionUuid },
        )
    }

    @Test
    fun addingAndReparsingVersionsSchedulePendingRowsOnlyForTheNewVersion() = runBlocking {
        val external = "add-${externalSuffix()}"
        val trackId = trackDao.insertTrack(song(external = external))
        val firstReviewed = reviewed(
            "[00:01.00]Every memory seems to linger\n[00:03.00]昨日の約束が胸に残っている。\n",
        )
        val added = source.addVersion(trackId, external, firstReviewed) as LyricVersionAddOutcome.Added
        assertEquals(listOf("en", "ja"), pending(added.versionUuid))
        assertEquals(
            listOf(added.versionUuid to "en", added.versionUuid to "ja"),
            allPendingRows(),
        )

        service.finishInitialPass(trackId, added.versionUuid) as LexemeExtractionResult.Extracted
        assertTrue(allPendingRows().isEmpty())

        val snapshot = requireNotNull(source.reparseSource(trackId, added.versionUuid))
        val reparsedReviewed = reviewed(
            "[00:01.00]A new line to linger on\n[00:03.00]明日の約束が胸に残っている。\n",
        )
        val reparsed = source.reparseVersion(
            trackId,
            added.versionUuid,
            snapshot,
            reparsedReviewed,
        ) as LyricVersionAddOutcome.Added
        assertNotEquals(added.versionUuid, reparsed.versionUuid)
        assertEquals(listOf("en", "ja"), pending(reparsed.versionUuid))
        assertTrue(pending(added.versionUuid).isEmpty())

        service.finishInitialPass(trackId, reparsed.versionUuid) as LexemeExtractionResult.Extracted
        val switched = source.switchVersion(trackId, reparsed.versionUuid, added.versionUuid)
        assertTrue(switched is LyricVersionSwitchOutcome.Switched)
        assertTrue(allPendingRows().isEmpty())
        assertEquals(
            LexemeExtractionResult.NoPendingWork(trackId, added.versionUuid),
            service.finishInitialPass(trackId, added.versionUuid),
        )
    }

    @Test
    fun existingZeroHitAndPopulatedVersionsStayUnchangedOnStartupDetailAndActivation() = runBlocking {
        val existing = seedExistingSong(
            listOf(
                spec("Every memory seems to linger in the dark.", "en"),
                spec("日本語の訳", null, translation = "日本語の訳"),
            ),
        )
        val seedLexemeId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "restored-linger",
                language = "en",
                normalizedForm = "linger",
                displayForm = "linger",
                partOfSpeech = "verb",
                ipa = "/ˈlɪŋɡər/",
                baseMeaning = "old",
                meaningSource = "DICTIONARY",
                createdAt = 1L,
            ),
        )
        val line = lexemeDao.lyricLinesForVersion(existing.trackId, existing.versionUuid).first()
        val start = line.normalizedText.indexOf("linger")
        val occurrenceId = lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = seedLexemeId,
                    lyricLineId = line.lyricLineId,
                    language = "en",
                    surface = "linger",
                    utf16Start = start,
                    utf16End = start + "linger".length,
                    contextualMeaning = "old",
                    provenance = "DICTIONARY",
                    createdAt = 1L,
                ),
            ),
        ).single()
        val reviewState = ReviewStateEntity(
            lexemeId = seedLexemeId,
            lastRating = "KNOW",
            lastReviewedAt = 500L,
            dueAt = 900L,
            reviewCount = 2,
            updatedAt = 500L,
        )
        database.reviewStateDao().upsertState(reviewState)
        val lexemesBefore = lexemeDao.lexemes()
        val occurrencesBefore = lexemeDao.occurrences()
        assertTrue(allPendingRows().isEmpty())

        val backfill = DefaultLibraryLexemeBackfill(trackDao, service).backfillAll()
        assertEquals(0, backfill.failedTrackCount)
        assertEquals(
            LexemeExtractionResult.NoPendingWork(existing.trackId, existing.versionUuid),
            service.finishInitialPass(existing.trackId, existing.versionUuid),
        )

        // Activating another existing version with no pending row changes nothing.
        val secondVersion = database.lyricVersionDao().createVersion(
            trackId = existing.trackId,
            displayName = "Existing B",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            existing.trackId,
            secondVersion,
            listOf(
                lineEntity(existing.trackId, secondVersion, 1, "I still linger in the silence.", "en"),
            ),
        )
        val switched = source.switchVersion(existing.trackId, existing.versionUuid, secondVersion)
        assertTrue(switched is LyricVersionSwitchOutcome.Switched)
        assertEquals(
            LexemeExtractionResult.NoPendingWork(existing.trackId, secondVersion),
            service.finishInitialPass(existing.trackId, secondVersion),
        )
        val back = source.switchVersion(existing.trackId, secondVersion, existing.versionUuid)
        assertTrue(back is LyricVersionSwitchOutcome.Switched)
        assertEquals(
            LexemeExtractionResult.NoPendingWork(existing.trackId, existing.versionUuid),
            service.finishInitialPass(existing.trackId, existing.versionUuid),
        )

        assertEquals(lexemesBefore, lexemeDao.lexemes())
        assertEquals(occurrencesBefore, lexemeDao.occurrences())
        assertEquals(occurrenceId, lexemeDao.occurrences().single().occurrenceId)
        assertEquals(reviewState, database.reviewStateDao().stateFor(seedLexemeId))
        assertTrue(allPendingRows().isEmpty())

        // A zero-hit upgraded/restored version also has no inferred pending work.
        val zeroHit = seedExistingSong(listOf(spec("the and to", "en")))
        assertEquals(
            LexemeExtractionResult.NoPendingWork(zeroHit.trackId, zeroHit.versionUuid),
            service.finishInitialPass(zeroHit.trackId, zeroHit.versionUuid),
        )
        val zeroLineIds = lexemeDao.lyricLinesForVersion(zeroHit.trackId, zeroHit.versionUuid)
            .map { it.lyricLineId }
            .toSet()
        assertTrue(lexemeDao.occurrences().none { it.lyricLineId in zeroLineIds })
        assertTrue(allPendingRows().isEmpty())
        assertEquals(0, DefaultLibraryLexemeBackfill(trackDao, service).backfillAll().failedTrackCount)
        assertTrue(lexemeDao.occurrences().none { it.lyricLineId in zeroLineIds })
    }

    @Test
    fun zeroHitPendingPassCompletesAndConsumesItsPendingRow() = runBlocking {
        val song = importSong(listOf(spec("the and to", "en")))
        assertEquals(listOf("en"), pending(song.versionUuid))

        val result = service.finishInitialPass(song.trackId, song.versionUuid)
        result as LexemeExtractionResult.Extracted
        assertEquals(1, result.lineCount)
        assertEquals(0, result.lexemeCount)
        assertEquals(0, result.occurrenceCount)
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())
        assertTrue(pending(song.versionUuid).isEmpty())

        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, song.versionUuid),
            service.finishInitialPass(song.trackId, song.versionUuid),
        )
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())
    }

    @Test
    fun unavailablePackLeavesOnlyItsLanguagePendingAndRetryCompletesWithoutDuplicates() = runBlocking {
        makePackMissing("en")
        val song = importSong(
            listOf(
                spec("Every memory seems to linger in the dark.", "en"),
                spec("君の声がまだ心に残っている。", "ja"),
            ),
        )
        assertEquals(listOf("en", "ja"), pending(song.versionUuid))

        val partial = service.finishInitialPass(song.trackId, song.versionUuid)
        partial as LexemeExtractionResult.Extracted
        assertEquals(listOf(SupportedLanguage.ENGLISH), partial.skippedLanguages)
        assertEquals(listOf("en"), pending(song.versionUuid))
        assertNull(lexemeDao.findLexeme("en", "linger"))
        assertNotNull(lexemeDao.findLexeme("ja", "残る"))
        val jaOccurrences = lexemeDao.occurrences().filter { it.language == "ja" }
        assertTrue(jaOccurrences.isNotEmpty())
        assertTrue(lexemeDao.occurrences().none { it.language == "en" })

        database.openHelper.writableDatabase.execSQL(
            "UPDATE language_packs SET installationState = 'INSTALLED' WHERE language = 'en'",
        )
        val retried = service.finishInitialPass(song.trackId, song.versionUuid)
        retried as LexemeExtractionResult.Extracted
        assertEquals(emptyList<SupportedLanguage>(), retried.skippedLanguages)
        assertTrue(retried.occurrenceCount > 0)
        assertTrue(pending(song.versionUuid).isEmpty())
        assertNotNull(lexemeDao.findLexeme("en", "linger"))
        assertEquals(jaOccurrences.size, lexemeDao.occurrences().count { it.language == "ja" })
        assertEquals(
            lexemeDao.occurrences().size,
            lexemeDao.occurrences()
                .map { Triple(it.lexemeId, it.lyricLineId, it.utf16Start) }
                .distinct()
                .size,
        )
        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, song.versionUuid),
            service.finishInitialPass(song.trackId, song.versionUuid),
        )
    }

    @Test
    fun missingOnlyPackReportsExplicitlyAndKeepsPendingRetryable() = runBlocking {
        makePackMissing("en")
        val song = importSong(listOf(spec("Every memory seems to linger in the dark.", "en")))

        val result = service.finishInitialPass(song.trackId, song.versionUuid)

        assertEquals(
            LexemeExtractionResult.LanguagePackNotInstalled(SupportedLanguage.ENGLISH),
            result,
        )
        assertEquals(listOf("en"), pending(song.versionUuid))
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())
    }

    @Test
    fun failedTransactionRollsBackAndRetryCreatesNoDuplicates() = runBlocking {
        val song = importSong(listOf(spec("Linger, linger", "en")))
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_pending_consume BEFORE DELETE ON pending_lexeme_extractions " +
                "BEGIN SELECT RAISE(ABORT, 'injected pending consume failure'); END",
        )
        try {
            val failure = runCatching { service.finishInitialPass(song.trackId, song.versionUuid) }
            assertTrue(failure.isFailure)
            assertEquals(listOf("en"), pending(song.versionUuid))
            assertTrue(lexemeDao.lexemes().isEmpty())
            assertTrue(lexemeDao.occurrences().isEmpty())
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_pending_consume")
        }

        val retried = service.finishInitialPass(song.trackId, song.versionUuid)
        retried as LexemeExtractionResult.Extracted
        assertEquals(2, retried.occurrenceCount)
        assertEquals(1, lexemeDao.lexemes().size)
        assertEquals(2, lexemeDao.occurrences().size)
        assertTrue(pending(song.versionUuid).isEmpty())
        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, song.versionUuid),
            service.finishInitialPass(song.trackId, song.versionUuid),
        )
        assertEquals(2, lexemeDao.occurrences().size)
    }

    @Test
    fun competingCallerOnlyOneCommitsOccurrencesAndConsumesPendingWork() = runBlocking {
        val song = importSong(listOf(spec("Every memory seems to linger in the dark.", "en")))
        val competitor = LexemeExtractionService(
            lexemeDao,
            LanguagePackRepositoryImpl(packDao),
            LanguagePackRegistry(),
        )
        var competitorResult: LexemeExtractionResult? = null
        val triggered = AtomicBoolean(false)
        val hooked = object : LexemeDao by lexemeDao {
            override suspend fun importedHeadwordsFor(language: String): List<String> {
                val heads = lexemeDao.importedHeadwordsFor(language)
                if (triggered.compareAndSet(false, true)) {
                    competitorResult = competitor.finishInitialPass(song.trackId, song.versionUuid)
                }
                return heads
            }
        }
        val raced = LexemeExtractionService(
            hooked,
            LanguagePackRepositoryImpl(packDao),
            LanguagePackRegistry(),
        )

        val result = raced.finishInitialPass(song.trackId, song.versionUuid)

        assertEquals(LexemeExtractionResult.NoPendingWork(song.trackId, song.versionUuid), result)
        val committed = competitorResult as LexemeExtractionResult.Extracted
        assertTrue(committed.occurrenceCount > 0)
        assertEquals(committed.occurrenceCount, lexemeDao.occurrences().size)
        assertTrue(pending(song.versionUuid).isEmpty())
        assertEquals(
            lexemeDao.occurrences().size,
            lexemeDao.occurrences()
                .map { Triple(it.lexemeId, it.lyricLineId, it.utf16Start) }
                .distinct()
                .size,
        )
        assertEquals(
            LexemeExtractionResult.NoPendingWork(song.trackId, song.versionUuid),
            raced.finishInitialPass(song.trackId, song.versionUuid),
        )
        assertEquals(committed.occurrenceCount, lexemeDao.occurrences().size)
    }

    @Test
    fun versionSwitchBeforeCommitRejectsStalePassAndPreservesBothVersionsWork() = runBlocking {
        val song = importSong(listOf(spec("Every memory seems to linger in the dark.", "en")))
        val versionA = song.versionUuid
        val versionB = database.lyricVersionDao().createVersion(
            trackId = song.trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            song.trackId,
            versionB,
            listOf(
                lineEntity(song.trackId, versionB, 1, "I still linger in the silence.", "en"),
            ),
        )
        lexemeDao.insertPendingExtractions(
            listOf(PendingLexemeExtractionEntity(versionB, "en")),
        )
        val stateDao = database.trackLyricStateDao()
        val switched = AtomicBoolean(false)
        val hooked = object : LexemeDao by lexemeDao {
            override suspend fun importedHeadwordsFor(language: String): List<String> {
                val heads = lexemeDao.importedHeadwordsFor(language)
                if (switched.compareAndSet(false, true)) {
                    assertEquals(1, stateDao.activate(song.trackId, versionA, versionB))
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
        assertTrue(lexemeDao.occurrences().isEmpty())
        assertEquals(listOf("en"), pending(versionA))
        assertEquals(listOf("en"), pending(versionB))

        val bLines = lexemeDao.lyricLinesForVersion(song.trackId, versionB)
            .map { it.lyricLineId }
            .toSet()
        val activeB = service.finishInitialPass(song.trackId, versionB)
        activeB as LexemeExtractionResult.Extracted
        assertTrue(activeB.occurrenceCount > 0)
        assertTrue(lexemeDao.occurrences().all { it.lyricLineId in bLines })
        assertTrue(pending(versionB).isEmpty())
        assertEquals(listOf("en"), pending(versionA))
        val bOccurrenceCount = lexemeDao.occurrences().size

        assertEquals(1, stateDao.activate(song.trackId, versionB, versionA))
        val activeA = service.finishInitialPass(song.trackId, versionA)
        activeA as LexemeExtractionResult.Extracted
        assertTrue(activeA.occurrenceCount > 0)
        assertTrue(pending(versionA).isEmpty())
        val aLines = lexemeDao.lyricLinesForVersion(song.trackId, versionA)
            .map { it.lyricLineId }
            .toSet()
        assertTrue(lexemeDao.occurrences().any { it.lyricLineId in aLines })
        assertEquals(bOccurrenceCount, lexemeDao.occurrences().count { it.lyricLineId in bLines })
    }

    @Test
    fun oldClipPointersAndSchedulesSurviveReopeningAndNewVersionProcessing() = runBlocking {
        val existing = seedExistingSong(
            listOf(spec("Every memory seems to linger in the dark.", "en")),
        )
        val versionA = existing.versionUuid
        // Seed the pre-existing version's Occurrences explicitly; it has no pending row.
        val seeded = service.extractTrack(existing.trackId, versionA) as LexemeExtractionResult.Extracted
        assertTrue(seeded.occurrenceCount > 0)
        val linger = requireNotNull(lexemeDao.findLexeme("en", "linger"))
        val lineA = lexemeDao.lyricLinesForVersion(existing.trackId, versionA).single()
        val occurrenceA = lexemeDao.occurrencesForLine(lineA.lyricLineId)
            .first { it.lexemeId == linger.lexemeId }
        val clip = PracticeClipEntity(
            externalUuid = "clip-${UUID.randomUUID()}",
            trackId = existing.trackId,
            sourceVersionUuid = versionA,
            lyricLineId = lineA.lyricLineId,
            lineKey = lineA.lineKey,
            lineOrder = lineA.lineOrder,
            contextText = lineA.normalizedText,
            occurrenceId = occurrenceA.occurrenceId,
            utf16Start = occurrenceA.utf16Start,
            utf16End = occurrenceA.utf16End,
            selectedText = occurrenceA.surface,
            name = "old clip",
            startMs = 1_000L,
            endMs = 2_000L,
            source = PRACTICE_CLIP_SOURCE_SONG,
            estimated = false,
            createdAt = 1_700_000_000_500L,
        )
        database.practiceClipDao().insert(clip)
        val savedClip = database.practiceClipDao().observeTrackClips(existing.trackId).first().single()
        val reviewState = ReviewStateEntity(
            lexemeId = linger.lexemeId,
            lastRating = "KNOW",
            lastReviewedAt = 500L,
            dueAt = 999L,
            reviewCount = 2,
            updatedAt = 500L,
        )
        database.reviewStateDao().upsertState(reviewState)
        val content = UserLexemeContentEntity(
            lexemeId = linger.lexemeId,
            note = "keep",
            familiarity = Familiarity.LEARNING.storageKey,
            hidden = false,
            updatedAt = 500L,
        )
        database.userContentDao().upsertContent(content)

        // Startup and detail entry find no pending work for the existing version.
        assertEquals(0, DefaultLibraryLexemeBackfill(trackDao, service).backfillAll().failedTrackCount)
        assertEquals(
            LexemeExtractionResult.NoPendingWork(existing.trackId, versionA),
            service.finishInitialPass(existing.trackId, versionA),
        )

        // A newly added version gets its own pending pass; old data is preserved.
        val added = source.addVersion(
            existing.trackId,
            versionA,
            reviewed("[00:01.00]I still linger in the silence.\n"),
        ) as LyricVersionAddOutcome.Added
        assertEquals(listOf("en"), pending(added.versionUuid))
        val passB = service.finishInitialPass(existing.trackId, added.versionUuid)
        passB as LexemeExtractionResult.Extracted
        assertTrue(passB.occurrenceCount > 0)
        assertTrue(pending(added.versionUuid).isEmpty())
        val lingerAfter = requireNotNull(lexemeDao.findLexeme("en", "linger"))
        assertEquals(linger.lexemeId, lingerAfter.lexemeId)
        assertEquals(1, lexemeDao.lexemes().count { it.language == "en" && it.normalizedForm == "linger" })
        assertTrue(
            lexemeDao.occurrences().any {
                it.occurrenceId == occurrenceA.occurrenceId &&
                    it.lyricLineId == lineA.lyricLineId
            },
        )
        val bLines = lexemeDao.lyricLinesForVersion(existing.trackId, added.versionUuid)
            .map { it.lyricLineId }
            .toSet()
        assertTrue(
            lexemeDao.occurrences().any {
                it.lyricLineId in bLines && it.lexemeId == linger.lexemeId
            },
        )

        // Reopen the database and Song: clip pointer, schedule and note survive.
        database.close()
        database = openDatabase()
        bindDatabase()
        val clipAfterReopen = database.practiceClipDao().observeTrackClips(existing.trackId).first().single()
        assertEquals(savedClip, clipAfterReopen)
        assertEquals(occurrenceA.occurrenceId, clipAfterReopen.occurrenceId)
        assertEquals(reviewState, database.reviewStateDao().stateFor(linger.lexemeId))
        assertEquals(content, database.userContentDao().content(linger.lexemeId))

        val switchedBack = source.switchVersion(existing.trackId, added.versionUuid, versionA)
        assertTrue(switchedBack is LyricVersionSwitchOutcome.Switched)
        assertEquals(
            LexemeExtractionResult.NoPendingWork(existing.trackId, versionA),
            service.finishInitialPass(existing.trackId, versionA),
        )
        assertEquals(savedClip, database.practiceClipDao().observeTrackClips(existing.trackId).first().single())
        assertEquals(reviewState, database.reviewStateDao().stateFor(linger.lexemeId))
        // The inactive new version is not reprocessed; it has no pending row.
        assertEquals(
            LexemeExtractionResult.VersionNotActive(existing.trackId, added.versionUuid),
            service.finishInitialPass(existing.trackId, added.versionUuid),
        )
    }

    @Test
    fun importedDictionaryHeadsExtendFirstPassButGroupMembershipsDoNot() = runBlocking {
        val writable = database.openHelper.writableDatabase
        writable.execSQL(
            "INSERT INTO vocabulary_entries (language, normalizedForm, displayForm, searchKey) " +
                "VALUES ('ja', '心臓', '心臓', 'しんぞう')",
        )
        writable.execSQL(
            "INSERT INTO vocabulary_groups (language, groupKey, displayName, selected) " +
                "VALUES ('ja', 'N2', 'N2', 0)",
        )
        writable.execSQL(
            "INSERT INTO vocabulary_memberships (language, groupKey, normalizedForm) " +
                "VALUES ('ja', 'N2', '鼓膜')",
        )
        val song = importSong(listOf(spec("心臓と鼓膜の音", "ja")))
        assertEquals(listOf("ja"), pending(song.versionUuid))

        val result = service.finishInitialPass(song.trackId, song.versionUuid)
        result as LexemeExtractionResult.Extracted
        assertTrue(result.occurrenceCount > 0)
        val heart = requireNotNull(lexemeDao.findLexeme("ja", "心臓"))
        val hit = lexemeDao.occurrences().single { it.lexemeId == heart.lexemeId }
        assertEquals("心臓", hit.surface)
        assertEquals(0, hit.utf16Start)
        assertEquals(2, hit.utf16End)
        // Group membership alone supplies no recognition candidate.
        assertNull(lexemeDao.findLexeme("ja", "鼓膜"))
        // The longer imported exact match replaced the shorter built-in 心.
        assertTrue(lexemeDao.occurrences().none { it.surface == "心" })
        assertTrue(pending(song.versionUuid).isEmpty())
    }

    @Test
    fun dictionaryRevisionChangeBeforeCommitLeavesPendingRetryable() = runBlocking {
        val song = importSong(listOf(spec("Linger now", "en")))
        val changed = AtomicBoolean(false)
        val hooked = object : LexemeDao by lexemeDao {
            override suspend fun importedHeadwordsFor(language: String): List<String> {
                val heads = lexemeDao.importedHeadwordsFor(language)
                if (changed.compareAndSet(false, true)) {
                    database.openHelper.writableDatabase.execSQL(
                        "INSERT OR REPLACE INTO vocabulary_language_state " +
                            "(language, scopeMode, dictionaryRevision) VALUES ('en', 'ALL', 1)",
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
        assertEquals(listOf("en"), pending(song.versionUuid))
        assertTrue(lexemeDao.lexemes().isEmpty())
        assertTrue(lexemeDao.occurrences().isEmpty())

        val retried = service.finishInitialPass(song.trackId, song.versionUuid)
        retried as LexemeExtractionResult.Extracted
        assertTrue(retried.occurrenceCount > 0)
        assertTrue(pending(song.versionUuid).isEmpty())
    }

    @Test
    fun nullDictionaryRefreshDoesNotClearStoredLexemeFields() = runBlocking {
        val song = importSong(listOf(spec("Linger now", "en")))
        service.finishInitialPass(song.trackId, song.versionUuid) as LexemeExtractionResult.Extracted
        val before = requireNotNull(lexemeDao.findLexeme("en", "linger"))
        assertNotNull(before.ipa)
        assertNotNull(before.baseMeaning)
        assertNotNull(before.partOfSpeech)
        assertNotNull(before.meaningSource)

        val outcome = lexemeDao.upsertLexemesForVersion(
            song.trackId,
            song.versionUuid,
            listOf(
                LexemeWrite(
                    lexeme = LexemeEntity(
                        externalUuid = "null-refresh",
                        language = "en",
                        normalizedForm = "linger",
                        displayForm = "linger",
                        partOfSpeech = null,
                        ipa = null,
                        reading = null,
                        baseMeaning = null,
                        meaningSource = null,
                        createdAt = 2L,
                    ),
                    occurrences = emptyList(),
                ),
            ),
        )

        assertTrue(outcome is LexemeWriteOutcome.Written)
        val after = requireNotNull(lexemeDao.findLexeme("en", "linger"))
        assertEquals(before.lexemeId, after.lexemeId)
        assertEquals(before.partOfSpeech, after.partOfSpeech)
        assertEquals(before.ipa, after.ipa)
        assertEquals(before.baseMeaning, after.baseMeaning)
        assertEquals(before.meaningSource, after.meaningSource)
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
        title = "Ticket 02 fixture",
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

    /** Production first-import path: persistIfAbsentWithSource schedules pending work. */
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

    /** Restored/upgraded fixture: a version with confirmed lines but no pending row. */
    private suspend fun seedExistingSong(specs: List<LineSpec>): ImportedSong {
        val external = "existing-${externalSuffix()}"
        val trackId = trackDao.insertTrack(song(external))
        val versionUuid = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionUuid,
            specs.mapIndexed { index, spec ->
                lineEntity(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    order = index + 1,
                    text = spec.text,
                    language = spec.language,
                    translation = spec.translation,
                )
            },
        )
        return ImportedSong(trackId, versionUuid)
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

    private fun allPendingRows(): List<Pair<String, String>> =
        database.openHelper.readableDatabase.query(
            "SELECT versionUuid, language FROM pending_lexeme_extractions " +
                "ORDER BY versionUuid, language",
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
            }
        }

    private suspend fun makePackMissing(tag: String) {
        packDao.insertIfAbsent(
            LanguagePackCatalog.descriptors(1L).map { pack ->
                if (pack.language == tag) {
                    pack.copy(installationState = LanguagePackInstallationState.MISSING.storageKey)
                } else {
                    pack
                }
            },
        )
    }
}
