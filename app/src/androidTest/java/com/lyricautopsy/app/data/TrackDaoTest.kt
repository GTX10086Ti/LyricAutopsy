package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackDaoTest {
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var dao: TrackDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.trackDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun insertAndObserveTrackWithMediaSource() = runBlocking {
        val trackId = dao.insertTrackWithMediaSource(
            track = track(externalUuid = "aaaaaaaa-1111-2222-3333-444444444444"),
            mediaSource = mediaSource(),
        )
        val source = dao.mediaSourcesForTrack(trackId).single()

        assertTrue(trackId > 0L)
        assertEquals(trackId, source.trackId)
        assertEquals(MediaSourceKind.LOCAL_FILE.storageKey, source.sourceKind)
        assertEquals("content://provider/audio/17", source.locator)
        assertEquals(MediaHealthState.HEALTHY.storageKey, source.healthState)
        assertEquals(null, source.permissionDetail)

        val library = dao.observeLibrary().first().single()
        assertEquals(trackId, library.trackId)
        assertEquals("Midnight Static", library.title)
        assertEquals("Paper Satellites", library.artist)
        assertEquals(225_000L, library.durationMs)
        assertEquals(null, library.primaryLanguage)
    }

    @Test
    fun mediaSourceRejectsUnknownTrackId() = runBlocking {
        try {
            dao.insertMediaSource(mediaSource().copy(trackId = 9_999L))
            fail("Expected a foreign key constraint violation")
        } catch (_: SQLiteConstraintException) {
            assertTrue(dao.mediaSourcesForTrack(9_999L).isEmpty())
        }
    }

    @Test
    fun indexesCoverUuidFingerprintAndForeignKey() = runBlocking {
        dao.insertTrackWithMediaSource(
            track = track(externalUuid = "bbbbbbbb-1111-2222-3333-444444444444"),
            mediaSource = mediaSource(),
        )

        val trackIndexes = indexNames("tracks")
        assertTrue(trackIndexes["index_tracks_external_uuid"] == true)
        assertTrue(trackIndexes["index_tracks_source_fingerprint"] == true)
        assertEquals(listOf("externalUuid"), indexColumns("index_tracks_external_uuid"))
        assertEquals(listOf("sourceFingerprint"), indexColumns("index_tracks_source_fingerprint"))

        val mediaIndexes = indexNames("media_sources")
        assertTrue(mediaIndexes.containsKey("index_media_sources_trackId"))
        assertEquals(listOf("trackId"), indexColumns("index_media_sources_trackId"))
    }

    @Test
    fun duplicateQueriesUseFingerprintAndUuidNotTitle() = runBlocking {
        val firstUuid = "cccccccc-1111-2222-3333-444444444444"
        val secondUuid = "dddddddd-1111-2222-3333-444444444444"
        val firstId = dao.insertTrackWithMediaSource(
            track = track(externalUuid = firstUuid),
            mediaSource = mediaSource(),
        )
        val secondId = dao.insertTrackWithMediaSource(
            track = track(
                externalUuid = secondUuid,
                sourceFingerprint = "fingerprint-two",
            ).copy(durationMs = 199_000L),
            mediaSource = mediaSource(),
        )

        assertEquals(firstId, dao.findByExternalUuid(firstUuid)?.trackId)
        assertEquals(secondId, dao.findBySourceFingerprint("fingerprint-two")?.trackId)
        assertEquals(2, dao.observeLibrary().first().size)
    }

    @Test
    fun persistIfAbsentIsAtomicForDuplicateFingerprint() = runBlocking {
        val first = dao.persistIfAbsent(
            track = track(externalUuid = "eeeeeeee-1111-2222-3333-444444444444"),
            mediaSource = mediaSource(),
        )
        val second = dao.persistIfAbsent(
            track = track(externalUuid = "ffffffff-1111-2222-3333-444444444444"),
            mediaSource = mediaSource(),
        )

        assertTrue(first is TrackPersistOutcome.Saved)
        val duplicate = second as TrackPersistOutcome.Duplicate
        assertEquals(TrackPersistDuplicateReason.SOURCE_FINGERPRINT, duplicate.reason)
        assertEquals((first as TrackPersistOutcome.Saved).trackId, duplicate.trackId)
        assertEquals(1, dao.observeLibrary().first().size)
        assertTrue(indexNames("tracks")["index_tracks_source_fingerprint"] == true)

        try {
            dao.insertTrack(
                track(externalUuid = "99999999-1111-2222-3333-444444444444"),
            )
            fail("Expected unique sourceFingerprint constraint to reject a second track")
        } catch (_: SQLiteConstraintException) {
            assertEquals(1, dao.observeLibrary().first().size)
        }
    }

    @Test
    fun concurrentPersistIfAbsentWithSameFingerprintWritesOnce() = runBlocking {
        val results = listOf(
            async {
                dao.persistIfAbsent(
                    track = track(externalUuid = "12121212-1111-2222-3333-444444444444"),
                    mediaSource = mediaSource(),
                )
            },
            async {
                dao.persistIfAbsent(
                    track = track(externalUuid = "34343434-1111-2222-3333-444444444444"),
                    mediaSource = mediaSource(),
                )
            },
        ).awaitAll()

        assertEquals(1, results.count { it is TrackPersistOutcome.Saved })
        assertEquals(1, results.count { it is TrackPersistOutcome.Duplicate })
        assertEquals(1, dao.observeLibrary().first().size)
    }

    @Test
    fun migrationFromOneToTwoPreservesSchemaMetadata() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_1_to_2_test.db"
        val dbPath = context.getDatabasePath(dbName)
        dbPath.parentFile?.mkdirs()
        if (dbPath.exists()) {
            assertTrue(dbPath.delete())
        }

        val legacy = SQLiteDatabase.openOrCreateDatabase(dbPath, null)
        legacy.execSQL("CREATE TABLE `schema_metadata` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))")
        legacy.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)")
        legacy.execSQL(
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) " +
                "VALUES(42, 'cf6e28e5bebad1ad71d0b2c51636ea96')",
        )
        legacy.execSQL("INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '1')")
        legacy.version = 1
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(LyricAutopsyMigrations.MIGRATION_1_2)
            .build()
        try {
            runBlocking {
                val metadata = migrated.schemaMetadataDao().observeAll().first()
                    .first { it.key == "contract_version" }
                assertEquals("1", metadata.value)
                assertTrue(migrated.trackDao().observeLibrary().first().isEmpty())
            }
            val cursor = migrated.openHelper.writableDatabase.query(
                "PRAGMA index_list('tracks')",
                arrayOf(),
            )
            val hasIndexes = cursor.use { it.count > 0 }
            assertTrue(hasIndexes)
        } finally {
            migrated.close()
            if (dbPath.exists()) {
                dbPath.delete()
            }
        }
    }

    private fun track(
        externalUuid: String,
        sourceFingerprint: String = "fingerprint-one",
    ) = TrackEntity(
        externalUuid = externalUuid,
        title = "Midnight Static",
        artist = "Paper Satellites",
        durationMs = 225_000L,
        primaryLanguage = null,
        sourceFingerprint = sourceFingerprint,
        createdAt = 1_700_000_000_000L,
    )

    private fun mediaSource() = MediaSourceEntity(
        trackId = 0L,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = "content://provider/audio/17",
        healthState = MediaHealthState.HEALTHY.storageKey,
        permissionState = "PERSISTED",
        permissionDetail = null,
        createdAt = 1_700_000_000_000L,
    )

    private fun indexNames(table: String): Map<String, Boolean> {
        val result = linkedMapOf<String, Boolean>()
        database.openHelper.writableDatabase.query("PRAGMA index_list('$table')").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val uniqueIndex = cursor.getColumnIndexOrThrow("unique")
            while (cursor.moveToNext()) {
                result[cursor.getString(nameIndex)] = cursor.getInt(uniqueIndex) == 1
            }
        }
        return result
    }

    private fun indexColumns(indexName: String): List<String> {
        val result = mutableListOf<String>()
        database.openHelper.writableDatabase.query("PRAGMA index_info('$indexName')").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                result += cursor.getString(nameIndex)
            }
        }
        return result
    }
}
