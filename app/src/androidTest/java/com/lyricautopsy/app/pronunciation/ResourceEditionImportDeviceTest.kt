package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryApplyOutcome
import com.lyricautopsy.app.vocabulary.VocabularyHeadwordNormalizer
import com.lyricautopsy.app.vocabulary.VocabularyValidRow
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
 * Ticket 13: dictionary-only and combined editions through the real repository
 * boundary — Room plus app-managed files, no private method access.
 */
@RunWith(AndroidJUnit4::class)
class ResourceEditionImportDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private val databaseName = "ticket13-edition-$token.db"
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var sourceDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var repository: PronunciationPackRepository

    private val packageId = "lyricautopsy.ja.everyday"
    private val version = "1.0.0"

    @Before
    fun setUp() {
        context.deleteDatabase(databaseName)
        rootDir = File(context.filesDir, "pronunciation-t13-$token")
        workRoot = File(context.cacheDir, "pronunciation-t13-work-$token")
        sourceDir = File(context.cacheDir, "pronunciation-t13-src-$token")
        rootDir.mkdirs()
        workRoot.mkdirs()
        sourceDir.mkdirs()
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()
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

    private fun count(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table")
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private suspend fun revision(): Long =
        database.vocabularyDictionaryDao().dictionaryRevision("ja") ?: 0L

    private fun preview(outcome: PronunciationPackInspectionOutcome): PronunciationPackPreview {
        assertTrue("expected preview, got $outcome", outcome is PronunciationPackInspectionOutcome.Preview)
        return (outcome as PronunciationPackInspectionOutcome.Preview).preview
    }

    private fun applied(outcome: PronunciationPackInstallOutcome): PronunciationPackAppliedSummary {
        assertTrue("expected applied, got $outcome", outcome is PronunciationPackInstallOutcome.Applied)
        return (outcome as PronunciationPackInstallOutcome.Applied).summary
    }

    private fun dictionaryCsv(
        rows: List<Triple<String, String, String>> = listOf(
            Triple("残る", "のこる", "留下；剩下"),
            Triple("明日", "あした", "明天"),
        ),
    ): String = buildString {
        appendLine("headword,kana,meaning,pos")
        rows.forEach { (headword, kana, meaning) ->
            appendLine("$headword,$kana,$meaning,动词")
        }
    }

    private fun manifest(type: String): String = PronunciationPackFixtures.manifestJson(
        packageId = packageId,
        version = version,
        name = "日语日常资源",
        language = "ja",
        type = type,
    )

    private fun dictionaryEdition(csv: String = dictionaryCsv()): File =
        PronunciationPackFixtures.rawZip(
            File(sourceDir, "ja-dictionary-${System.nanoTime()}.zip"),
            listOf(
                "manifest.json" to manifest("dictionary").toByteArray(),
                "dictionary.csv" to csv.toByteArray(),
            ),
        )

    private fun audioTable(vararg rows: String): String = PronunciationPackFixtures.tableCsv(*rows)

    private fun combinedEdition(
        csv: String = dictionaryCsv(),
        vararg rows: String,
    ): File = PronunciationPackFixtures.zip(
        file = File(sourceDir, "ja-combined-${System.nanoTime()}.zip"),
        manifest = PronunciationPackFixtures.manifestJson(
            packageId = packageId,
            version = version,
            name = "日语日常资源",
            language = "ja",
            type = "combined",
        ),
        table = audioTable(*rows),
        audio = mapOf(
            "audio/ja_000001.mp3" to PronunciationPackFixtures.mp3Bytes(),
            "audio/ja_000002.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240),
        ),
        extraEntries = mapOf("dictionary.csv" to csv.toByteArray()),
    )

    private fun swapComposedEdition(): File = PronunciationPackFixtures.zip(
        file = File(sourceDir, "ja-pronunciation-${System.nanoTime()}.zip"),
        manifest = PronunciationPackFixtures.manifestJson(
            packageId = packageId,
            version = version,
            name = "日语日常资源",
            language = "ja",
        ),
        table = audioTable("ja-1,残る,のこる,女声,audio/ja_000001.mp3"),
        audio = mapOf("audio/ja_000001.mp3" to PronunciationPackFixtures.mp3Bytes()),
    )

    private fun dictionaryRows(
        meaning: String = "本地补充释义",
        headword: String = "残る",
        kana: String = "のこる",
    ): List<VocabularyValidRow> = listOf(
        VocabularyValidRow(
            sourceRowNumber = 2,
            language = SupportedLanguage.JAPANESE,
            displayForm = headword,
            normalizedForm = VocabularyHeadwordNormalizer.normalize(
                SupportedLanguage.JAPANESE,
                headword,
            ),
            meaning = meaning,
            partOfSpeech = "动词",
            reading = kana,
        ),
    )

    /** Applies one V1.3 CSV-style correction so the local text is enriched. */
    private suspend fun enrichDictionary(meaning: String = "本地补充释义"): Long {
        val dictionary = RoomVocabularyDictionaryImportRepository(database)
        val plan = dictionary.plan(dictionaryRows(meaning = meaning))
        val outcome = dictionary.apply(plan)
        assertTrue(
            "correction must apply, got $outcome",
            outcome is VocabularyDictionaryApplyOutcome.Applied,
        )
        return revision()
    }

    private fun senses(): List<Triple<String, String, String>> =
        database.openHelper.readableDatabase
            .query(
                "SELECT normalizedForm, partOfSpeech, meaning FROM vocabulary_senses " +
                    "ORDER BY normalizedForm, senseOrder",
            )
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            Triple(
                                cursor.getString(0),
                                cursor.getString(1) ?: "",
                                cursor.getString(2) ?: "",
                            ),
                        )
                    }
                }
            }

    private fun packRows(): List<String> =
        database.openHelper.readableDatabase
            .query(
                "SELECT packUuid, language, packageId, version, displayName, generation " +
                    "FROM pronunciation_packs ORDER BY packUuid",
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
                            ).joinToString("|"),
                        )
                    }
                }
            }

    private fun recordingRows(): List<String> =
        database.openHelper.readableDatabase
            .query(
                "SELECT recordingUuid, packUuid, sourceId, normalizedForm, readingKey, label, " +
                    "contentSha256, relativePath FROM pronunciation_recordings " +
                    "ORDER BY sourceOrder, recordingUuid",
            )
            .use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(
                            (0..7).joinToString("|") { index ->
                                cursor.getString(index) ?: "null"
                            },
                        )
                    }
                }
            }

    private suspend fun receipt() =
        database.pronunciationPackDao().findDictionaryReceipt("ja", packageId)

    @Test
    fun dictionaryEditionInstallsTextAndRecordsTheAppliedRevision() = runBlocking {
        val zip = dictionaryEdition()
        val preview = preview(repository.inspect(zip, zip.name, 0L))
        assertEquals("dictionary", preview.manifest!!.type)
        assertEquals("词典", preview.manifest.typeLabel)
        assertEquals(2, preview.dictionaryValidCount)
        assertEquals(0, preview.validCount)
        assertEquals(2, preview.dictionaryAdditions)
        assertEquals(0, preview.dictionaryUpdated)
        assertEquals(ResourceComponentSelection.DICTIONARY_ONLY, preview.defaultSelection)
        assertTrue(preview.canInstall(ResourceComponentSelection.DICTIONARY_ONLY))
        assertFalse(preview.canInstall(ResourceComponentSelection.NONE))
        assertNull(receipt())
        assertEquals(0, count("pronunciation_packs"))

        val summary = applied(
            repository.install(preview, ResourceComponentSelection.DICTIONARY_ONLY, acknowledged = false),
        )
        assertTrue(summary.dictionaryApplied)
        assertFalse(summary.audioApplied)
        assertEquals(2, summary.dictionaryAdditions)
        assertEquals(1L, summary.appliedDictionaryRevision)
        assertEquals(2, count("vocabulary_entries"))
        assertEquals(0, count("pronunciation_packs"))
        assertEquals(0, count("pronunciation_recordings"))
        assertEquals(
            listOf(
                Triple("明日", "动词", "明天"),
                Triple("残る", "动词", "留下；剩下"),
            ),
            senses(),
        )
        assertEquals(1L, revision())
        val stored = receipt()
        assertNotNull(stored)
        assertEquals(version, stored!!.version)
        assertEquals(1L, stored.appliedRevision)
        listOf(
            "lexemes",
            "occurrences",
            "pronunciation_targets",
            "pronunciation_links",
            "pending_pronunciations",
        ).forEach { table -> assertEquals("$table must stay empty", 0, count(table)) }
        assertTrue(zip.delete())

        // Reopening the same edition is a no-op that keeps the receipt.
        val again = preview(repository.inspect(dictionaryEdition(), "again.zip", 0L))
        assertTrue(again.dictionaryAppliedFromThisEdition)
        assertFalse(again.dictionaryDefaultSelected)
        assertEquals(ResourceComponentSelection.NONE, again.defaultSelection)
        assertTrue(again.isIdentical)
        assertEquals("内容一致，无需更改", again.statusLabel)
        val againSummary = applied(
            repository.install(again, ResourceComponentSelection.DICTIONARY_ONLY, acknowledged = false),
        )
        assertEquals(1L, againSummary.appliedDictionaryRevision)
        assertEquals(2, count("vocabulary_entries"))
        assertEquals(1L, revision())
        assertEquals(1L, receipt()!!.appliedRevision)
    }

    @Test
    fun textEnrichedBeforeAudioOnlyImportKeepsLocalDictionaryIntact() = runBlocking {
        val dictionaryZip = dictionaryEdition()
        applied(
            repository.install(
                preview(repository.inspect(dictionaryZip, dictionaryZip.name, 0L)),
                ResourceComponentSelection.DICTIONARY_ONLY,
                acknowledged = false,
            ),
        )
        assertEquals(1L, revision())
        assertEquals(1L, receipt()!!.appliedRevision)
        val enrichedRevision = enrichDictionary()
        assertEquals(2L, enrichedRevision)
        val localSenses = senses()

        // Open the same release's combined edition: only missing audio is preselected.
        val combined = combinedEdition(
            rows = arrayOf(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,明日,あした,女声,audio/ja_000002.wav",
            ),
        )
        val combinedPreview = preview(repository.inspect(combined, "combined.zip", 0L))
        assertTrue(combinedPreview.dictionaryLocalChanges)
        assertFalse(combinedPreview.dictionaryDefaultSelected)
        assertEquals(true, combinedPreview.audioDefaultSelected)
        assertEquals(ResourceComponentSelection.AUDIO_ONLY, combinedPreview.defaultSelection)
        assertEquals(2, combinedPreview.validCount)
        val diff = resourceDictionaryDiff(combinedPreview.dictionaryPlan)
        assertTrue(diff.totalChanged >= 1)
        assertTrue(diff.entries.any { entry -> entry.localValues.any { it.contains("本地补充释义") } })

        // Audio-only import must leave the local text and its revision untouched.
        val audioSummary = applied(
            repository.install(combinedPreview, ResourceComponentSelection.AUDIO_ONLY, acknowledged = false),
        )
        assertTrue(audioSummary.audioApplied)
        assertFalse(audioSummary.dictionaryApplied)
        assertEquals(2, audioSummary.recordingCount)
        assertEquals(enrichedRevision, revision())
        assertEquals(localSenses, senses())
        assertEquals(1L, receipt()!!.appliedRevision)
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(2, count("pronunciation_recordings"))

        // Explicitly reapplying the text merges under V1.3 rules and updates the receipt.
        val afterAudio = preview(repository.inspect(combined, "combined.zip", 0L))
        assertTrue(afterAudio.dictionaryLocalChanges)
        assertFalse(afterAudio.audioDefaultSelected)
        assertEquals(ResourceComponentSelection.NONE, afterAudio.defaultSelection)
        val textSummary = applied(
            repository.install(
                afterAudio,
                ResourceComponentSelection.BOTH,
                acknowledged = false,
            ),
        )
        assertTrue(textSummary.dictionaryApplied)
        assertTrue(textSummary.audioApplied)
        assertEquals(3L, revision())
        assertEquals(3L, receipt()!!.appliedRevision)
        assertEquals(
            listOf(
                Triple("明日", "动词", "明天"),
                Triple("残る", "动词", "留下；剩下"),
            ),
            senses(),
        )
        assertEquals(2, count("pronunciation_recordings"))
    }

    @Test
    fun audioInstalledFirstThenTextEnrichedKeepsAudioIdentity() = runBlocking {
        val audioZip = swapComposedEdition()
        val audioPreview = preview(repository.inspect(audioZip, "audio.zip", 0L))
        assertEquals(ResourceComponentSelection.AUDIO_ONLY, audioPreview.defaultSelection)
        applied(repository.install(audioPreview, acknowledged = false))
        val packBefore = packRows()
        val recordingsBefore = recordingRows()
        assertNull(receipt())

        val enrichedRevision = enrichDictionary()
        assertEquals(1L, enrichedRevision)
        val localSenses = senses()

        val combined = combinedEdition(rows = arrayOf("ja-1,残る,のこる,女声,audio/ja_000001.mp3"))
        val combinedPreview = preview(repository.inspect(combined, "combined.zip", 0L))
        assertTrue(combinedPreview.dictionaryLocalChanges)
        // Locally enriched text stays unchecked and the audio is already identical.
        assertEquals(ResourceComponentSelection.NONE, combinedPreview.defaultSelection)
        assertFalse(combinedPreview.dictionaryDefaultSelected)
        assertFalse(combinedPreview.audioDefaultSelected)
        val diff = resourceDictionaryDiff(combinedPreview.dictionaryPlan)
        val localEntry = diff.entries.single { it.headword == "残る" }
        assertTrue(localEntry.localValues.any { it.contains("本地补充释义") })
        assertTrue(localEntry.packageValues.any { it.contains("留下") })
        assertTrue(diff.entries.any { it.headword == "明日" })

        // Audio-only again leaves the text alone; text-only leaves audio identity.
        applied(
            repository.install(combinedPreview, ResourceComponentSelection.AUDIO_ONLY, acknowledged = false),
        )
        assertEquals(packBefore, packRows())
        assertEquals(recordingsBefore, recordingRows())
        assertEquals(enrichedRevision, revision())
        assertEquals(localSenses, senses())

        val textSummary = applied(
            repository.install(
                combinedPreview,
                ResourceComponentSelection.DICTIONARY_ONLY,
                acknowledged = false,
            ),
        )
        assertTrue(textSummary.dictionaryApplied)
        assertFalse(textSummary.audioApplied)
        assertEquals(packBefore, packRows())
        assertEquals(recordingsBefore, recordingRows())
        assertEquals(2L, revision())
        assertEquals(2L, receipt()!!.appliedRevision)
        assertEquals(version, receipt()!!.version)
        assertEquals(
            listOf(
                Triple("明日", "动词", "明天"),
                Triple("残る", "动词", "留下；剩下"),
            ),
            senses(),
        )
    }

    @Test
    fun combinedEditionReportsEachAudioErrorAndKeepsValidDefinitions() = runBlocking {
        val combined = PronunciationPackFixtures.zip(
            file = File(sourceDir, "broken-combined.zip"),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = packageId,
                version = version,
                name = "日语日常资源",
                language = "ja",
                type = "combined",
            ),
            table = audioTable(
                "ja-1,残る,のこる,女声,audio/good.mp3",
                "ja-2,明日,あした,女声,audio/missing.mp3",
                "ja-3,生,なま,女声,audio/bad.mp3",
                "ja-4,声,こえ,女声,audio/good.mp3",
                "ja-5,,こえ,女声,audio/good.mp3",
            ),
            audio = mapOf(
                "audio/good.mp3" to PronunciationPackFixtures.wavBytes(),
                "audio/bad.mp3" to "not audio".toByteArray(),
            ),
            extraEntries = mapOf(
                "dictionary.csv" to dictionaryCsv(
                    rows = listOf(
                        Triple("残る", "のこる", "留下；剩下"),
                        Triple("明日", "あした", "明天"),
                    ),
                ).toByteArray(),
            ),
        )
        val preview = preview(repository.inspect(combined, "broken-combined.zip", 0L))
        assertEquals(2, preview.validCount)
        assertEquals(3, preview.rejectedCount)
        assertEquals(
            listOf(
                PronunciationPackErrorKind.MISSING_FILE,
                PronunciationPackErrorKind.UNDECODABLE,
                PronunciationPackErrorKind.INVALID_ROW,
            ),
            preview.rejected.map { it.kind },
        )
        assertTrue(preview.rejected[0].reason.contains("音频文件不存在"))
        assertTrue(preview.rejected[1].reason.contains("无法解码"))
        assertTrue(preview.rejected[2].reason.contains("headword"))
        assertEquals(2, preview.dictionaryValidCount)
        assertTrue(preview.requiresAcknowledgement(ResourceComponentSelection.AUDIO_ONLY))
        assertTrue(preview.requiresAcknowledgement(ResourceComponentSelection.BOTH))
        assertFalse(preview.canConfirm(ResourceComponentSelection.BOTH, acknowledged = false))
        assertTrue(preview.canConfirm(ResourceComponentSelection.BOTH, acknowledged = true))

        // An empty selection is rejected before anything is staged.
        val emptyOutcome = repository.install(
            preview,
            ResourceComponentSelection.NONE,
            acknowledged = true,
        )
        assertTrue(emptyOutcome is PronunciationPackInstallOutcome.Failed)
        assertTrue((emptyOutcome as PronunciationPackInstallOutcome.Failed).reason.contains("至少选择"))
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("pronunciation_packs"))

        // Unacknowledged skips are rejected too.
        val unacknowledged = repository.install(
            preview,
            ResourceComponentSelection.BOTH,
            acknowledged = false,
        )
        assertTrue(unacknowledged is PronunciationPackInstallOutcome.Failed)
        assertEquals(0, count("vocabulary_entries"))
        assertEquals(0, count("pronunciation_packs"))

        // Valid definitions alone survive the rejected recordings.
        val dictionaryOnly = applied(
            repository.install(
                preview,
                ResourceComponentSelection.DICTIONARY_ONLY,
                acknowledged = false,
            ),
        )
        assertTrue(dictionaryOnly.dictionaryApplied)
        assertEquals(2, count("vocabulary_entries"))
        assertEquals(0, count("pronunciation_packs"))
        assertEquals(1L, revision())

        // Acknowledged import installs only the playable recording.
        val accepted = applied(
            repository.install(
                preview,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = true,
            ),
        )
        assertEquals(2, accepted.recordingCount)
        assertEquals(3, accepted.rejectedCount)
        assertEquals(2, count("pronunciation_recordings"))
        assertEquals(1L, revision())
        assertEquals(
            listOf("ja-1", "ja-4"),
            database.pronunciationPackDao()
                .recordingsForPack(
                    database.pronunciationPackDao().findStandardPack("ja", packageId)!!.packUuid,
                )
                .map { it.sourceId },
        )
    }

    @Test
    fun failedCommitLeavesBothComponentsAndFilesUnchanged() = runBlocking {
        val firstDictionary = dictionaryEdition()
        applied(
            repository.install(
                preview(repository.inspect(firstDictionary, firstDictionary.name, 0L)),
                ResourceComponentSelection.DICTIONARY_ONLY,
                acknowledged = false,
            ),
        )
        val entriesBefore = count("vocabulary_entries")
        val sensesBefore = senses()
        val revisionBefore = revision()
        val receiptBefore = receipt()

        val failing = PronunciationPackRepository(
            database = database,
            environment = environment,
            failureHook = { throw IllegalStateException("simulated write failure") },
        )
        val combined = combinedEdition(
            csv = dictionaryCsv(
                rows = listOf(
                    Triple("残る", "のこる", "留下；剩下"),
                    Triple("生", "なま", "生的"),
                ),
            ),
            rows = arrayOf("ja-1,残る,のこる,女声,audio/ja_000001.mp3"),
        )
        val failingPreview = preview(failing.inspect(combined, "combined.zip", 0L))
        val outcome = failing.install(
            failingPreview,
            ResourceComponentSelection.BOTH,
            acknowledged = false,
        )
        assertTrue(outcome is PronunciationPackInstallOutcome.Failed)
        assertTrue(
            (outcome as PronunciationPackInstallOutcome.Failed).reason.contains("未写入任何更改"),
        )
        assertEquals(entriesBefore, count("vocabulary_entries"))
        assertEquals(sensesBefore, senses())
        assertEquals(revisionBefore, revision())
        assertEquals(receiptBefore, receipt())
        assertEquals(0, count("pronunciation_packs"))
        assertEquals(0, count("pronunciation_recordings"))
        assertTrue(File(rootDir, "packs").walkTopDown().none { it.isFile })
        assertTrue(File(rootDir, "staging").listFiles().orEmpty().isEmpty())
    }
}
