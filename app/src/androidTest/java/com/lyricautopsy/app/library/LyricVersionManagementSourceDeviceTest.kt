package com.lyricautopsy.app.library

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.TrackLyricStateEntity
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.HiddenGrammarPointEntity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.UserLexemeContentEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Ticket 18 · S4.02–04 · Stories 30, 33–34, 46 · Database §§2, 5–6.
 *
 * Real Room v14: list only this Song's versions newest first with the UUID
 * tie-breaker, aggregate counts without reading full sources, rename exactly
 * the owned `(trackId, versionUuid)` row after trimming and reject blank,
 * foreign, missing, zero-row or throwing writes. Reopen verifies filename,
 * source, fingerprints, order, timestamps and activation are unchanged.
 */
@RunWith(AndroidJUnit4::class)
class LyricVersionManagementSourceDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val opened = mutableListOf<LyricAutopsyDatabase>()
    private val files = mutableListOf<String>()

    @After
    fun tearDown() {
        opened.forEach { runCatching { it.close() } }
        files.forEach { name ->
            context.deleteDatabase(name)
            val path = context.getDatabasePath(name)
            File(path.path + "-wal").delete()
            File(path.path + "-shm").delete()
        }
    }

    private fun openDatabase(name: String): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()
            .also { opened += it }

    private fun newFileDatabaseName(): String =
        "ticket18-management-${UUID.randomUUID()}.db".also { files += it }

    @Test
    fun deleteInactiveVersionCleansOnlyItsGrammarAndReopensWithActiveAndOtherVersionIntact() = runBlocking {
        val name = newFileDatabaseName()
        var db = openDatabase(name)
        val song = insertSong(db, "delete-song", "Song", 1L)
        insertVersion(db, song, "active", "Active", null, 1L)
        insertVersion(db, song, "delete-me", "Old", "old.lrc", 2L)
        insertVersion(db, song, "other", "Other", null, 3L)
        assertEquals(1, db.trackLyricStateDao().activate(song, "delete-song", "active"))
        val lexemeId = db.lexemeDao().insertLexeme(LexemeEntity(externalUuid = "shared-lexeme", language = "en",
            normalizedForm = "home", displayForm = "home", partOfSpeech = "NOUN", ipa = null,
            baseMeaning = "家", meaningSource = "DICTIONARY", createdAt = 1L))
        db.userContentDao().upsertContent(UserLexemeContentEntity(lexemeId, note = "learner note", updatedAt = 2L))
        db.reviewStateDao().upsertState(ReviewStateEntity(lexemeId, "KNOW", 10L, 20L, 3, 10L))
        for (version in listOf("delete-me", "other")) {
            db.grammarPackDao().insertPack(GrammarPackEntity(trackExternalUuid = "delete-song", schemaVersion = 1,
                source = "test", model = null, promptVersion = null, explanationLanguage = "en", lyricsFingerprint = "l",
                trackFingerprint = "t", primaryLanguage = "en", batchIndex = null, batchTotal = null,
                packGeneratedAt = null, importedAt = 1L, versionUuid = version))
            db.userContentDao().insertHiddenGrammarPoint(HiddenGrammarPointEntity(trackExternalUuid = "delete-song",
                lineKey = "en|line|1", pointKey = "p", createdAt = 1L, versionUuid = version))
        }
        val source = RoomLyricVersionManagementSource(db.lyricVersionDao(), db.trackLyricStateDao(), db)
        assertEquals(LyricVersionDeleteOutcome.Deleted, source.deleteVersion(song, "active", "delete-me"))
        assertNull(db.lyricVersionDao().versionFor(song, "delete-me"))
        assertEquals("active", db.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        db.close(); opened.remove(db)
        db = openDatabase(name)
        assertNull(db.lyricVersionDao().versionFor(song, "delete-me"))
        assertEquals(listOf("active", "delete-song", "other"), db.lyricVersionDao().versionsForTrack(song).map { it.versionUuid }.sorted())
        assertEquals(1, db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM grammar_packs WHERE versionUuid='other'").use { it.moveToFirst(); it.getInt(0) })
        assertEquals(0, db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM grammar_packs WHERE versionUuid='delete-me'").use { it.moveToFirst(); it.getInt(0) })
        assertEquals(1, db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM hidden_grammar_points WHERE versionUuid='other'").use { it.moveToFirst(); it.getInt(0) })
        assertEquals(0, db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM hidden_grammar_points WHERE versionUuid='delete-me'").use { it.moveToFirst(); it.getInt(0) })
        assertEquals("learner note", db.userContentDao().content(lexemeId)?.note)
        assertEquals(3, db.reviewStateDao().stateFor(lexemeId)?.reviewCount)
    }

    @Test
    fun staleActivationAndFailureAfterGrammarCleanupLeaveAllRowsAfterReopen() = runBlocking {
        val name = newFileDatabaseName()
        var db = openDatabase(name)
        val song = insertSong(db, "rollback-song", "Song", 1L)
        insertVersion(db, song, "active", "Active", null, 1L)
        insertVersion(db, song, "target", "Target", null, 2L)
        assertEquals(1, db.trackLyricStateDao().activate(song, "rollback-song", "active"))
        db.grammarPackDao().insertPack(GrammarPackEntity(trackExternalUuid = "rollback-song", schemaVersion = 1,
            source = "test", model = null, promptVersion = null, explanationLanguage = "en", lyricsFingerprint = "l",
            trackFingerprint = "t", primaryLanguage = "en", batchIndex = null, batchTotal = null,
            packGeneratedAt = null, importedAt = 1L, versionUuid = "target"))
        db.userContentDao().insertHiddenGrammarPoint(HiddenGrammarPointEntity(trackExternalUuid = "rollback-song",
            lineKey = "en|line|1", pointKey = "p", createdAt = 1L, versionUuid = "target"))
        val source = RoomLyricVersionManagementSource(db.lyricVersionDao(), db.trackLyricStateDao(), db)
        assertEquals(1, db.trackLyricStateDao().activate(song, "active", "target"))
        assertEquals(LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_STALE_ERROR), source.deleteVersion(song, "active", "target"))
        assertEquals(1, db.trackLyricStateDao().activate(song, "target", "active"))
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER ticket22_fail_delete BEFORE DELETE ON lyric_versions WHEN OLD.versionUuid='target' BEGIN SELECT RAISE(ABORT, 'injected'); END")
        var failed = false
        try { source.deleteVersion(song, "active", "target") } catch (_: Exception) { failed = true }
        assertTrue(failed)
        db.close(); opened.remove(db)
        db = openDatabase(name)
        assertEquals("active", db.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
        assertEquals("target", db.lyricVersionDao().versionFor(song, "target")?.versionUuid)
        assertEquals(1, db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM grammar_packs WHERE versionUuid='target'").use { it.moveToFirst(); it.getInt(0) })
        assertEquals(1, db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM hidden_grammar_points WHERE versionUuid='target'").use { it.moveToFirst(); it.getInt(0) })
    }

    private suspend fun insertSong(
        database: LyricAutopsyDatabase,
        externalUuid: String,
        title: String,
        createdAt: Long,
        primaryLanguage: String? = "en",
        isMixedLanguage: Boolean = false,
    ): Long = database.trackDao().insertTrack(
        TrackEntity(
            externalUuid = externalUuid,
            title = title,
            artist = "Fixture Artist",
            durationMs = 60_000L,
            primaryLanguage = primaryLanguage,
            isMixedLanguage = isMixedLanguage,
            sourceFingerprint = "fingerprint-$externalUuid",
            createdAt = createdAt,
        ),
    )

    private suspend fun insertVersion(
        database: LyricAutopsyDatabase,
        trackId: Long,
        versionUuid: String,
        displayName: String,
        fileName: String?,
        createdAt: Long,
        primaryLanguage: String? = "en",
        isMixedLanguage: Boolean = false,
        contentFingerprint: String? = null,
    ) {
        database.trackDao().insertLyricVersion(
            LyricVersionEntity(
                versionUuid = versionUuid,
                trackId = trackId,
                displayName = displayName,
                fileName = fileName,
                primaryLanguage = primaryLanguage,
                isMixedLanguage = isMixedLanguage,
                splitRule = LYRIC_SPLIT_RULE_NONE,
                separator = null,
                contentFingerprint = contentFingerprint,
                createdAt = createdAt,
            ),
        )
    }

    private fun line(
        order: Int,
        text: String = "line $order",
        translation: String? = null,
        inlineTimingMs: String? = null,
        inlineRangesJson: String? = null,
    ) = LyricLineEntity(
        trackId = 0L,
        versionUuid = "",
        lineOrder = order,
        rawStartTimeMs = (order - 1) * 1_000L,
        rawEndTimeMs = order * 1_000L,
        rawLineNumber = order,
        rawText = "[00:0$order.00]$text",
        startTimeMs = (order - 1) * 1_000L,
        endTimeMs = order * 1_000L,
        timingSource = LyricTimingSource.RAW.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = inlineTimingMs,
        validityState = LyricLineValidityState.VALID.storageKey,
        translationText = translation,
        translationRow = if (translation != null) order else null,
        inlineRangesJson = inlineRangesJson,
    )

    @Test
    fun listsOnlyThisSongNewestFirstWithUuidTieBreakAndCounts() = runBlocking {
        val database = openDatabase(newFileDatabaseName())
        val songA = insertSong(database, "song-a", "晚风", createdAt = 1_000L)
        insertVersion(database, songA, "v-b", "并列 B", "b.lrc", createdAt = 3_000L)
        insertVersion(database, songA, "v-c", "并列 C", "c.lrc", createdAt = 3_000L)
        insertVersion(
            database, songA, "v-d", "旧版", "old.lrc", createdAt = 2_000L,
            primaryLanguage = "ja", isMixedLanguage = true,
        )
        insertVersion(
            database, songA, "v-blank", "   ", "fallback-file.lrc", createdAt = 1_500L,
            primaryLanguage = null,
        )
        database.trackDao().insertLyricLinesForVersion(
            songA, "song-a",
            listOf(
                line(1, "A first", translation = "译文一"),
                line(2, "A second", translation = "译文二"),
            ),
        )
        database.trackDao().insertLyricLinesForVersion(
            songA, "v-b",
            listOf(
                line(
                    1, "B first", translation = "B 译一",
                    inlineRangesJson = """[{"utf16Start":0,"utf16End":1,"timeMs":10}]""",
                ),
                line(2, "B second", inlineTimingMs = "1000,1500"),
                line(3, "B third", translation = "   ", inlineRangesJson = "[]"),
            ),
        )
        database.trackDao().insertLyricLinesForVersion(songA, "v-c", listOf(line(1, "C first")))
        database.trackDao().insertLyricLinesForVersion(songA, "v-blank", listOf(line(1, "Bl", translation = "译")))
        // v-d has zero lines (a legacy-like empty version is still listed).

        val songB = insertSong(database, "song-b", "另一首", createdAt = 1_000L)
        insertVersion(database, songB, "other-version", "别的歌版本", "other.lrc", createdAt = 9_999L)
        database.trackDao().insertLyricLinesForVersion(songB, "other-version", listOf(line(1, "Other")))

        val source = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )
        val versions = source.observeVersions(songA).first()

        assertEquals(
            listOf("v-b", "v-c", "v-d", "v-blank", "song-a"),
            versions.map { it.versionUuid },
        )
        assertFalse(versions.any { it.versionUuid == "other-version" })
        assertTrue(versions.single { it.versionUuid == "song-a" }.isActive)
        assertEquals(1, versions.count { it.isActive })

        val b = versions.single { it.versionUuid == "v-b" }
        assertEquals("并列 B", b.displayName)
        assertEquals("b.lrc", b.fileName)
        assertEquals("en", b.primaryLanguage)
        assertFalse(b.isMixedLanguage)
        assertEquals(3_000L, b.createdAt)
        assertEquals(3, b.lineCount)
        assertEquals(1, b.translatedLineCount)
        assertEquals(0, b.wordTimedLineCount)
        assertEquals("英语 · 3 句 · 1 句有译文", lyricVersionMetaLabel(b))

        val c = versions.single { it.versionUuid == "v-c" }
        assertEquals(1, c.lineCount)
        assertEquals(0, c.translatedLineCount)
        assertEquals(0, c.wordTimedLineCount)
        assertEquals("英语 · 1 句 · 0 句有译文", lyricVersionMetaLabel(c))

        val d = versions.single { it.versionUuid == "v-d" }
        assertEquals(0, d.lineCount)
        assertEquals(0, d.wordTimedLineCount)
        assertEquals("日语 · 混合语言 · 0 句 · 0 句有译文", lyricVersionMetaLabel(d))

        val blank = versions.single { it.versionUuid == "v-blank" }
        assertEquals("fallback-file.lrc", blank.displayName)
        assertNull(blank.primaryLanguage)
        assertEquals("未知（待检测） · 1 句 · 1 句有译文", lyricVersionMetaLabel(blank))

        val legacy = versions.single { it.versionUuid == "song-a" }
        assertEquals(2, legacy.lineCount)
        assertEquals(2, legacy.translatedLineCount)
        assertEquals(0, legacy.wordTimedLineCount)
        assertEquals("英语 · 2 句 · 2 句有译文", lyricVersionMetaLabel(legacy))
        assertNotEquals(songA, songB)
    }

    @Test
    fun wordTimingSummaryMatchesReaderForActiveAndInactiveVersionsAfterReopen() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val song = insertSong(database, "timing-parity", "Timing", createdAt = 1_000L)
        insertVersion(database, song, "active", "Active", "a.lrc", createdAt = 3_000L)
        insertVersion(database, song, "inactive", "Inactive", "i.lrc", createdAt = 2_000L)
        val recovered = line(
            1, "Hi!", translation = "你好", inlineTimingMs = "1100,1500",
            inlineRangesJson = """[{"utf16Start":0,"utf16End":2,"timeMs":1100},{"utf16Start":2,"utf16End":3,"timeMs":1500}]""",
        ).copy(
            rawStartTimeMs = 1_000L,
            rawEndTimeMs = 2_000L,
            startTimeMs = 1_000L,
            endTimeMs = 2_000L,
            rawText = "[00:01.00]<00:01.10>Hi<00:01.50>!\t你好",
        )
        val unusableRows = listOf(
            line(2, "Tail", inlineTimingMs = "1000").copy(rawText = "[00:02.00]Tail<00:02.10>"),
            line(3, "Bad", inlineRangesJson = "not-json", inlineTimingMs = null),
            line(4, "Zero", inlineTimingMs = "2000,2000").copy(
                rawStartTimeMs = 2_000L, startTimeMs = 2_000L, endTimeMs = 2_000L,
                rawText = "[00:02.00]<00:02.00>Zero",
            ),
        )
        database.trackDao().insertLyricLinesForVersion(song, "active", listOf(recovered) + unusableRows)
        database.trackDao().insertLyricLinesForVersion(song, "inactive", listOf(recovered.copy(
            inlineRangesJson = null, inlineTimingMs = null, rawText = "[00:01.00]<00:01.10>Hi<00:01.50>!",
        )))
        database.trackLyricStateDao().activate(song, "timing-parity", "active")

        suspend fun summaries(db: LyricAutopsyDatabase) = RoomLyricVersionManagementSource(
            db.lyricVersionDao(), db.trackLyricStateDao(),
        ).observeVersions(song).first()

        var versions = summaries(database)
        val allLines = database.lexemeDao().lyricLinesForVersion(song, "active")
        assertEquals(1, allLines.count { EnhancedLrcWordTimingSource.timingsFor(it).isNotEmpty() })
        assertEquals(1, versions.single { it.versionUuid == "active" }.wordTimedLineCount)
        assertEquals(1, versions.single { it.versionUuid == "inactive" }.wordTimedLineCount)
        assertEquals(1, versions.single { it.versionUuid == "active" }.translatedLineCount)
        assertTrue(versions.single { it.versionUuid == "active" }.hasWordTiming)

        database.close()
        database = openDatabase(dbName)
        versions = summaries(database)
        versions.forEach { version ->
            val lines = database.lexemeDao().lyricLinesForVersion(song, version.versionUuid)
            val playable = lines.count { EnhancedLrcWordTimingSource.timingsFor(it).isNotEmpty() }
            assertEquals(playable, version.wordTimedLineCount)
            assertEquals(playable > 0, lyricVersionMetaLabel(version).contains("逐词时间"))
            assertEquals(lines.count { !it.translationText.isNullOrBlank() }, version.translatedLineCount)
        }
        assertEquals(1, versions.single { it.versionUuid == "active" }.wordTimedLineCount)
        assertEquals(1, versions.single { it.versionUuid == "inactive" }.wordTimedLineCount)
        assertTrue(versions.single { it.versionUuid == "active" }.isActive)
        assertFalse(versions.single { it.versionUuid == "inactive" }.isActive)
        assertEquals(1, versions.single { it.versionUuid == "active" }.translatedLineCount)
    }

    @Test
    fun observedListRefreshesAfterRename() = runBlocking {
        val database = openDatabase(newFileDatabaseName())
        val song = insertSong(database, "song-refresh", "刷新", createdAt = 1_000L)
        insertVersion(database, song, "v-2", "旧名称", "two.lrc", createdAt = 2_000L)
        val source = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )

        val updates = Channel<List<LyricVersionSummary>>(Channel.UNLIMITED)
        val job = launch(Dispatchers.Default) {
            source.observeVersions(song).collect { updates.send(it) }
        }
        try {
            val initial = withTimeout(5_000L) {
                var list = updates.receive()
                while (list.none { it.versionUuid == "v-2" }) list = updates.receive()
                list
            }
            assertEquals("旧名称", initial.single { it.versionUuid == "v-2" }.displayName)

            assertEquals(
                LyricVersionRenameOutcome.Renamed("新名称"),
                source.renameVersion(song, "v-2", "  新名称  "),
            )

            val refreshed = withTimeout(5_000L) {
                var list = updates.receive()
                while (list.single { it.versionUuid == "v-2" }.displayName != "新名称") {
                    list = updates.receive()
                }
                list
            }
            assertEquals("新名称", refreshed.single { it.versionUuid == "v-2" }.displayName)
            assertTrue(refreshed.single { it.versionUuid == "song-refresh" }.isActive)
        } finally {
            job.cancel()
        }
    }

    @Test
    fun renameTrimsAndUpdatesExactlyOneOwnedRowWithoutChangingAnythingElse() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val song = insertSong(database, "song-rename", "重命名测试", createdAt = 1_000L)
        insertVersion(
            database, song, "v-1", "第一版", "first.lrc", createdAt = 3_000L,
            contentFingerprint = "fp-one",
        )
        insertVersion(
            database, song, "v-2", "第二版", "second.lrc", createdAt = 2_000L,
            primaryLanguage = "ja", isMixedLanguage = true, contentFingerprint = "fp-two",
        )
        val linesV1 = listOf(
            line(1, "Original one", translation = "原一"),
            line(2, "Original two", inlineTimingMs = "0,500"),
        )
        val linesV2 = listOf(
            line(1, "Second version one", translation = "次一"),
            line(2, "Second version two"),
        )
        database.trackDao().insertLyricLinesForVersion(song, "v-1", linesV1)
        database.trackDao().insertLyricLinesForVersion(song, "v-2", linesV2)
        database.lyricVersionSourceDao().saveSource("v-1", "[00:00.00]First exact source\r\n")
        database.lyricVersionSourceDao().saveSource("v-2", "[00:00.00]Second exact source\n")

        val otherSong = insertSong(database, "song-other", "另一首", createdAt = 1_000L)
        insertVersion(database, otherSong, "v-other", "别的版本", "other.lrc", createdAt = 4_000L)
        database.trackDao().insertLyricLinesForVersion(otherSong, "v-other", listOf(line(1, "Other")))
        // v-1 is the active version for this Song while v-2 stays inactive.
        assertEquals(1, database.trackLyricStateDao().activate(song, "song-rename", "v-1"))

        val versionDao = database.lyricVersionDao()
        val sourceDao = database.lyricVersionSourceDao()
        val source = RoomLyricVersionManagementSource(
            versionDao,
            database.trackLyricStateDao(),
        )

        val trackBefore = database.trackDao().findByExternalUuid("song-rename")
        val otherTrackBefore = database.trackDao().findByExternalUuid("song-other")
        val versionsBefore = versionDao.versionsForTrack(song)
        val otherVersionsBefore = versionDao.versionsForTrack(otherSong)
        val stateBefore = database.trackLyricStateDao().stateFor(song)
        val otherStateBefore = database.trackLyricStateDao().stateFor(otherSong)
        val mediaBefore = database.trackDao().mediaSourcesForTrack(song)
        val linesV1Before = database.lexemeDao().lyricLinesForVersion(song, "v-1")
        val linesV2Before = database.lexemeDao().lyricLinesForVersion(song, "v-2")
        val otherLinesBefore = database.lexemeDao().lyricLinesForVersion(otherSong, "v-other")
        val sourceV1Before = sourceDao.sourceFor("v-1")
        val sourceV2Before = sourceDao.sourceFor("v-2")
        assertEquals("[00:00.00]Second exact source\n", sourceV2Before)

        // Trimmed rename updates only the owned row's display name.
        assertEquals(
            LyricVersionRenameOutcome.Renamed("晚间校订版"),
            source.renameVersion(song, "v-2", "  晚间校订版  "),
        )

        suspend fun assertOnlyNameChanged(db: LyricAutopsyDatabase) {
            val versionsAfter = db.lyricVersionDao().versionsForTrack(song)
            assertEquals(versionsBefore.map { it.versionUuid }, versionsAfter.map { it.versionUuid })
            assertEquals(versionsBefore.map { it.createdAt }, versionsAfter.map { it.createdAt })
            versionsAfter.forEach { after ->
                val before = versionsBefore.single { it.versionUuid == after.versionUuid }
                when (after.versionUuid) {
                    "v-2" -> {
                        assertEquals("晚间校订版", after.displayName)
                        assertEquals(before.copy(displayName = "晚间校订版"), after)
                    }
                    else -> assertEquals(before, after)
                }
            }
            assertEquals(stateBefore, db.trackLyricStateDao().stateFor(song))
            assertEquals("v-1", db.trackLyricStateDao().stateFor(song)?.activeVersionUuid)
            assertEquals(trackBefore, db.trackDao().findByExternalUuid("song-rename"))
            assertEquals(mediaBefore, db.trackDao().mediaSourcesForTrack(song))
            assertEquals(linesV1Before, db.lexemeDao().lyricLinesForVersion(song, "v-1"))
            assertEquals(linesV2Before, db.lexemeDao().lyricLinesForVersion(song, "v-2"))
            assertEquals(sourceV1Before, db.lyricVersionSourceDao().sourceFor("v-1"))
            assertEquals(sourceV2Before, db.lyricVersionSourceDao().sourceFor("v-2"))
            // The other Song is untouched.
            assertEquals(otherTrackBefore, db.trackDao().findByExternalUuid("song-other"))
            assertEquals(otherVersionsBefore, db.lyricVersionDao().versionsForTrack(otherSong))
            assertEquals(otherStateBefore, db.trackLyricStateDao().stateFor(otherSong))
            assertEquals(otherLinesBefore, db.lexemeDao().lyricLinesForVersion(otherSong, "v-other"))
        }
        assertOnlyNameChanged(database)

        // Blank names and foreign/missing ownership never write.
        assertEquals(
            LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_BLANK_NAME_ERROR),
            source.renameVersion(song, "v-2", "   "),
        )
        assertEquals(
            LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_RENAME_MISSING_ERROR),
            source.renameVersion(otherSong, "v-2", "越权名称"),
        )
        assertEquals(
            LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_RENAME_MISSING_ERROR),
            source.renameVersion(song, "v-missing", "不存在"),
        )
        assertOnlyNameChanged(database)

        // Close and reopen the same file: the rename survives and nothing else moved.
        database.close()
        database = openDatabase(dbName)
        assertOnlyNameChanged(database)
        val sourceAfterReopen = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )
        val listed = sourceAfterReopen.observeVersions(song).first()
        assertEquals(
            listOf("v-1", "v-2", "song-rename"),
            listed.map { it.versionUuid },
        )
        assertEquals("晚间校订版", listed.single { it.versionUuid == "v-2" }.displayName)
        assertTrue(listed.single { it.versionUuid == "v-1" }.isActive)
    }

    @Test
    fun summaryDoesNotLoadFullSourceBeyondCursorWindow() = runBlocking {
        val database = openDatabase(newFileDatabaseName())
        val song = insertSong(database, "song-big", "大来源", createdAt = 1_000L)
        insertVersion(database, song, "big-v", "超长来源", "big.lrc", createdAt = 2_000L)
        database.trackDao().insertLyricLinesForVersion(
            song, "big-v",
            listOf(line(1, "Big one", translation = "大译文")),
        )
        val bigSource = "x".repeat(3 * 1024 * 1024)
        database.lyricVersionSourceDao().saveSource("big-v", bigSource)
        assertEquals(bigSource.length.toLong(), database.lyricVersionSourceDao().sourceByteLength("big-v"))

        val versions = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
        )
            .observeVersions(song)
            .first()

        val big = versions.single { it.versionUuid == "big-v" }
        assertEquals("超长来源", big.displayName)
        assertEquals(1, big.lineCount)
        assertEquals(1, big.translatedLineCount)
        assertEquals(0, big.wordTimedLineCount)
    }

    @Test
    fun zeroRowAndThrowingRenameNeverSilentlySucceed() = runBlocking {
        val database = openDatabase(newFileDatabaseName())
        val song = insertSong(database, "song-fail", "失败注入", createdAt = 1_000L)
        insertVersion(database, song, "v-1", "原名", "name.lrc", createdAt = 2_000L)
        val realDao = database.lyricVersionDao()

        var calls = 0
        val zeroDao = object : LyricVersionDao by realDao {
            override suspend fun rename(trackId: Long, versionUuid: String, displayName: String): Int {
                calls += 1
                return 0
            }
        }
        val zeroSource = RoomLyricVersionManagementSource(
            zeroDao,
            database.trackLyricStateDao(),
        )
        assertEquals(
            LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_RENAME_MISSING_ERROR),
            zeroSource.renameVersion(song, "v-1", "新名称"),
        )
        assertEquals(1, calls)

        // Blank input is rejected before touching the DAO.
        assertEquals(
            LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_BLANK_NAME_ERROR),
            zeroSource.renameVersion(song, "v-1", "   "),
        )
        assertEquals(1, calls)

        val throwingDao = object : LyricVersionDao by realDao {
            override suspend fun rename(trackId: Long, versionUuid: String, displayName: String): Int {
                throw IllegalStateException("injected rename failure")
            }
        }
        val thrown = runCatching {
            RoomLyricVersionManagementSource(
                throwingDao,
                database.trackLyricStateDao(),
            ).renameVersion(song, "v-1", "新名称")
        }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        assertEquals("injected rename failure", thrown?.message)

        // None of the failed attempts changed the stored row.
        val stored = realDao.versionFor(song, "v-1")
        assertEquals("原名", stored?.displayName)
        assertEquals("name.lrc", stored?.fileName)
    }
}
