package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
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
 * Ticket 14 · simple ZIP import through the real Room database and managed files:
 * language at preview, two labelled voices from file names, per-name errors,
 * offline decoding after the source is gone and an identical repeat that adds
 * nothing. A simple archive contributes no authoritative package or recording ID.
 */
@RunWith(AndroidJUnit4::class)
class SimpleZipImportDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private val databaseName = "ticket14-simple-$token.db"
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var sourceDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var repository: PronunciationPackRepository
    private val probe = AndroidPronunciationAudioProbe()

    @Before
    fun setUp() {
        context.deleteDatabase(databaseName)
        rootDir = File(context.filesDir, "simple-import-$token")
        workRoot = File(context.cacheDir, "simple-import-work-$token")
        sourceDir = File(context.cacheDir, "simple-import-src-$token")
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

    private fun reopenDatabase() {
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

    private fun simpleZip(name: String, entries: List<Pair<String, ByteArray>>): File =
        PronunciationPackFixtures.rawZip(File(sourceDir, name), entries)

    private fun voiceEntries(): List<Pair<String, ByteArray>> = listOf(
        "残る【のこる】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
        "残る【のこる】@男声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240),
        "beautiful.mp3" to PronunciationPackFixtures.wavBytes(durationMs = 300, frequency = 660.0),
    )

    private fun preview(outcome: PronunciationPackInspectionOutcome): PronunciationPackPreview {
        assertTrue("expected preview, got $outcome", outcome is PronunciationPackInspectionOutcome.Preview)
        return (outcome as PronunciationPackInspectionOutcome.Preview).preview
    }

    private fun applied(outcome: PronunciationPackInstallOutcome): PronunciationPackAppliedSummary {
        assertTrue("expected applied, got $outcome", outcome is PronunciationPackInstallOutcome.Applied)
        return (outcome as PronunciationPackInstallOutcome.Applied).summary
    }

    private fun packRows(): List<String> =
        database.openHelper.readableDatabase
            .query(
                "SELECT packUuid, language, packageId, version, displayName, enabled, " +
                    "priority, generation FROM pronunciation_packs ORDER BY priority, packUuid",
            )
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            listOf(
                                cursor.getString(0),
                                cursor.getString(1),
                                cursor.getString(2) ?: "NULL",
                                cursor.getString(3) ?: "NULL",
                                cursor.getString(4),
                                cursor.getInt(5).toString(),
                                cursor.getInt(6).toString(),
                                cursor.getString(7),
                            ).joinToString("|"),
                        )
                    }
                }
            }

    private fun recordingRows(): List<String> =
        database.openHelper.readableDatabase
            .query(
                "SELECT recordingUuid, packUuid, sourceId, normalizedForm, readingKey, label, " +
                    "sourceOrder, contentSha256, byteSize, durationMs, relativePath " +
                    "FROM pronunciation_recordings ORDER BY packUuid, sourceOrder, recordingUuid",
            )
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            listOf(
                                cursor.getString(0),
                                cursor.getString(1),
                                cursor.getString(2) ?: "NULL",
                                cursor.getString(3),
                                cursor.getString(4) ?: "NULL",
                                cursor.getString(5),
                                cursor.getInt(6).toString(),
                                cursor.getString(7),
                                cursor.getLong(8).toString(),
                                cursor.getLong(9).toString(),
                                cursor.getString(10),
                            ).joinToString("|"),
                        )
                    }
                }
            }

    private fun assertStagingEmpty() {
        val staging = File(rootDir, "staging")
        assertTrue(
            "staging must be empty, found ${staging.listFiles()?.map { it.name }}",
            staging.listFiles().orEmpty().isEmpty(),
        )
    }

    private fun assertInstalledSimpleCollectionDecodes(language: String) = runBlocking {
        val packs = database.pronunciationPackDao().simplePacks(language)
        assertEquals(1, packs.size)
        val pack = packs.single()
        assertNull(pack.packageId)
        assertNull(pack.version)
        val recordings = database.pronunciationPackDao().recordingsForPack(pack.packUuid)
        assertTrue(recordings.isNotEmpty())
        recordings.forEach { recording ->
            assertNull("a simple ZIP has no authoritative recording ID", recording.sourceId)
            val path = recording.relativePath
            assertNotNull(path)
            val file = File(rootDir, path!!)
            assertTrue("missing indexed file $path", file.isFile)
            assertEquals(recording.byteSize, file.length())
            assertEquals(recording.contentSha256, PronunciationPackFixtures.sha256(file))
            val result = probe.probe(file)
            assertTrue("indexed file $path did not decode: $result", result is PronunciationAudioProbeResult.Playable)
            assertEquals(recording.durationMs, (result as PronunciationAudioProbeResult.Playable).durationMs)
        }
        recordings
    }

    @Test
    fun asksForLanguageThenImportsEachNamedVoiceAndDecodesOffline() = runBlocking {
        val zip = simpleZip("个人收藏.zip", voiceEntries())

        val pending = repository.inspect(zip, "个人收藏.zip", 0L)
        assertTrue(
            "expected a language prompt, got $pending",
            pending is PronunciationPackInspectionOutcome.NeedsLanguage,
        )
        pending as PronunciationPackInspectionOutcome.NeedsLanguage
        assertEquals("个人收藏.zip", pending.archiveFileName)
        assertEquals(3, pending.fileCount)
        assertEquals(3, pending.recognizedCount)
        assertTrue(File(rootDir, "packs").listFiles().orEmpty().isEmpty())
        assertEquals(0, count("pronunciation_packs"))

        val preview = preview(
            repository.inspect(zip, "个人收藏.zip", 0L, SupportedLanguage.JAPANESE),
        )
        assertTrue(preview.isSimpleArchive)
        assertNull(preview.manifest)
        assertEquals(SupportedLanguage.JAPANESE, preview.language)
        assertEquals("个人收藏", preview.displayName)
        assertEquals("新安装 · 简单 ZIP", preview.statusLabel)
        assertEquals(3, preview.validCount)
        assertEquals(0, preview.rejectedCount)
        assertFalse(preview.requiresAcknowledgement)
        val simple = preview.simple!!
        assertEquals(SupportedLanguage.JAPANESE, simple.language)
        assertEquals(3, simple.fileCount)
        assertEquals(3, simple.recordingCount)
        assertEquals(1, simple.missingReadingCount)
        assertEquals(2, simple.voiceCount)
        assertEquals(3, preview.plannedRecordings.map { it.recordingUuid }.distinct().size)

        val voices = preview.accepted.associate { (it.displayHeadword to it.label) to it.readingKey }
        assertEquals(
            mapOf(
                ("残る" to "女声") to "のこる",
                ("残る" to "男声") to "のこる",
                ("beautiful" to "") to null,
            ),
            voices,
        )
        assertEquals(
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "残る"),
            preview.accepted.first { it.label == "男声" }.normalizedForm,
        )
        assertTrue(preview.accepted.all { it.sourceId == null })

        val summary = applied(repository.install(preview, acknowledged = false))
        assertTrue(summary.isSimpleArchive)
        assertNull(summary.packageId)
        assertNull(summary.version)
        assertEquals("ja", summary.language)
        assertEquals("个人收藏", summary.displayName)
        assertEquals(3, summary.recordingCount)
        assertFalse(summary.noChange)
        assertStagingEmpty()

        val pack = database.pronunciationPackDao().simplePacks("ja").single()
        assertEquals(preview.generation, pack.generation)
        assertTrue(pack.enabled)
        val recordings = assertInstalledSimpleCollectionDecodes("ja")
        assertEquals(setOf("女声", "男声", ""), recordings.map { it.label }.toSet())
        val unlabelled = recordings.single { it.label == "" }
        assertNull("a name without a reading keeps it missing", unlabelled.readingKey)
        assertEquals(
            "a label never substitutes a reading",
            "残る",
            recordings.first { it.label == "女声" }.normalizedForm,
        )

        // No learning record, dictionary row or assignment comes from an import.
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("lexemes"))
        assertEquals(0, count("occurrences"))
        assertEquals(0, count("pronunciation_targets"))
        assertEquals(0, count("pronunciation_links"))
        assertEquals(0, count("pending_pronunciations"))

        // Delete the source ZIP and reopen offline: both voices still decode.
        assertTrue(zip.delete())
        reopenDatabase()
        val offline = assertInstalledSimpleCollectionDecodes("ja")
        val nokoru = VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "残る")
        assertEquals(2, offline.count { it.normalizedForm == nokoru })
        assertEquals(setOf("女声", "男声"), offline.filter { it.normalizedForm == nokoru }.map { it.label }.toSet())
        assertEquals(3, count("pronunciation_recordings"))
    }

    @Test
    fun identicalInventoryIsANoOpEvenWhenTheArchiveIsRebuilt() = runBlocking<Unit> {
        val first = simpleZip("第一份.zip", voiceEntries())
        val firstPreview = preview(
            repository.inspect(first, "第一份.zip", 0L, SupportedLanguage.JAPANESE),
        )
        applied(repository.install(firstPreview, acknowledged = false))
        val packsBefore = packRows()
        val recordingsBefore = recordingRows()
        val filesBefore = PronunciationPackFixtures.directoryHashes(rootDir)

        val rebuilt = simpleZip("第二份.zip", voiceEntries().reversed())
        val secondPreview = preview(
            repository.inspect(rebuilt, "第二份.zip", 0L, SupportedLanguage.JAPANESE),
        )
        assertTrue(secondPreview.isIdentical)
        assertFalse(secondPreview.needsNewGeneration)
        assertEquals("内容一致，无需更改", secondPreview.statusLabel)
        assertEquals(firstPreview.proposedPackUuid, secondPreview.proposedPackUuid)
        assertEquals(firstPreview.generation, secondPreview.generation)
        assertEquals(0, secondPreview.additions)
        assertEquals(3, secondPreview.retained)
        assertEquals(0, secondPreview.removals)

        val summary = applied(repository.install(secondPreview, acknowledged = false))
        assertTrue(summary.noChange)
        assertEquals(packsBefore, packRows())
        assertEquals(recordingsBefore, recordingRows())
        assertEquals(filesBefore, PronunciationPackFixtures.directoryHashes(rootDir))
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(3, count("pronunciation_recordings"))
        assertStagingEmpty()
        assertInstalledSimpleCollectionDecodes("ja")
    }

    @Test
    fun malformedAmbiguousAndUndecodableFilesAreReportedIndividually() = runBlocking<Unit> {
        val zip = simpleZip(
            "混合.zip",
            listOf(
                "残る【のこる】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
                "残る【のこる.mp3" to PronunciationPackFixtures.wavBytes(),
                "明日【あした】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
                "明日【あした】@女声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 400),
                "生【なま】@男声.mp3" to "this is not audio".toByteArray(),
            ),
        )
        val preview = preview(
            repository.inspect(zip, "混合.zip", 0L, SupportedLanguage.JAPANESE),
        )
        assertEquals(1, preview.validCount)
        assertEquals(4, preview.rejectedCount)
        assertTrue(preview.requiresAcknowledgement)
        assertFalse(preview.canConfirm(acknowledged = false))
        val byPath = preview.rejected.associateBy { it.audioPath }
        assertEquals(
            PronunciationPackErrorKind.INVALID_ROW,
            byPath.getValue("残る【のこる.mp3").kind,
        )
        assertEquals(
            PronunciationPackErrorKind.AMBIGUOUS_NAME,
            byPath.getValue("明日【あした】@女声.mp3").kind,
        )
        assertEquals(
            PronunciationPackErrorKind.AMBIGUOUS_NAME,
            byPath.getValue("明日【あした】@女声.wav").kind,
        )
        assertEquals(
            PronunciationPackErrorKind.UNDECODABLE,
            byPath.getValue("生【なま】@男声.mp3").kind,
        )
        assertTrue(byPath.getValue("生【なま】@男声.mp3").reason.isNotBlank())

        val unacknowledged = repository.install(preview, acknowledged = false)
        assertTrue(unacknowledged is PronunciationPackInstallOutcome.Failed)
        assertEquals(0, count("pronunciation_packs"))
        assertEquals(0, count("pronunciation_recordings"))

        val summary = applied(repository.install(preview, acknowledged = true))
        assertEquals(1, summary.recordingCount)
        assertEquals(4, summary.rejectedCount)
        val installed = database.pronunciationPackDao()
            .simplePacks("ja")
            .flatMap { database.pronunciationPackDao().recordingsForPack(it.packUuid) }
        assertEquals(1, installed.size)
        assertEquals(
            VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "残る"),
            installed.single().normalizedForm,
        )
        assertEquals("のこる", installed.single().readingKey)
        assertEquals("女声", installed.single().label)
        assertStagingEmpty()
        assertInstalledSimpleCollectionDecodes("ja")
    }

    @Test
    fun twoRecordingsWithoutAReadingStaySeparateAndUnassigned() = runBlocking {
        val zip = simpleZip(
            "record.zip",
            listOf(
                "record.mp3" to PronunciationPackFixtures.mp3Bytes(),
                "record@男声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 260),
            ),
        )
        val preview = preview(
            repository.inspect(zip, "record.zip", 0L, SupportedLanguage.ENGLISH),
        )
        assertEquals(2, preview.validCount)
        assertEquals(2, preview.simple!!.missingReadingCount)
        assertEquals(1, preview.simple!!.voiceCount)
        applied(repository.install(preview, acknowledged = false))

        val recordings = database.pronunciationPackDao()
            .simplePacks("en")
            .flatMap { database.pronunciationPackDao().recordingsForPack(it.packUuid) }
        assertEquals(2, recordings.size)
        assertTrue(recordings.all { it.readingKey == null })
        assertEquals(setOf("", "男声"), recordings.map { it.label }.toSet())
        assertEquals(0, count("pronunciation_targets"))
        assertEquals(0, count("pronunciation_links"))
    }
}
