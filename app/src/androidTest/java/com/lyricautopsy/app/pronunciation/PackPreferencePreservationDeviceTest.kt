package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationPackEntity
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
 * Ticket 29 · compatible preferences through pack changes on real Room and
 * managed files: standard pack identity across renames, label changes and
 * independent identity changes; unique one-to-one simple-ZIP replacement;
 * distinct loss counts checked against actual playback; cancellation, failure,
 * restart and repeat; shared personal files and cross-language isolation.
 */
@RunWith(AndroidJUnit4::class)
class PackPreferencePreservationDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private val databaseName = "ticket29-preference-$token.db"
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var sourceDir: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var repository: PronunciationPackRepository
    private lateinit var preferences: RoomLexemePronunciationPreferences
    private lateinit var source: RoomLexemePronunciationSource
    private var failure: RuntimeException? = null

    private val mp3 = PronunciationPackFixtures.mp3Bytes()

    @Before
    fun setUp() {
        context.deleteDatabase(databaseName)
        rootDir = File(context.filesDir, "ticket29-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket29-work-$token").apply { mkdirs() }
        sourceDir = File(context.cacheDir, "ticket29-src-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        wire()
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

    private fun wire() {
        database = openDatabase()
        val dao = database.pronunciationPackDao()
        preferences = RoomLexemePronunciationPreferences(
            database = database,
            pronunciationDao = dao,
            lexemeDao = database.lexemeDao(),
        )
        source = RoomLexemePronunciationSource(dao, environment, database.lexemeDao())
        repository = PronunciationPackRepository(
            database = database,
            environment = environment,
            failureHook = { failure?.let { throw it } },
        )
    }

    private fun reopenLikeRestart() {
        database.close()
        wire()
    }

    private fun count(table: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table")
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private fun standardZip(
        fileName: String,
        version: String,
        rows: List<String>,
        audio: Map<String, ByteArray>,
        packageId: String = "lyricautopsy.ja.everyday",
        displayName: String = "日语日常发音包",
        language: String = "ja",
    ): File = PronunciationPackFixtures.zip(
        file = File(sourceDir, fileName),
        manifest = PronunciationPackFixtures.manifestJson(
            packageId = packageId,
            version = version,
            name = displayName,
            language = language,
        ),
        table = PronunciationPackFixtures.tableCsv(*rows.toTypedArray()),
        audio = audio,
    )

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

    private suspend fun inspectStandard(file: File): PronunciationPackPreview =
        preview(
            repository.inspect(
                archiveFile = file,
                archiveFileName = file.name,
                archivePrivateBytes = 0L,
            ),
        )

    private suspend fun installStandard(
        file: File,
        acknowledged: Boolean = false,
        replaceConfirmed: Boolean = true,
    ): PronunciationPackAppliedSummary {
        val plan = inspectStandard(file)
        return applied(
            repository.install(plan, acknowledged = acknowledged, replaceConfirmed = replaceConfirmed),
        )
    }

    private suspend fun installSimple(file: File): PronunciationPackAppliedSummary {
        val plan = preview(
            repository.inspect(
                archiveFile = file,
                archiveFileName = file.name,
                archivePrivateBytes = 0L,
                simpleLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        return applied(repository.install(plan, acknowledged = false, replaceConfirmed = true))
    }

    private suspend fun seedLexeme(
        language: String = "ja",
        form: String,
        reading: String? = null,
        ipa: String? = null,
    ): Long = database.lexemeDao().insertLexeme(
        LexemeEntity(
            externalUuid = UUID.randomUUID().toString(),
            language = language,
            normalizedForm = form,
            displayForm = form,
            partOfSpeech = null,
            ipa = ipa,
            reading = reading,
            baseMeaning = null,
            meaningSource = null,
            createdAt = 1L,
        ),
    )

    private fun owner(
        lexemeId: Long,
        language: String = "ja",
        form: String,
        reading: String?,
    ) = LexemePronunciationOwner(
        lexemeId = lexemeId,
        language = language,
        normalizedForm = form,
        reading = reading,
    )

    private suspend fun star(owner: LexemePronunciationOwner, recordingUuid: String) {
        assertEquals(
            PreferenceMutationResult.Updated,
            preferences.setPreferred(owner, recordingUuid),
        )
    }

    private suspend fun recordingBySource(
        packUuid: String,
        sourceId: String,
    ): PronunciationRecordingEntity =
        database.pronunciationPackDao().recordingsForPack(packUuid)
            .single { it.sourceId == sourceId }

    private suspend fun standardPack(
        language: String = "ja",
        packageId: String = "lyricautopsy.ja.everyday",
    ): PronunciationPackEntity =
        database.pronunciationPackDao().findStandardPack(language, packageId)!!

    private suspend fun candidates(owner: LexemePronunciationOwner) = source.candidates(owner)

    private fun packGenerationDir(
        language: String,
        generation: String,
    ): File = File(rootDir, "packs/$language/$generation")

    private fun activeGenerationDirs(language: String): List<File> =
        File(rootDir, "packs/$language").listFiles()
            .orEmpty()
            .filter { it.isDirectory }

    private suspend fun fileHash(relativePath: String): String {
        val file = File(rootDir, relativePath)
        assertTrue("missing managed file $relativePath", file.isFile)
        return PronunciationPackFixtures.sha256(file)
    }

    private class RecordingPlayer : LexemePronunciationPlayer {
        val played = mutableListOf<File>()
        private var prepared: File? = null

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            prepared = file
            listener.onReady()
        }

        override fun arm(): Boolean = true

        override fun start(): Boolean {
            played += prepared ?: return false
            return true
        }

        override fun stop() {
            prepared = null
        }
    }

    @Test
    fun compatibleRenameAndLabelChangeKeepTheStarAcrossRestartAndRepeat() = runBlocking {
        val wav240 = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val first = standardZip(
            fileName = "ja-v1.zip",
            version = "1.0.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,残る,のこる,男声,audio/ja_000002.wav",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to wav240,
            ),
        )
        installStandard(first)
        val pack = standardPack()
        val oldPackGeneration = pack.generation!!
        val oldFemale = recordingBySource(pack.packUuid, "ja-1")
        val oldMale = recordingBySource(pack.packUuid, "ja-2")
        val lexemeId = seedLexeme(form = "残る", reading = "のこる")
        val owner = owner(lexemeId, form = "残る", reading = "のこる")
        star(owner, oldFemale.recordingUuid)
        assertEquals(oldFemale.recordingUuid, preferences.preferredRecordingUuid(owner))

        // Same package, recording ID, language, normalized headword and reading;
        // only the archive path, bytes and label change.
        val second = standardZip(
            fileName = "ja-v1.1-renamed.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,のこる,新版女声,audio/renamed/voice_one.wav",
                "ja-2,残る,のこる,男声,audio/renamed/voice_two.wav",
            ),
            audio = mapOf(
                "audio/renamed/voice_one.wav" to wav260,
                "audio/renamed/voice_two.wav" to wav240,
            ),
        )
        val update = inspectStandard(second)
        assertEquals(1, update.retainedUnchanged)
        assertEquals(1, update.changedRecordings)
        assertEquals(0, update.additions)
        assertEquals(0, update.removals)
        assertEquals(0, update.lostRecordings)
        assertEquals(
            listOf(oldFemale.recordingUuid, oldMale.recordingUuid),
            update.plannedRecordings.map { it.recordingUuid },
        )
        assertTrue(
            "a new generation needs the whole-pack gate",
            update.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY),
        )
        applied(
            repository.install(
                update,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        val replaced = standardPack()
        assertNotEquals(oldPackGeneration, replaced.generation)
        val newFemale = recordingBySource(replaced.packUuid, "ja-1")
        val newMale = recordingBySource(replaced.packUuid, "ja-2")
        assertEquals(oldFemale.recordingUuid, newFemale.recordingUuid)
        assertEquals(oldMale.recordingUuid, newMale.recordingUuid)
        assertEquals("新版女声", newFemale.label)
        assertEquals(PronunciationPackFixtures.sha256(wav260), newFemale.contentSha256)
        assertEquals(
            newFemale.recordingUuid,
            preferences.preferredRecordingUuid(owner),
        )
        assertEquals(1, count("pronunciation_links"))
        val link = database.pronunciationPackDao()
            .linkForTarget(database.pronunciationPackDao().targetIdForOwner(owner)!!, newFemale.recordingUuid)!!
        assertEquals("AUTO_STAR", link.kind)
        assertEquals(1, link.preferred)

        val player = RecordingPlayer()
        val direct = DefaultLexemePronunciation(source, player)
        val resolved = candidates(owner)
        assertEquals(
            listOf(newFemale.recordingUuid, newMale.recordingUuid),
            resolved.map { it.recordingUuid },
        )
        assertTrue(resolved.first().preferred)
        assertEquals("新版女声", resolved.first().label)
        assertEquals(
            PronunciationPackFixtures.sha256(wav260),
            PronunciationPackFixtures.sha256(resolved.first().file),
        )
        val played = direct.play(owner)
        assertTrue("expected played, got $played", played is PronunciationPlayResult.Played)
        assertEquals(newFemale.recordingUuid, (played as PronunciationPlayResult.Played).recordingUuid)
        assertEquals("新版女声", played.label)
        assertEquals(resolved.first().file, player.played.last())
        assertFalse("retired generation must be reclaimed", packGenerationDir("ja", oldPackGeneration).exists())
        assertEquals(1, activeGenerationDirs("ja").size)
        assertTrue(File(rootDir, "staging").listFiles().orEmpty().isEmpty())

        reopenLikeRestart()
        repository.cleanupUnreferencedFiles()
        assertEquals(
            listOf(oldFemale.recordingUuid, oldMale.recordingUuid),
            candidates(owner).map { it.recordingUuid },
        )
        assertTrue(candidates(owner).first().preferred)
        assertEquals(oldFemale.recordingUuid, preferences.preferredRecordingUuid(owner))
        assertNotNull(newFemale.relativePath?.let { fileHash(it) })

        // Repeating the successful update changes no row, file or star.
        val repeat = inspectStandard(second)
        assertTrue(repeat.isIdentical)
        assertFalse(repeat.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
        val rowsBefore = database.pronunciationPackDao().recordingsForPack(replaced.packUuid)
        val hashesBefore = PronunciationPackFixtures.directoryHashes(rootDir)
        val repeatSummary = applied(repository.install(repeat, acknowledged = false))
        assertTrue(repeatSummary.noChange)
        assertEquals(rowsBefore, database.pronunciationPackDao().recordingsForPack(replaced.packUuid))
        assertEquals(hashesBefore, PronunciationPackFixtures.directoryHashes(rootDir))
        assertEquals(oldFemale.recordingUuid, preferences.preferredRecordingUuid(owner))
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(2, count("pronunciation_recordings"))

        // A label-only change and an archive-path-only rename each still keep
        // the recording identity, its bytes and the star.
        val labelOnly = standardZip(
            fileName = "ja-v1.2-label.zip",
            version = "1.2.0",
            rows = listOf(
                "ja-1,残る,のこる,慢读女声,audio/renamed/voice_one.wav",
                "ja-2,残る,のこる,男声,audio/renamed/voice_two.wav",
            ),
            audio = mapOf(
                "audio/renamed/voice_one.wav" to wav260,
                "audio/renamed/voice_two.wav" to wav240,
            ),
        )
        val labelPlan = inspectStandard(labelOnly)
        assertEquals(1, labelPlan.changedRecordings)
        assertEquals(1, labelPlan.retainedUnchanged)
        assertEquals(0, labelPlan.lostRecordings)
        assertEquals(
            listOf(oldFemale.recordingUuid, oldMale.recordingUuid),
            labelPlan.plannedRecordings.map { it.recordingUuid },
        )
        applied(
            repository.install(
                labelPlan,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        assertEquals(oldFemale.recordingUuid, preferences.preferredRecordingUuid(owner))
        assertEquals(
            "慢读女声",
            candidates(owner).first().label,
        )
        assertTrue(candidates(owner).first().preferred)

        val pathOnly = standardZip(
            fileName = "ja-v1.3-path.zip",
            version = "1.3.0",
            rows = listOf(
                "ja-1,残る,のこる,慢读女声,audio/moved/one.wav",
                "ja-2,残る,のこる,男声,audio/moved/two.wav",
            ),
            audio = mapOf(
                "audio/moved/one.wav" to wav260,
                "audio/moved/two.wav" to wav240,
            ),
        )
        val pathPlan = inspectStandard(pathOnly)
        assertEquals(0, pathPlan.changedRecordings)
        assertEquals(2, pathPlan.retainedUnchanged)
        assertEquals(0, pathPlan.lostRecordings)
        assertEquals(
            listOf(oldFemale.recordingUuid, oldMale.recordingUuid),
            pathPlan.plannedRecordings.map { it.recordingUuid },
        )
        applied(
            repository.install(
                pathPlan,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        assertEquals(oldFemale.recordingUuid, preferences.preferredRecordingUuid(owner))
        assertTrue(candidates(owner).first().preferred)
        assertEquals("慢读女声", candidates(owner).first().label)
        assertEquals(
            PronunciationPackFixtures.sha256(wav260),
            PronunciationPackFixtures.sha256(candidates(owner).first().file),
        )
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(2, count("pronunciation_recordings"))
        assertEquals(1, activeGenerationDirs("ja").size)
    }

    @Test
    fun independentIdentityChangesDropTheStarAndFallBackInNormalOrder() = runBlocking {
        val wav240 = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val first = standardZip(
            fileName = "ja-v1.zip",
            version = "1.0.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/voice_one.mp3",
                "ja-2,残る,のこる,男声,audio/voice_two.wav",
                "ja-3,明日,あした,女声,audio/ashita_f.mp3",
                "ja-4,明日,あした,男声,audio/ashita_m.wav",
                "ja-5,生,なま,女声,audio/nam_f.mp3",
                "ja-6,生,なま,男声,audio/nam_m.wav",
                "ja-7,夜,よる,女声,audio/yoru_f.mp3",
                "ja-8,夜,よる,男声,audio/yoru_m.wav",
            ),
            audio = mapOf(
                "audio/voice_one.mp3" to mp3,
                "audio/voice_two.wav" to wav240,
                "audio/ashita_f.mp3" to mp3,
                "audio/ashita_m.wav" to wav260,
                "audio/nam_f.mp3" to mp3,
                "audio/nam_m.wav" to wav240,
                "audio/yoru_f.mp3" to mp3,
                "audio/yoru_m.wav" to wav260,
            ),
        )
        installStandard(first)
        val pack = standardPack()
        val old = listOf("ja-1", "ja-2", "ja-3", "ja-4", "ja-5", "ja-6", "ja-7", "ja-8")
            .associateWith { recordingBySource(pack.packUuid, it) }
        val lexemeNokoru = seedLexeme(form = "残る", reading = "のこる")
        val lexemeAshita = seedLexeme(form = "明日", reading = "あした")
        val lexemeNama = seedLexeme(form = "生", reading = "なま")
        val lexemeYoru = seedLexeme(form = "夜", reading = "よる")
        val ownerNokoru = owner(lexemeNokoru, form = "残る", reading = "のこる")
        val ownerAshita = owner(lexemeAshita, form = "明日", reading = "あした")
        val ownerNama = owner(lexemeNama, form = "生", reading = "なま")
        val ownerYoru = owner(lexemeYoru, form = "夜", reading = "よる")
        star(ownerNokoru, old.getValue("ja-1").recordingUuid)
        star(ownerAshita, old.getValue("ja-3").recordingUuid)
        star(ownerNama, old.getValue("ja-5").recordingUuid)
        star(ownerYoru, old.getValue("ja-7").recordingUuid)
        assertEquals(4, count("pronunciation_links"))

        // Vary recording ID (reused filename), normalized headword, reading and
        // presence independently while keeping the other voice compatible.
        val second = standardZip(
            fileName = "ja-v1.1.zip",
            version = "1.1.0",
            rows = listOf(
                // Reading changed from のこる to あした.
                "ja-1,残る,あした,女声,audio/voice_one.mp3",
                "ja-2,残る,のこる,男声,audio/voice_two.wav",
                // Normalized headword changed from 明日 to 声.
                "ja-3,声,あした,女声,audio/ashita_f.mp3",
                "ja-4,明日,あした,男声,audio/ashita_m.wav",
                // Recording ID changed while the filename and bytes are reused.
                "ja-5b,生,なま,女声,audio/nam_f.mp3",
                "ja-6,生,なま,男声,audio/nam_m.wav",
                // 夜 falls to its remaining compatible voice when one is removed.
                "ja-8,夜,よる,男声,audio/yoru_m.wav",
            ),
            audio = mapOf(
                "audio/voice_one.mp3" to mp3,
                "audio/voice_two.wav" to wav240,
                "audio/ashita_f.mp3" to mp3,
                "audio/ashita_m.wav" to wav260,
                "audio/nam_f.mp3" to mp3,
                "audio/nam_m.wav" to wav240,
                "audio/yoru_m.wav" to wav260,
            ),
        )
        val update = inspectStandard(second)
        assertEquals(4, update.retainedUnchanged)
        assertEquals(0, update.changedRecordings)
        assertEquals(3, update.additions)
        assertEquals(4, update.removals)
        assertEquals(4, update.lostRecordings)
        val newUuids = update.plannedRecordings.associate { it.accepted.sourceId to it.recordingUuid }
        assertEquals(old.getValue("ja-2").recordingUuid, newUuids.getValue("ja-2"))
        assertEquals(old.getValue("ja-4").recordingUuid, newUuids.getValue("ja-4"))
        assertEquals(old.getValue("ja-6").recordingUuid, newUuids.getValue("ja-6"))
        assertEquals(old.getValue("ja-8").recordingUuid, newUuids.getValue("ja-8"))
        assertNotEquals(old.getValue("ja-1").recordingUuid, newUuids.getValue("ja-1"))
        assertNotEquals(old.getValue("ja-3").recordingUuid, newUuids.getValue("ja-3"))
        assertNotEquals(old.getValue("ja-5").recordingUuid, newUuids.getValue("ja-5b"))

        applied(
            repository.install(
                update,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        val replaced = standardPack()
        val afterBySource = listOf("ja-1", "ja-2", "ja-3", "ja-4", "ja-5b", "ja-6", "ja-8")
            .associateWith { recordingBySource(replaced.packUuid, it) }
        val oldLost = listOf("ja-1", "ja-3", "ja-5", "ja-7").map { old.getValue(it).recordingUuid }
        oldLost.forEach { uuid ->
            assertNull(
                "lost recording row must be gone: $uuid",
                database.pronunciationPackDao().recordingByUuid(uuid),
            )
        }

        // Every incompatible link is gone and normal ordering picks the fallback.
        val nokoruCandidates = candidates(ownerNokoru)
        assertEquals(listOf(old.getValue("ja-2").recordingUuid), nokoruCandidates.map { it.recordingUuid })
        assertFalse(nokoruCandidates.single().preferred)
        assertNull(preferences.preferredRecordingUuid(ownerNokoru))

        val ashitaCandidates = candidates(ownerAshita)
        assertEquals(listOf(old.getValue("ja-4").recordingUuid), ashitaCandidates.map { it.recordingUuid })
        assertFalse(ashitaCandidates.single().preferred)
        assertNull(preferences.preferredRecordingUuid(ownerAshita))

        val namaCandidates = candidates(ownerNama)
        // The changed recording ID leaves the new voice eligible but unstarred
        // and the old recording UUID gone; normal ordering decides the fallback.
        assertEquals(
            listOf(newUuids.getValue("ja-5b"), old.getValue("ja-6").recordingUuid),
            namaCandidates.map { it.recordingUuid },
        )
        assertTrue(namaCandidates.none { it.preferred })
        assertNull(preferences.preferredRecordingUuid(ownerNama))

        val yoruCandidates = candidates(ownerYoru)
        assertEquals(listOf(old.getValue("ja-8").recordingUuid), yoruCandidates.map { it.recordingUuid })
        assertFalse(yoruCandidates.single().preferred)
        assertNull(preferences.preferredRecordingUuid(ownerYoru))

        // The changed recordings now serve only their own new written identity
        // and never inherit another target's star.
        assertEquals(
            listOf(newUuids.getValue("ja-1")),
            candidates(owner(0L, form = "残る", reading = "あした")).map { it.recordingUuid },
        )
        assertTrue(candidates(owner(0L, form = "残る", reading = "あした")).none { it.preferred })
        assertEquals(
            listOf(newUuids.getValue("ja-3")),
            candidates(owner(0L, form = "声", reading = "あした")).map { it.recordingUuid },
        )
        assertTrue(candidates(owner(0L, form = "声", reading = "あした")).none { it.preferred })
        val namaNew = afterBySource.getValue("ja-5b")
        assertEquals(
            PronunciationPackFixtures.sha256(mp3),
            fileHash(namaNew.relativePath!!),
        )

        // Actual playback uses the freshly allocated replacement voice, never
        // the removed UUID, and every old link is gone.
        assertEquals(0, count("pronunciation_links"))
        val player = RecordingPlayer()
        val played = DefaultLexemePronunciation(source, player).play(ownerNama)
        assertTrue("expected fallback playback, got $played", played is PronunciationPlayResult.Played)
        val fallback = (played as PronunciationPlayResult.Played)
        assertEquals(newUuids.getValue("ja-5b"), fallback.recordingUuid)
        assertEquals("女声", fallback.label)
        assertEquals(
            PronunciationPackFixtures.sha256(mp3),
            PronunciationPackFixtures.sha256(player.played.last()),
        )
        assertEquals(1, activeGenerationDirs("ja").size)
        assertFalse(packGenerationDir("ja", pack.generation!!).exists())
    }

    @Test
    fun packageAndLanguageIdentityNeverRedirectAStar() = runBlocking {
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val first = standardZip(
            fileName = "ja-p.zip",
            version = "1.0.0",
            packageId = "lyricautopsy.ja.everyday",
            rows = listOf("ja-1,残る,のこる,女声,audio/voice.mp3"),
            audio = mapOf("audio/voice.mp3" to mp3),
        )
        installStandard(first)
        val jaPack = standardPack()
        val jaRecording = recordingBySource(jaPack.packUuid, "ja-1")
        val jaLexeme = seedLexeme(form = "残る", reading = "のこる")
        val jaOwner = owner(jaLexeme, form = "残る", reading = "のこる")
        star(jaOwner, jaRecording.recordingUuid)

        // Same recording ID, headword, reading, label and bytes under a different
        // package ID: a new pack identity must not inherit the existing star.
        val otherPackage = standardZip(
            fileName = "ja-other.jar.zip",
            version = "1.0.0",
            packageId = "lyricautopsy.ja.other",
            displayName = "另一个日语包",
            rows = listOf("ja-1,残る,のこる,女声,audio/voice.mp3"),
            audio = mapOf("audio/voice.mp3" to mp3),
        )
        installStandard(otherPackage)
        val otherPack = standardPack(packageId = "lyricautopsy.ja.other")
        val otherRecording = recordingBySource(otherPack.packUuid, "ja-1")
        assertNotEquals(jaPack.packUuid, otherPack.packUuid)
        assertNotEquals(jaRecording.recordingUuid, otherRecording.recordingUuid)
        assertEquals(jaRecording.recordingUuid, preferences.preferredRecordingUuid(jaOwner))
        val withOther = candidates(jaOwner)
        assertEquals(
            listOf(jaRecording.recordingUuid, otherRecording.recordingUuid),
            withOther.map { it.recordingUuid },
        )
        assertTrue(withOther.first().preferred)
        assertFalse(withOther.last().preferred)
        assertNull(
            database.pronunciationPackDao().targetIdForOwner(jaOwner)
                ?.let { targetId ->
                    database.pronunciationPackDao().linkForTarget(targetId, otherRecording.recordingUuid)
                },
        )

        // Same package ID and row data under another language must also create a
        // separate pack whose recording never inherits the ja star.
        val otherLanguage = standardZip(
            fileName = "en-same-package.zip",
            version = "1.0.0",
            packageId = "lyricautopsy.ja.everyday",
            displayName = "Same package in English",
            language = "en",
            rows = listOf("ja-1,残る,のこる,女声,audio/voice.mp3"),
            audio = mapOf("audio/voice.mp3" to mp3),
        )
        installStandard(otherLanguage)
        val enPack = standardPack(language = "en", packageId = "lyricautopsy.ja.everyday")
        val enRecording = recordingBySource(enPack.packUuid, "ja-1")
        assertNotEquals(jaPack.packUuid, enPack.packUuid)
        assertNotEquals(jaRecording.recordingUuid, enRecording.recordingUuid)
        assertEquals(jaRecording.recordingUuid, preferences.preferredRecordingUuid(jaOwner))
        assertEquals(1, count("pronunciation_links"))

        // The original pack updated compatibly keeps its star and leaves the
        // other package, other language and its links alone.
        val updated = standardZip(
            fileName = "ja-p-v1.1.zip",
            version = "1.1.0",
            packageId = "lyricautopsy.ja.everyday",
            rows = listOf("ja-1,残る,のこる,新版,audio/renamed.wav"),
            audio = mapOf("audio/renamed.wav" to wav260),
        )
        val update = inspectStandard(updated)
        assertEquals(1, update.changedRecordings)
        assertEquals(0, update.lostRecordings)
        assertEquals(listOf(jaRecording.recordingUuid), update.plannedRecordings.map { it.recordingUuid })
        applied(
            repository.install(
                update,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        assertEquals(jaRecording.recordingUuid, preferences.preferredRecordingUuid(jaOwner))
        val afterUpdate = candidates(jaOwner)
        assertTrue(afterUpdate.first().preferred)
        assertEquals("新版", afterUpdate.first().label)
        assertEquals(jaRecording.recordingUuid, afterUpdate.first().recordingUuid)
        assertEquals(
            listOf(jaRecording.recordingUuid, otherRecording.recordingUuid),
            afterUpdate.map { it.recordingUuid },
        )
        assertFalse(afterUpdate.last().preferred)
        assertEquals(1, count("pronunciation_links"))
        // Other packs keep their rows, bytes and absence of stars.
        val otherAfter = database.pronunciationPackDao().recordingsForPack(otherPack.packUuid)
        assertEquals(listOf(otherRecording), otherAfter)
        val enAfter = database.pronunciationPackDao().recordingsForPack(enPack.packUuid)
        assertEquals(listOf(enRecording), enAfter)
        assertEquals(
            PronunciationPackFixtures.sha256(mp3),
            fileHash(otherRecording.relativePath!!),
        )
        val enCandidates = candidates(owner(0L, language = "en", form = "残る", reading = "のこる"))
        assertTrue(enCandidates.none { it.preferred })
        val enPlaying = DefaultLexemePronunciation(source, RecordingPlayer()).play(
            owner(0L, language = "en", form = "残る", reading = "のこる"),
        )
        assertTrue(enPlaying is PronunciationPlayResult.Played)
        assertEquals(enRecording.recordingUuid, (enPlaying as PronunciationPlayResult.Played).recordingUuid)

        reopenLikeRestart()
        repository.cleanupUnreferencedFiles()
        assertEquals(jaRecording.recordingUuid, preferences.preferredRecordingUuid(jaOwner))
        assertEquals(2, database.pronunciationPackDao().packsForLanguage("ja").size)
        assertEquals(1, database.pronunciationPackDao().packsForLanguage("en").size)
        assertEquals(
            PronunciationPackFixtures.sha256(mp3),
            fileHash(otherRecording.relativePath!!),
        )
        assertNotNull(fileHash(enRecording.relativePath!!))
    }

    @Test
    fun simpleReplacementKeepsTheStarOnlyAcrossUniqueContentMatches() = runBlocking {
        val wav240 = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val first = simpleZip(
            "第一份.zip",
            listOf(
                "残る【のこる】@女声.wav" to wav240,
                "残る【のこる】@男声.wav" to wav260,
                "明日【あした】@女声.mp3" to mp3,
            ),
        )
        installSimple(first)
        val pack = database.pronunciationPackDao().simplePacks("ja").single()
        val rows = database.pronunciationPackDao().recordingsForPack(pack.packUuid)
        val female = rows.single { it.normalizedForm == "残る" && it.label == "女声" }
        val male = rows.single { it.normalizedForm == "残る" && it.label == "男声" }
        val ashita = rows.single { it.normalizedForm == "明日" }
        val nokoruLexeme = seedLexeme(form = "残る", reading = "のこる")
        val ashitaLexeme = seedLexeme(form = "明日", reading = "あした")
        val nokoruOwner = owner(nokoruLexeme, form = "残る", reading = "のこる")
        val ashitaOwner = owner(ashitaLexeme, form = "明日", reading = "あした")
        star(nokoruOwner, female.recordingUuid)
        star(ashitaOwner, ashita.recordingUuid)

        // Renamed entries and a changed label do not identify a recording; the
        // unique content + language + headword + reading match does.
        val replacement = simpleZip(
            "第二份.zip",
            listOf(
                "残る【のこる】@新版女声.wav" to wav240,
                "残る【のこる】@男声.wav" to wav260,
                "明日【あした】@女声.wav" to mp3,
            ),
        )
        val base = preview(
            repository.inspect(
                archiveFile = replacement,
                archiveFileName = replacement.name,
                archivePrivateBytes = 0L,
                simpleLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        val plan = preview(repository.selectSimpleTarget(base, pack.packUuid))
        assertEquals(pack.packUuid, plan.selectedSimpleTargetUuid)
        assertEquals(
            setOf(female.recordingUuid, male.recordingUuid, ashita.recordingUuid),
            plan.plannedRecordings.map { it.recordingUuid }.toSet(),
        )
        assertEquals(2, plan.retainedUnchanged)
        assertEquals(1, plan.changedRecordings)
        assertEquals(0, plan.additions)
        assertEquals(0, plan.removals)
        assertEquals(0, plan.lostRecordings)
        assertFalse(plan.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))

        applied(repository.install(plan, acknowledged = false))
        val replaced = database.pronunciationPackDao().simplePacks("ja").single()
        assertEquals(pack.generation, replaced.generation)
        val updatedRows = database.pronunciationPackDao().recordingsForPack(replaced.packUuid)
        assertEquals(
            setOf(female.recordingUuid, male.recordingUuid, ashita.recordingUuid),
            updatedRows.map { it.recordingUuid }.toSet(),
        )
        assertEquals("新版女声", updatedRows.single { it.recordingUuid == female.recordingUuid }.label)
        assertEquals(female.recordingUuid, preferences.preferredRecordingUuid(nokoruOwner))
        assertEquals(ashita.recordingUuid, preferences.preferredRecordingUuid(ashitaOwner))
        assertTrue(candidates(nokoruOwner).first().preferred)
        assertEquals("新版女声", candidates(nokoruOwner).first().label)
        assertEquals(2, count("pronunciation_links"))

        // The identical inventory is still a no-op after the label change.
        val repeat = preview(
            repository.inspect(
                archiveFile = replacement,
                archiveFileName = replacement.name,
                archivePrivateBytes = 0L,
                simpleLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        assertTrue(repeat.isIdentical)
        assertEquals(pack.packUuid, repeat.selectedSimpleTargetUuid)
        val rowsBefore = database.pronunciationPackDao().recordingsForPack(replaced.packUuid)
        val filesBefore = PronunciationPackFixtures.directoryHashes(rootDir)
        val repeatSummary = applied(repository.install(repeat, acknowledged = false))
        assertTrue(repeatSummary.noChange)
        assertEquals(rowsBefore, database.pronunciationPackDao().recordingsForPack(replaced.packUuid))
        assertEquals(filesBefore, PronunciationPackFixtures.directoryHashes(rootDir))
        assertEquals(female.recordingUuid, preferences.preferredRecordingUuid(nokoruOwner))

        reopenLikeRestart()
        repository.cleanupUnreferencedFiles()
        assertEquals(female.recordingUuid, preferences.preferredRecordingUuid(nokoruOwner))
        assertTrue(candidates(nokoruOwner).first().preferred)
    }

    @Test
    fun simpleChangedBytesDropTheStarAndFallBack() = runBlocking {
        val wav240 = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val wav300 = PronunciationPackFixtures.wavBytes(durationMs = 300)
        val first = simpleZip(
            "第一份.zip",
            listOf(
                "残る【のこる】@女声.wav" to wav240,
                "残る【のこる】@男声.wav" to wav260,
            ),
        )
        installSimple(first)
        val pack = database.pronunciationPackDao().simplePacks("ja").single()
        val rows = database.pronunciationPackDao().recordingsForPack(pack.packUuid)
        val female = rows.single { it.label == "女声" }
        val male = rows.single { it.label == "男声" }
        val lexemeId = seedLexeme(form = "残る", reading = "のこる")
        val owner = owner(lexemeId, form = "残る", reading = "のこる")
        star(owner, female.recordingUuid)

        // Same file name, headword, reading and label, but different audio bytes.
        val replacement = simpleZip(
            "同名不同内容.zip",
            listOf(
                "残る【のこる】@女声.wav" to wav300,
                "残る【のこる】@男声.wav" to wav260,
            ),
        )
        val base = preview(
            repository.inspect(
                archiveFile = replacement,
                archiveFileName = replacement.name,
                archivePrivateBytes = 0L,
                simpleLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        val plan = preview(repository.selectSimpleTarget(base, pack.packUuid))
        assertEquals(listOf(male.recordingUuid), plan.plannedRecordings.filter { it.preservedExisting }.map { it.recordingUuid })
        assertEquals(1, plan.retainedUnchanged)
        assertEquals(1, plan.additions)
        assertEquals(1, plan.removals)
        assertEquals(1, plan.lostRecordings)
        val freshUuid = plan.plannedRecordings.single { !it.preservedExisting }.recordingUuid
        assertNotEquals(female.recordingUuid, freshUuid)
        assertTrue(plan.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))

        applied(
            repository.install(
                plan,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        assertNull(database.pronunciationPackDao().recordingByUuid(female.recordingUuid))
        assertNull(preferences.preferredRecordingUuid(owner))
        assertEquals(0, count("pronunciation_links"))
        val resolved = candidates(owner)
        assertEquals(2, resolved.size)
        assertTrue(resolved.none { it.preferred })
        assertTrue(resolved.none { it.recordingUuid == female.recordingUuid })
        val fresh = resolved.single { it.recordingUuid == freshUuid }
        assertEquals(
            PronunciationPackFixtures.sha256(wav300),
            PronunciationPackFixtures.sha256(fresh.file),
        )
        val player = RecordingPlayer()
        val played = DefaultLexemePronunciation(source, player).play(owner)
        assertTrue("expected fallback playback, got $played", played is PronunciationPlayResult.Played)
        assertNotEquals(female.recordingUuid, (played as PronunciationPlayResult.Played).recordingUuid)
        assertEquals(
            PronunciationPackFixtures.sha256(player.played.last()),
            PronunciationPackFixtures.sha256(resolved.first().file),
        )
    }

    @Test
    fun simpleDuplicateCandidatesOnEitherSideNeverInheritAStar() = runBlocking {
        val wav240 = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)

        // One installed row matched by two new candidates with the same bytes,
        // language, headword and reading is ambiguous: nothing transfers.
        val singleOld = simpleZip(
            "单个旧录音.zip",
            listOf("残る【のこる】@女声.wav" to wav240),
        )
        installSimple(singleOld)
        val oldPack = database.pronunciationPackDao().simplePacks("ja").single()
        val oldRow = database.pronunciationPackDao().recordingsForPack(oldPack.packUuid).single()
        val lexemeId = seedLexeme(form = "残る", reading = "のこる")
        val owner = owner(lexemeId, form = "残る", reading = "のこる")
        star(owner, oldRow.recordingUuid)

        val duplicateNew = simpleZip(
            "重复新候选.zip",
            listOf(
                "残る【のこる】@女声.wav" to wav240,
                "残る【のこる】@男声.wav" to wav240,
            ),
        )
        val duplicateBase = preview(
            repository.inspect(
                archiveFile = duplicateNew,
                archiveFileName = duplicateNew.name,
                archivePrivateBytes = 0L,
                simpleLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        val duplicatePlan = preview(repository.selectSimpleTarget(duplicateBase, oldPack.packUuid))
        assertEquals(0, duplicatePlan.retained)
        assertEquals(2, duplicatePlan.additions)
        assertEquals(1, duplicatePlan.removals)
        assertEquals(1, duplicatePlan.lostRecordings)
        assertTrue(duplicatePlan.plannedRecordings.none { it.preservedExisting })
        applied(
            repository.install(
                duplicatePlan,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        assertNull(database.pronunciationPackDao().recordingByUuid(oldRow.recordingUuid))
        assertNull(preferences.preferredRecordingUuid(owner))
        assertEquals(0, count("pronunciation_links"))
        val afterDuplicate = candidates(owner)
        assertEquals(2, afterDuplicate.size)
        assertTrue(afterDuplicate.none { it.preferred })
        assertEquals(
            setOf(PronunciationPackFixtures.sha256(wav240)),
            afterDuplicate.map { PronunciationPackFixtures.sha256(it.file) }.toSet(),
        )

        // Two installed rows sharing the key and one new candidate is ambiguous
        // in the other direction too: the old preference is dropped.
        val installed = database.pronunciationPackDao().simplePacks("ja").single()
        val installedRows = database.pronunciationPackDao().recordingsForPack(installed.packUuid)
        val uniqueOld = installedRows.first()
        val otherOld = installedRows.last()
        star(owner, uniqueOld.recordingUuid)
        val singleNew = simpleZip(
            "单个新候选.zip",
            listOf("残る【のこる】@女声.wav" to wav240),
        )
        val singleBase = preview(
            repository.inspect(
                archiveFile = singleNew,
                archiveFileName = singleNew.name,
                archivePrivateBytes = 0L,
                simpleLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        val singlePlan = preview(repository.selectSimpleTarget(singleBase, installed.packUuid))
        assertEquals(0, singlePlan.retained)
        assertEquals(1, singlePlan.additions)
        assertEquals(2, singlePlan.removals)
        assertEquals(2, singlePlan.lostRecordings)
        assertNotEquals(uniqueOld.recordingUuid, singlePlan.plannedRecordings.single().recordingUuid)
        assertNotEquals(otherOld.recordingUuid, singlePlan.plannedRecordings.single().recordingUuid)
        applied(
            repository.install(
                singlePlan,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        assertNull(database.pronunciationPackDao().recordingByUuid(uniqueOld.recordingUuid))
        assertNull(database.pronunciationPackDao().recordingByUuid(otherOld.recordingUuid))
        assertNull(preferences.preferredRecordingUuid(owner))
        assertEquals(0, count("pronunciation_links"))
        val finalRows = candidates(owner)
        assertEquals(1, finalRows.size)
        assertFalse(finalRows.single().preferred)
        assertEquals(
            PronunciationPackFixtures.sha256(wav240),
            PronunciationPackFixtures.sha256(finalRows.single().file),
        )
        // The second scenario didn't use wav260; keep the fixture referenced.
        assertTrue(wav260.isNotEmpty())
    }

    @Test
    fun damagedUpdateLossCountMatchesActualPlaybackLoss() = runBlocking {
        val wav240 = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val wav300 = PronunciationPackFixtures.wavBytes(durationMs = 300)
        val first = standardZip(
            fileName = "ja-v1.zip",
            version = "1.0.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_1.mp3",
                "ja-2,残る,のこる,男声,audio/ja_2.wav",
                "ja-3,明日,あした,女声,audio/ja_3.mp3",
                "ja-4,生,なま,女声,audio/ja_4.wav",
            ),
            audio = mapOf(
                "audio/ja_1.mp3" to mp3,
                "audio/ja_2.wav" to wav240,
                "audio/ja_3.mp3" to mp3,
                "audio/ja_4.wav" to wav260,
            ),
        )
        installStandard(first)
        val pack = standardPack()
        val old = listOf("ja-1", "ja-2", "ja-3", "ja-4")
            .associateWith { recordingBySource(pack.packUuid, it) }
        val lexemeNokoru = seedLexeme(form = "残る", reading = "のこる")
        val lexemeAshita = seedLexeme(form = "明日", reading = "あした")
        val lexemeNama = seedLexeme(form = "生", reading = "なま")
        val ownerNokoru = owner(lexemeNokoru, form = "残る", reading = "のこる")
        val ownerAshita = owner(lexemeAshita, form = "明日", reading = "あした")
        val ownerNama = owner(lexemeNama, form = "生", reading = "なま")
        star(ownerNokoru, old.getValue("ja-1").recordingUuid)
        star(ownerAshita, old.getValue("ja-3").recordingUuid)
        star(ownerNama, old.getValue("ja-4").recordingUuid)
        val owners = listOf(ownerNokoru, ownerAshita, ownerNama)
        val playableBefore = owners
            .flatMap { candidates(it) }
            .map { it.recordingUuid }
            .toSet()
        assertEquals(old.values.map { it.recordingUuid }.toSet(), playableBefore)

        val damaged = standardZip(
            fileName = "ja-v1.1-damaged.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_1.mp3",
                // Skipped because the audio is damaged; its old row disappears.
                "ja-2,残る,のこる,男声,audio/ja_2.wav",
                // Omitted: 明日 disappears.
                // Replaced with a new source ID and bytes: 生 loses its old voice.
                "ja-5,生,なま,女声,audio/ja_5.wav",
                // Missing file: rejected but never previously installed.
                "ja-6,声,こえ,女声,audio/missing.mp3",
            ),
            audio = mapOf(
                "audio/ja_1.mp3" to mp3,
                "audio/ja_2.wav" to "not audio".toByteArray(),
                "audio/ja_5.wav" to wav300,
            ),
        )
        val update = inspectStandard(damaged)
        assertEquals(2, update.rejectedCount)
        assertEquals(2, update.skippedRecordings)
        assertEquals(1, update.retainedUnchanged)
        assertEquals(1, update.additions)
        assertEquals(3, update.removals)
        assertEquals(3, update.lostRecordings)
        assertTrue(update.requiresAcknowledgement(ResourceComponentSelection.AUDIO_ONLY))
        assertTrue(update.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))

        applied(
            repository.install(
                update,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = true,
                replaceConfirmed = true,
            ),
        )
        val replaced = standardPack()
        val playableAfter = owners
            .flatMap { candidates(it) }
            .map { it.recordingUuid }
            .toSet()
        val actualLost = playableBefore - playableAfter
        assertEquals(update.lostRecordings, actualLost.size)
        assertEquals(
            setOf("ja-2", "ja-3", "ja-4").map { old.getValue(it).recordingUuid }.toSet(),
            actualLost,
        )
        actualLost.forEach { uuid ->
            assertNull(database.pronunciationPackDao().recordingByUuid(uuid))
        }

        // The retained recording keeps its star; lost ones drop their links and
        // normal fallback takes over.
        assertEquals(old.getValue("ja-1").recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))
        val nokoru = candidates(ownerNokoru)
        assertEquals(listOf(old.getValue("ja-1").recordingUuid), nokoru.map { it.recordingUuid })
        assertTrue(nokoru.single().preferred)
        assertNull(preferences.preferredRecordingUuid(ownerAshita))
        assertTrue(candidates(ownerAshita).isEmpty())
        assertEquals(PronunciationPlayResult.None, DefaultLexemePronunciation(source, RecordingPlayer()).play(ownerAshita))
        assertNull(preferences.preferredRecordingUuid(ownerNama))
        val nama = candidates(ownerNama)
        assertEquals(1, nama.size)
        assertFalse(nama.single().preferred)
        assertEquals("女声", nama.single().label)
        assertEquals(
            PronunciationPackFixtures.sha256(wav300),
            PronunciationPackFixtures.sha256(nama.single().file),
        )
        val played = DefaultLexemePronunciation(source, RecordingPlayer()).play(ownerNama)
        assertTrue("expected replacement voice, got $played", played is PronunciationPlayResult.Played)
        assertEquals(nama.single().recordingUuid, (played as PronunciationPlayResult.Played).recordingUuid)
        assertEquals(1, count("pronunciation_links"))

        val newGenerationDir = packGenerationDir("ja", replaced.generation!!)
        assertEquals(2, newGenerationDir.listFiles()?.count { it.isFile })
        assertFalse(packGenerationDir("ja", pack.generation!!).exists())
        assertTrue(File(rootDir, "staging").listFiles().orEmpty().isEmpty())
        // No stale voice: old generation is gone and only the new generation is present.
        assertEquals(listOf(newGenerationDir.name), activeGenerationDirs("ja").map { it.name })
    }

    @Test
    fun cancelledFailedRestartedAndRepeatedUpdateStayCoherent() = runBlocking {
        val wav240 = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val first = standardZip(
            fileName = "ja-v1.zip",
            version = "1.0.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_1.mp3",
                "ja-2,明日,あした,女声,audio/ja_2.wav",
            ),
            audio = mapOf(
                "audio/ja_1.mp3" to mp3,
                "audio/ja_2.wav" to wav240,
            ),
        )
        installStandard(first)
        val pack = standardPack()
        val oldPackGeneration = pack.generation!!
        val oldNokoru = recordingBySource(pack.packUuid, "ja-1")
        val oldAshita = recordingBySource(pack.packUuid, "ja-2")
        val lexemeNokoru = seedLexeme(form = "残る", reading = "のこる")
        val lexemeAshita = seedLexeme(form = "明日", reading = "あした")
        val ownerNokoru = owner(lexemeNokoru, form = "残る", reading = "のこる")
        val ownerAshita = owner(lexemeAshita, form = "明日", reading = "あした")
        star(ownerNokoru, oldNokoru.recordingUuid)
        star(ownerAshita, oldAshita.recordingUuid)
        val rowsBefore = database.pronunciationPackDao().recordingsForPack(pack.packUuid)
        val filesBefore = PronunciationPackFixtures.directoryHashes(rootDir)

        val second = standardZip(
            fileName = "ja-v1.1.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,のこる,新版女声,audio/renamed_one.wav",
                "ja-3,生,なま,女声,audio/ja_3.mp3",
            ),
            audio = mapOf(
                "audio/renamed_one.wav" to wav260,
                "audio/ja_3.mp3" to mp3,
            ),
        )
        val update = inspectStandard(second)
        assertEquals(1, update.changedRecordings)
        assertEquals(1, update.additions)
        assertEquals(1, update.removals)
        assertEquals(1, update.lostRecordings)
        val newGeneration = update.generation!!
        val newGenerationDir = packGenerationDir("ja", newGeneration)

        // Cancel at the whole-pack gate: nothing is staged or written.
        val cancelled = repository.install(
            update,
            ResourceComponentSelection.AUDIO_ONLY,
            acknowledged = false,
            replaceConfirmed = false,
        )
        assertTrue("expected cancellation failure, got $cancelled", cancelled is PronunciationPackInstallOutcome.Failed)
        assertTrue((cancelled as PronunciationPackInstallOutcome.Failed).reason.contains("整包替换"))
        assertEquals(pack, standardPack())
        assertEquals(rowsBefore, database.pronunciationPackDao().recordingsForPack(pack.packUuid))
        assertEquals(filesBefore, PronunciationPackFixtures.directoryHashes(rootDir))
        assertEquals(oldNokoru.recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))
        assertEquals(oldAshita.recordingUuid, preferences.preferredRecordingUuid(ownerAshita))
        assertFalse(newGenerationDir.exists())

        // Commit failure rolls back both parts and removes the promoted generation.
        failure = IllegalStateException("injected commit failure")
        val failed = repository.install(
            update,
            ResourceComponentSelection.AUDIO_ONLY,
            acknowledged = false,
            replaceConfirmed = true,
        )
        failure = null
        assertTrue("expected injected failure, got $failed", failed is PronunciationPackInstallOutcome.Failed)
        assertTrue((failed as PronunciationPackInstallOutcome.Failed).reason.contains("安装资源包失败"))
        assertEquals(pack, standardPack())
        assertEquals(rowsBefore, database.pronunciationPackDao().recordingsForPack(pack.packUuid))
        assertEquals(filesBefore, PronunciationPackFixtures.directoryHashes(rootDir))
        assertEquals(oldNokoru.recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))
        assertEquals(oldAshita.recordingUuid, preferences.preferredRecordingUuid(ownerAshita))
        assertFalse(newGenerationDir.exists())
        assertTrue(File(rootDir, "staging").listFiles().orEmpty().isEmpty())

        // Restart after the failed attempt: the old library is still fully usable.
        reopenLikeRestart()
        repository.cleanupUnreferencedFiles()
        assertEquals(rowsBefore, database.pronunciationPackDao().recordingsForPack(pack.packUuid))
        assertEquals(1, count("pronunciation_packs"))
        assertEquals(2, count("pronunciation_recordings"))
        assertEquals(2, count("pronunciation_links"))
        assertEquals(oldNokoru.recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))
        assertEquals(
            PronunciationPackFixtures.sha256(mp3),
            PronunciationPackFixtures.sha256(candidates(ownerNokoru).first().file),
        )

        // Retry the same update successfully.
        val retry = inspectStandard(second)
        assertNotNull(retry.generation)
        assertNotEquals(oldPackGeneration, retry.generation)
        applied(
            repository.install(
                retry,
                ResourceComponentSelection.AUDIO_ONLY,
                acknowledged = false,
                replaceConfirmed = true,
            ),
        )
        val replaced = standardPack()
        assertEquals(retry.generation, replaced.generation)
        val newNokoru = recordingBySource(replaced.packUuid, "ja-1")
        assertEquals(oldNokoru.recordingUuid, newNokoru.recordingUuid)
        assertEquals("新版女声", newNokoru.label)
        assertEquals(oldNokoru.recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))
        assertEquals(1, count("pronunciation_links"))
        assertNull(database.pronunciationPackDao().recordingByUuid(oldAshita.recordingUuid))
        assertNull(preferences.preferredRecordingUuid(ownerAshita))
        val nokoruCandidates = candidates(ownerNokoru)
        assertTrue(nokoruCandidates.first().preferred)
        assertEquals("新版女声", nokoruCandidates.first().label)
        assertEquals(
            PronunciationPackFixtures.sha256(wav260),
            PronunciationPackFixtures.sha256(nokoruCandidates.first().file),
        )
        assertFalse(packGenerationDir("ja", oldPackGeneration).exists())
        assertEquals(1, activeGenerationDirs("ja").size)
        assertTrue(File(rootDir, "staging").listFiles().orEmpty().isEmpty())

        // Restart and repeat the successful update: idempotent no-op.
        reopenLikeRestart()
        repository.cleanupUnreferencedFiles()
        assertEquals(oldNokoru.recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))
        val repeat = inspectStandard(second)
        assertTrue(repeat.isIdentical)
        assertFalse(repeat.requiresWholePackConfirmation(ResourceComponentSelection.AUDIO_ONLY))
        val rowsAfter = database.pronunciationPackDao().recordingsForPack(replaced.packUuid)
        val hashesAfter = PronunciationPackFixtures.directoryHashes(rootDir)
        val repeatSummary = applied(repository.install(repeat, acknowledged = false))
        assertTrue(repeatSummary.noChange)
        assertEquals(rowsAfter, database.pronunciationPackDao().recordingsForPack(replaced.packUuid))
        assertEquals(hashesAfter, PronunciationPackFixtures.directoryHashes(rootDir))
        assertEquals(2, count("pronunciation_recordings"))
        assertEquals(1, count("pronunciation_links"))
        assertEquals(oldNokoru.recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))
    }

    @Test
    fun packUpdateKeepsSharedPersonalFilesAndOtherLanguagesIntact() = runBlocking {
        val wav240 = PronunciationPackFixtures.wavBytes(durationMs = 240)
        val wav260 = PronunciationPackFixtures.wavBytes(durationMs = 260)
        val wav300 = PronunciationPackFixtures.wavBytes(durationMs = 300)
        val firstJa = standardZip(
            fileName = "ja-v1.zip",
            version = "1.0.0",
            rows = listOf(
                "ja-1,残る,のこる,女声,audio/ja_1.mp3",
                "ja-2,明日,あした,女声,audio/ja_2.wav",
            ),
            audio = mapOf(
                "audio/ja_1.mp3" to mp3,
                "audio/ja_2.wav" to wav240,
            ),
        )
        installStandard(firstJa)
        val enPackFile = standardZip(
            fileName = "en-v1.zip",
            version = "1.0.0",
            packageId = "lyricautopsy.en.everyday",
            displayName = "English everyday",
            language = "en",
            rows = listOf("en-1,beautiful,/ˈbjuːtɪfəl/,女声,audio/en_1.mp3"),
            audio = mapOf("audio/en_1.mp3" to mp3),
        )
        installStandard(enPackFile)
        val jaPack = standardPack()
        val enPack = standardPack(language = "en", packageId = "lyricautopsy.en.everyday")
        val jaNokoru = recordingBySource(jaPack.packUuid, "ja-1")
        val enBeautiful = recordingBySource(enPack.packUuid, "en-1")
        val lexemeNokoru = seedLexeme(form = "残る", reading = "のこる")
        val lexemeKoe = seedLexeme(form = "声", reading = "こえ")
        val lexemeAshita = seedLexeme(form = "明日", reading = "あした")
        val lexemeBeautiful = seedLexeme(
            language = "en",
            form = "beautiful",
            ipa = "/ˈbjuːtɪfəl/",
        )
        val ownerNokoru = owner(lexemeNokoru, form = "残る", reading = "のこる")
        val ownerKoe = owner(lexemeKoe, form = "声", reading = "こえ")
        val ownerAshita = owner(lexemeAshita, form = "明日", reading = "あした")
        val ownerBeautiful = owner(lexemeBeautiful, language = "en", form = "beautiful", reading = "/ˈbjuːtɪfəl/")
        star(ownerNokoru, jaNokoru.recordingUuid)
        star(ownerBeautiful, enBeautiful.recordingUuid)

        // One shared personal file linked to two owners, starred for one of them.
        val personalUuid = UUID.randomUUID().toString()
        val personalRelative = "personal/$personalUuid.wav"
        val personalFile = File(rootDir, personalRelative).apply {
            parentFile?.mkdirs()
            writeBytes(wav300)
        }
        database.pronunciationPackDao().insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = personalUuid,
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "残る",
                    readingKey = "のこる",
                    label = "个人共享",
                    sourceOrder = 0,
                    contentSha256 = PronunciationPackFixtures.sha256(wav300),
                    byteSize = wav300.size.toLong(),
                    durationMs = 300L,
                    relativePath = personalRelative,
                ),
            ),
        )
        val personalRepository = PersonalPronunciationRepository(
            database = database,
            dao = database.pronunciationPackDao(),
            lexemeDao = database.lexemeDao(),
            environment = environment,
            context = context,
        )
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            personalRepository.shareExistingRecording(ownerNokoru, "残る", personalUuid, "共享A"),
        )
        assertEquals(
            PersonalPronunciationOutcome.Updated,
            personalRepository.shareExistingRecording(ownerKoe, "声", personalUuid, "共享B"),
        )
        assertEquals(PersonalPronunciationOutcome.Updated, personalRepository.setPreferred(ownerKoe, personalUuid, true, preferences))
        assertEquals(2, database.pronunciationPackDao().countLinksForRecording(personalUuid))
        val enGenerationDir = packGenerationDir("en", enPack.generation!!)
        val enHashBefore = PronunciationPackFixtures.sha256(File(rootDir, enBeautiful.relativePath!!))

        val updatedJa = standardZip(
            fileName = "ja-v1.1.zip",
            version = "1.1.0",
            rows = listOf(
                "ja-1,残る,のこる,新版女声,audio/renamed_1.wav",
                "ja-3,生,なま,女声,audio/ja_3.mp3",
            ),
            audio = mapOf(
                "audio/renamed_1.wav" to wav260,
                "audio/ja_3.mp3" to mp3,
            ),
        )
        installStandard(updatedJa)
        val jaAfter = standardPack()
        assertEquals(jaNokoru.recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))

        // Shared personal bytes and both links survive the Ja pack replacement.
        assertTrue(personalFile.isFile)
        assertEquals(PronunciationPackFixtures.sha256(wav300), PronunciationPackFixtures.sha256(personalFile))
        assertEquals(2, database.pronunciationPackDao().countLinksForRecording(personalUuid))
        assertEquals(personalUuid, preferences.preferredRecordingUuid(ownerKoe))
        assertTrue(candidates(ownerKoe).first().preferred)
        assertEquals(personalUuid, candidates(ownerKoe).first().recordingUuid)
        assertTrue(candidates(ownerNokoru).any { it.recordingUuid == personalUuid })

        // The English pack, its files and its star are untouched.
        assertEquals(enPack, standardPack(language = "en", packageId = "lyricautopsy.en.everyday"))
        assertEquals(listOf(enBeautiful), database.pronunciationPackDao().recordingsForPack(enPack.packUuid))
        assertEquals(enBeautiful.recordingUuid, preferences.preferredRecordingUuid(ownerBeautiful))
        assertTrue(enGenerationDir.isDirectory)
        assertEquals(enHashBefore, PronunciationPackFixtures.sha256(File(rootDir, enBeautiful.relativePath!!)))

        // Restart cleanup reclaims only unreferenced generation files.
        reopenLikeRestart()
        repository.cleanupUnreferencedFiles()
        assertTrue(personalFile.isFile)
        assertEquals(2, database.pronunciationPackDao().countLinksForRecording(personalUuid))
        assertEquals(personalUuid, preferences.preferredRecordingUuid(ownerKoe))
        assertEquals(jaNokoru.recordingUuid, preferences.preferredRecordingUuid(ownerNokoru))
        assertTrue(jaPack.generation != jaAfter.generation)
        assertFalse(packGenerationDir("ja", jaPack.generation!!).exists())
        assertEquals(enBeautiful.recordingUuid, preferences.preferredRecordingUuid(ownerBeautiful))
        assertTrue(enGenerationDir.isDirectory)
        assertEquals(enHashBefore, PronunciationPackFixtures.sha256(File(rootDir, enBeautiful.relativePath!!)))
        assertEquals(
            PronunciationPackFixtures.sha256(wav260),
            PronunciationPackFixtures.sha256(candidates(ownerNokoru).first().file),
        )
        assertEquals(
            PronunciationPackFixtures.sha256(wav300),
            PronunciationPackFixtures.sha256(candidates(ownerKoe).first().file),
        )
    }
}
