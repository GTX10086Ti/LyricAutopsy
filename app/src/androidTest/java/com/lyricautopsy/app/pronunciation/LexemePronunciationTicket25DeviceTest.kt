package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.PronunciationTargetEntity
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.RoomLexemeLibraryRepository
import com.lyricautopsy.app.migration.DefaultMigrationImportService
import com.lyricautopsy.app.migration.InMemoryMigrationImportAudioStore
import com.lyricautopsy.app.migration.MigrationAppIdentity
import com.lyricautopsy.app.migration.MigrationAudioExportSource
import com.lyricautopsy.app.migration.MigrationAudioPackager
import com.lyricautopsy.app.migration.MigrationAudioReader
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportPrepared
import com.lyricautopsy.app.migration.MigrationImportRead
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.migration.MigrationPackageAssembler
import com.lyricautopsy.app.migration.MigrationPackageAssembly
import com.lyricautopsy.app.migration.MigrationPackageAssemblyResult
import com.lyricautopsy.app.migration.RoomMigrationGrammarExportSource
import com.lyricautopsy.app.migration.RoomMigrationLexemeExportSource
import com.lyricautopsy.app.migration.RoomMigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.RoomMigrationPronunciationTargetExportSource
import com.lyricautopsy.app.migration.RoomMigrationReviewExportSource
import com.lyricautopsy.app.migration.RoomMigrationTrackExportSource
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import com.lyricautopsy.app.migration.RoomMigrationVocabularyExportSource
import com.lyricautopsy.app.search.toFlaggedSearchResult
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyColumnMapping
import com.lyricautopsy.app.vocabulary.VocabularyImportConfiguration
import com.lyricautopsy.app.vocabulary.VocabularyImportUses
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.previewVocabularyImport
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Ticket 25: real file-backed Room journeys for detached dictionary annotations. */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket25DeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dbName: String
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var environment: AndroidPronunciationPackEnvironment

    @Before
    fun setUp() {
        val token = System.nanoTime().toString()
        dbName = "ticket25-$token.db"
        rootDir = File(context.filesDir, "ticket25-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket25-work-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = openDatabase(dbName)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        context.deleteDatabase(dbName)
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
    }

    private fun openDatabase(name: String): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()

    private fun flags(db: LyricAutopsyDatabase = database) = RoomPronunciationFlagRepository(
        database = db,
        pronunciationDao = db.pronunciationPackDao(),
        lexemeDao = db.lexemeDao(),
    )

    private fun resolver(
        db: LyricAutopsyDatabase = database,
        failureHook: () -> Unit = {},
    ) = RoomDetachedPronunciationResolutionRepository(
        database = db,
        lexemeLibraryRepository = RoomLexemeLibraryRepository(db),
        failureHook = failureHook,
    )

    private fun packs(db: LyricAutopsyDatabase = database) = PronunciationPackRepository(db, environment)

    /** Real CSV -> parser/preview -> Ticket 06 import repository apply. */
    private suspend fun importCsv(
        db: LyricAutopsyDatabase = database,
        csv: String,
    ) {
        val preview = previewVocabularyImport(
            rawText = csv,
            configuration = VocabularyImportConfiguration(
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = false),
                mapping = VocabularyColumnMapping(headword = 0, kana = 1, meaning = 2, partOfSpeech = 3),
                defaultLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        assertTrue("CSV rows must be valid: $preview", preview.validRows.size >= 1 && preview.rejectedRows.isEmpty())
        val repo = RoomVocabularyDictionaryImportRepository(db)
        val plan = repo.plan(preview.validRows)
        val outcome = repo.apply(plan)
        assertTrue("CSV import must apply: $outcome", outcome is com.lyricautopsy.app.vocabulary.VocabularyDictionaryApplyOutcome.Applied)
    }

    private suspend fun removeImportedDictionary(db: LyricAutopsyDatabase = database) {
        val packRepo = packs(db)
        val inventory = packRepo.removalInventory("ja")
        assertTrue(inventory.dictionaryAvailable)
        val outcome = packRepo.removeSelection(
            planPackRemoval(inventory, dictionary = true, packUuids = emptySet()),
        )
        assertTrue("expected removal, got $outcome", outcome is PackRemovalOutcome.Removed)
        assertEquals(0, (outcome as PackRemovalOutcome.Removed).summary.removedPacks)
        assertEquals(0, db.vocabularyDictionaryDao().countEntriesForLanguage("ja"))
    }

    private suspend fun seedLexeme(
        db: LyricAutopsyDatabase,
        uuid: String,
        form: String,
        reading: String?,
        meaning: String,
        defaultFlag: Int?,
        explicitId: Long = 0L,
    ): Long = db.lexemeDao().insertLexeme(
        LexemeEntity(
            lexemeId = explicitId,
            externalUuid = uuid,
            language = "ja",
            normalizedForm = form,
            displayForm = form,
            partOfSpeech = "名词",
            ipa = null,
            reading = reading,
            baseMeaning = meaning,
            meaningSource = null,
            createdAt = 1_700_000_000_000L,
            learnerCreated = true,
            recallCue = null,
            recognitionDefault = defaultFlag,
        ),
    )

    private fun seedPersonalRecording(
        db: LyricAutopsyDatabase,
        uuid: String,
        relativePath: String,
    ): File {
        val file = File(environment.pronunciationRoot(), relativePath).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        }
        runBlocking {
            db.pronunciationPackDao().insertRecordings(
                listOf(
                    PronunciationRecordingEntity(
                        recordingUuid = uuid,
                        packUuid = null,
                        sourceId = null,
                        normalizedForm = "夕凪",
                        readingKey = "ゆうなぎ",
                        label = "个人录音 $uuid",
                        sourceOrder = 0,
                        contentSha256 = uuid.padEnd(64, 'a').take(64),
                        byteSize = file.length(),
                        durationMs = 800L,
                        relativePath = relativePath,
                    ),
                ),
            )
        }
        assertTrue(file.exists())
        return file
    }

    private suspend fun linkRecording(
        db: LyricAutopsyDatabase,
        targetId: Long,
        uuid: String,
        preferred: Int?,
        sortOrder: Int = 0,
    ) {
        db.pronunciationPackDao().insertLink(
            PronunciationLinkEntity(
                targetId = targetId,
                recordingUuid = uuid,
                kind = "PERSONAL",
                customLabel = null,
                sortOrder = sortOrder,
                preferred = preferred,
            ),
        )
    }

    @Test
    fun removalSurvivesRestartAndMergeBackupRestoreWithSourceFlagAndNote() = runBlocking {
        importCsv(csv = "headword,reading,meaning,pos\n夕凪,ゆうなぎ,傍晚的海风,名词\n夜灯,よあかり,夜里的灯,名词")
        val dictOwner = LexemePronunciationOwner(0L, "ja", "夕凪", "ゆうなぎ")
        flags().saveFlagAndNote(dictOwner, "夕凪", flagged = true, readingNote = "yuunagi 像 yūnagi")
        val targetId = database.pronunciationPackDao().targetIdForOwner(dictOwner)!!
        val beforeRow = database.pronunciationPackDao().targetById(targetId)!!
        assertNull(beforeRow.lexemeId)
        assertEquals(PRONUNCIATION_DICTIONARY_BUILTIN, beforeRow.dictionarySource)

        removeImportedDictionary()
        val afterRemoval = database.pronunciationPackDao().targetById(targetId)!!
        assertEquals(beforeRow, afterRemoval)

        database.close()
        database = openDatabase(dbName)
        val detachedEntry = flags().observeFlaggedTargets().first().single()
        assertEquals(targetId, detachedEntry.targetId)
        assertNull(detachedEntry.lexemeId)
        assertTrue(detachedEntry.isDetached)
        assertTrue(detachedEntry.sourceRemoved)
        assertEquals("夕凪", detachedEntry.displayForm)
        assertEquals("yuunagi 像 yūnagi", detachedEntry.readingNote)
        assertTrue(filterFlaggedPronunciations(listOf(detachedEntry), "yuunagi").isNotEmpty())
        assertTrue(detachedEntry.toFlaggedSearchResult().detail.contains("原词典已移除"))
        assertTrue(detachedEntry.toFlaggedSearchResult().sourceRemoved)

        val backupBytes = assemblePackage(database).packageText.toByteArray(Charsets.UTF_8)
        val targetDbName = "ticket25-restore-${System.nanoTime()}.db"
        val dst = openDatabase(targetDbName)
        try {
            val localLexeme = seedLexeme(dst, "uuid-local", "残る", "のこる", "残留", 1, explicitId = 77)
            flags(dst).saveFlagAndNote(
                LexemePronunciationOwner(localLexeme, "ja", "残る", "のこる"), "残る", true, "本机原有备注",
            )
            val dstTargetsBefore = dst.pronunciationPackDao().allTargets().size
            val service = DefaultMigrationImportService(dst.migrationImportDao(), InMemoryMigrationImportAudioStore())
            for (round in 1..2) {
                val read = service.preview { ByteArrayInputStream(backupBytes) } as MigrationImportRead.Ready
                assertFalse(read.preview.isBlocked)
                service.confirm(
                    MigrationImportPrepared(read) { ByteArrayInputStream(backupBytes) },
                    MigrationImportMode.MERGE,
                )
                val entries = flags(dst).observeFlaggedTargets().first()
                assertEquals(2, entries.size)
                val restored = entries.single { it.isDictionaryOnly }
                assertTrue(restored.isDetached)
                assertEquals("夕凪", restored.displayForm)
                assertEquals("yuunagi 像 yūnagi", restored.readingNote)
                assertTrue(restored.toFlaggedSearchResult().detail.contains("原词典已移除"))
                assertEquals("本机原有备注", entries.single { !it.isDictionaryOnly }.readingNote)
                assertEquals(dstTargetsBefore + 1, dst.pronunciationPackDao().allTargets().size)
                // Restore never enrolls the detached dictionary head into lexemes or reviews.
                assertEquals(listOf(localLexeme), dst.lexemeDao().lexemes().map { it.lexemeId })
                assertTrue(dst.reviewStateDao().states().isEmpty())
                assertTrue(dst.migrationImportDao().recognitionDefaultViolations().isEmpty())
            }
            dst.close()
            val reopened = openDatabase(targetDbName)
            try {
                val persisted = flags(reopened).observeFlaggedTargets().first().single { it.isDictionaryOnly }
                assertTrue(persisted.isDetached)
                assertEquals("夕凪", persisted.displayForm)
                assertEquals("yuunagi 像 yūnagi", persisted.readingNote)
            } finally {
                reopened.close()
            }
        } finally {
            runCatching { dst.close() }
            context.deleteDatabase(targetDbName)
        }
    }

    @Test
    fun repeatedReimportReconnectsSameTargetAndPeerCreationOrLookupDoesNotMoveIt() = runBlocking {
        val csv = "headword,reading,meaning,pos\n夕凪,ゆうなぎ,傍晚的海风,名词"
        importCsv(csv = csv)
        val dictOwner = LexemePronunciationOwner(0L, "ja", "夕凪", "ゆうなぎ")
        flags().saveFlagAndNote(dictOwner, "夕凪", true, "reconnect-note")
        val originalTargetId = database.pronunciationPackDao().targetIdForOwner(dictOwner)!!
        removeImportedDictionary()

        // Lookup alone creates no row and moves nothing.
        assertEquals(originalTargetId, database.pronunciationPackDao().targetIdForOwner(dictOwner))
        assertEquals(1, database.pronunciationPackDao().allTargets().size)

        // Creating a same-headword lexeme elsewhere never moves the detached target.
        val library = RoomLexemeLibraryRepository(database)
        val created = library.create(NewLexemeDraft(language = "ja", headword = "夕凪", writtenReading = "ゆうなぎ"))
        assertTrue(created is com.lyricautopsy.app.library.LexemeCreationOutcome.Created)
        val peerId = (created as com.lyricautopsy.app.library.LexemeCreationOutcome.Created).lexemeId
        val detachedAfterPeer = database.pronunciationPackDao().targetById(originalTargetId)!!
        assertNull(detachedAfterPeer.lexemeId)
        assertTrue(detachedAfterPeer.flagged)
        assertEquals("reconnect-note", detachedAfterPeer.readingNote)
        assertTrue(flags().observeFlaggedTargets().first().single().isDetached)

        val lexemesBeforeReimport = database.lexemeDao().lexemes().size
        val reviewsBeforeReimport = database.reviewStateDao().states().size
        val targetsBeforeReimport = database.pronunciationPackDao().allTargets().size

        // Reimport twice: first reconnects the source, second is an idempotent repeat.
        for (attempt in 1..2) {
            importCsv(csv = csv)
            val entries = flags().observeFlaggedTargets().first()
            assertEquals(1, entries.size)
            val entry = entries.single()
            assertFalse(entry.sourceRemoved)
            assertFalse(entry.isDetached)
            assertNull(entry.lexemeId)
            assertEquals(originalTargetId, entry.targetId)
            assertEquals("夕凪", entry.displayForm)
            assertEquals("reconnect-note", entry.readingNote)
            assertEquals("ゆうなぎ", entry.reading)
            assertEquals(lexemesBeforeReimport, database.lexemeDao().lexemes().size)
            assertEquals(reviewsBeforeReimport, database.reviewStateDao().states().size)
            assertEquals(targetsBeforeReimport, database.pronunciationPackDao().allTargets().size)
            assertEquals(originalTargetId, database.pronunciationPackDao().targetIdForOwner(dictOwner))
        }
        assertEquals(1, database.lexemeDao().lexemes().count { it.lexemeId == peerId })
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())
    }

    @Test
    fun cancelSurvivesUnchangedWhileClearDetachedFlagKeepsNoteAndDropsFilter() = runBlocking {
        importCsv(csv = "headword,reading,meaning,pos\n夕凪,ゆうなぎ,傍晚的海风,名词")
        val dictOwner = LexemePronunciationOwner(0L, "ja", "夕凪", "ゆうなぎ")
        flags().saveFlagAndNote(dictOwner, "夕凪", true, "yuunagi 保留备注")
        val targetId = database.pronunciationPackDao().targetIdForOwner(dictOwner)!!
        removeImportedDictionary()

        val snapshotBeforeCancel = database.pronunciationPackDao().allTargets()
        // Cancel of detached sheet/detail writes nothing.
        assertEquals(snapshotBeforeCancel, database.pronunciationPackDao().allTargets())

        val result = resolver().clearDetachedFlag(targetId)
        assertEquals(PreferenceMutationResult.Updated, result)
        val afterClear = database.pronunciationPackDao().targetById(targetId)!!
        assertFalse(afterClear.flagged)
        assertEquals("yuunagi 保留备注", afterClear.readingNote)
        assertNull(afterClear.lexemeId)
        assertTrue(flags().observeFlaggedTargets().first().isEmpty())
        assertTrue(filterFlaggedPronunciations(flags().observeFlaggedTargets().first(), "yuunagi").isEmpty())

        // Reimport after 取消存疑: note still survives on unflagged target; it does not re-flag.
        importCsv(csv = "headword,reading,meaning,pos\n夕凪,ゆうなぎ,傍晚的海风,名词")
        assertTrue(flags().observeFlaggedTargets().first().isEmpty())
        assertEquals(PronunciationFlagState(false, "yuunagi 保留备注"), flags().observeFlag(dictOwner).first())
    }

    @Test
    fun createLexemeFromDetachedIsAtomicAndPreservesLinksAndRecognitionDefaults() = runBlocking {
        importCsv(csv = "headword,reading,meaning,pos\n夕凪,ゆうなぎ,傍晚的海风,名词\n夜灯,よあかり,夜里的灯,名词")
        val owner1 = LexemePronunciationOwner(0L, "ja", "夕凪", "ゆうなぎ")
        val owner2 = LexemePronunciationOwner(0L, "ja", "夜灯", "よあかり")
        flags().saveFlagAndNote(owner1, "夕凪", true, "note-1")
        flags().saveFlagAndNote(owner2, "夜灯", true, "note-2")
        val target1 = database.pronunciationPackDao().targetIdForOwner(owner1)!!
        val target2 = database.pronunciationPackDao().targetIdForOwner(owner2)!!
        val file1 = seedPersonalRecording(database, "rec-create-1", "personal/create-1.mp3")
        linkRecording(database, target1, "rec-create-1", preferred = 1)
        // Existing peer for owner2 so second creation is NOT default.
        val existingPeer = seedLexeme(database, "uuid-existing-yd", "夜灯", "よあかり", "旧", 1)
        removeImportedDictionary()

        val resolver = resolver()
        // Invalid draft writes nothing.
        val invalid = resolver.createLexemeFromDetached(
            target1,
            NewLexemeDraft(language = "ja", headword = "  "),
            snapshotOf(database, target1),
        )
        assertTrue(invalid is DetachedResolutionResult.Failed)
        assertEquals(1, database.lexemeDao().lexemes().size)
        assertTrue(database.pronunciationPackDao().targetById(target1)!!.lexemeId == null)

        // Create owner1 (no peers -> recognitionDefault = 1).
        val r1 = resolver.createLexemeFromDetached(
            target1,
            NewLexemeDraft(language = "ja", headword = "夕凪", writtenReading = "ゆうなぎ", includeInStudyScope = false),
            snapshotOf(database, target1),
        )
        assertTrue("expected success, got $r1", r1 is DetachedResolutionResult.Success)
        val created1 = (r1 as DetachedResolutionResult.Success).lexemeId
        val newLexeme1 = database.lexemeDao().lexemeById(created1)!!
        assertEquals(1, newLexeme1.recognitionDefault)
        assertTrue(newLexeme1.externalUuid.isNotBlank())
        val movedRow1 = database.pronunciationPackDao().targetById(target1)!!
        assertEquals(created1, movedRow1.lexemeId)
        assertNull(movedRow1.dictionarySource)
        assertTrue(movedRow1.flagged)
        assertEquals("note-1", movedRow1.readingNote)
        assertEquals(1, database.pronunciationPackDao().linksForTarget(target1).size)
        assertEquals(target1, database.pronunciationPackDao().targetIdForLexeme(created1))
        assertEquals(StudyPreference.IGNORE.storageKey, studyPreferenceKey(database, created1))
        assertTrue(file1.exists())

        // Create owner2 (peer exists -> recognitionDefault = NULL, default stays on existingPeer).
        val r2 = resolver.createLexemeFromDetached(
            target2,
            NewLexemeDraft(language = "ja", headword = "夜灯", writtenReading = "よあかり"),
            snapshotOf(database, target2),
        ) as DetachedResolutionResult.Success
        assertNull(database.lexemeDao().lexemeById(r2.lexemeId)!!.recognitionDefault)
        assertEquals(1, database.lexemeDao().lexemeById(existingPeer)!!.recognitionDefault)
        assertEquals("note-2", database.pronunciationPackDao().targetById(target2)!!.readingNote)
        assertEquals(database.pronunciationPackDao().targetById(target2)!!.id, r2.targetId)
        assertTrue(database.pronunciationPackDao().allTargets().none { it.dictionarySource != null })
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())

        // Atomic rollback: failureHook after lexeme creation rolls back BOTH lexeme and target move.
        val rollingOwner = LexemePronunciationOwner(0L, "ja", "新頭", null)
        flags().saveFlagAndNote(rollingOwner, "新頭", true, "rollback-note")
        val rollbackTarget = database.pronunciationPackDao().targetIdForOwner(rollingOwner)!!
        val lexemeCountBefore = database.lexemeDao().lexemes().size
        val failing = resolver(database, failureHook = { error("injected failure") })
        val failed = failing.createLexemeFromDetached(
            rollbackTarget,
            NewLexemeDraft(language = "ja", headword = "新頭"),
            snapshotOf(database, rollbackTarget),
        )
        assertTrue(failed is DetachedResolutionResult.Failed)
        assertEquals(lexemeCountBefore, database.lexemeDao().lexemes().size)
        assertEquals(null, database.pronunciationPackDao().targetById(rollbackTarget)!!.lexemeId)
        assertEquals("rollback-note", database.pronunciationPackDao().targetById(rollbackTarget)!!.readingNote)
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())

        // Reopen DB to verify durability.
        database.close()
        database = openDatabase(dbName)
        assertEquals(PronunciationFlagState(true, "note-1"), flags().observeFlag(
            LexemePronunciationOwner(created1, "ja", "夕凪", "ゆうなぎ"),
        ).first())
        assertEquals(created1, database.pronunciationPackDao().targetById(target1)!!.lexemeId)
    }

    @Test
    fun linkToExistingPeerMergesLinksNotesAndStarsSafelyAndInPlaceWhenNoTarget() = runBlocking {
        importCsv(csv = "headword,reading,meaning,pos\n生,なま,生的,名词")
        // Two same-headword lexeme peers A (なま, default) and B (せい, learner-created).
        val aId = seedLexeme(database, "uuid-peer-a", "生", "なま", "生的", 1)
        val bId = seedLexeme(database, "uuid-peer-b", "生", "せい", "学生", null)
        // Peer A has its own annotation that must never be touched.
        flags().saveFlagAndNote(LexemePronunciationOwner(aId, "ja", "生", "なま"), "生", true, "A备注")

        val dictOwner = LexemePronunciationOwner(0L, "ja", "生", "なま")
        flags().saveFlagAndNote(dictOwner, "生", true, "源备注")
        val sourceTargetId = database.pronunciationPackDao().targetIdForOwner(dictOwner)!!

        val fSrc = seedPersonalRecording(database, "rec-src", "personal/src.mp3")
        val fDest = seedPersonalRecording(database, "rec-dest", "personal/dest.mp3")
        val fShared = seedPersonalRecording(database, "rec-shared", "personal/shared.mp3")
        linkRecording(database, sourceTargetId, "rec-src", preferred = 1, sortOrder = 0)
        linkRecording(database, sourceTargetId, "rec-shared", preferred = null, sortOrder = 1)

        val bTargetId = database.pronunciationPackDao().insertTarget(
            PronunciationTargetEntity(
                lexemeId = bId, dictionarySource = null, language = "ja", normalizedForm = "生",
                displayForm = "生", flagged = false, readingNote = "目标B备注",
            ),
        )
        linkRecording(database, bTargetId, "rec-dest", preferred = 1, sortOrder = 0)
        linkRecording(database, bTargetId, "rec-shared", preferred = null, sortOrder = 1)
        assertEquals(2, database.pronunciationPackDao().countLinksForRecording("rec-shared"))

        removeImportedDictionary()
        assertTrue(database.pronunciationPackDao().targetById(sourceTargetId) != null)
        assertTrue(fSrc.exists() && fDest.exists() && fShared.exists())

        val resolver = resolver()
        val options = resolver.loadLinkOptions(sourceTargetId)!!
        assertEquals(2, options.candidates.size)
        assertFalse(DetachedPronunciationResolutionPolicy.canConfirmSelection(options, null))
        val previewB = options.candidates.single { it.destination.lexemeId == bId }
        assertTrue(previewB.hasNoteConflict)
        assertTrue(previewB.hasStarConflict)
        assertEquals("目标B备注", previewB.mergedNote)
        assertEquals(3, previewB.mergedLinkCount)
        assertEquals(1, previewB.sharedLinkCount)
        assertEquals("rec-dest", previewB.preferredWinnerUuid)
        assertTrue(options.requiresConflictWarningFor(previewB))

        // Cancel after inspecting preview -> zero writes.
        assertEquals(sourceTargetId, database.pronunciationPackDao().targetById(sourceTargetId)!!.id)
        assertEquals(2, database.pronunciationPackDao().linksForTarget(sourceTargetId).size)

        // Mismatched candidate vs expectation writes nothing.
        val previewA = options.candidates.single { it.destination.lexemeId == aId }
        val mismatch = resolver.linkDetachedToLexeme(
            sourceTargetId, bId, DetachedPronunciationResolutionPolicy.expectationFor(sourceSnapshot(database, sourceTargetId), previewA),
        )
        assertTrue(mismatch is DetachedResolutionResult.Failed)

        val expectedB = DetachedPronunciationResolutionPolicy.expectationFor(sourceSnapshot(database, sourceTargetId), previewB)
        val result = resolver.linkDetachedToLexeme(sourceTargetId, bId, expectedB)
        assertTrue("expected success, got $result", result is DetachedResolutionResult.Success)
        assertEquals(bTargetId, (result as DetachedResolutionResult.Success).targetId)

        // Source target removed ONLY after links were re-homed; no cascade loss of links/files.
        assertNull(database.pronunciationPackDao().targetById(sourceTargetId))
        val bLinks = database.pronunciationPackDao().linksForTarget(bTargetId)
        assertEquals(setOf("rec-dest", "rec-shared", "rec-src"), bLinks.map { it.recordingUuid }.toSet())
        assertEquals(3, bLinks.size)
        assertEquals(1, bLinks.count { it.preferred == 1 })
        assertTrue(bLinks.none { it.preferred == 0 })
        assertEquals("rec-dest", bLinks.single { it.preferred == 1 }.recordingUuid)
        assertEquals(1, database.pronunciationPackDao().countLinksForRecording("rec-src"))
        assertEquals(1, database.pronunciationPackDao().countLinksForRecording("rec-shared"))
        assertEquals(1, database.pronunciationPackDao().countLinksForRecording("rec-dest"))
        assertTrue(fSrc.exists() && fDest.exists() && fShared.exists())
        for (uuid in listOf("rec-src", "rec-dest", "rec-shared")) {
            assertNotNull(database.pronunciationPackDao().recordingByUuid(uuid))
        }
        val bRow = database.pronunciationPackDao().targetById(bTargetId)!!
        assertEquals(bId, bRow.lexemeId)
        assertTrue(bRow.flagged)
        assertEquals("目标B备注", bRow.readingNote)

        // Peer A untouched in note, flag, links and default marker.
        assertEquals(PronunciationFlagState(true, "A备注"), flags().observeFlag(
            LexemePronunciationOwner(aId, "ja", "生", "なま"),
        ).first())
        assertEquals(1, database.lexemeDao().lexemeById(aId)!!.recognitionDefault)
        assertNull(database.lexemeDao().lexemeById(bId)!!.recognitionDefault)

        // Filtered search now shows B's lexeme-owned annotation, not the dictionary-only row.
        val visible = flags().observeFlaggedTargets().first()
        assertTrue(visible.none { it.isDictionaryOnly && it.normalizedForm == "生" })
        assertEquals(bId, visible.single { it.readingNote == "目标B备注" }.lexemeId)
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())
        assertTrue(database.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { !it.moveToFirst() })

        database.close()
        database = openDatabase(dbName)
        assertEquals(bId, database.pronunciationPackDao().targetById(bTargetId)!!.lexemeId)
        assertNull(database.pronunciationPackDao().targetById(sourceTargetId))
        assertEquals(3, database.pronunciationPackDao().linksForTarget(bTargetId).size)

        // In-place re-home branch: destination peer has NO target row yet.
        val csv2 = "headword,reading,meaning,pos\n夜灯,よあかり,夜里的灯,名词"
        importCsv(csv = csv2)
        val ownerC = LexemePronunciationOwner(0L, "ja", "夜灯", "よあかり")
        flags().saveFlagAndNote(ownerC, "夜灯", true, "inplace-note")
        val sourceC = database.pronunciationPackDao().targetIdForOwner(ownerC)!!
        seedPersonalRecording(database, "rec-inplace", "personal/inplace.mp3")
        linkRecording(database, sourceC, "rec-inplace", preferred = 1)
        removeImportedDictionary()
        val cId = seedLexeme(database, "uuid-peer-c", "夜灯", "よあかり", "灯火", 1)
        assertNull(database.pronunciationPackDao().targetIdForLexeme(cId))
        val optionsC = resolver(database).loadLinkOptions(sourceC)!!
        assertEquals(1, optionsC.candidates.size)
        val inPlaceResult = resolver(database).linkDetachedToLexeme(
            sourceC, cId,
            DetachedPronunciationResolutionPolicy.expectationFor(
                optionsC.source, optionsC.candidates.single(),
            ),
        ) as DetachedResolutionResult.Success
        assertEquals("source target id kept in place", sourceC, inPlaceResult.targetId)
        val rehomed = database.pronunciationPackDao().targetById(sourceC)!!
        assertEquals(cId, rehomed.lexemeId)
        assertNull(rehomed.dictionarySource)
        assertEquals("inplace-note", rehomed.readingNote)
        assertEquals(1, database.pronunciationPackDao().linksForTarget(sourceC).size)
        assertEquals(1, database.pronunciationPackDao().countLinksForRecording("rec-inplace"))

        // Zero candidates: no target choice offered and explicit apply to missing peer fails cleanly.
        flags().saveFlagAndNote(LexemePronunciationOwner(0L, "ja", "孤語", null), "孤語", true, "orphan")
        val orphanSource = database.pronunciationPackDao().targetIdForDictionary("ja", "孤語", PRONUNCIATION_DICTIONARY_BUILTIN)!!
        val orphanOptions = resolver(database).loadLinkOptions(orphanSource)!!
        assertTrue(orphanOptions.candidates.isEmpty())
        assertFalse(DetachedPronunciationResolutionPolicy.canConfirmSelection(orphanOptions, 99999L))
        val orphanBefore = database.pronunciationPackDao().targetById(orphanSource)
        val orphanRes = resolver(database).linkDetachedToLexeme(
            orphanSource, 99999L,
            DetachedResolutionExpectation(
                sourceTargetId = orphanSource,
                sourceDisplayForm = "孤語", sourceFlagged = true, sourceReadingNote = "orphan",
                destinationLexemeId = 99999L, destinationTargetId = null,
                destinationFlagged = false, destinationReadingNote = null,
            ),
        )
        assertTrue(orphanRes is DetachedResolutionResult.Stale)
        assertEquals(orphanBefore, database.pronunciationPackDao().targetById(orphanSource))
    }

    @Test
    fun stalePreviewRejectsFlagChangeNoteChangeAndPeerDeletionWithoutPartialWrites() = runBlocking {
        importCsv(csv = "headword,reading,meaning,pos\n夕凪,ゆうなぎ,傍晚的海风,名词")
        val dictOwner = LexemePronunciationOwner(0L, "ja", "夕凪", "ゆうなぎ")
        val r = resolver()

        suspend fun setupDetached(suffix: String): Pair<Long, Long> {
            flags().saveFlagAndNote(dictOwner, "夕凪", true, "note-$suffix")
            val srcId = database.pronunciationPackDao().targetIdForOwner(dictOwner)!!
            return srcId to 0L
        }

        // 1. Source 取消存疑 after preview -> stale; source links not moved or deleted.
        val (src1) = setupDetached("one")
        val file1 = seedPersonalRecording(database, "rec-stale-1", "personal/stale1.mp3")
        linkRecording(database, src1, "rec-stale-1", preferred = 1)
        val bId1 = seedLexeme(database, "uuid-stale-b1", "夕凪", "ゆうなぎ", "B1", 1)
        removeImportedDictionary()
        val opt1 = r.loadLinkOptions(src1)!!
        val exp1 = DetachedPronunciationResolutionPolicy.expectationFor(opt1.source, opt1.candidates.single())
        assertEquals(PreferenceMutationResult.Updated, r.clearDetachedFlag(src1))
        val stale1 = r.linkDetachedToLexeme(src1, bId1, exp1)
        assertTrue(stale1 is DetachedResolutionResult.Stale)
        assertEquals(false, database.pronunciationPackDao().targetById(src1)!!.flagged)
        assertEquals(1, database.pronunciationPackDao().linksForTarget(src1).size)
        assertEquals(1, database.pronunciationPackDao().countLinksForRecording("rec-stale-1"))
        assertTrue(file1.exists())
        assertNull(database.pronunciationPackDao().targetIdForLexeme(bId1))

        // Re-flag to rebuild source for next scenario.
        flags().saveFlagAndNote(dictOwner, "夕凪", true, "note-two")

        // 2. Destination note changes after preview -> stale.
        val src2 = database.pronunciationPackDao().targetIdForOwner(dictOwner)!!
        val bId2 = seedLexeme(database, "uuid-stale-b2", "夕凪", "ゆうなぎ", "B2", null)
        val bTarget2 = database.pronunciationPackDao().insertTarget(
            PronunciationTargetEntity(
                lexemeId = bId2, dictionarySource = null, language = "ja", normalizedForm = "夕凪",
                displayForm = "夕凪", flagged = false, readingNote = "原目标备注",
            ),
        )
        val opt2 = r.loadLinkOptions(src2)!!
        val exp2 = DetachedPronunciationResolutionPolicy.expectationFor(
            opt2.source, opt2.candidates.single { it.destination.lexemeId == bId2 },
        )
        database.pronunciationPackDao().updateFlagAndNote(bTarget2, true, "并发修改后的备注")
        val stale2 = r.linkDetachedToLexeme(src2, bId2, exp2)
        assertTrue(stale2 is DetachedResolutionResult.Stale)
        assertNotNull(database.pronunciationPackDao().targetById(src2))
        assertEquals("并发修改后的备注", database.pronunciationPackDao().targetById(bTarget2)!!.readingNote)
        assertEquals(true, database.pronunciationPackDao().targetById(bTarget2)!!.flagged)

        // 3. Peer deleted after preview -> stale, no partial writes.
        val opt3 = r.loadLinkOptions(src2)!!
        val exp3 = DetachedPronunciationResolutionPolicy.expectationFor(
            opt3.source, opt3.candidates.single { it.destination.lexemeId == bId2 },
        )
        database.openHelper.writableDatabase.execSQL("DELETE FROM lexemes WHERE id = $bId2")
        val stale3 = r.linkDetachedToLexeme(src2, bId2, exp3)
        assertTrue(stale3 is DetachedResolutionResult.Stale)
        assertNotNull(database.pronunciationPackDao().targetById(src2))
        assertTrue(file1.exists())
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())
    }

    @Test
    fun check37ReimportThenResolveTwoPeerCollisionCreatesNeitherCopyNorReview() = runBlocking {
        val csv = "headword,reading,meaning,pos\n生,なま,生的,名词"
        importCsv(csv = csv)
        val dictOwner = LexemePronunciationOwner(0L, "ja", "生", "なま")
        flags().saveFlagAndNote(dictOwner, "生", true, "check37-note")
        val sourceTargetId = database.pronunciationPackDao().targetIdForOwner(dictOwner)!!
        removeImportedDictionary()
        assertTrue(flags().observeFlaggedTargets().first().single().isDetached)

        // Reimport reconnects the source; lookup of dictionary owner creates nothing.
        importCsv(csv = csv)
        assertFalse(flags().observeFlaggedTargets().first().single().isDetached)
        assertEquals(sourceTargetId, database.pronunciationPackDao().targetIdForOwner(dictOwner))

        val aId = seedLexeme(database, "uuid-c37-a", "生", "なま", "生的", 1)
        val bId = seedLexeme(database, "uuid-c37-b", "生", "せい", "学生", null)
        val lexemesBefore = database.lexemeDao().lexemes().size
        val reviewsBefore = database.reviewStateDao().states().size
        val targetsBefore = database.pronunciationPackDao().allTargets().size
        val r = resolver()
        // Opening options / inspecting preview alone creates no copy and moves nothing.
        val options = r.loadLinkOptions(sourceTargetId)!!
        assertEquals(2, options.candidates.size)
        assertEquals(targetsBefore, database.pronunciationPackDao().allTargets().size)

        val chosen = options.candidates.single { it.destination.lexemeId == bId }
        val result = r.linkDetachedToLexeme(
            sourceTargetId, bId, DetachedPronunciationResolutionPolicy.expectationFor(options.source, chosen),
        ) as DetachedResolutionResult.Success
        assertEquals(bId, result.lexemeId)
        val allTargets = database.pronunciationPackDao().allTargets()
        assertEquals(targetsBefore, allTargets.size)
        assertEquals(1, allTargets.count { it.lexemeId == bId })
        assertTrue(allTargets.none { it.lexemeId == null && it.normalizedForm == "生" })
        assertTrue(allTargets.none { it.lexemeId == aId && it.readingNote == "check37-note" })
        val bRow = database.pronunciationPackDao().targetById(result.targetId)!!
        assertTrue(bRow.flagged)
        assertEquals("check37-note", bRow.readingNote)
        assertEquals(lexemesBefore, database.lexemeDao().lexemes().size)
        assertEquals(reviewsBefore, database.reviewStateDao().states().size)
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())
    }

    private suspend fun sourceSnapshot(db: LyricAutopsyDatabase, targetId: Long): DetachedSourceSnapshot {
        val row = db.pronunciationPackDao().targetById(targetId)!!
        return DetachedSourceSnapshot(
            targetId = row.id, language = row.language, normalizedForm = row.normalizedForm,
            displayForm = row.displayForm, dictionarySource = row.dictionarySource,
            flagged = row.flagged, readingNote = row.readingNote,
            links = db.pronunciationPackDao().linksForTarget(row.id),
        )
    }

    private suspend fun snapshotOf(db: LyricAutopsyDatabase, targetId: Long) = sourceSnapshot(db, targetId)

    private fun studyPreferenceKey(db: LyricAutopsyDatabase, lexemeId: Long): String? =
        db.openHelper.readableDatabase.query(
            "SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ?",
            arrayOf(lexemeId),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private suspend fun assemblePackage(db: LyricAutopsyDatabase): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = object : MigrationAudioExportSource {
                override suspend fun candidates() = emptyList<com.lyricautopsy.app.migration.ExportedAudioCandidate>()
            },
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): java.io.InputStream? = null
            },
        )
        val result = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(db.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(db.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(db.migrationUserContentExportDao()),
            review = RoomMigrationReviewExportSource(db.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(db.migrationGrammarExportDao()),
            audio = packager,
            appIdentity = MigrationAppIdentity("ticket25-test", 25L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(db.migrationPracticeClipExportDao()),
            vocabulary = RoomMigrationVocabularyExportSource(db.migrationVocabularyExportDao()),
            pronunciationTargets = RoomMigrationPronunciationTargetExportSource(db.pronunciationPackDao()),
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries = true)
        return (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("export rejected: $result")).assembly
    }
}
