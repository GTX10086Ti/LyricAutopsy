package com.lyricautopsy.app.library

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.playback.BoundaryAuditionScheduler
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Ticket 19 · S4.09, S3.06 · Stories 43–44 · Database §§5–6.
 *
 * Switching through the guarded management source while Song details stays
 * open stops the in-progress 精听 session and its queued boundary audition,
 * closes a pending external-annotation preview, and lets no late annotation
 * result or audition sound/write after the switch. The new version's lyric is
 * then shown in place.
 */
@RunWith(AndroidJUnit4::class)
class LyricVersionSwitchCleanupDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var playback: CleanupPlayback
    private lateinit var audition: BoundaryAuditionScheduler
    private data class Fixture(val trackId: Long, val versionA: String, val versionB: String)

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        playback = CleanupPlayback()
        audition = BoundaryAuditionScheduler(debounceMs = 60_000L)
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    private suspend fun seed(): Fixture {
        val stamp = System.nanoTime()
        val external = "ticket19-cleanup-$stamp"
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = external,
                title = "清理测试",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fingerprint-$external",
                createdAt = 1_700_000_000_000L,
            ),
        )
        val versionA = "v-a-$stamp"
        val versionB = "v-b-$stamp"
        for ((uuid, name, createdAt) in listOf(
            Triple(versionA, "原版.lrc", 1_000L),
            Triple(versionB, "校订版.lrc", 2_000L),
        )) {
            database.lyricVersionDao().insert(
                LyricVersionEntity(
                    versionUuid = uuid,
                    trackId = trackId,
                    displayName = name,
                    fileName = name,
                    primaryLanguage = "en",
                    isMixedLanguage = false,
                    splitRule = LYRIC_SPLIT_RULE_NONE,
                    separator = null,
                    contentFingerprint = null,
                    createdAt = createdAt,
                ),
            )
        }
        assertEquals(1, database.trackLyricStateDao().activate(trackId, external, versionA))
        fun line(version: String, order: Int, text: String, start: Long) = LyricLineEntity(
            trackId = 0L,
            versionUuid = version,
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
            validityState = LyricLineValidityState.VALID.storageKey,
            lineKey = "key-$order",
        )
        database.trackDao().insertLyricLinesForVersion(
            trackId, versionA,
            listOf(line(versionA, 1, "A first", 1_000L), line(versionA, 2, "A second", 5_000L)),
        )
        database.trackDao().insertLyricLinesForVersion(
            trackId, versionB,
            listOf(line(versionB, 1, "B first", 2_000L), line(versionB, 2, "B second", 7_000L)),
        )
        database.trackDao().insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://ticket19/cleanup-$stamp",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED",
                permissionDetail = null,
                createdAt = 0L,
                recordingRevision = 3,
            ),
        )
        return Fixture(trackId, versionA, versionB)
    }

    @Test
    fun switchThroughManagementCancelsPendingAuditionAndClosesExternalAnnotationWork() {
        val fixture = runBlocking { seed() }
        val stateDao: TrackLyricStateDao = database.trackLyricStateDao()
        val prefs = SharedPreferencesPracticePreferencesStore(
            context.getSharedPreferences("ticket19_cleanup_${System.nanoTime()}", Context.MODE_PRIVATE),
        )
        var pendingRead: ((ExternalAnnotationFileRead) -> Unit)? = null
        val documentSource = ExternalAnnotationDocumentSource { callback -> pendingRead = callback }
        composeRule.setContent {
            val stateFlow = remember(fixture.trackId) { stateDao.observeState(fixture.trackId) }
            val state by stateFlow.collectAsState(initial = null)
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = fixture.trackId,
                        title = "清理测试",
                        trackDurationMs = 20_000L,
                    ),
                    lyricLineDataSource = database.trackDao(),
                    onBack = {},
                    mediaSourceDataSource = database.trackDao(),
                    playback = playback,
                    practiceClipDao = database.practiceClipDao(),
                    practicePreferencesStore = prefs,
                    boundaryAuditionScheduler = audition,
                    externalDocumentSource = documentSource,
                    externalAnnotationApplyGuard = RoomExternalAnnotationApplyGuard(database),
                    activeVersionUuid = state?.activeVersionUuid,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("lyric_study_body")
                .fetchSemanticsNodes().isNotEmpty()
        }

        // Expand 精听 on the selected first line and queue a boundary audition.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_1"))
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("practice_editor_1")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_end_time"))
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_plus"))
        composeRule.onNodeWithTag("practice_plus").performClick()
        composeRule.waitForIdle()
        assertTrue("a queued audition must be pending before the switch", audition.hasPending())
        val staleToken = requireNotNull(audition.pendingToken())

        // Open 外部标注 and start a file pick that is still waiting for its result.
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("menu_external_annotation")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("menu_external_annotation").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("external_annotation_dialog")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("external_pick_file")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertTrue("external picker must be waiting for a result", pendingRead != null)

        // Switch version through the guarded management source while the reader
        // is still open. No preview/audition may sound or write after this.
        val outcome = runBlocking {
            RoomLyricVersionManagementSource(
                database.lyricVersionDao(),
                stateDao,
            ).switchVersion(fixture.trackId, fixture.versionA, fixture.versionB)
        }
        assertEquals(
            LyricVersionSwitchOutcome.Switched(fixture.versionB, "校订版.lrc"),
            outcome,
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("external_annotation_dialog")
                .fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag("practice_editor_1")
                    .fetchSemanticsNodes().isEmpty()
        }
        // A queued boundary audition is cancelled and can never sound.
        assertFalse(audition.hasPending())
        assertNull(audition.consume(staleToken, Long.MAX_VALUE))
        assertTrue(playback.previewRequests.isEmpty())
        assertTrue(playback.state.value is PlaybackState.Idle)

        // A late picker result delivered after the switch attaches to nothing.
        val late = pendingRead
        composeRule.runOnUiThread {
            late?.invoke(ExternalAnnotationFileRead.Text("""{"version":1,"segments":[]}"""))
        }
        composeRule.waitForIdle()
        assertTrue(composeRule.onAllNodesWithTag("external_annotation_dialog")
            .fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithTag("external_apply")
            .fetchSemanticsNodes().isEmpty())
        assertTrue(runBlocking {
            database.practiceClipDao().observeTrackClips(fixture.trackId).first()
        }.isEmpty())

        // The open reader shows the switched version at the same surface.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("current_lyric_text")
                    .assertTextContains("B first", substring = true)
            }.isSuccess
        }
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_text_2").assertTextContains("B second", substring = true)
        composeRule.waitForIdle()
        assertEquals(
            fixture.versionB,
            runBlocking { stateDao.stateFor(fixture.trackId)?.activeVersionUuid },
        )
    }

    private class CleanupPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val previewRequests = mutableListOf<PreviewRequest>()
        var stopPreviewCalls = 0

        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun previewLine(request: PreviewRequest) {
            previewRequests += request
        }
        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) = previewLine(PreviewRequest(trackId, lineId, uri, startMs, endMs, loop))
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() {
            stopPreviewCalls += 1
        }
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
