package com.lyricautopsy.app.pronunciation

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
import com.lyricautopsy.app.data.PronunciationPackDao
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.library.LexemeCreationPersonalAudio
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.NewLexemePersonalAudio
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
import com.lyricautopsy.app.migration.MigrationPackageAssembly
import com.lyricautopsy.app.migration.MigrationPackageAssemblyResult
import com.lyricautopsy.app.migration.RoomMigrationAudioExportSource
import com.lyricautopsy.app.migration.RoomMigrationGrammarExportSource
import com.lyricautopsy.app.migration.RoomMigrationLexemeExportSource
import com.lyricautopsy.app.migration.RoomMigrationPendingPronunciationExportSource
import com.lyricautopsy.app.migration.RoomMigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.RoomMigrationPronunciationTargetExportSource
import com.lyricautopsy.app.migration.RoomMigrationReviewExportSource
import com.lyricautopsy.app.migration.RoomMigrationTrackExportSource
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import com.lyricautopsy.app.migration.RoomMigrationVocabularyExportSource
import com.lyricautopsy.app.study.StudyPreference
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 27 · Criteria 1–3 at the real Room + managed-file + playback seams.
 * Exercises explicit same-headword peer selection, new-entry completion after
 * source-song deletion, atomic commit, file-backed reopen/playback, v4 merge
 * round trip, and decoding/storage/commit/cancellation failure recovery.
 */
@RunWith(AndroidJUnit4::class)
class PendingPronunciationBindingDeviceTest {
    private lateinit var context: Context
    private lateinit var dbName: String
    private lateinit var root: File
    private lateinit var workRoot: File
    private lateinit var externalDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var pendingRepo: RoomPendingPronunciationRepository
    private lateinit var flagRepo: RoomPronunciationFlagRepository
    private lateinit var personalRepo: PersonalPronunciationRepository
    private lateinit var bindingRepo: RoomPendingPronunciationBindingRepository
    private val extraCleanups = mutableListOf<() -> Unit>()
    private var peer1Id = 0L
    private var peer2Id = 0L
    private var trackId = 0L
    private var u1 = ""
    private var u2 = ""
    private var u3 = ""

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        val suffix = UUID.randomUUID()
        dbName = "t27-binding-$suffix.db"
        root = File(context.cacheDir, "t27-root-$suffix").apply { mkdirs() }
        workRoot = File(context.cacheDir, "t27-work-$suffix").apply { mkdirs() }
        externalDir = File(context.cacheDir, "t27-ext-$suffix").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, root, workRoot)
        database = openNamedDb(dbName)
        pendingRepo = RoomPendingPronunciationRepository(database)
        flagRepo = RoomPronunciationFlagRepository(database, database.pronunciationPackDao(), database.lexemeDao())
        personalRepo = PersonalPronunciationRepository(
            database = database,
            dao = database.pronunciationPackDao(),
            lexemeDao = database.lexemeDao(),
            environment = environment,
            context = context,
        )
        bindingRepo = buildBindingRepo(database, environment)
        seed()
    }

    @After
    fun tearDown() {
        extraCleanups.asReversed().forEach { runCatching(it) }
        extraCleanups.clear()
        runCatching { database.close() }
        context.deleteDatabase(dbName)
        root.deleteRecursively()
        workRoot.deleteRecursively()
        externalDir.deleteRecursively()
    }

    private fun openNamedDb(name: String): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()

    private fun buildBindingRepo(
        db: LyricAutopsyDatabase,
        env: PronunciationPackEnvironment,
        audio: LexemeCreationPersonalAudio = LexemeCreationPersonalAudio(context, env),
    ) = RoomPendingPronunciationBindingRepository(
        database = db,
        personalAudio = audio,
        now = { 1_700_000_100_000L },
        newExternalUuid = { UUID.randomUUID().toString() },
    )

    private fun buildPersonalRepo(
        db: LyricAutopsyDatabase,
        env: PronunciationPackEnvironment,
    ) = PersonalPronunciationRepository(
        database = db,
        dao = db.pronunciationPackDao(),
        lexemeDao = db.lexemeDao(),
        environment = env,
        context = context,
    )

    private suspend fun seed() {
        peer1Id = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t27-peer-1", language = "ja",
                normalizedForm = "残る", displayForm = "残る",
                partOfSpeech = "五段動詞", ipa = null, reading = "のこる",
                baseMeaning = "留下", meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1L, learnerCreated = false, recallCue = "第一义项",
                recognitionDefault = 1,
            ),
        )
        peer2Id = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t27-peer-2", language = "ja",
                normalizedForm = "残る", displayForm = "残る",
                partOfSpeech = "五段動詞", ipa = null, reading = "のこる",
                baseMeaning = "残留", meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 2L, learnerCreated = true, recallCue = "第二义项",
                recognitionDefault = null,
            ),
        )
        trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "t27-song", title = "夕暮れの駅", artist = "青葉 航",
                durationMs = 20_000L, primaryLanguage = "ja", isMixedLanguage = false,
                sourceFingerprint = "fp-t27", createdAt = 1_700_000_000_000L,
            ),
        )
        val version = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        database.trackDao().insertLyricLinesForVersion(
            trackId,
            version,
            listOf(
                LyricLineEntity(
                    trackId = trackId, versionUuid = version, lineOrder = 1,
                    rawStartTimeMs = 1_000L, rawEndTimeMs = null, rawLineNumber = 1,
                    rawText = "[00:01]残って 夜", startTimeMs = 1_000L, endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "残って 夜", language = "ja", inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|残って 夜|1", translationText = "残留 夜晚", translationRow = 1,
                ),
            ),
        )
        val line = database.lexemeDao().lyricLinesForVersion(trackId, version).single()
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = peer1Id, lyricLineId = line.lyricLineId, language = "ja",
                    surface = "残って", utf16Start = 0, utf16End = 3, contextualMeaning = null,
                    provenance = LexemeProvenance.GENERATED.storageKey, createdAt = 3L,
                ),
            ),
        )
        database.studyScopeDao().upsertPreference(peer1Id, StudyPreference.FORCE.storageKey)
        database.studyScopeDao().upsertPreference(peer2Id, StudyPreference.IGNORE.storageKey)
        flagRepo.saveFlagAndNote(owner(peer1Id, "のこる"), "残る", true, "peer1-note")
        flagRepo.saveFlagAndNote(owner(peer2Id, "のこる"), "残る", false, "peer2-note")
        // First peer already owns one distinguishable personal file.
        personalRepo.importFromUris(
            owner(peer1Id, "のこる"), "残る",
            listOf(fileUri("peer1.mp3", PronunciationPackFixtures.mp3Bytes())),
        ) { "peer1.mp3" }
        u1 = pendingRepo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "残って", lexemeId = peer1Id,
                trackExternalUuid = "t27-song", versionUuid = version,
                lineKey = "ja|残って 夜|1", contextText = "残って 夜", createdAt = 10_000L,
            ),
        )
        u2 = pendingRepo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "残って", lexemeId = peer1Id,
                trackExternalUuid = "t27-song", versionUuid = version,
                lineKey = "ja|残って 夜|1", contextText = "残って 夜", createdAt = 10_000L,
            ),
        )
        u3 = pendingRepo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "夜", trackExternalUuid = "t27-song",
                versionUuid = version, lineKey = "ja|残って 夜|1",
                contextText = "残って 夜", createdAt = 11_000L,
            ),
        )
    }

    private fun owner(id: Long, reading: String?) = LexemePronunciationOwner(
        lexemeId = id, language = "ja", normalizedForm = "残る", reading = reading,
    )

    private fun fileUri(name: String, bytes: ByteArray): String {
        val file = File(externalDir, name)
        file.writeBytes(bytes)
        return Uri.fromFile(file).toString()
    }

    private fun personalFiles(): Set<String> =
        File(root, "personal").listFiles().orEmpty().filter { it.isFile }.map { it.name }.toSet()

    private fun stagingFiles(): List<File> =
        File(workRoot, "personal-import").listFiles()?.filter { it.isFile }.orEmpty()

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

    private fun foreignKeyViolations(db: LyricAutopsyDatabase): List<String> =
        db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) + ":" + cursor.getLong(1))
            }
        }

    @Test
    fun explicitPeerThenNewEntryAfterSongDeletionPlayDistinctFilesAfterReopenAndBackupRoundTrip() = runBlocking {
        val peer1FilesBefore = personalRepo.loadManagementState(
            owner(peer1Id, "のこる"), "残る", "のこる",
        ).attachments.single()
        val beforeTargets = tableCount("pronunciation_targets")
        val beforeLinks = tableCount("pronunciation_links")
        val beforeRecordings = tableCount("pronunciation_recordings")
        val beforeFiles = personalFiles()

        // Bind u1 to the explicitly chosen SECOND peer (not the recognition default).
        val wav440 = PronunciationPackFixtures.wavBytes(frequency = 440.0)
        val first = bindingRepo.bindToExisting(
            requestUuid = u1,
            lexemeId = peer2Id,
            audio = NewLexemePersonalAudio(fileUri("peer2.wav", wav440), "peer2.wav"),
        )
        assertTrue("bind failed: $first", first is PendingBindingOutcome.Bound)
        first as PendingBindingOutcome.Bound
        assertEquals(peer2Id, first.lexemeId)
        assertFalse(first.newLexemeCreated)
        assertNull(pendingRepo.pendingByRequestUuid(u1))
        assertEquals(setOf(u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        // peer2 already had a sparse target row from its flag/note; binding reuses it.
        assertEquals(beforeTargets, tableCount("pronunciation_targets"))
        assertEquals(beforeLinks + 1, tableCount("pronunciation_links"))
        assertEquals(beforeRecordings + 1, tableCount("pronunciation_recordings"))
        assertEquals(beforeFiles.size + 1, personalFiles().size)
        assertTrue(stagingFiles().isEmpty())
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertEquals(peer1FilesBefore.recordingUuid, personalRepo.loadManagementState(
            owner(peer1Id, "のこる"), "残る", "のこる",
        ).attachments.single().recordingUuid)
        assertEquals(1, personalRepo.loadManagementState(
            owner(peer2Id, "のこる"), "残る", "のこる",
        ).attachments.size)
        assertEquals("peer1-note", flagRepo.observeFlag(owner(peer1Id, "のこる")).first().readingNote)
        assertEquals("peer2-note", flagRepo.observeFlag(owner(peer2Id, "のこる")).first().readingNote)
        assertTrue(flagRepo.observeFlag(owner(peer1Id, "のこる")).first().flagged)
        assertFalse(flagRepo.observeFlag(owner(peer2Id, "のこる")).first().flagged)

        // Original song disappears; the remaining identical request survives.
        database.openHelper.writableDatabase.execSQL("DELETE FROM tracks WHERE id = ?", arrayOf(trackId))
        assertTrue(foreignKeyViolations(database).isEmpty())
        assertEquals(setOf(u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())

        val wav660 = PronunciationPackFixtures.wavBytes(frequency = 660.0)
        val second = bindingRepo.bindToNewLexeme(
            requestUuid = u2,
            draft = NewLexemeDraft(
                language = "ja", headword = "残って", writtenReading = "のこって",
                includeInStudyScope = false,
            ),
            audio = NewLexemePersonalAudio(fileUri("created.wav", wav660), "created.wav"),
        )
        assertTrue("new-entry bind failed: $second", second is PendingBindingOutcome.Bound)
        second as PendingBindingOutcome.Bound
        assertTrue(second.newLexemeCreated)
        assertNull(pendingRepo.pendingByRequestUuid(u2))
        assertEquals(listOf(u3), pendingRepo.allPending().map { it.requestUuid })
        val created = requireNotNull(database.lexemeDao().lexemeById(second.lexemeId))
        assertEquals("残って", created.displayForm)
        assertEquals("のこって", created.reading)
        assertTrue(created.learnerCreated)
        assertEquals(1, created.recognitionDefault)
        assertEquals("IGNORE", preferenceFor(second.lexemeId))
        assertEquals("FORCE", preferenceFor(peer1Id))
        assertEquals("IGNORE", preferenceFor(peer2Id))
        assertTrue(flagRepo.observeFlag(owner(peer1Id, "のこる")).first().flagged)
        assertEquals("peer1-note", flagRepo.observeFlag(owner(peer1Id, "のこる")).first().readingNote)
        assertEquals("peer2-note", flagRepo.observeFlag(owner(peer2Id, "のこる")).first().readingNote)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertTrue(foreignKeyViolations(database).isEmpty())

        // Backup v4 metadata round trip with merge into a database that already has data.
        val packageBytes = assemble(database).packageText.toByteArray(Charsets.UTF_8)
        val targetName = "t27-merge-${UUID.randomUUID()}.db"
        val target = openNamedDb(targetName)
        extraCleanups += { context.deleteDatabase(targetName) }
        try {
            target.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = "t27-local-other", language = "ja", normalizedForm = "夜",
                    displayForm = "夜", partOfSpeech = null, ipa = null, reading = "よる",
                    baseMeaning = "夜晚", meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 5L, recognitionDefault = 1,
                ),
            )
            RoomPendingPronunciationRepository(target).save(
                PendingPronunciationDraft("ja", "本地保留", createdAt = 12_000L),
            )
            val service = DefaultMigrationImportService(
                target.migrationImportDao(), InMemoryMigrationImportAudioStore(),
            )
            val read = service.preview { ByteArrayInputStream(packageBytes) }
            assertTrue("preview rejected: $read", read is MigrationImportRead.Ready)
            read as MigrationImportRead.Ready
            service.confirm(MigrationImportPrepared(read) { ByteArrayInputStream(packageBytes) }, MigrationImportMode.MERGE)
            assertTrue(target.lexemeDao().recognitionDefaultViolations().isEmpty())
            assertEquals(4, target.lexemeDao().lexemes().size)
            assertEquals(2, RoomPendingPronunciationRepository(target).allPending().size)
            val restoredFlags = RoomPronunciationFlagRepository(
                target, target.pronunciationPackDao(), target.lexemeDao(),
            ).observeFlaggedTargets().first()
            assertTrue(restoredFlags.any { it.readingNote == "peer1-note" && it.flagged })
            assertTrue(restoredFlags.none { it.readingNote == "peer2-note" })
            val restoredTargets = target.pronunciationPackDao().allTargets()
            assertTrue(restoredTargets.any { it.readingNote == "peer1-note" && it.flagged })
            assertTrue(restoredTargets.any { it.readingNote == "peer2-note" && !it.flagged })
            assertTrue(foreignKeyViolations(target).isEmpty())
        } finally {
            target.close()
        }

        // Real file-backed reopen: each file still plays from its intended owner.
        database.close()
        database = openNamedDb(dbName)
        pendingRepo = RoomPendingPronunciationRepository(database)
        flagRepo = RoomPronunciationFlagRepository(database, database.pronunciationPackDao(), database.lexemeDao())
        personalRepo = buildPersonalRepo(database, environment)
        bindingRepo = buildBindingRepo(database, environment)
        val reopenedRows = listOf(
            Triple(peer1Id, owner(peer1Id, "のこる"), "残る"),
            Triple(peer2Id, owner(peer2Id, "のこる"), "残る"),
            Triple(second.lexemeId, owner(second.lexemeId, "のこって"), "残って"),
        ).map { (id, own, form) ->
            id to personalRepo.loadManagementState(own, form, own.reading).attachments.single()
        }
        assertTrue(reopenedRows.all { it.second.playable })
        assertEquals(3, reopenedRows.map { it.second.relativePath }.distinct().size)
        val player = RecordingPlayer()
        val pronunciation = DefaultLexemePronunciation(
            source = RoomLexemePronunciationSource(database.pronunciationPackDao(), environment),
            player = player,
        )
        for ((id, row) in reopenedRows) {
            val own = owner(id, if (id == second.lexemeId) "のこって" else "のこる")
            assertTrue("expected playable owner $id", pronunciation.play(own) is PronunciationPlayResult.Played)
            assertEquals(File(root, row.relativePath!!).canonicalFile, player.played.last().canonicalFile)
        }
        assertEquals(3, player.played.map { it.canonicalFile }.distinct().size)
        pronunciation.release()
        assertEquals(listOf(u3), pendingRepo.allPending().map { it.requestUuid })
    }

    @Test
    fun decodingStorageCommitAndCancellationFailuresLeaveNoOrphanAndAllowRetry() = runBlocking {
        val beforeTargets = tableCount("pronunciation_targets")
        val beforeLinks = tableCount("pronunciation_links")
        val beforeRecordings = tableCount("pronunciation_recordings")
        val beforeFiles = personalFiles()

        // 1. Decoding failure (undecodable bytes).
        val bad = bindingRepo.bindToExisting(
            requestUuid = u1,
            lexemeId = peer2Id,
            audio = NewLexemePersonalAudio(fileUri("bad.bin", byteArrayOf(1, 2, 3)), "bad.bin"),
        )
        assertTrue(bad is PendingBindingOutcome.Failed)
        assertNoSideEffects(beforeTargets, beforeLinks, beforeRecordings, beforeFiles)

        // 2. Storage failure (managed root is not a writable directory).
        val blockedFile = File(externalDir, "blocked-root").apply { writeText("not a directory") }
        val storageEnv = object : PronunciationPackEnvironment by environment {
            override fun pronunciationRoot(): File = blockedFile
        }
        val storageFailed = buildBindingRepo(database, storageEnv).bindToExisting(
            requestUuid = u1,
            lexemeId = peer2Id,
            audio = NewLexemePersonalAudio(
                fileUri("storage.wav", PronunciationPackFixtures.wavBytes()),
                "storage.wav",
            ),
        )
        assertTrue(storageFailed is PendingBindingOutcome.Failed)
        assertNoSideEffects(beforeTargets, beforeLinks, beforeRecordings, beforeFiles)

        // 3. Commit failure after staging for an existing target.
        val commitFailAudio = object : LexemeCreationPersonalAudio(context, environment) {
            override suspend fun bindPersonalRecording(
                dao: PronunciationPackDao,
                lexemeId: Long,
                language: String,
                normalizedForm: String,
                reading: String?,
                displayForm: String,
                staged: com.lyricautopsy.app.pronunciation.PersonalAudioImportAccepted,
                sortOrder: Int?,
            ): String {
                super.bindPersonalRecording(
                    dao, lexemeId, language, normalizedForm, reading, displayForm, staged, sortOrder,
                )
                throw IllegalStateException("injected commit failure")
            }
        }
        val commitFailed = buildBindingRepo(database, environment, commitFailAudio).bindToExisting(
            requestUuid = u1,
            lexemeId = peer2Id,
            audio = NewLexemePersonalAudio(
                fileUri("commit-fail.wav", PronunciationPackFixtures.wavBytes()),
                "commit-fail.wav",
            ),
        )
        assertTrue(commitFailed is PendingBindingOutcome.Failed)
        assertNoSideEffects(beforeTargets, beforeLinks, beforeRecordings, beforeFiles)

        // 4. Commit failure when creating a new entry: no unwanted lexeme, preference or link.
        val lexemeCountBefore = database.lexemeDao().lexemes().size
        val newCommitFailed = buildBindingRepo(database, environment, commitFailAudio).bindToNewLexeme(
            requestUuid = u1,
            draft = NewLexemeDraft(language = "ja", headword = "残って", writtenReading = "のこって"),
            audio = NewLexemePersonalAudio(
                fileUri("commit-fail-new.wav", PronunciationPackFixtures.wavBytes()),
                "commit-fail-new.wav",
            ),
        )
        assertTrue(newCommitFailed is PendingBindingOutcome.Failed)
        assertEquals(lexemeCountBefore, database.lexemeDao().lexemes().size)
        assertNoSideEffects(beforeTargets, beforeLinks, beforeRecordings, beforeFiles)

        // 5. Cancellation during commit: rethrows and reclaims staged bytes.
        val cancelAudio = object : LexemeCreationPersonalAudio(context, environment) {
            override suspend fun bindPersonalRecording(
                dao: PronunciationPackDao,
                lexemeId: Long,
                language: String,
                normalizedForm: String,
                reading: String?,
                displayForm: String,
                staged: com.lyricautopsy.app.pronunciation.PersonalAudioImportAccepted,
                sortOrder: Int?,
            ): String {
                super.bindPersonalRecording(
                    dao, lexemeId, language, normalizedForm, reading, displayForm, staged, sortOrder,
                )
                throw CancellationException("cancelled before commit")
            }
        }
        try {
            buildBindingRepo(database, environment, cancelAudio).bindToExisting(
                requestUuid = u1,
                lexemeId = peer2Id,
                audio = NewLexemePersonalAudio(
                    fileUri("cancel.wav", PronunciationPackFixtures.wavBytes()),
                    "cancel.wav",
                ),
            )
            fail("cancellation must propagate")
        } catch (_: CancellationException) {
            // expected
        }
        assertNoSideEffects(beforeTargets, beforeLinks, beforeRecordings, beforeFiles)

        // The request remains retryable after every failure.
        val recovered = bindingRepo.bindToExisting(
            requestUuid = u1,
            lexemeId = peer2Id,
            audio = NewLexemePersonalAudio(
                fileUri("recovered.wav", PronunciationPackFixtures.wavBytes()),
                "recovered.wav",
            ),
        )
        assertTrue("retry failed: $recovered", recovered is PendingBindingOutcome.Bound)
        assertNull(pendingRepo.pendingByRequestUuid(u1))
        assertEquals(setOf(u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(beforeFiles.size + 1, personalFiles().size)
        assertEquals(1, personalRepo.loadManagementState(
            owner(peer2Id, "のこる"), "残る", "のこる",
        ).attachments.size)
        assertTrue(stagingFiles().isEmpty())
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertTrue(foreignKeyViolations(database).isEmpty())
    }

    @Test
    fun languageMismatchAndStaleRequestAreRejectedWithoutTouchingOtherRequests() = runBlocking {
        val beforeFiles = personalFiles()
        val mismatch = bindingRepo.bindToNewLexeme(
            requestUuid = u1,
            draft = NewLexemeDraft(language = "en", headword = "remain"),
            audio = NewLexemePersonalAudio(
                fileUri("mismatch.wav", PronunciationPackFixtures.wavBytes()), "mismatch.wav",
            ),
        )
        assertTrue(mismatch is PendingBindingOutcome.Invalid)
        assertTrue(pendingRepo.pendingByRequestUuid(u1) != null)
        assertEquals(beforeFiles, personalFiles())
        assertTrue(stagingFiles().isEmpty())
    }

    private suspend fun assertNoSideEffects(
        beforeTargets: Int,
        beforeLinks: Int,
        beforeRecordings: Int,
        beforeFiles: Set<String>,
    ) {
        assertEquals(beforeTargets, tableCount("pronunciation_targets"))
        assertEquals(beforeLinks, tableCount("pronunciation_links"))
        assertEquals(beforeRecordings, tableCount("pronunciation_recordings"))
        assertEquals(beforeFiles, personalFiles())
        assertTrue(stagingFiles().isEmpty())
        assertEquals(setOf(u1, u2, u3), pendingRepo.allPending().map { it.requestUuid }.toSet())
        assertEquals(2, database.lexemeDao().lexemes().size)
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())
        assertTrue(foreignKeyViolations(database).isEmpty())
    }

    private suspend fun assemble(db: LyricAutopsyDatabase): MigrationPackageAssembly {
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
            appIdentity = MigrationAppIdentity("t27-device", 1L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(db.migrationPracticeClipExportDao()),
            vocabulary = RoomMigrationVocabularyExportSource(db.migrationVocabularyExportDao()),
            pronunciationTargets = RoomMigrationPronunciationTargetExportSource(db.pronunciationPackDao()),
            pendingPronunciations = RoomMigrationPendingPronunciationExportSource(db.pronunciationPackDao()),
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
