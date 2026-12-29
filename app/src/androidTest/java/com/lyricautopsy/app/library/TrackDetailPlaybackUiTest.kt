package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_EXTERNAL
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.BackgroundLine
import com.lyricautopsy.app.playback.BackgroundLineQueue
import com.lyricautopsy.app.playback.BoundaryAuditionScheduler
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackStage
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.testing.FakePracticeClipDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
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
    /** UI tests use fake URIs; never start a real MediaCodec decode on them. */
    private val defaultWaveformLoader = PracticeWaveformLoader {
        PracticeWaveformLoadResult.Ready(flatEnvelope(0.25f))
    }
    private lateinit var practicePrefs: SharedPreferences
    private lateinit var practicePrefsStore: SharedPreferencesPracticePreferencesStore

    /**
     * Ticket 06 isolation: every test gets a fresh store backed by a unique
     * preferences file, and the app-wide file is cleared too so a composition
     * that omits the injected store cannot inherit another test's values.
     */
    @Before
    fun freshPracticePreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        practicePrefs = context.getSharedPreferences(
            "practice_prefs_test_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        practicePrefs.edit().clear().commit()
        context.getSharedPreferences("listening_practice_preferences", Context.MODE_PRIVATE)
            .edit().clear().commit()
        practicePrefsStore = SharedPreferencesPracticePreferencesStore(practicePrefs)
    }

    @Test
    fun previewUsesTheNormalizedLineRange() {
        setDetailContent()

        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()

        val call = controller.previewCalls.last()
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
        assertEquals(1L, call.lineId)
        assertEquals(false, call.loop)
        assertEquals(PlaybackPurpose.CURRENT_LINE, call.purpose)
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
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.000", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:03.000", substring = true)
        composeRule.onNodeWithTag("practice_duration")
            .assertTextContains("2.000s", substring = true)
        composeRule.onNodeWithTag("practice_audition").performClick()
        composeRule.waitForIdle()

        val call = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.PRACTICE, call.purpose)
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()

        composeRule.onNodeWithTag("practice_loop").performClick()
        composeRule.waitForIdle()
        assertEquals(true, controller.previewCalls.last().loop)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)

        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        val original = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.CURRENT_LINE, original.purpose)
        assertEquals(1_000L, original.startMs)
        assertEquals(3_000L, original.endMs)
    }

    @Test
    fun lexemeContextOpensTheSameEditorForTheChosenOccurrence() {
        setLexemeDetailContent()
        composeRule.onNodeWithTag("lexeme_expanded").assertIsDisplayed()
        controller.resetCalls()

        composeRule.onNodeWithTag("lexeme11_practice_expand").performClick()
        composeRule.onNodeWithTag("lexeme11_practice_editor_2").assertIsDisplayed()
        // Ticket 02: the taller waveform canvas can push the audition button
        // below a short viewport; bring it into view before tapping it.
        composeRule.onNodeWithTag("lexeme11_practice_audition").performScrollTo()
        composeRule.onNodeWithTag("lexeme11_practice_audition").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme11_practice_audition").performClick()

        val call = controller.previewCalls.last()
        assertEquals(7L, call.trackId)
        assertEquals(2L, call.lineId)
        assertEquals(3_000L, call.startMs)
        assertEquals(5_500L, call.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, call.purpose)

        // Moving to another lexeme context stops the previous card's audio.
        val stopsBeforeSwitch = controller.stopPreviewCalls
        composeRule.onNodeWithTag("lexeme_card_12").performScrollTo().performClick()
        assertTrue(controller.stopPreviewCalls > stopsBeforeSwitch)
        composeRule.onNodeWithTag("lexeme11_practice_editor_2").assertDoesNotExist()
    }

    /**
     * Ticket 37 / P09: a lexeme context starting 原句 from its header cancels a
     * pending boundary audition queued by that card's editor on the same
     * screen. Before the ticket this path started playback without cancelling
     * the card's own scheduler, so the audition sounded 330 ms late.
     * Controlled clock: a 60 s debounce keeps the audition pending.
     */
    @Test
    fun aLexemeOriginalPlaybackCancelsThePendingAuditionBeforeItSounds() {
        val audition = BoundaryAuditionScheduler(debounceMs = 60_000L)
        setLexemeDetailContent(audition)

        // Card A: expand 精听 and nudge the end to queue an audition.
        composeRule.onNodeWithTag("lexeme11_practice_expand").performScrollTo().performClick()
        composeRule.onNodeWithTag("lexeme11_practice_end_time").performScrollTo().performClick()
        composeRule.onNodeWithTag("lexeme11_practice_plus").performScrollTo().performClick()
        assertTrue(audition.hasPending())
        val staleToken = audition.pendingToken()!!
        controller.resetCalls()

        // The same context starts 原句 from its header action.
        composeRule.onNodeWithTag("lexeme_play_line").performScrollTo().performClick()
        composeRule.waitForIdle()

        // The queued audition is invalidated before the new request goes out.
        assertFalse(audition.hasPending())
        assertNull(audition.consume(staleToken, Long.MAX_VALUE))
        assertEquals(1, controller.previewCalls.size)
        val b = controller.previewCalls.single()
        assertEquals(2L, b.lineId)
        assertEquals(3_000L, b.startMs)
        assertEquals(5_500L, b.endMs)
        assertFalse(b.loop)
    }

    @Test
    fun playbackMarkersUseOnlyTheSelectedSongsLiveClockAndRejectReversedRanges() {
        controller.playTrack(trackId = 7L, uri = "content://media/t05-track")
        controller.position = 2_500L
        setDetailContent(identity = identity().copy(trackDurationMs = 8_000L))

        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_mark_b").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:02.500")
        assertTrue(controller.state.value is PlaybackState.PlayingMain)

        controller.position = 3_000L
        composeRule.onNodeWithTag("practice_mark_a").performClick()
        composeRule.onNodeWithTag("practice_mark_error").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:02.500")

        controller.playTrack(trackId = 99L, uri = "content://media/other-track")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_mark_a").assertDoesNotExist()
    }

    @Test
    fun playbackMarkersAcceptExactTrackBoundariesAndRejectShortOrOutOfBoundsMarks() {
        controller.duration = 8_000L
        controller.playTrack(trackId = 7L, uri = "content://media/t05-track")
        controller.position = 0L
        setDetailContent(identity = identity().copy(trackDurationMs = 8_000L))
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_mark_a").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:00.000")
        controller.position = 8_000L
        composeRule.onNodeWithTag("practice_mark_b").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.000")
        assertTrue(controller.state.value is PlaybackState.PlayingMain)

        controller.position = 0L
        composeRule.onNodeWithTag("practice_mark_a").performClick()
        controller.position = 49L
        composeRule.onNodeWithTag("practice_mark_b").performClick()
        composeRule.onNodeWithTag("practice_mark_error").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.000")

        controller.position = 8_001L
        composeRule.onNodeWithTag("practice_mark_b").performClick()
        composeRule.onNodeWithTag("practice_mark_error")
            .assertTextContains("00:08.000", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.000")
    }

    @Test
    fun shorterKnownDurationBoundsEditedRangeBeforeMarksAndAudition() {
        // This walkthrough drives full-song marks by ear: keep edits silent so
        // an automatic audition cannot take over the song mid-gesture.
        practicePrefsStore.setAutoAudition(false)
        controller.duration = 0L
        controller.playTrack(trackId = 7L, uri = "content://media/t05-track")
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_full_range").assertIsNotEnabled()
        composeRule.onNodeWithTag("practice_range_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_end_time_input").performTextInput("7.500")
        composeRule.onNodeWithTag("practice_end_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:07.500")

        controller.duration = 4_000L
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                composeRule.onNodeWithTag("practice_full_range").assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:04.000")
        // The extra room below the list can leave this header control just
        // outside the viewport in these fixed fixtures; the toggle's range
        // behaviour is what this test owns, touch reachability is covered by
        // the P14 reachability shell test.
        composeRule.onNodeWithTag("practice_full_range")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("practice_range_slider").assertContentDescriptionEquals(
            "时间轴，全曲 00:00.000–00:04.000，A 起点 00:01.000，B 终点 00:04.000",
        )

        // Same reason: the mark buttons sit below the visible slice here.
        controller.position = 3_990L
        composeRule.onNodeWithTag("practice_mark_a")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("practice_mark_error").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")

        controller.position = 3_950L
        composeRule.onNodeWithTag("practice_mark_a")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:03.950")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:04.000")
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(3_950L, controller.previewCalls.last().startMs)
        assertEquals(4_000L, controller.previewCalls.last().endMs)
    }

    @Test
    fun successfulMarkSyncsItsEndpointAndOnlyClearsItsOwnStaleInputError() {
        controller.playTrack(trackId = 7L, uri = "content://media/t05-track")
        controller.position = 2_500L
        setDetailContent(identity = identity().copy(trackDurationMs = 8_000L))
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_start_time_input").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_start_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_start_time_input").performTextInput("bad")
        composeRule.onNodeWithTag("practice_start_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_time_error").performScrollTo().assertIsDisplayed()

        composeRule.onNodeWithTag("practice_mark_b").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:02.500")
        composeRule.onNodeWithTag("practice_start_time_input").assertTextEquals("bad")
        composeRule.onNodeWithTag("practice_time_error").assertIsDisplayed()

        controller.position = 1_500L
        composeRule.onNodeWithTag("practice_mark_a").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.500")
        composeRule.onNodeWithTag("practice_time_error").assertDoesNotExist()
    }

    @Test
    fun practiceTimelineCanExpandToTheKnownRecordingAndReturnToTheLocalRange() {
        controller.duration = 8_000L
        setDetailContent(identity = identity().copy(trackDurationMs = 8_000L))

        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_full_range")
            .assertTextEquals("全曲范围")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("practice_range_slider").assertContentDescriptionEquals(
            "时间轴，全曲 00:00.000–00:08.000，A 起点 00:01.000，B 终点 00:03.000",
        )
        composeRule.onNodeWithTag("practice_reset").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_full_range").performScrollTo().assertTextEquals("全曲范围")
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.000")
        composeRule.onNodeWithTag("practice_range_slider").assertContentDescriptionEquals(
            "时间轴，本句附近 00:00.000–00:04.100，A 起点 00:01.000，B 终点 00:03.000",
        )
    }

    @Test
    fun practiceTimesCanBeFocusedNudgedEnteredExactlyAndReset() {
        controller.duration = 100_000L
        setDetailContent(identity = identity().copy(trackDurationMs = 100_000L))
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        // Focus alone never changes the selected range. Both nudge actions are
        // labeled for the active endpoint and leave the other endpoint intact.
        composeRule.onNodeWithTag("practice_start_time").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        composeRule.onNodeWithTag("practice_minus").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:00.800")
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:00.800")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.200")

        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_end_time_input").performTextInput("1:03.000")
        composeRule.onNodeWithTag("practice_end_time_input").performImeAction()

        composeRule.onNodeWithTag("practice_start_time_input").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_start_time_input").performTextInput("1:02.345")
        composeRule.onNodeWithTag("practice_start_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("01:02.345")

        composeRule.onNodeWithTag("practice_audition").performClick()
        assertEquals(62_345L, controller.previewCalls.last().startMs)
        assertEquals(63_000L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_start_time_input").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_start_time_input").performTextInput("bad")
        composeRule.onNodeWithTag("practice_start_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_time_error").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_plus").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("01:02.545")
        composeRule.onNodeWithTag("practice_minus").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("01:02.345")
        composeRule.onNodeWithTag("practice_audition").performClick()
        assertEquals(62_345L, controller.previewCalls.last().startMs)
        assertEquals(63_000L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_end_time_input").performTextInput("1:02.300")
        composeRule.onNodeWithTag("practice_end_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_audition").performClick()
        assertEquals(62_345L, controller.previewCalls.last().startMs)
        assertEquals(63_000L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_end_time_input").performTextInput("101.000")
        composeRule.onNodeWithTag("practice_end_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_audition").performClick()
        assertEquals(62_345L, controller.previewCalls.last().startMs)
        assertEquals(63_000L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_reset").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.000")
        composeRule.onNodeWithTag("practice_start_time").assertContentDescriptionEquals("A  起点 00:01.000")
        assertTrue("reset stops practice playback", controller.stopPreviewCalls >= 1)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)
    }

    @Test
    fun p06DraggingAStartByOneStepAndNudgingBackKeepsTheEndFocusedIndependently() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Timed passage", start = 12_450L, end = 16_000L)),
            identity = identity().copy(trackDurationMs = 40_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_editor_1").performScrollTo()
        val slider = composeRule.onNodeWithTag("practice_range_slider")
        slider.performScrollTo().assertIsDisplayed()
        composeRule.waitForIdle()
        val sliderNode = slider.fetchSemanticsNode()
        val sliderBounds = sliderNode.boundsInRoot
        assertTrue("slider bounds=$sliderBounds", sliderBounds.width > 0 && sliderBounds.height > 0)
        val sliderWidth = sliderNode.size.width.toFloat()
        val dragStartX = sliderWidth * (1_100f / 5_750f)
        val dragEndX = sliderWidth * (2_100f / 5_750f)
        slider.performTouchInput {
            swipe(
                start = Offset(dragStartX, centerY),
                end = Offset(dragEndX, centerY),
                durationMillis = 500,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_start_time").assertContentDescriptionEquals("A  起点 00:13.450")
        assertEquals(
            13_450L,
            composeRule.onNodeWithTag("practice_start_time")
                .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong(),
        )
        assertEquals(
            16_000L,
            composeRule.onNodeWithTag("practice_end_time")
                .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong(),
        )
        composeRule.onNodeWithTag("practice_minus").performClick()
        assertEquals(
            13_250L,
            composeRule.onNodeWithTag("practice_start_time")
                .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong(),
        )
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        assertEquals(
            16_200L,
            composeRule.onNodeWithTag("practice_end_time")
                .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong(),
        )
        assertEquals(
            13_250L,
            composeRule.onNodeWithTag("practice_start_time")
                .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong(),
        )
    }

    @Test
    fun closeHandlesCanBeFocusedFromTheirSeparateVerticalHitRegions() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Narrow range", start = 1_000L, end = 1_050L)),
            identity = identity().copy(trackDurationMs = 8_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_editor_1").performScrollTo()
        val slider = composeRule.onNodeWithTag("practice_range_slider")
        slider.performScrollTo().assertIsDisplayed()
        val overlapOffset = with(composeRule.density) { 5.dp.toPx() }
        slider.performTouchInput {
            val x = centerX
            down(1, Offset(x, centerY + overlapOffset))
            up(1)
        }
        composeRule.onNodeWithTag("practice_plus")
            .assertContentDescriptionEquals("终点加 0.2 秒")
        composeRule.onNodeWithTag("practice_end_time").assertIsSelected()
        composeRule.onNodeWithTag("practice_start_time").assertIsNotSelected()
        slider.performTouchInput {
            val x = centerX
            down(1, Offset(x, centerY - overlapOffset))
            up(1)
        }
        composeRule.onNodeWithTag("practice_plus")
            .assertContentDescriptionEquals("起点加 0.2 秒")
        composeRule.onNodeWithTag("practice_start_time").assertIsSelected()
        composeRule.onNodeWithTag("practice_end_time").assertIsNotSelected()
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
        assertEquals(PlaybackPurpose.CURRENT_LINE, call.purpose)
        composeRule.onNodeWithTag("stop_practice_1").assertIsDisplayed().performClick()
        assertEquals(1, controller.stopPreviewCalls)
    }

    @Test
    fun originalLineDuringPracticeIsOneShotAndKeepsTheEditedSelection() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(3_500f) }
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:03.500", substring = true)
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.500", substring = true)
        composeRule.onNodeWithTag("practice_loop").performClick()
        val selectionLoop = controller.previewCalls.last()
        assertEquals(1_500L, selectionLoop.startMs)
        assertEquals(3_500L, selectionLoop.endMs)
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
        assertEquals(PlaybackPurpose.CURRENT_LINE, call.purpose)
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:03.500", substring = true)
        composeRule.onNodeWithTag("practice_audition").performClick()
        val audition = controller.previewCalls.last()
        assertEquals(1_500L, audition.startMs)
        assertEquals(3_500L, audition.endMs)
        assertEquals(false, audition.loop)
    }

    @Test
    fun compactSliderDragsBothHandlesAndAuditionsTheSelectedRange() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        val slider = composeRule.onNodeWithTag("practice_range_slider")
        slider.performScrollTo().assertIsDisplayed()
        val sliderSize = slider.fetchSemanticsNode().size
        slider.performTouchInput {
            swipe(
                start = Offset(sliderSize.width * 0.95f, centerY),
                end = Offset(sliderSize.width * 0.75f, centerY),
                durationMillis = 500,
            )
        }
        val movedEnd = composeRule.onNodeWithTag("practice_end_time")
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong()
        assertEquals("end moves in 1 s steps", 2_000L, movedEnd)

        slider.performTouchInput {
            swipe(
                start = Offset(sliderSize.width * 0.05f, centerY),
                end = Offset(sliderSize.width * 0.25f, centerY),
                durationMillis = 500,
            )
        }
        val movedStart = composeRule.onNodeWithTag("practice_start_time")
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong()
        assertTrue("start moves in 1 s steps", movedStart in 1_001L..1_999L)

        composeRule.onNodeWithTag("practice_audition").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        val request = controller.previewCalls.last()
        assertEquals(movedStart, request.startMs)
        assertEquals(movedEnd, request.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, request.purpose)
    }

    @Test
    fun unusableLyricTimingCanBeBoundManuallyWhenRecordingDurationIsKnown() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Untimed sentence", start = 0L, end = 0L, invalid = true)),
            identity = identity().copy(trackDurationMs = 8_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_manual_timing_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_audition").assertIsEnabled()
        composeRule.onNodeWithTag("practice_reset").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:00.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.000")

        composeRule.onNodeWithTag("practice_start_time_input").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_start_time_input").performTextInput("1.250")
        composeRule.onNodeWithTag("practice_start_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_end_time_input").performTextInput("2.500")
        composeRule.onNodeWithTag("practice_end_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_audition").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        val request = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.PRACTICE, request.purpose)
        assertEquals(1_250L, request.startMs)
        assertEquals(2_500L, request.endMs)
    }

    @Test
    fun resetIsDisabledWhenKnownTrackIsTooShortForAMinimumRange() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Too short", start = 1_000L, end = 3_000L)),
            identity = identity().copy(trackDurationMs = 20L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_reset").assertIsNotEnabled()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:00.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:00.020")
    }

    @Test
    fun openingPracticeStopsTheCollapsedSingleLineLoopSoItsStopActionIsNotHidden() {
        setDetailContent()
        scrollToLyricAction("single_line_loop_1")
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.waitForIdle()
        // Tickets 02/25: the collapsed loop is a planned current-line request
        // of the full line, so opening 精听 must still stop it rather than hide it.
        assertEquals(PlaybackPurpose.CURRENT_LINE, controller.previewCalls.last().purpose)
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
    fun originalLineAfterClosingPracticeKeepsTheSongParkedAtItsPosition() {
        controller.position = 9_876L
        controller.playTrack(trackId = 7L, uri = "content://media/t05-track")
        setDetailContent()

        // The first practice request pauses the playing song once.
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)

        // Closing 精听 stops practice audio and parks the song at 9.876 s; the
        // practice-owned snapshot never grants a resume.
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.waitForIdle()
        assertTrue(controller.stopPreviewCalls >= 1)
        controller.showParkedSong(trackId = 7L, resumePositionMs = 9_876L, wasPlaying = false)
        controller.resetCalls()

        // 原句 is now the reader's current line of the same song.
        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackPurpose.CURRENT_LINE, controller.previewCalls.last().purpose)

        // Ticket 24: letting that preview finish must not restart or move the
        // parked song; only an explicit play may resume it.
        controller.showParkedSong(trackId = 7L, resumePositionMs = 9_876L, wasPlaying = false)
        composeRule.waitForIdle()

        assertEquals(0, controller.playTrackCalls)
        assertEquals(0, controller.restoreMainCalls)
        assertEquals(
            PlaybackState.MainPausedForPreview(7L, 9_876L, wasPlaying = false),
            controller.state.value,
        )
        scrollToLyricAction("main_play_pause")
        composeRule.onNodeWithTag("main_play_pause")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("播放整曲")
        composeRule.onNodeWithTag("main_play_state")
            .assertTextContains("全曲：已暂停（0:09.876）", substring = true)
    }

    @Test
    fun rotationRestoresThePracticeDraftWithoutStartingPlayback() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity().copy(trackDurationMs = 8_000L),
                    lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    practicePreferencesStore = practicePrefsStore,
                    practiceWaveformLoader = defaultWaveformLoader,
                )
            }
        }
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(3_500f) }
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }
        composeRule.onNodeWithTag("practice_full_range")
            .performSemanticsAction(SemanticsActions.OnClick)

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        scrollToLyricAction("practice_editor_1")
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:03.500", substring = true)
        composeRule.onNodeWithTag("practice_full_range").assertTextEquals("回到本句")
        assertTrue(controller.previewCalls.isEmpty())
    }

    @Test
    fun loopToggleIsAnExplicitModeNotAnIconChange() {
        setDetailContent()

        scrollToLyricAction("single_line_loop_1")
        composeRule.onNodeWithTag("single_line_loop_1").assertTextContains("单句循环")
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.onNodeWithTag("single_line_loop_1").assertTextContains("单句循环：开")
        composeRule.waitForIdle()

        assertEquals(true, controller.previewCalls.last().loop)
        // Tickets 02/25: the collapsed loop is a planned current-line request now.
        assertEquals(PlaybackPurpose.CURRENT_LINE, controller.previewCalls.last().purpose)
        assertEquals(1_000L, controller.previewCalls.last().startMs)
        assertEquals(3_000L, controller.previewCalls.last().endMs)
        scrollToLyricAction("preview_status")
        composeRule.onNodeWithTag("preview_status")
            .assertTextContains("预览中：循环", substring = true)
    }

    /**
     * Ticket 25: 精听 collapsed must send the same planned full-line request the
     * open editor sends, show its pass progress and stay stoppable while the
     * learner is speaking.
     */
    @Test
    fun collapsedSingleLineLoopSendsTheStoredFullLinePlanAndShowsItsProgress() {
        practicePrefsStore.setSpeed(0.5f)
        practicePrefsStore.setRepeatCount(3)
        practicePrefsStore.setGapMs(-1L)
        setDetailContent()

        scrollToLyricAction("single_line_loop_1")
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.waitForIdle()

        // One normalized full-line current-line request, never an endless
        // normal-speed preview of the draft A/B range.
        assertEquals(1, controller.previewCalls.size)
        val call = controller.previewCalls.single()
        assertEquals(PlaybackPurpose.CURRENT_LINE, call.purpose)
        assertEquals(1L, call.lineId)
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
        assertTrue(call.loop)
        assertEquals(0.5f, call.speed)
        assertEquals(3, call.repeatCount)
        assertEquals(3, call.totalPasses)
        assertEquals(-1L, call.gapMs)

        // The same action row stops the plan while a pass is playing.
        controller.resetCalls()
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.waitForIdle()
        assertEquals(1, controller.stopPreviewCalls)
        assertTrue("stopping never queues another pass", controller.previewCalls.isEmpty())
        controller.resetCalls()

        // Pass 2 of 3 just ended: the learner speaks, so no audio is playing.
        publishFullLineWait(pass = 2, waitingGapMs = 2_400L)
        composeRule.onNodeWithTag("single_line_loop_1").assertTextContains("单句循环：开")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("single_line_loop_progress_1"))
        composeRule.onNodeWithTag("single_line_loop_progress_1")
            .assertIsDisplayed()
            .assertTextContains("0.5× · 2 / 3 次", substring = true)
            .assertTextContains("跟读留白 2.400s", substring = true)

        // The same action row stops the plan during the silence.
        scrollToLyricAction("single_line_loop_1")
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.waitForIdle()
        assertEquals(1, controller.stopPreviewCalls)
        assertTrue("stopping never queues another pass", controller.previewCalls.isEmpty())
        composeRule.onNodeWithTag("single_line_loop_progress_1").assertDoesNotExist()

        // Selecting another row stops the plan the same way.
        publishFullLineWait(pass = 1, waitingGapMs = 0L)
        controller.resetCalls()
        scrollToLyricAction("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.waitForIdle()
        assertTrue(controller.stopPreviewCalls >= 1)
        assertTrue("a selection change never queues a late pass", controller.previewCalls.isEmpty())
        composeRule.onNodeWithTag("single_line_loop_progress_1").assertDoesNotExist()
    }

    /**
     * Ticket 13: the row whose line and managed purpose match the preview
     * reads its pass, total and gap from that one match; a line change or a
     * speaking wait leaves other rows at the defaults and never rewrites the
     * draft or repeat settings.
     */
    @Test
    fun readerPlaybackShowsOneMatchedLinePassPlanAcrossLineChangesAndWaits() {
        practicePrefsStore.setSpeed(0.5f)
        practicePrefsStore.setRepeatCount(3)
        practicePrefsStore.setGapMs(-1L)
        setDetailContent()

        // Both managed purposes show their own active pass, total and gap.
        publishManagedLinePreview(
            lineId = 1L,
            startMs = 1_000L,
            endMs = 3_000L,
            purpose = PlaybackPurpose.PRACTICE,
            pass = 2,
            totalPasses = 3,
            waitingGapMs = 2_400L,
        )
        scrollToLyricAction("single_line_loop_progress_1")
        composeRule.onNodeWithTag("single_line_loop_progress_1")
            .assertIsDisplayed()
            .assertTextContains("0.5× · 2 / 3 次", substring = true)
            .assertTextContains("跟读留白 2.400s", substring = true)
        composeRule.onNodeWithTag("single_line_loop_progress_2").assertDoesNotExist()
        composeRule.onNodeWithTag("single_line_loop_progress_3").assertDoesNotExist()

        publishManagedLinePreview(
            lineId = 1L,
            startMs = 1_000L,
            endMs = 3_000L,
            purpose = PlaybackPurpose.CURRENT_LINE,
            pass = 3,
            totalPasses = 3,
            waitingGapMs = 1_200L,
        )
        composeRule.onNodeWithTag("single_line_loop_progress_1")
            .assertTextContains("0.5× · 3 / 3 次", substring = true)
            .assertTextContains("跟读留白 1.200s", substring = true)

        // A line change moves the pass plan to the new row; no draft or repeat
        // setting is touched while the gap state changes.
        publishManagedLinePreview(
            lineId = 2L,
            startMs = 3_000L,
            endMs = 5_500L,
            purpose = PlaybackPurpose.CURRENT_LINE,
            pass = 2,
            totalPasses = 3,
            waitingGapMs = 2_400L,
        )
        scrollToLyricAction("single_line_loop_progress_2")
        composeRule.onNodeWithTag("single_line_loop_progress_2")
            .assertIsDisplayed()
            .assertTextContains("0.5× · 2 / 3 次", substring = true)
            .assertTextContains("跟读留白 2.400s", substring = true)
        composeRule.onNodeWithTag("single_line_loop_progress_1").assertDoesNotExist()
        composeRule.onNodeWithTag("single_line_loop_progress_3").assertDoesNotExist()
        assertEquals(3, practicePrefsStore.preferences.value.repeatCount)
        assertEquals(-1L, practicePrefsStore.preferences.value.gapMs)
        assertEquals(0.5f, practicePrefsStore.preferences.value.speed, 0.001f)

        // An unrelated preview on a matching line still leaves the defaults:
        // pass one, configured repeat count, zero wait.
        publishManagedLinePreview(
            lineId = 2L,
            startMs = 3_000L,
            endMs = 5_500L,
            purpose = PlaybackPurpose.LYRIC_PREVIEW,
            pass = 3,
            totalPasses = 3,
            waitingGapMs = 2_400L,
        )
        composeRule.onNodeWithTag("single_line_loop_progress_2")
            .assertTextEquals("0.5× · 1 / 3 次")
        scrollToLyricAction("practice_expand_2")
        composeRule.onNodeWithTag("practice_expand_2").performClick()
        composeRule.onNodeWithTag("practice_duration")
            .assertTextEquals("0.5× · 2.500s · 1 / 3 次")
    }

    /**
     * Ticket 25: both full-line actions ignore the draft A/B, so a narrower
     * selection open in 精听 must not narrow the loop plan.
     */
    @Test
    fun singleLineLoopUsesTheFullLineWithANarrowerDraftOpen() {
        practicePrefsStore.setSpeed(0.5f)
        practicePrefsStore.setRepeatCount(3)
        practicePrefsStore.setGapMs(-1L)
        // Only the draft matters here, so the edits stay silent.
        practicePrefsStore.setAutoAudition(false)
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2_500f) }
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:02.500", substring = true)
        controller.resetCalls()

        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.waitForIdle()
        val expanded = controller.previewCalls.single()
        assertEquals(PlaybackPurpose.CURRENT_LINE, expanded.purpose)
        assertEquals(1_000L, expanded.startMs)
        assertEquals(3_000L, expanded.endMs)
        assertEquals(0.5f, expanded.speed)
        assertEquals(3, expanded.repeatCount)
        assertEquals(-1L, expanded.gapMs)
        // The loop never rewrites the draft A/B.
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:02.500", substring = true)

        // Collapsing 精听 and repeating sends the very same full-line plan.
        composeRule.runOnIdle { controller.state.value = PlaybackState.Idle }
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_editor_1").assertDoesNotExist()
        controller.resetCalls()
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.waitForIdle()
        val collapsed = controller.previewCalls.single()
        assertEquals(PlaybackPurpose.CURRENT_LINE, collapsed.purpose)
        assertEquals(1_000L, collapsed.startMs)
        assertEquals(3_000L, collapsed.endMs)
        assertTrue(collapsed.loop)
        assertEquals(0.5f, collapsed.speed)
        assertEquals(3, collapsed.repeatCount)
        assertEquals(-1L, collapsed.gapMs)
    }

    @Test
    fun invalidTimingLineDisablesPreviewAndStatesWhy() {
        setDetailContent(
            lines = listOf(
                line(order = 1, text = "Broken", start = 2_000L, end = 500L, invalid = true),
            ),
        )

        scrollToLyricAction("lyric_line_1")
        composeRule.onNodeWithTag("lyric_line_text_1").assertTextEquals("Broken")
        composeRule.onNodeWithTag("original_line_1").assertIsNotEnabled()
        composeRule.onNodeWithTag("single_line_loop_1").assertIsNotEnabled()
        composeRule.onNodeWithTag("line_invalid_timing_1", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("line_play_unavailable_1", useUnmergedTree = true)
            .assertTextContains("时间轴无效，无法播放该句切片", substring = true)
    }

    @Test
    fun unselectedLinesAreReadableNeighborsWithoutPlaybackButtons() {
        setDetailContent()
        scrollToLyricAction("lyric_line_2")

        composeRule.onNodeWithTag("lyric_line_2").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_line_text_2").assertTextEquals("Second line")
        composeRule.onNodeWithTag("lyric_line_time_2")
            .assertTextContains("0:03.000", substring = true)
        composeRule.onNodeWithTag("original_line_2").assertDoesNotExist()
        composeRule.onNodeWithTag("single_line_loop_2").assertDoesNotExist()
        composeRule.onNodeWithTag("play_line_2").assertDoesNotExist()
        composeRule.onNodeWithTag("loop_line_2").assertDoesNotExist()
        assertEquals(0, controller.previewCalls.size)
    }

    @Test
    fun longJapaneseNeighborStaysReadableAndActionsShareOneRow() {
        val longJapanese =
            "長い日本語の歌詞を何度も何度も繰り返して歌う練習を続けるために今日も声を揃える"
        setDetailContent(
            lines = listOf(
                line(order = 1, text = longJapanese, start = 1_000L, end = 3_000L),
                line(order = 2, text = "Second line", start = 3_000L, end = 5_500L),
                line(order = 3, text = "Third line", start = 5_500L, end = 8_000L),
            ),
        )

        // Selecting the neighbor keeps line 1 as a plain, readable neighbor.
        scrollToLyricAction("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        scrollToLyricAction("lyric_line_1")
        composeRule.onNodeWithTag("lyric_line_text_1").assertTextEquals(longJapanese)
        composeRule.onNodeWithTag("original_line_1").assertDoesNotExist()
        composeRule.onNodeWithTag("single_line_loop_1").assertDoesNotExist()
        composeRule.onNodeWithTag("practice_expand_1").assertDoesNotExist()

        composeRule.onNodeWithTag("lyric_line_1").performClick()
        composeRule.waitForIdle()
        val originalY = composeRule.onNodeWithTag("original_line_1")
            .fetchSemanticsNode().boundsInRoot.center.y
        val loopY = composeRule.onNodeWithTag("single_line_loop_1")
            .fetchSemanticsNode().boundsInRoot.center.y
        val practiceY = composeRule.onNodeWithTag("practice_expand_1")
            .fetchSemanticsNode().boundsInRoot.center.y
        val tolerancePx = 24f
        assertTrue(kotlin.math.abs(originalY - loopY) <= tolerancePx)
        assertTrue(kotlin.math.abs(loopY - practiceY) <= tolerancePx)
    }

    @Test
    fun selectingALineShowsOneActionRowWithoutStartingAudio() {
        setDetailContent()
        scrollToLyricAction("lyric_line_3")
        composeRule.onNodeWithTag("lyric_line_3").performClick()
        composeRule.waitForIdle()

        assertEquals(0, controller.previewCalls.size)
        composeRule.onNodeWithTag("lyric_line_3").assertIsSelected()
        composeRule.onNodeWithTag("original_line_3").assertIsDisplayed()
        composeRule.onNodeWithTag("single_line_loop_3").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_expand_3")
            .assertIsDisplayed()
            .assertContentDescriptionEquals("精听，已收起")
        composeRule.onNodeWithTag("practice_editor_3").assertDoesNotExist()
        composeRule.onNodeWithTag("original_line_1").assertDoesNotExist()
    }

    @Test
    fun practiceExpandsBelowTheSameRowAndCollapseKeepsTheSelection() {
        setDetailContent()
        scrollToLyricAction("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("practice_expand_2").performClick()

        composeRule.onNodeWithTag("practice_editor_2").assertIsDisplayed()
        composeRule.onNodeWithTag("original_line_2").assertIsDisplayed()
        composeRule.onNodeWithTag("single_line_loop_2").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_expand_2")
            .assertContentDescriptionEquals("精听，已展开")

        composeRule.onNodeWithTag("practice_expand_2").performClick()
        composeRule.onNodeWithTag("practice_editor_2").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("practice_expand_2")
            .assertContentDescriptionEquals("精听，已收起")
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
    }

    @Test
    fun selectingAnotherLineStopsPracticeAndMovesTheActions() {
        setDetailContent()
        scrollToLyricAction("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("practice_expand_2").performClick()
        composeRule.onNodeWithTag("practice_audition").performClick()
        composeRule.waitForIdle()
        controller.resetCalls()

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_3"))
        composeRule.onNodeWithTag("lyric_line_3").performClick()
        composeRule.waitForIdle()

        assertTrue(controller.stopPreviewCalls >= 1)
        composeRule.onNodeWithTag("practice_editor_2").assertDoesNotExist()
        composeRule.onNodeWithTag("original_line_3").assertIsDisplayed()
        composeRule.onNodeWithTag("original_line_2").assertDoesNotExist()
    }

    @Test
    fun selectingAnotherLineStopsThePreview() {
        setDetailContent()
        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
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
                        practicePreferencesStore = practicePrefsStore,
                        practiceWaveformLoader = defaultWaveformLoader,
                    )
                }
            }
        }
        // Ticket 05: leaving the song back to the library still ends intensive
        // listening; only leaving the foreground narrows to the current line.
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)
        controller.resetCalls()

        visible.value = false
        composeRule.waitForIdle()
        assertTrue(controller.stopPreviewCalls >= 1)
        assertTrue(controller.releaseCalls >= 1)
        assertEquals(PlaybackState.Idle, controller.state.value)
    }

    // ---- Ticket 05: leaving the foreground and returning to the library ----

    @Test
    fun leavingForegroundKeepsFullSongPlaying() {
        val owner = setBackgroundDetailContent()
        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackState.PlayingMain(7L, 0L), controller.state.value)
        controller.resetCalls()

        leaveForeground(owner)

        assertEquals(PlaybackState.PlayingMain(7L, 0L), controller.state.value)
        assertEquals("the full song keeps playing", 0, controller.pauseMainCalls)
        assertEquals(0, controller.stopPreviewCalls)
        assertEquals(0, controller.releaseCalls)
    }

    @Test
    fun leavingForegroundKeepsOriginalLinePlayingAndLeavesTheDraftUntouched() {
        practicePrefsStore.setAutoAudition(false)
        val clipDao = FakePracticeClipDao()
        kotlinx.coroutines.runBlocking {
            clipDao.insert(
                PracticeClipEntity(
                    externalUuid = "clip-bg-1",
                    trackId = 7L,
                    lyricLineId = 2L,
                    lineKey = "en|Second line|2",
                    lineOrder = 2,
                    contextText = "Second line",
                    occurrenceId = null,
                    utf16Start = null,
                    utf16End = null,
                    selectedText = null,
                    name = "Saved clip",
                    startMs = 3_100L,
                    endMs = 4_200L,
                    source = PRACTICE_CLIP_SOURCE_EXTERNAL,
                    estimated = false,
                    createdAt = 1L,
                ),
            )
        }
        val clipsBefore = clipDao.all
        val owner = setBackgroundDetailContent(clipDao = clipDao)
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2_500f) }
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_count_5").performScrollTo().performClick()
        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        val request = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.CURRENT_LINE, request.purpose)
        assertFalse(request.loop)
        controller.resetCalls()

        leaveForeground(owner)

        assertEquals(0, controller.stopPreviewCalls)
        assertEquals(0, controller.pauseMainCalls)
        val previewing = controller.state.value as PlaybackState.Previewing
        assertEquals(PlaybackPurpose.CURRENT_LINE, previewing.purpose)
        assertEquals(1L, previewing.lineId)
        assertFalse(previewing.loop)
        // Draft range, focused endpoint, speed and repeat plan are untouched.
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:02.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time").assertIsSelected()
        composeRule.onNodeWithTag("practice_start_time").assertIsNotSelected()
        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_count_5").performScrollTo().assertIsSelected()
        assertEquals(0.5f, practicePrefsStore.preferences.value.speed)
        assertEquals(5, practicePrefsStore.preferences.value.repeatCount)
        assertEquals("saved clips survive leaving the foreground", clipsBefore, clipDao.all)
    }

    @Test
    fun leavingForegroundKeepsSingleLineLoopPlayingAndLeavesThePlanUntouched() {
        practicePrefsStore.setAutoAudition(false)
        val owner = setBackgroundDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(2_500f) }
        composeRule.onNodeWithTag("practice_start_time")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(1_500f) }
        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_count_5").performScrollTo().performClick()
        scrollToLyricAction("single_line_loop_1")
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        composeRule.waitForIdle()
        val request = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.CURRENT_LINE, request.purpose)
        assertTrue(request.loop)
        assertEquals(1_000L, request.startMs)
        assertEquals(3_000L, request.endMs)
        assertEquals(0.5f, request.speed)
        assertEquals(5, request.repeatCount)
        controller.resetCalls()

        leaveForeground(owner)

        assertEquals(0, controller.stopPreviewCalls)
        assertEquals(0, controller.pauseMainCalls)
        val previewing = controller.state.value as PlaybackState.Previewing
        assertEquals(PlaybackPurpose.CURRENT_LINE, previewing.purpose)
        assertTrue(previewing.loop)
        assertEquals(5, previewing.totalPasses)
        // The draft range and repeat plan survive the background loop.
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.500", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:02.500", substring = true)
        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_count_5").performScrollTo().assertIsSelected()
    }

    @Test
    fun leavingForegroundStopsIntensiveListeningPassesAndSpeakingGap() {
        val owner = setBackgroundDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)
        controller.resetCalls()

        leaveForeground(owner)

        assertTrue(controller.stopPreviewCalls >= 1)
        assertEquals(PlaybackState.Idle, controller.state.value)
        assertTrue(controller.previewCalls.isEmpty())

        // A pass waiting in the speaking gap is stopped the same way, and the
        // stopped plan never queues another pass.
        returnToForeground(owner)
        controller.resetCalls()
        controller.state.value = PlaybackState.Previewing(
            lineId = 1L,
            loop = true,
            startMs = 1_000L,
            endMs = 3_000L,
            purpose = PlaybackPurpose.PRACTICE,
            pass = 1,
            totalPasses = 3,
            waiting = true,
            gapWaitMs = 2_000L,
            gapToken = 9L,
            gapMs = 2_000L,
        )
        composeRule.waitForIdle()
        leaveForeground(owner)
        assertTrue(controller.stopPreviewCalls >= 1)
        assertEquals(PlaybackState.Idle, controller.state.value)
        assertTrue("a stopped pass never starts another", controller.previewCalls.isEmpty())
    }

    @Test
    fun leavingForegroundCancelsPendingBoundaryAuditionAndStopsAuditionPreview() {
        practicePrefsStore.setAutoAudition(true)
        val audition = BoundaryAuditionScheduler(debounceMs = 60_000L)
        val owner = setBackgroundDetailContent(audition = audition)
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performScrollTo().performClick()
        assertTrue(audition.hasPending())
        val staleToken = audition.pendingToken()!!
        controller.resetCalls()

        leaveForeground(owner)

        assertFalse(audition.hasPending())
        assertNull(audition.consume(staleToken, Long.MAX_VALUE))
        assertTrue(controller.previewCalls.isEmpty())

        // A live audition or ordinary lyric preview is still stopped on leaving.
        listOf(PlaybackPurpose.AUDITION, PlaybackPurpose.LYRIC_PREVIEW).forEach { purpose ->
            returnToForeground(owner)
            controller.state.value = PlaybackState.Previewing(
                lineId = 1L,
                loop = false,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = purpose,
            )
            composeRule.waitForIdle()
            controller.resetCalls()
            leaveForeground(owner)
            assertTrue("$purpose must stop", controller.stopPreviewCalls >= 1)
            assertEquals(PlaybackState.Idle, controller.state.value)
        }
    }

    @Test
    fun withoutBackgroundCurrentLineStopsWhenLeavingForeground() {
        val owner = setBackgroundDetailContent(backgroundAvailable = { false })
        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackPurpose.CURRENT_LINE, controller.previewCalls.last().purpose)
        controller.resetCalls()

        leaveForeground(owner)

        assertTrue(controller.stopPreviewCalls >= 1)
        assertEquals(PlaybackState.Idle, controller.state.value)
        assertEquals(0, controller.pauseMainCalls)
    }

    @Test
    fun withoutBackgroundFullSongPausesWhenLeavingForeground() {
        val owner = setBackgroundDetailContent(backgroundAvailable = { false })
        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackState.PlayingMain(7L, 0L), controller.state.value)
        controller.resetCalls()

        leaveForeground(owner)

        assertEquals(1, controller.pauseMainCalls)
        assertTrue(controller.state.value is PlaybackState.MainPaused)
        assertEquals(0, controller.stopPreviewCalls)
        assertEquals(0, controller.releaseCalls)
    }

    /**
     * Ticket 08: an already paused song also stays silent when the reader
     * leaves with notifications denied; foreground return offers an explicit
     * resume at the same position without starting audio on its own.
     */
    @Test
    fun withoutBackgroundAlreadyPausedSongStaysSilentAndResumesOnlyOnExplicitForegroundAction() {
        var available = false
        val owner = setBackgroundDetailContent(backgroundAvailable = { available })
        controller.playTrack(7L, "content://media/t08-track")
        controller.seekMain(3_456L)
        controller.pauseMain()
        controller.resetCalls()
        val paused = PlaybackState.MainPaused(7L, 3_456L)
        assertEquals(paused, controller.state.value)

        leaveForeground(owner)

        assertTrue(controller.readerOffScreen)
        assertEquals(0, controller.pauseMainCalls)
        assertEquals(0, controller.playTrackCalls)
        assertEquals(0, controller.stopPreviewCalls)
        assertEquals(0, controller.restoreMainCalls)
        assertEquals(paused, controller.state.value)

        // Restoring availability while still off screen starts no audio.
        available = true
        composeRule.waitForIdle()
        assertEquals(0, controller.playTrackCalls)
        assertEquals(paused, controller.state.value)

        returnToForeground(owner)
        assertFalse(controller.readerOffScreen)
        assertEquals(0, controller.playTrackCalls)
        assertEquals(paused, controller.state.value)

        scrollToLyricAction("main_play_pause")
        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.waitForIdle()
        assertEquals(1, controller.playTrackCalls)
        assertEquals(PlaybackState.PlayingMain(7L, 3_456L), controller.state.value)
    }

    @Test
    fun parkedFullSongPositionSurvivesBackgroundCurrentLineAndExplicitResumeReturnsToIt() {
        controller.playTrack(trackId = 7L, uri = "content://media/t05-track")
        val owner = setBackgroundDetailContent()
        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        assertEquals(PlaybackPurpose.CURRENT_LINE, controller.previewCalls.last().purpose)
        // The coordinator parked the full song here before the line started.
        controller.position = 9_876L
        controller.resetCalls()

        leaveForeground(owner)
        assertEquals(0, controller.stopPreviewCalls)
        assertTrue(controller.state.value is PlaybackState.Previewing)
        returnToForeground(owner)

        // The line ends in the background: the song stays parked at 9.876 s.
        controller.showParkedSong(trackId = 7L, resumePositionMs = 9_876L, wasPlaying = false)
        composeRule.waitForIdle()
        assertEquals(0, controller.playTrackCalls)
        assertEquals(0, controller.restoreMainCalls)

        scrollToLyricAction("main_play_pause")
        composeRule.onNodeWithTag("main_play_pause").performClick()
        composeRule.waitForIdle()
        assertEquals(1, controller.playTrackCalls)
        assertEquals(PlaybackState.PlayingMain(7L, 9_876L), controller.state.value)
    }

    @Test
    fun returningToLibraryFromBackgroundCurrentLineStopsReleasesAndRemovesNotification() {
        var backCalls = 0
        val owner = setBackgroundDetailContent(onBack = { backCalls += 1 })
        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        leaveForeground(owner)
        assertEquals(0, controller.stopPreviewCalls)
        returnToForeground(owner)
        controller.resetCalls()

        composeRule.onNodeWithTag("track_detail_back").performClick()
        composeRule.waitForIdle()

        assertEquals(1, backCalls)
        assertTrue(controller.stopPreviewCalls >= 1)
        assertEquals(1, controller.releaseCalls)
        assertEquals(PlaybackState.Idle, controller.state.value)
    }

    // ---- Ticket 06: returning to the playing line ----

    /**
     * Ticket 06: a line reached from the notification or the headphones while
     * the screen was away is the selected line when the reader returns, and
     * returning only selects: playback, draft and preferences stay untouched.
     */
    @Test
    fun returningToForegroundSelectsTheLineReachedWhileAway() {
        val owner = setBackgroundDetailContent()
        composeRule.waitForIdle()
        scrollToLyricAction("lyric_line_1")
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        controller.resetCalls()
        leaveForeground(owner)

        // The background queue already moved playback to the second line.
        controller.state.value = PlaybackState.Previewing(
            lineId = 2L,
            loop = true,
            startMs = 3_000L,
            endMs = 5_500L,
            purpose = PlaybackPurpose.CURRENT_LINE,
            repeatCount = 3,
            totalPasses = 3,
        )
        composeRule.waitForIdle()
        returnToForeground(owner)

        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        val playing = controller.state.value as PlaybackState.Previewing
        assertEquals(2L, playing.lineId)
        assertTrue(playing.loop)
        assertEquals(3, playing.totalPasses)
        assertEquals(0, controller.stopPreviewCalls)
        assertEquals(0, controller.pauseMainCalls)
        assertEquals(0, controller.releaseCalls)
        assertTrue("returning selects only and starts no audio", controller.previewCalls.isEmpty())
    }

    /**
     * Ticket 06: a line change reported while the reader is alive (from the
     * notification or the headphones) selects the playing line; practice,
     * audition and ordinary previews keep the existing reader selection.
     */
    @Test
    fun lineChangeWhileTheScreenIsAliveSelectsThePlayingLineWithoutTouchingAudio() {
        setBackgroundDetailContent()
        composeRule.waitForIdle()
        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        assertEquals(1, controller.previewCalls.size)
        controller.resetCalls()

        controller.state.value = PlaybackState.Previewing(
            lineId = 3L,
            loop = false,
            startMs = 5_500L,
            endMs = 8_000L,
            purpose = PlaybackPurpose.CURRENT_LINE,
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lyric_line_3").assertIsSelected()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Third line")
        assertTrue(controller.state.value is PlaybackState.Previewing)
        assertEquals(0, controller.stopPreviewCalls)
        assertEquals(0, controller.pauseMainCalls)
        assertEquals(0, controller.releaseCalls)
        assertTrue("a line change starts no audio", controller.previewCalls.isEmpty())

        listOf(
            PlaybackPurpose.PRACTICE,
            PlaybackPurpose.AUDITION,
            PlaybackPurpose.LYRIC_PREVIEW,
        ).forEach { purpose ->
            controller.state.value = PlaybackState.Previewing(
                lineId = 2L,
                loop = false,
                startMs = 3_000L,
                endMs = 5_500L,
                purpose = purpose,
            )
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("lyric_line_3").assertIsSelected()
        }
    }

    /**
     * Ticket 06: a notification tap carries the song and line through the app's
     * reader entry point, so opening that identity selects the requested line.
     */
    @Test
    fun openingTheNotificationLineIdentitySelectsThatLine() {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity().copy(initialLineId = 2L),
                    lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    practicePreferencesStore = practicePrefsStore,
                    practiceWaveformLoader = defaultWaveformLoader,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        assertTrue(controller.previewCalls.isEmpty())
    }

    @Test
    fun stalePermissionDisablesMainPlaybackAndSaysHowToRecover() {
        mediaSource.value = healthySource(MediaHealthState.STALE_PERMISSION)
        setDetailContent()

        composeRule.onNodeWithTag("main_play_pause").assertIsNotEnabled()
        composeRule.onNodeWithTag("main_play_unavailable", useUnmergedTree = true)
            .assertTextContains("音频不可用")
        composeRule.onNodeWithTag("main_play_unavailable_detail", useUnmergedTree = true)
            .assertTextContains("仍可浏览歌词、编辑笔记和管理练习片段。")
        composeRule.onNodeWithTag("main_play_unavailable_reason", useUnmergedTree = true)
            .assertTextContains("重新关联音频", substring = true)
        composeRule.onNodeWithTag("track_media_health")
            .assertTextContains("权限失效", substring = true)
    }

    @Test
    fun readableTemporaryAudioStaysPlayableWithTheExactWarning() {
        mediaSource.value = healthySource(MediaHealthState.NOT_PERSISTABLE).copy(
            permissionState = "NOT_PERSISTABLE",
        )
        setDetailContent()

        composeRule.onNodeWithTag("track_media_temporary_warning", useUnmergedTree = true)
            .assertTextEquals("仅临时可读，失效后可重新关联")
        composeRule.onNodeWithTag("main_play_unavailable").assertDoesNotExist()
        composeRule.onNodeWithTag("track_media_health")
            .assertTextContains("仅临时可读", substring = true)
        composeRule.onNodeWithTag("main_play_pause").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(1, controller.playTrackCalls)
    }

    @Test
    fun playbackFailureTriggersTheAccessProbeCallback() {
        var failures = 0
        setDetailContent(onPlaybackFailure = { failures += 1 })

        controller.state.value = PlaybackState.Error(PlaybackStage.PREVIEW, "解码失败")
        composeRule.waitUntil(timeoutMillis = 5_000L) { failures == 1 }
        assertEquals(1, failures)
    }

    @Test
    fun unavailableAudioKeepsLyricsAndLyricManagementReachable() {
        mediaSource.value = healthySource(MediaHealthState.STALE_PERMISSION)
        var manageCalls = 0
        setDetailContent(onOpenLyricManagement = { manageCalls += 1 })

        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("main_play_pause").assertIsNotEnabled()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_lyric_management")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, manageCalls)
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
        // The row tap selects in place (P15), so the transport above the list is
        // asked for explicitly instead of relying on a scroll to the card.
        composeRule.onNodeWithTag("follow_playback").assertIsOff()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")
        composeRule.onNodeWithTag("playback_seek").assertIsDisplayed()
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
        scrollToLyricAction("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        scrollToLyricAction("original_line_2")
        composeRule.onNodeWithTag("original_line_2").performClick()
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

        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()

        // The clip must come from the normalized layer, never the raw LRC stamp.
        val call = controller.previewCalls.last()
        assertEquals(1_000L, call.startMs)
        assertEquals(3_000L, call.endMs)
    }

    @Test
    fun previewingAnotherLineMakesItTheCurrentLine() {
        setDetailContent()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("First line")

        // The neighbor is only a tappable line until it is selected; its
        // storyboard action row appears after selection.
        scrollToLyricAction("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("original_line_2").performClick()
        composeRule.waitForIdle()

        assertEquals(2L, controller.previewCalls.last().lineId)
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Second line")
        // Selecting line 2 stops any previous line's audio, then 原句 starts
        // this line's preview; the selection itself must not cancel it.
        assertTrue(controller.stopPreviewCalls >= 1)
        scrollToLyricAction("preview_status")
        composeRule.onNodeWithTag("preview_status")
            .assertTextContains("预览中", substring = true)
    }

    @Test
    fun noAudioSourceDisablesPlaybackAndExplainsWhy() {
        mediaSource.value = null
        setDetailContent()

        composeRule.onNodeWithTag("main_play_pause").assertIsNotEnabled()
        composeRule.onNodeWithTag("main_play_unavailable", useUnmergedTree = true)
            .assertTextContains("音频不可用", substring = true)
        composeRule.onNodeWithTag("track_media_health")
            .assertTextContains("未关联音频", substring = true)
        scrollToLyricAction("original_line_1")
        composeRule.onNodeWithTag("original_line_1").assertIsNotEnabled()
    }

    @Test
    fun relinkStaysReachableWhenAudioIsMissingAndStopsStalePracticePreview() {
        mediaSource.value = null
        var relinkTaps = 0
        setDetailContent(onRelinkAudio = { relinkTaps += 1 })

        composeRule.onNodeWithTag("track_relink_audio")
            .assertTextContains("重新关联音频", substring = true)
            .performClick()
        assertEquals(1, relinkTaps)
        assertEquals(PlaybackState.Idle, controller.state.value)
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
    fun settingsFromEditorAndSongActionsKeepTheDraftAndStaySilent() {
        controller.playTrack(trackId = 7L, uri = "content://media/t05-track")
        controller.position = 1_750L
        setDetailContent(identity = identity().copy(trackDurationMs = 8_000L))
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_start_time").performClick()
        composeRule.onNodeWithTag("practice_minus").performClick()
        val startBefore = endpointMs("practice_start_time")
        val endBefore = endpointMs("practice_end_time")
        assertEquals(800L, startBefore)
        assertEquals(3_000L, endBefore)
        controller.resetCalls()

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_done").performClick()
        composeRule.onNodeWithTag("practice_settings_dialog").assertDoesNotExist()
        assertEquals(startBefore, endpointMs("practice_start_time"))
        assertEquals(endBefore, endpointMs("practice_end_time"))
        assertEquals(1_750L, controller.mainPositionMs())
        assertEquals(0, controller.previewCalls.size)

        openSongActionSettings()
        composeRule.onNodeWithTag("practice_settings_close").performClick()
        composeRule.onNodeWithTag("practice_settings_dialog").assertDoesNotExist()
        assertEquals(startBefore, endpointMs("practice_start_time"))
        assertEquals(endBefore, endpointMs("practice_end_time"))
        assertEquals(1_750L, controller.mainPositionMs())
        assertEquals(0, controller.previewCalls.size)
    }

    @Test
    fun dragAndNudgeStepsChangeIndependentlyAndImmediately() {
        setDetailContent(
            lines = listOf(line(order = 1, text = "Timed passage", start = 12_450L, end = 14_450L)),
            identity = identity().copy(trackDurationMs = 40_000L),
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_editor_1").performScrollTo()
        composeRule.onNodeWithTag("practice_minus").assertTextContains("−0.2s")
        assertEquals(1_000L, practicePrefsStore.preferences.value.dragStepMs)
        assertEquals(200L, practicePrefsStore.preferences.value.nudgeStepMs)

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_drag_2000").performClick()
        assertEquals(2_000L, practicePrefsStore.preferences.value.dragStepMs)
        assertEquals(200L, practicePrefsStore.preferences.value.nudgeStepMs)
        composeRule.onNodeWithTag("practice_settings_fine_50").performClick()
        assertEquals(2_000L, practicePrefsStore.preferences.value.dragStepMs)
        assertEquals(50L, practicePrefsStore.preferences.value.nudgeStepMs)
        composeRule.onNodeWithTag("practice_settings_done").performClick()

        composeRule.onNodeWithTag("practice_minus").assertTextContains("−0.05s")
        composeRule.onNodeWithTag("practice_plus").assertTextContains("+0.05s")
        composeRule.onNodeWithTag("practice_plus").assertContentDescriptionEquals("起点加 0.05 秒")
        composeRule.onNodeWithTag("practice_plus").performClick()
        assertEquals(12_500L, endpointMs("practice_start_time"))

        // 900 ms is less than one 2 000 ms drag step: the gesture stays silent.
        dragStartByMs(startHandleMs = 12_500L, deltaMs = 900L, windowStartMs = 11_350L, windowSpanMs = 4_200L)
        assertEquals(12_500L, endpointMs("practice_start_time"))

        // Changing only the drag step leaves the nudge preference and label alone.
        openSongActionSettings()
        composeRule.onNodeWithTag("practice_settings_drag_200").performClick()
        composeRule.onNodeWithTag("practice_settings_done").performClick()
        assertEquals(200L, practicePrefsStore.preferences.value.dragStepMs)
        assertEquals(50L, practicePrefsStore.preferences.value.nudgeStepMs)
        composeRule.onNodeWithTag("practice_minus").assertTextContains("−0.05s")

        dragStartByMs(startHandleMs = 12_500L, deltaMs = 800L, windowStartMs = 11_350L, windowSpanMs = 4_200L)
        assertEquals(13_300L, endpointMs("practice_start_time"))
    }

    @Test
    fun stepsPersistAcrossRestartAndOtherSongAndResetKeepsTheCurrentRange() {
        val currentIdentity = mutableStateOf(identity().copy(trackDurationMs = 8_000L))
        val currentStore = mutableStateOf<PracticePreferencesStore>(practicePrefsStore)
        val dataSource = FakeLyricLineDataSource(threeLines())
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = currentIdentity.value,
                    lyricLineDataSource = dataSource,
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    practicePreferencesStore = currentStore.value,
                    practiceWaveformLoader = defaultWaveformLoader,
                )
            }
        }
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_drag_2000").performClick()
        composeRule.onNodeWithTag("practice_settings_fine_500").performClick()
        composeRule.onNodeWithTag("practice_settings_done").performClick()

        // A fresh store reading the same SharedPreferences plus a different
        // song models a restarted app opening another track.
        val restartedStore = SharedPreferencesPracticePreferencesStore(practicePrefs)
        composeRule.runOnIdle {
            currentStore.value = restartedStore
            currentIdentity.value = identity().copy(
                trackId = 8L,
                title = "Another song",
                trackDurationMs = 8_000L,
            )
        }
        composeRule.waitForIdle()
        assertEquals(2_000L, restartedStore.preferences.value.dragStepMs)
        assertEquals(500L, restartedStore.preferences.value.nudgeStepMs)
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_plus").assertTextContains("+0.5s")

        composeRule.onNodeWithTag("practice_start_time_input").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_start_time_input").performTextInput("1.234")
        composeRule.onNodeWithTag("practice_start_time_input").performImeAction()
        assertEquals(1_234L, endpointMs("practice_start_time"))

        // A completed edit may have queued its own audition; this test is about
        // reset preserving the range, not about that sound. The count is taken
        // once the settings dialog is open so a pending edit audition that lands
        // while the keyboard closes is not attributed to the reset.
        openEditorSettings()
        val previewCallsBeforeReset = controller.previewCalls.size
        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1_000L, restartedStore.preferences.value.dragStepMs)
        assertEquals(200L, restartedStore.preferences.value.nudgeStepMs)
        composeRule.onNodeWithTag("practice_settings_done").performClick()
        assertEquals(1_234L, endpointMs("practice_start_time"))
        assertEquals(3_000L, endpointMs("practice_end_time"))
        composeRule.onNodeWithTag("practice_minus").assertTextContains("−0.2s")
        assertEquals(
            "reset starts no new audio",
            previewCallsBeforeReset,
            controller.previewCalls.size,
        )
    }

    @Test
    fun automaticAuditionRequestsTheEditedEdgeAndSkipsFocusOrInvalidEdits() {
        val audition = BoundaryAuditionScheduler(debounceMs = 0L)
        setDetailContent(
            identity = identity().copy(trackDurationMs = 20_000L),
            audition = audition,
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        controller.resetCalls()

        // Tapping a handle changes focus only: it must never start audio.
        composeRule.onNodeWithTag("practice_start_time").performClick()
        composeRule.waitForIdle()
        assertEquals(0, controller.previewCalls.size)
        assertFalse(audition.hasPending())

        // Invalid direct input keeps the last valid range and stays silent.
        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_end_time_input").performTextInput("bad")
        composeRule.onNodeWithTag("practice_end_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_time_error").assertIsDisplayed()
        assertEquals(0, controller.previewCalls.size)
        assertFalse(audition.hasPending())

        // A valid end entry auditions that edge (last 950 ms).
        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_end_time_input").performTextInput("5.000")
        composeRule.onNodeWithTag("practice_end_time_input").performImeAction()
        composeRule.waitUntil(2_000) { controller.previewCalls.isNotEmpty() }
        val endEdit = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.AUDITION, endEdit.purpose)
        assertFalse(endEdit.loop)
        assertEquals(4_050L, endEdit.startMs)
        assertEquals(5_000L, endEdit.endMs)

        // A start nudge auditions the first 950 ms of the revised selection.
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_start_time").performClick()
        composeRule.onNodeWithTag("practice_minus").performClick()
        composeRule.waitUntil(2_000) { controller.previewCalls.isNotEmpty() }
        val startEdit = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.AUDITION, startEdit.purpose)
        assertEquals(800L, startEdit.startMs)
        assertEquals(1_750L, startEdit.endMs)

        // A short selection is clipped at its own end, never padded.
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_end_time_input").performTextInput("1.400")
        composeRule.onNodeWithTag("practice_end_time_input").performImeAction()
        composeRule.waitUntil(2_000) { controller.previewCalls.isNotEmpty() }
        val shortEdit = controller.previewCalls.last()
        assertEquals(800L, shortEdit.startMs)
        assertEquals(1_400L, shortEdit.endMs)
    }

    @Test
    fun dragReleaseAuditionsTheMovedEdgeButAFocusTapAndNoOpDragStaySilent() {
        controller.duration = 40_000L
        val audition = BoundaryAuditionScheduler(debounceMs = 0L)
        setDetailContent(
            lines = listOf(line(order = 1, text = "Timed passage", start = 12_450L, end = 16_000L)),
            identity = identity().copy(trackDurationMs = 40_000L),
            audition = audition,
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_editor_1").performScrollTo()
        val slider = composeRule.onNodeWithTag("practice_range_slider")
        slider.performScrollTo().assertIsDisplayed()
        composeRule.waitForIdle()
        val sliderWidth = slider.fetchSemanticsNode().size.width.toFloat()
        val dragStartX = sliderWidth * (1_100f / 5_750f)
        val dragEndX = sliderWidth * (2_100f / 5_750f)

        // One full step on release auditions the first 950 ms of the selection.
        slider.performTouchInput {
            swipe(start = Offset(dragStartX, centerY), end = Offset(dragEndX, centerY), durationMillis = 500)
        }
        composeRule.waitForIdle()
        assertEquals(13_450L, endpointMs("practice_start_time"))
        composeRule.waitUntil(2_000) { controller.previewCalls.isNotEmpty() }
        val audited = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.AUDITION, audited.purpose)
        assertEquals(13_450L, audited.startMs)
        assertEquals(14_400L, audited.endMs)

        controller.resetCalls()
        // A focus tap alone stays silent.
        slider.performTouchInput {
            down(1, Offset(dragStartX, centerY))
            up(1)
        }
        composeRule.waitForIdle()
        assertEquals(0, controller.previewCalls.size)
        assertFalse(audition.hasPending())
    }

    @Test
    fun disablingAutoAuditionCancelsPendingSoundAndPersistsAcrossRestart() {
        val audition = BoundaryAuditionScheduler(debounceMs = 60_000L)
        setDetailContent(
            identity = identity().copy(trackDurationMs = 20_000L),
            audition = audition,
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        assertTrue(practicePrefsStore.preferences.value.autoAudition)

        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        assertTrue(audition.hasPending())

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_auto").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(practicePrefsStore.preferences.value.autoAudition)
        assertFalse(audition.hasPending())
        composeRule.onNodeWithTag("practice_settings_done").performClick()

        composeRule.onNodeWithTag("practice_plus").performClick()
        composeRule.waitForIdle()
        assertFalse(audition.hasPending())
        assertEquals(0, controller.previewCalls.size)

        val restarted = SharedPreferencesPracticePreferencesStore(practicePrefs)
        assertFalse(restarted.preferences.value.autoAudition)
        composeRule.runOnIdle { restarted.reset() }
        assertTrue(
            SharedPreferencesPracticePreferencesStore(practicePrefs)
                .preferences.value.autoAudition,
        )
    }

    @Test
    fun stopManualPlaybackAndCardChangeCancelPendingAudition() {
        val audition = BoundaryAuditionScheduler(debounceMs = 60_000L)
        setDetailContent(
            identity = identity().copy(trackDurationMs = 20_000L),
            audition = audition,
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_audition").performClick()
        composeRule.waitForIdle()
        controller.resetCalls()

        // Manual playback cancels a queued automatic audition.
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        assertTrue(audition.hasPending())
        composeRule.onNodeWithTag("practice_audition").performClick()
        composeRule.waitForIdle()
        assertFalse(audition.hasPending())
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)
        controller.resetCalls()

        // Stop cancels the next one.
        composeRule.onNodeWithTag("practice_plus").performClick()
        assertTrue(audition.hasPending())
        composeRule.onNodeWithTag("stop_practice_1").performClick()
        composeRule.waitForIdle()
        assertFalse(audition.hasPending())

        // Switching cards cancels the next one too.
        composeRule.onNodeWithTag("practice_plus").performClick()
        assertTrue(audition.hasPending())
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.waitForIdle()
        assertFalse(audition.hasPending())
        assertEquals(0, controller.previewCalls.size)
    }

    @Test
    fun editingDuringASelectionLoopRestartsTheLoopWithoutABoundaryAudition() {
        val audition = BoundaryAuditionScheduler(debounceMs = 0L)
        setDetailContent(
            identity = identity().copy(trackDurationMs = 20_000L),
            audition = audition,
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_loop").performClick()
        composeRule.waitForIdle()
        controller.resetCalls()

        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        composeRule.waitForIdle()

        assertEquals(1, controller.previewCalls.size)
        val restarted = controller.previewCalls.single()
        assertEquals(PlaybackPurpose.PRACTICE, restarted.purpose)
        assertTrue(restarted.loop)
        assertEquals(1_000L, restarted.startMs)
        assertEquals(3_200L, restarted.endMs)
        assertFalse(audition.hasPending())
    }

    @Test
    fun speedAndCountChoicesAreSharedAndCarryIntoPracticeRequests() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_duration").performScrollTo()
            .assertTextContains("1×", substring = true)
            .assertTextContains("∞", substring = true)

        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_count_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0.5f, practicePrefsStore.preferences.value.speed)
        assertEquals(3, practicePrefsStore.preferences.value.repeatCount)
        composeRule.onNodeWithTag("practice_duration")
            .assertTextContains("0.5×", substring = true)
            .assertTextContains("1 / 3 次", substring = true)

        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        val oneShot = controller.previewCalls.last()
        assertEquals(0.5f, oneShot.speed)
        assertEquals(3, oneShot.repeatCount)
        assertEquals(1, oneShot.totalPasses)

        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        val loop = controller.previewCalls.last()
        assertEquals(0.5f, loop.speed)
        assertEquals(3, loop.repeatCount)
        assertEquals(3, loop.totalPasses)
    }

    @Test
    fun settingsSpeedAndCountAgreeWithInlineAndResetToDefaults() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_speed_0.75")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_count_5")
            .performScrollTo().performClick()
        assertEquals(0.75f, practicePrefsStore.preferences.value.speed)
        assertEquals(5, practicePrefsStore.preferences.value.repeatCount)
        composeRule.onNodeWithTag("practice_settings_done").performClick()

        composeRule.onNodeWithTag("practice_duration").performScrollTo()
            .assertTextContains("0.75×", substring = true)
            .assertTextContains("1 / 5 次", substring = true)

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_speed_0.75")
            .performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_count_5")
            .performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        assertEquals(1f, practicePrefsStore.preferences.value.speed)
        assertEquals(0, practicePrefsStore.preferences.value.repeatCount)
        composeRule.onNodeWithTag("practice_settings_done").performClick()
        composeRule.onNodeWithTag("practice_duration").performScrollTo()
            .assertTextContains("1×", substring = true)
            .assertTextContains("∞", substring = true)
    }

    @Test
    fun passCountDisplayFollowsControlledCompletionEvents() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_count_3").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()

        fun showPass(pass: Int, total: Int, count: Int = 3) {
            controller.state.value = PlaybackState.Previewing(
                lineId = 1L,
                loop = true,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = PlaybackPurpose.PRACTICE,
                speed = 0.5f,
                repeatCount = count,
                pass = pass,
                totalPasses = total,
            )
            composeRule.waitForIdle()
        }

        showPass(pass = 2, total = 3)
        composeRule.onNodeWithTag("practice_duration").performScrollTo()
            .assertTextContains("2 / 3 次", substring = true)
        showPass(pass = 3, total = 3)
        composeRule.onNodeWithTag("practice_duration")
            .assertTextContains("3 / 3 次", substring = true)
        // Stop stays reachable while a pass is playing.
        composeRule.onNodeWithTag("stop_practice_1").performScrollTo().assertIsEnabled()

        showPass(pass = 4, total = 0, count = 0)
        composeRule.onNodeWithTag("practice_duration")
            .assertTextContains("4 / ∞ 次", substring = true)
    }

    @Test
    fun fullLineActionsKeepOriginalNormalSpeedAndLoopUsesSelection() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_count_5").performScrollTo().performClick()
        controller.resetCalls()

        scrollToLyricAction("single_line_loop_1")
        composeRule.onNodeWithTag("single_line_loop_1").performClick()
        val fullLoop = controller.previewCalls.last()
        assertEquals(1_000L, fullLoop.startMs)
        assertEquals(3_000L, fullLoop.endMs)
        assertTrue(fullLoop.loop)
        assertEquals(0.5f, fullLoop.speed)
        assertEquals(5, fullLoop.repeatCount)
        assertEquals(5, fullLoop.totalPasses)

        composeRule.onNodeWithTag("original_line_1").performClick()
        val original = controller.previewCalls.last()
        assertEquals(1_000L, original.startMs)
        assertEquals(3_000L, original.endMs)
        assertFalse(original.loop)
        assertEquals(1f, original.speed)
        assertEquals(1, original.totalPasses)
    }

    @Test
    fun speedAndCountPersistAcrossRestartWithoutChangingTheRange() {
        val currentStore = mutableStateOf<PracticePreferencesStore>(practicePrefsStore)
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity(),
                    lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    practicePreferencesStore = currentStore.value,
                    practiceWaveformLoader = defaultWaveformLoader,
                )
            }
        }
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        val startBefore = endpointMs("practice_start_time")
        val endBefore = endpointMs("practice_end_time")

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_speed_0.75")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_count_5")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_gap_2000")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_done").performClick()

        // A fresh store reading the same SharedPreferences models an app restart.
        val restartedStore = SharedPreferencesPracticePreferencesStore(practicePrefs)
        composeRule.runOnIdle { currentStore.value = restartedStore }
        composeRule.waitForIdle()
        assertEquals(0.75f, restartedStore.preferences.value.speed)
        assertEquals(5, restartedStore.preferences.value.repeatCount)
        assertEquals(2_000L, restartedStore.preferences.value.gapMs)
        composeRule.onNodeWithTag("practice_speed_0.75").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_count_5").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_gap_2000").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_duration").performScrollTo()
            .assertTextContains("0.75×", substring = true)
            .assertTextContains("1 / 5 次", substring = true)
        assertEquals(startBefore, endpointMs("practice_start_time"))
        assertEquals(endBefore, endpointMs("practice_end_time"))
    }

    @Test
    fun gapChoicesAreSharedPersistedAndResetWithoutChangingTheRange() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        val startBefore = endpointMs("practice_start_time")
        val endBefore = endpointMs("practice_end_time")

        composeRule.onNodeWithTag("practice_gap_-1").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(-1L, practicePrefsStore.preferences.value.gapMs)
        composeRule.onNodeWithTag("practice_gap_-1").performScrollTo().assertIsSelected()

        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        val oneShot = controller.previewCalls.last()
        assertEquals(-1L, oneShot.gapMs)
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        assertEquals(-1L, controller.previewCalls.last().gapMs)

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_gap_-1")
            .performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_gap_1000").performScrollTo().performClick()
        assertEquals(1_000L, practicePrefsStore.preferences.value.gapMs)
        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        assertEquals(0L, practicePrefsStore.preferences.value.gapMs)
        composeRule.onNodeWithTag("practice_settings_done").performClick()

        composeRule.onNodeWithTag("practice_gap_0").performScrollTo().assertIsSelected()
        assertEquals(startBefore, endpointMs("practice_start_time"))
        assertEquals(endBefore, endpointMs("practice_end_time"))
    }

    @Test
    fun waitingGapShowsStatusAndKeepsStopAvailable() {
        setDetailContentAtNarrowLargeText()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").assertIsDisplayed().performClick()
        scrollToLyricAction("practice_editor_1")
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        controller.state.value = PlaybackState.Previewing(
            lineId = 1L,
            loop = true,
            startMs = 1_000L,
            endMs = 2_200L,
            purpose = PlaybackPurpose.PRACTICE,
            speed = 0.5f,
            repeatCount = 3,
            pass = 1,
            totalPasses = 3,
            gapMs = -1L,
            waiting = true,
            gapWaitMs = 2_400L,
            gapToken = 9L,
        )
        composeRule.waitForIdle()

        scrollToLyricAction("preview_status")
        composeRule.onNodeWithTag("preview_status")
            .assertTextContains("跟读留白 2.400s", substring = true)
        scrollToLyricAction("practice_duration")
        composeRule.onNodeWithTag("practice_duration")
            .assertTextContains("跟读留白 2.400s", substring = true)
        scrollToLyricAction("stop_practice_1")
        composeRule.onNodeWithTag("stop_practice_1").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("stop_practice_1").performClick()
        assertEquals(1, controller.stopPreviewCalls)
    }

    /**
     * Ticket 25: publishes the state the policy produces while the collapsed
     * full-line plan plays a pass or waits for the learner's speaking turn.
     */
    /** Ticket 13: publishes a preview state varying only identity, purpose and pass plan. */
    private fun publishManagedLinePreview(
        lineId: Long,
        startMs: Long,
        endMs: Long,
        purpose: PlaybackPurpose,
        pass: Int,
        totalPasses: Int,
        waitingGapMs: Long,
    ) {
        composeRule.runOnIdle {
            controller.state.value = PlaybackState.Previewing(
                lineId = lineId,
                loop = true,
                startMs = startMs,
                endMs = endMs,
                purpose = purpose,
                speed = 0.5f,
                repeatCount = 3,
                pass = pass,
                totalPasses = totalPasses,
                waiting = waitingGapMs > 0L,
                gapWaitMs = waitingGapMs,
                gapMs = -1L,
            )
        }
        composeRule.waitForIdle()
    }

    private fun publishFullLineWait(pass: Int, waitingGapMs: Long) {
        composeRule.runOnIdle {
            controller.state.value = PlaybackState.Previewing(
                lineId = 1L,
                loop = true,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = PlaybackPurpose.CURRENT_LINE,
                speed = 0.5f,
                repeatCount = 3,
                pass = pass,
                totalPasses = 3,
                waiting = waitingGapMs > 0L,
                gapWaitMs = waitingGapMs,
                gapMs = -1L,
            )
        }
        composeRule.waitForIdle()
    }

    private fun openEditorSettings() {
        composeRule.onNodeWithTag("practice_settings_entry_editor")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_dialog").assertIsDisplayed()
    }

    private fun openSongActionSettings() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_settings").performClick()
        composeRule.onNodeWithTag("practice_settings_dialog").assertIsDisplayed()
    }

    // ---- Ticket 12: word selection ---------------------------------------

    private fun rememberNameTimings() = listOf(
        PracticeWordTiming(0, 8, 7_945L, 8_625L, source = "增强 LRC"),
        PracticeWordTiming(9, 13, 8_625L, 9_150L, source = "增强 LRC"),
        PracticeWordTiming(14, 18, 9_150L, 9_680L, source = "增强 LRC"),
    )

    private fun wordOccurrence(
        occurrenceId: Long,
        lineOrder: Int,
        surface: String,
        lineText: String,
        utf16Start: Int = lineText.indexOf(surface),
    ) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = occurrenceId,
        lyricLineId = lineOrder.toLong(),
        lineOrder = lineOrder,
        language = "en",
        surface = surface,
        utf16Start = utf16Start,
        utf16End = utf16Start + surface.length,
        normalizedForm = surface,
        displayForm = surface,
        partOfSpeech = null,
        ipa = null,
        reading = null,
        baseMeaning = null,
        meaningSource = null,
        contextualMeaning = null,
        provenance = null,
        lineText = lineText,
        lineStartMs = 7_200L,
        lineEndMs = 10_800L,
    )

    private fun openWordsOnRememberLine(
        wordTimings: List<PracticeWordTiming> = rememberNameTimings(),
        lexemes: List<LineLexeme> = emptyList(),
        text: String = "remember your name",
        clipDao: com.lyricautopsy.app.data.PracticeClipDao? = null,
    ) {
        controller.duration = 18_000L
        practicePrefsStore.setLayout(PracticeLayout.WORDS)
        setDetailContent(
            lines = listOf(
                line(order = 1, text = "First line", start = 1_000L, end = 3_000L),
                line(order = 2, text = "Second line", start = 3_000L, end = 5_500L),
                line(order = 3, text = text, start = 7_200L, end = 10_800L),
            ),
            lexemes = lexemes,
            wordTimings = wordTimings,
            clipDao = clipDao,
        )
        scrollToLyricAction("lyric_line_3")
        composeRule.onNodeWithTag("lyric_line_3").performClick()
        composeRule.waitForIdle()
        scrollToLyricAction("practice_expand_3")
        composeRule.onNodeWithTag("practice_expand_3").performClick()
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_words").performScrollTo().assertIsDisplayed()
    }

    private fun chooseLayout(layoutKey: String) {
        composeRule.onNodeWithTag("practice_layout_selector").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_layout_option_$layoutKey").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun wordSelectorChipsComeFromTheOriginalLineAndBothSelectorsOfferWords() {
        openWordsOnRememberLine()
        composeRule.onNodeWithTag("practice_word_0").assertTextContains("remember", substring = true)
        composeRule.onNodeWithTag("practice_word_1").assertTextContains("your", substring = true)
        composeRule.onNodeWithTag("practice_word_2").assertTextContains("name", substring = true)
        composeRule.onNodeWithTag("practice_words_hint")
            .assertTextContains("点词选段", substring = true)
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("逐词拼选", substring = true)
        composeRule.onNodeWithTag("practice_settings_entry_editor")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("逐词拼选", substring = true)
        composeRule.onNodeWithTag("practice_settings_done").performClick()
    }

    @Test
    fun firstTapAuditionsAUnitAndTwoTapsInEitherOrderSelectTheWholePhrase() {
        openWordsOnRememberLine()
        controller.resetCalls()

        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        assertEquals(7_945L, controller.previewCalls.last().startMs)
        assertEquals(8_625L, controller.previewCalls.last().endMs)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)
        assertEquals(false, controller.previewCalls.last().loop)
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.625", substring = true)

        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        assertEquals(7_945L, controller.previewCalls.last().startMs)
        assertEquals(9_680L, controller.previewCalls.last().endMs)
        composeRule.onNodeWithTag("practice_words_hint")
            .assertTextContains("再点另一词可连选", substring = true)

        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        assertEquals(7_945L, controller.previewCalls.last().startMs)
        assertEquals(9_680L, controller.previewCalls.last().endMs)
    }

    @Test
    fun tappingTheSameUnitTwiceCompletesOneUnitAndTheNextTapStartsOver() {
        openWordsOnRememberLine()
        controller.resetCalls()

        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(8_625L, controller.previewCalls.last().startMs)
        assertEquals(9_150L, controller.previewCalls.last().endMs)
        composeRule.onNodeWithTag("practice_words_hint")
            .assertTextContains("再点另一词", substring = true)

        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        assertEquals(9_150L, controller.previewCalls.last().startMs)
        assertEquals(9_680L, controller.previewCalls.last().endMs)
    }

    @Test
    fun secondGoIsSelectedByPositionNotByItsText() {
        val text = "go go home"
        val occurrences = listOf(
            wordOccurrence(1L, 3, "go", text, utf16Start = 0),
            wordOccurrence(2L, 3, "go", text, utf16Start = 3),
        )
        openWordsOnRememberLine(
            wordTimings = listOf(PracticeWordTiming(3, 5, 12_350L, 12_800L, source = "增强 LRC")),
            lexemes = occurrences,
            text = text,
        )
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_0").assertTextContains("go", substring = true)
        composeRule.onNodeWithTag("practice_word_1").assertTextContains("go", substring = true)

        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        val beforeUntimed = controller.previewCalls.size
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(beforeUntimed, controller.previewCalls.size)
        composeRule.onNodeWithTag("practice_words_manual_notice").assertIsDisplayed()

        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(12_350L, controller.previewCalls.last().startMs)
        assertEquals(12_800L, controller.previewCalls.last().endMs)
    }

    // ---- Ticket 28: combine timed phrases and words in lyric order --------

    /**
     * "one two" is a phrase chip appended AFTER the "three" word chip. The
     * gesture must use text position, not chip order, in either tap order.
     */
    private fun oneTwoThreeTimings() = listOf(
        PracticeWordTiming(0, 7, 1_000L, 2_000L, source = "外部标注"),
        PracticeWordTiming(8, 13, 2_100L, 2_800L, source = "增强 LRC"),
    )

    @Test
    fun phraseChipAndWordInEitherOrderSelectAndPlayTheOuterRange() {
        openWordsOnRememberLine(text = "one two three", wordTimings = oneTwoThreeTimings())
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_3").assertTextContains("one two", substring = true)
        composeRule.onNodeWithTag("practice_word_2").assertTextContains("three", substring = true)

        composeRule.onNodeWithTag("practice_word_3").performClick()
        composeRule.waitForIdle()
        assertEquals(1_000L, controller.previewCalls.last().startMs)
        assertEquals(2_000L, controller.previewCalls.last().endMs)
        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        val combined = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.PRACTICE, combined.purpose)
        assertEquals(1_000L, combined.startMs)
        assertEquals(2_800L, combined.endMs)
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.000", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:02.800", substring = true)

        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_word_3").performClick()
        composeRule.waitForIdle()
        val reversed = controller.previewCalls.last()
        assertEquals(1_000L, reversed.startMs)
        assertEquals(2_800L, reversed.endMs)
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:01.000", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:02.800", substring = true)
    }

    @Test
    fun aWordTapDuringALoopRestartsOnlyTheNewSelection() {
        openWordsOnRememberLine(text = "one two three", wordTimings = oneTwoThreeTimings())
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        composeRule.waitForIdle()
        controller.resetCalls()

        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_word_3").performClick()
        composeRule.waitForIdle()

        assertEquals(2, controller.previewCalls.size)
        controller.previewCalls.forEach { assertTrue("every tap restarts a loop", it.loop) }
        val restarted = controller.previewCalls.last()
        assertEquals(PlaybackPurpose.PRACTICE, restarted.purpose)
        assertEquals(1_000L, restarted.startMs)
        assertEquals(2_800L, restarted.endMs)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:02.800", substring = true)
    }

    @Test
    fun manualEditEndsThePendingGestureAndResetRestoresTheLine() {
        openWordsOnRememberLine(text = "one two three", wordTimings = oneTwoThreeTimings())
        controller.resetCalls()

        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        assertEquals(2_100L, controller.previewCalls.last().startMs)
        assertEquals(2_800L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_end_time").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_word_3").performClick()
        composeRule.waitForIdle()
        assertEquals("a manual edit ended the pending tap", 1_000L, controller.previewCalls.last().startMs)
        assertEquals(2_000L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:07.200", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:10.800", substring = true)
        composeRule.onNodeWithTag("practice_words_hint")
            .assertTextContains("点词选段", substring = true)
    }

    /** Ticket 13: production default recovers from rawText; no injected source. */
    private fun setDetailContentWithRecoveredLrc(lines: List<LyricLineEntity>) {
        controller.duration = 18_000L
        practicePrefsStore.setLayout(PracticeLayout.WORDS)
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity(),
                    lyricLineDataSource = FakeLyricLineDataSource(lines),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    practicePreferencesStore = practicePrefsStore,
                    practiceWaveformLoader = defaultWaveformLoader,
                )
            }
        }
    }

    private fun enhancedLrcLines() = listOf(
        line(order = 1, text = "First line", start = 1_000L, end = 3_000L),
        line(order = 2, text = "Neighbor line", start = 3_000L, end = 5_000L),
        line(order = 3, text = "go go home", start = 12_000L, end = 14_000L).copy(
            rawText = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home",
            rawStartTimeMs = 12_000L,
            inlineTimingMs = "12000,12350,12800",
        ),
    )

    private fun openRecoveredWords() {
        scrollToLyricAction("lyric_line_3")
        composeRule.onNodeWithTag("lyric_line_3").performClick()
        composeRule.waitForIdle()
        scrollToLyricAction("practice_expand_3")
        composeRule.onNodeWithTag("practice_expand_3").performClick()
        composeRule.onNodeWithTag("practice_words").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun existingEnhancedLrcSongRecoversSecondGoWithoutReimport() {
        setDetailContentWithRecoveredLrc(enhancedLrcLines())
        openRecoveredWords()
        composeRule.onNodeWithTag("practice_word_1").assertTextContains("go", substring = true)

        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(12_350L, controller.previewCalls.last().startMs)
        assertEquals(12_800L, controller.previewCalls.last().endMs)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)

        controller.resetCalls()
        composeRule.onNodeWithTag("original_line_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(12_000L, controller.previewCalls.last().startMs)
        assertEquals(14_000L, controller.previewCalls.last().endMs)
    }

    /**
     * Ticket 27: a real import keeps `[offset:+500]` on its own source line, so
     * the stored lyric line has only the inline-tagged text in `rawText` while
     * its raw/normalized starts already carry the file offset.
     */
    private fun enhancedLrcLinesWithFileOffset() = listOf(
        line(order = 1, text = "First line", start = 1_000L, end = 3_000L),
        line(order = 2, text = "Neighbor line", start = 3_000L, end = 5_000L),
        line(order = 3, text = "go go home", start = 12_500L, end = 14_500L).copy(
            rawText = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home",
            rawStartTimeMs = 12_500L,
            inlineTimingMs = "12500,12850,13300",
        ),
    )

    @Test
    fun fileOffsetHeaderIsAppliedOnceToRecoveredWordDisplayAndAudition() {
        setDetailContentWithRecoveredLrc(enhancedLrcLinesWithFileOffset())
        openRecoveredWords()
        composeRule.onNodeWithTag("practice_word_1").assertTextContains("go", substring = true)

        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(12_850L, controller.previewCalls.last().startMs)
        assertEquals(13_300L, controller.previewCalls.last().endMs)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)

        // Original-line playback keeps the normalized interval from import.
        controller.resetCalls()
        composeRule.onNodeWithTag("original_line_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(12_500L, controller.previewCalls.last().startMs)
        assertEquals(14_500L, controller.previewCalls.last().endMs)
    }

    // ---- Ticket 09: stored reliable spans drive the exact audio request ----

    private fun storedSpanEmojiLines(
        text: String = "Hold me close 😀 go go home",
        spans: String = "[{\"utf16Start\":0,\"utf16End\":19,\"timeMs\":12000}," +
            "{\"utf16Start\":20,\"utf16End\":22,\"timeMs\":12350}," +
            "{\"utf16Start\":23,\"utf16End\":27,\"timeMs\":12800}]",
    ) = listOf(
        line(order = 1, text = "First line", start = 1_000L, end = 3_000L),
        line(order = 2, text = "Neighbor line", start = 3_000L, end = 5_000L),
        line(order = 3, text = text, start = 12_000L, end = 14_000L).copy(
            rawText = "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home",
            rawStartTimeMs = 12_000L,
            inlineTimingMs = "12000,12350,12800",
            inlineRangesJson = spans,
        ),
    )

    @Test
    fun storedSpansRequestTheSecondRepeatedGoAfterTheEmoji() {
        setDetailContentWithRecoveredLrc(storedSpanEmojiLines())
        openRecoveredWords()
        // Chips: Hold(0) me(1) close(2) 😀(3) go(4) go(5) home(6).
        composeRule.onNodeWithTag("practice_word_5").assertTextContains("go", substring = true)

        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_5").performClick()
        composeRule.waitForIdle()
        assertEquals(12_350L, controller.previewCalls.last().startMs)
        assertEquals(12_800L, controller.previewCalls.last().endMs)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)
    }

    @Test
    fun unreliableStoredSpanFallsBackToManualSelectionAfterReopen() {
        // Adjusted original no longer agrees with the stored spans: no fabricated time.
        val tampered = storedSpanEmojiLines(text = "Hold me close 😀 go GO home")
        setDetailContentWithRecoveredLrc(tampered)
        openRecoveredWords()
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_5").performClick()
        composeRule.waitForIdle()
        assertEquals(0, controller.previewCalls.size)
        composeRule.onNodeWithTag("practice_words_manual_notice").assertIsDisplayed()
    }

    /**
     * Ticket 29: the lexeme card uses the chosen occurrence's original lyric
     * data, so the second "go" recovered from a stored file offset requests the
     * same interval as the lyric row (P04) — even with another song parked.
     */
    @Test
    fun lexemeCardRecoversTheSameSecondGoAsTheLyricRow() {
        val stored = enhancedLrcLinesWithFileOffset()[2]
        controller.playTrack(trackId = 90L, uri = "content://media/other-track")
        setLexemeWordsContent(
            lines = listOf(stored),
            lexemes = listOf(goLexemeRow(line = stored)),
        )

        composeRule.onNodeWithTag("lexeme_expanded").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme11_practice_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        controller.resetCalls()
        composeRule.onNodeWithTag("lexeme11_practice_word_1").performScrollTo().performClick()
        composeRule.waitForIdle()

        val call = controller.previewCalls.last()
        assertEquals(stored.trackId, call.trackId)
        assertEquals(stored.lyricLineId, call.lineId)
        assertEquals(12_850L, call.startMs)
        assertEquals(13_300L, call.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, call.purpose)
        composeRule.onNodeWithTag("lexeme11_practice_word_1")
            .assertTextContains("go", substring = true)
        assertTrue("a parked song is never resumed by a word audition",
            controller.state.value is PlaybackState.Previewing)
    }

    /**
     * Ticket 29 / P13: a matched external annotation follows the same line into
     * a lexeme card; its interval, external source and estimate label are shown
     * there, and an ambiguous line-level clip supplies no word timing.
     */
    @Test
    fun lexemeCardUsesMatchedAnnotationTimingAndOmitsAnAmbiguousClip() {
        // Ticket 14: annotation timing only binds to a clip that carries the
        // live line's exact version/key/order and UTF-16 span. Give the fixture
        // a real active version and matching snapshot fields; the ambiguous
        // line-level clip keeps no occurrence span and must still be ignored.
        val stored = line(
            order = 3, text = "go go home", start = 12_500L, end = 14_500L,
        ).copy(versionUuid = "v-t14-match", lineKey = "en|go go home|1")
        val clips = FakePracticeClipDao()
        kotlinx.coroutines.runBlocking {
            clips.insert(externalGoClip(
                uuid = "matched", trackId = stored.trackId, lyricLineId = stored.lyricLineId,
                start = 12_900L, end = 13_250L, estimated = true, utf16Start = 3,
                sourceVersionUuid = stored.versionUuid, lineKey = stored.lineKey,
            ))
            // No occurrence span: a line-level excerpt must never bind a word.
            clips.insert(externalGoClip(
                uuid = "ambiguous", trackId = stored.trackId, lyricLineId = stored.lyricLineId,
                start = 12_950L, end = 13_200L, estimated = false, utf16Start = null,
                sourceVersionUuid = stored.versionUuid, lineKey = stored.lineKey,
            ))
        }
        setLexemeWordsContent(
            lines = listOf(stored),
            lexemes = listOf(goLexemeRow(line = stored)),
            clipDao = clips,
            activeVersionUuid = stored.versionUuid,
        )

        composeRule.onNodeWithTag("lexeme11_practice_expand").performScrollTo().performClick()
        composeRule.waitForIdle()
        controller.resetCalls()
        composeRule.onNodeWithTag("lexeme11_practice_word_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(12_900L, controller.previewCalls.last().startMs)
        assertEquals(13_250L, controller.previewCalls.last().endMs)
        composeRule.onNodeWithTag("lexeme11_practice_word_1")
            .assertTextContains("估计", substring = true)
            .assertTextContains("外部标注", substring = true)
    }

    private fun externalGoClip(
        uuid: String,
        trackId: Long,
        lyricLineId: Long,
        start: Long,
        end: Long,
        estimated: Boolean,
        utf16Start: Int?,
        sourceVersionUuid: String? = null,
        lineKey: String = "en|go go home|1",
    ) = PracticeClipEntity(
        externalUuid = uuid, trackId = trackId, lyricLineId = lyricLineId,
        sourceVersionUuid = sourceVersionUuid,
        lineKey = lineKey, lineOrder = 3, contextText = "go go home",
        occurrenceId = null, utf16Start = utf16Start,
        utf16End = utf16Start?.plus(2), selectedText = "go", name = "go",
        startMs = start, endMs = end, source = PRACTICE_CLIP_SOURCE_EXTERNAL,
        estimated = estimated, createdAt = 1L,
    )

    private fun goLexemeRow(line: LyricLineEntity) = LineLexeme(
        occurrenceId = 111L, lexemeId = 11L, lyricLineId = line.lyricLineId,
        lineOrder = line.lineOrder, language = "en", surface = "go",
        utf16Start = 3, utf16End = 5, normalizedForm = "go", displayForm = "go",
        partOfSpeech = "noun", ipa = null, reading = null,
        baseMeaning = "去", meaningSource = "DICTIONARY",
        contextualMeaning = null, provenance = null,
        lineText = line.normalizedText, lineStartMs = line.startTimeMs,
        lineEndMs = line.endTimeMs,
        lineRawText = line.rawText, lineRawStartMs = line.rawStartTimeMs,
        lineRawEndMs = line.rawEndTimeMs, lineInlineTimingMs = line.inlineTimingMs,
        lineTimingSource = line.timingSource,
        versionUuid = line.versionUuid, lineKey = line.lineKey,
    )

    private fun setLexemeWordsContent(
        lines: List<LyricLineEntity>,
        lexemes: List<LineLexeme>,
        clipDao: com.lyricautopsy.app.data.PracticeClipDao? = null,
        activeVersionUuid: String? = null,
    ) {
        practicePrefsStore.setLayout(PracticeLayout.WORDS)
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity().copy(initialLexemeId = 11L),
                    lyricLineDataSource = FakeLyricLineDataSource(lines),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    lexemeDataSource = FakeLexemeDataSource(lexemes),
                    practicePreferencesStore = practicePrefsStore,
                    practiceClipDao = clipDao,
                    practiceWaveformLoader = defaultWaveformLoader,
                    activeVersionUuid = activeVersionUuid,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun recoveredWordSurvivesReopenAndManualAdjustment() {
        val restorationTester = StateRestorationTester(composeRule)
        controller.duration = 18_000L
        practicePrefsStore.setLayout(PracticeLayout.WORDS)
        restorationTester.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity(),
                    lyricLineDataSource = FakeLyricLineDataSource(enhancedLrcLines()),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    practicePreferencesStore = practicePrefsStore,
                    practiceWaveformLoader = defaultWaveformLoader,
                )
            }
        }
        openRecoveredWords()
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals(12_350L, controller.previewCalls.last().startMs)
        assertEquals(12_800L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:13.000", substring = true)

        val callsBeforeRestore = controller.previewCalls.size
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertEquals("reopen starts no audio", callsBeforeRestore, controller.previewCalls.size)
        scrollToLyricAction("practice_editor_3")
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:13.000", substring = true)

        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals("re-tapping restores the source word, not the manual edit",
            12_350L, controller.previewCalls.last().startMs)
        assertEquals(12_800L, controller.previewCalls.last().endMs)

        controller.resetCalls()
        composeRule.onNodeWithTag("original_line_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(12_000L, controller.previewCalls.last().startMs)
        assertEquals(14_000L, controller.previewCalls.last().endMs)
    }

    @Test
    fun manualEditEndsTheGestureAndRestartsAnActiveLoopOnTheNewRange() {
        openWordsOnRememberLine()
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(controller.previewCalls.last().loop)
        val callsBeforeEdit = controller.previewCalls.size

        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(callsBeforeEdit + 1, controller.previewCalls.size)
        assertEquals(7_945L, controller.previewCalls.last().startMs)
        assertEquals(8_825L, controller.previewCalls.last().endMs)
        assertTrue(controller.previewCalls.last().loop)

        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        assertEquals(1, controller.previewCalls.size)
        assertEquals(9_150L, controller.previewCalls.last().startMs)
        assertEquals(9_680L, controller.previewCalls.last().endMs)
    }

    @Test
    fun switchingLayoutsKeepsTheManuallyEditedRangeUntilANewWordTap() {
        openWordsOnRememberLine()
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        assertEquals(8_625L, controller.previewCalls.last().endMs)

        // Exercise every ordered pair of the three selectors.
        val sequence = listOf("compact", "waveform", "words", "waveform", "compact", "words")
        sequence.forEach { key ->
            chooseLayout(key)
            composeRule.onNodeWithTag("practice_start_time_input")
                .assertTextContains("00:07.945", substring = true)
            composeRule.onNodeWithTag("practice_end_time_input")
                .assertTextContains("00:08.625", substring = true)
        }
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.825", substring = true)

        listOf("compact", "waveform", "words").forEach { key ->
            chooseLayout(key)
            composeRule.onNodeWithTag("practice_start_time_input")
                .assertTextContains("00:07.945", substring = true)
            composeRule.onNodeWithTag("practice_end_time_input")
                .assertTextContains("00:08.825", substring = true)
        }
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        assertEquals(7_945L, controller.previewCalls.last().startMs)
        assertEquals(8_625L, controller.previewCalls.last().endMs)
        assertEquals(PracticeLayout.WORDS, practicePrefsStore.preferences.value.layout)
    }

    @Test
    fun untimedTextKeepsTheCurrentRangeAndInvitesManualAdjustment() {
        openWordsOnRememberLine(wordTimings = emptyList())
        val before = controller.previewCalls.size
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:10.800", substring = true)

        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        assertEquals(before, controller.previewCalls.size)
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200", substring = true)
        composeRule.onNodeWithTag("practice_words_manual_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_words_hint").assertTextContains("手动", substring = true)
    }

    @Test
    fun phraseOnlyTimingUsesItsActualBoundsAndCandidatesCanBeAuditioned() {
        val phraseTimings = listOf(
            PracticeWordTiming(0, 18, 7_945L, 8_625L, true, "估计", "a"),
            PracticeWordTiming(0, 18, 7_900L, 8_700L, true, "估计", "b"),
        )
        openWordsOnRememberLine(wordTimings = phraseTimings)
        val phraseIndex = 3
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_$phraseIndex").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(7_945L, controller.previewCalls.last().startMs)
        assertEquals(8_625L, controller.previewCalls.last().endMs)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)

        composeRule.onNodeWithTag("practice_word_candidate_0").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(7_900L, controller.previewCalls.last().startMs)
        assertEquals(8_700L, controller.previewCalls.last().endMs)
        assertEquals(PlaybackPurpose.AUDITION, controller.previewCalls.last().purpose)
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:08.625", substring = true)
    }

    // ---- Ticket 31: choose one of two timings for one occurrence --------

    /** One phrase chip carries the primary and one competing timing. */
    private fun competingRememberTimings() = listOf(
        PracticeWordTiming(0, 18, 7_945L, 8_625L, false, "增强 LRC", "primary"),
        PracticeWordTiming(0, 18, 7_900L, 8_700L, true, "外部标注", "alternative"),
    )

    @Test
    fun candidateRowShowsBothTimingsAndAuditionLeavesTheDraftUntouched() {
        openWordsOnRememberLine(wordTimings = competingRememberTimings())
        composeRule.onNodeWithTag("practice_word_3").performScrollTo().performClick()
        composeRule.waitForIdle()

        // The first tap uses the primary; the second timing is listed with its
        // own bounds, provenance and estimate flag.
        composeRule.onNodeWithTag("practice_word_3").assertTextContains("增强 LRC", substring = true)
        composeRule.onNodeWithTag("practice_word_candidate_detail_0")
            .assertTextContains("00:07.900", substring = true)
            .assertTextContains("00:08.700", substring = true)
            .assertTextContains("外部标注", substring = true)
            .assertTextContains("估计", substring = true)
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:07.945", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:08.625", substring = true)

        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_candidate_0").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(7_900L, controller.previewCalls.last().startMs)
        assertEquals(8_700L, controller.previewCalls.last().endMs)
        assertEquals(PlaybackPurpose.AUDITION, controller.previewCalls.last().purpose)
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:07.945", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:08.625", substring = true)
        composeRule.onNodeWithTag("practice_word_candidate_detail_0")
            .assertTextContains("00:07.900", substring = true)
    }

    @Test
    fun choosingAnAlternativeUpdatesDraftPlaybackAndSaveWithoutCreatingAClip() {
        val clipDao = FakePracticeClipDao()
        openWordsOnRememberLine(wordTimings = competingRememberTimings(), clipDao = clipDao)
        composeRule.onNodeWithTag("practice_word_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, clipDao.all.size)

        composeRule.onNodeWithTag("practice_word_candidate_choose_0")
            .performScrollTo().performClick()
        composeRule.waitForIdle()

        // Choosing itself is a draft-only action: no clip, no candidate edit.
        assertEquals("choosing creates no clip", 0, clipDao.all.size)
        composeRule.onNodeWithTag("practice_word_candidate_choose_0").assertTextEquals("已选")
        composeRule.onNodeWithTag("practice_word_candidate_detail_0")
            .assertTextContains("00:07.900", substring = true)
            .assertTextContains("外部标注", substring = true)
        composeRule.onNodeWithTag("practice_word_3").assertTextContains("增强 LRC", substring = true)
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:07.900", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:08.700", substring = true)

        controller.resetCalls()
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(7_900L, controller.previewCalls.last().startMs)
        assertEquals(8_700L, controller.previewCalls.last().endMs)
        assertEquals(PlaybackPurpose.PRACTICE, controller.previewCalls.last().purpose)
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(true, controller.previewCalls.last().loop)
        assertEquals(7_900L, controller.previewCalls.last().startMs)
        assertEquals(8_700L, controller.previewCalls.last().endMs)

        composeRule.onNodeWithTag("practice_save").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_save_range")
            .assertTextContains("00:07.900", substring = true)
            .assertTextContains("00:08.700", substring = true)
        composeRule.onNodeWithTag("practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("practice_save_name").performTextInput("chosen")
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals("only the explicit 保存 writes a clip", 1, clipDao.all.size)
        val saved = clipDao.all.single()
        assertEquals(7_900L, saved.startMs)
        assertEquals(8_700L, saved.endMs)
        assertTrue("the chosen estimate status is saved", saved.estimated)
        // The original lyric line was never rewritten.
        controller.resetCalls()
        composeRule.onNodeWithTag("original_line_3").performScrollTo().performClick()
        assertEquals(7_200L, controller.previewCalls.last().startMs)
        assertEquals(10_800L, controller.previewCalls.last().endMs)
    }

    @Test
    fun chosenCandidateSurvivesLayoutSwitchAndManualEditsStillWork() {
        openWordsOnRememberLine(wordTimings = competingRememberTimings())
        composeRule.onNodeWithTag("practice_word_3").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_word_candidate_choose_0")
            .performScrollTo().performClick()
        composeRule.waitForIdle()

        listOf("compact", "waveform", "words").forEach { key ->
            chooseLayout(key)
            composeRule.onNodeWithTag("practice_start_time_input")
                .assertTextContains("00:07.900", substring = true)
            composeRule.onNodeWithTag("practice_end_time_input")
                .assertTextContains("00:08.700", substring = true)
        }
        // The candidate row belongs to Words; both timings survive the trip.
        composeRule.onNodeWithTag("practice_word_candidate_detail_0")
            .assertTextContains("00:07.900", substring = true)
            .assertTextContains("外部标注", substring = true)
        composeRule.onNodeWithTag("practice_word_candidate_choose_0").assertTextEquals("已选")

        // A manual edit after the choice still moves only the focused endpoint.
        composeRule.onNodeWithTag("practice_end_time").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_plus").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:08.900", substring = true)
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:07.900", substring = true)
        // Neither competing timing nor the lyric row was rewritten.
        composeRule.onNodeWithTag("practice_word_candidate_detail_0")
            .assertTextContains("00:08.700", substring = true)
        controller.resetCalls()
        composeRule.onNodeWithTag("original_line_3").performScrollTo().performClick()
        assertEquals(7_200L, controller.previewCalls.last().startMs)
        assertEquals(10_800L, controller.previewCalls.last().endMs)
    }

    @Test
    fun wordSelectionSurvivesStateRestorationWithoutStartingAudio() {
        val restorationTester = StateRestorationTester(composeRule)
        controller.duration = 18_000L
        practicePrefsStore.setLayout(PracticeLayout.WORDS)
        restorationTester.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity().copy(trackDurationMs = 18_000L),
                    lyricLineDataSource = FakeLyricLineDataSource(
                        listOf(line(order = 3, text = "remember your name", start = 7_200L, end = 10_800L)),
                    ),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    practicePreferencesStore = practicePrefsStore,
                    practiceWaveformLoader = defaultWaveformLoader,
                    practiceWordTimingSource = PracticeWordTimingSource { rememberNameTimings() },
                )
            }
        }
        scrollToLyricAction("practice_expand_3")
        composeRule.onNodeWithTag("practice_expand_3").performClick()
        controller.resetCalls()
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        assertEquals(8_625L, controller.previewCalls.last().endMs)

        val callsBeforeRestore = controller.previewCalls.size
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        assertEquals("restoring the draft starts no audio", callsBeforeRestore, controller.previewCalls.size)
        scrollToLyricAction("practice_editor_3")
        composeRule.onNodeWithTag("practice_start_time_input")
            .assertTextContains("00:07.945", substring = true)
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertTextContains("00:08.625", substring = true)
        composeRule.onNodeWithTag("practice_words_hint")
            .assertTextContains("再选一个词，或再次点选结束", substring = true)
    }

    private fun endpointMs(tag: String) = composeRule.onNodeWithTag(tag)
        .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current.toLong()

    private fun dragStartByMs(startHandleMs: Long, deltaMs: Long, windowStartMs: Long, windowSpanMs: Long) {
        val slider = composeRule.onNodeWithTag("practice_range_slider")
        slider.performScrollTo().assertIsDisplayed()
        composeRule.waitForIdle()
        val width = slider.fetchSemanticsNode().size.width.toFloat()
        val handleX = (startHandleMs - windowStartMs).toFloat() / windowSpanMs * width
        slider.performTouchInput {
            swipe(
                start = Offset(handleX, centerY),
                end = Offset(handleX + deltaMs.toFloat() / windowSpanMs * width, centerY),
                durationMillis = 500,
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun waveformIsTheInitialLayoutAndBothSelectorsMarkTheCurrentChoice() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("波形选段", substring = true)
        composeRule.onNodeWithTag("practice_layout_selector").performClick()
        composeRule.onNodeWithTag("practice_layout_option_waveform").assertIsSelected()
        composeRule.onNodeWithTag("practice_layout_option_waveform")
            .assertTextContains("✓", substring = true)
        composeRule.onNodeWithTag("practice_layout_option_compact")
            .assertTextContains("双端滑杆", substring = true)
        composeRule.onNodeWithTag("practice_layout_option_words")
            .assertTextContains("逐词拼选", substring = true)
        androidx.test.espresso.Espresso.pressBack()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("波形选段", substring = true)

        composeRule.onNodeWithTag("practice_layout_selector").performClick()
        composeRule.onNodeWithTag("practice_layout_option_compact").performClick()
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("紧凑滑杆", substring = true)
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()

        composeRule.onNodeWithTag("practice_settings_entry_editor")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("紧凑滑杆", substring = true)
        composeRule.onNodeWithTag("practice_settings_layout_selector").performClick()
        composeRule.onNodeWithTag("practice_settings_layout_option_compact")
            .assertTextContains("✓", substring = true)
        composeRule.onNodeWithTag("practice_settings_layout_option_words").performClick()
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("逐词拼选", substring = true)
        composeRule.onNodeWithTag("practice_settings_done").performClick()
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("逐词拼选", substring = true)
        assertEquals(PracticeLayout.WORDS, practicePrefsStore.preferences.value.layout)
    }

    @Test
    fun switchingToCompactWhileLoopingStopsAudioAndKeepsTheExactDraft() {
        setDetailContent()
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.200")
        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_count_3").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_gap_1000").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(controller.previewCalls.last().loop)
        val stopsBeforeSwitch = controller.stopPreviewCalls
        val callsBeforeSwitch = controller.previewCalls.size

        composeRule.onNodeWithTag("practice_layout_selector").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_layout_option_compact").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_options_toggle").performScrollTo().performClick()

        assertTrue("layout switch stops practice audio", controller.stopPreviewCalls > stopsBeforeSwitch)
        assertEquals("switching starts no audio", callsBeforeSwitch, controller.previewCalls.size)
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.200")
        composeRule.onNodeWithTag("practice_speed_0.5").assertIsSelected()
        composeRule.onNodeWithTag("practice_count_3").assertIsSelected()
        composeRule.onNodeWithTag("practice_gap_1000").assertIsSelected()
        // Minus still moves the endpoint the learner last focused (B).
        composeRule.onNodeWithTag("practice_minus").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.000")
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        assertEquals(PracticeLayout.COMPACT, practicePrefsStore.preferences.value.layout)
    }

    @Test
    fun failedWaveformDecodeExplainsFallbackAndLeavesManualEditingUsable() {
        val loader = StubWaveformLoader()
        setDetailContent(loader = loader)
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("practice_waveform_fallback")
            .assertTextContains("滑杆", substring = true)
        composeRule.onNodeWithTag("practice_range_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_start_time_input").performTextClearance()
        composeRule.onNodeWithTag("practice_start_time_input").performTextInput("1.500")
        composeRule.onNodeWithTag("practice_start_time_input").performImeAction()
        composeRule.onNodeWithTag("practice_audition").performScrollTo().performClick()
        assertEquals(1_500L, controller.previewCalls.last().startMs)
        assertEquals(3_000L, controller.previewCalls.last().endMs)
        assertEquals(PracticeLayout.WAVEFORM, practicePrefsStore.preferences.value.layout)
        assertEquals(listOf("content://media/t05-track"), loader.calls)
    }

    @Test
    fun layoutPreferenceSurvivesAStoreRestartAndReset() {
        practicePrefsStore.setLayout(PracticeLayout.COMPACT)
        val restarted = SharedPreferencesPracticePreferencesStore(practicePrefs)
        assertEquals(PracticeLayout.COMPACT, restarted.preferences.value.layout)

        setDetailContent(store = restarted)
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_layout_selector")
            .assertTextContains("紧凑滑杆", substring = true)
        composeRule.onNodeWithTag("practice_settings_entry_editor")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(PracticeLayout.WAVEFORM, restarted.preferences.value.layout)
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("波形选段", substring = true)
        composeRule.onNodeWithTag("practice_settings_done").performClick()
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.000")
    }

    /**
     * Ticket 33 / P01–P02: Compact starts with only the primary controls. The
     * four playback preferences live behind one toggle and remain the very
     * same values the global settings sheet edits.
     */
    @Test
    fun compactKeepsOptionsCollapsedUntilExpandedAndSharesEveryChoice() {
        practicePrefsStore.setLayout(PracticeLayout.COMPACT)
        setDetailContent(clipDao = FakePracticeClipDao())
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_editor_1").assertIsDisplayed()

        listOf(
            "practice_range_slider", "practice_audition", "practice_loop",
            "practice_save", "practice_reset", "practice_start_time_input",
            "practice_end_time_input",
        ).forEach { composeRule.onNodeWithTag(it).assertExists() }
        listOf("practice_speed_0.5", "practice_count_3", "practice_gap_1000", "practice_auto")
            .forEach { composeRule.onNodeWithTag(it).assertDoesNotExist() }

        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.000")
        composeRule.onNodeWithTag("practice_options_toggle").performScrollTo().performClick()

        composeRule.onNodeWithTag("practice_speed_0.5").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_count_3").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_gap_1000").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_auto").performScrollTo().assertIsOn()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_auto").assertIsOff()
        assertEquals(0.5f, practicePrefsStore.preferences.value.speed)
        assertEquals(3, practicePrefsStore.preferences.value.repeatCount)
        assertEquals(1_000L, practicePrefsStore.preferences.value.gapMs)
        assertFalse(practicePrefsStore.preferences.value.autoAudition)

        composeRule.onNodeWithTag("practice_options_toggle").performScrollTo().performClick()
        listOf("practice_speed_0.5", "practice_count_3", "practice_gap_1000", "practice_auto")
            .forEach { composeRule.onNodeWithTag(it).assertDoesNotExist() }
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.000")
        // Focus survived the collapse: minus still moves only the end.
        composeRule.onNodeWithTag("practice_minus").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:02.800")
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_speed_0.5").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_count_3").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_gap_1000").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_auto").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("practice_settings_done").performClick()
    }

    /**
     * Ticket 33 / P02, P08, P12: resetting from the real settings sheet while a
     * compact loop waits in its gap stops the queued pass, restores every
     * default in the visible controls and leaves the draft, clips and parked
     * song untouched.
     */
    @Test
    fun resettingPreferencesDuringAGapFromCompactStopsTheLoopAndKeepsTheDraftAndClips() {
        val clipDao = FakePracticeClipDao()
        kotlinx.coroutines.runBlocking {
            clipDao.insert(externalGoClip(
                uuid = "ticket33", trackId = 7L, lyricLineId = 3L,
                start = 7_945L, end = 8_625L, estimated = false, utf16Start = null,
            ))
        }
        practicePrefsStore.setLayout(PracticeLayout.COMPACT)
        practicePrefsStore.setSpeed(0.5f)
        practicePrefsStore.setRepeatCount(3)
        practicePrefsStore.setGapMs(-1L)
        controller.parkedAfterStop = PlaybackState.MainPausedForPreview(
            trackId = 7L, resumePositionMs = 9_876L, wasPlaying = false,
        )
        setDetailContent(clipDao = clipDao)
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()

        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.200")
        composeRule.onNodeWithTag("practice_loop").performScrollTo().performClick()
        assertTrue(controller.previewCalls.last().loop)
        assertEquals(-1L, controller.previewCalls.last().gapMs)
        // The loop now sits in a 2.4 s speaking wait.
        controller.state.value = PlaybackState.Previewing(
            lineId = 1L,
            loop = true,
            startMs = 1_000L,
            endMs = 3_200L,
            purpose = PlaybackPurpose.PRACTICE,
            speed = 0.5f,
            repeatCount = 3,
            pass = 1,
            totalPasses = 3,
            gapMs = -1L,
            waiting = true,
            gapWaitMs = 2_400L,
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_duration").performScrollTo()
            .assertTextContains("跟读留白", substring = true)

        val stopsBeforeReset = controller.stopPreviewCalls
        val previewCountBeforeReset = controller.previewCalls.size
        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Waveform and every default are back, visible in the real settings UI.
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("波形选段", substring = true)
        composeRule.onNodeWithTag("practice_settings_speed_1").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_count_0").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_gap_0").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_auto").performScrollTo().assertIsOn()
        assertEquals(PracticeLayout.WAVEFORM, practicePrefsStore.preferences.value.layout)
        assertEquals(1f, practicePrefsStore.preferences.value.speed)
        assertEquals(0, practicePrefsStore.preferences.value.repeatCount)
        assertEquals(0L, practicePrefsStore.preferences.value.gapMs)
        assertTrue(practicePrefsStore.preferences.value.autoAudition)

        assertTrue("the waiting loop was stopped", controller.stopPreviewCalls > stopsBeforeReset)
        assertEquals("reset starts no audio", previewCountBeforeReset, controller.previewCalls.size)
        assertEquals("the parked song is never resumed by a reset", 0, controller.restoreMainCalls)
        assertEquals(0, controller.playTrackCalls)
        assertEquals(
            PlaybackState.MainPausedForPreview(7L, 9_876L, wasPlaying = false),
            controller.state.value,
        )
        composeRule.onNodeWithTag("practice_settings_done").performClick()

        // Draft and clips survive; the layout returned to Waveform.
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:01.000")
        composeRule.onNodeWithTag("practice_end_time_input").assertTextContains("00:03.200")
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.onNodeWithTag("practice_clips_screen").assertIsDisplayed()
        composeRule.onNodeWithText("共 1 个练习片段").assertIsDisplayed()
        assertEquals(1, clipDao.all.size)
    }

    /**
     * Ticket 33 / P02, P09, P12: reset cancels a queued boundary audition and
     * only interrupts playback when it actually changes the layout.
     */
    @Test
    fun resetCancelsPendingAuditionAndOnlyStopsPlaybackWhenLayoutChanges() {
        val audition = BoundaryAuditionScheduler(debounceMs = 60_000L)
        practicePrefsStore.setLayout(PracticeLayout.COMPACT)
        practicePrefsStore.setSpeed(0.5f)
        setDetailContent(
            identity = identity().copy(trackDurationMs = 20_000L),
            audition = audition,
        )
        scrollToLyricAction("practice_expand_1")
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.onNodeWithTag("practice_audition").performClick()
        composeRule.waitForIdle()
        controller.resetCalls()

        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.onNodeWithTag("practice_plus").performClick()
        assertTrue(audition.hasPending())

        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse("reset cancels the pending boundary audition", audition.hasPending())
        assertEquals("reset starts no playback", 0, controller.previewCalls.size)
        assertTrue("a layout change stops practice audio", controller.stopPreviewCalls > 0)
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("波形选段", substring = true)
        composeRule.onNodeWithTag("practice_settings_done").performClick()

        // Reset while Waveform is already selected cancels nothing at all.
        practicePrefsStore.setSpeed(0.75f)
        controller.resetCalls()
        openEditorSettings()
        composeRule.onNodeWithTag("practice_settings_speed_0.75").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals("an unchanged layout cancels nothing", 0, controller.stopPreviewCalls)
        assertEquals("reset starts no playback", 0, controller.previewCalls.size)
        composeRule.onNodeWithTag("practice_settings_speed_1").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_done").performClick()
    }

    /**
     * Ticket 03: the playback layer, never the composition, owns the background
     * line queue. Opening song detail submits the song, the audio locator and
     * every playable line in order; unusable timing and ranges beyond the known
     * recording are skipped, and submitting the queue starts no playback.
     */
    @Test
    fun songDetailSubmitsThePlayableBackgroundQueueOnOpen() {
        setDetailContent(
            lines = listOf(
                line(order = 1, text = "First line", start = 1_000L, end = 3_000L),
                line(order = 2, text = "Empty range", start = 3_000L, end = 3_000L),
                line(order = 3, text = "40 ms reader line", start = 3_100L, end = 3_140L),
                line(order = 4, text = "Invalid", start = 3_500L, end = 5_000L, invalid = true),
                line(order = 5, text = "Beyond recording", start = 5_000L, end = 8_001L),
                line(order = 6, text = "Last line", start = 5_500L, end = 8_000L),
            ),
            identity = identity().copy(trackDurationMs = 8_000L),
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.queueSubmissions.lastOrNull() != null
        }

        val queue = controller.queueSubmissions.last()!!
        assertEquals(7L, queue.trackId)
        assertEquals("content://media/t05-track", queue.uri)
        assertEquals(
            listOf(
                BackgroundLine(1L, 1_000L, 3_000L),
                BackgroundLine(3L, 3_100L, 3_140L),
                BackgroundLine(6L, 5_500L, 8_000L),
            ),
            queue.lines,
        )
        assertTrue("submitting the queue starts no preview", controller.previewCalls.isEmpty())
        assertEquals(PlaybackState.Idle, controller.state.value)
    }

    /**
     * Ticket 03: a displayed-version change and a recording change each replace
     * the submitted queue wholesale, never merging stale lines; an unavailable
     * recording drops the queue instead of leaving the old one reachable.
     */
    @Test
    fun displayedVersionAndRecordingChangesReplaceTheBackgroundQueue() {
        val versionA = listOf(
            line(order = 1, text = "A first", start = 1_000L, end = 3_000L)
                .copy(versionUuid = "v1"),
            line(order = 2, text = "A second", start = 3_000L, end = 5_500L)
                .copy(versionUuid = "v1"),
        )
        val source = FakeLyricLineDataSource(versionA)
        setDetailContent(
            lines = versionA,
            identity = identity().copy(trackDurationMs = 8_000L),
            dataSource = source,
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.queueSubmissions.lastOrNull() != null
        }
        val opened = controller.queueSubmissions.last()!!
        assertEquals("v1", opened.versionUuid)
        assertEquals(listOf(1L, 2L), opened.lines.map { it.lineId })

        // Switching the displayed lyric version replaces the whole queue.
        val submittedBeforeVersion = controller.queueSubmissions.size
        source.emit(
            listOf(
                line(order = 1, text = "B first", start = 500L, end = 2_500L)
                    .copy(lyricLineId = 11L, versionUuid = "v2"),
                line(order = 2, text = "B second", start = 2_500L, end = 4_500L)
                    .copy(lyricLineId = 12L, versionUuid = "v2"),
            ),
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.queueSubmissions.lastOrNull()?.versionUuid == "v2"
        }
        val afterVersion = controller.queueSubmissions.last()!!
        assertEquals("v2", afterVersion.versionUuid)
        assertEquals(
            listOf(
                BackgroundLine(11L, 500L, 2_500L),
                BackgroundLine(12L, 2_500L, 4_500L),
            ),
            afterVersion.lines,
        )
        val versionSubmissions = controller.queueSubmissions.drop(submittedBeforeVersion).filterNotNull()
        assertTrue(versionSubmissions.isNotEmpty())
        assertTrue(
            "a stale version must never be merged into the new queue",
            versionSubmissions.all { queue -> queue.lines.none { it.lineId == 1L || it.lineId == 2L } },
        )

        // Changing the recording locator replaces the queue with that locator.
        val submittedBeforeRecording = controller.queueSubmissions.size
        mediaSource.value = healthySource().copy(
            locator = "content://media/t05-track-relinked",
            recordingRevision = 2,
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.queueSubmissions.lastOrNull()?.uri == "content://media/t05-track-relinked"
        }
        val afterRecording = controller.queueSubmissions.last()!!
        assertEquals("v2", afterRecording.versionUuid)
        assertEquals(2, afterRecording.recordingRevision)
        assertEquals(listOf(11L, 12L), afterRecording.lines.map { it.lineId })
        val recordingSubmissions = controller.queueSubmissions.drop(submittedBeforeRecording).filterNotNull()
        assertTrue(recordingSubmissions.all { it.uri == "content://media/t05-track-relinked" })

        // A revision bump without a locator change still replaces the queue.
        mediaSource.value = healthySource().copy(
            locator = "content://media/t05-track-relinked",
            recordingRevision = 3,
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.queueSubmissions.lastOrNull()?.recordingRevision == 3
        }

        // An unavailable recording drops the queue instead of leaving it stale.
        val submittedBeforeUnavailable = controller.queueSubmissions.size
        mediaSource.value = healthySource(health = MediaHealthState.ERROR)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            controller.queueSubmissions.size > submittedBeforeUnavailable &&
                controller.queueSubmissions.last() == null
        }
        assertNull(controller.queueSubmissions.last())
    }

    private class StubWaveformLoader(
        private val result: PracticeWaveformLoadResult =
            PracticeWaveformLoadResult.Failed(WaveformFailure.DECODE_FAILED),
        val calls: MutableList<String> = mutableListOf(),
    ) : PracticeWaveformLoader {
        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            calls += uri
            return result
        }
    }

    private fun setDetailContent(
        lines: List<LyricLineEntity> = threeLines(),
        identity: TrackDetailIdentity = identity(),
        store: PracticePreferencesStore = practicePrefsStore,
        audition: BoundaryAuditionScheduler? = null,
        onRelinkAudio: (() -> Unit)? = null,
        onPlaybackFailure: () -> Unit = {},
        onOpenLyricManagement: () -> Unit = {},
        loader: PracticeWaveformLoader? = null,
        lexemes: List<LineLexeme> = emptyList(),
        wordTimings: List<PracticeWordTiming> = emptyList(),
        clipDao: com.lyricautopsy.app.data.PracticeClipDao? = null,
        dataSource: FakeLyricLineDataSource? = null,
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity,
                    lyricLineDataSource = dataSource ?: FakeLyricLineDataSource(lines),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    practicePreferencesStore = store,
                    boundaryAuditionScheduler = audition,
                    onRelinkAudio = onRelinkAudio,
                    onPlaybackFailure = onPlaybackFailure,
                    onOpenLyricManagement = onOpenLyricManagement,
                    practiceWaveformLoader = loader ?: defaultWaveformLoader,
                    lexemeDataSource = FakeLexemeDataSource(lexemes),
                    practiceWordTimingSource = PracticeWordTimingSource { wordTimings },
                    practiceClipDao = clipDao,
                )
            }
        }
    }

    private class DetailLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** Ticket 05: song detail with an observable foreground lifecycle owner. */
    private fun setBackgroundDetailContent(
        backgroundAvailable: () -> Boolean = { true },
        audition: BoundaryAuditionScheduler? = null,
        clipDao: com.lyricautopsy.app.data.PracticeClipDao? = null,
        onBack: () -> Unit = {},
    ): DetailLifecycleOwner {
        val owner = DetailLifecycleOwner()
        composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                MaterialTheme {
                    TrackDetailScreen(
                        track = identity(),
                        lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                        onBack = onBack,
                        mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                        playback = controller,
                        practicePreferencesStore = practicePrefsStore,
                        boundaryAuditionScheduler = audition,
                        practiceClipDao = clipDao,
                        practiceWaveformLoader = defaultWaveformLoader,
                        backgroundPlaybackAvailable = backgroundAvailable,
                    )
                }
            }
        }
        return owner
    }

    private fun leaveForeground(owner: DetailLifecycleOwner) {
        composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()
    }

    private fun returnToForeground(owner: DetailLifecycleOwner) {
        composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.waitForIdle()
    }

    private fun setLexemeDetailContent(audition: BoundaryAuditionScheduler? = null) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = identity().copy(initialLexemeId = 11L),
                    lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = controller,
                    lexemeDataSource = FakeLexemeDataSource(
                        listOf(lexemeRow(11L, 111L, 2), lexemeRow(12L, 121L, 3)),
                    ),
                    practicePreferencesStore = practicePrefsStore,
                    practiceWaveformLoader = defaultWaveformLoader,
                    boundaryAuditionScheduler = audition,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun lexemeRow(lexemeId: Long, occurrenceId: Long, lineOrder: Int) = LineLexeme(
        occurrenceId = occurrenceId,
        lexemeId = lexemeId,
        lyricLineId = lineOrder.toLong(),
        lineOrder = lineOrder,
        language = "en",
        surface = "line",
        utf16Start = 0,
        utf16End = 4,
        normalizedForm = "line$lexemeId",
        displayForm = "line",
        partOfSpeech = "noun",
        ipa = "/laɪn/",
        reading = null,
        baseMeaning = "行",
        meaningSource = "DICTIONARY",
        contextualMeaning = null,
        provenance = null,
        lineText = when (lineOrder) {
            2 -> "Second line"
            else -> "Third line"
        },
        lineStartMs = if (lineOrder == 2) 3_000L else 5_500L,
        lineEndMs = if (lineOrder == 2) 5_500L else 8_000L,
    )

    /** 360 dp window at 1.3× text: the stop action must still be reachable. */
    private fun setDetailContentAtNarrowLargeText() {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 1f, fontScale = 1.3f),
            ) {
                Box(Modifier.width(360.dp).height(640.dp)) {
                    MaterialTheme {
                        TrackDetailScreen(
                            track = identity(),
                            lyricLineDataSource = FakeLyricLineDataSource(threeLines()),
                            onBack = {},
                            mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                            playback = controller,
                            practicePreferencesStore = practicePrefsStore,
                            practiceWaveformLoader = defaultWaveformLoader,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun translationsRenderBelowOriginalsWithoutOwningIntervalsOrPracticeTargets() {
        setDetailContent(
            lines = listOf(
                line(
                    order = 1,
                    text = "Hold me close",
                    start = 1_000L,
                    end = 3_000L,
                    translationText = "抱紧我",
                    translationRow = 1,
                ),
                line(
                    order = 2,
                    text = "Second line",
                    start = 3_000L,
                    end = 5_500L,
                    translationText = "第二句",
                    translationRow = 2,
                ),
                line(
                    order = 3,
                    text = "Third line",
                    start = 5_500L,
                    end = 8_000L,
                    translationText = "第三句",
                    translationRow = 3,
                ),
            ),
        )

        // 16 sp original, 14 sp secondary translation, 12 sp time.
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Hold me close")
        composeRule.onNodeWithTag("current_lyric_translation").assertTextEquals("抱紧我")
        assertEquals(16f, fontSizeSp("lyric_line_text_1"), 0.1f)
        assertEquals(14f, fontSizeSp("lyric_line_translation_1"), 0.1f)
        assertEquals(12f, fontSizeSp("lyric_line_time_1"), 0.1f)
        scrollToLyricAction("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_text_2").assertTextEquals("Second line")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertTextEquals("第二句")
        assertEquals(16f, fontSizeSp("lyric_line_text_2"), 0.1f)
        assertEquals(14f, fontSizeSp("lyric_line_translation_2"), 0.1f)
        assertEquals(12f, fontSizeSp("lyric_line_time_2"), 0.1f)

        // Ticket 10: tapping a visible translation hides only that line and
        // neither changes selection nor starts audio.
        controller.resetCalls()
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(0, controller.previewCalls.size)
        composeRule.onNodeWithTag("translation_view_line_2").assertExists()
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Hold me close")
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        composeRule.onNodeWithTag("translation_view_line_2")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Only the original owns the interval and opens practice for this line.
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(0, controller.previewCalls.size)
        composeRule.onNodeWithTag("original_line_2").performClick()
        composeRule.waitForIdle()
        val preview = controller.previewCalls.last()
        assertEquals(2L, preview.lineId)
        assertEquals(3_000L, preview.startMs)
        assertEquals(5_500L, preview.endMs)
        assertEquals(PlaybackPurpose.CURRENT_LINE, preview.purpose)

        // Reader stays free of version labels and switchers.
        composeRule.onAllNodesWithText("当前版本", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("歌词管理", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("版本", substring = true).assertCountEquals(0)
    }

    private fun scrollToLyricAction(tag: String) {
        // Ticket 17 · layout A: the transport is pinned above the current lyric,
        // so its own controls are already visible and are not part of the body.
        if (tag in PINNED_TRANSPORT_TAGS) return
        val body = composeRule.onNodeWithTag("lyric_study_body")
        body.performScrollToNode(hasTestTag(tag))
        // The floating 回到顶部 control sits on the bottom-right corner and can
        // still cover a row that just came into view from below. Only then nudge
        // the list; scrolling up must not push the target out of the top edge.
        if (composeRule.onAllNodesWithTag("back_to_top").fetchSemanticsNodes().isNotEmpty()) {
            val bodyBounds = body.fetchSemanticsNode().boundsInRoot
            val targetBounds = composeRule.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
            if (targetBounds.bottom > bodyBounds.bottom - 140f) {
                body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 180f) }
            }
        }
        // A row can be taller than the shorter list viewport, so bring the exact
        // control fully into view after any nudge.
        runCatching { composeRule.onNodeWithTag(tag).performScrollTo() }
    }

    /** Test tags rendered by the pinned transport rather than by the line list. */
    private val PINNED_TRANSPORT_TAGS = setOf(
        "main_play_pause",
        "main_play_state",
        "follow_playback",
        "playback_elapsed",
        "playback_duration",
        "playback_seek",
        "playback_error",
        "main_retry",
        "preview_retry",
    )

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

    private fun fontSizeSp(tag: String): Float {
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        composeRule.onNodeWithTag(tag, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single().layoutInput.style.fontSize.value
    }

    private fun line(
        order: Int,
        text: String,
        start: Long,
        end: Long,
        invalid: Boolean = false,
        rawStart: Long = start,
        translationText: String? = null,
        translationRow: Int? = null,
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
        translationText = translationText,
        translationRow = translationRow,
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

        /** Ticket 03: emits a new active snapshot, e.g. another lyric version. */
        fun emit(nextLines: List<LyricLineEntity>) {
            lines.value = nextLines
        }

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

    private class FakeLexemeDataSource(
        rows: List<LineLexeme>,
    ) : LexemeDataSource {
        private val flow = MutableStateFlow(rows)
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flow.map { rows -> rows.filter { it.lyricLineId == lyricLineId } }
        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flow
    }

    private class PreviewCall(
        val trackId: Long = 0L,
        val uri: String = "",
        val lineId: Long,
        val startMs: Long,
        val endMs: Long,
        val loop: Boolean,
        val purpose: PlaybackPurpose,
        val speed: Float = 1f,
        val repeatCount: Int = 0,
        val gapMs: Long = 0L,
        val pass: Int = 1,
        val totalPasses: Int = 1,
    )

    private class FakePlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val previewCalls = mutableListOf<PreviewCall>()
        /** Ticket 03: every background queue submission, in order. */
        val queueSubmissions = mutableListOf<BackgroundLineQueue?>()
        var stopPreviewCalls = 0
        var releaseCalls = 0
        var playTrackCalls = 0
        var pauseMainCalls = 0
            private set
        var lastPlayedUri: String? = null
        private var currentTrackId: Long? = null
        var retryMainCalls = 0
        var lastRetryUri: String? = null
        var retryPreviewCalls = 0
            private set
        var restoreMainCalls = 0
            private set
        var position = 0L
        var duration = 8_000L
        /** Models the coordinator's parked result when practice stops. */
        var parkedAfterStop: PlaybackState? = null

        fun resetCalls() {
            stopPreviewCalls = 0
            releaseCalls = 0
            playTrackCalls = 0
            pauseMainCalls = 0
            retryMainCalls = 0
            retryPreviewCalls = 0
            restoreMainCalls = 0
            previewCalls.clear()
            queueSubmissions.clear()
        }

        override fun submitBackgroundQueue(queue: BackgroundLineQueue?) {
            queueSubmissions += queue
        }

        /**
         * Ticket 24: shows the policy's parked result so the shell's own
         * reaction is what the test observes. Practice lost the resume
         * permission, so the song must stay paused at its parked position.
         */
        fun showParkedSong(trackId: Long, resumePositionMs: Long, wasPlaying: Boolean) {
            state.value = PlaybackState.MainPausedForPreview(
                trackId = trackId,
                resumePositionMs = resumePositionMs,
                wasPlaying = wasPlaying,
            )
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
            pauseMainCalls += 1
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
            previewCalls += PreviewCall(
                trackId = trackId,
                uri = uri,
                lineId = lineId,
                startMs = startMs,
                endMs = endMs,
                loop = loop,
                purpose = PlaybackPurpose.LYRIC_PREVIEW,
            )
            state.value = PlaybackState.Previewing(lineId, loop, startMs, endMs)
        }

        override fun previewLine(request: com.lyricautopsy.app.playback.PreviewRequest) {
            previewCalls += PreviewCall(
                trackId = request.trackId,
                uri = request.uri,
                lineId = request.lineId,
                startMs = request.startMs,
                endMs = request.endMs,
                loop = request.loop,
                purpose = request.purpose,
                request.speed,
                request.repeatCount,
                request.gapMs,
                pass = 1,
                totalPasses = request.totalPasses,
            )
            state.value = PlaybackState.Previewing(
                lineId = request.lineId,
                loop = request.loop,
                startMs = request.startMs,
                endMs = request.endMs,
                purpose = request.purpose,
                speed = request.speed,
                repeatCount = request.repeatCount,
                pass = 1,
                totalPasses = request.totalPasses,
                gapMs = request.gapMs,
            )
        }

        override fun stopPreview() {
            stopPreviewCalls += 1
            if (state.value is PlaybackState.Previewing ||
                (state.value as? PlaybackState.Error)?.stage == PlaybackStage.PREVIEW
            ) {
                state.value = parkedAfterStop ?: PlaybackState.Idle
            }
        }

        override fun restoreMainIfAppropriate() {
            restoreMainCalls += 1
        }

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

        /** Ticket 08: observes the reader's off-screen reporting seam. */
        var readerOffScreen = false
            private set

        override fun setReaderOffScreen(offScreen: Boolean) {
            readerOffScreen = offScreen
        }

        override fun isReaderOffScreen(): Boolean = readerOffScreen
    }
}
