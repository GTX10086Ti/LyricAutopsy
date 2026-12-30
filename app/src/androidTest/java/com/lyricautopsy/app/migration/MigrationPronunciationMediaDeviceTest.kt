package com.lyricautopsy.app.migration

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PendingPronunciationEntity
import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.PronunciationTargetEntity
import com.lyricautopsy.app.library.LineKey
import com.lyricautopsy.app.pronunciation.AndroidPronunciationAudioProbe
import com.lyricautopsy.app.pronunciation.AndroidPronunciationPackEnvironment
import com.lyricautopsy.app.pronunciation.LexemePronunciationPlayerListener
import com.lyricautopsy.app.pronunciation.MediaPlayerLexemePronunciationPlayer
import com.lyricautopsy.app.pronunciation.PronunciationAudioProbeResult
import com.lyricautopsy.app.pronunciation.PronunciationPackEnvironment
import com.lyricautopsy.app.pronunciation.PronunciationPackFixtures
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 28 — real Room databases and private managed files on device.
 *
 * Covers shared personal media deduplication, omission of personal bytes,
 * opt-in packs, restore onto a different installation with different local
 * ids, actual offline decoding/playback, missing-media guidance, preference
 * preservation, repeated restores and single-attachment replacement.
 */
@RunWith(AndroidJUnit4::class)
class MigrationPronunciationMediaDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cleanups = mutableListOf<() -> Unit>()

    @After
    fun cleanUp() {
        cleanups.asReversed().forEach { runCatching(it) }
        cleanups.clear()
    }

    @Test
    fun exportIncludesSharedPersonalOnceByDefaultAndExcludesPackBytesAndBundledMedia() = runBlocking {
        val suffix = System.nanoTime()
        val dbName = "pr-export-default-$suffix.db"
        val root = managedRoot("pr-export-default-$suffix")
        val database = openDatabase(dbName)
        val environment = environment(root)
        seedLibrary(database, root)
        val audio = bytesFor(REC_SHARED)
        assertFalse(audio.isEmpty())

        val zip = exportZip(database, environment, MigrationPronunciationExportOptions())
        val verified = MigrationPackageVerifier.verify { ByteArrayInputStream(zip) }
            as? MigrationPackageVerification.Verified
            ?: throw AssertionError("default backup did not verify")
        val sections = verified.packageValue.sections
        val recordings = MigrationPronunciationRecordings.decodeSection(
            sections.getValue(MigrationSections.PRONUNCIATION_RECORDINGS),
        )
        val links = MigrationPronunciationLinks.decodeSection(
            sections.getValue(MigrationSections.PRONUNCIATION_LINKS),
        )
        val packs = MigrationPronunciationPacks.decodeSection(
            sections.getValue(MigrationSections.PRONUNCIATION_PACKS),
        )
        assertEquals(2, packs.size)
        assertEquals(4, recordings.size)
        assertEquals(6, links.size)
        assertEquals(1, recordings.count { it.recordingUuid == REC_SHARED })
        assertEquals(3, verified.packageValue.manifest.dataSummary.pronunciationTargets)
        assertEquals(6, verified.packageValue.manifest.dataSummary.pronunciationLinks)
        assertEquals(2, verified.packageValue.manifest.dataSummary.pendingPronunciations)
        assertEquals(0, verified.packageValue.manifest.dataSummary.dictionaryPackageReceipts)

        val pronunciationEntries = verified.audioEntries.filter {
            it.entryName.startsWith(MigrationPronunciationMedia.ENTRY_DIRECTORY)
        }
        assertEquals(listOf("pronunciation/$REC_SHARED.wav"), pronunciationEntries.map { it.entryName })
        assertTrue(verified.audioEntries.none { it.entryName.startsWith("audio/") })
        assertTrue(verified.audioEntries.none { it.entryName.contains("packs/") })
        assertEquals(sha(audio), pronunciationEntries.single().sha256)
        assertTrue(sections.values.none { it.contains("personal/$REC_SHARED") || it.contains("packs/ja/") })
        assertTrue(sections.values.none { it.contains("BUILTIN_ASSET") })
        assertCancellation(database, environment)
    }

    @Test
    fun personalBytesAndPackBytesAreIndependentOptions() = runBlocking {
        val suffix = System.nanoTime()
        val database = openDatabase("pr-export-options-$suffix.db")
        val root = managedRoot("pr-export-options-$suffix")
        val environment = environment(root)
        seedLibrary(database, root)

        val noPersonal = exportZip(
            database,
            environment,
            MigrationPronunciationExportOptions(
                includePersonalMediaBytes = false,
                includePackMediaBytes = true,
            ),
        )
        val verified = MigrationPackageVerifier.verify { ByteArrayInputStream(noPersonal) }
            as MigrationPackageVerification.Verified
        val names = verified.audioEntries.map { it.entryName }
        assertFalse(names.contains("pronunciation/$REC_SHARED.wav"))
        assertTrue(names.contains("pronunciation/$REC_PACK_A.wav"))
        assertTrue(names.contains("pronunciation/$REC_PACK_B.wav"))
        val recordings = MigrationPronunciationRecordings.decodeSection(
            verified.packageValue.sections.getValue(MigrationSections.PRONUNCIATION_RECORDINGS),
        )
        assertEquals(2, recordings.count { !it.mediaIncluded })
        assertEquals(2, recordings.count { it.mediaIncluded })
        // Metadata and preferences still travel when bytes are omitted.
        assertEquals(6, MigrationPronunciationLinks.decodeSection(
            verified.packageValue.sections.getValue(MigrationSections.PRONUNCIATION_LINKS),
        ).size)
    }

    @Test
    fun restoreOntoDifferentInstallationResolvesLocalIdsAndPlaysRestoredAudio() = runBlocking {
        val suffix = System.nanoTime()
        val source = openDatabase("pr-restore-source-$suffix.db")
        val sourceRoot = managedRoot("pr-restore-source-$suffix")
        val sourceEnvironment = environment(sourceRoot)
        seedLibrary(source, sourceRoot)
        val zip = exportZip(source, sourceEnvironment, MigrationPronunciationExportOptions())

        val target = openDatabase("pr-restore-target-$suffix.db")
        val targetRoot = managedRoot("pr-restore-target-$suffix")
        // Give the receiving installation different local integer ids.
        target.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "foreign-lexeme-$suffix",
                language = "en",
                normalizedForm = "foreign",
                displayForm = "foreign",
                partOfSpeech = "noun",
                ipa = null,
                reading = null,
                baseMeaning = "other",
                meaningSource = "DICTIONARY",
                createdAt = 1L,
                learnerCreated = false,
                recallCue = null,
                recognitionDefault = 1,
            ),
        )
        val service = importService(target, targetRoot)
        val read = service.preview { ByteArrayInputStream(zip) } as? MigrationImportRead.Ready
            ?: throw AssertionError("restore preview rejected")
        assertFalse(read.preview.isBlocked)
        assertEquals(2, read.preview.pronunciationMedia.personalRecordings)
        assertEquals(2, read.preview.pronunciationMedia.packCount)
        assertEquals(2, read.preview.pronunciationMedia.packRecordings)
        assertTrue(read.preview.pronunciationMedia.hasMissingMedia)
        assertTrue(read.preview.pronunciationMedia.reimportGuidance().contains("发音库"))
        assertTrue(read.preview.pronunciationMedia.reimportGuidance().contains("个人发音文件"))
        assertEquals(1, read.preview.pronunciationMedia.missingPersonalMedia)
        assertEquals(2, read.preview.pronunciationMedia.missingPackMedia)

        service.confirm(MigrationImportPrepared(read) { ByteArrayInputStream(zip) }, MigrationImportMode.MERGE)
        val dao = target.migrationImportDao()
        val lexemeA = dao.lexemeIdFor(LEXEME_A) ?: throw AssertionError("lexeme A missing")
        val lexemeB = dao.lexemeIdFor(LEXEME_B) ?: throw AssertionError("lexeme B missing")
        assertTrue(lexemeA != lexemeB)
        val packDao = target.pronunciationPackDao()
        val shared = packDao.recordingByUuid(REC_SHARED) ?: throw AssertionError("shared recording missing")
        assertNotNull(shared.relativePath)
        val restoredFile = File(targetRoot, shared.relativePath!!)
        assertTrue(restoredFile.isFile)
        assertEquals(sha(bytesFor(REC_SHARED)), sha(restoredFile.readBytes()))
        assertEquals(
            PronunciationAudioProbeResult.Playable(200L),
            AndroidPronunciationAudioProbe().probe(restoredFile),
        )
        assertPlayableOffline(restoredFile)

        val targetA = targetForLexeme(packDao, lexemeA)
        val targetB = targetForLexeme(packDao, lexemeB)
        assertEquals("甲备注", targetA.readingNote)
        assertTrue(targetA.flagged)
        assertEquals("乙备注", targetB.readingNote)
        val sharedAttachment = packDao.personalAttachmentsForTarget(targetA.id)
            .first { it.customLabel == "词条甲" }
        assertEquals("我的朗读", sharedAttachment.label)
        val linksA = packDao.linksForTarget(targetA.id)
        assertEquals(4, linksA.size)
        assertEquals(1, linksA.count { it.preferred == 1 })
        assertEquals(1, packDao.linksForTarget(targetB.id).size)
        assertEquals(0, dao.countInvalidPreferredZeroLinks())
        assertEquals(0, packDao.countOrphanAutoStars(targetA.id))
        assertTrue(dao.recognitionDefaultViolations().isEmpty())

        // Re-export and restore again: stable counts, independent histories.
        val reExport = exportZip(target, environment(targetRoot), MigrationPronunciationExportOptions())
        val reRead = service.preview { ByteArrayInputStream(reExport) } as MigrationImportRead.Ready
        assertFalse(reRead.preview.isBlocked)
        service.confirm(MigrationImportPrepared(reRead) { ByteArrayInputStream(reExport) }, MigrationImportMode.MERGE)
        assertEquals(4, packDao.allRecordingsForExport().size)
        assertEquals(2, packDao.allPacksForExport().size)
        assertEquals(6, packDao.allLinksForExport().size)
    }

    @Test
    fun restoreWithoutPacksAndWithoutPersonalBytesRetainsPreferencesAndRecoversOnReimport() = runBlocking {
        val suffix = System.nanoTime()
        val source = openDatabase("pr-stage-source-$suffix.db")
        val sourceRoot = managedRoot("pr-stage-source-$suffix")
        val sourceEnvironment = environment(sourceRoot)
        seedLibrary(source, sourceRoot)

        // Stage 1: personal bytes omitted, pack bytes included.
        val withoutPersonal = exportZip(
            source,
            sourceEnvironment,
            MigrationPronunciationExportOptions(false, true),
        )
        val target = openDatabase("pr-stage-target-$suffix.db")
        val targetRoot = managedRoot("pr-stage-target-$suffix")
        // A local-only personal file must survive MERGE untouched.
        val localUuid = "local-only-$suffix"
        val localBytes = bytesFor("local-only")
        val localRelative = "personal/$localUuid.wav"
        writeManaged(targetRoot, localRelative, localBytes)
        val localPackDao = target.pronunciationPackDao()
        localPackDao.insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = localUuid,
                    packUuid = null,
                    sourceId = null,
                    normalizedForm = "残る",
                    readingKey = "のこる",
                    label = "本机原有录音",
                    sourceOrder = 0,
                    contentSha256 = sha(localBytes),
                    byteSize = localBytes.size.toLong(),
                    durationMs = 200L,
                    relativePath = localRelative,
                ),
            ),
        )
        val service = importService(target, targetRoot)
        val first = service.preview { ByteArrayInputStream(withoutPersonal) } as MigrationImportRead.Ready
        assertTrue(first.preview.pronunciationMedia.reimportGuidance().contains("管理发音"))
        assertFalse(first.preview.pronunciationMedia.reimportGuidance().contains("发音库"))
        service.confirm(
            MigrationImportPrepared(first) { ByteArrayInputStream(withoutPersonal) },
            MigrationImportMode.MERGE,
        )
        assertNull(localPackDao.recordingByUuid(REC_SHARED)?.relativePath)
        assertTrue(File(targetRoot, localRelative).isFile)
        assertEquals(sha(localBytes), sha(File(targetRoot, localRelative).readBytes()))
        assertNotNull(localPackDao.recordingByUuid(REC_PACK_A)?.relativePath)
        val lexemeA = target.migrationImportDao().lexemeIdFor(LEXEME_A)!!
        val linksFirst = localPackDao.linksForTarget(
            localPackDao.targetIdForLexeme(lexemeA)!!,
        )
        assertEquals("词条甲", linksFirst.first { it.recordingUuid == REC_SHARED }.customLabel)
        assertEquals(1, linksFirst.count { it.preferred == 1 })

        // Stage 2: pack bytes omitted, personal bytes included.
        val withoutPack = exportZip(
            source,
            sourceEnvironment,
            MigrationPronunciationExportOptions(true, false),
        )
        val second = service.preview { ByteArrayInputStream(withoutPack) } as MigrationImportRead.Ready
        assertTrue(second.preview.pronunciationMedia.reimportGuidance().contains("发音库"))
        service.confirm(
            MigrationImportPrepared(second) { ByteArrayInputStream(withoutPack) },
            MigrationImportMode.MERGE,
        )
        val recoveredPersonal = localPackDao.recordingByUuid(REC_SHARED)!!
        assertNotNull(recoveredPersonal.relativePath)
        assertTrue(File(targetRoot, recoveredPersonal.relativePath!!).isFile)
        assertPlayableOffline(File(targetRoot, recoveredPersonal.relativePath!!))
        // MERGE never discards an existing local file when the backup omits bytes.
        assertNotNull(localPackDao.recordingByUuid(REC_PACK_A)?.relativePath)
        assertPlayableOffline(File(targetRoot, localPackDao.recordingByUuid(REC_PACK_A)!!.relativePath!!))
        assertEquals(1, localPackDao.linksForTarget(localPackDao.targetIdForLexeme(lexemeA)!!)
            .count { it.preferred == 1 })

        // Stage 3: full reimport recovers pack playback too, without invented paths.
        val complete = exportZip(source, sourceEnvironment, MigrationPronunciationExportOptions(true, true))
        val third = service.preview { ByteArrayInputStream(complete) } as MigrationImportRead.Ready
        assertEquals(0, third.preview.pronunciationMedia.missingPackMedia)
        assertEquals(1, third.preview.pronunciationMedia.missingPersonalMedia)
        service.confirm(MigrationImportPrepared(third) { ByteArrayInputStream(complete) }, MigrationImportMode.MERGE)
        val recoveredPack = localPackDao.recordingByUuid(REC_PACK_A)!!
        assertNotNull(recoveredPack.relativePath)
        assertTrue(File(targetRoot, recoveredPack.relativePath!!).isFile)
        assertPlayableOffline(File(targetRoot, recoveredPack.relativePath!!))
        assertEquals(5, localPackDao.allRecordingsForExport().size)
        assertEquals(sha(localBytes), sha(File(targetRoot, localRelative).readBytes()))
        assertTrue(target.migrationImportDao().recognitionDefaultViolations().isEmpty())
    }

    @Test
    fun repeatedRestoreAndSingleAttachmentReplaceKeepStableCountsAndIndependentHistories() = runBlocking {
        val suffix = System.nanoTime()
        val source = openDatabase("pr-repeat-source-$suffix.db")
        val sourceRoot = managedRoot("pr-repeat-source-$suffix")
        val sourceEnvironment = environment(sourceRoot)
        seedLibrary(source, sourceRoot)
        val zip = exportZip(source, sourceEnvironment, MigrationPronunciationExportOptions())
        val target = openDatabase("pr-repeat-target-$suffix.db")
        val targetRoot = managedRoot("pr-repeat-target-$suffix")
        val service = importService(target, targetRoot)

        suspend fun confirm(bytes: ByteArray, mode: MigrationImportMode) {
            val read = service.preview { ByteArrayInputStream(bytes) } as? MigrationImportRead.Ready
                ?: throw AssertionError("preview rejected")
            assertFalse(read.preview.isBlocked)
            service.confirm(MigrationImportPrepared(read) { ByteArrayInputStream(bytes) }, mode)
        }
        confirm(zip, MigrationImportMode.MERGE)
        val countsAfterFirst = mediaCounts(target)
        confirm(zip, MigrationImportMode.MERGE)
        assertEquals(countsAfterFirst, mediaCounts(target))
        confirm(zip, MigrationImportMode.REPLACE)
        assertEquals(countsAfterFirst, mediaCounts(target))

        // Two identical-looking 生 lexemes keep independent flags, notes and links.
        val dao = target.migrationImportDao()
        val packDao = target.pronunciationPackDao()
        val a = dao.lexemeIdFor(LEXEME_A)!!
        val b = dao.lexemeIdFor(LEXEME_B)!!
        val targetA = targetForLexeme(packDao, a)
        val targetB = targetForLexeme(packDao, b)
        assertEquals("甲备注", targetA.readingNote)
        assertEquals("乙备注", targetB.readingNote)
        val sharedPath = File(targetRoot, packDao.recordingByUuid(REC_SHARED)!!.relativePath!!)
        assertPlayableOffline(sharedPath)
        val linkA = packDao.linksForTarget(targetA.id)
        assertEquals(
            3,
            linkA.count { it.recordingUuid == REC_SHARED || it.recordingUuid.startsWith("pr-rec-pack-") },
        )
        assertEquals(1, linkA.count { it.preferred == 1 })

        // Replace only one attachment (new label + star on the pack voice).
        val replacedZip = exportZip(
            source,
            sourceEnvironment,
            MigrationPronunciationExportOptions(),
            transform = { sections ->
                val rows = MigrationPronunciationLinks.decodeSection(
                    sections.getValue(MigrationSections.PRONUNCIATION_LINKS),
                ).map { row ->
                    when {
                        row.lexemeExternalUuid == LEXEME_A && row.recordingUuid == REC_SHARED ->
                            row.copy(preferred = null, customLabel = "已替换标签")
                        row.lexemeExternalUuid == LEXEME_A && row.recordingUuid == REC_PACK_A ->
                            row.copy(preferred = 1)
                        else -> row
                    }
                }
                sections[MigrationSections.PRONUNCIATION_LINKS] =
                    MigrationPronunciationLinks.encodeSection(rows)
            },
        )
        confirm(replacedZip, MigrationImportMode.REPLACE)
        assertEquals(countsAfterFirst, mediaCounts(target))
        val linksAfter = packDao.linksForTarget(targetA.id)
        assertEquals(1, linksAfter.count { it.preferred == 1 })
        assertEquals(
            REC_PACK_A,
            linksAfter.first { it.preferred == 1 }.recordingUuid,
        )
        assertEquals("已替换标签", linksAfter.first { it.recordingUuid == REC_SHARED }.customLabel)
        assertEquals("乙备注", targetForLexeme(packDao, b).readingNote)
        assertTrue(sharedPath.isFile)
        assertPlayableOffline(sharedPath)
        assertEquals(0, dao.countInvalidPreferredZeroLinks())
        assertTrue(dao.recognitionDefaultViolations().isEmpty())
    }

    @Test
    fun corruptPronunciationEntryFailsCleanlyWithoutPartialFilesOrWrites() = runBlocking {
        val suffix = System.nanoTime()
        val source = openDatabase("pr-corrupt-source-$suffix.db")
        val sourceRoot = managedRoot("pr-corrupt-source-$suffix")
        val sourceEnvironment = environment(sourceRoot)
        seedLibrary(source, sourceRoot)
        val valid = exportZip(source, sourceEnvironment, MigrationPronunciationExportOptions())
        val tampered = replaceEntryBytes(valid, "pronunciation/$REC_SHARED.wav", "not-audio".toByteArray())
        val target = openDatabase("pr-corrupt-target-$suffix.db")
        val targetRoot = managedRoot("pr-corrupt-target-$suffix")
        val service = importService(target, targetRoot)
        val verified = MigrationPackageVerifier.verify { ByteArrayInputStream(tampered) }
        assertTrue(verified is MigrationPackageVerification.Rejected)

        val before = mediaCounts(target)
        val read = service.preview { ByteArrayInputStream(valid) } as MigrationImportRead.Ready
        try {
            service.confirm(
                MigrationImportPrepared(read) { ByteArrayInputStream(tampered) },
                MigrationImportMode.MERGE,
            )
            fail("tampered pronunciation media should be rejected")
        } catch (_: Throwable) {
            // expected
        }
        assertEquals(before, mediaCounts(target))
        assertEquals(
            0,
            targetRoot.listFiles()?.count { it.name.startsWith("migration-restore-attempt-") } ?: 0,
        )
    }

    // ---- Fixtures & helpers ----

    private fun importService(
        database: LyricAutopsyDatabase,
        root: File,
    ): DefaultMigrationImportService = DefaultMigrationImportService(
        dao = database.migrationImportDao(),
        audioStore = InMemoryMigrationImportAudioStore(),
        pronunciationMediaStore = FileMigrationPronunciationMediaImportStore(environment(root)),
    )

    private fun environment(root: File): PronunciationPackEnvironment =
        AndroidPronunciationPackEnvironment(context, rootDir = root)

    private fun managedRoot(name: String): File =
        File(context.filesDir, "ticket28-$name").apply {
            deleteRecursively()
            mkdirs()
        }.also { root ->
            cleanups += { root.deleteRecursively() }
        }

    private fun openDatabase(name: String): LyricAutopsyDatabase {
        val db = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
        cleanups += { runCatching { db.close() } }
        cleanups += {
            val path = context.getDatabasePath(name)
            path.delete()
            File(path.path + "-wal").delete()
            File(path.path + "-shm").delete()
            File(path.path + "-journal").delete()
        }
        return db
    }

    private suspend fun seedLibrary(database: LyricAutopsyDatabase, root: File) {
        val trackId = database.trackDao().insertTrack(
            com.lyricautopsy.app.data.TrackEntity(
                externalUuid = TRACK,
                title = "测试歌曲",
                artist = "Fixture",
                durationMs = 30_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "pr-fp-$TRACK",
                createdAt = 1L,
            ),
        )
        database.trackDao().insertLyricLines(
            listOf(
                com.lyricautopsy.app.data.LyricLineEntity(
                    trackId = trackId,
                    versionUuid = TRACK,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = 3_000L,
                    rawLineNumber = 1,
                    rawText = "[00:01.00]生と生",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = "DERIVED",
                    normalizedText = "生と生",
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = "VALID",
                    lineKey = LineKey.of("ja", "生と生", 1),
                    translationText = null,
                    translationRow = null,
                    inlineRangesJson = null,
                ),
            ),
        )
        val lexemeDao = database.lexemeDao()
        val lexemeA = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME_A,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "noun",
                ipa = null,
                reading = "なま",
                baseMeaning = "生的",
                meaningSource = "DICTIONARY",
                createdAt = 10L,
                learnerCreated = true,
                recallCue = "食物相关",
                recognitionDefault = 1,
            ),
        )
        val lexemeB = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = LEXEME_B,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                partOfSpeech = "noun",
                ipa = null,
                reading = "せい",
                baseMeaning = "生命",
                meaningSource = "DICTIONARY",
                createdAt = 20L,
                learnerCreated = false,
                recallCue = "生命相关",
                recognitionDefault = null,
            ),
        )
        val packDao = database.pronunciationPackDao()
        val targetA = packDao.insertTarget(
            PronunciationTargetEntity(
                lexemeId = lexemeA,
                dictionarySource = null,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                flagged = true,
                readingNote = "甲备注",
            ),
        )
        val targetB = packDao.insertTarget(
            PronunciationTargetEntity(
                lexemeId = lexemeB,
                dictionarySource = null,
                language = "ja",
                normalizedForm = "生",
                displayForm = "生",
                flagged = false,
                readingNote = "乙备注",
            ),
        )
        val dictTarget = packDao.insertTarget(
            PronunciationTargetEntity(
                lexemeId = null,
                dictionarySource = "BUILTIN",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                flagged = true,
                readingNote = "のこる",
            ),
        )
        packDao.insertPack(
            PronunciationPackEntity(
                packUuid = PACK_A,
                language = "ja",
                packageId = "ja-core",
                version = "1.0.0",
                displayName = "日语基础包",
                enabled = true,
                priority = 0,
                generation = "gen-a",
            ),
        )
        packDao.insertPack(
            PronunciationPackEntity(
                packUuid = PACK_B,
                language = "ja",
                packageId = null,
                version = "1.1.0",
                displayName = "日语简单包",
                enabled = true,
                priority = 1,
                generation = "gen-b",
            ),
        )
        val shared = rec(REC_SHARED, null, null, "我的朗读", "personal/$REC_SHARED.wav", 440.0)
        val unavailable = rec(REC_UNAVAILABLE, null, null, "待补文件", null, 520.0)
        val packA = rec(REC_PACK_A, PACK_A, "nokoru", "慢速示范", "packs/ja/gen-a/$REC_PACK_A.wav", 660.0)
        val packB = rec(REC_PACK_B, PACK_B, null, "明亮声线", "packs/ja/gen-b/$REC_PACK_B.wav", 880.0)
        packDao.insertRecordings(listOf(shared, unavailable, packA, packB))
        packDao.insertLink(
            PronunciationLinkEntity(targetA, REC_SHARED, "PERSONAL", "词条甲", 0, 1),
        )
        packDao.insertLink(
            PronunciationLinkEntity(targetB, REC_SHARED, "PERSONAL", "词条乙", 2, null),
        )
        packDao.insertLink(
            PronunciationLinkEntity(targetA, REC_UNAVAILABLE, "PERSONAL", null, 1, null),
        )
        packDao.insertLink(
            PronunciationLinkEntity(targetA, REC_PACK_A, "CONFIRMED", null, 3, null),
        )
        packDao.insertLink(
            PronunciationLinkEntity(dictTarget, REC_PACK_A, "AUTO_STAR", null, 0, 1),
        )
        packDao.insertLink(
            PronunciationLinkEntity(targetA, REC_PACK_B, "CONFIRMED", null, 4, null),
        )
        packDao.insertPending(
            PendingPronunciationEntity(
                requestUuid = "pending-a",
                language = "ja",
                selectedText = "生",
                lexemeId = lexemeA,
                trackExternalUuid = TRACK,
                versionUuid = TRACK,
                lineKey = LineKey.of("ja", "生と生", 1),
                contextText = "生と生",
                createdAt = 100L,
            ),
        )
        packDao.insertPending(
            PendingPronunciationEntity(
                requestUuid = "pending-b",
                language = "ja",
                selectedText = "生",
                lexemeId = null,
                trackExternalUuid = null,
                versionUuid = null,
                lineKey = null,
                contextText = null,
                createdAt = 101L,
            ),
        )
        writeManaged(root, shared.relativePath!!, bytesFor(REC_SHARED))
        writeManaged(root, packA.relativePath!!, bytesFor(REC_PACK_A))
        writeManaged(root, packB.relativePath!!, bytesFor(REC_PACK_B))
    }

    private fun rec(
        uuid: String,
        packUuid: String?,
        sourceId: String?,
        label: String,
        relativePath: String?,
        frequency: Double,
    ): PronunciationRecordingEntity {
        val bytes = bytesFor(uuid, frequency)
        return PronunciationRecordingEntity(
            recordingUuid = uuid,
            packUuid = packUuid,
            sourceId = sourceId,
            normalizedForm = "生",
            readingKey = "なま",
            label = label,
            sourceOrder = 0,
            contentSha256 = sha(bytes),
            byteSize = bytes.size.toLong(),
            durationMs = 200L,
            relativePath = relativePath,
        )
    }

    private fun bytesFor(uuid: String, frequency: Double = when (uuid) {
        REC_SHARED -> 440.0
        REC_PACK_A -> 660.0
        REC_PACK_B -> 880.0
        REC_UNAVAILABLE -> 520.0
        else -> 330.0
    }): ByteArray = PronunciationPackFixtures.wavBytes(durationMs = 200, frequency = frequency)

    private fun writeManaged(root: File, relativePath: String, bytes: ByteArray) {
        val target = File(root, relativePath)
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { it.write(bytes) }
    }

    private suspend fun exportZip(
        database: LyricAutopsyDatabase,
        environment: PronunciationPackEnvironment,
        options: MigrationPronunciationExportOptions,
        transform: (MutableMap<String, String>) -> Unit = {},
    ): ByteArray {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(database.migrationAudioExportDao()),
            reader = noOpReader(),
        )
        val result = MigrationPackageAssembler(
            tracks = RoomMigrationTrackExportSource(database.migrationTrackExportDao()),
            lexemes = RoomMigrationLexemeExportSource(database.migrationLexemeExportDao()),
            userContent = RoomMigrationUserContentExportSource(database.migrationUserContentExportDao()),
            review = RoomMigrationReviewExportSource(database.migrationReviewExportDao()),
            grammar = RoomMigrationGrammarExportSource(database.migrationGrammarExportDao()),
            audio = packager,
            appIdentity = MigrationAppIdentity("1.14.0-ticket28", 1_140L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(database.migrationPracticeClipExportDao()),
            vocabulary = RoomMigrationVocabularyExportSource(database.migrationVocabularyExportDao()),
            pronunciationTargets = RoomMigrationPronunciationTargetExportSource(database.pronunciationPackDao()),
            pendingPronunciations = RoomMigrationPendingPronunciationExportSource(database.pronunciationPackDao()),
            pronunciationMedia = RoomMigrationPronunciationMediaExportSource(database, environment),
        ).assemble(
            policy = MigrationMediaPolicy.METADATA_ONLY,
            includeDictionaries = true,
            pronunciationOptions = options,
        )
        val assembly = (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("export rejected: $result")).assembly
        val sections = LinkedHashMap(assembly.packageValue.sections)
        transform(sections)
        val text = if (sections == assembly.packageValue.sections) {
            assembly.packageText
        } else {
            val packageValue = assembly.packageValue.copy(
                sections = sections,
                manifest = assembly.packageValue.manifest.copy(
                    checksums = MigrationChecksums.compute(sections),
                ),
            )
            (MigrationManifestCodec.encode(packageValue) as MigrationPackageEncode.Valid).text
        }
        val output = ByteArrayOutputStream()
        if (assembly.audio.included.isEmpty()) {
            output.write(text.toByteArray(Charsets.UTF_8))
        } else {
            val included = assembly.audio.included.map { item ->
                val file = File(item.locator.removePrefix("file://"))
                item.entryName to file.readBytes()
            }
            MigrationPackageContainer.write(output, text, included)
        }
        return output.toByteArray()
    }

    private suspend fun assertCancellation(
        database: LyricAutopsyDatabase,
        environment: PronunciationPackEnvironment,
    ) {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(database.migrationAudioExportDao()),
            reader = noOpReader(),
        )
        try {
            val result = MigrationPackageAssembler(
                tracks = RoomMigrationTrackExportSource(database.migrationTrackExportDao()),
                lexemes = RoomMigrationLexemeExportSource(database.migrationLexemeExportDao()),
                userContent = RoomMigrationUserContentExportSource(database.migrationUserContentExportDao()),
                review = RoomMigrationReviewExportSource(database.migrationReviewExportDao()),
                grammar = RoomMigrationGrammarExportSource(database.migrationGrammarExportDao()),
                audio = packager,
                appIdentity = MigrationAppIdentity("1.14.0-ticket28", 1_140L),
                now = { 1L },
                pronunciationMedia = RoomMigrationPronunciationMediaExportSource(database, environment),
            ).assemble(MigrationMediaPolicy.METADATA_ONLY, isCancelled = { true })
            fail("cancelled export must not return an assembly: $result")
        } catch (_: MigrationExportCancelled) {
            // Cancellation throws before a document exists.
        }
    }

    private fun noOpReader(): MigrationAudioReader = object : MigrationAudioReader {
        override fun displayName(locator: String): String? = null
        override fun byteSize(locator: String): Long? = null
        override fun open(locator: String): java.io.InputStream? = null
    }

    private fun replaceEntryBytes(
        zip: ByteArray,
        entryName: String,
        replacement: ByteArray,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        MigrationPackageContainer.openZip(output, MigrationPackageContainer.readManifest(ByteArrayInputStream(zip)))
            .use { writer ->
                ZipInputStream(ByteArrayInputStream(zip)).use { input ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        if (entry.name == MigrationPackageContainer.MANIFEST_ENTRY) continue
                        writer.writeAudio(
                            entry.name,
                            if (entry.name == entryName) replacement else input.readBytes(),
                        )
                    }
                }
            }
        return output.toByteArray()
    }

    private suspend fun targetForLexeme(
        packDao: com.lyricautopsy.app.data.PronunciationPackDao,
        lexemeId: Long,
    ): PronunciationTargetEntity = packDao.targetById(
        packDao.targetIdForLexeme(lexemeId) ?: throw AssertionError("target missing for $lexemeId"),
    ) ?: throw AssertionError("target entity missing for $lexemeId")

    private suspend fun mediaCounts(database: LyricAutopsyDatabase): List<Int> {
        val dao = database.pronunciationPackDao()
        return listOf(
            dao.allPacksForExport().size,
            dao.allRecordingsForExport().size,
            dao.allLinksForExport().size,
            dao.annotatedTargetsForExport().size,
            dao.allPending().size,
        )
    }

    private fun com.lyricautopsy.app.pronunciation.PersonalPronunciationRow.displayLabelOrNull(): String =
        customLabel ?: label

    private fun assertPlayableOffline(file: File) {
        val ready = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val failure = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val player = MediaPlayerLexemePronunciationPlayer(context)
        player.prepare(file, object : LexemePronunciationPlayerListener {
            override fun onReady() {
                ready.countDown()
                assertTrue(player.arm())
                assertTrue(player.start())
            }

            override fun onCompleted() = completed.countDown()
            override fun onFailed(reason: String) = failure.set(reason)
        })
        try {
            assertTrue("decoder did not accept $file", ready.await(5, TimeUnit.SECONDS))
            assertTrue("playback did not finish: ${failure.get()}", completed.await(5, TimeUnit.SECONDS))
            assertNull("playback failed: ${failure.get()}", failure.get())
        } finally {
            player.stop()
        }
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val TRACK = "pr-track"
        const val LEXEME_A = "pr-lexeme-a"
        const val LEXEME_B = "pr-lexeme-b"
        const val PACK_A = "pr-pack-a"
        const val PACK_B = "pr-pack-b"
        const val REC_SHARED = "pr-rec-shared"
        const val REC_UNAVAILABLE = "pr-rec-unavailable"
        const val REC_PACK_A = "pr-rec-pack-a"
        const val REC_PACK_B = "pr-rec-pack-b"
    }
}
