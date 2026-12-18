package com.lyricautopsy.app.library

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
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
 * Ticket 15 / P13 through the real song-detail composition: a mixed local
 * fixture is previewed without any Room, clipboard or review collaborator.
 * Audition uses the same PlaybackController seam as ordinary lyric playback.
 */
@RunWith(AndroidJUnit4::class)
class ExternalAnnotationPreviewDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val controller = FakeTicket15Playback()
    private val lyricFlow = MutableStateFlow(mixedLines())
    private val mediaFlow = MutableStateFlow<MediaSourceEntity?>(healthySource())
    private var nextRead: ExternalAnnotationFileRead =
        ExternalAnnotationFileRead.Text(mixedJson())
    private val documentSource = ExternalAnnotationDocumentSource { callback -> callback(nextRead) }
    private lateinit var preferences: android.content.SharedPreferences

    private val targetContext
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun freshPreferences() {
        preferences = targetContext.getSharedPreferences(
            "ticket15_preview_${System.nanoTime()}", Context.MODE_PRIVATE,
        )
        preferences.edit().clear().commit()
    }

    @Test
    fun mixedFixtureKeepsUsableRowsAndExplainsEachRejection() {
        setDetailContent()
        openImport()

        composeRule.onNodeWithTag("external_pending_count").assertTextContains("待预览 · 8 段", substring = true)
        assertRowText(1, "第 1 句 · Train")
        assertRowTime(1, "00:00.820 – 00:01.340")
        assertRowTime(1, "0.520s")
        composeRule.onNodeWithTag("external_row_source_1")
            .assertTextContains("外部标注 · 本地文件", substring = true)
            .assertTextContains("估算", substring = true)
        composeRule.onNodeWithTag("external_row_source_8")
            .assertTextContains("未标注（仅显示外部来源）", substring = true)
        composeRule.onNodeWithTag("external_row_time_4").assertTextContains("0.050s", substring = true)

        assertRowIssue(5, "line")
        assertRowIssue(6, "50")
        assertRowIssue(7, "时长")
        composeRule.onNodeWithTag("external_row_repeat_2").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("external_row_repeat_3").performScrollTo().assertIsDisplayed()
        // Repeats inside the file are flagged, not silently merged.
        assertRowIssue(3, "重复")
    }

    @Test
    fun auditionSwitchesRowsOmitsOneAndLeavesTheSongParked() {
        controller.playTrack(7L, "content://media/t05-track")
        controller.position = 2_500L
        setDetailContent()
        openImport()

        composeRule.onNodeWithTag("external_row_audition_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        val first = controller.previewCalls.last()
        assertEquals(820L, first.startMs)
        assertEquals(1_340L, first.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, first.purpose)
        assertEquals(1L, first.lineId)

        // Ticket 14a: the earlier valid "go" row shows its automatic effective
        // occurrence; a lone repeat never looks pre-bound to the first match.
        composeRule.onNodeWithTag("external_row_2").performScrollTo()
        composeRule.onNodeWithTag("external_row_effective_2").performScrollTo()
            .assertTextContains("自动", substring = true)
            .assertTextContains("本句第 1/2 处", substring = true)
        composeRule.onNodeWithTag("external_row_match_2_0").performScrollTo()
            .assertIsSelected()
        composeRule.onNodeWithTag("external_row_match_2_1").performScrollTo()
            .assertIsNotSelected()
        composeRule.onNodeWithTag("external_row_match_line_2").performScrollTo()
            .assertIsNotSelected()
        composeRule.onNodeWithTag("external_row_match_line_2").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_row_match_line_2").assertIsSelected()
        composeRule.onNodeWithTag("external_row_match_2_0").performScrollTo().assertIsNotSelected()
        composeRule.onNodeWithTag("external_row_effective_2").performScrollTo()
            .assertTextContains("整句", substring = true)
        composeRule.onNodeWithTag("external_row_match_2_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_row_match_2_1").assertIsSelected()
        composeRule.onNodeWithTag("external_row_effective_2").performScrollTo()
            .assertTextContains("已选择", substring = true)
            .assertTextContains("本句第 2/2 处", substring = true)

        val stopsBeforeSwitch = controller.stopPreviewCalls
        composeRule.onNodeWithTag("external_row_audition_2").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue("the previous preview must stop", controller.stopPreviewCalls > stopsBeforeSwitch)
        val second = controller.previewCalls.last()
        assertEquals(2_000L, second.startMs)
        assertEquals(2_300L, second.endMs)
        assertEquals(2L, second.lineId)
        assertEquals(2, controller.previewCalls.size)

        composeRule.onNodeWithTag("external_row_omit_2").performScrollTo().performClick()
        composeRule.onNodeWithTag("external_row_omitted_2").assertIsDisplayed()
        composeRule.onAllNodesWithTag("external_row_audition_2").fetchSemanticsNodes().isEmpty()
        composeRule.onNodeWithTag("external_pending_count").assertTextContains("已跳过 1", substring = true)

        composeRule.onNodeWithTag("external_preview_close").performScrollTo().performClick()
        composeRule.onNodeWithTag("track_detail_back").performClick()
        assertEquals(0, controller.restoreMainCalls)
        assertTrue("interrupted song stays parked", controller.state.value is PlaybackState.MainPausedForPreview)
        assertEquals(2_500L, controller.lastParkedPositionMs)
    }

    @Test
    fun pickerCancellationAndPreviewCancellationChangeNothingAndReopenIsClean() {
        setDetailContent()
        val prefsBefore = preferences.all.toMap()
        val linesBefore = lyricFlow.value
        val mediaBefore = mediaFlow.value
        openImport()

        nextRead = ExternalAnnotationFileRead.Cancelled
        composeRule.onNodeWithTag("external_pick_file").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_file_status")
            .assertTextContains("已取消选择", substring = true)
        composeRule.onAllNodesWithTag("external_pending_count").fetchSemanticsNodes().isEmpty()

        nextRead = ExternalAnnotationFileRead.Text(mixedJson())
        composeRule.onNodeWithTag("external_pick_file").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_pending_count").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("external_preview_close").performScrollTo().performClick()
        composeRule.onNodeWithTag("external_annotation_dialog").assertDoesNotExist()

        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_external_annotation").performClick()
        composeRule.onNodeWithTag("external_annotation_dialog").assertIsDisplayed()
        composeRule.onAllNodesWithTag("external_pending_count").fetchSemanticsNodes().isEmpty()

        composeRule.onNodeWithTag("external_annotation_close").performClick()
        composeRule.onNodeWithTag("track_detail_back").performClick()
        assertEquals(prefsBefore, preferences.all.toMap())
        assertEquals(linesBefore, lyricFlow.value)
        assertEquals(mediaBefore, mediaFlow.value)
        assertEquals(0, controller.restoreMainCalls)
    }

    @Test
    fun badEnvelopesExplainThemselvesOnTheDevice() {
        setDetailContent()
        openImport()

        nextRead = ExternalAnnotationFileRead.Text("{\"version\":1,\"segments\":[")
        composeRule.onNodeWithTag("external_pick_file").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_file_error").assertTextContains("无法解析", substring = true)

        nextRead = ExternalAnnotationFileRead.Text(
            "{\"version\":1,\"settings\":{\"layout\":\"waveform\"},\"drag\":1000}",
        )
        composeRule.onNodeWithTag("external_pick_file").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_file_error").assertTextContains("设置文件", substring = true)

        nextRead = ExternalAnnotationFileRead.Text("{\"version\":2,\"segments\":[{}]}")
        composeRule.onNodeWithTag("external_pick_file").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_file_error").assertTextContains("不支持的标注版本", substring = true)
        composeRule.onAllNodesWithTag("external_pending_count").fetchSemanticsNodes().isEmpty()
    }

    @Test
    fun previewWorksBeforeAnyPromptCopyOrSavedClip() {
        // No clipboard, no clip DAO, no lexeme data and no review collaborator.
        setDetailContent()
        openImport()
        nextRead = ExternalAnnotationFileRead.Text(mixedJson())
        composeRule.onNodeWithTag("external_pick_file").performClick()
        composeRule.waitForIdle()
        assertRowText(1, "第 1 句 · Train")
        composeRule.onNodeWithTag("external_row_audition_1").assertIsEnabled()
        composeRule.onNodeWithTag("external_row_audition_5").assertIsNotEnabled()
    }

    private fun assertRowText(index: Int, text: String) {
        composeRule.onNodeWithTag("external_row_text_$index").performScrollTo()
            .assertTextContains(text, substring = true)
    }

    private fun assertRowTime(index: Int, text: String) {
        composeRule.onNodeWithTag("external_row_time_$index").performScrollTo()
            .assertTextContains(text, substring = true)
    }

    private fun assertRowIssue(index: Int, text: String) {
        composeRule.onNodeWithTag("external_row_issue_$index").performScrollTo()
            .assertTextContains(text, substring = true)
    }

    private fun openImport() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_external_annotation").performClick()
        composeRule.onNodeWithTag("external_annotation_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("external_import_section").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("external_pick_file").performClick()
        composeRule.waitForIdle()
    }

    private fun setDetailContent() {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = 7L,
                        title = "Ticket 15 fixture",
                        artist = "Test Artist",
                        trackDurationMs = 18_000L,
                    ),
                    lyricLineDataSource = FakeTicket15Lyrics(lyricFlow),
                    onBack = {},
                    mediaSourceDataSource = FakeTicket15Media(mediaFlow),
                    playback = controller,
                    practicePreferencesStore = SharedPreferencesPracticePreferencesStore(preferences),
                    practiceWaveformLoader = PracticeWaveformLoader {
                        PracticeWaveformLoadResult.Ready(flatEnvelope(0.25f))
                    },
                    externalDocumentSource = documentSource,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun mixedJson(): String = """{"version":1,"segments":[
        {"line":1,"text":"Train","startMs":820,"endMs":1340,"estimated":true},
        {"line":2,"text":"go","startMs":2000,"endMs":2300},
        {"line":2,"text":"go","startMs":2400,"endMs":2700},
        {"line":3,"text":"GO again","startMs":4000,"endMs":4050},
        {"line":9,"text":"missing","startMs":100,"endMs":200},
        {"line":4,"text":"Remember your name","startMs":7200,"endMs":7100},
        {"line":4,"text":"name","startMs":17900,"endMs":18001},
        {"line":1,"text":"Train","startMs":820,"endMs":1340}
    ]}"""

    private fun mixedLines(): List<LyricLineEntity> = listOf(
        lyricLine(1, "Train Window", 820L, 1_340L),
        lyricLine(2, "go go home", 2_000L, 3_000L),
        lyricLine(3, "GO again", 4_000L, 5_000L),
        lyricLine(4, "Remember your name", 7_200L, 10_800L),
    )

    private fun lyricLine(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = end,
        rawLineNumber = order + 40,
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

    private fun healthySource() = MediaSourceEntity(
        mediaSourceId = 1L,
        trackId = 7L,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = "content://media/t05-track",
        healthState = MediaHealthState.HEALTHY.storageKey,
        permissionState = "GRANTED",
        permissionDetail = null,
        createdAt = 0L,
    )

    private class FakeTicket15Lyrics(
        private val lines: MutableStateFlow<List<LyricLineEntity>>,
    ) : LyricLineDataSource {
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

    private class FakeTicket15Media(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class PreviewCall(
        val lineId: Long,
        val startMs: Long,
        val endMs: Long,
        val purpose: PlaybackPurpose,
    )

    private class FakeTicket15Playback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val previewCalls = mutableListOf<PreviewCall>()
        var stopPreviewCalls = 0
        var restoreMainCalls = 0
        var position = 0L
        var lastParkedPositionMs = 0L

        override fun playTrack(trackId: Long, uri: String) {
            state.value = PlaybackState.PlayingMain(trackId, position)
        }

        override fun pauseMain() = Unit

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) = previewLine(PreviewRequest(trackId, lineId, uri, startMs, endMs, loop))

        override fun previewLine(request: PreviewRequest) {
            previewCalls += PreviewCall(request.lineId, request.startMs, request.endMs, request.purpose)
            state.value = PlaybackState.Previewing(
                request.lineId, request.loop, request.startMs, request.endMs, request.purpose,
            )
        }

        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit

        override fun stopPreview() {
            stopPreviewCalls += 1
            if (state.value is PlaybackState.Previewing) {
                lastParkedPositionMs = position
                state.value = PlaybackState.MainPausedForPreview(7L, position, true)
            }
        }

        override fun restoreMainIfAppropriate() {
            restoreMainCalls += 1
        }

        override fun release() = Unit
        override fun mainPositionMs(): Long = position
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = state.value is PlaybackState.PlayingMain
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
