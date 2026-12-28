package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.DictionaryPackageReceiptEntity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.UserOverrideEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
import java.io.File
import java.util.UUID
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

/**
 * Ticket 16 · managing installed packs through the real repository and managed
 * files: per-language priority, disabling and re-enabling with candidate
 * availability and a retained star, then pack-only, dictionary-only and joint
 * removal with preview counts, receipt handling, released storage and every
 * unrelated learner record kept.
 */
@RunWith(AndroidJUnit4::class)
class PackManagementDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private val databaseName = "ticket16-management-$token.db"
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var sourceDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var repository: PronunciationPackRepository
    private val probe = AndroidPronunciationAudioProbe()

    private val mp3 = PronunciationPackFixtures.mp3Bytes()
    private val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
    private val secondWav = PronunciationPackFixtures.wavBytes(durationMs = 300)
    private var nextTargetId = 9_000L

    @Before
    fun setUp() {
        context.deleteDatabase(databaseName)
        rootDir = File(context.filesDir, "ticket16-$token")
        workRoot = File(context.cacheDir, "ticket16-work-$token")
        sourceDir = File(context.cacheDir, "ticket16-src-$token")
        rootDir.mkdirs()
        workRoot.mkdirs()
        sourceDir.mkdirs()
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot, probe)
        database = openDatabase()
        repository = PronunciationPackRepository(database, environment)
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        context.deleteDatabase(databaseName)
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
        sourceDir.deleteRecursively()
    }

    private fun openDatabase(): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()

    private fun reopenLikeRestart() {
        database.close()
        database = openDatabase()
        repository = PronunciationPackRepository(database, environment)
    }

    private fun count(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table")
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private suspend fun installPack(
        fileName: String,
        packageId: String,
        language: String,
        displayName: String,
        rows: List<String>,
        audio: Map<String, ByteArray>,
    ): PronunciationPackAppliedSummary {
        val zip = PronunciationPackFixtures.zip(
            file = File(sourceDir, fileName),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = packageId,
                name = displayName,
                language = language,
            ),
            table = PronunciationPackFixtures.tableCsv(*rows.toTypedArray()),
            audio = audio,
        )
        val inspected = repository.inspect(zip, fileName, 0L)
        assertTrue("expected preview, got $inspected", inspected is PronunciationPackInspectionOutcome.Preview)
        val preview = (inspected as PronunciationPackInspectionOutcome.Preview).preview
        val installed = repository.install(preview, acknowledged = false)
        assertTrue("expected applied, got $installed", installed is PronunciationPackInstallOutcome.Applied)
        return (installed as PronunciationPackInstallOutcome.Applied).summary
    }

    private suspend fun installJapanesePacks() {
        installPack(
            fileName = "ja-a.zip",
            packageId = "lyricautopsy.ja.everyday",
            language = "ja",
            displayName = "日语日常发音包",
            rows = listOf(
                "ja-a-1,残る,のこる,女声,audio/ja_a_001.mp3",
                "ja-a-2,明日,あした,女声,audio/ja_a_002.wav",
            ),
            audio = mapOf(
                "audio/ja_a_001.mp3" to mp3,
                "audio/ja_a_002.wav" to wav,
            ),
        )
        installPack(
            fileName = "ja-b.zip",
            packageId = "lyricautopsy.ja.extra",
            language = "ja",
            displayName = "日语补充包",
            rows = listOf("ja-b-1,残る,のこる,男声,audio/ja_b_001.wav"),
            audio = mapOf("audio/ja_b_001.wav" to secondWav),
        )
    }

    private suspend fun installEnglishPack() {
        installPack(
            fileName = "en-a.zip",
            packageId = "lyricautopsy.en.everyday",
            language = "en",
            displayName = "英语日常发音包",
            rows = listOf("en-a-1,saw,sɔː,女声,audio/en_a_001.mp3"),
            audio = mapOf("audio/en_a_001.mp3" to mp3),
        )
    }

    private suspend fun installedPack(packageId: String): com.lyricautopsy.app.data.PronunciationPackEntity =
        requireNotNull(database.pronunciationPackDao().findStandardPack("ja", packageId)) {
            "pack $packageId must be installed"
        }

    private suspend fun candidates(language: String, form: String) =
        eligiblePackCandidates(database.pronunciationPackDao().candidateRows(language, form))

    /** A dictionary-only annotation target with one starred personal-style link. */
    private fun seedStarredLink(recordingUuid: String, language: String = "ja", form: String = "残る") {
        val targetId = nextTargetId++
        val db = database.openHelper.writableDatabase
        db.execSQL(
            "INSERT INTO pronunciation_targets " +
                "(id, lexemeId, dictionarySource, language, normalizedForm, displayForm, " +
                "flagged, readingNote) " +
                "VALUES (?, NULL, 'builtin', ?, ?, ?, 0, NULL)",
            arrayOf(targetId, language, form, form),
        )
        db.execSQL(
            "INSERT INTO pronunciation_links " +
                "(targetId, recordingUuid, kind, customLabel, sortOrder, preferred) " +
                "VALUES (?, ?, 'STARRED', NULL, 0, 1)",
            arrayOf(targetId, recordingUuid),
        )
    }

    /**
     * A personal attachment in private storage with its target and star. It is
     * outside every pack, so no pack or dictionary removal may touch it.
     */
    private fun seedPersonalRecording(
        language: String = "ja",
        form: String = "残る",
    ): String {
        val recordingUuid = UUID.randomUUID().toString()
        val relativePath = "personal/$recordingUuid.mp3"
        val file = File(rootDir, relativePath)
        file.parentFile?.mkdirs()
        file.writeBytes(mp3)
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO pronunciation_recordings " +
                "(recordingUuid, packUuid, sourceId, normalizedForm, readingKey, label, " +
                "sourceOrder, contentSha256, byteSize, durationMs, relativePath) " +
                "VALUES (?, NULL, NULL, ?, ?, '个人', 0, ?, ?, 200, ?)",
            arrayOf(
                recordingUuid,
                form,
                "のこる",
                PronunciationPackFixtures.sha256(mp3),
                mp3.size,
                relativePath,
            ),
        )
        seedStarredLink(recordingUuid, language, form)
        return recordingUuid
    }

    private suspend fun seedDictionary(language: String, forms: List<String>) {
        val dao = database.vocabularyDictionaryDao()
        forms.forEachIndexed { index, form ->
            dao.insertEntry(
                VocabularyEntryEntity(
                    language = language,
                    normalizedForm = form,
                    displayForm = form,
                    searchKey = vocabularySearchKey(language, form),
                ),
            )
            dao.insertSenses(
                listOf(
                    VocabularySenseEntity(
                        language = language,
                        normalizedForm = form,
                        senseOrder = 0,
                        partOfSpeech = "noun",
                        meaning = "词义 $index",
                        ipa = if (language == "en") "sɔː" else null,
                        reading = if (language == "ja") "よみ" else null,
                    ),
                ),
            )
        }
    }

    private fun seedReceipts(packageIds: List<String>) {
        val db = database.openHelper.writableDatabase
        packageIds.forEach { packageId ->
            db.execSQL(
                "INSERT OR REPLACE INTO dictionary_package_receipts " +
                    "(language, packageId, version, appliedRevision) VALUES ('ja', ?, '1.0.0', 3)",
                arrayOf(packageId),
            )
        }
    }

    /** The shipped core language descriptors, which no removal may touch. */
    private fun seedBuiltInLanguagePacks() {
        database.openHelper.writableDatabase.execSQL(
            "INSERT OR REPLACE INTO language_packs " +
                "(language, version, sizeBytes, license, installationState, updatedAt) " +
                "VALUES ('ja', '1.0.0', 0, 'builtin', 'INSTALLED', 0), " +
                "('en', '1.0.0', 0, 'builtin', 'INSTALLED', 0)",
        )
    }

    /** A real lexeme with study content, a review state and a correction. */
    private suspend fun seedLearningData(): Long {
        val lexemeId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = UUID.randomUUID().toString(),
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "verb",
                ipa = null,
                reading = "のこる",
                baseMeaning = "to remain",
                meaningSource = "DICTIONARY",
                createdAt = 1_000L,
            ),
        )
        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "GOOD",
                lastReviewedAt = 2_000L,
                dueAt = 3_000L,
                reviewCount = 2,
                updatedAt = 2_000L,
            ),
        )
        database.userContentDao().upsertContent(
            UserLexemeContentEntity(lexemeId = lexemeId, note = "个人笔记", updatedAt = 2_000L),
        )
        database.userContentDao().upsertOverride(
            UserOverrideEntity(
                lexemeId = lexemeId,
                field = UserOverrideField.MEANING.storageKey,
                value = "留下",
                updatedAt = 2_000L,
            ),
        )
        // An assigned occurrence in one song line and one review history row.
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = UUID.randomUUID().toString(),
                title = "残って",
                artist = "Fixture",
                durationMs = 20_000L,
                primaryLanguage = "ja",
                sourceFingerprint = UUID.randomUUID().toString(),
                createdAt = 1_000L,
            ),
        )
        val lineText = "残って残る"
        database.trackDao().insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 0L,
                    rawEndTimeMs = 5_000L,
                    rawLineNumber = 1,
                    rawText = lineText,
                    startTimeMs = 0L,
                    endTimeMs = 5_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = lineText,
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        val versionUuid = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        val line = database.lexemeDao().lyricLinesForVersion(trackId, versionUuid).single()
        val start = line.normalizedText.indexOf("残る")
        database.lexemeDao().insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = line.lyricLineId,
                    language = "ja",
                    surface = "残る",
                    utf16Start = start,
                    utf16End = start + 2,
                    contextualMeaning = null,
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = 1_000L,
                ),
            ),
        )
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO review_events " +
                "(externalUuid, lexemeId, initialRating, finalRating, wasRerated, detailOpened, " +
                "occurredAt, responseTimeMs, schedulerVersion) " +
                "VALUES (?, ?, 'KNOW', 'KNOW', 0, 0, 2000, NULL, 'legacy')",
            arrayOf(UUID.randomUUID().toString(), lexemeId),
        )
        return lexemeId
    }

    private fun packGenerationDir(language: String, generation: String?) =
        File(rootDir, "packs/$language/$generation")

    private fun assertPackDecodes(packUuid: String) = runBlocking {
        val rows = database.pronunciationPackDao().recordingsForPack(packUuid)
        assertTrue("pack must keep recordings", rows.isNotEmpty())
        rows.forEach { row ->
            val file = File(rootDir, requireNotNull(row.relativePath))
            assertTrue("missing indexed file ${row.relativePath}", file.isFile)
            assertEquals(row.contentSha256, PronunciationPackFixtures.sha256(file))
        }
    }

    private fun snapshot(): Map<String, String> {
        val tables = listOf(
            "lexemes",
            "occurrences",
            "tracks",
            "lyric_lines",
            "review_states",
            "review_events",
            "user_lexeme_content",
            "user_overrides",
            "language_packs",
            "vocabulary_entries",
            "vocabulary_senses",
            "dictionary_package_receipts",
            "pronunciation_packs",
            "pronunciation_recordings",
            "pronunciation_targets",
            "pronunciation_links",
        )
        return tables.associateWith { "$it=${count(it)}" } +
            PronunciationPackFixtures.directoryHashes(rootDir).mapKeys { "file:${it.key}" }
    }

    @Test
    fun reorderDisableAndReopenKeepPriorityCandidatesAndStarredPreference() = runBlocking {
        installJapanesePacks()
        installEnglishPack()
        val packA = installedPack("lyricautopsy.ja.everyday")
        val packB = installedPack("lyricautopsy.ja.extra")
        val enPack = requireNotNull(
            database.pronunciationPackDao().findStandardPack("en", "lyricautopsy.en.everyday"),
        )
        val recA = database.pronunciationPackDao().recordingsForPack(packA.packUuid)
            .first { it.sourceId == "ja-a-1" }
        val recB = database.pronunciationPackDao().recordingsForPack(packB.packUuid)
            .first { it.sourceId == "ja-b-1" }
        seedStarredLink(recA.recordingUuid)

        // Overlapping packs: the language priority decides which voice is offered first.
        assertEquals(
            listOf(recA.recordingUuid, recB.recordingUuid),
            candidates("ja", "残る").map { it.recordingUuid },
        )
        assertEquals(listOf(true, false), candidates("ja", "残る").map { it.preferred })

        val reordered = repository.reorderPacks(
            "ja",
            listOf(packB.packUuid, packA.packUuid),
        )
        assertTrue("expected updated, got $reordered", reordered is PackManagementOutcome.Updated)
        assertEquals(
            listOf(packB.packUuid, packA.packUuid),
            repository.removalInventory("ja").packs.map { it.packUuid },
        )
        assertEquals(
            listOf(recB.recordingUuid, recA.recordingUuid),
            candidates("ja", "残る").map { it.recordingUuid },
        )
        assertEquals(
            "the star is reported, not moved by priority",
            listOf(false, true),
            candidates("ja", "残る").map { it.preferred },
        )

        // Disabling suspends the pack's candidates but keeps priority and the star.
        assertTrue(
            repository.setPackEnabled(packA.packUuid, false) is PackManagementOutcome.Updated,
        )
        assertEquals(listOf(recB.recordingUuid), candidates("ja", "残る").map { it.recordingUuid })
        assertEquals(1, count("pronunciation_links"))
        assertEquals(1, requireNotNull(database.pronunciationPackDao().findPack(packA.packUuid)).priority)
        assertFalse(requireNotNull(database.pronunciationPackDao().findPack(packA.packUuid)).enabled)
        assertPackDecodes(packB.packUuid)

        // Reopening the library keeps the order, the suspended pack and the star.
        reopenLikeRestart()
        assertEquals(
            listOf(packB.packUuid, packA.packUuid),
            repository.removalInventory("ja").packs.map { it.packUuid },
        )
        assertFalse(requireNotNull(database.pronunciationPackDao().findPack(packA.packUuid)).enabled)
        assertNull(candidates("ja", "残る").firstOrNull { it.recordingUuid == recA.recordingUuid })
        assertEquals(1, count("pronunciation_links"))

        // Re-enabling restores the same preference silently.
        assertTrue(
            repository.setPackEnabled(packA.packUuid, true) is PackManagementOutcome.Updated,
        )
        val restored = candidates("ja", "残る")
        assertEquals(listOf(recB.recordingUuid, recA.recordingUuid), restored.map { it.recordingUuid })
        assertEquals(listOf(false, true), restored.map { it.preferred })

        // The other language keeps its own priority, enabled state and candidates.
        assertEquals(0, requireNotNull(database.pronunciationPackDao().findPack(enPack.packUuid)).priority)
        assertTrue(requireNotNull(database.pronunciationPackDao().findPack(enPack.packUuid)).enabled)
        assertEquals(1, candidates("en", "saw").size)
    }

    @Test
    fun packOnlyRemovalPreviewsItsScopeThenReleasesStorageAndKeepsEverythingElse() = runBlocking {
        installJapanesePacks()
        installEnglishPack()
        val packA = installedPack("lyricautopsy.ja.everyday")
        val packB = installedPack("lyricautopsy.ja.extra")
        seedDictionary("ja", listOf("残る", "明日", "生"))
        seedDictionary("en", listOf("saw"))
        seedReceipts(listOf("lyricautopsy.ja.everyday", "lyricautopsy.ja.extra"))
        val personalUuid = seedPersonalRecording()
        seedLearningData()
        val before = snapshot()

        val inventory = repository.removalInventory("ja")
        assertEquals(3, inventory.dictionaryEntries)
        assertTrue(inventory.dictionaryTextBytes > 0L)
        assertEquals(2, inventory.dictionaryReceipts)
        assertEquals(2, inventory.packs.size)
        assertEquals(1, inventory.personalRecordings)

        val plan = planPackRemoval(inventory, dictionary = false, packUuids = setOf(packB.packUuid))
        assertNull(plan.blocker)
        assertEquals(listOf("日语补充包"), plan.selectedNames)
        assertEquals(1, plan.recordingsRemoved)
        assertEquals(
            inventory.packs.first { it.packUuid == packB.packUuid }.totalBytes,
            plan.estimatedSavingsBytes,
        )
        assertEquals("预览不得改动任何数据", before, snapshot())

        val outcome = repository.removeSelection(plan)
        assertTrue("expected removed, got $outcome", outcome is PackRemovalOutcome.Removed)
        val summary = (outcome as PackRemovalOutcome.Removed).summary
        assertEquals(1, summary.removedPacks)
        assertEquals(1, summary.removedRecordings)
        assertEquals(0, summary.removedDictionaryEntries)
        assertEquals(0, summary.clearedDictionaryReceipts)
        assertEquals(plan.estimatedSavingsBytes, summary.releasedBytes)

        // The selected pack and its managed files are gone.
        assertNull(database.pronunciationPackDao().findStandardPack("ja", "lyricautopsy.ja.extra"))
        assertFalse(packGenerationDir("ja", packB.generation).exists())
        // Audio removal keeps the merged dictionary and its receipts.
        assertEquals(3, count("vocabulary_entries WHERE language = 'ja'"))
        assertEquals(2, count("dictionary_package_receipts"))
        // The unrelated pack still plays its files.
        assertNotNull(database.pronunciationPackDao().findStandardPack("ja", "lyricautopsy.ja.everyday"))
        assertTrue(packGenerationDir("ja", packA.generation).isDirectory)
        assertPackDecodes(packA.packUuid)
        // Personal attachments, stars, corrections, learning entries and history stay.
        assertEquals(1, count("pronunciation_links"))
        assertEquals(1, count("pronunciation_targets"))
        assertEquals(1, count("pronunciation_recordings WHERE packUuid IS NULL"))
        assertTrue(File(rootDir, "personal/$personalUuid.mp3").isFile)
        assertEquals(1, count("lexemes"))
        assertEquals(1, count("review_states"))
        assertEquals(1, count("occurrences"))
        assertEquals(1, count("review_events"))
        assertEquals(1, count("user_lexeme_content"))
        assertEquals(1, count("user_overrides"))
        assertEquals(3, count("vocabulary_entries WHERE language = 'ja'"))
        assertEquals(1, count("vocabulary_entries WHERE language = 'en'"))
    }

    @Test
    fun dictionaryOnlyRemovalNamesTheWholeDictionaryClearsItsReceiptsAndKeepsAudio() = runBlocking {
        installJapanesePacks()
        installEnglishPack()
        val packA = installedPack("lyricautopsy.ja.everyday")
        seedDictionary("ja", listOf("残る", "明日"))
        seedDictionary("en", listOf("saw"))
        seedReceipts(listOf("lyricautopsy.ja.everyday", "lyricautopsy.ja.extra"))
        seedLearningData()
        val revisionBefore = database.vocabularyDictionaryDao().dictionaryRevision("ja") ?: 0L

        val inventory = repository.removalInventory("ja")
        val plan = planPackRemoval(inventory, dictionary = true, packUuids = emptySet())
        assertNull(plan.blocker)
        assertTrue(plan.namesDictionary)
        assertEquals("日语 · 整本导入词典", plan.dictionaryName)
        assertEquals(listOf("日语 · 整本导入词典"), plan.selectedNames)
        assertEquals(2, plan.dictionaryEntries)
        assertEquals(0, plan.recordingsRemoved)
        assertEquals(inventory.dictionaryTextBytes, plan.estimatedSavingsBytes)

        val outcome = repository.removeSelection(plan)
        assertTrue("expected removed, got $outcome", outcome is PackRemovalOutcome.Removed)
        val summary = (outcome as PackRemovalOutcome.Removed).summary
        assertEquals(2, summary.removedDictionaryEntries)
        assertEquals(2, summary.clearedDictionaryReceipts)
        assertEquals(0, summary.removedPacks)

        assertEquals(0, database.vocabularyDictionaryDao().countEntriesForLanguage("ja"))
        assertEquals(0, database.pronunciationPackDao().dictionaryReceipts("ja").size)
        assertTrue(
            "the dictionary revision must advance after removal",
            (database.vocabularyDictionaryDao().dictionaryRevision("ja") ?: 0L) > revisionBefore,
        )
        // Every installed pack of that language keeps its rows and files.
        assertEquals(2, repository.removalInventory("ja").packs.size)
        assertPackDecodes(packA.packUuid)
        // The other language's dictionary and receipts are untouched.
        assertEquals(1, database.vocabularyDictionaryDao().countEntriesForLanguage("en"))
        assertEquals(1, count("lexemes"))
        assertEquals(1, count("review_states"))
        assertEquals(1, count("occurrences"))
        assertEquals(1, count("review_events"))
        assertEquals(1, count("user_overrides"))
    }

    @Test
    fun jointRemovalNamesBothScopesAndLeavesUnrelatedLanguagesAndStudyData() = runBlocking {
        installJapanesePacks()
        installEnglishPack()
        val packA = installedPack("lyricautopsy.ja.everyday")
        val packB = installedPack("lyricautopsy.ja.extra")
        seedDictionary("ja", listOf("残る", "明日"))
        seedDictionary("en", listOf("saw"))
        seedReceipts(listOf("lyricautopsy.ja.everyday"))
        val personalUuid = seedPersonalRecording()
        seedLearningData()
        seedBuiltInLanguagePacks()

        val inventory = repository.removalInventory("ja")
        val plan = planPackRemoval(
            inventory,
            dictionary = true,
            packUuids = setOf(packA.packUuid, packB.packUuid),
        )
        assertNull(plan.blocker)
        assertEquals(
            listOf("日语 · 整本导入词典", "日语日常发音包", "日语补充包"),
            plan.selectedNames,
        )
        assertEquals(3, plan.recordingsRemoved)
        assertEquals(
            inventory.dictionaryTextBytes + inventory.packs.sumOf { it.totalBytes },
            plan.estimatedSavingsBytes,
        )

        val outcome = repository.removeSelection(plan)
        assertTrue("expected removed, got $outcome", outcome is PackRemovalOutcome.Removed)
        val summary = (outcome as PackRemovalOutcome.Removed).summary
        assertEquals(2, summary.removedPacks)
        assertEquals(3, summary.removedRecordings)
        assertEquals(2, summary.removedDictionaryEntries)
        assertEquals(1, summary.clearedDictionaryReceipts)

        assertEquals(0, count("pronunciation_packs WHERE language = 'ja'"))
        assertFalse(packGenerationDir("ja", packA.generation).exists())
        assertFalse(packGenerationDir("ja", packB.generation).exists())
        assertEquals(0, database.vocabularyDictionaryDao().countEntriesForLanguage("ja"))
        assertEquals(0, database.pronunciationPackDao().dictionaryReceipts("ja").size)

        // Personal attachment, its target and star outlive the packs; learning
        // data and its history are untouched.
        assertEquals(1, count("pronunciation_targets"))
        assertEquals(1, count("pronunciation_links"))
        assertEquals(1, count("pronunciation_recordings WHERE packUuid IS NULL"))
        assertTrue(File(rootDir, "personal/$personalUuid.mp3").isFile)
        assertEquals(1, count("lexemes"))
        assertEquals(1, count("review_states"))
        assertEquals(1, count("occurrences"))
        assertEquals(1, count("review_events"))
        assertEquals(1, count("user_lexeme_content"))
        assertEquals(1, count("user_overrides"))
        assertEquals("内置核心语言包必须保留", 2, count("language_packs"))

        // The other language keeps its dictionary, pack and candidates.
        assertEquals(1, database.vocabularyDictionaryDao().countEntriesForLanguage("en"))
        assertEquals(1, count("pronunciation_packs WHERE language = 'en'"))
        assertEquals(1, candidates("en", "saw").size)

        // The management surface now reports the language as empty.
        val empty = repository.removalInventory("ja")
        assertEquals(0, empty.packs.size)
        assertEquals(0, empty.dictionaryEntries)
        assertEquals(0, empty.dictionaryReceipts)
    }

    @Test
    fun cancelStaleAndFailedRemovalLeaveTheInstalledContentUsable() = runBlocking {
        installJapanesePacks()
        seedDictionary("ja", listOf("残る"))
        val packA = installedPack("lyricautopsy.ja.everyday")
        val packB = installedPack("lyricautopsy.ja.extra")
        val before = snapshot()

        // Cancelling the preview writes nothing at all.
        val preview = planPackRemoval(
            repository.removalInventory("ja"),
            dictionary = true,
            packUuids = setOf(packB.packUuid),
        )
        assertNull(preview.blocker)
        assertEquals(before, snapshot())

        // A change after the preview makes the plan stale instead of applying it.
        val staleInventory = repository.removalInventory("ja")
        repository.setPackEnabled(packB.packUuid, false)
        val afterChange = snapshot()
        val stale = repository.removeSelection(
            planPackRemoval(staleInventory, dictionary = false, packUuids = setOf(packB.packUuid)),
        )
        assertTrue("expected stale, got $stale", stale is PackRemovalOutcome.Stale)
        assertEquals(afterChange, snapshot())
        repository.setPackEnabled(packB.packUuid, true)

        // A failing write rolls the whole removal back.
        val failing = PronunciationPackRepository(
            database,
            environment,
            failureHook = { error("synthetic removal failure") },
        )
        val retryPlan = planPackRemoval(
            failing.removalInventory("ja"),
            dictionary = true,
            packUuids = setOf(packB.packUuid),
        )
        val beforeFailed = snapshot()
        val failed = failing.removeSelection(retryPlan)
        assertTrue("expected failed, got $failed", failed is PackRemovalOutcome.Failed)
        assertTrue((failed as PackRemovalOutcome.Failed).reason.contains("未修改任何内容"))
        assertEquals(beforeFailed, snapshot())
        assertEquals(1, count("vocabulary_entries"))
        assertNotNull(database.pronunciationPackDao().findStandardPack("ja", "lyricautopsy.ja.extra"))
        assertTrue(packGenerationDir("ja", packB.generation).isDirectory)
        assertPackDecodes(packB.packUuid)

        // The same plan, retried against the committed state, succeeds.
        val retried = repository.removeSelection(retryPlan)
        assertTrue("expected removed, got $retried", retried is PackRemovalOutcome.Removed)
        assertNull(database.pronunciationPackDao().findStandardPack("ja", "lyricautopsy.ja.extra"))
        assertEquals(0, repository.removalInventory("ja").dictionaryEntries)
        assertPackDecodes(packA.packUuid)
    }

    @Test
    fun removalWithASharedMediaReferenceKeepsTheReferencedBytes() = runBlocking {
        installJapanesePacks()
        val packA = installedPack("lyricautopsy.ja.everyday")
        val packB = installedPack("lyricautopsy.ja.extra")
        val sharedRelative = "packs/ja/${packB.generation}/shared-personal.mp3"
        val sharedFile = File(rootDir, sharedRelative)
        sharedFile.writeBytes(mp3)
        // A personal recording whose managed file lives inside the selected pack's
        // generation: the final link still points there, so the bytes must survive.
        val personalUuid = UUID.randomUUID().toString()
        database.pronunciationPackDao().insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = personalUuid,
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "残る",
                    readingKey = "のこる",
                    label = "个人",
                    sourceOrder = 0,
                    contentSha256 = PronunciationPackFixtures.sha256(mp3),
                    byteSize = mp3.size.toLong(),
                    durationMs = 200L,
                    relativePath = sharedRelative,
                ),
            ),
        )
        seedStarredLink(personalUuid)

        val plan = planPackRemoval(
            repository.removalInventory("ja"),
            dictionary = false,
            packUuids = setOf(packA.packUuid, packB.packUuid),
        )
        val outcome = repository.removeSelection(plan)
        assertTrue("expected removed, got $outcome", outcome is PackRemovalOutcome.Removed)

        // The shared file and the generation that still holds it survive.
        assertTrue("a referenced managed file must survive", sharedFile.isFile)
        assertEquals(sharedRelative, database.pronunciationPackDao().referencedPaths().single())
        assertEquals(0, count("pronunciation_packs"))
        // Releasing the final link lets the next cleanup reclaim it.
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM pronunciation_links WHERE recordingUuid = ?",
            arrayOf(personalUuid),
        )
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM pronunciation_recordings WHERE recordingUuid = ?",
            arrayOf(personalUuid),
        )
        repository.cleanupUnreferencedFiles()
        assertFalse(packGenerationDir("ja", packB.generation).exists())
    }
}
