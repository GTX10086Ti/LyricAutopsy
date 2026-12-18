package com.lyricautopsy.app.library

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_EXTERNAL
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Ticket 14 / AC1–AC3 through a real Room database: capture target version and
 * recording revision, revalidate owner/active version/original/range/interval/
 * revision inside the apply transaction, keep identical line keys isolated,
 * keep clips from a deleted version (detached pointer, snapshot intact), and
 * prove the saved intervals survive closing and reopening the database file.
 */
@RunWith(AndroidJUnit4::class)
class PracticeClipVersionIsolationDeviceTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var versionDao: LyricVersionDao
    private lateinit var guard: RoomExternalAnnotationApplyGuard

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        stateDao = database.trackLyricStateDao()
        versionDao = database.lyricVersionDao()
        guard = RoomExternalAnnotationApplyGuard(database)
    }

    @After
    fun closeDatabase() {
        if (::database.isInitialized && database.isOpen) database.close()
    }

    @Test
    fun guardWritesSnapshotOnlyForCapturedActiveVersionAndRevision() = runBlocking {
        val song = seedTwoVersionSong()
        val linesA = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA)
        val linesB = lexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
        assertEquals(linesA.single().lineKey, linesB.single().lineKey)
        val targetA = ExternalAnnotationTarget(song.trackId, song.versionA, 3, 20_000L)
        val clipsA = planClips(song.trackId, linesA)
        assertEquals(1, clipsA.size)

        assertEquals(
            ExternalAnnotationApplyResult.Applied,
            guard.apply(clipsA, targetA, linesA),
        )
        var stored = database.practiceClipDao().observeTrackClips(song.trackId).first()
        assertEquals(1, stored.size)
        val savedA = stored.single()
        assertEquals(song.versionA, savedA.sourceVersionUuid)
        assertEquals(linesA.single().lyricLineId, savedA.lyricLineId)
        assertEquals(linesA.single().lineKey, savedA.lineKey)
        assertEquals(linesA.single().lineOrder, savedA.lineOrder)
        assertEquals(linesA.single().normalizedText, savedA.contextText)
        assertEquals("home", savedA.selectedText)
        assertEquals(6, savedA.utf16Start)
        assertEquals(10, savedA.utf16End)
        assertEquals(2_600L, savedA.startMs)
        assertEquals(3_000L, savedA.endMs)
        assertEquals(PRACTICE_CLIP_SOURCE_EXTERNAL, savedA.source)
        assertTrue(savedA.externalUuid.isNotBlank())
        assertNull("live line has no dictionary occurrence", savedA.occurrenceId)

        // Switching the active version makes the captured A target stale.
        assertEquals(1, stateDao.activate(song.trackId, song.versionA, song.versionB))
        val freshA = clipsA.map { it.copy(externalUuid = UUID.randomUUID().toString()) }
        val switched = guard.apply(freshA, targetA, linesA)
        assertTrue(switched is ExternalAnnotationApplyResult.Rejected)
        assertEquals(
            1,
            database.practiceClipDao().observeTrackClips(song.trackId).first().size,
        )

        // The new active version accepts its own captured target.
        val targetB = ExternalAnnotationTarget(song.trackId, song.versionB, 3, 20_000L)
        val clipsB = planClips(song.trackId, linesB)
        assertEquals(ExternalAnnotationApplyResult.Applied, guard.apply(clipsB, targetB, linesB))
        stored = database.practiceClipDao().observeTrackClips(song.trackId).first()
        assertEquals(2, stored.size)

        // A changed recording revision invalidates the captured target.
        val media = trackDao.mediaSourcesForTrack(song.trackId).single()
        trackDao.updateMediaSource(media.copy(recordingRevision = 4))
        val freshB = clipsB.map { it.copy(externalUuid = UUID.randomUUID().toString()) }
        val staleRevision = guard.apply(freshB, targetB, linesB)
        assertTrue(staleRevision is ExternalAnnotationApplyResult.Rejected)
        assertEquals(
            2,
            database.practiceClipDao().observeTrackClips(song.trackId).first().size,
        )

        // Back on A, deleting inactive B detaches its clip pointer (FK SET
        // NULL), keeps every snapshot field and the stale source version UUID.
        assertEquals(1, stateDao.activate(song.trackId, song.versionB, song.versionA))
        assertEquals(1, versionDao.deleteInactive(song.trackId, song.versionB))
        stored = database.practiceClipDao().observeTrackClips(song.trackId).first()
        assertEquals(2, stored.size)
        val survivorB = stored.single { it.sourceVersionUuid == song.versionB }
        assertNull("deleted version line pointer becomes null", survivorB.lyricLineId)
        assertEquals("en|go go home|1", survivorB.lineKey)
        assertEquals("go go home", survivorB.contextText)
        assertEquals("home", survivorB.selectedText)
        assertEquals(2_600L, survivorB.startMs)
        assertEquals(3_000L, survivorB.endMs)

        val clipsAfter = stored
        val activeLinesA = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA)
        val timingA = annotationClipWordTimingSource(
            clipsAfter, PracticeWordTimingSource.Empty, song.versionA,
        ).timingsFor(activeLinesA.single())
        assertEquals("only attached clip A supplies timing", 1, timingA.size)
        // A line snapshot from the deleted version cannot receive its clip's timing.
        val timingForDeletedLine = annotationClipWordTimingSource(
            clipsAfter, PracticeWordTimingSource.Empty, song.versionB,
        ).timingsFor(linesB.single())
        assertTrue(timingForDeletedLine.isEmpty())
    }

    @Test
    fun guardRejectsClipsBeyondLiveRecordingDurationEvenWhenRevisionUnchanged() = runBlocking {
        val song = seedTwoVersionSong()
        val linesA = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA)
        val targetA = ExternalAnnotationTarget(song.trackId, song.versionA, 3, 20_000L)
        val clipsA = planClips(song.trackId, linesA)
        assertEquals(1, clipsA.size)

        // The captured target still says 20 s and the recording revision is
        // unchanged, but the live Song duration is now shorter than 3_000 ms.
        database.openHelper.writableDatabase.execSQL(
            "UPDATE tracks SET durationMs = 2900 WHERE id = ${song.trackId}",
        )
        val result = guard.apply(clipsA, targetA, linesA)
        assertTrue(
            "live duration must reject a clip beyond the recording, got $result",
            result is ExternalAnnotationApplyResult.Rejected,
        )
        assertEquals(
            0,
            database.practiceClipDao().observeTrackClips(song.trackId).first().size,
        )
    }

    @Test
    fun savedClipsAndDetachedSnapshotSurviveClosingAndReopeningTheDatabaseFile() = runBlocking {
        val dbName = "ticket14-clips-${System.nanoTime()}.db"
        try {
            var fileDb = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            var song: SongFixture
            fileDb.openHelper.writableDatabase
            val fileTrackDao = fileDb.trackDao()
            val fileLexemeDao = fileDb.lexemeDao()
            val fileStateDao = fileDb.trackLyricStateDao()
            val fileVersionDao = fileDb.lyricVersionDao()
            song = seedSong(fileTrackDao, fileVersionDao)
            val linesA = fileLexemeDao.lyricLinesForVersion(song.trackId, song.versionA)
            val linesB = fileLexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
            val fileGuard = RoomExternalAnnotationApplyGuard(fileDb)
            val targetA = ExternalAnnotationTarget(song.trackId, song.versionA, 3, 20_000L)
            assertEquals(
                ExternalAnnotationApplyResult.Applied,
                fileGuard.apply(planClips(song.trackId, linesA), targetA, linesA),
            )
            assertEquals(1, fileStateDao.activate(song.trackId, song.versionA, song.versionB))
            val targetB = ExternalAnnotationTarget(song.trackId, song.versionB, 3, 20_000L)
            assertEquals(
                ExternalAnnotationApplyResult.Applied,
                fileGuard.apply(planClips(song.trackId, linesB), targetB, linesB),
            )
            // B is active, so deleting inactive A leaves A's clip detached.
            assertEquals(1, fileVersionDao.deleteInactive(song.trackId, song.versionA))
            fileDb.close()

            fileDb = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            fileDb.openHelper.writableDatabase
            val reopenedDao = fileDb.practiceClipDao()
            val reopenedTrackDao = fileDb.trackDao()
            val reopenedLexemeDao = fileDb.lexemeDao()
            val reopenedVersionDao = fileDb.lyricVersionDao()
            val reopenedGuard = RoomExternalAnnotationApplyGuard(fileDb)
            val reopenedClips = reopenedDao.observeTrackClips(song.trackId).first()
            assertEquals(2, reopenedClips.size)
            val detachedA = reopenedClips.single { it.sourceVersionUuid == song.versionA }
            assertNull(detachedA.lyricLineId)
            assertEquals("en|go go home|1", detachedA.lineKey)
            assertEquals("go go home", detachedA.contextText)
            assertEquals(2_600L, detachedA.startMs)
            assertEquals(3_000L, detachedA.endMs)
            assertEquals(6, detachedA.utf16Start)
            assertEquals(10, detachedA.utf16End)
            assertEquals("home", detachedA.selectedText)

            val activeB = reopenedTrackDao.activeVersionUuidFor(song.trackId)
            assertEquals(song.versionB, activeB)
            val linesBAfter = reopenedLexemeDao.lyricLinesForVersion(song.trackId, song.versionB)
            val timingAfterReopen = annotationClipWordTimingSource(
                reopenedClips, PracticeWordTimingSource.Empty, activeB,
            ).timingsFor(linesBAfter.single())
            assertEquals("attached B clip still supplies B timing", 1, timingAfterReopen.size)
            assertEquals(2_600L, timingAfterReopen.single().startMs)
            assertEquals(3_000L, timingAfterReopen.single().endMs)

            // A clip from the deleted A version cannot be injected into B even
            // though its line key and text are identical; its saved absolute
            // range remains readable for playback.
            val onlyDetached = reopenedClips.filter { it.lyricLineId == null }
            assertTrue(
                annotationClipWordTimingSource(
                    onlyDetached, PracticeWordTimingSource.Empty, activeB,
                ).timingsFor(linesBAfter.single()).isEmpty(),
            )

            // A stale target captured before the version deletion is rejected
            // after reopening and writes no clip.
            val staleClips = planClips(song.trackId, linesA).map {
                it.copy(externalUuid = UUID.randomUUID().toString())
            }
            val stale = reopenedGuard.apply(
                staleClips,
                ExternalAnnotationTarget(song.trackId, song.versionA, 3, 20_000L),
                linesA,
            )
            assertTrue(stale is ExternalAnnotationApplyResult.Rejected)
            assertEquals(2, reopenedDao.observeTrackClips(song.trackId).first().size)
            // Sanity: the reopened version B exists and is owned.
            assertNotNull(reopenedVersionDao.versionFor(song.trackId, song.versionB))
            fileDb.close()
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    /**
     * Ticket 14a / AC3: two valid "go" rows plus an invalid-duration "go" are
     * parsed, planned and applied to a file-backed Room database. The two
     * valid timings keep distinct occurrences in audio order, and after
     * closing and reopening the file the saved UTF-16 offsets still address
     * the two "go" words and feed their exact word timings.
     */
    @Test
    fun repeatedGoOffsetsStayDistinctAndReadableAfterReopeningTheDatabaseFile() = runBlocking {
        val dbName = "ticket14a-go-${System.nanoTime()}.db"
        try {
            var fileDb = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            fileDb.openHelper.writableDatabase
            val song = seedSong(fileDb.trackDao(), fileDb.lyricVersionDao())
            val linesA = fileDb.lexemeDao().lyricLinesForVersion(song.trackId, song.versionA)
            val parsed = ExternalAnnotationFileParser.parse(
                text = """{"version":1,"segments":[
                    {"line":1,"text":"go","startMs":12350,"endMs":12800},
                    {"line":1,"text":"go","startMs":1000,"endMs":1010},
                    {"line":1,"text":"go","startMs":12000,"endMs":12350}
                ]}""",
                lines = linesA,
                durationMs = 20_000L,
            ) as ExternalAnnotationParse.Preview
            val plan = planExternalAnnotationApply(
                rows = parsed.rows,
                lines = linesA,
                trackId = song.trackId,
                existingClips = emptyList(),
                createdAt = 7L,
            )
            assertEquals(2, plan.clips.size)
            assertEquals(1, plan.counts.rejected)
            assertEquals(setOf(0 to 2, 3 to 5),
                plan.clips.map { it.utf16Start to it.utf16End }.toSet())
            assertEquals(0, plan.clips.single { it.startMs == 12_000L }.utf16Start)
            assertEquals(3, plan.clips.single { it.startMs == 12_350L }.utf16Start)
            val target = ExternalAnnotationTarget(song.trackId, song.versionA, 3, 20_000L)
            assertEquals(
                ExternalAnnotationApplyResult.Applied,
                RoomExternalAnnotationApplyGuard(fileDb).apply(plan.clips, target, linesA),
            )
            assertEquals(2, fileDb.practiceClipDao().observeTrackClips(song.trackId).first().size)
            fileDb.close()

            fileDb = Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
                .allowMainThreadQueries()
                .build()
            fileDb.openHelper.writableDatabase
            val reopenedClips = fileDb.practiceClipDao().observeTrackClips(song.trackId).first()
            assertEquals(2, reopenedClips.size)
            val reopenedLine = fileDb.lexemeDao()
                .lyricLinesForVersion(song.trackId, song.versionA).single()
            assertEquals("go go home", reopenedLine.normalizedText)
            val earlyClip = reopenedClips.single { it.startMs == 12_000L }
            val lateClip = reopenedClips.single { it.startMs == 12_350L }
            assertEquals("go", earlyClip.selectedText)
            assertEquals("go", lateClip.selectedText)
            assertEquals(0, earlyClip.utf16Start)
            assertEquals(2, earlyClip.utf16End)
            assertEquals(3, lateClip.utf16Start)
            assertEquals(5, lateClip.utf16End)
            assertEquals(song.versionA, earlyClip.sourceVersionUuid)
            assertEquals(song.versionA, lateClip.sourceVersionUuid)
            assertEquals("go",
                reopenedLine.normalizedText.substring(earlyClip.utf16Start!!, earlyClip.utf16End!!))
            assertEquals("go",
                reopenedLine.normalizedText.substring(lateClip.utf16Start!!, lateClip.utf16End!!))
            val timings = annotationClipWordTimingSource(
                reopenedClips, PracticeWordTimingSource.Empty, song.versionA,
            ).timingsFor(reopenedLine)
            assertEquals(2, timings.size)
            assertEquals(12_000L, timings.single { it.utf16Start == 0 }.startMs)
            assertEquals(12_350L, timings.single { it.utf16Start == 0 }.endMs)
            assertEquals(12_350L, timings.single { it.utf16Start == 3 }.startMs)
            assertEquals(12_800L, timings.single { it.utf16Start == 3 }.endMs)
            fileDb.close()
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    private suspend fun planClips(
        trackId: Long,
        lines: List<LyricLineEntity>,
    ): List<PracticeClipEntity> {
        val parsed = ExternalAnnotationFileParser.parse(
            text = """{"version":1,"segments":[{"line":1,"text":"home","startMs":2600,"endMs":3000}]}""",
            lines = lines,
            durationMs = 20_000L,
        ) as ExternalAnnotationParse.Preview
        return planExternalAnnotationApply(
            rows = parsed.rows,
            lines = lines,
            trackId = trackId,
            existingClips = emptyList(),
            createdAt = 10L,
        ).clips
    }

    private suspend fun seedTwoVersionSong(): SongFixture =
        seedSong(trackDao, versionDao)

    private suspend fun seedSong(
        tracks: TrackDao,
        versions: LyricVersionDao,
    ): SongFixture {
        val stamp = System.nanoTime()
        val trackId = tracks.insertTrack(
            TrackEntity(
                externalUuid = "uuid-t14-$stamp",
                title = "Ticket 14 Two Versions",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fingerprint-t14-$stamp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionA = requireNotNull(tracks.activeVersionUuidFor(trackId))
        val versionB = versions.createVersion(
            trackId = trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        val keys = listOf("en|go go home|1")
        tracks.insertLyricLinesForVersion(
            trackId,
            versionA,
            listOf(line(trackId, versionA, keys[0], 1, "go go home", 2_000L)),
        )
        tracks.insertLyricLinesForVersion(
            trackId,
            versionB,
            listOf(line(trackId, versionB, keys[0], 1, "go go home", 2_000L)),
        )
        tracks.insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://media/t14-$stamp",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED",
                permissionDetail = null,
                createdAt = 0L,
                recordingRevision = 3,
            ),
        )
        return SongFixture(trackId, versionA, versionB)
    }

    private fun line(
        trackId: Long,
        versionUuid: String,
        key: String,
        order: Int,
        text: String,
        start: Long,
    ) = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineKey = key,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[$start]$text",
        startTimeMs = start,
        endTimeMs = start + 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = com.lyricautopsy.app.data.LyricLineValidityState.VALID.storageKey,
    )

    private data class SongFixture(
        val trackId: Long,
        val versionA: String,
        val versionB: String,
    )
}
