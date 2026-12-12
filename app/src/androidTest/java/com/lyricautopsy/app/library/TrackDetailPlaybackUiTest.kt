package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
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
import com.lyricautopsy.app.playback.PlaybackPurpose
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
        assertEquals(PlaybackPurpose.LYRIC_PREVIEW, call.purpose)
        scrollToLyricAction("preview_status")
        composeRule.onNodeWithTag("preview_status")
            .assertTextContains("预览中：单句", substring = true)
    }

    @Test
    fun practiceEditorStartsAtTheNormalizedLineRangeAndRequestsPracticePlayback() {
        setDetailContent()

        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time")
            .assertTextContains("0:01.000", substring = true)
        composeRule.onNodeWithTag("practice_end_time")
            .assertTextContains("0:03.000", substring = true)
        composeRule.onNodeWithTag("practice_duration")
            .assertTextContains("0:02.000", substring = true)
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        composeRule.waitForIdle()

        val call = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.PRACTICE, call.purpose)
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()

        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(true, controller.previewCalls.last().loop)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)

        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        val original = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.PRACTICE, original.purpose)
        assertEquals(1_000L, original.startMs)
        assertEquals(3_000L, original.endMs)
    }

    @Test
    fun explicitSingleLineLoopStartsFromIdleAndUsesTheOriginalLineRange() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.waitForIdle()

        val call = controller.previewCalls.last()
        assertEquals(1L, call.lineId)
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
        assertEquals(true, call.loop)
        assertEquals(PlaybackPurpose.PRACTICE, call.purpose)
        composeRule.onNodeWithTag("stop_practice_1")
            .performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, controller.stopPreviewCalls)
    }

    @Test
    fun originalLineDuringPracticeIsOneShotAndKeepsTheEditedSelection() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2_500f) }
        composeRule.onNodeWithTag("practice_end_time")
            .assertTextContains("0:02.500", substring = true)
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }
        composeRule.onNodeWithTag("practice_start_time")
            .assertTextContains("0:01.500", substring = true)
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        val selectionLoop = controller.previewCalls.last()
        assertEquals(1_500L, selectionLoop.startMs)
        assertEquals(2_500L, selectionLoop.endMs)
        assertEquals(true, selectionLoop.loop)
        composeRule.onNodeWithTag("single_line_loop_1").assertTextEquals("单句循环")
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        val fullLineLoop = controller.previewCalls.last()
        assertEquals(1_000L, fullLineLoop.startMs)
        assertEquals(3_000L, fullLineLoop.endMs)
        assertEquals(true, fullLineLoop.loop)
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()

        val call = controller.previewCalls.last()
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
        assertEquals(false, call.loop)
        assertEquals(PlaybackPurpose.PRACTICE, call.purpose)
        composeRule.onNodeWithTag("practice_start_time")
            .assertTextContains("0:01.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time")
            .assertTextContains("0:02.500", substring = true)
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        val audition = controller.previewCalls.last()
        assertEquals(1_500L, audition.startMs)
        assertEquals(2_500L, audition.endMs)
        assertEquals(false, audition.loop)
    }

    @Test
    fun compactSliderDragsBothHandlesAndAuditionsTheSelectedRange() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        val slider = composeRule.onNodeWithTag("practice_range_slider")
        val sliderSize = slider.fetchSemanticsNode().size
        // Ticket 02 quantizes a drag in whole default steps from the value at
        // pointer-down, so each swipe crosses at least one 1000 ms step.
        slider.performTouchInput {
            swipe(
                start = Offset(sliderSize.width * 0.95f, centerY),
                end = Offset(sliderSize.width * 0.45f, centerY),
                durationMillis = 500,
            )
        }
        val movedEnd = composeRule.onNodeWithTag("practice_end_time")
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong()
        assertTrue("end thumb stayed at $movedEnd", movedEnd < 3_000L)

        slider.performTouchInput {
            swipe(
                start = Offset(sliderSize.width * 0.05f, centerY),
                end = Offset(sliderSize.width * 0.55f, centerY),
                durationMillis = 500,
            )
        }
        val movedStart = composeRule.onNodeWithTag("practice_start_time")
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong()
        assertTrue("start thumb stayed at $movedStart", movedStart > 1_000L)

        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        val request = controller.previewCalls.last()
        assertEquals(movedStart, request.startMs)
        assertEquals(movedEnd, request.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, request.purpose)
    }

    @Test
    fun openingPracticeStopsAnOrdinaryPreviewSoItsStopActionIsNotHidden() {
        setDetailContent()
        scrollToLyricAction("loop_line_1")
        composeRule.onNodeWithTag("loop_line_1").performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackPurpose.LYRIC_PREVIEW, controller.previewCalls.last().purpose)
        controller.resetCalls()

        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        assertTrue(controller.stopPreviewCalls >= 1)
        composeRule.onNodeWithTag("stop_practice_1").assertDoesNotExist()
    }

    @Test
    fun openingPracticeDoesNotStopFullSongPlayback() {
        controller.playTrack(trackId = 7L, uri = "content://media/t05-track")
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        assertEquals(PlaybackState.PlayingMain(7L, 0L), controller.state.value)
        assertEquals(0, controller.stopPreviewCalls)
    }

    @Test
    fun rotationRestoresThePracticeDraftWithoutStartingPlayback() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity(),
                    lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                )
            }
        }
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2_500f) }
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        scrollToLyricAction("practice_editor_1")
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time")
            .assertTextContains("0:01.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time")
            .assertTextContains("0:02.500", substring = true)
        assertTrue(controller.previewCalls.isEmpty())
    }

    @Test
    fun loopToggleIsAnExplicitModeNotAnIconChange() {
        setDetailContent()

        scrollToLyricAction("loop_line_1")
        composeRule.onNodeWithTag("loop_line_1").assertTextContains("单句循环")
        composeRule.onNodeWithTag("loop_line_1").performClick()
        composeRule.onNodeWithTag("loop_line_1").assertTextContains("单句循环：开")
        composeRule.waitForIdle()

        assertEquals(true, controller.previewCalls.last().loop)
        assertEquals(PlaybackPurpose.LYRIC_PREVIEW, controller.previewCalls.last().purpose)
        assertEquals(1_000L, controller.previewCalls.last().startMs)
        assertEquals(3_000L, controller.previewCalls.last().endMs)
        scrollToLyricAction("preview_status")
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

        scrollToLyricAction("play_line_1")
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
    fun controlsDoNotPauseOrSeekAnotherTracksMainPlayback() {
        controller.playTrack(trackId = 99L, uri = "content://media/other-track")
        controller.position = 4_000L
        setDetailContent()

        composeRule.onNodeWithTag("playback_seek").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("播放整曲").performClick()

        composeRule.onNodeWithContentDescription("暂停整曲").assertIsDisplayed()
        composeRule.onNodeWithTag("playback_elapsed").assertTextContains("00:00")
    }

    @Test
    fun transportSeeksAndManualReadingCanRejoinTheLivePlaybackLine() {
        controller.duration = 8_000L
        setDetailContent()

        composeRule.onNodeWithTag("playback_seek").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("播放整曲").assertIsDisplayed()
        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playback_seek").assertIsDisplayed()
            .assertIsEnabled()
        composeRule.onNodeWithContentDescription("暂停整曲").assertIsDisplayed()
        composeRule.onNodeWithTag("follow_playback").assertIsOn()
        controller.position = 3_500L
        composeRule.waitUntil(3_000) {
            composeRule.onNodeWithTag("current_lyric_text").fetchSemanticsNode().config
                .toString().contains("Second line")
        }

        // Move the reading cursor away from the live playback sentence. Rejoining
        // must choose by timestamp, not leave this manual selection in place.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_1"))
        composeRule.onNodeWithTag("lyric_line_1").performClick()
        composeRule.onNodeWithTag("follow_playback").assertIsOff()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("playback_seek"))
        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.onNodeWithTag("main_play_state").assertTextContains("已暂停", substring = true)
        composeRule.onNodeWithTag("playback_seek")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(7_000f) }
        composeRule.onNodeWithTag("playback_elapsed").assertTextContains("00:07")
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.onNodeWithContentDescription("暂停整曲").assertIsDisplayed()

        controller.position = 3_500L
        composeRule.onNodeWithTag("follow_playback").performClick()
        composeRule.waitUntil(3_000) {
            composeRule.onNodeWithTag("current_lyric_text").fetchSemanticsNode().config
                .toString().contains("Second line")
        }
        composeRule.onNodeWithTag("playback_elapsed").assertTextContains("00:03")
    }

    @Test
    fun previewKeepsTheWholeSongTimeAndDisablesSeeking() {
        controller.duration = 40_000L
        setDetailContent()

        composeRule.onNodeWithTag("main_play_pause").performClick()
        controller.position = 30_000L
        composeRule.waitUntil(3_000) {
            composeRule.onNodeWithTag("playback_elapsed").fetchSemanticsNode().config
                .toString().contains("00:30")
        }
        scrollToLyricAction("play_line_2")
        composeRule.onNodeWithTag("play_line_2").performClick()
        scrollToLyricAction("playback_seek")

        composeRule.onNodeWithTag("playback_elapsed").assertTextContains("00:30")
        composeRule.onNodeWithTag("playback_duration").assertTextContains("00:40")
        composeRule.onNodeWithTag("playback_seek").assertIsNotEnabled()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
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

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("main_play_pause"))
        composeRule.onNodeWithTag("main_play_pause").assertIsNotEnabled()
        composeRule.onNodeWithTag("main_play_unavailable", useUnmergedTree = true)
            .assertTextContains("音频不可用", substring = true)
        composeRule.onNodeWithTag("track_media_health")
            .assertTextContains("未关联音频", substring = true)
        scrollToLyricAction("play_line_1")
        composeRule.onNodeWithTag("play_line_1").assertIsNotEnabled()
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

    @Test
    fun tappingTimesAndHandlesFocusesWithoutMovingAndDistinguishesEndpoints() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_start_time").assertTextEquals("● 起点 0:01.000")
        composeRule.onNodeWithTag("practice_end_time").assertTextEquals("终点 0:03.000")
        composeRule.onNodeWithTag("practice_duration").assertTextEquals("时长 0:02.000")

        composeRule.onNodeWithTag("practice_end_time").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_start_time").assertTextEquals("起点 0:01.000")
        composeRule.onNodeWithTag("practice_end_time").assertTextEquals("● 终点 0:03.000")
        composeRule.onNodeWithTag("practice_duration").assertTextEquals("时长 0:02.000")

        val startDescription = composeRule.onNodeWithTag("practice_start_handle")
            .fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        val endDescription = composeRule.onNodeWithTag("practice_end_handle")
            .fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
        assertTrue(startDescription.contains("聚焦起点，方形手柄，0:01.000"))
        assertTrue(endDescription.contains("聚焦终点，圆形手柄，0:03.000"))

        composeRule.onNodeWithTag("practice_start_handle").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_start_time").assertTextEquals("● 起点 0:01.000")
        composeRule.onNodeWithTag("practice_end_time").assertTextEquals("终点 0:03.000")
        composeRule.onNodeWithTag("practice_duration").assertTextEquals("时长 0:02.000")
    }

    @Test
    fun dragStepAndBothNudgesFollowTheFocusedEndpoint() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Long line", start = 12_000L, end = 72_000L)),
            identity = identity().copy(trackDurationMs = 90_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(12_450f) }
        composeRule.onNodeWithTag("practice_start_time").assertTextContains("0:12.450", substring = true)

        val slider = composeRule.onNodeWithTag("practice_range_slider").performScrollTo()
        val width = slider.fetchSemanticsNode().size.width
        slider.performTouchInput {
            swipe(
                start = Offset(width * 0.02f, centerY),
                end = Offset(width * 0.08f, centerY),
                durationMillis = 500,
            )
        }
        val draggedStart = currentMs("practice_start_time")
        assertTrue("drag must advance whole 1 s steps: $draggedStart", draggedStart > 12_450L)
        assertEquals(0L, (draggedStart - 12_450L) % 1_000L)

        composeRule.onNodeWithTag("practice_nudge_minus").assertTextContains("0.2 秒", substring = true)
        composeRule.onNodeWithTag("practice_nudge_plus").assertTextContains("0.2 秒", substring = true)
        composeRule.onNodeWithTag("practice_nudge_minus").performScrollTo().performClick()
        assertEquals(draggedStart - 200L, currentMs("practice_start_time"))

        val endBefore = currentMs("practice_end_time")
        composeRule.onNodeWithTag("practice_end_time").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_nudge_plus").performScrollTo().performClick()
        assertEquals(endBefore + 200L, currentMs("practice_end_time"))
        assertEquals(draggedStart - 200L, currentMs("practice_start_time"))
        assertTrue(
            composeRule.onNodeWithTag("practice_nudge_plus")
                .fetchSemanticsNode().config[SemanticsProperties.ContentDescription]
                .contains("终点加 0.2 秒"),
        )
        composeRule.onNodeWithTag("practice_nudge_minus").performScrollTo().performClick()
        assertEquals(endBefore, currentMs("practice_end_time"))
        assertEquals(draggedStart - 200L, currentMs("practice_start_time"))
    }

    @Test
    fun exactTimeEntryAcceptsBothFormatsAndRejectsBadInputWithoutLosingTheRange() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Remember", start = 7_000L, end = 9_000L)),
            identity = identity().copy(trackDurationMs = 90_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        typeTime("practice_start_input", "practice_start_apply", "7.945")
        composeRule.onNodeWithTag("practice_start_time").assertTextContains("0:07.945", substring = true)
        typeTime("practice_end_input", "practice_end_apply", "1:29.680")
        composeRule.onNodeWithTag("practice_end_time").assertTextContains("1:29.680", substring = true)
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(7_945L, controller.previewCalls.last().startMs)
        assertEquals(89_680L, controller.previewCalls.last().endMs)

        typeTime("practice_start_input", "practice_start_apply", "72.450")
        composeRule.onNodeWithTag("practice_start_time").assertTextContains("1:12.450", substring = true)

        typeTime("practice_end_input", "practice_end_apply", "twelve")
        composeRule.onNodeWithTag("practice_input_error")
            .assertTextContains("有效时间", substring = true)
        composeRule.onNodeWithTag("practice_end_time").assertTextContains("1:29.680", substring = true)

        typeTime("practice_end_input", "practice_end_apply", "7.000")
        composeRule.onNodeWithTag("practice_input_error").assertTextContains("终点", substring = true)
        composeRule.onNodeWithTag("practice_end_time").assertTextContains("1:29.680", substring = true)

        typeTime("practice_end_input", "practice_end_apply", "2:00.000")
        composeRule.onNodeWithTag("practice_input_error").assertTextContains("录音", substring = true)
        composeRule.onNodeWithTag("practice_end_time").assertTextContains("1:29.680", substring = true)
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(72_450L, controller.previewCalls.last().startMs)
        assertEquals(89_680L, controller.previewCalls.last().endMs)
    }

    @Test
    fun nudgesAndInputsClampAtZeroTrackEndAndTheMinimumWithoutSwapping() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Edge", start = 0L, end = 1_000L)),
            identity = identity().copy(trackDurationMs = 2_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2_000f) }
        composeRule.onNodeWithTag("practice_nudge_plus").performScrollTo().performClick()
        assertEquals(2_000L, currentMs("practice_end_time"))

        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        composeRule.onNodeWithTag("practice_nudge_minus").performScrollTo().performClick()
        assertEquals(0L, currentMs("practice_start_time"))

        typeTime("practice_start_input", "practice_start_apply", "1.990")
        composeRule.onNodeWithTag("practice_input_error").assertTextContains("起点", substring = true)
        assertEquals(0L, currentMs("practice_start_time"))
        typeTime("practice_start_input", "practice_start_apply", "2.500")
        assertEquals(0L, currentMs("practice_start_time"))
        assertEquals(2_000L, currentMs("practice_end_time"))

        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_950f) }
        assertEquals(1_950L, currentMs("practice_start_time"))
        assertEquals(2_000L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_duration").assertTextEquals("时长 0:00.050")
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(1_950L, controller.previewCalls.last().startMs)
        assertEquals(2_000L, controller.previewCalls.last().endMs)
    }

    @Test
    fun resetStopsPracticeRestoresTheLineAndClearsTextSelection() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "First line", start = 1_000L, end = 3_000L)),
            identity = identity().copy(trackDurationMs = 40_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2_500f) }
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(1_500L, controller.previewCalls.last().startMs)

        // Leave an unfinished text entry focused before resetting.
        composeRule.onNodeWithTag("practice_start_input").performTextClearance()
        composeRule.onNodeWithTag("practice_start_input").performTextInput("1:99.999")
        scrollToLyricAction("practice_reset")
        composeRule.onNodeWithTag("practice_reset").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue("reset stopped practice", controller.stopPreviewCalls > 0)
        composeRule.onNodeWithTag("practice_start_time").assertTextEquals("● 起点 0:01.000")
        composeRule.onNodeWithTag("practice_end_time").assertTextEquals("终点 0:03.000")
        composeRule.onNodeWithTag("practice_duration").assertTextEquals("时长 0:02.000")
        composeRule.onNodeWithTag("practice_input_error").assertDoesNotExist()
        composeRule.onNodeWithTag("practice_start_input").assertTextContains("0:01.000", substring = true)
        composeRule.onNodeWithTag("lyric_line_time_1", useUnmergedTree = true)
            .assertTextContains("0:01.000 → 0:03.000", substring = true)
    }

    @Test
    fun aLineWithUnusableTimingCanBeBoundManuallyWithoutRepairingTheLyric() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Broken", start = 2_000L, end = 500L, invalid = true)),
            identity = identity().copy(trackDurationMs = 40_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        composeRule.onNodeWithTag("line_play_unavailable_1", useUnmergedTree = true)
            .assertTextContains("时间轴无效", substring = true)
        composeRule.onNodeWithTag("practice_start_time").assertTextContains("0:00.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time").assertTextContains("0:02.000", substring = true)

        typeTime("practice_end_input", "practice_end_apply", "0:30.000")
        composeRule.onNodeWithTag("practice_end_time").assertTextContains("0:30.000", substring = true)
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(500L, controller.previewCalls.last().startMs)
        assertEquals(30_000L, controller.previewCalls.last().endMs)
        composeRule.onNodeWithTag("lyric_line_time_1", useUnmergedTree = true)
            .assertTextContains("0:02.000 → 0:00.500", substring = true)
    }

    @Test
    fun marksUseThePlayingSongsClockAndLeavePlaybackRunning() {
        startMainPlayback(positionMs = 1_800L)
        setDetailContent(
            lines = listOf(line(order = 1, text = "First line", start = 1_000L, end = 3_000L)),
            identity = identity().copy(trackDurationMs = 40_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        controller.resetCalls()

        composeRule.onNodeWithTag("practice_mark_a").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1_800L, currentMs("practice_start_time"))
        assertEquals(3_000L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_mark_message")
            .assertTextContains("已标记起点 0:01.800", substring = true)
        assertEquals(0, controller.stopPreviewCalls)
        assertTrue(controller.previewCalls.isEmpty())
        assertEquals(PlaybackState.PlayingMain(7L, 1_800L), controller.state.value)

        controller.position = 2_600L
        controller.state.value = PlaybackState.PlayingMain(7L, 2_600L)
        composeRule.onNodeWithTag("practice_mark_b").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertEquals(1_800L, currentMs("practice_start_time"))
        assertEquals(2_600L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_mark_message")
            .assertTextContains("已标记终点 0:02.600", substring = true)
        assertEquals(0, controller.stopPreviewCalls)
        assertTrue(controller.previewCalls.isEmpty())
        assertEquals(PlaybackState.PlayingMain(7L, 2_600L), controller.state.value)

        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        val audition = controller.previewCalls.last()
        assertEquals(1_800L, audition.startMs)
        assertEquals(2_600L, audition.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, audition.purpose)
    }

    @Test
    fun marksIgnoreAnotherRecordingAPausedSongAndAPreviewPosition() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "First line", start = 1_000L, end = 3_000L)),
            identity = identity().copy(trackDurationMs = 40_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        // Another song's playing clock must never supply this draft's mark.
        controller.playTrack(99L, "content://media/other-track")
        controller.position = 2_000L
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_mark_b").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(3_000L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_mark_message")
            .assertTextContains("请先播放本曲", substring = true)
        assertTrue(controller.previewCalls.isEmpty())
        assertEquals(0, controller.stopPreviewCalls)

        // A paused song has a position but is not a live playhead.
        controller.state.value = PlaybackState.MainPaused(7L, 2_500L)
        controller.position = 2_500L
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_mark_b").performScrollTo().performClick()
        assertEquals(3_000L, currentMs("practice_end_time"))

        // A preview of the same line reports its own interval, not the song's.
        controller.state.value = PlaybackState.Previewing(1L, false, 1_500L, 2_000L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_mark_b").performScrollTo().performClick()
        assertEquals(3_000L, currentMs("practice_end_time"))
    }

    @Test
    fun invalidMarksExplainTheProblemAndPreserveTheSelection() {
        startMainPlayback(positionMs = 2_980L)
        setDetailContent(
            lines = listOf(line(order = 1, text = "First line", start = 1_000L, end = 3_000L)),
            identity = identity().copy(trackDurationMs = 40_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        controller.resetCalls()

        // 20 ms before the end: too short, never a swap.
        composeRule.onNodeWithTag("practice_mark_a").performScrollTo().performClick()
        assertEquals(1_000L, currentMs("practice_start_time"))
        assertEquals(3_000L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_mark_message")
            .assertTextContains("起点必须早于终点至少 0.050 秒", substring = true)

        // A reverse end mark is rejected with the other endpoint named.
        controller.position = 500L
        controller.state.value = PlaybackState.PlayingMain(7L, 500L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_mark_b").performScrollTo().performClick()
        assertEquals(3_000L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_mark_message")
            .assertTextContains("终点必须晚于起点至少 0.050 秒", substring = true)

        // Beyond the known recording end is out of bounds.
        controller.position = 40_001L
        controller.state.value = PlaybackState.PlayingMain(7L, 40_001L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_mark_b").performScrollTo().performClick()
        assertEquals(3_000L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_mark_message")
            .assertTextContains("录音范围", substring = true)

        assertTrue(controller.previewCalls.isEmpty())
        assertEquals(0, controller.stopPreviewCalls)
        assertEquals(PlaybackState.PlayingMain(7L, 40_001L), controller.state.value)
    }

    @Test
    fun fullRangeToggleKeepsTheExactSelectionIncludingBothTrackEdges() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Edge", start = 0L, end = 1_000L)),
            identity = identity().copy(trackDurationMs = 2_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        typeTime("practice_start_input", "practice_start_apply", "0")
        typeTime("practice_end_input", "practice_end_apply", "2.000")
        assertEquals(0L, currentMs("practice_start_time"))
        assertEquals(2_000L, currentMs("practice_end_time"))

        composeRule.onNodeWithTag("practice_full_range").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_full_range").assertTextEquals("回到本句")
        assertEquals(0L, currentMs("practice_start_time"))
        assertEquals(2_000L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(0L, controller.previewCalls.last().startMs)
        assertEquals(2_000L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_full_range").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_full_range").assertTextEquals("全曲范围")
        assertEquals(0L, currentMs("practice_start_time"))
        assertEquals(2_000L, currentMs("practice_end_time"))
    }

    @Test
    fun unknownDurationKeepsTheLocalScaleUsableUntilTheFullOneArrives() {
        controller.duration = 0L
        startMainPlayback(positionMs = 1_500L)
        setDetailContent(
            lines = listOf(line(order = 1, text = "First line", start = 1_000L, end = 3_000L)),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_full_range").performScrollTo()
            .assertIsNotEnabled()
            .assertTextContains("时长未知", substring = true)
        // Local marking and audition still work with no known duration.
        composeRule.onNodeWithTag("practice_mark_a").performScrollTo().performClick()
        assertEquals(1_500L, currentMs("practice_start_time"))
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(1_500L, controller.previewCalls.last().startMs)

        controller.duration = 40_000L
        composeRule.waitUntil(3_000) {
            val node = composeRule.onNodeWithTag("practice_full_range")
                .fetchSemanticsNode()
            node.config[SemanticsProperties.Text].toString().contains("全曲范围") &&
                !node.config.contains(SemanticsProperties.Disabled)
        }
        composeRule.onNodeWithTag("practice_full_range").assertIsEnabled()
        composeRule.onNodeWithTag("practice_full_range").performClick()
        composeRule.onNodeWithTag("practice_full_range").assertTextEquals("回到本句")
        assertEquals(1_500L, currentMs("practice_start_time"))
        assertEquals(3_000L, currentMs("practice_end_time"))
    }

    @Test
    fun crossingLineBreakAuditionsContinuouslySurvivesRotationAndResetRestoresTheLine() {
        val restorationTester = StateRestorationTester(composeRule)
        val content = @Composable {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity().copy(trackDurationMs = 40_000L),
                    lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                )
            }
        }
        restorationTester.setContent(content)
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        typeTime("practice_start_input", "practice_start_apply", "2.500")
        typeTime("practice_end_input", "practice_end_apply", "5.000")
        assertEquals(2_500L, currentMs("practice_start_time"))
        assertEquals(5_000L, currentMs("practice_end_time"))

        // One continuous request spans the neighboring line: 3.000 s is the
        // first line's end and the second line's start.
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        val audition = controller.previewCalls.last()
        assertEquals(2_500L, audition.startMs)
        assertEquals(5_000L, audition.endMs)
        assertTrue(audition.startMs < 3_000L && 3_000L < audition.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, audition.purpose)

        controller.resetCalls()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        scrollToLyricAction("practice_editor_1")
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        assertEquals(2_500L, currentMs("practice_start_time"))
        assertEquals(5_000L, currentMs("practice_end_time"))
        assertTrue("rotation must not start audio", controller.previewCalls.isEmpty())

        scrollToLyricAction("practice_reset")
        composeRule.onNodeWithTag("practice_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1_000L, currentMs("practice_start_time"))
        assertEquals(3_000L, currentMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_full_range").assertTextEquals("全曲范围")
        composeRule.onNodeWithTag("lyric_line_time_1", useUnmergedTree = true)
            .assertTextContains("0:01.000 → 0:03.000", substring = true)
    }

    private fun startMainPlayback(positionMs: Long, trackId: Long = 7L) {
        controller.playTrack(trackId, "content://media/t05-track")
        controller.position = positionMs
        controller.state.value = PlaybackState.PlayingMain(trackId, positionMs)
    }

    private fun currentMs(tag: String): Long = composeRule.onNodeWithTag(tag)
        .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong()

    private fun typeTime(inputTag: String, applyTag: String, text: String) {
        composeRule.onNodeWithTag(inputTag).performClick()
        composeRule.onNodeWithTag(inputTag).performTextClearance()
        composeRule.onNodeWithTag(inputTag).performTextInput(text)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(applyTag).performScrollTo().performClick()
        composeRule.waitForIdle()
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
        val purpose: PlaybackPurpose,
    )

    private class FakePlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val previewCalls = mutableListOf<PreviewCall>()
        var stopPreviewCalls = 0
        var releaseCalls = 0
        var playTrackCalls = 0
        var lastPlayedUri: String? = null
        private var currentTrackId: Long? = null
        var retryMainCalls = 0
        var lastRetryUri: String? = null
        var retryPreviewCalls = 0
            private set
        var position = 0L
        var duration = 8_000L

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
            if (currentTrackId != trackId) position = 0L
            currentTrackId = trackId
            state.value = PlaybackState.PlayingMain(trackId, position)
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
            state.value = PlaybackState.MainPaused(currentTrackId ?: 7L, position)
        }

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            previewCalls += PreviewCall(lineId, startMs, endMs, loop, PlaybackPurpose.LYRIC_PREVIEW)
            state.value = PlaybackState.Previewing(lineId, loop, startMs, endMs)
        }

        override fun previewLine(request: com.lyricautopsy.app.playback.PreviewRequest) {
            previewCalls += PreviewCall(
                request.lineId,
                request.startMs,
                request.endMs,
                request.loop,
                request.purpose,
            )
            state.value = PlaybackState.Previewing(
                request.lineId,
                request.loop,
                request.startMs,
                request.endMs,
                request.purpose,
            )
        }

        override fun stopPreview() {
            stopPreviewCalls += 1
            if (state.value is PlaybackState.Previewing ||
                (state.value as? PlaybackState.Error)?.stage == PlaybackStage.PREVIEW
            ) {
                state.value = PlaybackState.Idle
            }
        }

        override fun restoreMainIfAppropriate() = Unit

        override fun release() {
            releaseCalls += 1
            state.value = PlaybackState.Idle
        }

        override fun mainPositionMs(): Long = position

        override fun mainDurationMs(): Long = duration

        override fun seekMain(positionMs: Long) {
            position = positionMs
            val trackId = when (val current = state.value) {
                is PlaybackState.PlayingMain -> current.trackId
                is PlaybackState.MainPaused -> current.trackId
                is PlaybackState.MainPausedForPreview -> current.trackId
                else -> currentTrackId ?: 7L
            }
            state.value = if (state.value is PlaybackState.PlayingMain) {
                PlaybackState.PlayingMain(trackId, positionMs)
            } else {
                PlaybackState.MainPaused(trackId, positionMs)
            }
        }

        override fun previewPositionMs(): Long? = null

        override fun isMainPlaying(): Boolean = state.value is PlaybackState.PlayingMain

        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing

        override fun lastPreviewEndPositionMs(): Long? = null

        override fun setVolume(volume: Float) = Unit
    }
}
