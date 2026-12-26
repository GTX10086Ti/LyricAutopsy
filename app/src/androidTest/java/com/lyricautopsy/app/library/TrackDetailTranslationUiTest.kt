package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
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
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 10 / S3.01–06, Stories 26–29: translation visibility is a screen-level
 * set of exceptions over one persisted Song-wide boolean. The tests below read
 * Compose semantics only; no internal component structure is asserted.
 */
@RunWith(AndroidJUnit4::class)
class TrackDetailTranslationUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val showTranslations = MutableStateFlow(true)
    private val activeVersion = mutableStateOf("version-A")
    private val writes = mutableListOf<Boolean>()
    private val controller = QuietPlayback()

    private fun render(
        lines: List<LyricLineEntity> = bilingualLines(),
        trackId: Long = 7L,
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "Bilingual",
                        trackDurationMs = 40_000L,
                    ),
                    lyricLineDataSource = FakeLyricLines(lines),
                    onBack = {},
                    playback = controller,
                    mediaSourceDataSource = FakeMediaSource(),
                    showTranslationsFlow = showTranslations,
                    onSetShowTranslations = { show ->
                        writes += show
                        showTranslations.value = show
                    },
                    activeVersionUuid = activeVersion.value,
                )
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun startsVisibleAndTappingOneTranslationLeavesOnlyItsOwnViewAffordance() {
        render()

        scrollTo("translation_global_toggle")
        composeRule.onNodeWithTag("translation_global_toggle").assertIsDisplayed()
        scrollTo("lyric_line_translation_1")
        composeRule.onNodeWithTag("lyric_line_translation_1").assertTextEquals("抱紧我")
        scrollTo("lyric_line_translation_2")
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertTextEquals("第二句译文")
        scrollTo("translation_tap_line_2")
        scrollTo("translation_tap_line_2")
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_translation_2").assertDoesNotExist()
        scrollTo("translation_view_line_2")
        composeRule.onNodeWithTag("translation_view_line_2").assertTextEquals("查看译文")
        scrollTo("lyric_line_translation_1")
        scrollTo("lyric_line_translation_1")
        composeRule.onNodeWithTag("lyric_line_translation_1").assertExists()
        // The current-line card mirrors the same per-line exception: line 1 is
        // still visible there while line 2 is collapsed in the list.
        composeRule.onNodeWithTag("current_lyric_line").assertIsDisplayed()
        composeRule.onNodeWithTag("translation_version_switcher").assertDoesNotExist()

        scrollTo("translation_view_line_2")
        scrollTo("translation_view_line_2")
        composeRule.onNodeWithTag("translation_view_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_2")
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertTextEquals("第二句译文")
        // No global write happened for a single-line hide/reveal.
        assertTrue(writes.isEmpty())
        assertTrue(showTranslations.value)
    }

    @Test
    fun globalToggleCollapsesSpaceAndEachTranslatedRowKeepsACompactReveal() {
        render()

        scrollTo("translation_global_toggle")
        composeRule.onNodeWithTag("translation_global_toggle")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(listOf(false), writes)
        assertFalse(showTranslations.value)
        composeRule.onAllNodesWithTag("lyric_line_translation_1").assertCountEquals(0)
        composeRule.onAllNodesWithTag("lyric_line_translation_2").assertCountEquals(0)
        composeRule.onAllNodesWithTag("translation_view_line_2").assertCountEquals(0)
        scrollTo("translation_reveal_line_1")
        composeRule.onNodeWithTag("translation_reveal_line_1").assertIsDisplayed()
        assertEquals("查看第 2 句译文", contentDescription("translation_reveal_line_2"))
        assertEquals(
            "查看第 2 句译文",
            contentDescription("translation_reveal_line_2"),
        )
        // The original-only fourth row exposes no affordance and no empty gap.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("lyric_line_text_4"))
        composeRule.onNodeWithTag("translation_reveal_line_4").assertDoesNotExist()
        composeRule.onNodeWithTag("translation_view_line_4").assertDoesNotExist()

        scrollTo("translation_reveal_line_2")
        composeRule.onNodeWithTag("translation_reveal_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertTextEquals("第二句译文")
        composeRule.onNodeWithTag("lyric_line_translation_1").assertDoesNotExist()
        // Tapping another row moves the single temporary reveal.
        scrollTo("translation_reveal_line_1")
        composeRule.onNodeWithTag("translation_reveal_line_1")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_1")
        composeRule.onNodeWithTag("lyric_line_translation_1").assertExists()
        composeRule.onNodeWithTag("lyric_line_translation_2").assertDoesNotExist()
        // Tapping the revealed line again returns it to hidden.
        scrollTo("translation_tap_line_1")
        composeRule.onNodeWithTag("translation_tap_line_1")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_translation_1").assertDoesNotExist()

        // Restore globally and confirm a later toggle starts from no exceptions.
        scrollTo("translation_global_toggle")
        composeRule.onNodeWithTag("translation_global_toggle")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_1")
        composeRule.onNodeWithTag("lyric_line_translation_1").assertExists()
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertExists()
        assertEquals(listOf(false, true), writes)
    }

    @Test
    fun globalToggleAndVersionIdentityClearSingleLineExceptions() {
        render()
        scrollTo("translation_tap_line_2")
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("translation_view_line_2")
        composeRule.onNodeWithTag("translation_view_line_2").assertExists()

        // Global toggle writes once and clears the exception.
        scrollTo("translation_global_toggle")
        composeRule.onNodeWithTag("translation_global_toggle")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(false), writes)
        scrollTo("translation_global_toggle")
        composeRule.onNodeWithTag("translation_global_toggle")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertExists()

        // A fresh exception is cleared by a version-identity change only.
        scrollTo("translation_tap_line_2")
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("translation_view_line_2")
        composeRule.onNodeWithTag("translation_view_line_2").assertExists()
        activeVersion.value = "version-B"
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertExists()
        composeRule.onNodeWithTag("translation_view_line_2").assertDoesNotExist()
    }

    @Test
    fun translationTapsPreservePlayheadSelectionAndPracticeWhileOriginalStillOpensPreview() {
        render()
        val stateBefore = controller.state.value
        val positionBefore = controller.mainPositionMs()
        val selectedBefore = selectedLine()

        scrollTo("translation_tap_line_2")
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("translation_view_line_2")
        composeRule.onNodeWithTag("translation_view_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("translation_global_toggle")
        composeRule.onNodeWithTag("translation_global_toggle")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("translation_reveal_line_2")
        composeRule.onNodeWithTag("translation_reveal_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(stateBefore, controller.state.value)
        assertEquals(positionBefore, controller.mainPositionMs())
        assertEquals(0, controller.previewCalls.size)
        assertEquals(selectedBefore, selectedLine())

        // The original row still selects and still opens practice/preview.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("original_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, controller.previewCalls.size)
        val preview = controller.previewCalls.single()
        assertEquals(2L, preview.lineId)
        assertEquals(2_000L, preview.startMs)
        assertEquals(3_000L, preview.endMs)
        assertEquals(PlaybackPurpose.CURRENT_LINE, preview.purpose)
    }

    @Test
    fun hiddenGlobalModeRevealsOnlyTranslatedRowsWithReadableLabels() {
        render()
        showTranslations.value = false
        composeRule.waitForIdle()

        composeRule.onAllNodesWithTag("lyric_line_translation_1").assertCountEquals(0)
        scrollTo("translation_reveal_line_1")
        composeRule.onNodeWithTag("translation_reveal_line_1").assertIsDisplayed()
        assertEquals(
            "查看第 1 句译文",
            contentDescription("translation_reveal_line_1"),
        )
        // Line 4 has no translation: neither a placeholder nor an affordance.
        scrollTo("lyric_line_text_4")
        composeRule.onNodeWithTag("translation_reveal_line_4").assertDoesNotExist()
        composeRule.onNodeWithTag("translation_view_line_4").assertDoesNotExist()

        scrollTo("translation_reveal_line_2")
        composeRule.onNodeWithTag("translation_reveal_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertTextEquals("第二句译文")
        scrollTo("translation_reveal_line_1")
        composeRule.onNodeWithTag("translation_reveal_line_1").assertIsDisplayed()
        // Tapping the revealed translation hides it again.
        scrollTo("translation_tap_line_2")
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_translation_2").assertDoesNotExist()
        scrollTo("translation_reveal_line_2")
        composeRule.onNodeWithTag("translation_reveal_line_2").assertIsDisplayed()
    }

    @Test
    fun globalToggleRestoresSongWidePreferenceAndClearsSingleLineExceptions() {
        render()
        scrollTo("translation_tap_line_2")
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("translation_view_line_2")
        composeRule.onNodeWithTag("translation_view_line_2").assertExists()

        scrollTo("translation_global_toggle")
        composeRule.onNodeWithTag("translation_global_toggle")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(false), writes)
        scrollTo("translation_reveal_line_2")
        composeRule.onNodeWithTag("translation_reveal_line_2").assertIsDisplayed()

        scrollTo("translation_global_toggle")
        composeRule.onNodeWithTag("translation_global_toggle")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(listOf(false, true), writes)
        // The earlier single-line exception must not survive the global toggle.
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertTextEquals("第二句译文")
        composeRule.onNodeWithTag("translation_view_line_2").assertDoesNotExist()
    }

    @Test
    fun versionIdentityChangeClearsExceptionsWithoutAnyReaderVersionControl() {
        render()
        scrollTo("translation_tap_line_2")
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("translation_view_line_2")
        composeRule.onNodeWithTag("translation_view_line_2").assertExists()

        activeVersion.value = "version-B"
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertTextEquals("第二句译文")
        // No reader version label, count or switcher was introduced.
        composeRule.onNodeWithTag("translation_version_switcher").assertDoesNotExist()
    }

    @Test
    fun reopeningTheSongRestoresOnlyTheSongWideFlag() {
        val openedTrack = mutableStateOf(7L)
        composeRule.setContent {
            MaterialTheme {
                if (openedTrack.value != 0L) {
                    TrackDetailScreen(
                        track = TrackDetailIdentity(
                            trackId = openedTrack.value,
                            title = "Bilingual",
                            trackDurationMs = 40_000L,
                        ),
                        lyricLineDataSource = FakeLyricLines(bilingualLines()),
                        onBack = {},
                        playback = controller,
                        mediaSourceDataSource = FakeMediaSource(),
                        showTranslationsFlow = showTranslations,
                        onSetShowTranslations = { show ->
                            writes += show
                            showTranslations.value = show
                        },
                        activeVersionUuid = activeVersion.value,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        scrollTo("translation_tap_line_2")
        composeRule.onNodeWithTag("translation_tap_line_2")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        composeRule.waitForIdle()
        scrollTo("translation_view_line_2")
        composeRule.onNodeWithTag("translation_view_line_2").assertExists()

        // Leave the Song, then reopen: only the song-wide flag survives.
        openedTrack.value = 0L
        composeRule.waitForIdle()
        openedTrack.value = 7L
        composeRule.waitForIdle()
        scrollTo("lyric_line_translation_2")
        composeRule.onNodeWithTag("lyric_line_translation_2").assertTextEquals("第二句译文")
        composeRule.onNodeWithTag("translation_view_line_2").assertDoesNotExist()

        showTranslations.value = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_translation_2").assertDoesNotExist()
        scrollTo("translation_reveal_line_2")
        composeRule.onNodeWithTag("translation_reveal_line_2").assertIsDisplayed()
    }

    private fun scrollTo(tag: String) {
        composeRule.onNodeWithTag("lyric_study_body").performScrollToNode(hasTestTag(tag))
    }

    private fun contentDescription(tag: String): String? {
        scrollTo(tag)
        return composeRule.onNodeWithTag(tag).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
    }

    private fun stateDescription(tag: String): String? =
        composeRule.onNodeWithTag(tag).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.StateDescription)

    private fun selectedLine(): Int? = (1..4).firstOrNull { order ->
        composeRule.onAllNodesWithTag("lyric_line_$order")
            .fetchSemanticsNodes()
            .firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.Selected) == true
    }

    private fun bilingualLines() = listOf(
        line(1, "Hold me close", "抱紧我"),
        line(2, "Second line", "第二句译文"),
        line(3, "Let the river carry us home", "让河水带我们回家"),
        line(4, "Missing translation line"),
    )

    @Suppress("LongParameterList")
    private fun line(
        order: Int,
        text: String,
        translation: String? = null,
    ) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[$order]$text",
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        translationText = translation,
        translationRow = if (translation == null) null else order,
    )

    private class FakeMediaSource : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
            MutableStateFlow(
                MediaSourceEntity(
                    trackId = trackId,
                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                    locator = "content://media/ticket10",
                    healthState = MediaHealthState.HEALTHY.storageKey,
                    permissionState = "PERSISTED",
                    permissionDetail = null,
                    createdAt = 0L,
                ),
            )
    }

    private class FakeLyricLines(
        lines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        private val flow = MutableStateFlow(lines)
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flow
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flow.map { current ->
                current.mapIndexed { index, item ->
                    LyricLineContext(
                        current = item,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }

    private data class PreviewCall(
        val lineId: Long,
        val startMs: Long,
        val endMs: Long,
        val purpose: PlaybackPurpose,
    )

    private class QuietPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(
            PlaybackState.PlayingMain(7L, 4_200L),
        )
        val previewCalls = mutableListOf<PreviewCall>()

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
            previewCalls += PreviewCall(lineId, startMs, endMs, PlaybackPurpose.LYRIC_PREVIEW)
        }

        override fun previewLine(request: PreviewRequest) {
            previewCalls += PreviewCall(
                request.lineId,
                request.startMs,
                request.endMs,
                request.purpose,
            )
        }
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 4_200L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = true
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
