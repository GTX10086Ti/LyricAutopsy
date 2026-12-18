package com.lyricautopsy.app.library

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_EXTERNAL
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.testing.FakePracticeClipDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 16 / P13 through the song-detail shell: one confirm writes a mixed
 * file atomically, imports are idempotent on reimport, alternatives stay
 * selectable, and failed writes change neither the list nor word timings.
 */
@RunWith(AndroidJUnit4::class)
class ExternalAnnotationApplyDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val playback = ApplyPlayback()
    private val clips = FakePracticeClipDao()
    private var nextRead: ExternalAnnotationFileRead = ExternalAnnotationFileRead.Text(applyJson())
    private val documentSource = ExternalAnnotationDocumentSource { callback -> callback(nextRead) }
    private lateinit var prefs: SharedPreferencesPracticePreferencesStore
    private lateinit var restorationTester: StateRestorationTester
    private val lines = listOf(
        applyLine(1, "go go home", 2_000L, 3_000L),
        applyLine(2, "Remember your name", 7_200L, 10_800L),
    )

    @Before
    fun freshStore() {
        val shared = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("ticket16_apply_${System.nanoTime()}", Context.MODE_PRIVATE)
        shared.edit().clear().commit()
        prefs = SharedPreferencesPracticePreferencesStore(shared)
        restorationTester = StateRestorationTester(composeRule)
    }

    @Test
    fun confirmOnceWritesOnlyIncludedValidDistinctRowsWithCounts() {
        setContent()
        openImport()
        // Three rows are ready, one different timing is an alternative and one
        // invalid row is rejected. Nothing is written by the preview.
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 3 · 跳过 1 · 重复 0 · 无效 1", substring = true)
        composeRule.onNodeWithTag("external_row_decision_3")
            .assertTextContains("不同时间", substring = true)
        composeRule.onNodeWithTag("external_row_include_3").performScrollTo().assertIsEnabled()
        assertTrue(clips.all.isEmpty())

        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(3, clips.all.size)
        composeRule.onNodeWithTag("external_apply_summary")
            .assertTextContains("新增 3 · 跳过 1 · 重复 0 · 无效 1", substring = true)
        assertTrue(clips.all.all { it.source == PRACTICE_CLIP_SOURCE_EXTERNAL })
        assertEquals(setOf("home", "name", "go"), clips.all.map { it.name }.toSet())
        assertTrue(clips.all.single { it.name == "name" }.estimated)
        // Ticket 14: the saved rows carry the full snapshot provenance.
        assertTrue(clips.all.all { it.sourceVersionUuid == "v-A" })
        assertTrue(clips.all.all { it.externalUuid.isNotBlank() })
        assertTrue(clips.all.all { it.trackId == 7L })
        val home = clips.all.single { it.name == "home" }
        assertEquals(1L, home.lyricLineId)
        assertEquals("en|go go home|1", home.lineKey)
        assertEquals(1, home.lineOrder)
        assertEquals("go go home", home.contextText)
        assertEquals(6, home.utf16Start)
        assertEquals(10, home.utf16End)
        assertEquals("home", home.selectedText)
        assertEquals(2_600L, home.startMs)
        assertEquals(3_000L, home.endMs)
    }

    @Test
    fun importedClipsSurviveRestartShowSourceAndStillPlayTheOriginalLine() {
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        val stored = clips.all

        // Restoring the composition reads the same store: no clip is rebuilt or lost.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        openClipList()
        composeRule.onNodeWithText("共 3 个练习片段").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clip_source_${stored.single { it.name == "name" }.id}")
            .assertTextContains("外部标注", substring = true)
            .assertTextContains("估算", substring = true)
        val target = stored.single { it.name == "home" }
        composeRule.onNodeWithTag("practice_clip_audition_${target.id}").performClick()
        assertEquals(2_600L, playback.requests.last().startMs)
        assertEquals(3_000L, playback.requests.last().endMs)

        composeRule.onNodeWithTag("practice_clips_back").performClick()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("original_line_2"))
        playback.requests.clear()
        composeRule.onNodeWithTag("original_line_2").performClick()
        assertEquals(7_200L, playback.requests.last().startMs)
        assertEquals(10_800L, playback.requests.last().endMs)
        assertEquals(1f, playback.requests.last().speed)
        assertTrue("full line is an ordinary preview, not a clip",
            playback.requests.last().purpose != PlaybackPurpose.AUDITION)
    }

    @Test
    fun reimportIsIdempotentAndADifferentTimingNeedsExplicitInclusion() {
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        val firstIds = clips.all.map { it.externalUuid }.toSet()
        assertEquals(3, firstIds.size)

        // Reimport: exact rows collapse against saved work; the un-included
        // alternative is still auditionable but is not written.
        nextRead = ExternalAnnotationFileRead.Text(applyJson())
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 0 · 跳过 1 · 重复 3 · 无效 1", substring = true)
        composeRule.onNodeWithTag("external_apply").assertIsNotEnabled()
        assertEquals(firstIds, clips.all.map { it.externalUuid }.toSet())

        composeRule.onNodeWithTag("external_row_include_3").performScrollTo().performClick()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 1", substring = true)
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(4, clips.all.size)
        assertTrue("original imports must survive", clips.all.map { it.externalUuid }
            .toSet().containsAll(firstIds))
        assertTrue("the alternative must be distinct", clips.all.any { it.startMs == 9_500L })
    }

    /**
     * Ticket 31 / P13: choosing one of two imported timings is a draft-only
     * act. It writes no clip, edits neither candidate or the lyric line, and a
     * reimport of the very same file still collapses to zero new rows.
     */
    @Test
    fun choosingATimingLeavesCandidatesAndClipsIntactAndReimportStaysIdempotent() {
        prefs.setLayout(PracticeLayout.WORDS)
        setContent()
        openImport()
        // Include the alternative so "name" carries two competing timings.
        composeRule.onNodeWithTag("external_row_include_3").performScrollTo().performClick()
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        val before = clips.all
        assertEquals(4, before.size)

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_2"))
        composeRule.onNodeWithTag("practice_expand_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_2"))
        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_candidate_choose_0"))
        composeRule.onNodeWithTag("practice_word_candidate_choose_0").performClick()
        composeRule.waitForIdle()

        assertEquals("choosing must not write a clip", before, clips.all)

        playback.requests.clear()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("original_line_2"))
        composeRule.onNodeWithTag("original_line_2").performClick()
        composeRule.waitForIdle()
        assertEquals(7_200L, playback.requests.last().startMs)
        assertEquals(10_800L, playback.requests.last().endMs)

        nextRead = ExternalAnnotationFileRead.Text(applyJson())
        openImport()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 0 · 跳过 0 · 重复 4 · 无效 1", substring = true)
        composeRule.onNodeWithTag("external_apply").assertIsNotEnabled()
        assertEquals(before.map { it.externalUuid }.toSet(),
            clips.all.map { it.externalUuid }.toSet())
        assertEquals(4, clips.all.size)
    }

    @Test
    fun failedWriteLeavesClipsAndSelectableTimingUnchanged() {
        prefs.setLayout(PracticeLayout.WORDS)
        setContent()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_2"))
        composeRule.onNodeWithTag("practice_expand_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_words_hint"))
        playback.requests.clear()
        // With no imported clip there is no trusted timing for "name".
        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        val before = playback.requests.size

        clips.failNextWrite = true
        openImport()
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_file_status")
            .assertTextContains("写入失败", substring = true)
        assertTrue("no partial clip may survive", clips.all.isEmpty())
        composeRule.onAllNodesWithTag("external_apply_summary").fetchSemanticsNodes().isEmpty()

        composeRule.onNodeWithTag("external_preview_close").performScrollTo().performClick()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_2"))
        playback.requests.clear()
        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        assertEquals("word timing must not change on a failed write",
            before, playback.requests.size)
    }

    @Test
    fun unambiguousImportFeedsWordsWhileAmbiguousExcerptStaysLineLevel() {
        prefs.setLayout(PracticeLayout.WORDS)
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_preview_close").performScrollTo().performClick()

        val unambiguous = clips.all.single { it.name == "name" }
        assertEquals(14, unambiguous.utf16Start)
        assertEquals(18, unambiguous.utf16End)
        val ambiguous = clips.all.single { it.name == "go" }
        assertEquals(null, ambiguous.utf16Start)
        assertEquals(null, ambiguous.utf16End)

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_2"))
        composeRule.onNodeWithTag("practice_expand_2").performClick()
        composeRule.waitForIdle()
        playback.requests.clear()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_2"))
        composeRule.onNodeWithTag("practice_word_2").performClick()
        composeRule.waitForIdle()
        assertTrue("imported timing must be auditionable", playback.requests.isNotEmpty())
        assertEquals(9_400L, playback.requests.last().startMs)
        assertEquals(9_800L, playback.requests.last().endMs)

        // A line-level clip remains usable from the list without a word chip.
        openClipList()
        composeRule.onNodeWithTag(
            "practice_clip_audition_${clips.all.single { it.name == "go" }.id}",
        ).performClick()
        assertEquals(2_000L, playback.requests.last().startMs)
    }

    /**
     * Ticket 38 / P04 + P13: two "go" words are both added by default in
     * either file order, and after reopening each word requests its own exact
     * interval from the word selector.
     */
    @Test
    fun repeatedGoImportAddsBothAndReopenedWordsPlayTheirExactRanges() =
        assertRepeatedGoImportAddsBoth(reversed = false)

    @Test
    fun repeatedGoImportInEitherRowOrderAddsBoth() =
        assertRepeatedGoImportAddsBoth(reversed = true)

    private fun assertRepeatedGoImportAddsBoth(reversed: Boolean) {
        prefs.setLayout(PracticeLayout.WORDS)
        nextRead = ExternalAnnotationFileRead.Text(goJson(reversed))
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 2 · 跳过 0 · 重复 0 · 无效 0", substring = true)
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()

        val imported = clips.all
        assertEquals(2, imported.size)
        assertTrue(imported.all { it.name == "go" && it.source == PRACTICE_CLIP_SOURCE_EXTERNAL })
        assertEquals(setOf(0 to 2, 3 to 5),
            imported.map { it.utf16Start to it.utf16End }.toSet())
        assertEquals(12_000L, imported.single { it.utf16Start == 0 }.startMs)
        assertEquals(12_350L, imported.single { it.utf16Start == 0 }.endMs)
        assertEquals(12_350L, imported.single { it.utf16Start == 3 }.startMs)
        assertEquals(12_800L, imported.single { it.utf16Start == 3 }.endMs)

        composeRule.onNodeWithTag("external_preview_close").performScrollTo().performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_1"))
        composeRule.onNodeWithTag("lyric_line_1").performClick()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_1"))
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        composeRule.waitForIdle()

        playback.requests.clear()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_word_0"))
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        assertEquals("first go keeps its own range", 12_000L, playback.requests.last().startMs)
        assertEquals(12_350L, playback.requests.last().endMs)
        // A second tap completes the single-unit gesture; the next tap starts fresh.
        composeRule.onNodeWithTag("practice_word_0").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_word_1").performClick()
        composeRule.waitForIdle()
        assertEquals("second go keeps its own range", 12_350L, playback.requests.last().startMs)
        assertEquals(12_800L, playback.requests.last().endMs)
    }

    /** Ticket 38 / P13: changing the second row's match immediately changes
     * the preview count and the eventual confirmed write, and switching back
     * restores both. An identical interval duplicates; a different one needs
     * explicit inclusion. */
    @Test
    fun changingTheSecondMatchRecomputesPreviewAndConfirmedCounts() {
        nextRead = ExternalAnnotationFileRead.Text(goJson(false, secondStart = 12_400L,
            secondEnd = 12_800L))
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 2 · 跳过 0 · 重复 0 · 无效 0", substring = true)

        // Rebind the second row to the first occurrence: same passage, but this
        // file gives it a different time, so it becomes an auditionable alternative.
        composeRule.onNodeWithTag("external_row_2").performScrollTo()
        composeRule.onNodeWithTag("external_row_match_2_0").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_row_match_2_0").assertIsSelected()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 1 · 跳过 1 · 重复 0 · 无效 0", substring = true)
        composeRule.onNodeWithTag("external_row_decision_2")
            .assertTextContains("不同时间", substring = true)
        // Ticket 14a: an alternative never claims its occurrence will be written.
        composeRule.onNodeWithTag("external_row_effective_2").performScrollTo()
            .assertTextContains("已选择", substring = true)
            .assertTextContains("备选时间", substring = true)
            .assertTextContains("显式加入前不写入", substring = true)
        composeRule.onNodeWithTag("external_row_include_2").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 2", substring = true)

        composeRule.onNodeWithTag("external_row_match_2_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 2 · 跳过 0 · 重复 0 · 无效 0", substring = true)
        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, clips.all.size)
        assertEquals(setOf(0, 3), clips.all.map { it.utf16Start }.toSet())
    }

    /**
     * Ticket 14a / AC1–AC3: a lone valid "go" in "go go home" is previewed as
     * unresolved (line-level), never as the first match, and confirming writes
     * a line-level snapshot with no UTF-16 offsets.
     */
    @Test
    fun loneValidGoPreviewShowsUnresolvedAndConfirmWritesLineLevel() {
        nextRead = ExternalAnnotationFileRead.Text(singleGoJson())
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_row_effective_1").performScrollTo()
            .assertTextContains("未绑定", substring = true)
            .assertTextContains("整句", substring = true)
        composeRule.onNodeWithTag("external_row_match_1_0").performScrollTo().assertIsNotSelected()
        composeRule.onNodeWithTag("external_row_match_1_1").performScrollTo().assertIsNotSelected()
        composeRule.onNodeWithTag("external_row_match_line_1").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 1 · 跳过 0 · 重复 0 · 无效 0", substring = true)

        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        val clip = clips.all.single()
        assertEquals(12_000L, clip.startMs)
        assertEquals(12_350L, clip.endMs)
        assertNull("must never silently bind the first match", clip.utf16Start)
        assertNull(clip.utf16End)
    }

    /** Ticket 14a / AC2: an explicit choice updates the preview and writes
     * exactly that occurrence. */
    @Test
    fun explicitOccurrenceOnLoneValidGoUpdatesPreviewAndWritesThatOccurrence() {
        nextRead = ExternalAnnotationFileRead.Text(singleGoJson())
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_row_1").performScrollTo()
        composeRule.onNodeWithTag("external_row_match_1_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_row_match_1_1").assertIsSelected()
        composeRule.onNodeWithTag("external_row_match_line_1").performScrollTo().assertIsNotSelected()
        composeRule.onNodeWithTag("external_row_effective_1").performScrollTo()
            .assertTextContains("已选择", substring = true)
            .assertTextContains("本句第 2/2 处", substring = true)
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 1 · 跳过 0 · 重复 0 · 无效 0", substring = true)

        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        val clip = clips.all.single()
        assertEquals(3, clip.utf16Start)
        assertEquals(5, clip.utf16End)
        assertEquals("go", clip.selectedText)
        assertEquals(12_000L, clip.startMs)
    }

    /**
     * Ticket 14a / AC1–AC3: an invalid-duration "go" is rejected in either file
     * order, never takes an occurrence and never makes the lone valid "go"
     * look bound to the first match.
     */
    @Test
    fun invalidDurationGoInEitherOrderNeverBindsTheValidGoToFirstMatch() {
        nextRead = ExternalAnnotationFileRead.Text(goWithInvalidJson(invalidFirst = false))
        setContent()
        openImport()
        assertMixedInvalidGoPreview(validRow = 1, rejectedRow = 2)

        nextRead = ExternalAnnotationFileRead.Text(goWithInvalidJson(invalidFirst = true))
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertMixedInvalidGoPreview(validRow = 2, rejectedRow = 1)
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 1 · 跳过 0 · 重复 0 · 无效 1", substring = true)

        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        val clip = clips.all.single()
        assertEquals(12_000L, clip.startMs)
        assertEquals(12_350L, clip.endMs)
        assertNull(clip.utf16Start)
        assertNull(clip.utf16End)
    }

    /**
     * Ticket 14a / AC2: two valid "go" rows preview their automatic effective
     * occurrences, an explicit override updates the preview and confirmed
     * counts, and switching back restores the same mapping that gets written.
     */
    @Test
    fun previewShowsAutomaticOccurrencesAndExplicitOverrideMatchesConfirmedWrite() {
        nextRead = ExternalAnnotationFileRead.Text(goJson(false))
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_row_effective_1").performScrollTo()
            .assertTextContains("自动", substring = true)
            .assertTextContains("本句第 1/2 处", substring = true)
        composeRule.onNodeWithTag("external_row_effective_2").performScrollTo()
            .assertTextContains("自动", substring = true)
            .assertTextContains("本句第 2/2 处", substring = true)
        composeRule.onNodeWithTag("external_row_match_1_0").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("external_row_match_2_1").performScrollTo().assertIsSelected()

        // Explicitly keep the early row on occurrence 1. Since explicit rows
        // do not consume automatic ordinals, the late row also maps to 1 and
        // is an alternative with a different time.
        composeRule.onNodeWithTag("external_row_match_1_0").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_row_effective_1").performScrollTo()
            .assertTextContains("已选择", substring = true)
            .assertTextContains("本句第 1/2 处", substring = true)
        composeRule.onNodeWithTag("external_row_match_1_0").assertIsSelected()
        composeRule.onNodeWithTag("external_row_match_1_1").performScrollTo().assertIsNotSelected()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 1 · 跳过 1 · 重复 0 · 无效 0", substring = true)

        // Choosing occurrence 2 for the early row leaves occurrence 1 for
        // the late automatic row, so both annotations are distinct additions.
        composeRule.onNodeWithTag("external_row_match_1_1").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("external_row_effective_1").performScrollTo()
            .assertTextContains("已选择", substring = true)
            .assertTextContains("本句第 2/2 处", substring = true)
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 2 · 跳过 0 · 重复 0 · 无效 0", substring = true)

        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, clips.all.size)
        val earlyClip = clips.all.single { it.startMs == 12_000L }
        val lateClip = clips.all.single { it.startMs == 12_350L }
        assertEquals(3, earlyClip.utf16Start)
        assertEquals(5, earlyClip.utf16End)
        assertEquals(0, lateClip.utf16Start)
        assertEquals(2, lateClip.utf16End)
    }

    /**
     * Ticket 14a / AC1: a rejected "go" with an earlier audio time cannot take
     * ordinal 0 or shift the two valid "go" timings off their occurrences.
     */
    @Test
    fun rejectedGoRowCannotShiftTwoValidGoTimingsInPreviewOrConfirmedWrites() {
        nextRead = ExternalAnnotationFileRead.Text(goWithEarlyInvalidJson())
        setContent()
        openImport()
        composeRule.onNodeWithTag("external_apply_preview_counts")
            .assertTextContains("新增 2 · 跳过 0 · 重复 0 · 无效 1", substring = true)
        composeRule.onNodeWithTag("external_row_effective_1").performScrollTo()
            .assertTextContains("无效行", substring = true)
            .assertTextContains("不会写入", substring = true)
        composeRule.onNodeWithTag("external_row_effective_2").performScrollTo()
            .assertTextContains("自动", substring = true)
            .assertTextContains("本句第 1/2 处", substring = true)
        composeRule.onNodeWithTag("external_row_effective_3").performScrollTo()
            .assertTextContains("自动", substring = true)
            .assertTextContains("本句第 2/2 处", substring = true)

        composeRule.onNodeWithTag("external_apply").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(2, clips.all.size)
        val earlyClip = clips.all.single { it.startMs == 12_000L }
        val lateClip = clips.all.single { it.startMs == 12_350L }
        assertEquals(0, earlyClip.utf16Start)
        assertEquals(2, earlyClip.utf16End)
        assertEquals(3, lateClip.utf16Start)
        assertEquals(5, lateClip.utf16End)
    }

    private fun assertMixedInvalidGoPreview(validRow: Int, rejectedRow: Int) {
        composeRule.onNodeWithTag("external_row_effective_$validRow").performScrollTo()
            .assertTextContains("未绑定", substring = true)
            .assertTextContains("整句", substring = true)
        composeRule.onNodeWithTag("external_row_match_${validRow}_0").performScrollTo()
            .assertIsNotSelected()
        composeRule.onNodeWithTag("external_row_match_${validRow}_1").performScrollTo()
            .assertIsNotSelected()
        composeRule.onNodeWithTag("external_row_match_line_$validRow").performScrollTo()
            .assertIsSelected()
        composeRule.onNodeWithTag("external_row_effective_$rejectedRow").performScrollTo()
            .assertTextContains("无效行", substring = true)
            .assertTextContains("不会写入", substring = true)
        composeRule.onNodeWithTag("external_row_match_${rejectedRow}_0").performScrollTo()
            .assertIsNotSelected()
    }

    private fun singleGoJson(): String =
        """{"version":1,"segments":[{"line":1,"text":"go","startMs":12000,"endMs":12350}]}"""

    private fun goWithInvalidJson(invalidFirst: Boolean): String {
        val valid = """{"line":1,"text":"go","startMs":12000,"endMs":12350}"""
        val invalid = """{"line":1,"text":"go","startMs":12500,"endMs":12510}"""
        val segments = if (invalidFirst) "$invalid,$valid" else "$valid,$invalid"
        return """{"version":1,"segments":[$segments]}"""
    }

    private fun goWithEarlyInvalidJson(): String = """{"version":1,"segments":[
        {"line":1,"text":"go","startMs":1000,"endMs":1010},
        {"line":1,"text":"go","startMs":12000,"endMs":12350},
        {"line":1,"text":"go","startMs":12350,"endMs":12800}
    ]}"""

    private fun goJson(
        reversed: Boolean,
        secondStart: Long = 12_350L,
        secondEnd: Long = 12_800L,
    ): String {
        val first = """{"line":1,"text":"go","startMs":12000,"endMs":12350}"""
        val second = """{"line":1,"text":"go","startMs":$secondStart,"endMs":$secondEnd}"""
        val segments = if (reversed) "$second,$first" else "$first,$second"
        return """{"version":1,"segments":[$segments]}"""
    }

    private fun openImport() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_external_annotation").performClick()
        composeRule.onNodeWithTag("external_annotation_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("external_pick_file").performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    private fun openClipList() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.waitForIdle()
    }

    private fun setContent() {
        restorationTester.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = 7L, title = "Ticket 16 fixture", artist = "Test Artist",
                        trackDurationMs = 18_000L,
                    ),
                    lyricLineDataSource = ApplyLines(lines),
                    onBack = {},
                    mediaSourceDataSource = ApplyMedia,
                    playback = playback,
                    practicePreferencesStore = prefs,
                    practiceClipDao = clips,
                    externalDocumentSource = documentSource,
                    practiceWordTimingSource = PracticeWordTimingSource { emptyList() },
                    practiceWaveformLoader = PracticeWaveformLoader {
                        PracticeWaveformLoadResult.Ready(flatEnvelope(0.25f))
                    },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun applyJson(): String = """{"version":1,"segments":[
        {"line":1,"text":"home","startMs":2600,"endMs":3000},
        {"line":2,"text":"name","startMs":9400,"endMs":9800,"estimated":true},
        {"line":2,"text":"name","startMs":9500,"endMs":9900},
        {"line":9,"text":"missing","startMs":100,"endMs":200},
        {"line":1,"text":"go","startMs":2000,"endMs":2300}
    ]}"""

    private fun applyLine(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        lyricLineId = order.toLong(), trackId = 7L, versionUuid = "v-A", lineOrder = order,
        rawStartTimeMs = start, rawEndTimeMs = end, rawLineNumber = order + 40,
        rawText = "[raw]$text", startTimeMs = start, endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey, normalizedText = text,
        language = "en", inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|$order",
    )

    private class ApplyLines(rows: List<LyricLineEntity>) : LyricLineDataSource {
        private val flow = MutableStateFlow(rows)
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flow
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flow.map { all -> all.mapIndexed { i, line ->
                LyricLineContext(current = line, previous = all.getOrNull(i - 1),
                    next = all.getOrNull(i + 1))
            } }
    }

    private object ApplyMedia : TrackMediaSourceDataSource {
        private val source = MutableStateFlow(
            MediaSourceEntity(
                mediaSourceId = 1L, trackId = 7L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://media/t16-track",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED", permissionDetail = null, createdAt = 0L,
            ),
        )
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class ApplyPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val requests = mutableListOf<PreviewRequest>()
        override fun previewLine(request: PreviewRequest) {
            requests += request
            state.value = PlaybackState.Previewing(
                lineId = request.lineId, loop = request.loop,
                startMs = request.startMs, endMs = request.endMs,
                purpose = request.purpose, speed = request.speed,
                repeatCount = request.repeatCount, gapMs = request.gapMs,
            )
        }
        override fun previewLine(trackId: Long, uri: String, lineId: Long, startMs: Long,
            endMs: Long, loop: Boolean) =
            previewLine(PreviewRequest(trackId, lineId, uri, startMs, endMs, loop))
        override fun stopPreview() { state.value = PlaybackState.Idle }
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
