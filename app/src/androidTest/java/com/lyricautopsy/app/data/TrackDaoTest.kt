package com.lyricautopsy.app.data

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.library.LyricLineImportMapper
import com.lyricautopsy.app.library.TrackImportRepositoryImpl
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun relinkPreviewCountsVersionedLinesAndEqualTimeClipsThenKeepsRowsOnRestore() = runBlocking {
        val trackId = dao.insertTrackWithMediaSource(track("eeeeeeee-1111-2222-3333-444444444444"), mediaSource())
        val primary = dao.mediaSourcesForTrack(trackId).first()
        val extra = primary.copy(mediaSourceId = 0, locator = "content://provider/audio/extra")
        dao.insertMediaSource(extra)
        val versionB = LyricVersionEntity("version-b", trackId, "B", null, null, false, "NONE", null, "fp-b", 1_700_000_000_001)
        dao.insertLyricVersion(versionB)
        fun line(version: String, order: Int, start: Long, end: Long) = LyricLineEntity(
            trackId = trackId, versionUuid = version, lineOrder = order, rawStartTimeMs = start,
            rawEndTimeMs = end, rawLineNumber = order, rawText = "line", startTimeMs = start,
            endTimeMs = end, timingSource = "RAW", normalizedText = "line", language = null,
            inlineTimingMs = null, validityState = LyricLineValidityState.VALID.storageKey,
        )
        dao.insertLyricLinesForVersion(trackId, versionB.versionUuid, listOf(line(versionB.versionUuid, 1, 7_000, 8_000)))
        val legacyVersionUuid = "eeeeeeee-1111-2222-3333-444444444444"
        dao.insertLyricLinesForVersion(trackId, legacyVersionUuid, listOf(line(legacyVersionUuid, 1, 1_000, 2_000)))
        val clip = PracticeClipEntity(
            externalUuid = "clip-relink", trackId = trackId, sourceVersionUuid = versionB.versionUuid,
            lyricLineId = null, lineKey = "line", lineOrder = 1, contextText = "line", occurrenceId = null,
            utf16Start = null, utf16End = null, selectedText = null, name = "clip", startMs = 7_000,
            endMs = 8_000, source = PRACTICE_CLIP_SOURCE_SONG, estimated = false, createdAt = 1_700_000_000_002,
        )
        database.practiceClipDao().insert(clip)
        val repo = TrackImportRepositoryImpl(dao, RelinkTestEnvironment)
        val shorter = AudioImportDraft("content://provider/audio/short", "short.mp3", AudioUriPermissionState.Persisted, 5_000)
        val preview = requireNotNull(repo.previewRelink(trackId, shorter))
        assertEquals(1, preview.impact.unavailableLines)
        assertEquals(1, preview.impact.unavailableClips)
        // Cancel is no write: the captured source and all duplicate-time clip endpoints survive.
        assertEquals(primary, dao.mediaSourcesForTrack(trackId).first())
        assertEquals(7_000L, database.practiceClipDao().observeTrackClips(trackId).first().single().startMs)
        val success = repo.confirmRelink(preview, shorter)
        assertTrue(success is com.lyricautopsy.app.library.TrackRelinkResult.Success)
        assertEquals(5_000L, dao.observeLibrary().first().single().durationMs)
        val restoredPreview = requireNotNull(repo.previewRelink(trackId, shorter.copy(uriString = "content://provider/audio/original", durationMs = 225_000)))
        assertEquals(0, restoredPreview.impact.unavailableLines)
        assertEquals(0, restoredPreview.impact.unavailableClips)
        assertTrue(repo.confirmRelink(restoredPreview, shorter.copy(uriString = "content://provider/audio/original", durationMs = 225_000)) is com.lyricautopsy.app.library.TrackRelinkResult.Success)
        assertEquals(2, dao.mediaSourcesForTrack(trackId).size)
        assertEquals(7_000L, database.practiceClipDao().observeTrackClips(trackId).first().single().startMs)
    }

    @Test
    fun fileBackedRelinkRejectsStaleRevisionInsertsWhenAbsentPersistsUnknownDurationAfterReopen(): Unit = runBlocking {
        database.close()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "ticket25-relink-${System.nanoTime()}.db"
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries().build()
        dao = database.trackDao()
        val uuid = "ffffeeee-1111-2222-3333-444444444444"
        val trackId = dao.insertTrackWithMediaSource(track(uuid), mediaSource())
        val repository = TrackImportRepositoryImpl(dao, RelinkTestEnvironment)
        val firstCandidate = AudioImportDraft("content://provider/audio/first", "first.mp3", AudioUriPermissionState.Persisted, 90_000L)
        val preview = requireNotNull(repository.previewRelink(trackId, firstCandidate))
        val oldSource = dao.mediaSourcesForTrack(trackId).first()
        dao.updateMediaSource(oldSource.copy(recordingRevision = oldSource.recordingRevision + 1))
        val stale = repository.confirmRelink(preview, firstCandidate)
        assertTrue(stale is com.lyricautopsy.app.library.TrackRelinkResult.Rejected)
        assertEquals(oldSource.locator, dao.mediaSourcesForTrack(trackId).first().locator)

        database.openHelper.writableDatabase.execSQL("DELETE FROM media_sources WHERE trackId = ?", arrayOf(trackId))
        val noSourceCandidate = AudioImportDraft("content://provider/audio/no-duration", "unknown.mp3", AudioUriPermissionState.Persisted, null)
        val absentPreview = requireNotNull(repository.previewRelink(trackId, noSourceCandidate))
        assertNull(absentPreview.expectedPrimary)
        assertTrue(repository.confirmRelink(absentPreview, noSourceCandidate) is com.lyricautopsy.app.library.TrackRelinkResult.Success)
        assertEquals(null, dao.observeLibrary().first().single().durationMs)
        assertEquals(1, dao.mediaSourcesForTrack(trackId).single().recordingRevision)
        val insertedSourceId = dao.mediaSourcesForTrack(trackId).single().mediaSourceId
        database.close()
        database = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, name)
            .allowMainThreadQueries().build()
        dao = database.trackDao()
        assertEquals(null, dao.observeLibrary().first().single().durationMs)
        val reopened = dao.mediaSourcesForTrack(trackId).single()
        assertEquals("content://provider/audio/no-duration", reopened.locator)
        assertEquals(insertedSourceId, reopened.mediaSourceId)
        context.deleteDatabase(name)
        Unit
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
    fun persistIfAbsentWritesLyricLinesAvailableToTrackDetail() = runBlocking {
        val parsed = listOf(
            ParsedLyricLine(1_000L, "Hello", "[00:01.00]Hello", 1),
            ParsedLyricLine(3_000L, "World", "[00:03.00]World", 2),
            ParsedLyricLine(5_000L, "Again", "[00:05.00]Again", 3),
        )
        val outcome = dao.persistIfAbsent(
            track = track(externalUuid = "11111111-1111-2222-3333-444444444444")
                .copy(durationMs = 8_000L),
            mediaSource = mediaSource(),
            lyricLines = LyricLineImportMapper.map(parsed, durationMs = 8_000L),
        )
        val trackId = (outcome as TrackPersistOutcome.Saved).trackId

        val stored = dao.observeLyricLines(trackId).first()
        assertEquals(listOf(1, 2, 3), stored.map { it.lineOrder })
        assertEquals("[00:01.00]Hello", stored[0].rawText)
        assertEquals("Hello", stored[0].normalizedText)
        assertEquals(1_000L, stored[0].rawStartTimeMs)
        assertEquals(3_000L, stored[0].endTimeMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, stored[0].timingSource)
        assertEquals(8_000L, stored[2].endTimeMs)
        assertTrue(stored.all { it.validityState == LyricLineValidityState.VALID.storageKey })

        val contexts = dao.observeLyricLineContexts(trackId).first()
        assertEquals(3, contexts.size)
        assertNull(contexts[0].previous)
        assertEquals("World", contexts[0].next?.normalizedText)
        assertEquals("Hello", contexts[1].previous?.normalizedText)
        assertEquals("Again", contexts[1].next?.normalizedText)
        assertEquals("World", contexts[2].previous?.normalizedText)
        assertNull(contexts[2].next)
    }

    @Test
    fun finalLyricLineNeverExceedsTrackDuration() = runBlocking {
        val parsed = listOf(
            ParsedLyricLine(
                startTimeMs = 7_000L,
                text = "Fade",
                rawLine = "[00:07.00]<00:09.00>Fade",
                lineNumber = 1,
                inlineTimingMs = listOf(9_000L),
            ),
        )
        val outcome = dao.persistIfAbsent(
            track = track(externalUuid = "22222222-1111-2222-3333-444444444444")
                .copy(durationMs = 8_000L),
            mediaSource = mediaSource(),
            lyricLines = LyricLineImportMapper.map(parsed, durationMs = 8_000L),
        )
        val trackId = (outcome as TrackPersistOutcome.Saved).trackId

        val line = dao.observeLyricLines(trackId).first().single()
        // Word timing never lands in raw: only an explicit LRC line end could.
        assertNull(line.rawEndTimeMs)
        assertEquals(8_000L, line.endTimeMs)
        assertEquals("9000", line.inlineTimingMs)
        assertEquals(LyricTimingSource.DERIVED.storageKey, line.timingSource)
        assertEquals(LyricLineValidityState.INVALID_TIMING.storageKey, line.validityState)
    }

    @Test
    fun failedLyricInsertRollsBackAllImportTablesAndRetryWritesOnce() = runBlocking {
        val unrelatedUuid = "55555555-1111-2222-3333-444444444444"
        val unrelatedId = (dao.persistIfAbsent(
            track = track(
                externalUuid = unrelatedUuid,
                sourceFingerprint = "unrelated-fingerprint",
            ),
            mediaSource = mediaSource().copy(locator = "content://provider/audio/unrelated"),
            lyricLines = LyricLineImportMapper.map(
                listOf(ParsedLyricLine(1_000L, "Unrelated", "[00:01.00]Unrelated", 1)),
                durationMs = 225_000L,
            ),
        ) as TrackPersistOutcome.Saved).trackId
        val beforeTracks = countRows("tracks")
        val beforeMediaSources = countRows("media_sources")
        val beforeLyricLines = countRows("lyric_lines")

        val failedUuid = "66666666-1111-2222-3333-444444444444"
        val failedFingerprint = "failed-lyric-fingerprint"
        val failedTrack = track(externalUuid = failedUuid, sourceFingerprint = failedFingerprint)
        val failedMedia = mediaSource().copy(locator = "content://provider/audio/failed-lyrics")
        val retryableLines = LyricLineImportMapper.map(
            listOf(ParsedLyricLine(2_000L, "Retryable", "[00:02.00]Retryable", 1)),
            durationMs = 225_000L,
        )
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_lyric_insert BEFORE INSERT ON lyric_lines " +
                "BEGIN SELECT RAISE(ABORT, 'forced lyric failure'); END",
        )

        try {
            dao.persistIfAbsent(failedTrack, failedMedia, retryableLines)
            fail("Expected the forced lyric-line insert failure")
        } catch (_: SQLiteException) {
            assertEquals(beforeTracks, countRows("tracks"))
            assertEquals(beforeMediaSources, countRows("media_sources"))
            assertEquals(beforeLyricLines, countRows("lyric_lines"))
            assertEquals(0, countRows("tracks", "externalUuid = ?", failedUuid))
            assertEquals(0, countRows("media_sources", "locator = ?", failedMedia.locator))
            assertEquals(0, countRows("lyric_lines", "rawText = ?", "[00:02.00]Retryable"))
            assertEquals(unrelatedId, dao.findByExternalUuid(unrelatedUuid)?.trackId)
            assertEquals(1, dao.mediaSourcesForTrack(unrelatedId).size)
            assertEquals(1, dao.observeLyricLines(unrelatedId).first().size)
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_lyric_insert")
        }

        val retry = dao.persistIfAbsent(failedTrack, failedMedia, retryableLines)
        assertTrue(retry is TrackPersistOutcome.Saved)
        val retryId = (retry as TrackPersistOutcome.Saved).trackId
        assertEquals(beforeTracks + 1, countRows("tracks"))
        assertEquals(beforeMediaSources + 1, countRows("media_sources"))
        assertEquals(beforeLyricLines + 1, countRows("lyric_lines"))
        assertEquals(
            1,
            countRows(
                "tracks",
                "externalUuid = ? AND sourceFingerprint = ?",
                failedUuid,
                failedFingerprint,
            ),
        )
        assertEquals(1, dao.mediaSourcesForTrack(retryId).size)
        assertEquals(1, dao.observeLyricLines(retryId).first().size)
        assertEquals(unrelatedId, dao.findByExternalUuid(unrelatedUuid)?.trackId)
    }

    @Test
    fun failedMediaInsertRollsBackTrackAndRetryWritesOnce() = runBlocking {
        val failedUuid = "77777777-1111-2222-3333-444444444444"
        val failedFingerprint = "failed-media-fingerprint"
        val failedTrack = track(externalUuid = failedUuid, sourceFingerprint = failedFingerprint)
        val failedMedia = mediaSource().copy(locator = "content://provider/audio/failed-media")
        val retryableLines = LyricLineImportMapper.map(
            listOf(
                ParsedLyricLine(1_000L, "First", "[00:01.00]First", 1),
                ParsedLyricLine(3_000L, "Second", "[00:03.00]Second", 2),
            ),
            durationMs = 225_000L,
        )
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_media_insert BEFORE INSERT ON media_sources " +
                "BEGIN SELECT RAISE(ABORT, 'forced media failure'); END",
        )

        try {
            dao.persistIfAbsent(failedTrack, failedMedia, retryableLines)
            fail("Expected the forced media-source insert failure")
        } catch (_: SQLiteException) {
            assertEquals(0, countRows("tracks"))
            assertEquals(0, countRows("media_sources"))
            assertEquals(0, countRows("lyric_lines"))
            assertEquals(0, countRows("tracks", "externalUuid = ?", failedUuid))
            assertEquals(0, countRows("media_sources", "locator = ?", failedMedia.locator))
        } finally {
            database.openHelper.writableDatabase.execSQL("DROP TRIGGER IF EXISTS fail_media_insert")
        }

        val retry = dao.persistIfAbsent(failedTrack, failedMedia, retryableLines)
        assertTrue(retry is TrackPersistOutcome.Saved)
        val retryId = (retry as TrackPersistOutcome.Saved).trackId
        assertEquals(1, countRows("tracks"))
        assertEquals(1, countRows("media_sources"))
        assertEquals(2, countRows("lyric_lines"))
        assertEquals(1, countRows("tracks", "externalUuid = ?", failedUuid))
        assertEquals(1, dao.mediaSourcesForTrack(retryId).size)
        assertEquals(2, dao.observeLyricLines(retryId).first().size)
    }

    @Test
    fun relinkUpdatesOnlyMediaSourceAndPreservesIdentityAndLyrics() = runBlocking {
        val stableUuid = "88888888-1111-2222-3333-444444444444"
        val outcome = dao.persistIfAbsent(
            track = track(externalUuid = stableUuid),
            mediaSource = mediaSource(),
            lyricLines = LyricLineImportMapper.map(
                listOf(ParsedLyricLine(2_000L, "Relink", "[00:02.00]Relink", 1)),
                durationMs = 225_000L,
            ),
        ) as TrackPersistOutcome.Saved
        val trackId = outcome.trackId
        val trackBefore = dao.findByExternalUuid(stableUuid)!!
        val linesBefore = dao.observeLyricLines(trackId).first()
        val source = dao.mediaSourcesForTrack(trackId).single()
        val relinkedUri = "content://provider/audio/relinked"

        dao.updateMediaSource(
            source.copy(
                locator = relinkedUri,
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
            ),
        )

        assertEquals(trackBefore, dao.findByExternalUuid(stableUuid))
        assertEquals(linesBefore, dao.observeLyricLines(trackId).first())
        assertEquals(1, dao.mediaSourcesForTrack(trackId).size)
        assertEquals(relinkedUri, dao.observeMediaSource(trackId).first()?.locator)
        assertEquals(
            MediaHealthState.HEALTHY.storageKey,
            dao.observeMediaSource(trackId).first()?.healthState,
        )
        assertEquals(1, dao.observeLibrary().first().size)
    }

    @Test
    fun stalePermissionRefreshWritesVisibleHealthState() = runBlocking {
        val environment = object : AudioImportEnvironment {
            override fun resolveDisplayName(uriString: String): String = "unused"
            override fun persistReadPermission(uriString: String) = Unit
            override fun hasPersistedReadPermission(uriString: String): Boolean = false
        }
        val repository = TrackImportRepositoryImpl(dao, environment)
        val outcome = dao.persistIfAbsent(
            track = track(externalUuid = "99999999-2222-3333-4444-555555555555"),
            mediaSource = mediaSource(),
        ) as TrackPersistOutcome.Saved

        val snapshot = repository.refreshMediaHealth(outcome.trackId)

        assertEquals(MediaHealthState.STALE_PERMISSION, snapshot?.healthState)
        assertTrue(snapshot?.detail?.contains("重新关联") == true)
        assertEquals(
            MediaHealthState.STALE_PERMISSION.storageKey,
            dao.observeMediaSource(outcome.trackId).first()?.healthState,
        )
        assertEquals(
            MediaHealthState.STALE_PERMISSION.storageKey,
            dao.observeLibrary().first().single().mediaHealthState,
        )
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
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_1_2,
                LyricAutopsyMigrations.MIGRATION_2_3,
                LyricAutopsyMigrations.MIGRATION_3_4,
                LyricAutopsyMigrations.MIGRATION_4_5,
                LyricAutopsyMigrations.MIGRATION_5_6,
                LyricAutopsyMigrations.MIGRATION_6_7,
                LyricAutopsyMigrations.MIGRATION_7_8,
                LyricAutopsyMigrations.MIGRATION_8_9,
                LyricAutopsyMigrations.MIGRATION_9_10,
                LyricAutopsyMigrations.MIGRATION_10_11,
                LyricAutopsyMigrations.MIGRATION_11_12,
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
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

    @Test
    fun migrationFromTwoToThreePreservesExistingLibraryData() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_2_to_3_test.db"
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
                "VALUES(42, 'b90e9aafa9468ac47e7c25c700f27621')",
        )
        legacy.execSQL(
            "CREATE TABLE `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `title` TEXT, `artist` TEXT, " +
                "`durationMs` INTEGER, `primaryLanguage` TEXT, " +
                "`sourceFingerprint` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_tracks_external_uuid` ON `tracks` (`externalUuid`)",
        )
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_tracks_source_fingerprint` ON `tracks` (`sourceFingerprint`)",
        )
        legacy.execSQL(
            "CREATE TABLE `media_sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackId` INTEGER NOT NULL, `sourceKind` TEXT NOT NULL, `locator` TEXT NOT NULL, " +
                "`healthState` TEXT NOT NULL, `permissionState` TEXT NOT NULL, " +
                "`permissionDetail` TEXT, `createdAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        legacy.execSQL("CREATE INDEX `index_media_sources_trackId` ON `media_sources` (`trackId`)")
        legacy.execSQL(
            "INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '2')",
        )
        legacy.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES(1, '33333333-1111-2222-3333-444444444444', 'Legacy Song', " +
                "'Legacy Artist', 180000, 'en', 'legacy-fingerprint', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `media_sources` (`trackId`, `sourceKind`, `locator`, `healthState`, " +
                "`permissionState`, `permissionDetail`, `createdAt`) " +
                "VALUES(1, 'LOCAL_FILE', 'content://provider/audio/legacy', 'HEALTHY', " +
                "'PERSISTED', NULL, 1700000000000)",
        )
        legacy.version = 2
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_2_3,
                LyricAutopsyMigrations.MIGRATION_3_4,
                LyricAutopsyMigrations.MIGRATION_4_5,
                LyricAutopsyMigrations.MIGRATION_5_6,
                LyricAutopsyMigrations.MIGRATION_6_7,
                LyricAutopsyMigrations.MIGRATION_7_8,
                LyricAutopsyMigrations.MIGRATION_8_9,
                LyricAutopsyMigrations.MIGRATION_9_10,
                LyricAutopsyMigrations.MIGRATION_10_11,
                LyricAutopsyMigrations.MIGRATION_11_12,
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
            .build()
        try {
            runBlocking {
                val library = migrated.trackDao().observeLibrary().first().single()
                assertEquals(1L, library.trackId)
                assertEquals("33333333-1111-2222-3333-444444444444", library.externalUuid)
                assertEquals("Legacy Song", library.title)
                assertEquals("en", library.primaryLanguage)
                assertEquals(1, migrated.trackDao().mediaSourcesForTrack(1L).size)
                assertTrue(migrated.trackDao().observeLyricLines(1L).first().isEmpty())
                val metadata = migrated.schemaMetadataDao().observeAll().first()
                    .first { it.key == "contract_version" }
                assertEquals("2", metadata.value)
            }
            assertTrue(
                indexNames(migrated, "lyric_lines")
                    .containsKey("index_lyric_lines_versionUuid_lineKey"),
            )
            assertTrue(
                indexNames(migrated, "lyric_lines")
                    .containsKey("index_lyric_lines_trackId_versionUuid_lineOrder"),
            )
        } finally {
            migrated.close()
            if (dbPath.exists()) {
                dbPath.delete()
            }
        }
    }

    @Test
    fun trackPrimaryLanguageAndLineLanguagesStayIndependent() = runBlocking {
        val uuid = "aaaabbbb-1111-2222-3333-444444444444"
        val parsed = listOf(
            ParsedLyricLine(
                startTimeMs = 1_000L,
                text = "Hello world",
                rawLine = "[00:01.00]Hello world",
                lineNumber = 1,
                lineLanguage = "en",
            ),
            ParsedLyricLine(
                startTimeMs = 3_000L,
                text = "こんにちは",
                rawLine = "[00:03.00]こんにちは",
                lineNumber = 2,
                lineLanguage = "ja",
            ),
        )
        val outcome = dao.persistIfAbsent(
            track = track(externalUuid = uuid).copy(
                primaryLanguage = "ja",
                isMixedLanguage = true,
            ),
            mediaSource = mediaSource(),
            lyricLines = LyricLineImportMapper.map(parsed, durationMs = 225_000L),
        )
        val trackId = (outcome as TrackPersistOutcome.Saved).trackId
        val storedTrack = dao.findByExternalUuid(uuid)!!

        // Track primary, line, and (future) occurrence language are three layers.
        // The track says "ja" while line 1 is English, so line values are not
        // copies of the song-level language.
        assertEquals("ja", storedTrack.primaryLanguage)
        assertTrue(storedTrack.isMixedLanguage)
        assertEquals("ja", dao.observeLibrary().first().single().primaryLanguage)
        assertTrue(dao.observeLibrary().first().single().isMixedLanguage)
        assertEquals(
            listOf("en", "ja"),
            dao.observeLyricLines(trackId).first().map { it.language },
        )
    }

    @Test
    fun migrationFromThreeToFourPreservesTracksAndLyricsAndAddsLanguagePacks() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "migration_3_to_4_test.db"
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
                "VALUES(42, '271a5c016dec88df5c3f49a0d40ea86b')",
        )
        legacy.execSQL(
            "CREATE TABLE `tracks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`externalUuid` TEXT NOT NULL, `title` TEXT, `artist` TEXT, " +
                "`durationMs` INTEGER, `primaryLanguage` TEXT, " +
                "`sourceFingerprint` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)",
        )
        legacy.execSQL("CREATE UNIQUE INDEX `index_tracks_external_uuid` ON `tracks` (`externalUuid`)")
        legacy.execSQL(
            "CREATE UNIQUE INDEX `index_tracks_source_fingerprint` ON `tracks` (`sourceFingerprint`)",
        )
        legacy.execSQL(
            "CREATE TABLE `media_sources` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackId` INTEGER NOT NULL, `sourceKind` TEXT NOT NULL, `locator` TEXT NOT NULL, " +
                "`healthState` TEXT NOT NULL, `permissionState` TEXT NOT NULL, " +
                "`permissionDetail` TEXT, `createdAt` INTEGER NOT NULL, " +
                "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        legacy.execSQL("CREATE INDEX `index_media_sources_trackId` ON `media_sources` (`trackId`)")
        legacy.execSQL(
            "CREATE TABLE `lyric_lines` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`trackId` INTEGER NOT NULL, `lineOrder` INTEGER NOT NULL, " +
                "`rawStartTimeMs` INTEGER NOT NULL, `rawEndTimeMs` INTEGER, " +
                "`rawLineNumber` INTEGER NOT NULL, `rawText` TEXT NOT NULL, " +
                "`startTimeMs` INTEGER NOT NULL, `endTimeMs` INTEGER NOT NULL, " +
                "`timingSource` TEXT NOT NULL, `normalizedText` TEXT NOT NULL, " +
                "`language` TEXT, `inlineTimingMs` TEXT, `validityState` TEXT NOT NULL, " +
                "FOREIGN KEY(`trackId`) REFERENCES `tracks`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
        )
        legacy.execSQL("CREATE INDEX `index_lyric_lines_trackId` ON `lyric_lines` (`trackId`)")
        legacy.execSQL("CREATE INDEX `index_lyric_lines_lineOrder` ON `lyric_lines` (`lineOrder`)")
        legacy.execSQL(
            "INSERT INTO `schema_metadata` (`key`, `value`) VALUES ('contract_version', '3')",
        )
        legacy.execSQL(
            "INSERT INTO `tracks` (`id`, `externalUuid`, `title`, `artist`, `durationMs`, " +
                "`primaryLanguage`, `sourceFingerprint`, `createdAt`) " +
                "VALUES(1, '44444444-1111-2222-3333-444444444444', 'Legacy Song', " +
                "'Legacy Artist', 180000, 'ja', 'legacy-fingerprint-3', 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `media_sources` (`trackId`, `sourceKind`, `locator`, `healthState`, " +
                "`permissionState`, `permissionDetail`, `createdAt`) " +
                "VALUES(1, 'LOCAL_FILE', 'content://provider/audio/legacy3', 'HEALTHY', " +
                "'PERSISTED', NULL, 1700000000000)",
        )
        legacy.execSQL(
            "INSERT INTO `lyric_lines` (`trackId`, `lineOrder`, `rawStartTimeMs`, " +
                "`rawEndTimeMs`, `rawLineNumber`, `rawText`, `startTimeMs`, `endTimeMs`, " +
                "`timingSource`, `normalizedText`, `language`, `inlineTimingMs`, `validityState`) " +
                "VALUES(1, 1, 1000, NULL, 1, '[00:01.00]Hello', 1000, 3000, 'DERIVED', " +
                "'Hello', 'en', NULL, 'VALID')",
        )
        legacy.version = 3
        legacy.close()

        val migrated = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .addMigrations(
                LyricAutopsyMigrations.MIGRATION_3_4,
                LyricAutopsyMigrations.MIGRATION_4_5,
                LyricAutopsyMigrations.MIGRATION_5_6,
                LyricAutopsyMigrations.MIGRATION_6_7,
                LyricAutopsyMigrations.MIGRATION_7_8,
                LyricAutopsyMigrations.MIGRATION_8_9,
                LyricAutopsyMigrations.MIGRATION_9_10,
                LyricAutopsyMigrations.MIGRATION_10_11,
                LyricAutopsyMigrations.MIGRATION_11_12,
                LyricAutopsyMigrations.MIGRATION_12_13,
                LyricAutopsyMigrations.MIGRATION_13_14,
                LyricAutopsyMigrations.MIGRATION_14_15,
                LyricAutopsyMigrations.MIGRATION_15_16,
            )
            .build()
        try {
            runBlocking {
                val library = migrated.trackDao().observeLibrary().first().single()
                assertEquals("Legacy Song", library.title)
                assertEquals("ja", library.primaryLanguage)
                // New column defaults to 0, preserving "not a mixed song".
                assertEquals(false, library.isMixedLanguage)
                val lines = migrated.trackDao().observeLyricLines(1L).first()
                assertEquals(listOf("en"), lines.map { it.language })
                // Descriptors are seeded by the repository, not the migration.
                assertTrue(migrated.languagePackDao().packs().isEmpty())
                val metadata = migrated.schemaMetadataDao().observeAll().first()
                    .first { it.key == "contract_version" }
                assertEquals("3", metadata.value)
            }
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

    private fun countRows(
        table: String,
        where: String? = null,
        vararg args: String,
    ): Int {
        val sql = if (where == null) {
            "SELECT COUNT(*) FROM `$table`"
        } else {
            "SELECT COUNT(*) FROM `$table` WHERE $where"
        }
        database.openHelper.writableDatabase
            .query(sql, args.toList().toTypedArray())
            .use { cursor ->
                assertTrue(cursor.moveToFirst())
                return cursor.getInt(0)
            }
    }

    private fun indexNames(table: String): Map<String, Boolean> = indexNames(database, table)

    private fun indexNames(db: LyricAutopsyDatabase, table: String): Map<String, Boolean> {
        val result = linkedMapOf<String, Boolean>()
        db.openHelper.writableDatabase.query("PRAGMA index_list('$table')").use { cursor ->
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

private object RelinkTestEnvironment : AudioImportEnvironment {
    override fun resolveDisplayName(uriString: String) = "test.mp3"
    override fun persistReadPermission(uriString: String) = Unit
    override fun hasPersistedReadPermission(uriString: String) = true
}
