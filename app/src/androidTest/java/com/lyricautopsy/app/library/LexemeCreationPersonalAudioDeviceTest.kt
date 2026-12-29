package com.lyricautopsy.app.library

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.migration.DefaultMigrationImportService
import com.lyricautopsy.app.migration.InMemoryMigrationImportAudioStore
import com.lyricautopsy.app.migration.MigrationAppIdentity
import com.lyricautopsy.app.migration.MigrationAudioPackager
import com.lyricautopsy.app.migration.MigrationAudioReader
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportPrepared
import com.lyricautopsy.app.migration.MigrationImportRead
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.migration.MigrationPackageAssembler
import com.lyricautopsy.app.migration.MigrationPackageAssemblyResult
import com.lyricautopsy.app.migration.MigrationPackageVerifier
import com.lyricautopsy.app.migration.MigrationPackageVerification
import com.lyricautopsy.app.migration.RoomMigrationAudioExportSource
import com.lyricautopsy.app.migration.RoomMigrationGrammarExportSource
import com.lyricautopsy.app.migration.RoomMigrationLexemeExportSource
import com.lyricautopsy.app.migration.RoomMigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.RoomMigrationReviewExportSource
import com.lyricautopsy.app.migration.RoomMigrationTrackExportSource
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import com.lyricautopsy.app.migration.RoomMigrationVocabularyExportSource
import com.lyricautopsy.app.pronunciation.AndroidPronunciationPackEnvironment
import com.lyricautopsy.app.pronunciation.DefaultLexemePronunciation
import com.lyricautopsy.app.pronunciation.LexemePronunciationOwner
import com.lyricautopsy.app.pronunciation.LexemePronunciationPlayer
import com.lyricautopsy.app.pronunciation.LexemePronunciationPlayerListener
import com.lyricautopsy.app.pronunciation.PersonalPronunciationRepository
import com.lyricautopsy.app.pronunciation.PronunciationPackFixtures
import com.lyricautopsy.app.pronunciation.PronunciationPlayResult
import com.lyricautopsy.app.pronunciation.RoomLexemePronunciationSource
import com.lyricautopsy.app.study.StudyPreference
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 22: literal selection creation with optional personal audio on real
 * Room v16 and managed files. Verifies off-main staging, atomic save, reclaim
 * on import and transaction failure, independence from 残る, file-backed Room
 * reopen and v4 backup/merge-restore of the created lexemes (personal media
 * bytes in backup packages remain Ticket 28).
 */
@RunWith(AndroidJUnit4::class)
class LexemeCreationPersonalAudioDeviceTest {
    private lateinit var context: Context
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var root: File
    private lateinit var externalDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var creation: RoomLexemeLibraryRepository
    private lateinit var personalRepo: PersonalPronunciationRepository
    private val extraCleanups = mutableListOf<() -> Unit>()
    private var nokoruId = 0L
    private var occurrenceId = 0L
    private var line1Id = 0L
    private var line2Id = 0L
    private var trackId = 0L
    private var versionUuid = ""
    private var clipId = 0L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        root = File(context.cacheDir, "ticket22-create-${UUID.randomUUID()}").apply { mkdirs() }
        externalDir = File(context.cacheDir, "ticket22-ext-${UUID.randomUUID()}").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, root)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        creation = buildCreation(database, environment)
        personalRepo = buildPersonalRepo(database, environment, context)
        runBlocking { seedBaseFixture(database) }
    }

    @After
    fun tearDown() {
        extraCleanups.asReversed().forEach { runCatching(it) }
        extraCleanups.clear()
        runCatching { database.close() }
        root.deleteRecursively()
        externalDir.deleteRecursively()
    }

    private fun buildCreation(db: LyricAutopsyDatabase, env: AndroidPronunciationPackEnvironment) =
        RoomLexemeLibraryRepository(
            database = db,
            now = { 100L },
            newExternalUuid = { UUID.randomUUID().toString() },
            personalAudio = LexemeCreationPersonalAudio(context, env),
        )

    private fun buildPersonalRepo(
        db: LyricAutopsyDatabase,
        env: AndroidPronunciationPackEnvironment,
        ctx: Context,
    ) = PersonalPronunciationRepository(
        database = db,
        dao = db.pronunciationPackDao(),
        lexemeDao = db.lexemeDao(),
        environment = env,
        context = ctx,
    )

    private suspend fun seedBaseFixture(db: LyricAutopsyDatabase) {
        nokoruId = db.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "nokoru-uuid",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "verb",
                ipa = null,
                reading = "のこる",
                baseMeaning = "remain",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L,
                recognitionDefault = 1,
            ),
        )
        trackId = db.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "t22-track-uuid",
                title = "t",
                artist = "a",
                durationMs = 60_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "fp-t22",
                createdAt = 1L,
            ),
        )
        versionUuid = requireNotNull(db.trackDao().activeVersionUuidFor(trackId))
        db.trackDao().insertLyricLinesForVersion(
            trackId,
            versionUuid,
            listOf(
                lyricLine(versionUuid, 1, "残って 夜", 0L),
                lyricLine(versionUuid, 2, "残っている", 3_000L),
            ),
        )
        val lines = db.lexemeDao().lyricLinesForVersion(trackId, versionUuid)
        line1Id = lines.single { it.lineOrder == 1 }.lyricLineId
        line2Id = lines.single { it.lineOrder == 2 }.lyricLineId
        occurrenceId = db.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = nokoruId,
                    lyricLineId = line1Id,
                    language = "ja",
                    surface = "残って",
                    utf16Start = 0,
                    utf16End = 3,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1L,
                    manuallyAssigned = true,
                ),
            ),
        ).single()
        db.studyScopeDao().upsertPreference(nokoruId, StudyPreference.FORCE.storageKey)
        clipId = db.practiceClipDao().insert(
            PracticeClipEntity(
                externalUuid = "t22-clip-uuid",
                trackId = trackId,
                sourceVersionUuid = versionUuid,
                lyricLineId = line1Id,
                lineKey = "ja|残って 夜|1",
                lineOrder = 1,
                contextText = "残って 夜",
                occurrenceId = occurrenceId,
                utf16Start = 0,
                utf16End = 3,
                selectedText = "残って",
                name = "draft-range",
                startMs = 100L,
                endMs = 2_200L,
                source = "MANUAL",
                estimated = false,
                createdAt = 5L,
            ),
        )
        personalRepo.importFromUris(
            owner(nokoruId, "残る", "のこる"),
            "残る",
            listOf(fileUri("nokoru-source.mp3", PronunciationPackFixtures.mp3Bytes())),
        ) { "nokoru-source.mp3" }
    }

    private fun lyricLine(version: String, order: Int, text: String, startMs: Long) = LyricLineEntity(
        trackId = trackId,
        versionUuid = version,
        lineOrder = order,
        rawStartTimeMs = startMs,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[$startMs]$text",
        startTimeMs = startMs,
        endTimeMs = startMs + 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "ja",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "ja|$text|$order",
        translationText = null,
        translationRow = 0,
    )

    private fun owner(id: Long, form: String, reading: String?) = LexemePronunciationOwner(
        lexemeId = id,
        language = "ja",
        normalizedForm = form,
        reading = reading,
    )

    private fun fileUri(name: String, bytes: ByteArray): String {
        val file = File(externalDir, name)
        file.writeBytes(bytes)
        return Uri.fromFile(file).toString()
    }

    private fun personalFiles(): Set<String> =
        File(root, "personal").listFiles().orEmpty()
            .filter { it.isFile }
            .map { it.name }
            .toSet()

    private fun stagingFiles(): List<File> =
        File(environment.cacheWorkRoot(), "personal-import").listFiles()
            ?.filter { it.isFile }
            .orEmpty()

    private fun tableCount(table: String, db: LyricAutopsyDatabase = database): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table", emptyArray<Any>()).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun preferenceFor(lexemeId: Long, db: LyricAutopsyDatabase = database): String? =
        db.openHelper.readableDatabase.query(
            "SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ?",
            arrayOf(lexemeId),
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }

    private fun assertBaseUntouched(db: LyricAutopsyDatabase = database) = runBlocking {
        val original = requireNotNull(db.lexemeDao().lexemeById(nokoruId))
        assertEquals("nokoru-uuid", original.externalUuid)
        assertEquals("残る", original.normalizedForm)
        assertEquals("のこる", original.reading)
        assertEquals(1, original.recognitionDefault)
        assertEquals("FORCE", preferenceFor(nokoruId, db))
        val occ = db.lexemeDao().occurrences().single { it.occurrenceId == occurrenceId }
        assertEquals(nokoruId, occ.lexemeId)
        assertEquals(line1Id, occ.lyricLineId)
        assertEquals(0, occ.utf16Start)
        assertEquals(3, occ.utf16End)
        assertTrue(occ.manuallyAssigned)
        val lines = db.lexemeDao().lyricLinesForVersion(trackId, versionUuid)
        assertEquals(listOf("残って 夜", "残っている"), lines.map { it.normalizedText }.sortedBy { it != "残って 夜" })
        val clip = db.practiceClipDao().clipsForTrack(trackId).single { it.id == clipId }
        assertEquals("残って", clip.selectedText)
        assertEquals(100L, clip.startMs)
        assertEquals(2_200L, clip.endMs)
        assertTrue(db.lexemeDao().recognitionDefaultViolations().isEmpty())
    }

    @Test
    fun creationStagesPersonalAudioOffMainThread() = runBlocking(Dispatchers.Main) {
        var stageRanOnMain = true
        val recordingPersonalAudio = object : LexemeCreationPersonalAudio(context, environment) {
            override suspend fun stage(
                uriString: String,
                displayName: String,
            ): com.lyricautopsy.app.pronunciation.PersonalAudioImportItem {
                stageRanOnMain = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                return super.stage(uriString, displayName)
            }
        }
        val mainRepo = RoomLexemeLibraryRepository(
            database = database,
            personalAudio = recordingPersonalAudio,
        )
        val outcome = mainRepo.create(
            NewLexemeDraft(language = "ja", headword = "残って", writtenReading = "のこって"),
            NewLexemePersonalAudio(fileUri("thread-check.wav", PronunciationPackFixtures.wavBytes()), "thread-check.wav"),
        )
        assertTrue(outcome is LexemeCreationOutcome.Created)
        assertFalse("staging must not block the main thread", stageRanOnMain)
    }

    @Test
    fun realUriPreviewPlaysDecodedFileAndStopsWithoutLateCallbacks() = runBlocking(Dispatchers.Main) {
        val uri = fileUri("preview-real.wav", PronunciationPackFixtures.wavBytes())
        val preview = com.lyricautopsy.app.pronunciation.PersonalAudioUriPreview(context)
        val speaking = kotlinx.coroutines.CompletableDeferred<Boolean>()
        preview.preview(
            uri,
            onSpeaking = { speaking.complete(true) },
            onFinished = { },
            onFailed = { speaking.complete(false) },
        )
        val spoke = kotlinx.coroutines.withTimeout(6_000) { speaking.await() }
        assertTrue("real MediaPlayer preview should start speaking", spoke)
        preview.stop()
        preview.stop()
        preview.preview(uri, onSpeaking = { }, onFinished = { }, onFailed = { })
        preview.stop()
        Unit
    }

    @Test
    fun saveLiteralFormWithAudioCreatesIndependentPlayableEntryAndPlaysSeparateFiles() = runBlocking {
        val nokotteBytes = PronunciationPackFixtures.wavBytes()
        val beforeFiles = personalFiles()
        val beforeTargets = tableCount("pronunciation_targets")
        val beforeLinks = tableCount("pronunciation_links")
        val beforeRecordings = tableCount("pronunciation_recordings")
        val beforeNokoru = personalRepo.loadManagementState(
            owner(nokoruId, "残る", "のこる"), "残る", "のこる",
        ).attachments.single()

        val outcome = creation.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                writtenReading = "のこって",
                includeInStudyScope = true,
            ),
            personalAudio = NewLexemePersonalAudio(
                uriString = fileUri("nokotte.wav", nokotteBytes),
                displayName = "nokotte.wav",
            ),
        ) as LexemeCreationOutcome.Created
        assertTrue(outcome.personalAudioAttached)
        assertNotEquals("nokoru-uuid", outcome.externalUuid)
        assertEquals(StudyPreference.FORCE, outcome.preference)
        assertEquals("FORCE", preferenceFor(outcome.lexemeId))

        val created = requireNotNull(database.lexemeDao().lexemeById(outcome.lexemeId))
        assertEquals("残って", created.displayForm)
        assertEquals("のこって", created.reading)
        assertTrue(created.learnerCreated)
        assertEquals(1, created.recognitionDefault)

        val newAudio = personalRepo.loadManagementState(
            owner(outcome.lexemeId, "残って", "のこって"), "残って", "のこって",
        ).attachments.single()
        assertTrue(newAudio.playable)
        assertTrue(newAudio.relativePath!!.startsWith("personal/"))
        assertTrue(newAudio.relativePath!!.endsWith(".wav"))
        val managed = File(root, newAudio.relativePath!!)
        assertTrue(managed.isFile)
        assertEquals(nokotteBytes.size.toLong(), managed.length())
        assertEquals(beforeFiles.size + 1, personalFiles().size)
        assertEquals(beforeTargets + 1, tableCount("pronunciation_targets"))
        assertEquals(beforeLinks + 1, tableCount("pronunciation_links"))
        assertEquals(beforeRecordings + 1, tableCount("pronunciation_recordings"))
        assertTrue(stagingFiles().isEmpty())

        val afterNokoru = personalRepo.loadManagementState(
            owner(nokoruId, "残る", "のこる"), "残る", "のこる",
        ).attachments.single()
        assertEquals(beforeNokoru.recordingUuid, afterNokoru.recordingUuid)
        assertEquals(beforeNokoru.relativePath, afterNokoru.relativePath)
        assertBaseUntouched()

        // Candidate resolution and real playback handoff pick each entry's own file.
        val player = RecordingPlayer()
        val pronunciation = DefaultLexemePronunciation(
            source = RoomLexemePronunciationSource(database.pronunciationPackDao(), environment),
            player = player,
        )
        val newPlay = pronunciation.play(owner(outcome.lexemeId, "残って", "のこって"))
        assertTrue(newPlay is PronunciationPlayResult.Played)
        assertEquals(managed.canonicalFile, player.played.last().canonicalFile)

        val originalPlay = pronunciation.play(owner(nokoruId, "残る", "のこる"))
        assertTrue(originalPlay is PronunciationPlayResult.Played)
        assertEquals(File(root, beforeNokoru.relativePath!!).canonicalFile, player.played.last().canonicalFile)
        assertNotEquals(player.played[0].canonicalFile, player.played[1].canonicalFile)
        pronunciation.release()
        Unit
    }

    @Test
    fun editedPhraseWithIgnoreScopeStillAttachesAudioAndKeepsSourceFile() = runBlocking {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val sourceFile = File(externalDir, "zantei.mp3").apply { writeBytes(mp3) }
        val outcome = creation.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残っている",
                writtenReading = "のこっている",
                includeInStudyScope = false,
            ),
            personalAudio = NewLexemePersonalAudio(
                uriString = Uri.fromFile(sourceFile).toString(),
                displayName = "zantei.mp3",
            ),
        ) as LexemeCreationOutcome.Created
        assertTrue(outcome.personalAudioAttached)
        assertEquals(StudyPreference.IGNORE, outcome.preference)
        assertEquals("IGNORE", preferenceFor(outcome.lexemeId))
        val rows = personalRepo.loadManagementState(
            owner(outcome.lexemeId, "残っている", "のこっている"),
            "残っている",
            "のこっている",
        ).attachments
        assertEquals(1, rows.size)
        assertTrue(rows.single().playable)
        assertTrue(rows.single().relativePath!!.endsWith(".mp3"))
        assertTrue(sourceFile.isFile)
        assertEquals(mp3.size.toLong(), sourceFile.length())
        assertBaseUntouched()
        Unit
    }

    @Test
    fun failedImportDoesNotCreateLexemeOrManagedOrphanAndLeavesNoPartialBinding() = runBlocking {
        val lexemeCountBefore = database.lexemeDao().lexemes().size
        val beforeFiles = personalFiles()
        val beforeTargets = tableCount("pronunciation_targets")
        val beforeLinks = tableCount("pronunciation_links")
        val beforeRecordings = tableCount("pronunciation_recordings")

        val badBytes = creation.create(
            NewLexemeDraft(language = "ja", headword = "残って"),
            personalAudio = NewLexemePersonalAudio(fileUri("bad.bin", byteArrayOf(1, 2, 3)), "bad.bin"),
        )
        assertTrue(badBytes is LexemeCreationOutcome.Failed)

        val missingUri = creation.create(
            NewLexemeDraft(language = "ja", headword = "残って"),
            personalAudio = NewLexemePersonalAudio("file:///nonexistent/nope.mp3", "missing.mp3"),
        )
        assertTrue(missingUri is LexemeCreationOutcome.Failed)
        assertTrue((missingUri as LexemeCreationOutcome.Failed).reason.isNotBlank())

        val corruptMp3 = creation.create(
            NewLexemeDraft(language = "ja", headword = "残って"),
            personalAudio = NewLexemePersonalAudio(fileUri("corrupt.mp3", byteArrayOf(0x49, 0x44, 0x33)), "corrupt.mp3"),
        )
        assertTrue(corruptMp3 is LexemeCreationOutcome.Failed)

        assertEquals(lexemeCountBefore, database.lexemeDao().lexemes().size)
        assertEquals(beforeTargets, tableCount("pronunciation_targets"))
        assertEquals(beforeLinks, tableCount("pronunciation_links"))
        assertEquals(beforeRecordings, tableCount("pronunciation_recordings"))
        assertEquals(beforeFiles, personalFiles())
        assertTrue(stagingFiles().isEmpty())
        assertBaseUntouched()
    }

    @Test
    fun transactionFailureAfterStagingRollsBackRowsAndReclaimsStagedFile() = runBlocking {
        val beforeFiles = personalFiles()
        val beforeTargets = tableCount("pronunciation_targets")
        val beforeLinks = tableCount("pronunciation_links")
        val beforeRecordings = tableCount("pronunciation_recordings")
        val sourceBytes = PronunciationPackFixtures.mp3Bytes()
        val sourceUri = fileUri("tx-fail-source.mp3", sourceBytes)
        val failingBinder = object : LexemeCreationPersonalAudio(context, environment) {
            override suspend fun bindFirstPersonalRecording(
                dao: com.lyricautopsy.app.data.PronunciationPackDao,
                lexemeId: Long,
                language: String,
                normalizedForm: String,
                reading: String?,
                displayForm: String,
                staged: com.lyricautopsy.app.pronunciation.PersonalAudioImportAccepted,
            ) {
                super.bindFirstPersonalRecording(
                    dao, lexemeId, language, normalizedForm, reading, displayForm, staged,
                )
                throw IllegalStateException("forced failure after binding")
            }
        }
        val failingRepo = RoomLexemeLibraryRepository(database = database, personalAudio = failingBinder)
        val outcome = failingRepo.create(
            NewLexemeDraft(language = "ja", headword = "残って", writtenReading = "のこって"),
            NewLexemePersonalAudio(sourceUri, "tx-fail-source.mp3"),
        )
        assertTrue(outcome is LexemeCreationOutcome.Failed)
        assertEquals(1, database.lexemeDao().lexemes().size)
        assertEquals(beforeTargets, tableCount("pronunciation_targets"))
        assertEquals(beforeLinks, tableCount("pronunciation_links"))
        assertEquals(beforeRecordings, tableCount("pronunciation_recordings"))
        assertEquals(beforeFiles, personalFiles())
        assertTrue(stagingFiles().isEmpty())
        assertEquals(sourceBytes.size.toLong(), File(externalDir, "tx-fail-source.mp3").length())
        assertBaseUntouched()
    }

    @Test
    fun recoverAfterFailureThenSaveWithGoodFile() = runBlocking {
        val fail = creation.create(
            NewLexemeDraft(language = "ja", headword = "残って"),
            personalAudio = NewLexemePersonalAudio(fileUri("bad2.bin", byteArrayOf(9)), "bad2.bin"),
        )
        assertTrue(fail is LexemeCreationOutcome.Failed)
        val success = creation.create(
            NewLexemeDraft(language = "ja", headword = "残って", writtenReading = "のこって"),
            personalAudio = NewLexemePersonalAudio(
                fileUri("good.mp3", PronunciationPackFixtures.mp3Bytes()),
                "good.mp3",
            ),
        ) as LexemeCreationOutcome.Created
        assertTrue(success.personalAudioAttached)
        assertEquals(
            1,
            personalRepo.loadManagementState(
                owner(success.lexemeId, "残って", "のこって"), "残って", "のこって",
            ).attachments.size,
        )
        assertBaseUntouched()
        Unit
    }

    @Test
    fun fileBackedReopenAndV4MergeRestorePreserveLexemesScopeAndExistingNokoru() = runBlocking {
        val suffix = System.nanoTime()
        val sourceName = "t22-source-$suffix.db"
        val targetName = "t22-target-$suffix.db"
        listOf(sourceName, targetName).forEach { name ->
            context.deleteDatabase(name)
            extraCleanups += { context.deleteDatabase(name) }
        }

        fun open(name: String) = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()

        val sourceDb = open(sourceName)
        val sourceRoot = File(context.cacheDir, "t22-source-root-$suffix").apply { mkdirs() }
        val sourceEnv = AndroidPronunciationPackEnvironment(context, sourceRoot)
        extraCleanups += { sourceRoot.deleteRecursively() }
        seedBaseFixtureOn(sourceDb, sourceRoot)
        val sourceCreation = buildCreation(sourceDb, sourceEnv)
        val nokotteWav = PronunciationPackFixtures.wavBytes()
        val zanteiMp3 = PronunciationPackFixtures.mp3Bytes()
        val createdA = sourceCreation.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                writtenReading = "のこって",
                includeInStudyScope = true,
            ),
            NewLexemePersonalAudio(fileUri("reopen-a.wav", nokotteWav), "reopen-a.wav"),
        ) as LexemeCreationOutcome.Created
        val createdB = sourceCreation.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残っている",
                writtenReading = "のこっている",
                includeInStudyScope = false,
            ),
            NewLexemePersonalAudio(fileUri("reopen-b.mp3", zanteiMp3), "reopen-b.mp3"),
        ) as LexemeCreationOutcome.Created
        sourceDb.close()

        // Real file-backed reopen from disk.
        var reopened = open(sourceName)
        assertEquals(3, reopened.lexemeDao().lexemes().size)
        assertEquals("FORCE", preferenceFor(createdA.lexemeId, reopened))
        assertEquals("IGNORE", preferenceFor(createdB.lexemeId, reopened))
        val reopenedRepo = buildPersonalRepo(reopened, sourceEnv, context)
        val rowA = reopenedRepo.loadManagementState(
            owner(createdA.lexemeId, "残って", "のこって"), "残って", "のこって",
        ).attachments.single()
        val rowB = reopenedRepo.loadManagementState(
            owner(createdB.lexemeId, "残っている", "のこっている"), "残っている", "のこっている",
        ).attachments.single()
        assertTrue(rowA.playable && rowB.playable)
        assertEquals(nokotteWav.size.toLong(), File(sourceRoot, rowA.relativePath!!).length())
        assertEquals(zanteiMp3.size.toLong(), File(sourceRoot, rowB.relativePath!!).length())
        val player = RecordingPlayer()
        val pronunciation = DefaultLexemePronunciation(
            source = RoomLexemePronunciationSource(reopened.pronunciationPackDao(), sourceEnv),
            player = player,
        )
        assertTrue(pronunciation.play(owner(createdA.lexemeId, "残って", "のこって")) is PronunciationPlayResult.Played)
        assertEquals(File(sourceRoot, rowA.relativePath!!).canonicalFile, player.played.last().canonicalFile)
        assertTrue(pronunciation.play(owner(nokoruId, "残る", "のこる")) is PronunciationPlayResult.Played)
        assertNotEquals(player.played[0].canonicalFile, player.played.last().canonicalFile)
        pronunciation.release()

        // v4 export + merge restore into a target DB that already has 残る and other data.
        val packageBytes = assemble(reopened).packageText.toByteArray(Charsets.UTF_8)
        reopened.close()

        val targetDb = open(targetName)
        try {
            seedBaseFixtureOn(targetDb, File(context.cacheDir, "t22-target-root-$suffix"))
            extraCleanups += { File(context.cacheDir, "t22-target-root-$suffix").deleteRecursively() }
            targetDb.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = UUID.randomUUID().toString(),
                    language = "ja",
                    normalizedForm = "夜",
                    displayForm = "夜",
                    partOfSpeech = null,
                    ipa = null,
                    reading = "よる",
                    baseMeaning = "night",
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 2L,
                    recognitionDefault = 1,
                ),
            )
            val service = DefaultMigrationImportService(
                targetDb.migrationImportDao(),
                InMemoryMigrationImportAudioStore(),
            )
            val read = service.preview { ByteArrayInputStream(packageBytes) } as MigrationImportRead.Ready
            assertFalse(read.preview.isBlocked)
            service.confirm(
                MigrationImportPrepared(read) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.MERGE,
            )
            targetDb.lexemeDao().checkRecognitionDefaultInvariant()
            assertTrue(targetDb.lexemeDao().recognitionDefaultViolations().isEmpty())

            val allLexemes = targetDb.lexemeDao().lexemes()
            val nokoruMatches = allLexemes.filter { it.externalUuid == "nokoru-uuid" }
            assertEquals(1, nokoruMatches.size)
            val nokoruTarget = nokoruMatches.single()
            assertEquals("のこる", nokoruTarget.reading)
            assertEquals("残る", nokoruTarget.normalizedForm)

            val restoredA = allLexemes.single { it.externalUuid == createdA.externalUuid }
            assertEquals("残って", restoredA.normalizedForm)
            assertEquals("のこって", restoredA.reading)
            assertEquals("FORCE", preferenceFor(restoredA.lexemeId, targetDb))
            val restoredB = allLexemes.single { it.externalUuid == createdB.externalUuid }
            assertEquals("残っている", restoredB.normalizedForm)
            assertEquals("IGNORE", preferenceFor(restoredB.lexemeId, targetDb))
            assertEquals(4, allLexemes.size)

            // Restoring the same package again keeps IDs and inserts nothing extra.
            val readAgain = service.preview { ByteArrayInputStream(packageBytes) } as MigrationImportRead.Ready
            service.confirm(
                MigrationImportPrepared(readAgain) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.MERGE,
            )
            assertEquals(4, targetDb.lexemeDao().lexemes().size)
            targetDb.lexemeDao().checkRecognitionDefaultInvariant()
        } finally {
            targetDb.close()
        }
        Unit
    }

    private suspend fun seedBaseFixtureOn(db: LyricAutopsyDatabase, envRoot: File) {
        val env = AndroidPronunciationPackEnvironment(context, envRoot)
        val repo = buildPersonalRepo(db, env, context)
        val nokoruLocal = db.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "nokoru-uuid",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "verb",
                ipa = null,
                reading = "のこる",
                baseMeaning = "remain",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L,
                recognitionDefault = 1,
            ),
        )
        val tId = db.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "t22-track-uuid",
                title = "t",
                artist = "a",
                durationMs = 60_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "fp-t22",
                createdAt = 1L,
            ),
        )
        val ver = requireNotNull(db.trackDao().activeVersionUuidFor(tId))
        db.trackDao().insertLyricLinesForVersion(
            tId,
            ver,
            listOf(lyricLineFor(tId, ver, 1, "残って 夜", 0L)),
        )
        val lid = db.lexemeDao().lyricLinesForVersion(tId, ver).single().lyricLineId
        db.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = nokoruLocal,
                    lyricLineId = lid,
                    language = "ja",
                    surface = "残って",
                    utf16Start = 0,
                    utf16End = 3,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1L,
                    manuallyAssigned = true,
                ),
            ),
        )
        db.studyScopeDao().upsertPreference(nokoruLocal, StudyPreference.FORCE.storageKey)
        repo.importFromUris(
            owner(nokoruLocal, "残る", "のこる"),
            "残る",
            listOf(fileUri("nokoru-reopen.mp3", PronunciationPackFixtures.mp3Bytes())),
        ) { "nokoru-reopen.mp3" }
    }

    private fun lyricLineFor(tId: Long, ver: String, order: Int, text: String, startMs: Long) =
        LyricLineEntity(
            trackId = tId,
            versionUuid = ver,
            lineOrder = order,
            rawStartTimeMs = startMs,
            rawEndTimeMs = null,
            rawLineNumber = order,
            rawText = "[$startMs]$text",
            startTimeMs = startMs,
            endTimeMs = startMs + 2_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = text,
            language = "ja",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
            lineKey = "ja|$text|$order",
            translationText = null,
            translationRow = 0,
        )

    private suspend fun assemble(db: LyricAutopsyDatabase): com.lyricautopsy.app.migration.MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(db.migrationAudioExportDao()),
            reader = object : MigrationAudioReader {
                override fun displayName(locator: String): String? = null
                override fun byteSize(locator: String): Long? = null
                override fun open(locator: String): InputStream? = null
            },
        )
        val result = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(db.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(db.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(db.migrationUserContentExportDao()),
            review = RoomMigrationReviewExportSource(db.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(db.migrationGrammarExportDao()),
            audio = packager,
            appIdentity = MigrationAppIdentity("1.14.0-t22-device", 1_140L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(db.migrationPracticeClipExportDao()),
            vocabulary = RoomMigrationVocabularyExportSource(db.migrationVocabularyExportDao()),
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries = true)
        return (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("v4 export rejected: $result")).assembly
    }

    private class RecordingPlayer : LexemePronunciationPlayer {
        val played = mutableListOf<File>()
        private var listener: LexemePronunciationPlayerListener? = null
        private var preparedFile: File? = null

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            this.listener = listener
            preparedFile = file
            listener.onReady()
        }

        override fun arm(): Boolean = true

        override fun start(): Boolean {
            played += preparedFile ?: return false
            return true
        }

        override fun stop() {
            listener = null
            preparedFile = null
        }
    }
}
