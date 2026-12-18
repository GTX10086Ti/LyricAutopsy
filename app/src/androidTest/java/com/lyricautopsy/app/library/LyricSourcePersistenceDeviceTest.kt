package com.lyricautopsy.app.library

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LYRIC_SOURCE_READ_CHUNK_BYTES
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.lyricimport.LyricsContentFingerprint
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Ticket 05 storage contract against real Room v14: exact source, `lyrics-v1`
 * digest, fresh version identity, atomic create-Song writes, bounded source
 * reads above a CursorWindow, rollback/retry across reopen and cancellation
 * before versus after commit.
 */
@RunWith(AndroidJUnit4::class)
class LyricSourcePersistenceDeviceTest {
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
        "ticket05-source-${UUID.randomUUID()}.db".also { files += it }

    private fun repository(db: LyricAutopsyDatabase): TrackImportRepositoryImpl =
        TrackImportRepositoryImpl(db.trackDao(), FakeEnvironment)

    private fun bundleFor(
        reviewed: ReviewedLyrics,
        fileName: String? = reviewed.lyricsFileName,
        uri: String = "content://fixture/audio/ticket05",
        durationMs: Long = 60_000L,
    ): TrackBundle {
        val rawLines = reviewed.parseResult.lines.map { it.rawLine }
        return TrackBundle(
            draftId = "draft-${reviewed.contentFingerprint}",
            metadata = AudioMetadata("Fixture Song", "Fixture Artist", durationMs),
            mediaLocator = TrackMediaLocator(uri, AudioUriPermissionState.Persisted),
            lyrics = TrackLyrics(fileName, reviewed.parseResult, rawLines),
            sourceFingerprint = TrackBundleFingerprint.calculate(uri, rawLines),
        )
    }

    private fun count(db: LyricAutopsyDatabase, table: String): Int =
        db.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM `$table`", emptyArray())
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }

    private fun assertNoRows(db: LyricAutopsyDatabase) {
        listOf(
            "tracks",
            "media_sources",
            "lyric_versions",
            "lyric_version_sources",
            "track_lyric_state",
            "lyric_lines",
        ).forEach { table ->
            assertEquals("Expected no rows in $table", 0, count(db, table))
        }
    }

    @Test
    fun reviewedImportWritesOneAtomicSongWithExactSourceDigestVersionAndReviewedLines() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "\uFEFF[ti:夜]\r\n" +
            "[00:01.00]  Hello  \r\n" +
            "  [00:02.00] Hello  \r\n" +
            "\r\n" +
            "[00:04.00][00:05.00]Hello\r\n" +
            "[00:07.00]<00:07.50>こんにちは<00:08.00>\r\n"
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Fixture.flac",
            lyricsFileName = "  晚风双语.lrc  ",
        ).withLanguageConfirmation(primaryLanguage = "ja", isMixedLanguage = true)
        val bundle = bundleFor(reviewed, fileName = "  晚风双语.lrc  ")

        val result = repository(database).persistReviewed(bundle, reviewed)

        assertTrue(result is TrackImportResult.Saved)
        val saved = result as TrackImportResult.Saved
        val trackId = saved.trackId
        assertNotNull(UUID.fromString(saved.externalUuid))

        suspend fun assertPersisted(db: LyricAutopsyDatabase, expectedTrackId: Long) {
            assertEquals(1, count(db, "tracks"))
            assertEquals(1, count(db, "media_sources"))
            assertEquals(1, count(db, "lyric_versions"))
            assertEquals(1, count(db, "lyric_version_sources"))
            assertEquals(1, count(db, "track_lyric_state"))
            assertEquals(5, count(db, "lyric_lines"))

            val trackDao = db.trackDao()
            val track = trackDao.findByExternalUuid(saved.externalUuid)!!
            assertEquals(expectedTrackId, track.trackId)
            assertEquals("Fixture Song", track.title)
            assertEquals("Fixture Artist", track.artist)
            assertEquals(60_000L, track.durationMs)
            assertEquals("ja", track.primaryLanguage)
            assertTrue(track.isMixedLanguage)
            // The Song keeps TrackBundleFingerprint, distinct from lyrics-v1.
            assertEquals(bundle.sourceFingerprint, track.sourceFingerprint)
            assertEquals(64, track.sourceFingerprint.length)

            val media = trackDao.mediaSourcesForTrack(trackId).single()
            assertEquals("content://fixture/audio/ticket05", media.locator)
            assertEquals("PERSISTED", media.permissionState)
            assertEquals("HEALTHY", media.healthState)
            assertNull(media.byteSize)
            assertNull(media.audioSha256)
            assertEquals(0, media.recordingRevision)

            val version = db.lyricVersionDao().versionsForTrack(trackId).single()
            assertNotNull(UUID.fromString(version.versionUuid))
            assertNotEquals(saved.externalUuid, version.versionUuid)
            assertNotEquals("LEGACY", version.splitRule)
            assertEquals(LYRIC_SPLIT_RULE_NONE, version.splitRule)
            assertNull(version.separator)
            assertEquals("晚风双语.lrc", version.displayName)
            assertEquals("  晚风双语.lrc  ", version.fileName)
            assertEquals("ja", version.primaryLanguage)
            assertTrue(version.isMixedLanguage)
            assertEquals(track.createdAt, version.createdAt)
            assertEquals(64, version.contentFingerprint!!.length)
            assertEquals(reviewed.contentFingerprint, version.contentFingerprint)
            assertEquals(
                LyricsContentFingerprint.calculate(source, reviewed.rows.map { it.toDigestRow() }),
                version.contentFingerprint,
            )
            assertNotEquals(track.sourceFingerprint, version.contentFingerprint)

            val sourceDao = db.lyricVersionSourceDao()
            assertEquals(source, sourceDao.readSource(version.versionUuid))
            assertEquals(source, sourceDao.sourceFor(version.versionUuid))
            assertEquals(source.toByteArray(Charsets.UTF_8).size.toLong(), sourceDao.sourceByteLength(version.versionUuid))

            val state = db.trackLyricStateDao().stateFor(trackId)!!
            assertEquals(version.versionUuid, state.activeVersionUuid)
            assertTrue(state.showTranslations)

            val lines = trackDao.observeLyricLines(trackId).first()
            assertEquals(listOf(1, 2, 3, 4, 5), lines.map { it.lineOrder })
            assertEquals(listOf(2, 3, 5, 5, 6), lines.map { it.rawLineNumber })
            assertEquals(
                listOf(
                    "[00:01.00]  Hello  ",
                    "  [00:02.00] Hello  ",
                    "[00:04.00][00:05.00]Hello",
                    "[00:04.00][00:05.00]Hello",
                    "[00:07.00]<00:07.50>こんにちは<00:08.00>",
                ),
                lines.map { it.rawText },
            )
            assertEquals(listOf(1_000L, 2_000L, 4_000L, 5_000L, 7_000L), lines.map { it.startTimeMs })
            assertEquals(listOf(1_000L, 2_000L, 4_000L, 5_000L, 7_000L), lines.map { it.rawStartTimeMs })
            assertTrue(lines.all { it.rawEndTimeMs == null })
            assertTrue(lines.all { it.timingSource == LyricTimingSource.DERIVED.storageKey })
            assertTrue(lines.all { it.validityState == LyricLineValidityState.VALID.storageKey })
            assertEquals(
                listOf("Hello", "Hello", "Hello", "Hello", "こんにちは"),
                lines.map { it.normalizedText },
            )
            assertEquals(listOf(2_000L, 4_000L, 5_000L, 7_000L, 60_000L), lines.map { it.endTimeMs })
            // Per-line languages are independent of the confirmed primary language.
            assertEquals(listOf("en", "en", "en", "en", "ja"), lines.map { it.language })
            assertEquals(
                listOf("en|Hello|1", "en|Hello|2", "en|Hello|3", "en|Hello|4", "ja|こんにちは|1"),
                lines.map { it.lineKey },
            )
            assertTrue(lines.all { it.versionUuid == version.versionUuid })
            assertEquals(listOf(null, null, null, null, "7500,8000"), lines.map { it.inlineTimingMs })
            assertTrue(lines.all { it.translationText == null && it.translationRow == null })
            // Ticket 09: only the enhanced-LRC row carries a reliable span; the
            // marker list stays untouched and untagged rows keep null.
            assertEquals(
                listOf(null, null, null, null, "[{\"utf16Start\":0,\"utf16End\":5,\"timeMs\":7500}]"),
                lines.map { it.inlineRangesJson },
            )
            // List/read queries work while the full source stays off version projections.
            val library = trackDao.observeLibrary().first()
            assertEquals(listOf(trackId), library.map { it.trackId })
            assertEquals(1, db.lyricVersionDao().countForTrack(trackId))
        }

        assertPersisted(database, trackId)

        database.close()
        database = openDatabase(dbName)
        assertPersisted(database, trackId)
    }

    @Test
    fun duplicateReviewedImportReturnsExistingSongWithoutWritingAnotherVersionOrSource() = runBlocking {
        val dbName = newFileDatabaseName()
        val database = openDatabase(dbName)
        val source = "[00:01.00]Hello\n[00:03.00]World\n"
        val reviewed = ReviewedLyricsBuilder.build(source, "Fixture.flac", "fixture.lrc")
            .withLanguageConfirmation("en", false)
        val bundle = bundleFor(reviewed, fileName = "fixture.lrc")
        val repository = repository(database)

        val first = repository.persistReviewed(bundle, reviewed)
        val second = repository.persistReviewed(bundle, reviewed)

        assertTrue(first is TrackImportResult.Saved)
        assertTrue(second is TrackImportResult.Duplicate)
        val duplicate = second as TrackImportResult.Duplicate
        assertEquals((first as TrackImportResult.Saved).trackId, duplicate.trackId)
        assertEquals(first.externalUuid, duplicate.externalUuid)
        assertEquals(DuplicateReason.SOURCE_FINGERPRINT, duplicate.reason)
        assertEquals(1, count(database, "tracks"))
        assertEquals(1, count(database, "media_sources"))
        assertEquals(1, count(database, "lyric_versions"))
        assertEquals(1, count(database, "lyric_version_sources"))
        assertEquals(1, count(database, "track_lyric_state"))
        assertEquals(2, count(database, "lyric_lines"))
        val version = database.lyricVersionDao().versionsForTrack(first.trackId).single()
        assertEquals(reviewed.contentFingerprint, version.contentFingerprint)
        assertEquals(source, database.lyricVersionSourceDao().readSource(version.versionUuid))
        assertEquals(
            0,
            countDatabaseWhere(
                database,
                "SELECT COUNT(*) FROM lyric_versions WHERE splitRule = 'LEGACY'",
            ),
        )
    }

    @Test
    fun sourceLargerThanCursorWindowIsReadInBoundedChunksAndSurvivesReopenAndDeletion() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val lineCount = 1_400
        val source = buildString {
            append("[ti:日本語の長い歌詞]\r\n")
            repeat(lineCount) { index ->
                val ms = index * 50L
                val minutes = ms / 60_000L
                val seconds = (ms / 1_000L) % 60L
                val centis = (ms % 1_000L) / 10L
                append(
                    String.format(
                        "[%02d:%02d.%02d]こんにちは%s\r\n",
                        minutes,
                        seconds,
                        centis,
                        "a".repeat(1_900),
                    ),
                )
            }
        }
        val sourceBytes = source.toByteArray(Charsets.UTF_8)
        assertTrue(
            "Source bytes ${sourceBytes.size} must exceed a CursorWindow",
            sourceBytes.size > 2 * 1024 * 1024,
        )
        assertTrue(sourceBytes.size > LYRIC_SOURCE_READ_CHUNK_BYTES * 2)

        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "Long.flac",
            lyricsFileName = "long.lrc",
        ).withLanguageConfirmation("ja", true)
        val bundle = bundleFor(reviewed, fileName = "long.lrc", durationMs = 120_000L)
        val result = repository(database).persistReviewed(bundle, reviewed)
        assertTrue(result is TrackImportResult.Saved)
        val saved = result as TrackImportResult.Saved

        suspend fun assertLargeSourceStored(db: LyricAutopsyDatabase) {
            val version = db.lyricVersionDao().versionsForTrack(saved.trackId).single()
            val sourceDao = db.lyricVersionSourceDao()
            assertEquals(sourceBytes.size.toLong(), sourceDao.sourceByteLength(version.versionUuid))
            // Bounded reads return full-size chunks in order; the source exceeds two chunks.
            assertEquals(
                LYRIC_SOURCE_READ_CHUNK_BYTES,
                sourceDao.sourceBytesChunk(version.versionUuid, 1, LYRIC_SOURCE_READ_CHUNK_BYTES)!!.size,
            )
            val reopened = sourceDao.readSource(version.versionUuid)
            assertEquals(source, reopened)
            assertEquals(sourceBytes.size, reopened!!.toByteArray(Charsets.UTF_8).size)
            assertEquals(source, sourceDao.sourceFor(version.versionUuid))
            assertEquals(lineCount, count(db, "lyric_lines"))
            val lines = db.trackDao().observeLyricLines(saved.trackId).first()
            assertEquals(lineCount, lines.size)
            assertEquals(reviewed.rows.last().normalizedOriginal, lines.last().normalizedText)
            assertEquals(lineCount, lines.last().lineOrder)
            // Version lists and library reads succeed even though the source exceeds a window.
            assertEquals(1, db.lyricVersionDao().versionsForTrack(saved.trackId).size)
            assertEquals(1, db.trackDao().observeLibrary().first().size)
        }

        assertLargeSourceStored(database)

        database.close()
        database = openDatabase(dbName)
        assertLargeSourceStored(database)

        // Deleting another version with a large source cascades without truncating the active one.
        val versionDao = database.lyricVersionDao()
        val activeVersion = versionDao.versionsForTrack(saved.trackId).single()
        val extra = versionDao.createVersion(
            trackId = saved.trackId,
            displayName = "extra-large",
            primaryLanguage = "ja",
            isMixedLanguage = true,
            splitRule = LYRIC_SPLIT_RULE_NONE,
            createdAt = activeVersion.createdAt + 1_000L,
        )
        database.lyricVersionSourceDao().saveSource(extra.versionUuid, source)
        assertEquals(source.toByteArray(Charsets.UTF_8).size.toLong(), database.lyricVersionSourceDao().sourceByteLength(extra.versionUuid))
        assertEquals(1, versionDao.deleteInactive(saved.trackId, extra.versionUuid))
        assertNull(database.lyricVersionSourceDao().readSource(extra.versionUuid))
        assertEquals(1, count(database, "lyric_version_sources"))
        assertEquals(source, database.lyricVersionSourceDao().readSource(activeVersion.versionUuid))
    }

    @Test
    fun injectedMidWriteFailureRollsBackEveryTableAndRetryAfterReopenWritesOnce() = runBlocking {
        val dbName = newFileDatabaseName()
        var database = openDatabase(dbName)
        val source = "\uFEFF[00:01.00]Hello\r\n[00:03.00]世界\r\n"
        val reviewed = ReviewedLyricsBuilder.build(source, "Fixture.flac", "fixture.lrc")
            .withLanguageConfirmation("ja", true)
        val bundle = bundleFor(reviewed, fileName = "fixture.lrc")

        // Fail after track, media, version, source and lines were written, right
        // before the active state row: Room must roll all of them back.
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_state_insert BEFORE INSERT ON track_lyric_state " +
                "BEGIN SELECT RAISE(ABORT, 'injected state failure'); END",
        )
        val failed = runCatching { repository(database).persistReviewed(bundle, reviewed) }
        assertTrue(failed.exceptionOrNull() is SQLiteException)
        assertNoRows(database)
        assertNull(database.trackDao().findBySourceFingerprint(bundle.sourceFingerprint))
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_state_insert")

        // Close and reopen before the successful retry with the same immutable reviewed result.
        database.close()
        database = openDatabase(dbName)
        val retry = repository(database).persistReviewed(bundle, reviewed)
        assertTrue(retry is TrackImportResult.Saved)
        val saved = retry as TrackImportResult.Saved
        assertEquals(1, count(database, "tracks"))
        assertEquals(1, count(database, "media_sources"))
        assertEquals(1, count(database, "lyric_versions"))
        assertEquals(1, count(database, "lyric_version_sources"))
        assertEquals(1, count(database, "track_lyric_state"))
        assertEquals(2, count(database, "lyric_lines"))
        val version = database.lyricVersionDao().versionsForTrack(saved.trackId).single()
        assertEquals(reviewed.contentFingerprint, version.contentFingerprint)
        assertEquals(source, database.lyricVersionSourceDao().readSource(version.versionUuid))
        assertEquals(
            listOf("Hello", "世界"),
            database.trackDao().observeLyricLines(saved.trackId).first().map { it.normalizedText },
        )
    }

    @Test
    fun cancellationBeforeCommitLeavesNoRowsWhileLateCancellationAfterCommitKeepsTheCommittedSong() = runBlocking {
        val dbName = newFileDatabaseName()
        val database = openDatabase(dbName)
        val source = "[00:01.00]Hello\n[00:03.00]World\n"
        val reviewed = ReviewedLyricsBuilder.build(source, "Fixture.flac", "fixture.lrc")
            .withLanguageConfirmation("en", false)
        val bundle = bundleFor(reviewed, fileName = "fixture.lrc")
        val repo = repository(database)

        // Cancellation before the write begins: nothing is written and no success exists.
        val beforeGate = ImportCancellationGate()
        beforeGate.cancel()
        val cancelledBefore = beforeGate.runTracked { repo.persistReviewed(bundle, reviewed) }
        assertEquals(ImportWriteOutcome.CancelledBeforeWrite, cancelledBefore)
        assertNoRows(database)

        // Cancellation that arrives after commit must not be reported as rollback.
        val lateGate = ImportCancellationGate()
        val late = lateGate.runTracked {
            val committed = repo.persistReviewed(bundle, reviewed)
            lateGate.cancel()
            committed
        }
        assertTrue(late is ImportWriteOutcome.CancelledAfterCommit)
        val committed = (late as ImportWriteOutcome.CancelledAfterCommit).value
        assertTrue(committed is TrackImportResult.Saved)
        val saved = committed as TrackImportResult.Saved
        assertEquals(1, count(database, "tracks"))
        assertEquals(1, count(database, "media_sources"))
        assertEquals(1, count(database, "lyric_versions"))
        assertEquals(1, count(database, "lyric_version_sources"))
        assertEquals(1, count(database, "track_lyric_state"))
        assertEquals(2, count(database, "lyric_lines"))
        val version = database.lyricVersionDao().versionsForTrack(saved.trackId).single()
        assertEquals(reviewed.contentFingerprint, version.contentFingerprint)
        assertEquals(source, database.lyricVersionSourceDao().readSource(version.versionUuid))

        // The committed Song survives reopen; a late cancel never rolled it back.
        database.close()
        val reopened = openDatabase(dbName)
        assertEquals(1, count(reopened, "tracks"))
        val persisted = reopened.trackDao().findByExternalUuid(saved.externalUuid)
        assertNotNull(persisted)
        assertEquals(saved.trackId, persisted!!.trackId)
        assertFalse(reopened.trackDao().observeLibrary().first().isEmpty())
    }

    private fun countDatabaseWhere(db: LyricAutopsyDatabase, sql: String): Int =
        db.openHelper.readableDatabase.query(sql, emptyArray()).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        }

    private object FakeEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "Fixture.flac"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String): Boolean = true
    }
}
