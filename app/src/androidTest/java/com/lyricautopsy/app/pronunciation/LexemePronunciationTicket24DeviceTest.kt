package com.lyricautopsy.app.pronunciation

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationTargetEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.migration.DefaultMigrationImportService
import com.lyricautopsy.app.migration.InMemoryMigrationImportAudioStore
import com.lyricautopsy.app.migration.MIGRATION_PACKAGE_SCHEMA_VERSION
import com.lyricautopsy.app.migration.MigrationAppIdentity
import com.lyricautopsy.app.migration.MigrationAudioExportSource
import com.lyricautopsy.app.migration.MigrationAudioPackager
import com.lyricautopsy.app.migration.MigrationAudioReader
import com.lyricautopsy.app.migration.MigrationChecksums
import com.lyricautopsy.app.migration.MigrationDataSummary
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportPrepared
import com.lyricautopsy.app.migration.MigrationImportRead
import com.lyricautopsy.app.migration.MigrationManifestCodec
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.migration.MigrationPackage
import com.lyricautopsy.app.migration.MigrationPackageAssembly
import com.lyricautopsy.app.migration.MigrationPackageAssembler
import com.lyricautopsy.app.migration.MigrationPackageAssemblyResult
import com.lyricautopsy.app.migration.MigrationPackageEncode
import com.lyricautopsy.app.migration.MigrationPackageVerification
import com.lyricautopsy.app.migration.MigrationPackageVerifier
import com.lyricautopsy.app.migration.MigrationPronunciationTargets
import com.lyricautopsy.app.migration.MigrationSections
import com.lyricautopsy.app.migration.RoomMigrationAudioExportSource
import com.lyricautopsy.app.migration.RoomMigrationGrammarExportSource
import com.lyricautopsy.app.migration.RoomMigrationLexemeExportSource
import com.lyricautopsy.app.migration.RoomMigrationPracticeClipExportSource
import com.lyricautopsy.app.migration.RoomMigrationPronunciationTargetExportSource
import com.lyricautopsy.app.migration.RoomMigrationReviewExportSource
import com.lyricautopsy.app.migration.RoomMigrationTrackExportSource
import com.lyricautopsy.app.migration.RoomMigrationUserContentExportSource
import com.lyricautopsy.app.migration.RoomMigrationVocabularyExportSource
import com.lyricautopsy.app.study.StudyPreference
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

/** Ticket 24: real Room flag/note persistence, owner isolation and v4 backup restore. */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket24DeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbNames = mutableListOf<String>()
    private val openDbs = mutableListOf<LyricAutopsyDatabase>()
    private lateinit var rootDir: File

    @Before
    fun setUp() {
        rootDir = File(context.cacheDir, "ticket24-flag-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        openDbs.asReversed().forEach { runCatching { it.close() } }
        openDbs.clear()
        dbNames.forEach { deleteDb(it) }
        rootDir.deleteRecursively()
    }

    private fun openDb(name: String): LyricAutopsyDatabase {
        val db = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
        openDbs += db
        return db
    }

    private fun newDbName(label: String): String =
        "ticket24-$label-${System.nanoTime()}.db".also { dbNames += it }

    private fun deleteDb(name: String) {
        context.deleteDatabase(name)
        val path = context.getDatabasePath(name)
        listOf("", "-wal", "-shm", "-journal").forEach { File(path.path + it).delete() }
    }

    private fun flags(db: LyricAutopsyDatabase) = RoomPronunciationFlagRepository(
        database = db,
        pronunciationDao = db.pronunciationPackDao(),
        lexemeDao = db.lexemeDao(),
    )

    @Test
    fun flagAndNoteStayIndependentOfPeerReadingPlaybackCorrectionAndScheduleAndSurviveReopen() =
        runBlocking {
            val name = newDbName("isolation")
            var db = openDb(name)
            val aId = seedLexeme(db, "uuid-a", "生", "なま", "生的", default = 1)
            val bId = seedLexeme(db, "uuid-b", "生", "せい", "学生", default = null)
            db.migrationImportDao().upsertStudyPreferenceRow(aId, StudyPreference.FORCE.storageKey)
            db.reviewStateDao().upsertState(
                ReviewStateEntity(aId, "GOOD", 100L, 9_999_999L, 7, 100L),
            )
            // Pre-existing personal target with a starred link on A only.
            val targetA = db.pronunciationPackDao().ensureTargetForOwner(
                LexemePronunciationOwner(aId, "ja", "生", "なま"),
                "生",
            )
            val beforeLexemeA = db.lexemeDao().lexemeById(aId)
            val beforeReviewA = db.reviewStateDao().stateFor(aId)
            val repo = flags(db)
            val ownerA = LexemePronunciationOwner(aId, "ja", "生", "なま")
            val ownerB = LexemePronunciationOwner(bId, "ja", "生", "せい")

            // Default state emits without creating a row.
            assertEquals(PronunciationFlagState(), repo.observeFlag(ownerA).first())
            assertEquals(1, db.pronunciationPackDao().targetCount())

            assertEquals(
                PreferenceMutationResult.Updated,
                repo.saveFlagAndNote(ownerA, "生", flagged = true, readingNote = "nama 不要读成 sei"),
            )
            assertEquals(
                PronunciationFlagState(true, "nama 不要读成 sei"),
                repo.observeFlag(ownerA).first(),
            )
            assertEquals(PronunciationFlagState(), repo.observeFlag(ownerB).first())
            assertNull(db.pronunciationPackDao().targetIdForLexeme(bId))
            assertEquals(beforeLexemeA, db.lexemeDao().lexemeById(aId))
            assertEquals(beforeReviewA, db.reviewStateDao().stateFor(aId))
            assertEquals(
                listOf(StudyPreference.FORCE.storageKey),
                db.migrationImportDao().localStudyPreferences().map { it.preference },
            )

            // Clear flag keeps note; Flow list drops owner A immediately while note row remains.
            repo.saveFlagAndNote(ownerA, "生", flagged = false, readingNote = "nama 不要读成 sei")
            assertTrue(repo.observeFlaggedTargets().first().isEmpty())
            assertEquals(
                PronunciationFlagState(false, "nama 不要读成 sei"),
                repo.observeFlag(ownerA).first(),
            )
            // Blank note saves as null; unflagging an untouched owner creates nothing.
            repo.saveFlagAndNote(ownerB, "生", flagged = false, readingNote = "   ")
            assertNull(db.pronunciationPackDao().targetIdForLexeme(bId))

            // Re-flag and reopen file-backed database.
            repo.saveFlagAndNote(ownerA, "生", flagged = true, readingNote = "nama")
            db.close()
            db = openDb(name)
            val reopenedRepo = flags(db)
            assertEquals(PronunciationFlagState(true, "nama"), reopenedRepo.observeFlag(ownerA).first())
            val flagged = reopenedRepo.observeFlaggedTargets().first()
            assertEquals(listOf(aId), flagged.mapNotNull { it.lexemeId })
            assertTrue(db.migrationImportDao().recognitionDefaultViolations().isEmpty())
            assertEquals(aId, reopenedRepo.observeFlaggedTargets().first().single().lexemeId)
            assertNotNull(targetA)
        }

    @Test
    fun dictionaryOnlyFlagKeepsTargetWithoutLexemeEnrollmentOrReviewState() = runBlocking {
        val db = openDb(newDbName("dict"))
        seedLexeme(db, "uuid-peer", "生", "なま", "生的", default = 1)
        val lexemesBefore = db.lexemeDao().lexemes()
        val repo = flags(db)
        val dictOwner = LexemePronunciationOwner(0L, "ja", "残る", "のこる")

        assertEquals(
            PreferenceMutationResult.Updated,
            repo.saveFlagAndNote(dictOwner, "残る", flagged = true, readingNote = "nokoru"),
        )
        val targets = db.pronunciationPackDao().allTargets()
        assertEquals(1, targets.size)
        val row = targets.single()
        assertNull(row.lexemeId)
        assertEquals("BUILTIN", row.dictionarySource)
        assertEquals("残る", row.normalizedForm)
        assertEquals("残る", row.displayForm)
        assertTrue(row.flagged)
        assertEquals("nokoru", row.readingNote)
        assertEquals(lexemesBefore, db.lexemeDao().lexemes())
        assertTrue(db.reviewStateDao().states().isEmpty())
        assertTrue(db.migrationImportDao().localStudyPreferences().isEmpty())
        assertTrue(db.migrationImportDao().recognitionDefaultViolations().isEmpty())
        assertEquals(
            listOf<String?>(null),
            repo.observeFlaggedTargets().first().map { it.lexemeId },
        )
    }

    @Test
    fun mergeRemapsByExternalUuidKeepsUnmentionedLocalFlagAndAbsentSectionPreservesLocal() =
        runBlocking {
            val src = openDb(newDbName("merge-src"))
            val srcA = seedLexeme(src, "uuid-a", "生", "なま", "生的", default = 1)
            val srcB = seedLexeme(src, "uuid-b", "生", "せい", "学生", default = null)
            val srcFlags = flags(src)
            srcFlags.saveFlagAndNote(
                LexemePronunciationOwner(srcA, "ja", "生", "なま"), "生", true, "nama",
            )
            srcFlags.saveFlagAndNote(
                LexemePronunciationOwner(0L, "ja", "残る", "のこる"), "残る", true, "nokoru",
            )
            val assembly = assemble(src)
            assertEquals(
                2,
                assembly.packageValue.manifest.dataSummary.pronunciationTargets,
            )
            val packageBytes = assembly.packageText.toByteArray(Charsets.UTF_8)
            src.close()

            val target = openDb(newDbName("merge-dst"))
            // Seed same UUIDs at deliberately different local row IDs (77, 88).
            val dstA = seedLexeme(target, "uuid-a", "生", "なま", "本地生", default = 1, explicitId = 77)
            val dstB = seedLexeme(target, "uuid-b", "生", "せい", "本地学生", default = null, explicitId = 88)
            assertTrue(dstA == 77L && dstB == 88L)
            // Local-only flag/note on owner B (unmentioned in backup) and star-only target on A.
            val bTargetId = target.pronunciationPackDao().insertTarget(
                PronunciationTargetEntity(
                    lexemeId = dstB, dictionarySource = null, language = "ja",
                    normalizedForm = "生", displayForm = "生", flagged = true, readingNote = "本机B备注",
                ),
            )
            val aStarTargetId = target.pronunciationPackDao().insertTarget(
                PronunciationTargetEntity(
                    lexemeId = dstA, dictionarySource = null, language = "ja",
                    normalizedForm = "生", displayForm = "生", flagged = false, readingNote = null,
                ),
            )
            val service = service(target)
            val read = service.preview { ByteArrayInputStream(packageBytes) } as MigrationImportRead.Ready
            assertFalse(read.preview.isBlocked)
            service.confirm(
                MigrationImportPrepared(read) { ByteArrayInputStream(packageBytes) },
                MigrationImportMode.MERGE,
            )

            val targetFlags = flags(target)
            assertEquals(
                PronunciationFlagState(true, "nama"),
                targetFlags.observeFlag(LexemePronunciationOwner(dstA, "ja", "生", "なま")).first(),
            )
            assertEquals(
                PronunciationFlagState(true, "本机B备注"),
                targetFlags.observeFlag(LexemePronunciationOwner(dstB, "ja", "生", "せい")).first(),
            )
            assertEquals(
                PronunciationFlagState(true, "nokoru"),
                targetFlags.observeFlag(LexemePronunciationOwner(0L, "ja", "残る", "のこる")).first(),
            )
            assertEquals(aStarTargetId, target.pronunciationPackDao().targetIdForLexeme(dstA))
            assertEquals(bTargetId, target.pronunciationPackDao().targetIdForLexeme(dstB))
            assertEquals(3, target.pronunciationPackDao().allTargets().size)
            assertTrue(target.migrationImportDao().recognitionDefaultViolations().isEmpty())

            // Invalid packages are rejected before writes and leave DB unchanged.
            val targetsBeforeInvalid = target.pronunciationPackDao().allTargets()
            val lexemesBeforeInvalid = target.lexemeDao().lexemes()
            val badPackages = listOf(
                modifiedPackage(assembly.packageValue) {
                    put(
                        MigrationSections.PRONUNCIATION_TARGETS,
                        assembly.packageValue.sections.getValue(MigrationSections.PRONUNCIATION_TARGETS)
                            .replace("\"flagged\":1", "\"flagged\":2"),
                    )
                },
                modifiedPackage(assembly.packageValue) {
                    put(
                        MigrationSections.PRONUNCIATION_TARGETS,
                        """[{"lexemeExternalUuid":"missing-uuid","dictionarySource":null,"language":"ja","normalizedForm":"生","displayForm":"生","flagged":1,"readingNote":null}]""",
                    )
                },
                modifiedPackage(assembly.packageValue) {
                    put(
                        MigrationSections.PRONUNCIATION_TARGETS,
                        """[{"lexemeExternalUuid":"uuid-a","dictionarySource":null,"language":"ja","normalizedForm":"生","displayForm":"生","flagged":1,"readingNote":null},{"lexemeExternalUuid":"uuid-a","dictionarySource":null,"language":"ja","normalizedForm":"生","displayForm":"生","flagged":1,"readingNote":"dup"}]""",
                    )
                },
            )
            for (badBytes in badPackages) {
                val rejected = service.preview { ByteArrayInputStream(badBytes) }
                assertTrue("expected rejection, got $rejected", rejected is MigrationImportRead.Rejected)
                assertTrue(
                    (rejected as MigrationImportRead.Rejected).reason.contains("pronunciationTargets"),
                )
            }
            assertEquals(targetsBeforeInvalid, target.pronunciationPackDao().allTargets())
            assertEquals(lexemesBeforeInvalid, target.lexemeDao().lexemes())

            // Partial v4 package without pronunciationTargets preserves local flags on MERGE.
            val partialSections = LinkedHashMap(assembly.packageValue.sections)
            partialSections.remove(MigrationSections.PRONUNCIATION_TARGETS)
            val partialBytes = packageWithSections(assembly.packageValue, partialSections)
            val partialRead = service.preview { ByteArrayInputStream(partialBytes) } as MigrationImportRead.Ready
            service.confirm(
                MigrationImportPrepared(partialRead) { ByteArrayInputStream(partialBytes) },
                MigrationImportMode.MERGE,
            )
            assertEquals(targetsBeforeInvalid, target.pronunciationPackDao().allTargets())
        }

    @Test
    fun replaceAndRepeatedMergeRoundTripPreserveExactOwnersUnflaggedNoteAndIdempotency() = runBlocking {
        val src = openDb(newDbName("round-src"))
        val aId = seedLexeme(src, "uuid-a", "生", "なま", "生的", default = 1)
        val bId = seedLexeme(src, "uuid-b", "生", "せい", "学生", default = null)
        val twinId = seedLexeme(src, "uuid-twin", "生", "なま", "同名孪生", default = null)
        val repo = flags(src)
        val ownerA = LexemePronunciationOwner(aId, "ja", "生", "なま")
        val ownerB = LexemePronunciationOwner(bId, "ja", "生", "せい")
        repo.saveFlagAndNote(ownerA, "生", flagged = true, readingNote = "nama")
        // Unflagged peer B retains its note after clearing its flag.
        repo.saveFlagAndNote(ownerB, "生", flagged = true, readingNote = "sei note")
        repo.saveFlagAndNote(ownerB, "生", flagged = false, readingNote = "sei note")
        repo.saveFlagAndNote(
            LexemePronunciationOwner(0L, "ja", "残る", "のこる"), "残る", true, null,
        )
        val bytes = assemble(src).packageText.toByteArray(Charsets.UTF_8)
        src.close()

        val dst = openDb(newDbName("round-dst"))
        // Force remapped local ids (50, 60, 70).
        val da = seedLexeme(dst, "uuid-a", "生", "なま", "生的", default = 1, explicitId = 50)
        val dbB = seedLexeme(dst, "uuid-b", "生", "せい", "学生", default = null, explicitId = 60)
        val dt = seedLexeme(dst, "uuid-twin", "生", "なま", "同名孪生", default = null, explicitId = 70)
        val service = service(dst)

        suspend fun assertSourceOwners(expectedTargetCount: Int) {
            val dstFlags = flags(dst)
            assertEquals(PronunciationFlagState(true, "nama"), dstFlags.observeFlag(LexemePronunciationOwner(da, "ja", "生", "なま")).first())
            assertEquals(PronunciationFlagState(false, "sei note"), dstFlags.observeFlag(LexemePronunciationOwner(dbB, "ja", "生", "せい")).first())
            assertEquals(PronunciationFlagState(true, null), dstFlags.observeFlag(LexemePronunciationOwner(0L, "ja", "残る", "のこる")).first())
            assertEquals(PronunciationFlagState(false, null), dstFlags.observeFlag(LexemePronunciationOwner(dt, "ja", "生", "なま")).first())
            assertTrue(dst.migrationImportDao().recognitionDefaultViolations().isEmpty())
            assertEquals(expectedTargetCount, dst.pronunciationPackDao().allTargets().size)
        }

        val first = service.preview { ByteArrayInputStream(bytes) } as MigrationImportRead.Ready
        service.confirm(MigrationImportPrepared(first) { ByteArrayInputStream(bytes) }, MigrationImportMode.MERGE)
        assertSourceOwners(expectedTargetCount = 3)
        // Repeat merge twice: counts and owners stay stable.
        for (i in 1..2) {
            val again = service.preview { ByteArrayInputStream(bytes) } as MigrationImportRead.Ready
            service.confirm(MigrationImportPrepared(again) { ByteArrayInputStream(bytes) }, MigrationImportMode.MERGE)
            assertSourceOwners(expectedTargetCount = 3)
        }

        // Mutate local state (flag twin, wipe peer B note) then REPLACE restores exact backup state.
        val dstFlags = flags(dst)
        dstFlags.saveFlagAndNote(LexemePronunciationOwner(dt, "ja", "生", "なま"), "生", true, "不该留下的标记")
        dstFlags.saveFlagAndNote(LexemePronunciationOwner(dbB, "ja", "生", "せい"), "生", false, null)
        val replaceRead = service.preview { ByteArrayInputStream(bytes) } as MigrationImportRead.Ready
        assertFalse(replaceRead.preview.isBlocked)
        service.confirm(MigrationImportPrepared(replaceRead) { ByteArrayInputStream(bytes) }, MigrationImportMode.REPLACE)
        assertSourceOwners(expectedTargetCount = 4)
        // Twin target row still exists (from mutation) but is unflagged with null note; peer B note restored.
        assertEquals(
            PronunciationFlagState(false, null),
            dstFlags.observeFlag(LexemePronunciationOwner(dt, "ja", "生", "なま")).first(),
        )
        // Repeat REPLACE idempotent.
        val replaceAgain = service.preview { ByteArrayInputStream(bytes) } as MigrationImportRead.Ready
        service.confirm(MigrationImportPrepared(replaceAgain) { ByteArrayInputStream(bytes) }, MigrationImportMode.REPLACE)
        assertEquals(
            4,
            dst.pronunciationPackDao().allTargets().size,
        )
    }

    private suspend fun seedLexeme(
        db: LyricAutopsyDatabase,
        uuid: String,
        form: String,
        reading: String,
        meaning: String,
        default: Int?,
        explicitId: Long = 0L,
    ): Long = db.lexemeDao().insertLexeme(
        LexemeEntity(
            lexemeId = explicitId,
            externalUuid = uuid,
            language = "ja",
            normalizedForm = form,
            displayForm = form,
            partOfSpeech = "noun",
            ipa = null,
            reading = reading,
            baseMeaning = meaning,
            meaningSource = "DICTIONARY",
            createdAt = 1L,
            learnerCreated = true,
            recallCue = null,
            recognitionDefault = default,
        ),
    )

    private suspend fun assemble(db: LyricAutopsyDatabase): MigrationPackageAssembly {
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
            appIdentity = MigrationAppIdentity("ticket24-test", 24L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(db.migrationPracticeClipExportDao()),
            vocabulary = RoomMigrationVocabularyExportSource(db.migrationVocabularyExportDao()),
            pronunciationTargets = RoomMigrationPronunciationTargetExportSource(db.pronunciationPackDao()),
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries = true)
        return (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("export rejected: $result")).assembly
    }

    private fun service(db: LyricAutopsyDatabase) = DefaultMigrationImportService(
        db.migrationImportDao(),
        InMemoryMigrationImportAudioStore(),
    )

    private fun packageWithSections(
        original: MigrationPackage,
        sections: Map<String, String>,
    ): ByteArray {
        val ordered = linkedMapOf<String, String>()
        MigrationSections.ALL.forEach { name -> sections[name]?.let { ordered[name] = it } }
        val summary = MigrationDataSummary.fromSections(ordered, original.manifest.schemaVersion)!!
        val rebuilt = MigrationPackage(
            manifest = original.manifest.copy(
                checksums = MigrationChecksums.compute(ordered),
                dataSummary = summary,
            ),
            sections = ordered,
        )
        val encoded = MigrationManifestCodec.encode(rebuilt) as MigrationPackageEncode.Valid
        assertTrue(MigrationPackageVerifier.verify(encoded.text) is MigrationPackageVerification.Verified)
        return encoded.text.toByteArray(Charsets.UTF_8)
    }

    private fun modifiedPackage(
        original: MigrationPackage,
        edit: MutableMap<String, String>.() -> Unit,
    ): ByteArray {
        val map = LinkedHashMap(original.sections).apply(edit)
        return packageWithSections(original, map)
    }

}
