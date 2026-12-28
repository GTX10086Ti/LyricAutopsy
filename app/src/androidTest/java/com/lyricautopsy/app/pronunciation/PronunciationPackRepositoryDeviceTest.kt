package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PronunciationPackRepositoryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private val databaseName = "ticket12-pack-$token.db"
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
        rootDir = File(context.filesDir, "pronunciation-test-$token")
        workRoot = File(context.cacheDir, "pronunciation-work-$token")
        sourceDir = File(context.cacheDir, "pronunciation-src-$token")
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

    private fun packRows(): List<String> =
        database.openHelper.readableDatabase
            .query(
                "SELECT packUuid, language, packageId, version, displayName, enabled, priority, generation " +
                    "FROM pronunciation_packs ORDER BY language, priority, packUuid",
            )
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            listOf(
                                cursor.getString(0),
                                cursor.getString(1),
                                cursor.getString(2),
                                cursor.getString(3),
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
                                cursor.getString(2),
                                cursor.getString(3),
                                cursor.getString(4),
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

    private fun preview(outcome: PronunciationPackInspectionOutcome): PronunciationPackPreview {
        assertTrue("expected preview, got $outcome", outcome is PronunciationPackInspectionOutcome.Preview)
        return (outcome as PronunciationPackInspectionOutcome.Preview).preview
    }

    private fun rejected(outcome: PronunciationPackInspectionOutcome): PronunciationPackInspectionOutcome.Rejected {
        assertTrue("expected rejection, got $outcome", outcome is PronunciationPackInspectionOutcome.Rejected)
        return outcome as PronunciationPackInspectionOutcome.Rejected
    }

    private fun applied(outcome: PronunciationPackInstallOutcome): PronunciationPackAppliedSummary {
        assertTrue("expected applied, got $outcome", outcome is PronunciationPackInstallOutcome.Applied)
        return (outcome as PronunciationPackInstallOutcome.Applied).summary
    }

    private fun seedLearningAndDictionaryData() = runBlocking {
        val dictionary = database.vocabularyDictionaryDao()
        dictionary.insertEntry(
            VocabularyEntryEntity(
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                searchKey = vocabularySearchKey(SupportedLanguage.JAPANESE, "残る"),
            ),
        )
        dictionary.insertSenses(
            listOf(
                VocabularySenseEntity(
                    language = "ja",
                    normalizedForm = "残る",
                    senseOrder = 0,
                    partOfSpeech = "动词",
                    meaning = "留下",
                    ipa = null,
                    reading = "のこる",
                ),
            ),
        )
        database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "ticket12-lexeme-1",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "动词",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下",
                meaningSource = "DICTIONARY",
                createdAt = 1L,
            ),
        )
    }

    private fun learningCounts(): Map<String, Int> = listOf(
        "vocabulary_entries",
        "vocabulary_senses",
        "lexemes",
        "occurrences",
        "pronunciation_targets",
        "pronunciation_links",
        "pending_pronunciations",
    ).associateWith { count(it) }

    private fun japaneseZip(name: String = "ja-pack.zip"): File {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        return PronunciationPackFixtures.zip(
            file = File(sourceDir, name),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.everyday",
                version = "1.0.0",
                name = "日语日常发音包",
                language = "ja",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,残る,のこる,男声,audio/ja_000002.wav",
                "ja-3,明日,あした,女声,audio/ja_000003.mp3",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to wav,
                "audio/ja_000003.mp3" to mp3,
            ),
        )
    }

    private fun englishZip(name: String = "en-pack.zip"): File {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 260, frequency = 550.0)
        return PronunciationPackFixtures.zip(
            file = File(sourceDir, name),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.en.everyday",
                version = "2.0.0",
                name = "English Everyday Pronunciation",
                language = "en",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "en-1,Record,ˈrɛkɔːd,男声,audio/en_000001.mp3",
                "en-2,beautiful,ˈbjuːtɪfəl,女声,audio/en_000002.wav",
            ),
            audio = mapOf(
                "audio/en_000001.mp3" to mp3,
                "audio/en_000002.wav" to wav,
            ),
        )
    }

    private fun assertIndexedFilesDecode(language: String) = runBlocking {
        val pack = database.pronunciationPackDao().findStandardPack(
            language,
            if (language == "ja") "lyricautopsy.ja.everyday" else "lyricautopsy.en.everyday",
        )
        assertNotNull(pack)
        val recordings = database.pronunciationPackDao().recordingsForPack(pack!!.packUuid)
        assertTrue(recordings.isNotEmpty())
        recordings.forEach { recording ->
            val path = recording.relativePath
            assertNotNull(path)
            val file = File(rootDir, path!!)
            assertTrue("missing indexed file $path", file.isFile)
            assertTrue(file.canRead())
            assertEquals(recording.byteSize, file.length())
            assertEquals(recording.contentSha256, PronunciationPackFixtures.sha256(file))
            val result = probe.probe(file)
            assertTrue("indexed file $path did not decode: $result", result is PronunciationAudioProbeResult.Playable)
            assertEquals(recording.durationMs, (result as PronunciationAudioProbeResult.Playable).durationMs)
        }
    }

    private fun assertStagingEmpty() {
        val staging = File(rootDir, "staging")
        assertTrue(
            "staging must be empty, found ${staging.listFiles()?.map { it.name }}",
            staging.listFiles().orEmpty().isEmpty(),
        )
    }

    @Test
    fun installsJapaneseAndEnglishPacksOfflineAndKeepsLearningDataUntouched() = runBlocking {
        seedLearningAndDictionaryData()
        val learningBefore = learningCounts()

        val jaZip = japaneseZip()
        val jaPreview = preview(repository.inspect(jaZip, "ja-pack.zip", 0L))
        assertEquals("ja", jaPreview.manifest!!.language)
        assertEquals("日语日常发音包", jaPreview.manifest!!.name)
        assertEquals("1.0.0", jaPreview.manifest!!.version)
        assertEquals("新安装", jaPreview.statusLabel)
        assertEquals(3, jaPreview.validCount)
        assertEquals(0, jaPreview.rejectedCount)
        assertFalse(jaPreview.requiresAcknowledgement)
        assertFalse(jaPreview.spaceBlocked)
        assertTrue(jaPreview.installedBytes > 0L)
        assertEquals(jaPreview.installedBytes, jaPreview.peakBytes)
        assertEquals(3, jaPreview.plannedRecordings.map { it.recordingUuid }.distinct().size)
        assertStagingEmpty()

        val jaSummary = applied(repository.install(jaPreview, acknowledged = false))
        assertFalse(jaSummary.noChange)
        assertEquals("ja", jaSummary.language)
        assertEquals(3, jaSummary.recordingCount)
        assertEquals(jaPreview.installedBytes, jaSummary.installedBytes)

        val jaPack = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.everyday")
        assertNotNull(jaPack)
        assertEquals(jaPreview.generation, jaPack!!.generation)
        assertTrue(jaPack.enabled)
        assertEquals(0, jaPack.priority)
        val jaRecordings = database.pronunciationPackDao().recordingsForPack(jaPack.packUuid)
        assertEquals(listOf("ja-1", "ja-2", "ja-3"), jaRecordings.map { it.sourceId })
        assertEquals(
            listOf(
                VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "残る"),
                VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "残る"),
                VocabularyHeadwordNormalizer.normalize(SupportedLanguage.JAPANESE, "明日"),
            ),
            jaRecordings.map { it.normalizedForm },
        )
        assertEquals(listOf("のこる", "のこる", "あした"), jaRecordings.map { it.readingKey })
        assertEquals(listOf("女声", "男声", "女声"), jaRecordings.map { it.label })
        assertEquals(listOf(0, 1, 2), jaRecordings.map { it.sourceOrder })
        assertTrue(jaRecordings.all { it.durationMs > 0L })
        assertTrue(jaRecordings.all { it.byteSize > 0L })
        assertTrue(jaRecordings.all { it.relativePath!!.startsWith("packs/ja/${jaPack.generation}/") })
        assertIndexedFilesDecode("ja")
        assertStagingEmpty()

        val jaCounts = database.pronunciationResourceDao().observeInstalledCounts("ja").first()
        assertEquals(1, jaCounts.dictionaryEntries)
        assertEquals(1, jaCounts.pronunciationPacks)
        assertEquals(3, jaCounts.pronunciationRecordings)
        val jaInstalledPacks = database.pronunciationResourceDao().observeInstalledPacks("ja").first()
        assertEquals(1, jaInstalledPacks.size)
        assertEquals("日语日常发音包", jaInstalledPacks.single().displayName)
        assertEquals(3, jaInstalledPacks.single().recordingCount)
        assertEquals(jaPreview.installedBytes, jaInstalledPacks.single().totalBytes)

        // Delete the source ZIP and restart with a fresh database handle.
        assertTrue(jaZip.delete())
        reopenDatabase()
        assertIndexedFilesDecode("ja")
        assertNotNull(database.pronunciationPackDao().findStandardPack("ja", "lyricautopsy.ja.everyday"))

        val enZip = englishZip()
        val enPreview = preview(repository.inspect(enZip, "en-pack.zip", 0L))
        assertEquals("en", enPreview.manifest!!.language)
        assertEquals(2, enPreview.validCount)
        assertEquals(0, enPreview.rejectedCount)
        val enSummary = applied(repository.install(enPreview, acknowledged = false))
        assertEquals(2, enSummary.recordingCount)
        val enPack = database.pronunciationPackDao()
            .findStandardPack("en", "lyricautopsy.en.everyday")
        assertNotNull(enPack)
        assertEquals(0, enPack!!.priority)
        assertEquals(
            listOf("record", VocabularyHeadwordNormalizer.normalize(SupportedLanguage.ENGLISH, "beautiful")),
            database.pronunciationPackDao().recordingsForPack(enPack.packUuid).map { it.normalizedForm },
        )
        assertTrue(enZip.delete())
        reopenDatabase()
        assertIndexedFilesDecode("ja")
        assertIndexedFilesDecode("en")
        val enCounts = database.pronunciationResourceDao().observeInstalledCounts("en").first()
        assertEquals(0, enCounts.dictionaryEntries)
        assertEquals(1, enCounts.pronunciationPacks)
        assertEquals(2, enCounts.pronunciationRecordings)
        assertEquals(1, database.pronunciationResourceDao().observeInstalledCounts("ja").first().pronunciationPacks)
        assertEquals(3, database.pronunciationResourceDao().observeInstalledCounts("ja").first().pronunciationRecordings)

        // Installing a pack never enrolls, assigns, links or changes the dictionary.
        assertEquals(learningBefore, learningCounts())
        assertEquals(1, count("vocabulary_entries"))
        assertEquals(1, count("lexemes"))
        assertEquals(0, count("occurrences"))
        assertEquals(0, count("pronunciation_targets"))
        assertEquals(0, count("pronunciation_links"))
        assertEquals(0, count("pending_pronunciations"))
    }

    @Test
    fun identicalReimportAddsNoDuplicatesOrFiles() = runBlocking {
        val zip = japaneseZip("ja-first.zip")
        val firstPreview = preview(repository.inspect(zip, "ja-first.zip", 0L))
        applied(repository.install(firstPreview, acknowledged = false))
        val packBefore = packRows()
        val recordingsBefore = recordingRows()
        val filesBefore = PronunciationPackFixtures.directoryHashes(rootDir)
        val countsBefore = database.pronunciationResourceDao().observeInstalledCounts("ja").first()

        val identicalZip = japaneseZip("ja-second.zip")
        val secondPreview = preview(repository.inspect(identicalZip, "ja-second.zip", 0L))
        assertTrue(secondPreview.isIdentical)
        assertFalse(secondPreview.needsNewGeneration)
        assertEquals("内容一致，无需更改", secondPreview.statusLabel)
        assertEquals(firstPreview.generation, secondPreview.generation)
        assertEquals(0, secondPreview.removals)
        assertEquals(3, secondPreview.retained)
        assertEquals(0, secondPreview.additions)

        val secondSummary = applied(repository.install(secondPreview, acknowledged = false))
        assertTrue(secondSummary.noChange)
        assertEquals(firstPreview.proposedPackUuid, secondSummary.packUuid)
        assertEquals(packBefore, packRows())
        assertEquals(recordingsBefore, recordingRows())
        assertEquals(filesBefore, PronunciationPackFixtures.directoryHashes(rootDir))
        assertEquals(countsBefore, database.pronunciationResourceDao().observeInstalledCounts("ja").first())
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(3, count("pronunciation_recordings"))
        assertStagingEmpty()
        assertIndexedFilesDecode("ja")
    }

    @Test
    fun updatedPackPreservesCompatibleUuidsAndReleasesOldGeneration() = runBlocking {
        val firstZip = japaneseZip("ja-v1.zip")
        val firstPreview = preview(repository.inspect(firstZip, "ja-v1.zip", 0L))
        applied(repository.install(firstPreview, acknowledged = false))
        val oldGeneration = firstPreview.generation!!
        val oldPack = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        val oldBySource = database.pronunciationPackDao()
            .recordingsForPack(oldPack.packUuid)
            .associateBy { it.sourceId!! }
        val oldGenerationDir = File(rootDir, "packs/ja/$oldGeneration")
        assertTrue(oldGenerationDir.isDirectory)

        val newMp3 = PronunciationPackFixtures.mp3Bytes()
        val newWav = PronunciationPackFixtures.wavBytes(durationMs = 400, frequency = 660.0)
        val updatedZip = PronunciationPackFixtures.zip(
            file = File(sourceDir, "ja-v1.1.zip"),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.everyday",
                version = "1.1.0",
                name = "日语日常发音包",
                language = "ja",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "ja-1,残る,のこる,男声,audio/renamed_000001.mp3",
                "ja-2,残る,のこる,男声,audio/ja_000002.wav",
                "ja-4,生,なま,女声,audio/ja_000004.mp3",
            ),
            audio = mapOf(
                "audio/renamed_000001.mp3" to newMp3,
                "audio/ja_000002.wav" to newWav,
                "audio/ja_000004.mp3" to newMp3,
            ),
        )
        val updatePreview = preview(repository.inspect(updatedZip, "ja-v1.1.zip", 0L))
        assertEquals("更新已有发音包", updatePreview.statusLabel)
        assertTrue(updatePreview.needsNewGeneration)
        assertFalse(updatePreview.isIdentical)
        assertNotEquals(oldGeneration, updatePreview.generation)
        assertEquals(1, updatePreview.additions)
        assertEquals(2, updatePreview.retained)
        assertEquals(1, updatePreview.removals)
        assertEquals(listOf("ja-3"), updatePreview.existingRecordings
            .filter { it.recordingUuid in updatePreview.removedRecordingUuids }
            .map { it.sourceId })

        val summary = applied(
            repository.install(updatePreview, acknowledged = false, replaceConfirmed = true),
        )
        assertFalse(summary.noChange)
        assertEquals(oldPack.packUuid, summary.packUuid)
        assertEquals(1, summary.removedRecordings)
        val newPack = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        assertEquals("1.1.0", newPack.version)
        assertEquals(updatePreview.generation, newPack.generation)
        assertEquals(oldPack.packUuid, newPack.packUuid)
        val newBySource = database.pronunciationPackDao()
            .recordingsForPack(newPack.packUuid)
            .associateBy { it.sourceId!! }
        assertEquals(setOf("ja-1", "ja-2", "ja-4"), newBySource.keys)
        assertEquals(oldBySource.getValue("ja-1").recordingUuid, newBySource.getValue("ja-1").recordingUuid)
        assertEquals("男声", newBySource.getValue("ja-1").label)
        assertEquals(oldBySource.getValue("ja-2").recordingUuid, newBySource.getValue("ja-2").recordingUuid)
        assertNotEquals(oldBySource.getValue("ja-2").contentSha256, newBySource.getValue("ja-2").contentSha256)
        assertNotEquals(oldBySource.getValue("ja-3").recordingUuid, newBySource.getValue("ja-4").recordingUuid)
        assertFalse(oldGenerationDir.exists())
        val activeGenerationDir = File(rootDir, "packs/ja/${newPack.generation}")
        assertEquals(3, activeGenerationDir.listFiles()?.count { it.isFile })
        assertEquals(3, count("pronunciation_recordings"))
        assertStagingEmpty()
        assertIndexedFilesDecode("ja")
    }

    @Test
    fun rejectedInputsLeaveInstalledLibraryAndFilesIntact() = runBlocking {
        val baselineZip = japaneseZip("ja-baseline.zip")
        val baselinePreview = preview(repository.inspect(baselineZip, "ja-baseline.zip", 0L))
        applied(repository.install(baselinePreview, acknowledged = false))
        var packSnapshot = packRows()
        var recordingSnapshot = recordingRows()
        var fileSnapshot = PronunciationPackFixtures.directoryHashes(rootDir)
        var countsSnapshot = database.pronunciationResourceDao().observeInstalledCounts("ja").first()

        suspend fun assertUnchanged() {
            assertEquals(packSnapshot, packRows())
            assertEquals(recordingSnapshot, recordingRows())
            assertEquals(fileSnapshot, PronunciationPackFixtures.directoryHashes(rootDir))
            assertEquals(countsSnapshot, database.pronunciationResourceDao().observeInstalledCounts("ja").first())
            assertStagingEmpty()
        }

        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes()
        val validManifest = PronunciationPackFixtures.manifestJson(
            packageId = "lyricautopsy.ja.rejected",
            name = "坏包",
            language = "ja",
        )
        val validTable = PronunciationPackFixtures.tableCsv("r-1,残る,のこる,女声,audio/a.mp3")
        val validAudio = mapOf("audio/a.mp3" to wav)

        fun zip(
            name: String,
            manifest: String = validManifest,
            table: String = validTable,
            audio: Map<String, ByteArray> = validAudio,
            extra: Map<String, ByteArray> = emptyMap(),
        ): File = PronunciationPackFixtures.zip(
            File(sourceDir, name),
            manifest,
            table,
            audio,
            extra,
        )

        val cases = listOf(
            "unsupported-version.zip" to zip(
                "unsupported-version.zip",
                manifest = PronunciationPackFixtures.manifestJson(
                    packageId = "lyricautopsy.ja.rejected",
                    name = "坏包",
                    language = "ja",
                    formatVersion = 2,
                ),
            ),
            "malformed-json.zip" to zip("malformed-json.zip", manifest = "{not-json"),
            "malformed-csv.zip" to zip(
                "malformed-csv.zip",
                table = "recording_id,headword\nr-1,残る\n",
            ),
            "empty-table.zip" to zip(
                "empty-table.zip",
                table = "recording_id,headword,reading,label,audio\n",
            ),
            "duplicate-ids.zip" to zip(
                "duplicate-ids.zip",
                table = PronunciationPackFixtures.tableCsv(
                    "r-1,残る,のこる,女声,audio/a.mp3",
                    "r-1,明日,あした,女声,audio/a.mp3",
                ),
            ),
            "conflicting-paths.zip" to zip(
                "conflicting-paths.zip",
                extra = mapOf("audio//a.mp3" to wav),
            ),
            "traversal-entry.zip" to zip(
                "traversal-entry.zip",
                extra = mapOf("../evil.mp3" to wav),
            ),
            "wholly-unplayable.zip" to zip(
                "wholly-unplayable.zip",
                audio = mapOf("audio/a.mp3" to "this is not audio".toByteArray()),
            ),
        )
        cases.forEach { (name, file) ->
            val outcome = repository.inspect(file, name, 0L)
            assertTrue("$name must be rejected, got $outcome", outcome is PronunciationPackInspectionOutcome.Rejected)
            assertUnchanged()
        }

        val invalidUtf8 = PronunciationPackFixtures.rawZip(
            File(sourceDir, "invalid-utf8.zip"),
            listOf(
                "manifest.json" to validManifest.toByteArray(),
                "pronunciation.csv" to byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00),
                "audio/a.mp3" to wav,
            ),
        )
        assertTrue(
            rejected(repository.inspect(invalidUtf8, "invalid-utf8.zip", 0L))
                .reason.contains("UTF-8"),
        )
        assertUnchanged()

        val manyEntries = zip(
            "many-entries.zip",
            extra = mapOf(
                "audio/b.mp3" to mp3,
                "audio/c.mp3" to mp3,
                "audio/d.mp3" to mp3,
            ),
        )
        val strictEntryRepo = PronunciationPackRepository(
            database,
            environment,
            PronunciationPackZipLimitsSmall.entries,
        )
        assertTrue(
            rejected(strictEntryRepo.inspect(manyEntries, "many-entries.zip", 0L))
                .reason.contains("条目过多"),
        )
        assertUnchanged()

        val strictExpandedRepo = PronunciationPackRepository(
            database,
            environment,
            StandardPronunciationZipLimits.DEFAULT.copy(maxExpandedBytes = 128L),
        )
        assertTrue(
            rejected(strictExpandedRepo.inspect(zip("expanded.zip"), "expanded.zip", 0L))
                .reason.contains("展开后超过"),
        )
        assertUnchanged()

        // Partial failures require acknowledgement and install only the valid row.
        val partialZip = zip(
            "partial.zip",
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.partial",
                name = "部分可用",
                language = "ja",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "p-1,残る,のこる,女声,audio/good.wav",
                "p-2,明日,あした,女声,audio/missing.wav",
                "p-3,生,なま,女声,audio/bad.mp3",
            ),
            audio = mapOf(
                "audio/good.wav" to wav,
                "audio/bad.mp3" to "not audio".toByteArray(),
            ),
        )
        val partialPreview = preview(repository.inspect(partialZip, "partial.zip", 0L))
        assertEquals(1, partialPreview.validCount)
        assertEquals(2, partialPreview.rejectedCount)
        assertTrue(partialPreview.requiresAcknowledgement)
        assertFalse(partialPreview.canConfirm(acknowledged = false))
        val unacknowledged = repository.install(partialPreview, acknowledged = false)
        assertTrue(unacknowledged is PronunciationPackInstallOutcome.Failed)
        assertUnchanged()
        val partialSummary = applied(repository.install(partialPreview, acknowledged = true))
        assertEquals(1, partialSummary.recordingCount)
        assertEquals(2, partialSummary.rejectedCount)
        val partialPack = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.partial")!!
        assertEquals(listOf("p-1"), database.pronunciationPackDao()
            .recordingsForPack(partialPack.packUuid).map { it.sourceId })
        assertIndexedFilesDecode("ja")
        assertStagingEmpty()
        packSnapshot = packRows()
        recordingSnapshot = recordingRows()
        fileSnapshot = PronunciationPackFixtures.directoryHashes(rootDir)
        countsSnapshot = database.pronunciationResourceDao().observeInstalledCounts("ja").first()

        // Cancelling after preview writes nothing.
        val beforeCancel = packRows()
        val beforeCancelFiles = PronunciationPackFixtures.directoryHashes(rootDir)
        val cancelZip = zip(
            "cancel.zip",
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.cancel",
                name = "取消包",
                language = "ja",
            ),
        )
        preview(repository.inspect(cancelZip, "cancel.zip", 0L))
        assertTrue(cancelZip.delete())
        assertEquals(beforeCancel, packRows())
        assertEquals(beforeCancelFiles, PronunciationPackFixtures.directoryHashes(rootDir))
        assertStagingEmpty()

        // Insufficient space blocks preview and install.
        val lowSpaceRepo = PronunciationPackRepository(
            database,
            LowSpaceEnvironment(environment, availableBytes = 1L),
        )
        val lowSpaceZip = zip(
            "low-space.zip",
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.low",
                name = "空间不足",
                language = "ja",
            ),
        )
        val lowPreview = preview(lowSpaceRepo.inspect(lowSpaceZip, "low-space.zip", 0L))
        assertTrue(lowPreview.spaceBlocked)
        assertFalse(lowPreview.canInstall)
        assertTrue(lowSpaceRepo.install(lowPreview, acknowledged = true) is PronunciationPackInstallOutcome.Failed)
        assertUnchanged()

        // A write failure rolls back the index and removes the promoted files.
        val failingRepo = PronunciationPackRepository(
            database = database,
            environment = environment,
            failureHook = { throw IllegalStateException("simulated write failure") },
        )
        val failingZip = zip(
            "failing.zip",
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.fail",
                name = "写入失败",
                language = "ja",
            ),
        )
        val failingPreview = preview(failingRepo.inspect(failingZip, "failing.zip", 0L))
        val failureOutcome = failingRepo.install(failingPreview, acknowledged = false)
        assertTrue(failureOutcome is PronunciationPackInstallOutcome.Failed)
        assertTrue((failureOutcome as PronunciationPackInstallOutcome.Failed).reason.contains("未写入任何更改"))
        assertUnchanged()

        // A stale preview aborts and releases its staged generation.
        val staleZip = zip(
            "stale.zip",
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.stale",
                name = "过期预览",
                language = "ja",
            ),
        )
        val stalePreview = preview(repository.inspect(staleZip, "stale.zip", 0L))
        val freshPreview = preview(repository.inspect(staleZip, "stale.zip", 0L))
        assertNotEquals(stalePreview.generation, freshPreview.generation)
        applied(repository.install(freshPreview, acknowledged = false))
        val staleOutcome = repository.install(stalePreview, acknowledged = false)
        assertTrue("expected stale, got $staleOutcome", staleOutcome is PronunciationPackInstallOutcome.Stale)
        val stalePack = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.stale")!!
        assertEquals(freshPreview.generation, stalePack.generation)
        assertEquals(1, database.pronunciationPackDao().recordingsForPack(stalePack.packUuid).size)
        assertFalse(File(rootDir, "packs/ja/${stalePreview.generation}").exists())
        assertTrue(File(rootDir, "packs/ja/${freshPreview.generation}").isDirectory)
        assertStagingEmpty()
        assertIndexedFilesDecode("ja")
    }

    @Test
    fun cleanupRemovesUnreferencedStagingAndRetiredGenerations() = runBlocking {
        val zip = japaneseZip()
        val preview = preview(repository.inspect(zip, "ja-pack.zip", 0L))
        applied(repository.install(preview, acknowledged = false))
        val activeGeneration = preview.generation!!
        val orphanStaging = File(rootDir, "staging/orphan-staging").apply { mkdirs() }
        File(orphanStaging, "partial.bin").writeBytes(byteArrayOf(1, 2, 3))
        val orphanGeneration = File(rootDir, "packs/ja/orphan-generation").apply { mkdirs() }
        File(orphanGeneration, "stale.mp3").writeBytes(byteArrayOf(4, 5, 6))
        val orphanOtherLanguage = File(rootDir, "packs/en/orphan-en").apply { mkdirs() }
        File(orphanOtherLanguage, "stale.mp3").writeBytes(byteArrayOf(7))
        val orphanArchive = File(workRoot, "archives/leftover.zip").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(8, 9))
        }
        val orphanInspect = File(workRoot, "inspect-leftover").apply { mkdirs() }

        repository.cleanupUnreferencedFiles()

        assertFalse(orphanStaging.exists())
        assertFalse(orphanGeneration.exists())
        assertFalse(orphanOtherLanguage.exists())
        assertFalse(orphanArchive.exists())
        assertFalse(orphanInspect.exists())
        val activeDir = File(rootDir, "packs/ja/$activeGeneration")
        assertTrue(activeDir.isDirectory)
        assertEquals(3, activeDir.listFiles()?.count { it.isFile })
        assertIndexedFilesDecode("ja")
    }

    private class LowSpaceEnvironment(
        private val delegate: PronunciationPackEnvironment,
        private val availableBytes: Long,
    ) : PronunciationPackEnvironment by delegate {
        override fun usableBytes(root: File): Long = availableBytes
    }

    private object PronunciationPackZipLimitsSmall {
        val entries = StandardPronunciationZipLimits.DEFAULT.copy(maxEntries = 3)
    }
}
