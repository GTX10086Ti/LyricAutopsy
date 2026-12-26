package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToLog
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        clipLine(4, "Remember your name", 12_000L, 15_000L),
    )
    // Ticket 10 seams: the recording's health and duration can change, and the
    // relink action is injected so no SAF picker is needed in an app-shell test.
    private val mediaSource: MutableStateFlow<MediaSourceEntity?> =
        MutableStateFlow(healthyClipSource())
    private val audioDuration = MutableStateFlow<Long?>(18_000L)
    private val relinkFeedback = MutableStateFlow<String?>(null)
    private var relinkHandler: (() -> Unit)? = null
    private lateinit var prefsStore: SharedPreferencesPracticePreferencesStore

    @Before
    fun setUp() {
        playback.duration = 18_000L
        val prefs: SharedPreferences = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("practice_clips_${System.nanoTime()}", Context.MODE_PRIVATE)
        prefsStore = SharedPreferencesPracticePreferencesStore(prefs)
    }

    private fun healthyClipSource() = MediaSourceEntity(
        mediaSourceId = 1L,
        trackId = 7L,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = "content://clip-test/original",
        healthState = MediaHealthState.HEALTHY.storageKey,
        permissionState = "GRANTED",
        permissionDetail = null,
        createdAt = 0L,
    )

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
        assertEquals(PlaybackPurpose.CURRENT_LINE, original.purpose)
        assertEquals(1f, original.speed)
        // The editor above grew while the waveform arrived; the neighbor is
        // still readable once scrolled into view (P03).
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_text_2"))
        composeRule.onNodeWithTag("lyric_line_text_2").assertIsDisplayed()
    }

    @Test
    fun renameAndDeleteOneOfSeveralRepeatedChorusClipsKeepTheRestIntact() {
        setContent()
        selectLine(4)
        openEditor(4)
        saveNamedClip("chorus A", "7.945", "8.625")
        saveNamedClip("chorus B", "8.700", "9.400")
        saveNamedClip("chorus C", "9.500", "10.200")
        assertEquals(3, clips.all.size)
        val beforeRename = clips.all.single { it.name == "chorus B" }
        val bId = beforeRename.id
        val cId = clips.all.single { it.name == "chorus C" }.id

        openClipList()
        composeRule.onNodeWithTag("practice_clip_manage_$bId").performClick()
        composeRule.onNodeWithTag("practice_clip_rename_$bId").performClick()
        composeRule.onNodeWithTag("practice_clip_rename_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clip_rename_input").performTextClearance()
        composeRule.onNodeWithTag("practice_clip_rename_input").performTextInput("second vowel")
        composeRule.onNodeWithTag("practice_clip_rename_confirm").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_clip_manage_$cId").performClick()
        composeRule.onNodeWithTag("practice_clip_delete_$cId").performClick()
        composeRule.waitForIdle()

        // Reopen the clip list: the two remaining rows keep their own identity,
        // range, repeated-chorus lyric and song association.
        composeRule.onNodeWithTag("practice_clips_back").performClick()
        composeRule.waitForIdle()
        openClipList()
        composeRule.onNodeWithText("共 2 个练习片段").assertIsDisplayed()
        composeRule.onNodeWithText("second vowel").assertIsDisplayed()
        assertEquals(
            2,
            composeRule.onAllNodesWithTag("practice_clip_name").fetchSemanticsNodes().size,
        )
        val remaining = clips.all.sortedBy { it.name }
        assertEquals(listOf("chorus A", "second vowel"), remaining.map { it.name })
        val renamed = remaining.first { it.name == "second vowel" }
        assertEquals(beforeRename.id, renamed.id)
        assertEquals(4L, renamed.lyricLineId)
        assertEquals(beforeRename.startMs, renamed.startMs)
        assertEquals(beforeRename.endMs, renamed.endMs)
        assertEquals(7L, remaining.first().trackId)
        assertEquals("Remember your name", remaining.first().contextText)
        assertTrue(clips.all.none { it.id == cId })
    }

    @Test
    fun missingAudioExplainsWhyAndKeepsBrowsingRenameRemoveAndRelinkAvailable() {
        setContent()
        selectLine(3)
        openEditor(3)
        saveNamedClip("remember", "7.945", "8.625")
        val clipId = clips.all.single().id
        var relinkTaps = 0
        relinkHandler = { relinkTaps += 1 }
        mediaSource.value = null

        openClipList()
        composeRule.onNodeWithTag("practice_clips_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clips_audio_unavailable").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clips_relink").performClick()
        assertEquals(1, relinkTaps)

        // Management and audition explanation remain usable with no audio.
        composeRule.onNodeWithTag("practice_clip_manage_$clipId").performClick()
        composeRule.onNodeWithTag("practice_clip_rename_$clipId").performClick()
        composeRule.onNodeWithTag("practice_clip_rename_input").performTextClearance()
        composeRule.onNodeWithTag("practice_clip_rename_input").performTextInput("still readable")
        composeRule.onNodeWithTag("practice_clip_rename_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals("still readable", clips.all.single().name)
        assertEquals(1, clips.all.size)
        composeRule.onNodeWithTag("practice_clips_screen").assertIsDisplayed()
    }

    @Test
    fun unplayableRelinkFeedbackDoesNotDiscardSavedWork() {
        setContent()
        selectLine(3)
        openEditor(3)
        saveNamedClip("remember", "7.945", "8.625")
        relinkFeedback.value = "所选音频无法播放，原有片段保持不变。"
        openClipList()
        composeRule.onNodeWithTag("practice_clips_relink_feedback")
            .assertTextContains("无法播放", substring = true)
        assertEquals(1, clips.all.size)
        assertEquals(7_945L, clips.all.single().startMs)
        composeRule.onNodeWithTag("practice_clip_name").assertIsDisplayed()
    }

    @Test
    fun playableRelinkRefreshesDurationStopsStaleAudioAndKeepsRanges() {
        setContent()
        selectLine(3)
        openEditor(3)
        saveNamedClip("remember", "7.945", "8.625")
        val clipId = clips.all.single().id
        openClipList()
        composeRule.onNodeWithTag("practice_clip_audition_$clipId").performClick()
        assertTrue(playback.state.value is com.lyricautopsy.app.playback.PlaybackState.Previewing)

        relinkHandler = {
            // New URI/name/fingerprint: only the source changes; the learner's
            // clip and its times are untouched while stale audio is stopped.
            mediaSource.value = healthyClipSource().copy(
                mediaSourceId = 2L,
                locator = "content://clip-test/replacement",
            )
            audioDuration.value = 18_000L
        }
        composeRule.onNodeWithTag("practice_clips_relink").performClick()
        composeRule.waitForIdle()
        assertEquals(com.lyricautopsy.app.playback.PlaybackState.Idle, playback.state.value)
        assertEquals(7_945L, clips.all.single().startMs)
        assertEquals(8_625L, clips.all.single().endMs)
        assertEquals("remember", clips.all.single().name)
    }

    @Test
    fun shorterReplacementExplainsOutOfBoundsClipAndRestoreMakesItPlayableAgain() {
        setContent(includeDurationFlow = true)
        selectLine(3)
        openEditor(3)
        saveNamedClip("remember", "7.945", "8.625")
        val clipId = clips.all.single().id
        audioDuration.value = 4_000L
        openClipList()
        composeRule.onNodeWithTag("practice_clip_out_of_bounds_$clipId")
            .assertTextContains("超出", substring = true)
        composeRule.onNodeWithTag("practice_clip_audition_$clipId").performClick()
        assertEquals(
            com.lyricautopsy.app.playback.PlaybackState.Idle,
            playback.state.value,
        )
        // A new selection is still available through 练这一段.
        composeRule.onNodeWithTag("practice_clip_reopen_$clipId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()

        // Restoring the original recording makes the preserved interval play again.
        audioDuration.value = 18_000L
        openClipList()
        composeRule.onNodeWithTag("practice_clip_out_of_bounds_$clipId").assertIsNotDisplayed()
        composeRule.onNodeWithTag("practice_clip_audition_$clipId").performClick()
        assertEquals(7_945L, playback.requests.last().startMs)
        assertEquals(8_625L, playback.requests.last().endMs)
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
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_text_2"))
        composeRule.onNodeWithTag("lyric_line_text_2").assertIsDisplayed()
    }

    @Test
    fun relinkCancelsStaleWaveformDecodeAndKeepsTheChosenLayoutAndRange() {
        val loader = GatedWaveformLoader()
        setContent(loader = loader)
        selectLine(3)
        openEditor(3)
        composeRule.waitForIdle()
        assertTrue(loader.calls.contains("content://clip-test/original"))

        mediaSource.value = healthyClipSource().copy(
            mediaSourceId = 2L,
            locator = "content://clip-test/replacement",
        )
        composeRule.waitForIdle()
        assertTrue(
            "stale decode must be discarded on relink",
            loader.cancelled.contains("content://clip-test/original"),
        )
        assertTrue(loader.calls.contains("content://clip-test/replacement"))
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("波形选段", substring = true)
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:10.800")
        composeRule.onNodeWithTag("practice_waveform_status")
            .assertTextContains("振幅波形", substring = true)
    }

    /**
     * Ticket 21 / P17: two and a half seconds of waiting is not a failure. The
     * decode is still running, the editor says so, and every manual control
     * stays usable while it does.
     */
    @Test
    fun aSlowDecodeKeepsDraggingExactEntryAuditionAndSaveUsable() {
        val loader = ControlledWaveformLoader()
        setContent(loader = loader)
        selectLine(3)
        openEditor(3)
        composeRule.waitForIdle()
        assertEquals(listOf("content://clip-test/original"), loader.calls())

        // Hold the decode well past the 2.5 s notice threshold.
        composeRule.mainClock.advanceTimeBy(2_600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_waveform_loading")
            .assertIsDisplayed()
            .assertTextContains("仍在生成", substring = true)
        assertEquals("the slow decode is still running", 1, loader.calls().size)
        assertTrue("a slow decode is not cancelled", loader.cancelled.isEmpty())
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("波形选段", substring = true)

        // AC1: dragging still moves an endpoint.
        val slider = composeRule.onNodeWithTag("practice_range_slider")
        slider.performScrollTo()
        val sliderWidth = slider.fetchSemanticsNode().size.width.toFloat()
        val startBeforeDrag = rangeCurrent("practice_start_time")
        slider.performTouchInput {
            swipe(
                start = Offset(sliderWidth * 0.05f, centerY),
                end = Offset(sliderWidth * 0.15f, centerY),
                durationMillis = 300,
            )
        }
        composeRule.waitForIdle()
        assertTrue(
            "dragging must still move the start boundary",
            rangeCurrent("practice_start_time") > startBeforeDrag,
        )
        // AC1: precise entry still commits.
        setEndpoint("practice_end_time_input", "9.500")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:09.500")
        assertEquals(9_500L, rangeCurrent("practice_end_time"))
        // AC1: audition still plays the current range.
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(rangeCurrent("practice_start_time"), playback.requests.last().startMs)
        assertEquals(9_500L, playback.requests.last().endMs)
        // AC1: saving still opens its sheet, and cancelling keeps the draft.
        composeRule.onNodeWithTag("practice_save").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_save_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_save_cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(0, clips.all.size)
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_waveform_loading").assertIsDisplayed()
    }

    /**
     * Ticket 21 / P17: the peaks arrive on their own, without reopening the
     * editor, moving the controls, stealing focus or disturbing the draft.
     */
    @Test
    fun aLateWaveformAppearsWithoutMovingFocusDraftOrGeometry() {
        val loader = ControlledWaveformLoader()
        setContent(loader = loader)
        selectLine(3)
        openEditor(3)
        composeRule.mainClock.advanceTimeBy(2_600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_waveform_loading")
            .assertTextContains("仍在生成", substring = true)

        // Move the focused endpoint to A, then type a start that is still a draft.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_end_time"))
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_end_time").assertIsSelected()
        composeRule.onNodeWithTag("practice_start_time_input").performClick()
        composeRule.onNodeWithTag("practice_start_time").assertIsSelected()
        composeRule.onNodeWithTag("practice_end_time").assertIsNotSelected()
        composeRule.onNodeWithTag("practice_start_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_start_time_input").performTextInput("7.300")
        composeRule.onNodeWithTag("practice_start_time_input").assertIsFocused()
        Espresso.closeSoftKeyboard()
        composeRule.waitForIdle()

        val sliderBefore = boundsOf("practice_range_slider")
        val startInputBefore = boundsOf("practice_start_time_input")
        val endInputBefore = boundsOf("practice_end_time_input")
        val endTextBefore = "00:10.800"
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains(endTextBefore)
        val requestsBefore = playback.requests.size

        loader.release(0)
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("practice_waveform_status")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // AC2: the same editor, the same draft, the same focus and geometry.
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertIsFocused()
            .assertTextContains("7.300")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains(endTextBefore)
        assertEquals(7_200L, rangeCurrent("practice_start_time"))
        assertEquals(10_800L, rangeCurrent("practice_end_time"))
        assertEquals(sliderBefore, boundsOf("practice_range_slider"))
        assertEquals(startInputBefore, boundsOf("practice_start_time_input"))
        assertEquals(endInputBefore, boundsOf("practice_end_time_input"))
        assertEquals("completion starts no playback", requestsBefore, playback.requests.size)
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("波形选段", substring = true)
        assertEquals(PracticeLayout.WAVEFORM, prefsStore.preferences.value.layout)
        composeRule.onNodeWithTag("practice_waveform_loading").assertDoesNotExist()
    }

    /**
     * Ticket 21 + ticket 22 / P17, P02, P05: leaving Waveform keeps the shared
     * decode alive (ticket 22 reuses it), the draft and range survive, and
     * returning joins that same decode instead of starting a second one.
     */
    @Test
    fun switchingLayoutDuringASlowDecodeKeepsTheDraftAndReusesTheRunningDecode() {
        val loader = ControlledWaveformLoader()
        setContent(loader = loader)
        selectLine(3)
        openEditor(3)
        setEndpoint("practice_start_time_input", "7.945")
        setEndpoint("practice_end_time_input", "8.625")
        composeRule.onNodeWithTag("practice_waveform_loading").assertIsDisplayed()

        composeRule.onNodeWithTag("practice_layout_selector").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_layout_option_compact").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("紧凑滑杆", substring = true)
        assertTrue(
            "leaving Waveform keeps the shared decode for the next context",
            loader.cancelled.isEmpty(),
        )
        assertTrue(
            "Compact shows no waveform state slot",
            composeRule.onAllNodesWithTag("practice_waveform_loading")
                .fetchSemanticsNodes().isEmpty(),
        )
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.945")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.625")
        assertEquals(PracticeLayout.COMPACT, prefsStore.preferences.value.layout)

        // Returning to Waveform joins the decode that is still running.
        composeRule.onNodeWithTag("practice_layout_selector").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_layout_option_waveform").performClick()
        composeRule.waitForIdle()
        assertEquals("returning reuses the running decode", 1, loader.calls().size)
        composeRule.onNodeWithTag("practice_waveform_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_waveform_status").assertDoesNotExist()

        // The active decode delivers once, and the draft range survived.
        loader.release(0)
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("practice_waveform_status")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.945")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.625")
        assertEquals(7_945L, rangeCurrent("practice_start_time"))
        assertEquals(8_625L, rangeCurrent("practice_end_time"))
        assertEquals(PracticeLayout.WAVEFORM, prefsStore.preferences.value.layout)
    }

    /**
     * Ticket 21 / P05, P17: a decoder that never answers is bounded far later
     * than the notice, releases its work and explains the fallback, without
     * touching the layout preference.
     */
    @Test
    fun aStalledDecodeExplainsTheFallbackAndKeepsTheWaveformPreference() {
        val loader = ControlledWaveformLoader()
        setContent(loader = loader)
        selectLine(3)
        openEditor(3)
        composeRule.mainClock.advanceTimeBy(2_600L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_waveform_loading")
            .assertTextContains("仍在生成", substring = true)

        composeRule.mainClock.advanceTimeBy(WAVEFORM_STALLED_TIMEOUT_MS)
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("practice_waveform_fallback")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("practice_waveform_fallback")
            .assertIsDisplayed()
            .assertTextContains("滑杆", substring = true)
        assertTrue(
            "a stalled decode releases its resources",
            loader.cancelled.contains("content://clip-test/original"),
        )

        // Manual editing still works and nothing rewrote the preference.
        setEndpoint("practice_end_time_input", "9.500")
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(9_500L, playback.requests.last().endMs)
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("波形选段", substring = true)
        assertEquals(PracticeLayout.WAVEFORM, prefsStore.preferences.value.layout)
    }

    @Test
    fun wordSelectionSuggestsItsSungTextAndSavesTheExactSelection() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        setContent(
            wordTimings = listOf(
                PracticeWordTiming(0, 8, 7_945L, 8_625L, source = "增强 LRC"),
            ),
        )
        selectLine(3)
        openEditor(3)
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_0"))
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        val request = playback.requests.last()
        assertEquals(7_945L, request.startMs)
        assertEquals(8_625L, request.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, request.purpose)

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_save"))
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name").assertTextContains("Remember")
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()

        val saved = clips.all.single()
        assertEquals("Remember", saved.selectedText)
        assertEquals(0, saved.utf16Start)
        assertEquals(8, saved.utf16End)
        assertEquals(7_945L, saved.startMs)
        assertEquals(8_625L, saved.endMs)
        assertEquals(false, saved.estimated)
        assertEquals(PRACTICE_CLIP_SOURCE_SONG, saved.source)

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("original_line_3"))
        composeRule.onNodeWithTag("original_line_3").performClick()
        composeRule.waitForIdle()
        assertEquals(7_200L, playback.requests.last().startMs)
        assertEquals(10_800L, playback.requests.last().endMs)
    }

    /**
     * Ticket 30 / P04, P05: an unspaced Japanese line keeps the particle a
     * pack skipped as its own selectable chip. The untimed tap suggests the
     * particle as the clip name, changes neither A nor B and starts no audio.
     */
    @Test
    fun omittedParticleInUnspacedJapaneseLineIsSelectableUntimedWithoutTouchingRange() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        val jpLine = clipLine(3, "私は残って", 7_200L, 10_800L).copy(
            language = "ja",
            // A translation beside the original must stay outside the selection.
            rawText = "[raw]私は残って/我会留下来",
            normalizedText = "私は残って",
        )
        setContent(
            lyricLines = listOf(jpLine),
            lexemes = jpOccurrences(),
        )
        selectLine(3)
        openEditor(3)
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_0"))
        composeRule.onNodeWithTag("practice_word_0").assertTextContains("私")
        composeRule.onNodeWithTag("practice_word_1").assertTextContains("は")
        composeRule.onNodeWithTag("practice_word_2").assertTextContains("残って")

        playback.requests.clear()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertTrue("an untimed particle starts no audio", playback.requests.isEmpty())
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:10.800")

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_save"))
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name").assertTextContains("は")
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()

        val saved = clips.all.single()
        assertEquals("は", saved.selectedText)
        assertEquals(1, saved.utf16Start)
        assertEquals(2, saved.utf16End)
        assertNull(saved.occurrenceId)
        assertEquals("私は残って", saved.contextText)
        assertEquals("は", saved.name)
        assertEquals(7_200L, saved.startMs)
        assertEquals(10_800L, saved.endMs)
    }

    /**
     * Ticket 30 / P04, P05: the same omitted particle with a reliable timing
     * auditions exactly that span; no time is inferred from neighbouring words.
     */
    @Test
    fun omittedParticleWithReliableTimingAuditionsItsExactRange() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        val jpLine = clipLine(3, "私は残って", 7_200L, 10_800L).copy(language = "ja")
        setContent(
            lyricLines = listOf(jpLine),
            lexemes = jpOccurrences(),
            wordTimings = listOf(
                PracticeWordTiming(1, 2, 8_000L, 8_500L, source = "增强 LRC"),
            ),
        )
        selectLine(3)
        openEditor(3)
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_1"))
        playback.requests.clear()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()

        val request = playback.requests.last()
        assertEquals(8_000L, request.startMs)
        assertEquals(8_500L, request.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, request.purpose)
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:08.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.500")

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_save"))
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name").assertTextContains("は")
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()
        val saved = clips.all.single()
        assertEquals("は", saved.selectedText)
        assertEquals(1, saved.utf16Start)
        assertEquals(2, saved.utf16End)
        assertEquals(8_000L, saved.startMs)
        assertEquals(8_500L, saved.endMs)
    }

    private fun jpOccurrences() = listOf(
        jpLexeme(401L, 0, 1, "私"),
        jpLexeme(402L, 2, 5, "残って"),
    )

    private fun jpLexeme(occurrenceId: Long, start: Int, end: Int, surface: String) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = 40L,
        lyricLineId = 3L,
        lineOrder = 3,
        language = "ja",
        surface = surface,
        utf16Start = start,
        utf16End = end,
        normalizedForm = surface,
        displayForm = surface,
        partOfSpeech = "particle",
        ipa = null,
        reading = null,
        baseMeaning = null,
        meaningSource = null,
        contextualMeaning = null,
        provenance = null,
        lineText = "私は残って",
        lineStartMs = 7_200L,
        lineEndMs = 10_800L,
    )

    /** Ticket 13: the production default recovers timings from rawText alone. */
    private fun setContentWithRecoveredLrc(rows: List<LyricLineEntity>) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = 7L,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                    ),
                    lyricLineDataSource = ClipLineDataSource(rows),
                    onBack = {},
                    mediaSourceDataSource = ClipMediaSourceDataSource(mediaSource),
                    playback = playback,
                    practiceClipDao = clips,
                    practiceWaveformLoader = null,
                    practicePreferencesStore = prefsStore,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun recoveredEnhancedLrcWordSavesAndReopensWithoutChangingFullLinePlayback() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        val fixture = clipLine(3, "go go home", 12_000L, 14_000L).copy(
            rawText = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home",
            rawStartTimeMs = 12_000L,
            inlineTimingMs = "12000,12350,12800",
        )
        setContentWithRecoveredLrc(listOf(fixture))
        selectLine(3)
        openEditor(3)
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_1"))
        playback.requests.clear()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(12_350L, playback.requests.last().startMs)
        assertEquals(12_800L, playback.requests.last().endMs)
        assertEquals(PlaybackPurpose.PRACTICE, playback.requests.last().purpose)

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_save"))
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()
        val saved = clips.all.single()
        assertEquals(12_350L, saved.startMs)
        assertEquals(12_800L, saved.endMs)
        assertEquals(3, saved.utf16Start)
        assertEquals(5, saved.utf16End)

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("original_line_3"))
        composeRule.onNodeWithTag("original_line_3").performClick()
        composeRule.waitForIdle()
        assertEquals(12_000L, playback.requests.last().startMs)
        assertEquals(14_000L, playback.requests.last().endMs)
    }

    /**
     * Ticket 26 / P03, P04: from a song's lexeme card the second occurrence of
     * a repeated word opens the same editor, and 保存 writes into the song's
     * clip library. Cancelling keeps the draft; confirming keeps the chosen
     * occurrence, text span and exact edited range.
     */
    @Test
    fun lexemeClipCancelConfirmListAndReopenKeepTheSecondOccurrence() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        val restorationTester = StateRestorationTester(composeRule)
        setLexemeContent(restorationTester)
        composeRule.onNodeWithTag("lexeme_expanded").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme30_practice_expand").performClick()
        composeRule.onNodeWithTag("lexeme30_practice_editor_3").assertIsDisplayed()

        // The second "go" is selected by position, not by its repeated text.
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_word_1"))
        playback.requests.clear()
        composeRule.onNodeWithTag("lexeme30_practice_word_1").performClick()
        composeRule.waitForIdle()
        val tapped = playback.requests.last()
        assertEquals(12_350L, tapped.startMs)
        assertEquals(12_800L, tapped.endMs)

        // AC1: adjust A/B, open 保存 and cancel. The draft survives; no clip.
        setLexemeEndpoint("lexeme30_practice_start_time_input", "12.400")
        setLexemeEndpoint("lexeme30_practice_end_time_input", "12.750")
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_save"))
        composeRule.onNodeWithTag("lexeme30_practice_save")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        awaitDisplayed("lexeme30_practice_save_dialog")
        awaitTag("lexeme30_practice_save_name")
        composeRule.onNodeWithTag("lexeme30_practice_save_name").assertTextContains("go")
        composeRule.onNodeWithTag("lexeme30_practice_save_cancel").performClick()
        composeRule.waitForIdle()
        assertEquals(0, clips.all.size)
        composeRule.onNodeWithTag("lexeme30_practice_editor_3").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme30_practice_start_time_input")
            .assertTextContains("00:12.400")
        composeRule.onNodeWithTag("lexeme30_practice_end_time_input")
            .assertTextContains("00:12.750")

        // AC2: confirm an edited name once.
        composeRule.onNodeWithTag("lexeme30_practice_save")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        awaitTag("lexeme30_practice_save_name")
        composeRule.onNodeWithTag("lexeme30_practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("lexeme30_practice_save_name").performTextInput("second go")
        composeRule.onNodeWithTag("lexeme30_practice_save_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(1, clips.all.size)
        val saved = clips.all.single()
        assertEquals(7L, saved.trackId)
        assertEquals(3L, saved.lyricLineId)
        assertEquals(302L, saved.occurrenceId)
        assertEquals(3, saved.utf16Start)
        assertEquals(5, saved.utf16End)
        assertEquals("go", saved.selectedText)
        assertEquals("go go home", saved.contextText)
        assertEquals(12_400L, saved.startMs)
        assertEquals(12_750L, saved.endMs)
        assertEquals("second go", saved.name)
        assertEquals(PRACTICE_CLIP_SOURCE_SONG, saved.source)

        // Reopen the song: restore its saved state, return to the lyric browser
        // and read 练习片段 from the same song library.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("mode_lyrics").performClick()
        composeRule.waitForIdle()
        openClipList()
        composeRule.onNodeWithText("共 1 个练习片段").assertIsDisplayed()
        composeRule.onNodeWithText("second go").assertIsDisplayed()
        composeRule.onNodeWithText("歌曲精听 · 第 3 句 · 0.350s").assertIsDisplayed()
        composeRule.onNodeWithText("00:12.400 – 00:12.750").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clip_reopen_${saved.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:12.400")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:12.750")

        // 原句 still plays the untouched full line at normal speed.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("original_line_3"))
        playback.requests.clear()
        composeRule.onNodeWithTag("original_line_3").performClick()
        composeRule.waitForIdle()
        val original = playback.requests.last()
        assertEquals(12_000L, original.startMs)
        assertEquals(14_000L, original.endMs)
        assertEquals(1f, original.speed)
        assertEquals(PlaybackPurpose.CURRENT_LINE, original.purpose)
    }

    /** Ticket 32 / P07, P10, P11, P20: the lexeme card follows its recording. */
    @Test
    fun lexemeFullRangeFollowsRelinkedDurationAndReopensTheExactClip() {
        audioDuration.value = null
        setContent(
            lyricLines = listOf(goLine()),
            lexemes = listOf(repeatedGo(301L, 0, 2), repeatedGo(302L, 3, 5)),
            initialLexemeId = 30L,
            includeDurationFlow = true,
            wordTimings = goTimings(),
        )
        composeRule.onNodeWithTag("lexeme30_practice_expand").performClick()

        // Unknown duration keeps local editing but withholds the full scale.
        composeRule.onNodeWithTag("lexeme30_practice_full_range").assertDoesNotExist()
        setLexemeEndpoint("lexeme30_practice_start_time_input", "12.400")
        composeRule.onNodeWithTag("lexeme30_practice_end_time_input")
            .assertTextContains("00:14.000")

        // Relink refreshes bounds without rewriting the stored/draft range.
        audioDuration.value = 40_000L
        composeRule.waitForIdle()
        awaitTag("lexeme30_practice_start_time_input")
        composeRule.onNodeWithTag("lexeme30_practice_start_time_input")
            .assertTextContains("00:12.400")
        composeRule.onNodeWithTag("lexeme30_practice_end_time_input")
            .assertTextContains("00:14.000")
        composeRule.onNodeWithTag("lexeme30_practice_full_range")
            .assertTextEquals("全曲范围").performClick().assertTextEquals("回到本句")
        setLexemeEndpoint("lexeme30_practice_end_time_input", "39.000")
        composeRule.onNodeWithTag("lexeme30_practice_full_range")
            .performScrollTo().performClick().assertTextEquals("全曲范围")
        composeRule.onNodeWithTag("lexeme30_practice_start_time_input")
            .assertTextContains("00:12.400")
        composeRule.onNodeWithTag("lexeme30_practice_end_time_input")
            .assertTextContains("00:39.000")

        // Marking uses the chosen song's clock and its 40 s bound.
        playback.mainPosition = 41_000L
        playback.state.value = PlaybackState.PlayingMain(7L, 41_000L)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_mark_b"))
        composeRule.onNodeWithTag("lexeme30_practice_mark_b").performClick()
        composeRule.onNodeWithTag("lexeme30_practice_mark_error")
            .assertTextContains("标记超出音频时长", substring = true)
        playback.mainPosition = 12_420L
        playback.state.value = PlaybackState.PlayingMain(7L, 12_420L)
        composeRule.onNodeWithTag("lexeme30_practice_mark_b").performClick()
        composeRule.onNodeWithTag("lexeme30_practice_mark_error")
            .assertTextContains("终点需比起点至少晚", substring = true)
        playback.mainPosition = 30_000L
        playback.state.value = PlaybackState.PlayingMain(7L, 30_000L)
        composeRule.onNodeWithTag("lexeme30_practice_mark_b").performClick()
        composeRule.onNodeWithTag("lexeme30_practice_end_time_input")
            .assertTextContains("00:30.000")

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_save"))
        // The default WAVEFORM editor makes the expanded card taller than the
        // lazy viewport, so scrollToNode only brings its single slot in. Bring
        // the button itself fully on screen before tapping it.
        composeRule.onNodeWithTag("lexeme30_practice_save")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        // The naming dialog is composed after the save tap; wait for it before
        // typing so the marker's pending boundary audition cannot race it.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("lexeme30_practice_save_name")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme30_practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("lexeme30_practice_save_name").performTextInput("relinked full")
        composeRule.onNodeWithTag("lexeme30_practice_save_confirm").performClick()
        composeRule.waitForIdle()
        val saved = clips.all.single()
        assertEquals(12_400L, saved.startMs)
        assertEquals(30_000L, saved.endMs)

        composeRule.onNodeWithTag("mode_lyrics").performClick()
        openClipList()
        composeRule.onNodeWithTag("practice_clip_reopen_${saved.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:12.400")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:30.000")
    }

    /**
     * Ticket 26 / P03, P10: a text selection from the same lexeme card keeps
     * its own span and does not inherit the card's first occurrence. The only
     * write is to the clip library; no review state is involved on this screen.
     */
    @Test
    fun lexemeClipFromAnotherTextSelectionDoesNotInheritTheCardOccurrence() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        setLexemeContent()
        composeRule.onNodeWithTag("lexeme30_practice_expand").performClick()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_word_1"))
        composeRule.onNodeWithTag("lexeme30_practice_word_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_save"))
        composeRule.onNodeWithTag("lexeme30_practice_save")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        awaitTag("lexeme30_practice_save_name")
        composeRule.onNodeWithTag("lexeme30_practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("lexeme30_practice_save_name").performTextInput("second go")
        composeRule.onNodeWithTag("lexeme30_practice_save_confirm").performClick()
        composeRule.waitForIdle()

        // Tap the untimed, unlisted "home" twice so the gesture starts fresh on
        // that token (the second tap clears the first-tap anchor).
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_word_2"))
        composeRule.onNodeWithTag("lexeme30_practice_word_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme30_practice_word_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_save"))
        composeRule.onNodeWithTag("lexeme30_practice_save")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        awaitTag("lexeme30_practice_save_name")
        composeRule.onNodeWithTag("lexeme30_practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("lexeme30_practice_save_name").performTextInput("home passage")
        composeRule.onNodeWithTag("lexeme30_practice_save_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(2, clips.all.size)
        val goClip = clips.all.single { it.name == "second go" }
        val homeClip = clips.all.single { it.name == "home passage" }
        assertEquals(302L, goClip.occurrenceId)
        assertEquals(3, goClip.utf16Start)
        assertEquals(5, goClip.utf16End)
        assertEquals("go", goClip.selectedText)
        // The new selection keeps its own text/span; it never inherits the
        // card's first occurrence just because it has no occurrence of its own.
        assertNull(homeClip.occurrenceId)
        assertEquals(6, homeClip.utf16Start)
        assertEquals(10, homeClip.utf16End)
        assertEquals("home", homeClip.selectedText)
        assertEquals("go go home", homeClip.contextText)
        assertEquals(7L, homeClip.trackId)
        assertEquals(3L, homeClip.lyricLineId)

        // Saving here changed neither the earlier clip nor the full line.
        assertEquals("go", clips.all.single { it.name == "second go" }.selectedText)
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_original"))
        // The last word tap is still previewing, so the first press stops it.
        composeRule.onNodeWithTag("lexeme30_practice_original").performClick()
        composeRule.waitForIdle()
        playback.requests.clear()
        composeRule.onNodeWithTag("lexeme30_practice_original").performClick()
        composeRule.waitForIdle()
        val original = playback.requests.last()
        assertEquals(12_000L, original.startMs)
        assertEquals(14_000L, original.endMs)
    }

    /**
     * Ticket 36: an imported 12–13 s word on an 8 s replacement recording must
     * never be trimmed to a clamped edge and sounded. A/B stay put, the problem
     * is explained and the same stored time plays again once the long recording
     * is restored — with no reimport (P05, P11).
     */
    @Test
    fun songWordBeyondTheLinkedRecordingIsBlockedUntilTheLongRecordingReturns() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        val timings = listOf(
            PracticeWordTiming(0, 8, 12_000L, 13_000L, source = "外部标注"),
        )
        audioDuration.value = 8_000L
        setContent(includeDurationFlow = true, wordTimings = timings)
        selectLine(3)
        openEditor(3)
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_0"))
        playback.requests.clear()

        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()

        assertEquals("no request, not even a clamped 7.950–8.000 edge", 0, playback.requests.size)
        composeRule.onNodeWithTag("practice_words_hint")
            .assertTextContains("超出当前录音时长", substring = true)
        // The tap does not move A/B (the editor opened against the song range).
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:10.800", substring = true)

        // Restore the longer recording: the untouched stored timing plays
        // with no reimport. The timing fixture is the same; only the linked
        // recording's known duration differs.
        audioDuration.value = 13_500L
        composeRule.waitForIdle()
        // P11: relinking to the long recording must clear the stale
        // out-of-range explanation immediately, before any new tap. Only the
        // linked duration changed; the editor composable is still the same.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_words_hint"))
        val hintAfterRelink = composeRule.onNodeWithTag("practice_words_hint")
            .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
        assertTrue(
            "relink must clear the stale hint, was: $hintAfterRelink",
            !hintAfterRelink.contains("超出当前录音时长"),
        )
        // Reopening recreates the editor composable with the fresh duration,
        // as returning from the library relink flow does in production.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_3"))
        composeRule.onNodeWithTag("practice_expand_3").performClick()
        composeRule.onNodeWithTag("practice_expand_3").performClick()
        composeRule.waitForIdle()
        playback.requests.clear()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_0"))
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        assertEquals(12_000L, playback.requests.last().startMs)
        assertEquals(13_000L, playback.requests.last().endMs)
        // P11: a successful word audition after the restore must not leave a
        // misleading "out of range" hint behind.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_words_hint"))
        val hintAfterAudition = composeRule.onNodeWithTag("practice_words_hint")
            .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
        assertTrue(
            "successful audition must clear the stale hint, was: $hintAfterAudition",
            !hintAfterAudition.contains("超出当前录音时长"),
        )
    }

    /**
     * Ticket 36: a valid timing ending at 8.000 s plays exactly, while the
     * alternative spanning 7.800–8.200 s can be neither auditioned nor applied.
     * Manual editing is untouched (P04, P13).
     */
    @Test
    fun alternativeBeyondTheLinkedRecordingCannotBeAuditionedOrApplied() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        audioDuration.value = 8_000L
        setContent(
            includeDurationFlow = true,
            wordTimings = listOf(
                PracticeWordTiming(0, 8, 7_500L, 8_000L, source = "增强 LRC", candidateId = "primary"),
                PracticeWordTiming(
                    0, 8, 7_800L, 8_200L, source = "外部标注", candidateId = "beyond",
                ),
            ),
        )
        selectLine(3)
        openEditor(3)
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_0"))
        playback.requests.clear()
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        assertEquals(7_500L, playback.requests.last().startMs)
        assertEquals(8_000L, playback.requests.last().endMs)

        playback.requests.clear()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_candidate_0"))
        composeRule.onNodeWithTag("practice_word_candidate_0").performClick()
        composeRule.waitForIdle()
        assertEquals("the beyond-recording alternative cannot sound", 0, playback.requests.size)

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_candidate_choose_0"))
        composeRule.onNodeWithTag("practice_word_candidate_choose_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.000", substring = true)
    }

    /**
     * Ticket 36: the lexeme card shares the guard with the song editor and uses
     * its own occurrence's recording, not a parked song in the player (P10, P20).
     */
    @Test
    fun lexemeWordBeyondTheLinkedRecordingIsBlockedUntilRestored() {
        prefsStore.setLayout(PracticeLayout.WORDS)
        audioDuration.value = 8_000L
        setLexemeContent(includeDurationFlow = true)
        composeRule.onNodeWithTag("lexeme_expanded").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme30_practice_expand").performClick()
        composeRule.onNodeWithTag("lexeme30_practice_editor_3").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_word_1"))
        playback.requests.clear()

        composeRule.onNodeWithTag("lexeme30_practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(0, playback.requests.size)
        composeRule.onNodeWithTag("lexeme30_practice_words_hint")
            .assertTextContains("超出当前录音时长", substring = true)

        audioDuration.value = 14_500L
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_expand"))
        composeRule.onNodeWithTag("lexeme30_practice_expand").performClick()
        composeRule.onNodeWithTag("lexeme30_practice_expand").performClick()
        composeRule.waitForIdle()
        playback.requests.clear()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme30_practice_word_1"))
        composeRule.onNodeWithTag("lexeme30_practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(12_350L, playback.requests.last().startMs)
        assertEquals(12_800L, playback.requests.last().endMs)
    }

    private fun setLexemeContent(
        restorationTester: StateRestorationTester? = null,
        includeDurationFlow: Boolean = false,
    ) {
        setContent(
            lyricLines = listOf(goLine()),
            lexemes = listOf(
                repeatedGo(301L, 0, 2),
                repeatedGo(302L, 3, 5),
            ),
            initialLexemeId = 30L,
            wordTimings = goTimings(),
            restorationTester = restorationTester,
            includeDurationFlow = includeDurationFlow,
        )
    }

    private fun goLine() = clipLine(3, "go go home", 12_000L, 14_000L)

    private fun goTimings() = listOf(
        PracticeWordTiming(0, 2, 12_000L, 12_350L, source = "增强 LRC"),
        PracticeWordTiming(3, 5, 12_350L, 12_800L, source = "增强 LRC"),
        PracticeWordTiming(6, 10, 12_800L, 14_000L, source = "增强 LRC"),
    )

    private fun repeatedGo(occurrenceId: Long, start: Int, end: Int) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = 30L,
        lyricLineId = 3L,
        lineOrder = 3,
        language = "en",
        surface = "go",
        utf16Start = start,
        utf16End = end,
        normalizedForm = "go",
        displayForm = "go",
        partOfSpeech = "verb",
        ipa = "/ɡoʊ/",
        reading = null,
        baseMeaning = "去",
        meaningSource = "DICTIONARY",
        contextualMeaning = null,
        provenance = null,
        lineText = "go go home",
        lineStartMs = 12_000L,
        lineEndMs = 14_000L,
    )

    private fun awaitTag(tag: String, timeoutMillis: Long = 5_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitDisplayed(tag: String, timeoutMillis: Long = 5_000L) {
        composeRule.waitUntil(timeoutMillis) {
            runCatching {
                composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            }.getOrDefault(false) && runCatching {
                composeRule.onNodeWithTag(tag).assertIsDisplayed()
            }.isSuccess
        }
    }

    private fun setLexemeEndpoint(tag: String, value: String) {
        composeRule.onNodeWithTag("lexeme_browser").performScrollToNode(hasTestTag(tag))
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.onNodeWithTag(tag).performTextClearance()
        composeRule.onNodeWithTag(tag).performTextInput(value)
        composeRule.onNodeWithTag(tag).performImeAction()
        composeRule.waitForIdle()
    }

    private class GatedWaveformLoader : PracticeWaveformLoader {
        val calls = mutableListOf<String>()
        val cancelled = mutableListOf<String>()
        private val gates = mutableMapOf<String, CompletableDeferred<Unit>>()

        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            calls += uri
            val gate = CompletableDeferred<Unit>()
            gates[uri] = gate
            return try {
                if (uri.contains("original")) gate.await()
                PracticeWaveformLoadResult.Ready(flatEnvelope(0.5f))
            } finally {
                if (!currentCoroutineContext().isActive) cancelled += uri
            }
        }
    }

    /**
     * Ticket 21 / P17: one gate per decoded recording, so a test holds a decode
     * open for as long as the composition clock says. Nothing here sleeps.
     */
    private class ControlledWaveformLoader(
        /**
         * A decode that keeps working after the editor dropped it, so a *late*
         * result really is produced and handed back. The editor must still
         * refuse it.
         */
        private val answersAfterCancellation: Boolean = false,
    ) : PracticeWaveformLoader {
        private class Gate(val uri: String) {
            val released = CompletableDeferred<Unit>()
        }

        private val gates = mutableListOf<Gate>()
        val cancelled = mutableListOf<String>()
        val delivered = mutableListOf<String>()

        fun calls(): List<String> = gates.map { it.uri }

        fun release(index: Int) {
            gates[index].released.complete(Unit)
        }

        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            val gate = Gate(uri).also { gates += it }
            if (!answersAfterCancellation) {
                return try {
                    gate.released.await()
                    PracticeWaveformLoadResult.Ready(flatEnvelope(0.5f))
                } finally {
                    if (!currentCoroutineContext().isActive) cancelled += uri
                }
            }
            return try {
                gate.released.await()
                PracticeWaveformLoadResult.Ready(flatEnvelope(0.5f))
            } catch (_: CancellationException) {
                cancelled += uri
                // Only the release can end this deliberately stubborn decode.
                withContext(NonCancellable) { gate.released.await() }
                delivered += uri
                PracticeWaveformLoadResult.Ready(flatEnvelope(0.5f))
            }
        }
    }

    private fun rangeCurrent(tag: String): Long =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo]
            .current.toLong()

    private fun boundsOf(tag: String) = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun setContent(
        includeDurationFlow: Boolean = false,
        loader: PracticeWaveformLoader? = null,
        wordTimings: List<PracticeWordTiming> = emptyList(),
        lyricLines: List<LyricLineEntity> = lines,
        lexemes: List<LineLexeme> = emptyList(),
        initialLexemeId: Long? = null,
        restorationTester: StateRestorationTester? = null,
    ) {
        val content: @Composable () -> Unit = {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = 7L,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                        initialLexemeId = initialLexemeId,
                    ),
                    lyricLineDataSource = ClipLineDataSource(lyricLines),
                    onBack = {},
                    mediaSourceDataSource = ClipMediaSourceDataSource(mediaSource),
                    playback = playback,
                    practiceClipDao = clips,
                    practiceAudioDurationFlow = if (includeDurationFlow) audioDuration else null,
                    onRelinkAudio = { relinkHandler?.invoke() },
                    relinkFeedback = relinkFeedback,
                    practiceWaveformLoader = loader,
                    practicePreferencesStore = prefsStore,
                    practiceWordTimingSource = PracticeWordTimingSource { wordTimings },
                    lexemeDataSource = FakeLexemeDataSource(lexemes),
                )
            }
        }
        if (restorationTester != null) restorationTester.setContent(content) else composeRule.setContent(content)
        composeRule.waitForIdle()
    }

    private class FakeLexemeDataSource(private val rows: List<LineLexeme>) : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(rows.filter { it.lyricLineId == lyricLineId })

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(rows)
    }

    /** Saves a third-line clip through the naming sheet, as a learner would. */
    private fun saveNamedClip(name: String, start: String, end: String) {
        setEndpoint("practice_start_time_input", start)
        setEndpoint("practice_end_time_input", end)
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("practice_save_name").performTextInput(name)
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()
    }

    private fun openClipList() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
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

    private class ClipMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class FakeClipPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val requests = mutableListOf<PreviewRequest>()
        var duration = 18_000L
        var mainPosition = 0L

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
        override fun mainPositionMs(): Long = mainPosition
        override fun mainDurationMs(): Long = duration
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
