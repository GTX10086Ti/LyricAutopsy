package com.lyricautopsy.app.library

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.PracticeClipDao
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 14 / AC2–AC3 on device: the external annotation preview captures its
 * target version and recording revision; switching version or relinking the
 * recording discards the pending preview and no stale work can attach to the
 * new version. Applying on the same active version writes the complete clip
 * snapshot; after switching to a second version with an identical line key and
 * text, the old clip no longer supplies word timing but still plays its saved
 * absolute interval from the Song-wide clip list.
 */
@RunWith(AndroidJUnit4::class)
class ExternalAnnotationVersionSwitchDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var versionDao: LyricVersionDao
    private lateinit var playback: RecordingPlayback
    private lateinit var mediaFlow: MutableStateFlow<MediaSourceEntity?>
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        stateDao = database.trackLyricStateDao()
        versionDao = database.lyricVersionDao()
        playback = RecordingPlayback()
        mediaFlow = MutableStateFlow(null)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun switchingVersionClosesPendingPreviewAndLateResultCannotAttachToNewVersion() {
        val fixture = runBlocking { seedTwoVersionSong() }
        mediaFlow.value = runBlocking { trackDao.mediaSourcesForTrack(fixture.trackId).single() }
        var pendingRead: ((ExternalAnnotationFileRead) -> Unit)? = null
        val source = ExternalAnnotationDocumentSource { callback -> pendingRead = callback }
        render(fixture.trackId, source)

        openImportDialog()
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue("picker must be waiting for a file", pendingRead != null)

        // Switch the active version through Ticket 19's management source
        // while the preview is still open.
        runBlocking {
            val switchSource = RoomLyricVersionManagementSource(
                versionDao,
                stateDao,
            )
            assertEquals(
                LyricVersionSwitchOutcome.Switched(fixture.versionB, "Version B"),
                switchSource.switchVersion(fixture.trackId, fixture.versionA, fixture.versionB),
            )
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("external_annotation_dialog")
                .fetchSemanticsNodes().isEmpty()
        }
        // Deliver the late preview result after the switch: nothing may attach
        // to version B or be written for version A.
        val late = pendingRead
        composeRule.runOnUiThread {
            late?.invoke(ExternalAnnotationFileRead.Text(homeJson()))
        }
        composeRule.waitForIdle()
        assertTrue(runBlocking {
            database.practiceClipDao().observeTrackClips(fixture.trackId).first()
        }.isEmpty())

        // Reopening the preview on B starts clean: no stale rows or counts.
        openImportDialog()
        assertTrue(composeRule.onAllNodesWithTag("external_pending_count")
            .fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("external_apply")
            .fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun mountedDialogRejectsLatePickerResultAfterPropsSwitchToNewVersionOrRevision() {
        val fixture = runBlocking { seedTwoVersionSong() }
        val linesA = runBlocking {
            lexemeDao.lyricLinesForVersion(fixture.trackId, fixture.versionA)
        }
        val versionState = mutableStateOf(fixture.versionA)
        val revisionState = mutableStateOf(3)
        var pendingRead: ((ExternalAnnotationFileRead) -> Unit)? = null
        val source = ExternalAnnotationDocumentSource { callback -> pendingRead = callback }
        var guardCalls = 0
        val guard = ExternalAnnotationApplyGuard { _, _, _ ->
            guardCalls += 1
            ExternalAnnotationApplyResult.Applied
        }
        var daoWrites = 0
        val countingDao = object : PracticeClipDao by database.practiceClipDao() {
            override suspend fun insertAll(clips: List<PracticeClipEntity>) {
                daoWrites += 1
                database.practiceClipDao().insertAll(clips)
            }
        }
        composeRule.setContent {
            MaterialTheme {
                ExternalAnnotationDialog(
                    track = TrackDetailIdentity(
                        trackId = fixture.trackId,
                        title = "Ticket 14 Mounted Dialog",
                        trackDurationMs = 20_000L,
                    ),
                    lines = linesA,
                    lexemes = emptyList(),
                    clipboard = ExternalPromptClipboard { },
                    documentSource = source,
                    clipDao = countingDao,
                    existingClips = emptyList(),
                    targetVersionUuid = versionState.value,
                    recordingRevision = revisionState.value,
                    targetDurationMs = 20_000L,
                    applyGuard = guard,
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue("picker must be waiting for a file", pendingRead != null)

        // The dialog stays mounted while both captured props switch to the new
        // version and a new recording revision.
        composeRule.runOnUiThread {
            versionState.value = fixture.versionB
            revisionState.value = 4
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_file_status")
            .assertTextContains("歌词版本或录音已变更", substring = true)

        val late = pendingRead
        composeRule.runOnUiThread {
            late?.invoke(ExternalAnnotationFileRead.Text(homeJson()))
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_file_status")
            .assertTextContains("歌词版本或录音已变更", substring = true)
        assertTrue(
            "late result must not create a preview",
            composeRule.onAllNodesWithTag("external_pending_count")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "late result must not create rows",
            composeRule.onAllNodesWithTag("external_row_1")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "late result must not create an apply action",
            composeRule.onAllNodesWithTag("external_apply")
                .fetchSemanticsNodes().isEmpty(),
        )
        assertEquals(0, guardCalls)
        assertEquals(0, daoWrites)
        assertTrue(runBlocking {
            database.practiceClipDao().observeTrackClips(fixture.trackId).first()
        }.isEmpty())
    }

    @Test
    fun changingRecordingRevisionClosesPendingPreviewWithoutWriting() {
        val fixture = runBlocking { seedTwoVersionSong() }
        val healthy = runBlocking { trackDao.mediaSourcesForTrack(fixture.trackId).single() }
        mediaFlow.value = healthy
        var pendingRead: ((ExternalAnnotationFileRead) -> Unit)? = null
        val source = ExternalAnnotationDocumentSource { callback -> pendingRead = callback }
        render(fixture.trackId, source)

        openImportDialog()
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().performClick()
        composeRule.waitForIdle()
        pendingRead?.let { callback ->
            composeRule.runOnUiThread {
                callback(ExternalAnnotationFileRead.Text(homeJson()))
            }
        }
        // The pending-count text sits below the pick action inside the dialog's
        // vertical scroll container. Wait for the parsed rows, then scroll the
        // node into view before asserting visibility.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("external_pending_count")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("external_pending_count")
            .performScrollTo().assertIsDisplayed()

        // Simulate an audio relink: revision increments in storage and the
        // media source flow emits the new recording revision.
        val relinked = healthy.copy(recordingRevision = healthy.recordingRevision + 1)
        runBlocking { trackDao.updateMediaSource(relinked) }
        composeRule.runOnUiThread { mediaFlow.value = relinked }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("external_annotation_dialog")
                .fetchSemanticsNodes().isEmpty()
        }
        assertTrue(runBlocking {
            database.practiceClipDao().observeTrackClips(fixture.trackId).first()
        }.isEmpty())
    }

    @Test
    fun sameVersionApplySavesSnapshotAndOlderClipStillPlaysAfterSwitch() {
        val fixture = runBlocking { seedTwoVersionSong() }
        mediaFlow.value = runBlocking { trackDao.mediaSourcesForTrack(fixture.trackId).single() }
        val source = ExternalAnnotationDocumentSource { callback ->
            callback(ExternalAnnotationFileRead.Text(homeJson()))
        }
        render(fixture.trackId, source)

        openImportDialog()
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()

        val stored = runBlocking {
            database.practiceClipDao().observeTrackClips(fixture.trackId).first()
        }
        assertEquals(1, stored.size)
        val clip = stored.single()
        val lineA = runBlocking {
            lexemeDao.lyricLinesForVersion(fixture.trackId, fixture.versionA).single()
        }
        assertEquals(fixture.versionA, clip.sourceVersionUuid)
        assertEquals(lineA.lyricLineId, clip.lyricLineId)
        assertEquals(lineA.lineKey, clip.lineKey)
        assertEquals(lineA.lineOrder, clip.lineOrder)
        assertEquals(lineA.normalizedText, clip.contextText)
        assertEquals("home", clip.selectedText)
        assertEquals(6, clip.utf16Start)
        assertEquals(10, clip.utf16End)
        assertEquals(2_600L, clip.startMs)
        assertEquals(3_000L, clip.endMs)
        assertNull(clip.occurrenceId)
        assertTrue(clip.externalUuid.isNotBlank())

        // On version A the attached clip supplies word timing for "home".
        val timingA = annotationClipWordTimingSource(
            stored, PracticeWordTimingSource.Empty, fixture.versionA,
        ).timingsFor(lineA)
        assertEquals(1, timingA.size)
        assertEquals(6, timingA.single().utf16Start)
        assertEquals(2_600L, timingA.single().startMs)
        assertEquals(3_000L, timingA.single().endMs)

        composeRule.onNodeWithTag("external_preview_close").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Switch to B which has the identical line key and text: A's clip must
        // not supply word timing there.
        runBlocking {
            assertEquals(1, stateDao.activate(fixture.trackId, fixture.versionA, fixture.versionB))
        }
        composeRule.waitForIdle()
        val lineB = runBlocking {
            lexemeDao.lyricLinesForVersion(fixture.trackId, fixture.versionB).single()
        }
        assertEquals(lineA.lineKey, lineB.lineKey)
        assertTrue(
            annotationClipWordTimingSource(
                stored, PracticeWordTimingSource.Empty, fixture.versionB,
            ).timingsFor(lineB).isEmpty(),
        )

        // The Song-wide clip list still lists the clip and plays its saved
        // absolute range after the switch.
        playback.requests.clear()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("共 1 个练习片段").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clip_audition_${clip.id}").performClick()
        composeRule.waitForIdle()
        val request = playback.requests.last()
        assertEquals(2_600L, request.startMs)
        assertEquals(3_000L, request.endMs)
        assertEquals(PlaybackPurpose.AUDITION, request.purpose)
    }

    @Test
    fun deletedVersionClipBecomesDetachedAndStillPlaysBySnapshotFromList() {
        val fixture = runBlocking { seedTwoVersionSong() }
        mediaFlow.value = runBlocking { trackDao.mediaSourcesForTrack(fixture.trackId).single() }
        val source = ExternalAnnotationDocumentSource { callback ->
            callback(ExternalAnnotationFileRead.Text(homeJson()))
        }
        render(fixture.trackId, source)

        openImportDialog()
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_preview_close").performScrollTo().performClick()
        composeRule.waitForIdle()
        val savedId = runBlocking {
            database.practiceClipDao().observeTrackClips(fixture.trackId).first().single().id
        }

        // Switch to B, then delete the now-inactive A version: its lyric lines
        // cascade away, the clip's live pointer becomes null (FK SET NULL), but
        // the snapshot provenance, text, offsets and absolute interval remain.
        runBlocking {
            assertEquals(1, stateDao.activate(fixture.trackId, fixture.versionA, fixture.versionB))
            assertEquals(1, versionDao.deleteInactive(fixture.trackId, fixture.versionA))
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking {
                database.practiceClipDao().observeTrackClips(fixture.trackId).first()
                    .singleOrNull()?.lyricLineId == null
            }
        }
        val detached = runBlocking {
            database.practiceClipDao().observeTrackClips(fixture.trackId).first().single()
        }
        assertNull(detached.lyricLineId)
        assertEquals(fixture.versionA, detached.sourceVersionUuid)
        assertEquals("en|go go home|1", detached.lineKey)
        assertEquals("go go home", detached.contextText)
        assertEquals("home", detached.selectedText)
        assertEquals(6, detached.utf16Start)
        assertEquals(10, detached.utf16End)
        assertEquals(2_600L, detached.startMs)
        assertEquals(3_000L, detached.endMs)

        // The Song-wide list on B still shows the detached clip and plays the
        // saved absolute range without needing a live line.
        playback.requests.clear()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("共 1 个练习片段").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clip_audition_$savedId").performClick()
        composeRule.waitForIdle()
        val request = playback.requests.last()
        assertEquals(0L, request.lineId)
        assertEquals(2_600L, request.startMs)
        assertEquals(3_000L, request.endMs)
        assertEquals(PlaybackPurpose.AUDITION, request.purpose)
    }

    private fun render(trackId: Long, documentSource: ExternalAnnotationDocumentSource) {
        val initial = runBlocking { stateDao.stateFor(trackId) }
        val prefs = SharedPreferencesPracticePreferencesStore(
            context.getSharedPreferences("t14_ui_${System.nanoTime()}", Context.MODE_PRIVATE),
        )
        val mediaSource = object : TrackMediaSourceDataSource {
            override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = mediaFlow
        }
        composeRule.setContent {
            val stateFlow = remember(trackId) { stateDao.observeState(trackId) }
            val state by stateFlow.collectAsState(initial = initial)
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "Ticket 14 Two Versions",
                        trackDurationMs = 20_000L,
                    ),
                    lyricLineDataSource = trackDao,
                    onBack = {},
                    mediaSourceDataSource = mediaSource,
                    playback = playback,
                    practiceClipDao = database.practiceClipDao(),
                    practicePreferencesStore = prefs,
                    externalDocumentSource = documentSource,
                    externalAnnotationApplyGuard = RoomExternalAnnotationApplyGuard(database),
                    activeVersionUuid = state?.activeVersionUuid,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun openImportDialog() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_external_annotation").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_annotation_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("external_pick_file").performScrollTo()
    }

    private fun homeJson(): String =
        """{"version":1,"segments":[{"line":1,"text":"home","startMs":2600,"endMs":3000}]}"""

    private suspend fun seedTwoVersionSong(): SongFixture {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-t14-ui-$stamp",
                title = "Ticket 14 Two Versions",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fingerprint-t14-ui-$stamp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionA = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        val versionB = versionDao.createVersion(
            trackId = trackId,
            displayName = "Version B",
            fileName = "b.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionA,
            listOf(line(trackId, versionA, "en|go go home|1", "go go home")),
        )
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionB,
            listOf(line(trackId, versionB, "en|go go home|1", "go go home")),
        )
        trackDao.insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://media/t14-ui-$stamp",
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
        text: String,
    ) = LyricLineEntity(
        trackId = trackId,
        versionUuid = versionUuid,
        lineKey = key,
        lineOrder = 1,
        rawStartTimeMs = 2_000L,
        rawEndTimeMs = null,
        rawLineNumber = 1,
        rawText = "[2000]$text",
        startTimeMs = 2_000L,
        endTimeMs = 4_000L,
        timingSource = com.lyricautopsy.app.data.LyricTimingSource.DERIVED.storageKey,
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

    private class RecordingPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val requests = mutableListOf<PreviewRequest>()

        override fun previewLine(request: PreviewRequest) {
            requests += request
            state.value = PlaybackState.Previewing(
                lineId = request.lineId,
                loop = request.loop,
                startMs = request.startMs,
                endMs = request.endMs,
                purpose = request.purpose,
                speed = request.speed,
                repeatCount = request.repeatCount,
                gapMs = request.gapMs,
            )
        }

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) = previewLine(PreviewRequest(trackId, lineId, uri, startMs, endMs, loop))

        override fun stopPreview() {
            state.value = PlaybackState.Idle
        }

        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
