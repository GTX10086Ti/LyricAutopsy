package com.lyricautopsy.app.pronunciation

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.room.Room
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.PendingPronunciationEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.migration.DefaultMigrationImportService
import com.lyricautopsy.app.migration.InMemoryMigrationImportAudioStore
import com.lyricautopsy.app.migration.MigrationAudioPackager
import com.lyricautopsy.app.migration.MigrationAudioReader
import com.lyricautopsy.app.migration.MigrationDataSummary
import com.lyricautopsy.app.migration.MigrationImportMode
import com.lyricautopsy.app.migration.MigrationImportPrepared
import com.lyricautopsy.app.migration.MigrationImportRead
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.migration.MigrationPackageAssembler
import com.lyricautopsy.app.migration.MigrationPackageAssembly
import com.lyricautopsy.app.migration.MigrationPackageAssemblyResult
import com.lyricautopsy.app.migration.MigrationSections
import com.lyricautopsy.app.migration.MigrationAppIdentity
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
import java.io.ByteArrayInputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 26 · Criteria 1 & 2 at the real Room + backup/restore seams.
 * Verifies UUID independence, zero lexeme/flag side effects, source song
 * deletion + reopen survival, SET_NULL target suggestion and MERGE/REPLACE
 * restore policies including absent/missing optional references.
 */
@RunWith(AndroidJUnit4::class)
class PendingPronunciationRepositoryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbNames = mutableListOf<String>()
    private val openDbs = mutableListOf<LyricAutopsyDatabase>()

    @After
    fun tearDown() {
        openDbs.forEach { runCatching { it.close() } }
        openDbs.clear()
        dbNames.forEach { runCatching { context.deleteDatabase(it) } }
        dbNames.clear()
    }

    private fun openDb(name: String): LyricAutopsyDatabase {
        if (name !in dbNames) dbNames += name
        val db = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
        openDbs += db
        return db
    }

    private suspend fun seedSongAndLexeme(
        db: LyricAutopsyDatabase,
        songUuid: String,
        lexemeUuid: String,
        withOccurrence: Boolean = true,
    ): Triple<Long, String, Long> {
        val trackId = db.trackDao().insertTrack(
            TrackEntity(
                externalUuid = songUuid,
                title = "夕暮れの駅",
                artist = "青葉 航",
                durationMs = 20_000L,
                primaryLanguage = "ja",
                isMixedLanguage = false,
                sourceFingerprint = "fp-$songUuid",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionUuid = requireNotNull(db.trackDao().activeVersionUuidFor(trackId))
        db.trackDao().insertLyricLinesForVersion(
            trackId,
            versionUuid,
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    versionUuid = versionUuid,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = "[00:01]残って 夜",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = "残って 夜",
                    language = "ja",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                    lineKey = "ja|残って 夜|1",
                    translationText = "残留 夜晚",
                    translationRow = 1,
                ),
            ),
        )
        val lexemeId = db.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = lexemeUuid,
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "五段動詞",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 10L,
                learnerCreated = false,
                recognitionDefault = 1,
            ),
        )
        if (withOccurrence) {
            val line = db.lexemeDao().lyricLinesForVersion(trackId, versionUuid).single()
            db.lexemeDao().insertOccurrences(
                listOf(
                    com.lyricautopsy.app.data.OccurrenceEntity(
                        lexemeId = lexemeId,
                        lyricLineId = line.lyricLineId,
                        language = "ja",
                        surface = "残って",
                        utf16Start = 0,
                        utf16End = 3,
                        contextualMeaning = null,
                        provenance = LexemeProvenance.GENERATED.storageKey,
                        createdAt = 11L,
                    ),
                ),
            )
        }
        return Triple(trackId, versionUuid, lexemeId)
    }

    private fun foreignKeyViolations(db: LyricAutopsyDatabase): List<String> =
        db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) + ":" + cursor.getLong(1))
            }
        }

    @Test
    fun repeatedSelectionsHaveDistinctUuidsSurviveSourceDeletionReopenAndSetNullSuggestion() = runBlocking {
        val name = "t26-repo-${System.nanoTime()}.db"
        var db = openDb(name)
        val (trackId, versionUuid, lexemeId) = seedSongAndLexeme(db, "song-del-1", "lex-main")
        val repo = RoomPendingPronunciationRepository(db)
        val flagRepo = RoomPronunciationFlagRepository(db, db.pronunciationPackDao(), db.lexemeDao())
        flagRepo.saveFlagAndNote(
            owner = LexemePronunciationOwner(lexemeId, "ja", "残る", "のこる"),
            displayForm = "残る",
            flagged = true,
            readingNote = "nokoru?",
        )

        val u1 = repo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "残って", trackExternalUuid = "song-del-1",
                versionUuid = versionUuid, lineKey = "ja|残って 夜|1", contextText = "残って 夜",
                createdAt = 5_000L,
            ),
        )
        val u2 = repo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "残って", trackExternalUuid = "song-del-1",
                versionUuid = versionUuid, lineKey = "ja|残って 夜|1", contextText = "残って 夜",
                createdAt = 5_000L, // identical timestamp tie: both retained deterministically
            ),
        )
        val u3 = repo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "残って 夜", trackExternalUuid = "song-del-1",
                versionUuid = versionUuid, lineKey = "ja|残って 夜|1", contextText = "残って 夜",
                createdAt = 6_000L,
            ),
        )
        assertEquals(3, setOf(u1, u2, u3).size)
        assertEquals(3, repo.allPending().size)
        assertEquals(1, db.lexemeDao().lexemes().size)
        assertEquals(1, db.pronunciationPackDao().targetCount())

        // Optional target suggestion without occurrence -> SET_NULL when that lexeme is deleted.
        val suggestionLexeme = db.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "lex-suggestion-only", language = "ja",
                normalizedForm = "夜", displayForm = "夜", partOfSpeech = null, ipa = null,
                reading = "よる", baseMeaning = "夜晚",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey, createdAt = 12L,
                learnerCreated = false, recognitionDefault = 1,
            ),
        )
        val uSuggested = repo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "夜", lexemeId = suggestionLexeme,
                trackExternalUuid = "song-del-1", contextText = "残って 夜", createdAt = 7_000L,
            ),
        )
        db.openHelper.writableDatabase.execSQL("DELETE FROM lexemes WHERE id = ?", arrayOf(suggestionLexeme))
        val afterLexemeDelete = repo.pendingByRequestUuid(uSuggested)
        assertNotNull(afterLexemeDelete)
        assertNull(afterLexemeDelete!!.lexemeId)
        assertEquals("夜", afterLexemeDelete.selectedText)

        // Deleting source song never cascades into pending_pronunciations.
        db.openHelper.writableDatabase.execSQL("DELETE FROM tracks WHERE id = ?", arrayOf(trackId))
        assertTrue(foreignKeyViolations(db).isEmpty())
        val observedLive = repo.observePending().first()
        assertEquals(4, observedLive.size)
        assertTrue(observedLive.all { it.trackExternalUuid == "song-del-1" })
        assertTrue(observedLive.all { it.trackTitle == null })

        // Close and reopen the file-backed database: exact rows, UUIDs and snapshots survive.
        db.close()
        openDbs.remove(db)
        db = openDb(name)
        val reopenedRepo = RoomPendingPronunciationRepository(db)
        val afterReopen = reopenedRepo.allPending()
        assertEquals(4, afterReopen.size)
        val firstRow = reopenedRepo.pendingByRequestUuid(u1)!!
        assertEquals("残って", firstRow.selectedText)
        assertEquals("ja", firstRow.language)
        assertEquals("song-del-1", firstRow.trackExternalUuid)
        assertEquals(versionUuid, firstRow.versionUuid)
        assertEquals("ja|残って 夜|1", firstRow.lineKey)
        assertEquals("残って 夜", firstRow.contextText)
        assertEquals("残って 夜", reopenedRepo.pendingByRequestUuid(u3)!!.selectedText)

        // Independent addressability: deleting u1 by UUID never touches u2 with identical text.
        assertTrue(reopenedRepo.delete(u1))
        assertFalse(reopenedRepo.delete(u1))
        assertNull(reopenedRepo.pendingByRequestUuid(u1))
        assertNotNull(reopenedRepo.pendingByRequestUuid(u2))

        // Flag independence both ways.
        val reopenedFlagRepoForFlag = RoomPronunciationFlagRepository(db, db.pronunciationPackDao(), db.lexemeDao())
        val flagBefore = reopenedFlagRepoForFlag.observeFlag(LexemePronunciationOwner(lexemeId, "ja", "残る", "のこる")).first()
        assertTrue(flagBefore.flagged)
        assertEquals("nokoru?", flagBefore.readingNote)
        assertEquals(3, reopenedRepo.allPending().size)
        assertEquals(1, db.lexemeDao().lexemes().size)
        val reopenedFlagRepo = RoomPronunciationFlagRepository(db, db.pronunciationPackDao(), db.lexemeDao())
        assertTrue(reopenedFlagRepo.observeFlaggedTargets().first().none { it.displayForm == "夜" })
    }

    @Test
    fun backupAfterSongDeletionRestoresWithMergeAndReplacePoliciesAndMissingOptionalRefs() = runBlocking {
        val sourceName = "t26-backup-src-${System.nanoTime()}.db"
        val targetName = "t26-backup-dst-${System.nanoTime()}.db"
        val source = openDb(sourceName)
        val (_, versionUuid, _) = seedSongAndLexeme(source, "song-gone", "lex-suggestion", withOccurrence = false)
        val flagSource = RoomPronunciationFlagRepository(source, source.pronunciationPackDao(), source.lexemeDao())
        val lexId = source.lexemeDao().lexemes().single().lexemeId
        flagSource.saveFlagAndNote(
            LexemePronunciationOwner(lexId, "ja", "残る", "のこる"), "残る", true, "チェック",
        )
        val srcRepo = RoomPendingPronunciationRepository(source)
        val r1 = srcRepo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "  残って,\"x\"\n次行  ", lexemeId = lexId,
                trackExternalUuid = "song-gone", versionUuid = versionUuid,
                lineKey = "ja|残って 夜|1", contextText = "原句 残って 夜\nsnapshot", createdAt = 1_000L,
            ),
        )
        val r2 = srcRepo.save(
            PendingPronunciationDraft(
                language = "ja", selectedText = "残って", trackExternalUuid = "song-gone",
                versionUuid = versionUuid, contextText = "原句 残って 夜", createdAt = 2_000L,
            ),
        )
        val songId = source.openHelper.readableDatabase.query(
            "SELECT id FROM tracks WHERE externalUuid = ?", arrayOf("song-gone"),
        ).use { cursor -> cursor.moveToFirst(); cursor.getLong(0) }
        source.openHelper.writableDatabase.execSQL("DELETE FROM tracks WHERE id = ?", arrayOf(songId))
        assertEquals(0, source.migrationTrackExportDao().tracks().size)

        val rMissing = "req-missing-suggestion"
        val rExistingLocal = "req-existing-local-suggestion"
        val assembly = assemble(
            source,
            extraPending = listOf(
                com.lyricautopsy.app.migration.PortablePendingPronunciation(
                    requestUuid = rMissing, language = "ja", selectedText = "缺建议词",
                    lexemeExternalUuid = "no-such-lexeme-uuid", trackExternalUuid = "song-gone",
                    contextText = "原句 残って 夜", createdAt = 3_000L,
                ),
                com.lyricautopsy.app.migration.PortablePendingPronunciation(
                    requestUuid = rExistingLocal, language = "ja", selectedText = "本地已有建议词",
                    lexemeExternalUuid = "target-local-lexeme", trackExternalUuid = null,
                    contextText = null, createdAt = 4_000L,
                ),
            ),
        )
        assertEquals(0, source.migrationTrackExportDao().tracks().size)
        assertEquals("[]", assembly.packageValue.sections[MigrationSections.DICTIONARY_PACKAGE_RECEIPTS])
        assertEquals("[]", assembly.packageValue.sections[MigrationSections.PRONUNCIATION_PACKS])
        assertEquals("[]", assembly.packageValue.sections[MigrationSections.PRONUNCIATION_RECORDINGS])
        assertEquals("[]", assembly.packageValue.sections[MigrationSections.PRONUNCIATION_LINKS])
        val summary = assembly.packageValue.manifest.dataSummary
        assertEquals(4, summary.pendingPronunciations)
        assertEquals(summary.pendingPronunciations, MigrationDataSummary.fromSections(assembly.packageValue.sections)!!.pendingPronunciations)
        val bytes = assembly.packageText.toByteArray(Charsets.UTF_8)

        // Target DB never had that song, and has its own local lexeme (different UUID), flag and pending request.
        val target = openDb(targetName)
        val targetRepo = RoomPendingPronunciationRepository(target)
        val localU = targetRepo.save(PendingPronunciationDraft("ja", "本地保留", createdAt = 500L))
        val targetLexId = target.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "target-local-lexeme", language = "ja",
                normalizedForm = "夢", displayForm = "夢", partOfSpeech = null, ipa = null,
                reading = "ゆめ", baseMeaning = "梦",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey, createdAt = 20L,
                learnerCreated = false, recognitionDefault = 1,
            ),
        )
        val targetFlagRepo = RoomPronunciationFlagRepository(target, target.pronunciationPackDao(), target.lexemeDao())
        targetFlagRepo.saveFlagAndNote(
            LexemePronunciationOwner(targetLexId, "ja", "夢", "ゆめ"), "夢", true, "local-note",
        )
        val lexCountBefore = target.lexemeDao().lexemes().size

        // MERGE: backup rows restored; r1 suggestion comes from package lexemes; rMissing absent everywhere
        // resolves to NULL without creating a lexeme; rExistingLocal resolves to pre-existing local lexeme UUID.
        restore(target, bytes, MigrationImportMode.MERGE)
        restore(target, bytes, MigrationImportMode.MERGE)
        val merged = targetRepo.allPending().associateBy { it.requestUuid }
        assertEquals(5, merged.size)
        assertEquals("本地保留", merged.getValue(localU).selectedText)
        assertEquals("  残って,\"x\"\n次行  ", merged.getValue(r1).selectedText)
        assertEquals("原句 残って 夜\nsnapshot", merged.getValue(r1).contextText)
        val r1LexId = merged.getValue(r1).lexemeId
        assertNotNull(r1LexId)
        assertEquals("lex-suggestion", target.lexemeDao().lexemeById(r1LexId!!)?.externalUuid)
        assertNull("suggestion UUID absent everywhere -> NULL, never created", merged.getValue(rMissing).lexemeId)
        assertEquals("target-local-lexeme", target.lexemeDao().lexemeById(merged.getValue(rExistingLocal).lexemeId!!)?.externalUuid)
        assertTrue(target.lexemeDao().lexemes().none { it.externalUuid == "no-such-lexeme-uuid" })
        assertEquals("song-gone", merged.getValue(r1).trackExternalUuid)
        assertEquals("残って", merged.getValue(r2).selectedText)
        assertEquals(2, target.lexemeDao().lexemes().size)
        assertTrue(targetFlagRepo.observeFlaggedTargets().first().any { it.readingNote == "local-note" })

        // REPLACE with section present: replaces represented pending set by requestUuid, deletes unmentioned
        // local pending rows, and never touches lexemes or flag/note state outside Ticket 24's own policy.
        val localOnly = targetRepo.save(PendingPronunciationDraft("ja", "REPLACE会删除我", createdAt = 600L))
        restore(target, bytes, MigrationImportMode.REPLACE)
        restore(target, bytes, MigrationImportMode.REPLACE)
        val replaced = targetRepo.allPending()
        assertEquals(setOf(r1, r2, rMissing, rExistingLocal), replaced.map { it.requestUuid }.toSet())
        assertNull(targetRepo.pendingByRequestUuid(localOnly))
        assertNull(targetRepo.pendingByRequestUuid(localU))
        assertEquals(2, target.lexemeDao().lexemes().size)
        assertTrue(targetFlagRepo.observeFlaggedTargets().first().any { it.readingNote == "チェック" && it.flagged })
        assertTrue(foreignKeyViolations(target).isEmpty())
        source.close()
    }

    private suspend fun restore(db: LyricAutopsyDatabase, bytes: ByteArray, mode: MigrationImportMode) {
        val service = DefaultMigrationImportService(db.migrationImportDao(), InMemoryMigrationImportAudioStore())
        val read = service.preview { ByteArrayInputStream(bytes) }
        assertTrue("preview rejected: $read", read is MigrationImportRead.Ready)
        read as MigrationImportRead.Ready
        assertFalse("preview blocked: ${read.preview.conflicts}", read.preview.isBlocked)
        service.confirm(MigrationImportPrepared(read) { ByteArrayInputStream(bytes) }, mode)
    }

    private suspend fun assemble(
        db: LyricAutopsyDatabase,
        extraPending: List<com.lyricautopsy.app.migration.PortablePendingPronunciation> = emptyList(),
    ): MigrationPackageAssembly {
        val packager = MigrationAudioPackager(
            source = RoomMigrationAudioExportSource(db.migrationAudioExportDao()),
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
            appIdentity = MigrationAppIdentity("t26-device", 1L),
            now = { 1_700_000_000_000L },
            practiceClips = RoomMigrationPracticeClipExportSource(db.migrationPracticeClipExportDao()),
            vocabulary = RoomMigrationVocabularyExportSource(db.migrationVocabularyExportDao()),
            pronunciationTargets = RoomMigrationPronunciationTargetExportSource(db.pronunciationPackDao()),
            pendingPronunciations = object : com.lyricautopsy.app.migration.MigrationPendingPronunciationExportSource {
                override suspend fun pendingRequests() =
                    RoomMigrationPendingPronunciationExportSource(db.pronunciationPackDao())
                        .pendingRequests() + extraPending
            },
        ).assemble(MigrationMediaPolicy.METADATA_ONLY, includeDictionaries = true)
        return (result as? MigrationPackageAssemblyResult.Ready
            ?: throw AssertionError("export rejected: $result")).assembly
    }
}
