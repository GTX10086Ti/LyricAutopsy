package com.lyricautopsy.app.library

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Interrupted-import fixture against a real Room database: an in-flight write
 * failure must roll back Track, MediaSource and LyricLine together, and a
 * retry must write the whole import exactly once.
 */
@RunWith(AndroidJUnit4::class)
class ImportInterruptionDaoTest {
    @Test
    fun interruptedImportLeavesNoPartialRowsAndRetryWritesOnce() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.trackDao()
            val parsedLines = listOf(
                ParsedLyricLine(1_000L, "Hello", "[00:01.00]Hello", 1),
                ParsedLyricLine(3_000L, "World", "[00:03.00]World", 2),
            )
            val lyricLines = LyricLineImportMapper.map(parsedLines, durationMs = 225_000L)
            val track = TrackEntity(
                externalUuid = "aaaaaaaa-1111-2222-3333-444444444444",
                title = "Interrupted Song",
                artist = "Fixture Artist",
                durationMs = 225_000L,
                primaryLanguage = null,
                sourceFingerprint = "interrupted-fingerprint",
                createdAt = 1_700_000_000_000L,
            )
            val mediaSource = MediaSourceEntity(
                trackId = 0L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://fixture/audio/interrupted",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = 1_700_000_000_000L,
            )

            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER interrupt_import BEFORE INSERT ON lyric_lines " +
                    "BEGIN SELECT RAISE(ABORT, 'import interrupted'); END",
            )
            try {
                dao.persistIfAbsent(track, mediaSource, lyricLines)
                fail("Expected the interrupted import to fail")
            } catch (_: SQLiteException) {
                assertEquals(0, countRows(database, "tracks"))
                assertEquals(0, countRows(database, "media_sources"))
                assertEquals(0, countRows(database, "lyric_lines"))
                assertNull(dao.findByExternalUuid(track.externalUuid))
                assertTrue(dao.observeLibrary().first().isEmpty())
            } finally {
                database.openHelper.writableDatabase
                    .execSQL("DROP TRIGGER IF EXISTS interrupt_import")
            }

            val retry = dao.persistIfAbsent(track, mediaSource, lyricLines)
            assertTrue(retry is TrackPersistOutcome.Saved)
            val trackId = (retry as TrackPersistOutcome.Saved).trackId
            assertEquals(1, countRows(database, "tracks"))
            assertEquals(1, countRows(database, "media_sources"))
            assertEquals(2, countRows(database, "lyric_lines"))
            assertEquals(1, dao.mediaSourcesForTrack(trackId).size)
            assertEquals(
                listOf("Hello", "World"),
                dao.observeLyricLines(trackId).first().map { it.normalizedText },
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun interruptedVersionSourceImportRollsBackAllNewSongTablesAndRetryWritesOnce() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = database.trackDao()
            val parsedLines = listOf(
                ParsedLyricLine(1_000L, "Hello", "[00:01.00]Hello", 1),
                ParsedLyricLine(3_000L, "World", "[00:03.00]World", 2),
            )
            val lyricLines = LyricLineImportMapper.map(
                parsedLines,
                durationMs = 225_000L,
                lineLanguages = listOf("en", "en"),
            )
            val track = TrackEntity(
                externalUuid = "bbbbbbbb-1111-2222-3333-444444444444",
                title = "Reviewed Song",
                artist = "Fixture Artist",
                durationMs = 225_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "reviewed-fingerprint",
                createdAt = 1_700_000_000_000L,
            )
            val mediaSource = MediaSourceEntity(
                trackId = 0L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://fixture/audio/reviewed",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = 1_700_000_000_000L,
            )
            val versionUuid = "cccccccc-1111-2222-3333-444444444444"
            val version = LyricVersionEntity(
                versionUuid = versionUuid,
                trackId = 0L,
                displayName = "reviewed.lrc",
                fileName = "reviewed.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = LYRIC_SPLIT_RULE_NONE,
                separator = null,
                contentFingerprint = "a".repeat(64),
                createdAt = 1_700_000_000_000L,
            )
            val source = "\uFEFF[00:01.00]Hello\r\n[00:03.00]World\r\n"

            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER interrupt_source BEFORE INSERT ON lyric_version_sources " +
                    "BEGIN SELECT RAISE(ABORT, 'source interrupted'); END",
            )
            val failed = runCatching {
                dao.persistIfAbsentWithSource(track, mediaSource, lyricLines, version, source)
            }
            assertTrue(failed.exceptionOrNull() is SQLiteException)
            listOf(
                "tracks",
                "media_sources",
                "lyric_versions",
                "lyric_version_sources",
                "track_lyric_state",
                "lyric_lines",
            ).forEach { table ->
                assertEquals("Expected no rows in $table", 0, countRows(database, table))
            }
            assertNull(dao.findByExternalUuid(track.externalUuid))
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS interrupt_source")

            val retry = dao.persistIfAbsentWithSource(track, mediaSource, lyricLines, version, source)
            assertTrue(retry is TrackPersistOutcome.Saved)
            val trackId = (retry as TrackPersistOutcome.Saved).trackId
            assertEquals(1, countRows(database, "tracks"))
            assertEquals(1, countRows(database, "media_sources"))
            assertEquals(1, countRows(database, "lyric_versions"))
            assertEquals(1, countRows(database, "lyric_version_sources"))
            assertEquals(1, countRows(database, "track_lyric_state"))
            assertEquals(2, countRows(database, "lyric_lines"))
            val savedVersion = database.lyricVersionDao().versionsForTrack(trackId).single()
            assertEquals(versionUuid, savedVersion.versionUuid)
            assertEquals(LYRIC_SPLIT_RULE_NONE, savedVersion.splitRule)
            assertEquals("a".repeat(64), savedVersion.contentFingerprint)
            assertEquals(source, database.lyricVersionSourceDao().readSource(versionUuid))
            assertEquals(versionUuid, database.trackLyricStateDao().stateFor(trackId)!!.activeVersionUuid)
            assertEquals(listOf("en", "en"), dao.observeLyricLines(trackId).first().map { it.language })
        } finally {
            database.close()
        }
    }

    private fun countRows(database: LyricAutopsyDatabase, table: String): Int =
        database.openHelper.writableDatabase
            .query("SELECT COUNT(*) FROM `$table`")
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }
}
