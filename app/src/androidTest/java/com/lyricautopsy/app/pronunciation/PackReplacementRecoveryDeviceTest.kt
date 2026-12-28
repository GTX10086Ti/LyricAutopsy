package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.model.SupportedLanguage
import java.io.File
import java.util.UUID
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

/**
 * Ticket 15 · replacing an entire pack through the real repository boundary:
 * explicit simple-ZIP target, distinct loss counting, the two confirmation
 * gates, idempotent repeats and recovery after an interruption before or after
 * the index switch.
 */
@RunWith(AndroidJUnit4::class)
class PackReplacementRecoveryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private val databaseName = "ticket15-replacement-$token.db"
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
        rootDir = File(context.filesDir, "ticket15-$token")
        workRoot = File(context.cacheDir, "ticket15-work-$token")
        sourceDir = File(context.cacheDir, "ticket15-src-$token")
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

    private fun simpleZip(name: String, entries: List<Pair<String, ByteArray>>): File =
        PronunciationPackFixtures.rawZip(File(sourceDir, name), entries)

    private fun preview(outcome: PronunciationPackInspectionOutcome): PronunciationPackPreview {
        assertTrue("expected preview, got $outcome", outcome is PronunciationPackInspectionOutcome.Preview)
        return (outcome as PronunciationPackInspectionOutcome.Preview).preview
    }

    private fun applied(outcome: PronunciationPackInstallOutcome): PronunciationPackAppliedSummary {
        assertTrue("expected applied, got $outcome", outcome is PronunciationPackInstallOutcome.Applied)
        return (outcome as PronunciationPackInstallOutcome.Applied).summary
    }

    private fun assertStagingEmpty() {
        val staging = File(rootDir, "staging")
        assertTrue(
            "staging must be empty, found ${staging.listFiles()?.map { it.name }}",
            staging.listFiles().orEmpty().isEmpty(),
        )
    }

    private fun assertPackDecodes(packUuid: String) = runBlocking {
        val rows = database.pronunciationPackDao().recordingsForPack(packUuid)
        assertTrue("pack must keep recordings", rows.isNotEmpty())
        rows.forEach { row ->
            val path = row.relativePath
            assertNotNull(path)
            val file = File(rootDir, path!!)
            assertTrue("missing indexed file $path", file.isFile)
            assertEquals(row.contentSha256, PronunciationPackFixtures.sha256(file))
            val result = probe.probe(file)
            assertTrue("indexed file $path did not decode: $result", result is PronunciationAudioProbeResult.Playable)
        }
    }

    private suspend fun installedSimplePack() =
        database.pronunciationPackDao().simplePacks("ja").single()

    private fun japaneseStandardZip(
        name: String,
        version: String,
        rows: List<String>,
        audio: Map<String, ByteArray>,
    ): File = PronunciationPackFixtures.zip(
        file = File(sourceDir, name),
        manifest = PronunciationPackFixtures.manifestJson(
            packageId = "lyricautopsy.ja.everyday",
            version = version,
            name = "日语日常发音包",
            language = "ja",
        ),
        table = PronunciationPackFixtures.tableCsv(*rows.toTypedArray()),
        audio = audio,
    )

    private fun firstSimpleEntries(): List<Pair<String, ByteArray>> = listOf(
        "残る【のこる】@女声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240),
        "明日【あした】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
    )

    @Test
    fun simpleReplacementNeedsAnExplicitTargetAndDropsOnlyTheMissingRecording() = runBlocking {
        val first = simpleZip("第一份.zip", firstSimpleEntries())
        val firstPreview = preview(repository.inspect(first, "第一份.zip", 0L, SupportedLanguage.JAPANESE))
        applied(repository.install(firstPreview, acknowledged = false))
        val installed = installedSimplePack()
        val oldGeneration = installed.generation!!
        val oldGenerationDir = File(rootDir, "packs/ja/$oldGeneration")
        assertTrue(oldGenerationDir.isDirectory)

        // A smaller archive cannot guess its target from an incomplete inventory.
        val smaller = simpleZip(
            "第二份.zip",
            listOf("残る【のこる】@女声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240)),
        )
        val untargeted = preview(
            repository.inspect(smaller, "第二份.zip", 0L, SupportedLanguage.JAPANESE),
        )
        assertNull("复用的是文件名，不是身份，因此没有隐式目标", untargeted.existingPack)
        assertEquals(1, untargeted.simpleTargets.size)
        assertEquals(0, untargeted.removals)
        assertEquals(0, untargeted.lostRecordings)
        assertFalse(untargeted.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))

        val targeted = preview(
            repository.selectSimpleTarget(untargeted, installed.packUuid),
        )
        assertEquals(installed.packUuid, targeted.selectedSimpleTargetUuid)
        assertEquals(1, targeted.retainedUnchanged)
        assertEquals(0, targeted.changedRecordings)
        assertEquals(0, targeted.additions)
        assertEquals(1, targeted.removals)
        assertEquals("每条此前可播放的录音只计一次", 1, targeted.lostRecordings)
        assertTrue(targeted.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
        assertFalse(
            targeted.canConfirm(ResourceComponentSelection.AUDIO_ONLY, acknowledged = false, replaceConfirmed = false),
        )

        // Cancelling keeps the complete old pack.
        assertEquals(2, database.pronunciationPackDao().recordingsForPack(installed.packUuid).size)
        assertPackDecodes(installed.packUuid)

        val unconfirmed = repository.install(targeted, acknowledged = false)
        assertTrue(unconfirmed is PronunciationPackInstallOutcome.Failed)
        assertTrue((unconfirmed as PronunciationPackInstallOutcome.Failed).reason.contains("整包替换"))
        assertEquals(2, database.pronunciationPackDao().recordingsForPack(installed.packUuid).size)
        assertTrue(oldGenerationDir.isDirectory)
        assertStagingEmpty()

        val summary = applied(
            repository.install(targeted, acknowledged = false, replaceConfirmed = true),
        )
        assertEquals(1, summary.lostRecordings)
        assertEquals(1, summary.removedRecordings)
        val replaced = installedSimplePack()
        assertEquals(installed.packUuid, replaced.packUuid)
        assertEquals(targeted.generation, replaced.generation)
        assertNotEquals(oldGeneration, replaced.generation)
        assertEquals(1, database.pronunciationPackDao().recordingsForPack(replaced.packUuid).size)
        assertEquals(1, count("pronunciation_recordings"))
        assertFalse(oldGenerationDir.exists())
        assertPackDecodes(replaced.packUuid)
        assertStagingEmpty()

        // Repeating the identical replacement is a no-op with no extra rows.
        val again = preview(
            repository.inspect(smaller, "第二份.zip", 0L, SupportedLanguage.JAPANESE),
        )
        assertTrue(again.isIdentical)
        assertEquals(replaced.packUuid, again.selectedSimpleTargetUuid)
        assertFalse(again.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
        val rowsBefore = database.pronunciationPackDao().recordingsForPack(replaced.packUuid)
        val repeat = applied(repository.install(again, acknowledged = false))
        assertTrue(repeat.noChange)
        assertEquals(rowsBefore, database.pronunciationPackDao().recordingsForPack(replaced.packUuid))
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(1, count("pronunciation_recordings"))

        reopenLikeRestart()
        repository.cleanupUnreferencedFiles()
        assertPackDecodes(replaced.packUuid)
        assertStagingEmpty()
    }

    @Test
    fun wholePackConfirmationIsOptionalWhenTheAudioSetDoesNotChange() = runBlocking {
        val entries = firstSimpleEntries()
        val first = simpleZip("第一份.zip", entries)
        val firstPreview = preview(repository.inspect(first, "第一份.zip", 0L, SupportedLanguage.JAPANESE))
        applied(repository.install(firstPreview, acknowledged = false))

        val rebuilt = simpleZip("第一份重建.zip", entries.reversed())
        val repeat = preview(
            repository.inspect(rebuilt, "第一份重建.zip", 0L, SupportedLanguage.JAPANESE),
        )
        assertTrue(repeat.isIdentical)
        assertFalse(repeat.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
        val summary = applied(repository.install(repeat, acknowledged = false))
        assertTrue(summary.noChange)
    }

    @Test
    fun damagedReplacementNeedsBothGatesAndLeavesNoStaleFiles() = runBlocking {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val first = japaneseStandardZip(
            name = "ja-v1.zip",
            version = "1.0.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,明日,あした,女声,audio/ja_000002.wav",
                "ja-3,生,なま,女声,audio/ja_000003.mp3",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to wav,
                "audio/ja_000003.mp3" to mp3,
            ),
        )
        applied(
            repository.install(preview(repository.inspect(first, "ja-v1.zip", 0L)), acknowledged = false),
        )
        val installed = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        val oldGenerationDir = File(rootDir, "packs/ja/${installed.generation}")
        assertTrue(oldGenerationDir.isDirectory)

        val damaged = japaneseStandardZip(
            name = "ja-v1.1.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                // 明日 is still listed but its audio is broken, so it is skipped.
                "ja-2,明日,あした,女声,audio/ja_000002.wav",
                "ja-4,声,こえ,女声,audio/ja_000004.mp3",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to "not audio".toByteArray(),
                "audio/ja_000004.mp3" to wav,
            ),
        )
        val update = preview(repository.inspect(damaged, "ja-v1.1.zip", 0L))
        assertEquals(1, update.rejectedCount)
        assertEquals(1, update.skippedRecordings)
        assertEquals(1, update.retainedUnchanged)
        // ja-2 (skipped) and ja-3 (removed) were both playable before.
        assertEquals(2, update.removals)
        assertEquals(2, update.lostRecordings)
        assertEquals(1, update.additions)
        assertTrue(update.requiresAcknowledgement(ResourceComponentSelection.AUDIO_ONLY))
        assertTrue(update.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
        assertFalse(
            update.canConfirm(ResourceComponentSelection.AUDIO_ONLY, acknowledged = false, replaceConfirmed = true),
        )
        assertFalse(
            update.canConfirm(ResourceComponentSelection.AUDIO_ONLY, acknowledged = true, replaceConfirmed = false),
        )
        assertTrue(
            update.canConfirm(ResourceComponentSelection.AUDIO_ONLY, acknowledged = true, replaceConfirmed = true),
        )

        val skippedOnly = repository.install(
            update,
            ResourceComponentSelection.AUDIO_ONLY,
            acknowledged = true,
        )
        assertTrue(skippedOnly is PronunciationPackInstallOutcome.Failed)
        assertEquals(3, database.pronunciationPackDao().recordingsForPack(installed.packUuid).size)
        assertTrue(oldGenerationDir.isDirectory)

        val summary = applied(
            repository.install(
                update,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = true,
                replaceConfirmed = true,
            ),
        )
        assertEquals(2, summary.lostRecordings)
        assertEquals(1, summary.rejectedCount)
        val replaced = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        assertEquals("1.1.0", replaced.version)
        assertEquals(
            listOf("ja-1", "ja-4"),
            database.pronunciationPackDao().recordingsForPack(replaced.packUuid).map { it.sourceId },
        )
        assertFalse(oldGenerationDir.exists())
        assertEquals(
            "the new generation contains exactly the accepted recordings",
            2,
            File(rootDir, "packs/ja/${replaced.generation}").listFiles()?.count { it.isFile },
        )
        assertPackDecodes(replaced.packUuid)
        assertStagingEmpty()
    }

    @Test
    fun interruptedStagingBeforeCommitKeepsTheOldSetAndIsReclaimed() = runBlocking {
        val first = simpleZip("第一份.zip", firstSimpleEntries())
        val firstPreview = preview(repository.inspect(first, "第一份.zip", 0L, SupportedLanguage.JAPANESE))
        applied(repository.install(firstPreview, acknowledged = false))
        val installed = installedSimplePack()
        val rowsBefore = database.pronunciationPackDao().recordingsForPack(installed.packUuid)
        val filesBefore = PronunciationPackFixtures.directoryHashes(rootDir)

        // A killed process leaves a fresh staging directory and an inspection work dir.
        val orphanStaging = File(rootDir, "staging/${UUID.randomUUID()}").apply { mkdirs() }
        File(orphanStaging, "partial.bin").writeBytes(byteArrayOf(1, 2, 3))
        val orphanInspect = File(workRoot, "inspect-killed").apply { mkdirs() }
        File(orphanInspect, "probe.bin").writeBytes(byteArrayOf(4, 5))

        reopenLikeRestart()
        assertEquals(rowsBefore, database.pronunciationPackDao().recordingsForPack(installed.packUuid))
        repository.cleanupUnreferencedFiles()

        assertFalse(orphanStaging.exists())
        assertFalse(orphanInspect.exists())
        assertEquals(rowsBefore, database.pronunciationPackDao().recordingsForPack(installed.packUuid))
        assertEquals(filesBefore, PronunciationPackFixtures.directoryHashes(rootDir))
        assertPackDecodes(installed.packUuid)
    }

    @Test
    fun staleOrLowSpaceReplacementLeavesTheInstalledSetIntact() = runBlocking {
        val entries = listOf(
            "残る【のこる】@女声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240),
            "残る【のこる】@男声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 260),
            "明日【あした】@女声.mp3" to PronunciationPackFixtures.mp3Bytes(),
        )
        val first = simpleZip("第一份.zip", entries)
        applied(
            repository.install(
                preview(repository.inspect(first, "第一份.zip", 0L, SupportedLanguage.JAPANESE)),
                acknowledged = false,
            ),
        )
        val installed = installedSimplePack()

        val onlyNokoru = simpleZip(
            "只剩残る.zip",
            listOf("残る【のこる】@女声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 240)),
        )
        val stalePreview = preview(
            repository.selectSimpleTarget(
                preview(repository.inspect(onlyNokoru, "只剩残る.zip", 0L, SupportedLanguage.JAPANESE)),
                installed.packUuid,
            ),
        )
        assertEquals(2, stalePreview.lostRecordings)

        // Another replacement lands first, so the older preview no longer applies.
        val onlyAshita = simpleZip(
            "只剩明日.zip",
            listOf("明日【あした】@女声.mp3" to PronunciationPackFixtures.mp3Bytes()),
        )
        val fresh = preview(
            repository.selectSimpleTarget(
                preview(repository.inspect(onlyAshita, "只剩明日.zip", 0L, SupportedLanguage.JAPANESE)),
                installed.packUuid,
            ),
        )
        applied(repository.install(fresh, acknowledged = false, replaceConfirmed = true))
        val afterFresh = installedSimplePack()
        assertEquals(fresh.generation, afterFresh.generation)

        val stale = repository.install(stalePreview, acknowledged = false, replaceConfirmed = true)
        assertTrue("expected stale, got $stale", stale is PronunciationPackInstallOutcome.Stale)
        assertEquals(afterFresh, installedSimplePack())
        assertEquals(1, database.pronunciationPackDao().recordingsForPack(afterFresh.packUuid).size)
        assertFalse(File(rootDir, "packs/ja/${stalePreview.generation}").exists())
        assertPackDecodes(afterFresh.packUuid)
        assertStagingEmpty()

        // Insufficient space blocks the replacement before anything is staged.
        val lowSpaceRepository = PronunciationPackRepository(
            database,
            LowSpaceEnvironment(environment, availableBytes = 1L),
        )
        val another = simpleZip(
            "低空间.zip",
            listOf("残る【のこる】@男声.wav" to PronunciationPackFixtures.wavBytes(durationMs = 300)),
        )
        val lowBase = preview(
            lowSpaceRepository.inspect(another, "低空间.zip", 0L, SupportedLanguage.JAPANESE),
        )
        val lowPreview = preview(lowSpaceRepository.selectSimpleTarget(lowBase, afterFresh.packUuid))
        assertTrue(lowPreview.spaceBlocked)
        assertFalse(lowPreview.canInstall(ResourceComponentSelection.AUDIO_ONLY))
        assertTrue(
            lowSpaceRepository.install(
                lowPreview,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ) is PronunciationPackInstallOutcome.Failed,
        )
        assertEquals(afterFresh, installedSimplePack())
        assertEquals(1, database.pronunciationPackDao().recordingsForPack(afterFresh.packUuid).size)
        assertPackDecodes(afterFresh.packUuid)
        assertStagingEmpty()
    }

    private class LowSpaceEnvironment(
        private val delegate: PronunciationPackEnvironment,
        private val availableBytes: Long,
    ) : PronunciationPackEnvironment by delegate {
        override fun usableBytes(root: File): Long = availableBytes
    }

    @Test
    fun interruptionAfterTheSwitchReclaimsOnlyUnreferencedFiles() = runBlocking {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val first = japaneseStandardZip(
            name = "ja-v1.zip",
            version = "1.0.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,明日,あした,女声,audio/ja_000002.wav",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to wav,
            ),
        )
        applied(
            repository.install(preview(repository.inspect(first, "ja-v1.zip", 0L)), acknowledged = false),
        )
        val installed = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        val retiredGeneration = installed.generation!!

        val second = japaneseStandardZip(
            name = "ja-v1.1.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/renamed_000001.mp3",
                "ja-3,生,なま,女声,audio/ja_000003.mp3",
            ),
            audio = mapOf(
                "audio/renamed_000001.mp3" to mp3,
                "audio/ja_000003.mp3" to wav,
            ),
        )
        val update = preview(repository.inspect(second, "ja-v1.1.zip", 0L))
        assertTrue(update.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
        applied(
            repository.install(
                update,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        val replaced = database.pronunciationPackDao()
            .findStandardPack("ja", "lyricautopsy.ja.everyday")!!
        assertEquals(update.generation, replaced.generation)
        assertNotEquals(retiredGeneration, replaced.generation)

        // The process died after the switch and before cleanup: the retired
        // generation and a staging directory are still on disk.
        val retiredDir = File(rootDir, "packs/ja/$retiredGeneration").apply { mkdirs() }
        File(retiredDir, "retired.mp3").writeBytes(byteArrayOf(7, 8))
        val orphanStaging = File(rootDir, "staging/${UUID.randomUUID()}").apply { mkdirs() }
        File(orphanStaging, "partial.bin").writeBytes(byteArrayOf(9))
        // A recording row still points into another managed directory: it must survive.
        val sharedGeneration = "shared-${UUID.randomUUID()}"
        val sharedDir = File(rootDir, "packs/ja/$sharedGeneration").apply { mkdirs() }
        val sharedFile = File(sharedDir, "shared-recording.mp3")
        sharedFile.writeBytes(mp3)
        val sharedRelative = "packs/ja/$sharedGeneration/shared-recording.mp3"
        database.pronunciationPackDao().insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = UUID.randomUUID().toString(),
                    packUuid = replaced.packUuid,
                    sourceId = "shared-1",
                    normalizedForm = "共有",
                    readingKey = "きょうゆう",
                    label = "女声",
                    sourceOrder = 99,
                    contentSha256 = PronunciationPackFixtures.sha256(mp3),
                    byteSize = mp3.size.toLong(),
                    durationMs = 0L,
                    relativePath = sharedRelative,
                ),
            ),
        )

        reopenLikeRestart()
        repository.cleanupUnreferencedFiles()

        assertFalse("retired generation must be reclaimed", retiredDir.exists())
        assertFalse(orphanStaging.exists())
        assertTrue("a referenced managed directory must survive", sharedDir.isDirectory)
        assertTrue(sharedFile.isFile)
        assertTrue(File(rootDir, "packs/ja/${replaced.generation}").isDirectory)
        val keptRows = database.pronunciationPackDao().recordingsForPack(replaced.packUuid)
        assertEquals(3, keptRows.size)
        keptRows.filter { it.sourceId != "shared-1" }.forEach { row ->
            val file = File(rootDir, row.relativePath!!)
            assertTrue("new generation file missing: ${row.relativePath}", file.isFile)
            assertTrue(row.contentSha256 == PronunciationPackFixtures.sha256(file))
        }
        assertEquals(1, count("pronunciation_packs"))
        assertStagingEmpty()
    }
}
