package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import com.lyricautopsy.app.testing.FakePracticeClipDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 34 — automated P14/P15 checks at a 360 dp window. Semantics bounds
 * are measured with [Density(density = 1f)], so a pixel is one dp. Boundary
 * taps are real touch input a few pixels inside each control's own edge.
 */
@RunWith(AndroidJUnit4::class)
class Ticket34TouchTargetDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val controller = FakePlaybackController34()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource())
    private val configuration = mutableStateOf(1.0f to false)
    private lateinit var preferences: SharedPreferences
    private lateinit var preferenceStore: SharedPreferencesPracticePreferencesStore

    @Before
    fun freshPreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        preferences = context.getSharedPreferences(
            "ticket34_touch_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        preferences.edit().clear().commit()
        preferenceStore = SharedPreferencesPracticePreferencesStore(preferences)
    }

    @Test
    fun lyricRowsAndActionsHaveIndependent48DpTargetsAtNarrowWidth() {
        setContent()
        listOf(1.0f to false, 1.0f to true, 1.3f to false, 1.3f to true)
            .forEach { (fontScale, dark) ->
                applyConfiguration(fontScale, dark)
                selectJapaneseLine()

                // Neighbours are the custom single-line rows of P15.
                listOf("lyric_line_1", "lyric_line_2", "lyric_line_4").forEach {
                    assertAtLeast48(it)
                }
                // The three actions of the selected row stay one row, each
                // with its own hit rectangle and no shared boundary.
                val original = bounds("original_line_3")
                val loop = bounds("single_line_loop_3")
                val practice = bounds("practice_expand_3")
                listOf("original_line_3", "single_line_loop_3", "practice_expand_3")
                    .forEach(::assertAtLeast48)
                assertTrue(
                    "actions overlap at scale=$fontScale: $original $loop $practice",
                    original.right <= loop.left + 1f && loop.right <= practice.left + 1f,
                )
                assertTrue(
                    "actions leave the 360 dp window at scale=$fontScale: $practice",
                    practice.right <= 360f + 1f,
                )
            }
    }

    @Test
    fun boundaryTapsActivateOnlyTheIntendedAction() {
        setContent()
        listOf(1.0f, 1.3f).forEach { scale ->
            applyConfiguration(scale, false)
            selectJapaneseLine()
            controller.resetCalls()

            // Inside the left edge of 原句: a preview, nothing else.
            tapLeftEdge("original_line_3")
            composeRule.waitForIdle()
            assertEquals(1, controller.previewCalls.size)
            assertEquals(3L, controller.previewCalls.last().lineId)
            assertEquals(false, controller.previewCalls.last().loop)
            assertEquals(PlaybackPurpose.LYRIC_PREVIEW, controller.previewCalls.last().purpose)
            composeRule.onNodeWithTag("practice_editor_3").assertDoesNotExist()

            // Inside the right edge of 单句循环: one loop request only.
            controller.resetCalls()
            tapRightEdge("single_line_loop_3")
            composeRule.waitForIdle()
            assertEquals(1, controller.previewCalls.size)
            assertEquals(3L, controller.previewCalls.last().lineId)
            assertEquals(true, controller.previewCalls.last().loop)
            composeRule.onNodeWithTag("practice_editor_3").assertDoesNotExist()

            // Inside both edges of 精听: expansion, never a preview request.
            controller.resetCalls()
            tapLeftEdge("practice_expand_3")
            composeRule.waitForIdle()
            assertEquals(0, controller.previewCalls.size)
            composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
            composeRule.onNodeWithTag("practice_expand_3")
                .assertContentDescriptionEquals("精听，已展开")
            // Expanding reflows the list: the editor grows and the auto-scroll
            // can leave the 精听 action partly out of view. Re-seat it before
            // tapping its right edge to collapse again.
            composeRule.onNodeWithTag("lyric_study_body")
                .performScrollToNode(hasTestTag("practice_expand_3"))
            tapRightEdge("practice_expand_3")
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("practice_editor_3")
                    .fetchSemanticsNodes().isEmpty()
            }
            assertEquals(0, controller.previewCalls.size)
        }
    }

    @Test
    fun spokenNamesFocusAndNamedPracticeControlsAreExposed() {
        setContent()
        applyConfiguration(1.3f, true)
        selectJapaneseLine()
        composeRule.onNodeWithTag("original_line_3").assertTextEquals("原句")
        composeRule.onNodeWithTag("practice_expand_3")
            .assertContentDescriptionEquals("精听，已收起")
        tapLeftEdge("practice_expand_3")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("practice_start_time")
            .performScrollTo().assertIsDisplayed().assertIsSelected()
            .assertContentDescriptionEquals("A  起点 00:03.000")
        composeRule.onNodeWithTag("practice_end_time")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("practice_end_time").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_end_time").assertIsSelected()
        composeRule.onNodeWithTag("practice_end_time_input")
            .assertContentDescriptionEquals("B  终点 时间，00:05.500")
        composeRule.onNodeWithTag("practice_minus").performScrollTo()
            .assertContentDescriptionEquals("终点减 0.2 秒")
        assertAtLeast48("practice_minus")
        composeRule.onNodeWithTag("practice_plus").performScrollTo()
            .assertContentDescriptionEquals("终点加 0.2 秒")
        assertAtLeast48("practice_plus")
        composeRule.onNodeWithTag("practice_full_range").performScrollTo()
            .assertIsEnabled().assertTextEquals("全曲范围")
        assertAtLeast48("practice_full_range")
        composeRule.onNodeWithTag("practice_full_range").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_full_range").assertTextEquals("回到本句")
        composeRule.onNodeWithTag("practice_full_range").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("practice_speed_1").performScrollTo()
            .assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("practice_speed_0.5").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_count_0").performScrollTo()
            .assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("practice_gap_0").performScrollTo()
            .assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("practice_save").performScrollTo().assertIsDisplayed()
        assertAtLeast48("practice_save")
        composeRule.onNodeWithTag("practice_audition").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_loop").assertIsDisplayed()

        // Stop appears with an active listening plan and keeps its own target.
        composeRule.onNodeWithTag("practice_loop").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("stop_practice_3")
            .performScrollTo().assertIsDisplayed().assertIsEnabled()
        assertAtLeast48("stop_practice_3")
    }

    /**
     * Ticket 34 / P14: the floating 回到顶部 control keeps its spec-defined
     * bottom-right place, so 保存 must stay genuinely reachable — visible,
     * not covered, and clickable — in the tallest state (Compact, options open).
     */
    @Test
    fun saveStaysTappableWhenReturnToTopFloatsOverTheOpenEditor() {
        preferenceStore.setLayout(PracticeLayout.COMPACT)
        setContent()
        selectJapaneseLine()
        composeRule.onNodeWithTag("practice_expand_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_options_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        val body = composeRule.onNodeWithTag("lyric_study_body")
        body.performScrollToNode(hasTestTag("practice_save"))
        assertTrue(
            "the floating 回到顶部 control is present while the editor is open",
            composeRule.onAllNodesWithTag("back_to_top").fetchSemanticsNodes().isNotEmpty(),
        )
        // Reproduce the reported offset: a small scroll back leaves 保存 under the
        // floating control instead of above it.
        var nudges = 0
        while (!saveOverlapsBackToTop() && nudges < 60) {
            body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -8f) }
            composeRule.waitForIdle()
            nudges += 1
        }
        assertTrue(
            "a small scroll left 保存 clear of the floating control " +
                "(save=${composeRule.onAllNodesWithTag("practice_save").fetchSemanticsNodes()})",
            saveOverlapsBackToTop(),
        )

        var attempts = 0
        while (saveOverlapsBackToTop() && attempts < 60) {
            body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 24f) }
            composeRule.waitForIdle()
            attempts += 1
        }

        assertFalse(
            "保存 must not stay behind the floating 回到顶部 control",
            saveOverlapsBackToTop(),
        )
        composeRule.onNodeWithTag("practice_save").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_save_dialog").assertIsDisplayed()
    }

    private fun saveOverlapsBackToTop(): Boolean {
        val back = composeRule.onAllNodesWithTag("back_to_top")
            .fetchSemanticsNodes()
            .firstOrNull()
            ?: return false
        if (composeRule.onAllNodesWithTag("practice_save").fetchSemanticsNodes().isEmpty()) {
            return false
        }
        val save = composeRule.onNodeWithTag("practice_save").fetchSemanticsNode().boundsInRoot
        val floating = back.boundsInRoot
        return save.left < floating.right &&
            floating.left < save.right &&
            save.top < floating.bottom &&
            floating.top < save.bottom
    }

    private fun setContent() {
        composeRule.setContent {
            val (fontScale, dark) = configuration.value
            CompositionLocalProvider(
                LocalDensity provides Density(density = 1f, fontScale = fontScale),
            ) {
                Box(Modifier.width(360.dp).height(720.dp)) {
                    MaterialTheme(
                        colorScheme = if (dark) darkColorScheme() else lightColorScheme(),
                    ) {
                        TrackDetailScreen(
                            track = TrackDetailIdentity(
                                trackId = 7L,
                                title = "Ticket 34 fixture",
                                artist = "Test",
                                trackDurationMs = 40_000L,
                            ),
                            lyricLineDataSource = FakeLyricLineDataSource34(lines()),
                            onBack = {},
                            mediaSourceDataSource = FakeMediaSourceDataSource34(mediaSource),
                            playback = controller,
                            practiceClipDao = FakePracticeClipDao(),
                            practicePreferencesStore = preferenceStore,
                            practiceWaveformLoader = PracticeWaveformLoader {
                                PracticeWaveformLoadResult.Ready(flatEnvelope(0.25f))
                            },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        controller.resetCalls()
    }

    private fun applyConfiguration(fontScale: Float, dark: Boolean) {
        composeRule.runOnUiThread { configuration.value = fontScale to dark }
        composeRule.waitForIdle()
        controller.resetCalls()
    }

    private fun selectJapaneseLine() {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_3"))
        composeRule.onNodeWithTag("lyric_line_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_3").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_3"))
    }

    private fun assertAtLeast48(tag: String) {
        // Lazy rows outside the viewport are not composed; scroll the target
        // into view before measuring its hit rectangle.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag(tag))
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        val width = node.boundsInRoot.width
        val height = node.boundsInRoot.height
        assertTrue(
            "$tag is ${width}px x ${height}px, expected at least 48dp x 48dp",
            width >= 48f - 0.5f && height >= 48f - 0.5f,
        )
        // A spoken name must not be empty (an unlabelled custom row).
        val spoken = node.config.getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString(" ")
            ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        assertTrue("$tag has no spoken name", spoken.isNullOrBlank().not())
    }

    private fun bounds(tag: String) = composeRule.onNodeWithTag(tag)
        .fetchSemanticsNode().boundsInRoot

    private fun tapLeftEdge(tag: String) {
        composeRule.onNodeWithTag(tag).performTouchInput { click(Offset(2f, center.y)) }
    }

    private fun tapRightEdge(tag: String) {
        composeRule.onNodeWithTag(tag)
            .performTouchInput { click(Offset(width - 2f, center.y)) }
    }

    private fun lines(): List<LyricLineEntity> = listOf(
        line(1, "First short line", 1_000L, 2_000L),
        line(2, "Second short line", 2_000L, 3_000L),
        line(
            3,
            "夕暮れが静かに残って、遠くの駅から帰る人たちの声が聞こえて、私はまだその場に立ち尽くしていました",
            3_000L,
            5_500L,
        ),
        line(4, "Fourth short line", 5_500L, 7_000L),
        line(5, "Fifth short line", 7_000L, 8_000L),
    )

    private fun line(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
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
        language = if (order == 3) "ja" else "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun healthySource() = MediaSourceEntity(
        mediaSourceId = 1L,
        trackId = 7L,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = "content://media/ticket34",
        healthState = MediaHealthState.HEALTHY.storageKey,
        permissionState = "GRANTED",
        permissionDetail = null,
        createdAt = 0L,
    )

    private class FakeMediaSourceDataSource34(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class FakeLyricLineDataSource34(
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

    private data class PreviewCall34(
        val lineId: Long,
        val startMs: Long,
        val endMs: Long,
        val loop: Boolean,
        val purpose: PlaybackPurpose,
    )

    private class FakePlaybackController34 : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val previewCalls = mutableListOf<PreviewCall34>()
        private var stopCalls = 0

        fun resetCalls() {
            previewCalls.clear()
            stopCalls = 0
        }

        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            previewCalls += PreviewCall34(lineId, startMs, endMs, loop, PlaybackPurpose.LYRIC_PREVIEW)
            state.value = PlaybackState.Previewing(lineId, loop, startMs, endMs)
        }

        override fun previewLine(request: com.lyricautopsy.app.playback.PreviewRequest) {
            previewCalls += PreviewCall34(
                request.lineId, request.startMs, request.endMs, request.loop, request.purpose,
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
            )
        }

        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() {
            stopCalls += 1
            state.value = PlaybackState.Idle
        }

        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun mainDurationMs(): Long = 40_000L
        override fun seekMain(positionMs: Long) = Unit
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
