package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.testing.FakePracticeClipDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 09 through the song-detail shell: save a named passage, cancel a
 * second draft, browse the song's clips, audition/reopen a saved range and
 * check that 原句 still asks for the untouched full line (P03, P07, P11).
 */
@RunWith(AndroidJUnit4::class)
class PracticeClipUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val playback = FakeClipPlayback()
    private val clips = FakePracticeClipDao()
    private val lines = listOf(
        clipLine(1, "First line", 1_000L, 3_000L),
        clipLine(2, "Neighbor line", 5_000L, 6_000L),
        clipLine(3, "Remember your name", 7_200L, 10_800L),
    )

    @Before
    fun setUp() {
        playback.duration = 18_000L
    }

    @Test
    fun saveCancelListAuditionReopenAndOriginalLineStayIndependent() {
        setContent()
        selectLine(3)
        openEditor(3)
        // A full-line draft suggests the original line, and cancelling keeps
        // the editor exactly where it was.
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name")
            .assertTextContains("Remember your name")
        composeRule.onNodeWithTag("practice_save_cancel").performClick()
        composeRule.waitForIdle()
        setEndpoint("practice_start_time_input", "7.945")
        setEndpoint("practice_end_time_input", "8.625")

        // AC1: the naming sheet explains the range and offers a free-range name.
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_save_range").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("practice_save_name").performTextInput("remember")
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(1, clips.all.size)
        val saved = clips.all.single()
        assertEquals(3L, saved.lyricLineId)
        assertEquals(7_945L, saved.startMs)
        assertEquals(8_625L, saved.endMs)
        assertEquals("remember", saved.name)
        assertEquals("Remember your name", saved.contextText)
        assertEquals(PRACTICE_CLIP_SOURCE_SONG, saved.source)
        assertTrue(!saved.estimated)

        // Cancelling a refinement keeps the draft and writes nothing.
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("practice_save_name").performTextInput("discard")
        composeRule.onNodeWithTag("practice_save_cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(1, clips.all.size)
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertIsDisplayed().assertTextContains("00:07.945")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.625")

        // AC2: 练习片段 shows the saved passage and plays exactly its range.
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.onNodeWithTag("practice_clips_screen").assertIsDisplayed()
        composeRule.onNodeWithText("共 1 个练习片段").assertIsDisplayed()
        composeRule.onNodeWithText("最近保存的片段排在前面 · 原句时间不变").assertIsDisplayed()
        composeRule.onNodeWithText("remember").assertIsDisplayed()
        composeRule.onNodeWithText("歌曲精听 · 第 3 句 · 0.680s").assertIsDisplayed()
        composeRule.onNodeWithText("00:07.945 – 00:08.625").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clip_audition_${saved.id}").performClick()
        val audition = playback.requests.last()
        assertEquals(7_945L, audition.startMs)
        assertEquals(8_625L, audition.endMs)
        assertEquals(PlaybackPurpose.AUDITION, audition.purpose)

        // 练这一段 reopens the exact saved passage in the shared editor.
        composeRule.onNodeWithTag("practice_clip_reopen_${saved.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.945")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.625")

        // AC3: the full original line never moved; neighbors stay readable.
        composeRule.onNodeWithTag("original_line_3").performClick()
        val original = playback.requests.last()
        assertEquals(7_200L, original.startMs)
        assertEquals(10_800L, original.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, original.purpose)
        assertEquals(1f, original.speed)
        composeRule.onNodeWithTag("lyric_line_text_2").assertIsDisplayed()
    }

    @Test
    fun crossLineClipAndRefinementAreListedNewestFirst() {
        setContent()
        selectLine(3)
        openEditor(3)
        // A range crossing the line break, entered as absolute song time.
        setEndpoint("practice_start_time_input", "2.900")
        setEndpoint("practice_end_time_input", "7.300")
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("practice_save_name").performTextInput("transition")
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()

        setEndpoint("practice_end_time_input", "8.625")
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("practice_save_name").performTextInput("refined")
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(2, clips.all.size)

        // A cross-line range reopens exactly, survives 重置, and can be
        // reopened again without changing the stored passage.
        val transition = clips.all.single { it.name == "transition" }
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.onNodeWithTag("practice_clip_reopen_${transition.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:02.900")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:07.300")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_reset"))
        composeRule.onNodeWithTag("practice_reset").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:10.800")
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.onNodeWithTag("practice_clip_reopen_${transition.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:02.900")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:07.300")

        // The list reads the same durable store; persistence across an app
        // restart is covered by PracticeClipMigrationTest.
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.onNodeWithTag("practice_clips_screen").assertIsDisplayed()
        composeRule.onNodeWithText("共 2 个练习片段").assertIsDisplayed()
        val names = composeRule.onAllNodesWithTag("practice_clip_name")
            .fetchSemanticsNodes().map { it.config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString() }
        assertEquals(listOf("refined", "transition"), names)
        composeRule.onNodeWithTag("practice_clips_back").performClick()
        composeRule.onNodeWithTag("lyric_line_text_2").assertIsDisplayed()
    }

    private fun setContent() {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = 7L,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                    ),
                    lyricLineDataSource = ClipLineDataSource(lines),
                    onBack = {},
                    mediaSourceDataSource = ClipMediaSourceDataSource(),
                    playback = playback,
                    practiceClipDao = clips,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun selectLine(order: Int) {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_$order"))
        composeRule.onNodeWithTag("lyric_line_$order").performClick()
        composeRule.waitForIdle()
    }

    private fun openEditor(order: Int) {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_$order"))
        composeRule.onNodeWithTag("practice_expand_$order").performClick()
        composeRule.waitForIdle()
    }

    private fun setEndpoint(tag: String, value: String) {
        composeRule.onNodeWithTag("lyric_study_body").performScrollToNode(hasTestTag(tag))
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.onNodeWithTag(tag).performTextClearance()
        composeRule.onNodeWithTag(tag).performTextInput(value)
        composeRule.onNodeWithTag(tag).performImeAction()
        composeRule.waitForIdle()
    }

    private fun clipLine(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|1",
    )

    private class ClipLineDataSource(private val rows: List<LyricLineEntity>) : LyricLineDataSource {
        private val flow = MutableStateFlow(rows)
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flow
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flow.map { all ->
                all.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = all.getOrNull(index - 1),
                        next = all.getOrNull(index + 1),
                    )
                }
            }
    }

    private class ClipMediaSourceDataSource : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = flowOf(
            MediaSourceEntity(
                mediaSourceId = 1L,
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://clip-test",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED",
                permissionDetail = null,
                createdAt = 0L,
            ),
        )
    }

    private class FakeClipPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val requests = mutableListOf<PreviewRequest>()
        var duration = 18_000L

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
        override fun mainDurationMs(): Long = duration
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
