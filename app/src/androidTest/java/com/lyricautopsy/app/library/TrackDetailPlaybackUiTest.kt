package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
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
import com.lyricautopsy.app.playback.PlaybackStage
import com.lyricautopsy.app.playback.PlaybackState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** UI-side playback wiring: the screen must only talk to [PlaybackController]. */
@RunWith(AndroidJUnit4::class)
class TrackDetailPlaybackUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val controller = FakePlaybackController()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource())

    @Test
    fun previewUsesTheNormalizedLineRange() {
        setDetailContent()

        scrollToLyricAction("play_line_1")
        composeRule.onNodeWithTag("play_line_1").performClick()
        composeRule.waitForIdle()

        val call = controller.previewCalls.last()
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
        assertEquals(1L, call.lineId)
        assertEquals(false, call.loop)
        composeRule.onNodeWithTag("preview_status")
            .assertTextContains("预览中：单句", substring = true)
    }

    @Test
    fun loopToggleIsAnExplicitModeNotAnIconChange() {
        setDetailContent()

        scrollToLyricAction("loop_line_1")
        composeRule.onNodeWithTag("loop_line_1").assertTextContains("单句循环：关")
        composeRule.onNodeWithTag("loop_line_1").performClick()
        composeRule.onNodeWithTag("loop_line_1").assertTextContains("单句循环：开")

        scrollToLyricAction("play_line_1")
        composeRule.onNodeWithTag("play_line_1").performClick()
        composeRule.waitForIdle()

        assertEquals(true, controller.previewCalls.last().loop)
        composeRule.onNodeWithTag("preview_status")
            .assertTextContains("预览中：循环", substring = true)
    }

    @Test
    fun invalidTimingLineDisablesPreviewAndStatesWhy() {
        setDetailContent(
            lines = listOf(
                line(order = 1, text = "Broken", start = 2_000L, end = 500L, invalid = true),
            ),
        )

        composeRule.onNodeWithTag("play_line_1").assertIsNotEnabled()
        composeRule.onNodeWithTag("loop_line_1").assertIsNotEnabled()
        composeRule.onNodeWithTag("line_play_unavailable_1", useUnmergedTree = true)
            .assertTextContains("时间轴无效，无法播放该句切片", substring = true)
    }

    @Test
    fun selectingAnotherLineStopsThePreview() {
        setDetailContent()
        scrollToLyricAction("play_line_1")
        composeRule.onNodeWithTag("play_line_1").performClick()
        composeRule.waitForIdle()
        controller.resetCalls()

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.waitForIdle()

        assertTrue(controller.stopPreviewCalls >= 1)
    }

    @Test
    fun leavingTheScreenStopsPreviewAndReleasesPlayers() {
        val visible = mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                if (visible.value) {
                    TrackDetailScreen(
                        track = identity(),
                        lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                        onBack = {},
                        mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                        playback = controller,
                    )
                }
            }
        }
        scrollToLyricAction("play_line_1")
        composeRule.onNodeWithTag("play_line_1").performClick()
        composeRule.waitForIdle()
        controller.resetCalls()

        visible.value = false
        composeRule.waitForIdle()
        assertTrue(controller.stopPreviewCalls >= 1)
        assertTrue(controller.releaseCalls >= 1)
        assertEquals(PlaybackState.Idle, controller.state.value)
    }

    @Test
    fun stalePermissionDisablesMainPlaybackAndSaysHowToRecover() {
        mediaSource.value = healthySource(MediaHealthState.STALE_PERMISSION)
        setDetailContent()

        composeRule.onNodeWithTag("main_play_pause").assertIsNotEnabled()
        composeRule.onNodeWithTag("main_play_unavailable", useUnmergedTree = true)
            .assertTextContains("重新关联音频", substring = true)
        composeRule.onNodeWithTag("track_media_health")
            .assertTextContains("权限失效", substring = true)
    }

    @Test
    fun healthySourcePlaysFullSongThroughTheController() {
        setDetailContent()

        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.waitForIdle()

        assertEquals(1, controller.playTrackCalls)
        assertEquals("content://media/t05-track", controller.lastPlayedUri)
    }

    @Test
    fun transportSeeksAndManualReadingCanRejoinTheLivePlaybackLine() {
        controller.duration = 8_000L
        setDetailContent()

        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("follow_playback").assertIsOn()
        controller.position = 3_500L
        composeRule.waitUntil(3_000) {
            composeRule.onNodeWithTag("current_lyric_text").fetchSemanticsNode().config
                .toString().contains("Second line")
        }

        composeRule.onNodeWithTag("line_next").performClick()
        composeRule.onNodeWithTag("follow_playback").assertIsOff()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")
        composeRule.onNodeWithTag("playback_seek").performTouchInput { swipeRight() }
        assertTrue(controller.seekCalls > 0)
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")

        controller.position = 6_000L
        composeRule.onNodeWithTag("follow_playback").performClick()
        composeRule.waitUntil(3_000) {
            composeRule.onNodeWithTag("current_lyric_text").fetchSemanticsNode().config
                .toString().contains("Third line")
        }
        composeRule.onNodeWithTag("playback_elapsed").assertTextContains("00:06")
    }

    @Test
    fun previewUsesTheNormalizedStartWhenItDiffersFromTheRawOne() {
        setDetailContent(
            lines = listOf(
                line(order = 1, text = "First line", start = 1_000L, end = 3_000L, rawStart = 900L),
            ),
        )

        scrollToLyricAction("play_line_1")
        composeRule.onNodeWithTag("play_line_1").performClick()
        composeRule.waitForIdle()

        // The clip must come from the normalized layer, never the raw LRC stamp.
        val call = controller.previewCalls.last()
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
    }

    @Test
    fun previewingANonSelectedLineMakesItTheCurrentLine() {
        setDetailContent()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")

        // The context card is tall, so the second row's buttons may start below
        // the fold; scroll it in before clicking.
        scrollToLyricAction("play_line_2")
        composeRule.onNodeWithTag("play_line_2").performClick()
        composeRule.waitForIdle()

        assertEquals(2L, controller.previewCalls.last().lineId)
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        // Selecting the line must not stop the preview that was just started.
        assertEquals(0, controller.stopPreviewCalls)
        scrollToLyricAction("preview_status")
        composeRule.onNodeWithTag("preview_status")
            .assertTextContains("预览中", substring = true)
    }

    @Test
    fun noAudioSourceDisablesPlaybackAndExplainsWhy() {
        mediaSource.value = null
        setDetailContent()

        composeRule.onNodeWithTag("main_play_pause").assertIsNotEnabled()
        composeRule.onNodeWithTag("play_line_1").assertIsNotEnabled()
        composeRule.onNodeWithTag("main_play_unavailable", useUnmergedTree = true)
            .assertTextContains("音频不可用", substring = true)
        composeRule.onNodeWithTag("track_media_health")
            .assertTextContains("未关联音频", substring = true)
    }

    @Test
    fun mainPlaybackErrorOffersARetryThatRePreparesTheMedia() {
        controller.state.value = PlaybackState.Error(PlaybackStage.MAIN, "文件已丢失")
        setDetailContent()

        composeRule.onNodeWithTag("main_retry").performClick()
        composeRule.waitForIdle()

        assertEquals(1, controller.retryMainCalls)
        assertEquals("content://media/t05-track", controller.lastRetryUri)
    }

    @Test
    fun playbackErrorIsVisibleAndKeepsTheSelectedLine() {
        controller.state.value = PlaybackState.Error(PlaybackStage.PREVIEW, "解码失败")
        setDetailContent()

        composeRule.onNodeWithTag("playback_error", useUnmergedTree = true)
            .assertTextContains("解码失败", substring = true)
        composeRule.onNodeWithTag("current_lyric_text").assertTextContains("First line")
    }

    @Test
    fun aPreviewFailureOffersAnExplicitRetryWithoutRetryingTheMainPlayer() {
        controller.state.value = PlaybackState.Error(PlaybackStage.PREVIEW, "解码失败")
        setDetailContent()

        // The failure names its own stage, so the learner knows which player broke.
        composeRule.onNodeWithTag("playback_error", useUnmergedTree = true)
            .assertTextContains("原句切片", substring = true)
        composeRule.onNodeWithTag("preview_retry").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(1, controller.retryPreviewCalls)
        // A preview failure must not restart the whole song.
        composeRule.onNodeWithTag("main_retry").assertDoesNotExist()
    }

    private fun setDetailContent(
        lines: List<LyricLineEntity> = threeLines(),
        identity: TrackDetailIdentity = identity(),
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity,
                    lyricLineDataSource = FakeLyricLineDataSource(lines),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                )
            }
        }
    }

    private fun scrollToLyricAction(tag: String) {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag(tag))
    }

    private fun identity() = TrackDetailIdentity(
        trackId = 7L,
        title = "Midnight Static",
        artist = "Paper Satellites",
    )

    private fun threeLines(): List<LyricLineEntity> = listOf(
        line(order = 1, text = "First line", start = 1_000L, end = 3_000L),
        line(order = 2, text = "Second line", start = 3_000L, end = 5_500L),
        line(order = 3, text = "Third line", start = 5_500L, end = 8_000L),
    )

    private fun line(
        order: Int,
        text: String,
        start: Long,
        end: Long,
        invalid: Boolean = false,
        rawStart: Long = start,
    ) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = rawStart,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = if (invalid) {
            LyricLineValidityState.INVALID_TIMING.storageKey
        } else {
            LyricLineValidityState.VALID.storageKey
        },
    )

    private fun healthySource(
        health: MediaHealthState = MediaHealthState.HEALTHY,
    ) = MediaSourceEntity(
        mediaSourceId = 1L,
        trackId = 7L,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = "content://media/t05-track",
        healthState = health.storageKey,
        permissionState = "GRANTED",
        permissionDetail = null,
        createdAt = 0L,
    )

    private class FakeMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class FakeLyricLineDataSource(
        initialLines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        private val lines = MutableStateFlow(initialLines)

        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = lines

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            lines.map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }

    private class PreviewCall(
        val lineId: Long,
        val startMs: Long,
        val endMs: Long,
        val loop: Boolean,
    )

    private class FakePlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val previewCalls = mutableListOf<PreviewCall>()
        var stopPreviewCalls = 0
        var releaseCalls = 0
        var playTrackCalls = 0
        var lastPlayedUri: String? = null
        var retryMainCalls = 0
        var lastRetryUri: String? = null
        var retryPreviewCalls = 0
            private set
        var position = 0L
        var duration = 8_000L
        var seekCalls = 0

        fun resetCalls() {
            stopPreviewCalls = 0
            releaseCalls = 0
            playTrackCalls = 0
            retryMainCalls = 0
            retryPreviewCalls = 0
            previewCalls.clear()
        }

        override fun playTrack(trackId: Long, uri: String) {
            playTrackCalls += 1
            lastPlayedUri = uri
            state.value = PlaybackState.PlayingMain(trackId, 0L)
        }

        override fun retryMain(uri: String) {
            retryMainCalls += 1
            lastRetryUri = uri
            state.value = PlaybackState.PlayingMain(7L, 0L)
        }

        override fun retryPreview() {
            retryPreviewCalls += 1
        }

        override fun pauseMain() {
            state.value = PlaybackState.MainPaused(7L, 0L)
        }

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            previewCalls += PreviewCall(lineId, startMs, endMs, loop)
            state.value = PlaybackState.Previewing(lineId, loop, startMs, endMs)
        }

        override fun stopPreview() {
            stopPreviewCalls += 1
            state.value = PlaybackState.Idle
        }

        override fun restoreMainIfAppropriate() = Unit

        override fun release() {
            releaseCalls += 1
            state.value = PlaybackState.Idle
        }

        override fun mainPositionMs(): Long = position

        override fun mainDurationMs(): Long = duration

        override fun seekMain(positionMs: Long) {
            seekCalls += 1
            position = positionMs
            state.value = if (state.value is PlaybackState.PlayingMain) {
                PlaybackState.PlayingMain(7L, positionMs)
            } else {
                PlaybackState.MainPaused(7L, positionMs)
            }
        }

        override fun previewPositionMs(): Long? = null

        override fun isMainPlaying(): Boolean = state.value is PlaybackState.PlayingMain

        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing

        override fun lastPreviewEndPositionMs(): Long? = null

        override fun setVolume(volume: Float) = Unit
    }
}
