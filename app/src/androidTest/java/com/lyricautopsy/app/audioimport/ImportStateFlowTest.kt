package com.lyricautopsy.app.audioimport

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.lyricimport.LyricsContentFingerprint
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Guided single-Song import flow tests through the real [SongLearningScreen]:
 * library entry, three fixed steps, sheets/back, replacement/cancel/late
 * callbacks, rotation restoration, interruption/retry and success actions.
 */
@RunWith(AndroidJUnit4::class)
class ImportStateFlowTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun libraryEntryOpensGuidedFlowAndBackStepsReuseSelectionsWithoutRelaunch() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        val importer = CountingTrackImporter()
        val focus = mutableListOf<Boolean>()
        setGuidedScreen(
            composeRule = composeRule,
            registry = registry,
            repository = repository,
            importer = importer,
            onFlowFocus = { focus += it },
        )

        // Library entry stays outside the flow: rows and language packs remain.
        composeRule.onNodeWithTag("open_import_song").assertIsDisplayed()
        composeRule.onNodeWithTag("track_library_section").assertExists()
        composeRule.onNodeWithTag("language_pack_section").assertExists()
        composeRule.onNodeWithTag("import_toolbar_title").assertDoesNotExist()

        composeRule.openGuidedImport()
        composeRule.waitForIdle()
        assertEquals(true, focus.last())
        composeRule.onNodeWithTag("import_toolbar_title").assertTextEquals("导入歌曲")
        composeRule.onNodeWithTag("import_progress_rail").assertIsDisplayed()
        composeRule.onNodeWithTag("import_step_audio").assertIsSelected()
        composeRule.onNodeWithTag("import_step_lyrics").assert(hasText("歌词", substring = true))
        composeRule.onNodeWithTag("import_step_review").assert(hasText("核对", substring = true))
        composeRule.onNodeWithTag("import_illustration_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_step_heading").assertTextEquals("先选一首歌")
        composeRule.onNodeWithTag("audio_import_hint").assert(hasText("音频留在原位置", substring = true))
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed().assertIsEnabled()
        composeRule.assertMinTouchTarget("select_audio")
        composeRule.assertMinTouchTarget("import_toolbar_back")
        composeRule.onNodeWithTag("import_toolbar_back").assertContentDescriptionEquals("返回")
        composeRule.onNodeWithTag("picker_source_hint").assert(hasText("通过系统选择器打开"))
        composeRule.onNodeWithTag("track_library_section").assertDoesNotExist()
        composeRule.onNodeWithTag("language_pack_section").assertDoesNotExist()

        // Valid audio advances directly to the lyrics step with name, duration and 更换.
        registry.audioResults.add(audioSelection())
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("import_toolbar_close").assertContentDescriptionEquals("放弃导入")
        composeRule.onNodeWithTag("import_step_lyrics").assertIsSelected()
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("audio_file_duration").assertTextEquals("时长：3:45")
        composeRule.onNodeWithTag("change_audio")
            .assertIsDisplayed()
            .assert(hasText("更换"))
        composeRule.onNodeWithContentDescription("更换音频").assertIsDisplayed()
        composeRule.assertMinTouchTarget("change_audio")
        composeRule.onNodeWithTag("lyrics_step_heading").assertTextEquals("为这首歌配上歌词")
        composeRule.onNodeWithTag("import_illustration_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("lrc_selected_card").assertDoesNotExist()
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsDisplayed().assertIsEnabled()
        composeRule.assertMinTouchTarget("select_lrc_lyrics")

        // Valid LRC advances directly to review with both names, preview, language and confirmation.
        registry.lrcResults.add(lrcSelection())
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("import_step_review").assertIsSelected()
        composeRule.onNodeWithTag("check_audio_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")
        composeRule.onNodeWithTag("change_lyrics").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 0 句有译文")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(2)
        composeRule.onNodeWithTag("source_language_row")
            .assertIsDisplayed()
            .assert(hasText("原文语言"))
            .assert(hasText("英语", substring = true))
        composeRule.assertMinTouchTarget("source_language_row")
        composeRule.onNodeWithTag("confirm_language")
            .assertIsDisplayed()
            .assert(hasText("确认语言 · 英语", substring = true))
        composeRule.assertMinTouchTarget("confirm_language")
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        composeRule.onNodeWithTag("import_illustration_audio").assertDoesNotExist()
        composeRule.onNodeWithTag("import_illustration_lyrics").assertDoesNotExist()

        // Back from review moves one step to lyrics, where 继续核对 reuses valid files.
        composeRule.onNodeWithTag("import_toolbar_back").performClick()
        composeRule.waitForTag("continue_to_review")
        composeRule.onNodeWithTag("lyrics_step_heading").assertTextEquals("已选好歌词")
        composeRule.onNodeWithTag("lrc_file_name").assertTextEquals("fixture.lrc")
        composeRule.onNodeWithTag("continue_to_review").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("select_lrc_lyrics").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("更换歌词").assertIsDisplayed()
        assertEquals(1, registry.lrcLaunchCount)
        composeRule.onNodeWithTag("continue_to_review").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")

        // Back to audio keeps the audio selection and offers 继续选择歌词.
        composeRule.onNodeWithTag("import_toolbar_back").performClick()
        composeRule.waitForTag("continue_to_review")
        composeRule.onNodeWithTag("import_toolbar_back").performClick()
        composeRule.waitForTag("continue_to_lyrics")
        composeRule.onNodeWithTag("import_step_audio").assertIsSelected()
        composeRule.onNodeWithTag("audio_selected_card").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("continue_to_lyrics").assert(hasText("继续选择歌词"))
        composeRule.onNodeWithTag("select_audio").assertDoesNotExist()
        assertEquals(1, registry.audioLaunchCount)
        composeRule.onNodeWithTag("continue_to_lyrics").performClick()
        composeRule.waitForTag("continue_to_review")
        composeRule.onNodeWithTag("lrc_file_name").assertTextEquals("fixture.lrc")
        composeRule.onNodeWithTag("continue_to_review").performClick()
        composeRule.waitForTag("check_lrc_name")

        // System Back follows the same one-step rule.
        pressSystemBack()
        composeRule.waitForTag("continue_to_review")
        pressSystemBack()
        composeRule.waitForTag("continue_to_lyrics")
        assertEquals(0, repository.persistCalls)
    }

    @Test
    fun emptyDraftExitsDirectlyWhileNonEmptyFirstStepBackConfirmsDiscard() {
        val registry = ControlledResultRegistry()
        val focus = mutableListOf<Boolean>()
        setGuidedScreen(
            composeRule = composeRule,
            registry = registry,
            onFlowFocus = { focus += it },
        )

        composeRule.openGuidedImport()
        composeRule.waitForIdle()
        // Empty draft: Back exits directly with no discard dialog.
        pressSystemBack()
        composeRule.waitUntilGone("import_toolbar_title")
        composeRule.onNodeWithTag("open_import_song").assertIsDisplayed()
        composeRule.onNodeWithTag("discard_dialog").assertDoesNotExist()
        assertEquals(false, focus.last())

        // Nonempty draft: X/Back opens discard confirmation and cancel keeps the draft.
        registry.audioResults.add(audioSelection())
        composeRule.openGuidedImport()
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("import_toolbar_close").performClick()
        composeRule.waitForTag("discard_dialog")
        composeRule.onNodeWithText("放弃本次导入？").assertIsDisplayed()
        composeRule.onNodeWithText("将清除本次选择，已经保存的歌曲不受影响。").assertIsDisplayed()
        composeRule.assertMinTouchTarget("discard_cancel")
        composeRule.assertMinTouchTarget("discard_confirm")
        composeRule.onNodeWithTag("discard_cancel").performClick()
        composeRule.waitUntilGone("discard_dialog")
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")

        // System Back closes the dialog first and keeps the draft at this step.
        composeRule.onNodeWithTag("import_toolbar_close").performClick()
        composeRule.waitForTag("discard_dialog")
        pressSystemBack()
        composeRule.waitUntilGone("discard_dialog")
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsDisplayed()

        // Back then moves one step to audio; Back on the first step asks to discard.
        pressSystemBack()
        composeRule.waitForTag("continue_to_lyrics")
        composeRule.onNodeWithTag("audio_selected_card").assertIsDisplayed()
        pressSystemBack()
        composeRule.waitForTag("discard_dialog")
        composeRule.onNodeWithTag("discard_confirm").performClick()
        composeRule.waitUntilGone("import_toolbar_title")
        composeRule.onNodeWithTag("open_import_song").assertIsDisplayed()
        composeRule.onNodeWithTag("track_library_section").assertExists()
        composeRule.onNodeWithTag("language_pack_section").assertExists()

        // A fresh entry is empty again.
        composeRule.openGuidedImport()
        composeRule.onNodeWithTag("import_illustration_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_selected_card").assertDoesNotExist()
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("lrc_preview_line").fetchSemanticsNodes().size)
    }

    @Test
    fun languageSheetBackClosesSheetFirstReturnsFocusAndChangedLanguageReconfirms() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        setGuidedScreen(composeRule, registry, repository = repository)
        composeRule.enterReviewFromLibrary(registry)
        // Semantics-only test clicks never bring the Activity view into focus;
        // do it explicitly so focus restoration can be asserted.
        composeRule.runOnUiThread { composeRule.activity.window.decorView.requestFocus() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("source_language_row").performClick()
        composeRule.waitForTag("language_sheet_title")
        composeRule.onNodeWithTag("language_sheet_title").assertTextEquals("原文语言")
        composeRule.onNodeWithTag("language_sheet_hint")
            .assert(hasText("仅根据原文识别。译文不参与学习。"))
        composeRule.assertMinTouchTarget("sheet_language_en")
        composeRule.assertMinTouchTarget("sheet_language_ja")
        composeRule.assertMinTouchTarget("sheet_mixed_toggle")
        composeRule.assertMinTouchTarget("sheet_language_done")
        composeRule.assertMinTouchTarget("language_sheet_close")
        composeRule.onNodeWithTag("language_sheet_close").assertContentDescriptionEquals("关闭")

        // Back dismisses the sheet first and drops staged choices.
        composeRule.onNodeWithTag("sheet_language_ja").performClick()
        composeRule.onNodeWithTag("sheet_mixed_toggle").performClick()
        pressSystemBack()
        composeRule.waitUntilGone("language_sheet_title")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("check_lrc_name").assertIsDisplayed()
        composeRule.onNodeWithTag("source_language_row")
            .assert(hasText("英语", substring = true))
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("source_language_row")
                .fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Focused) == true
                }
        }
        composeRule.onNodeWithTag("source_language_row").assertIsFocused()
        composeRule.onNodeWithTag("confirm_language")
            .assert(hasText("确认语言 · 英语", substring = true))

        // Applying a changed language/mixed choice invalidates confirmation.
        composeRule.onNodeWithTag("source_language_row").performClick()
        composeRule.waitForTag("language_sheet_title")
        composeRule.onNodeWithTag("sheet_language_ja").performClick()
        composeRule.onNodeWithTag("sheet_mixed_toggle").performClick()
        composeRule.onNodeWithTag("sheet_language_done").performClick()
        composeRule.waitUntilGone("language_sheet_title")
        composeRule.onNodeWithTag("source_language_row")
            .assert(hasText("日语", substring = true))
            .assert(hasText("混合", substring = true))
        composeRule.onNodeWithTag("confirm_language")
            .assert(hasText("确认语言 · 日语 · 混合", substring = true))
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        composeRule.onNodeWithTag("confirm_import")
            .assertIsDisplayed()
            .assert(hasText("确认导入"))
            .assertIsEnabled()
        composeRule.assertMinTouchTarget("confirm_import")
        assertEquals(0, repository.persistCalls)

        // Changing language again returns to 确认语言 instead of allowing a save.
        composeRule.onNodeWithTag("source_language_row").performClick()
        composeRule.waitForTag("language_sheet_title")
        composeRule.onNodeWithTag("sheet_language_en").performClick()
        composeRule.onNodeWithTag("sheet_mixed_toggle").performClick()
        pressSystemBack()
        composeRule.waitUntilGone("language_sheet_title")
        composeRule.onNodeWithTag("source_language_row")
            .assert(hasText("日语", substring = true))
        composeRule.onNodeWithTag("confirm_import").assertIsDisplayed()
    }

    @Test
    fun cancelledAndRejectedReplacementsAndLateCallbacksPreserveAcceptedReview() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        val audioEnv = FakeAudioEnvironment(invalidUris = setOf("content://fixture/audio/bad"))
        setGuidedScreen(
            composeRule,
            registry,
            audioEnvironment = audioEnv,
            repository = repository,
        )
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")

        // Cancelled LRC picker: no busy, same preview and confirmation.
        composeRule.onNodeWithTag("change_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { registry.deliverPendingLrc(null) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(2)
        composeRule.onNodeWithTag("confirm_import").assertIsDisplayed()
        composeRule.onNodeWithTag("import_error_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("change_lyrics").assertIsEnabled()

        // Rejected LRC replacement: actionable error, old preview/confirmation preserved.
        composeRule.onNodeWithTag("change_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { registry.deliverPendingLrc(lrcSelection("content://fixture/lrc/bad")) }
        composeRule.waitForTag("retry_select_lyrics")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("broken.lrc", substring = true))
            .assert(hasText("时间戳", substring = true))
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(2)
        composeRule.onNodeWithTag("confirm_import").assertIsDisplayed()
        composeRule.onNodeWithTag("source_language_row").assertIsDisplayed()

        // Retry selects a valid replacement: preview updates and reconfirms language.
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { registry.deliverPendingLrc(lrcSelection("content://fixture/lrc/2")) }
        composeRule.waitUntil(10_000) { nodeHasText("check_lrc_name", "alternate.lrc") }
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("alternate.lrc")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("1 句 · 0 句有译文")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(1)
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        composeRule.onNodeWithTag("import_error_notice").assertDoesNotExist()

        // Late callback after completion is ignored and cannot replace the preview.
        composeRule.runOnIdle { registry.deliverLateLrc(lrcSelection("content://fixture/lrc/1")) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("alternate.lrc")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(1)
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()

        // Back to lyrics; cancelled and rejected audio replacements keep both files.
        composeRule.onNodeWithTag("import_toolbar_back").performClick()
        composeRule.waitForTag("continue_to_review")
        composeRule.onNodeWithTag("lrc_file_name").assertTextEquals("alternate.lrc")
        composeRule.onNodeWithTag("change_audio").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { registry.deliverPendingAudio(null) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("lrc_file_name").assertTextEquals("alternate.lrc")
        composeRule.onNodeWithTag("continue_to_review").assertIsDisplayed()

        composeRule.onNodeWithTag("change_audio").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            registry.deliverPendingAudio(audioSelection("content://fixture/audio/bad"))
        }
        composeRule.waitForTag("retry_select_audio")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("不是可识别的音频文件", substring = true))
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("lrc_file_name").assertTextEquals("alternate.lrc")
        composeRule.onNodeWithTag("continue_to_review").assertIsDisplayed()
        composeRule.onNodeWithTag("check_lrc_name").assertDoesNotExist()

        // Late audio callback is ignored.
        composeRule.runOnIdle { registry.deliverLateAudio(audioSelection("content://fixture/audio/2")) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")

        // Accepted replacement keeps the lyrics step, updates the card, and reuses the LRC.
        composeRule.onNodeWithTag("change_audio").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { registry.deliverPendingAudio(audioSelection("content://fixture/audio/2")) }
        composeRule.waitUntil(10_000) { nodeHasText("audio_file_name", "new.flac") }
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("new.flac")
        composeRule.onNodeWithTag("audio_file_duration").assertTextEquals("时长：3:20")
        composeRule.onNodeWithTag("lrc_file_name").assertTextEquals("alternate.lrc")
        composeRule.onNodeWithTag("continue_to_review").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("check_audio_name").assertTextEquals("new.flac")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("alternate.lrc")
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        assertEquals(0, repository.persistCalls)
    }

    @Test
    fun saveSuccessShowsOneSaveAndOpensTheSavedSong() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        val importer = CountingTrackImporter()
        var opened: LibraryTrack? = null
        val gate = CompletableDeferred<Unit>()
        repository.persistGate = gate
        setGuidedScreen(
            composeRule,
            registry,
            repository = repository,
            importer = importer,
            onOpenTrack = { opened = it },
        )
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")

        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitUntil(5_000) { repository.persistStarted == 1 }
        composeRule.waitForTag("import_busy_progress")
        composeRule.onNodeWithTag("import_busy_label").assert(hasText("正在写入本机曲库..."))
        composeRule.onNodeWithTag("confirm_import").assertIsNotEnabled()
        composeRule.onNodeWithTag("change_lyrics").assertIsNotEnabled()
        composeRule.onNodeWithTag("source_language_row").assertIsNotEnabled()
        composeRule.onNodeWithTag("import_toolbar_back").assertIsNotEnabled()
        composeRule.onNodeWithTag("import_toolbar_close").assertIsNotEnabled()
        // A second click while busy cannot start another save.
        composeRule.onNodeWithTag("confirm_import").performClick()
        assertEquals(1, repository.persistCalls)
        composeRule.runOnIdle { gate.complete(Unit) }

        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_toolbar_title").assertTextEquals("导入完成")
        composeRule.onNodeWithTag("import_progress_rail").assertDoesNotExist()
        composeRule.onNodeWithTag("import_success_confirmation").assertTextEquals("已保存到本机曲库")
        composeRule.onNodeWithTag("import_success_song")
            .assert(hasText("Fixture Song", substring = true))
            .assert(hasText("英语", substring = true))
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("open_saved_track").assertIsDisplayed().assertIsEnabled()
            .assert(hasText("打开歌曲"))
        composeRule.assertMinTouchTarget("open_saved_track")
        composeRule.onNodeWithTag("continue_import").assertIsDisplayed().assertIsEnabled()
            .assert(hasText("继续导入"))
        composeRule.assertMinTouchTarget("continue_import")
        assertEquals(1, repository.persistCalls)
        assertEquals(1, repository.persistCompleted)
        assertEquals(1, repository.items.size)

        composeRule.onNodeWithTag("open_saved_track").performClick()
        composeRule.waitUntilGone("import_toolbar_title")
        composeRule.waitForIdle()
        assertEquals(1L, opened?.trackId)
        assertEquals("Fixture Song", opened?.title)
        composeRule.onNodeWithTag("open_import_song").assertIsDisplayed()
        composeRule.onNodeWithTag("track_library_section").assertExists()
        assertEquals(1, repository.persistCalls)
        assertEquals(1, repository.items.size)
    }

    @Test
    fun continueImportStartsFreshFlowWithoutWritingAgain() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        setGuidedScreen(composeRule, registry, repository = repository)
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithTag("open_saved_track").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, repository.persistCalls)

        composeRule.onNodeWithTag("continue_import").performClick()
        composeRule.waitForTag("select_audio")
        composeRule.onNodeWithTag("import_toolbar_title").assertTextEquals("导入歌曲")
        composeRule.onNodeWithTag("import_step_audio").assertIsSelected()
        composeRule.onNodeWithTag("import_illustration_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_selected_card").assertDoesNotExist()
        composeRule.onNodeWithTag("open_saved_track").assertDoesNotExist()
        composeRule.onNodeWithTag("select_lrc_lyrics").assertDoesNotExist()
        assertEquals(1, repository.persistCalls)
        assertEquals(1, repository.items.size)
    }

    @Test
    fun validationFailureShowsActionableRetryAndSuccessfulRetryAdvances() {
        val registry = ControlledResultRegistry()
        val env = RecoverablePermissionEnvironment()
        setGuidedScreen(
            composeRule,
            registry,
            audioEnvironment = env,
            repository = FakeImportRepository(),
        )
        composeRule.openGuidedImport()
        registry.audioResults.add(audioSelection())
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("retry_select_audio")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("无法读取所选音频", substring = true))
            .assert(hasText("重新选择", substring = true))
        composeRule.onNodeWithTag("import_illustration_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("select_lrc_lyrics").assertDoesNotExist()
        composeRule.onNodeWithTag("audio_file_name").assertDoesNotExist()
        composeRule.onAllNodesWithText("No persistable permission grants found", substring = true)
            .assertCountEquals(0)
        composeRule.onAllNodesWithText("UID 10148", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("content://fixture/audio/1", substring = true)
            .assertCountEquals(0)

        registry.audioResults.add(audioSelection())
        composeRule.onNodeWithTag("retry_select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("import_error_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("picker_source_hint").assertIsDisplayed()
    }

    @Test
    fun lrcPickerLaunchExceptionClearsBusyAndRetrySucceeds() {
        val registry = ControlledResultRegistry().apply { throwOnLrcLaunch = true }
        setGuidedScreen(composeRule, registry)
        composeRule.openGuidedImport()
        registry.audioResults.add(audioSelection())
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("import_error_message")
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsEnabled()

        registry.throwOnLrcLaunch = false
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/retry"))
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForTag("confirm_language")
    }

    @Test
    fun missingRegistryInGuidedLyricsStepKeepsRouteAndOffersRetry() {
        val registry = ControlledResultRegistry()
        var registryAvailable = true
        val routeStore = InMemoryImportRoutePreferencesStore()
        setGuidedScreen(
            composeRule, registry, routeStore = routeStore,
            lrcRegistryProvider = { if (registryAvailable) registry else null },
        )
        composeRule.openGuidedImport()
        registry.audioResults.add(audioSelection())
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        registryAvailable = false
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("import_error_message")
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.lyrics)
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsEnabled()
        registryAvailable = true
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/retry"))
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForTag("confirm_language")
        assertEquals(PickerRoute.SYSTEM, routeStore.preferences.value.lyrics)
    }

    @Test
    fun failedPersistGrantWithReadableAudioShowsTemporaryWarningAndContinues() {
        val registry = ControlledResultRegistry()
        val env = TemporaryPersistFailureEnvironment()
        setGuidedScreen(composeRule, registry, audioEnvironment = env)
        composeRule.openGuidedImport()
        registry.audioResults.add(audioSelection())
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithText("仅临时可读，失效后可重新关联", substring = false)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("audio_file_name").assertTextEquals("temporary.flac")
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsEnabled()
    }

    @Test
    fun busyValidationAndParsingPreventRepeatedLaunches() {
        val audioLatch = CountDownLatch(1)
        val lrcLatch = CountDownLatch(1)
        val registry = ControlledResultRegistry()
        val audioEnv = FakeAudioEnvironment(persistLatch = audioLatch)
        val lrcEnv = FakeLrcEnvironment(readLatch = lrcLatch)
        try {
            setGuidedScreen(
                composeRule,
                registry,
                audioEnvironment = audioEnv,
                lrcEnvironment = lrcEnv,
            )
            composeRule.openGuidedImport()
            registry.audioResults.add(audioSelection())
            composeRule.onNodeWithTag("select_audio").performClick()
            composeRule.waitForTag("import_busy_progress")
            composeRule.onNodeWithTag("import_busy_label").assert(hasText("正在检查所选音频..."))
            composeRule.onNodeWithTag("select_audio").assertIsNotEnabled()
            composeRule.onNodeWithTag("import_toolbar_back").assertIsNotEnabled()
            composeRule.onNodeWithTag("select_audio").performClick()
            assertEquals(1, registry.audioLaunchCount)
            audioLatch.countDown()
            composeRule.waitForTag("select_lrc_lyrics")
            composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")

            registry.lrcResults.add(lrcSelection())
            composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
            composeRule.waitForTag("import_busy_progress")
            composeRule.onNodeWithTag("import_busy_label").assert(hasText("正在解析歌词..."))
            composeRule.onNodeWithTag("select_lrc_lyrics").assertIsNotEnabled()
            composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
            assertEquals(1, registry.lrcLaunchCount)
            lrcLatch.countDown()
            composeRule.waitForTag("check_lrc_name")
            composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")
        } finally {
            audioLatch.countDown()
            lrcLatch.countDown()
        }
    }

    @Test
    fun rotationRestoresReviewAndInterruptedSaveRetriesSafelyOnce() {
        val restorationTester = StateRestorationTester(composeRule)
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        setGuidedScreen(
            composeRule,
            registry,
            repository = repository,
            restorationTester = restorationTester,
        )
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")

        // Rotation / recreation keeps the accepted review and confirmation.
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("check_audio_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(2)
        composeRule.onNodeWithTag("confirm_import").assertIsDisplayed()
        assertNotNull(composeRule.onAllNodesWithTag("source_language_row").fetchSemanticsNodes().firstOrNull())

        // Interrupted write: recreate while persist is in flight.
        repository.hangNext = true
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitUntil(5_000) { repository.persistStarted == 1 }
        composeRule.waitForTag("import_busy_progress")
        composeRule.onNodeWithTag("confirm_import").assertIsNotEnabled()
        composeRule.onNodeWithTag("import_toolbar_back").assertIsNotEnabled()
        pressSystemBack()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("check_lrc_name").assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForTag("import_error_notice")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("上次保存已中断", substring = true))
            .assert(hasText("重试导入", substring = true))
        composeRule.onNodeWithTag("confirm_import")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(hasText("重试导入"))
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")
        assertEquals(0, repository.persistCompleted)

        // Retry completes exactly once and opens the success state.
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(2, repository.persistCalls)
        assertEquals(1, repository.persistCompleted)
        assertEquals(1, repository.items.size)
        composeRule.onNodeWithTag("import_success_confirmation").assertIsDisplayed()
    }

    @Test
    fun rotationDuringAudioValidationDiscardsPendingCandidateAndAllowsRetry() {
        val restorationTester = StateRestorationTester(composeRule)
        val audioLatch = CountDownLatch(1)
        val registry = ControlledResultRegistry()
        val audioEnv = FakeAudioEnvironment(persistLatch = audioLatch)
        try {
            setGuidedScreen(
                composeRule,
                registry,
                audioEnvironment = audioEnv,
                repository = FakeImportRepository(),
                restorationTester = restorationTester,
            )
            composeRule.openGuidedImport()
            registry.audioResults.add(audioSelection())
            composeRule.onNodeWithTag("select_audio").performClick()
            composeRule.waitForTag("import_busy_progress")
            composeRule.onNodeWithTag("select_audio").assertIsNotEnabled()

            restorationTester.emulateSavedInstanceStateRestore()
            composeRule.waitForTag("select_audio")
            composeRule.onNodeWithTag("import_illustration_audio").assertIsDisplayed()
            composeRule.onNodeWithTag("audio_selected_card").assertDoesNotExist()
            composeRule.onNodeWithTag("select_audio").assertIsEnabled()
            composeRule.onNodeWithTag("import_busy_progress").assertDoesNotExist()

            // Late completion from the discarded run cannot publish into the restored draft.
            audioLatch.countDown()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("audio_selected_card").assertDoesNotExist()
            composeRule.onNodeWithTag("select_audio").assertIsDisplayed()

            registry.audioResults.add(audioSelection())
            composeRule.onNodeWithTag("select_audio").performClick()
            composeRule.waitForTag("select_lrc_lyrics")
            composeRule.onNodeWithTag("audio_file_name").assertTextEquals("fixture.flac")
        } finally {
            audioLatch.countDown()
        }
    }


    @Test
    fun noneReviewShowsPreservedSourceCountsRuleAndSavesExactlyTheReviewedResult() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        setGuidedScreen(composeRule, registry, repository = repository)
        registry.audioResults.add(audioSelection())
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/structured"))
        composeRule.openGuidedImport()
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")

        composeRule.onNodeWithTag("check_audio_name").assertTextEquals("fixture.flac")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("structured.lrc")
        composeRule.onNodeWithTag("split_rule_row").assertIsDisplayed()
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("不拆分")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("3 句 · 0 句有译文")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(3)
        composeRule.onNodeWithTag("source_language_row")
            .assertIsDisplayed()
            .assert(hasText("英语", substring = true))
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        assertEquals(0, repository.persistCalls)

        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        assertEquals(0, repository.persistCalls)
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(1, repository.persistCalls)
        val reviewed = repository.lastReviewed!!
        assertEquals(STRUCTURED_LRC, reviewed.sourceText)
        assertEquals("fixture.flac", reviewed.audioFileName)
        assertEquals("structured.lrc", reviewed.lyricsFileName)
        assertEquals("NONE", reviewed.splitRule)
        assertEquals(3, reviewed.rows.size)
        assertEquals(listOf(2, 3, 3), reviewed.rows.map { it.rawLineNumber })
        assertEquals("[00:01.00]Hello", reviewed.rows[0].rawSourceRow)
        assertEquals("[00:04.00][00:05.00]Repeat", reviewed.rows[1].rawSourceRow)
        assertEquals(listOf("en", "en", "en"), reviewed.lineLanguages)
        assertEquals("en", reviewed.primaryLanguage)
        assertFalse(reviewed.isMixedLanguage)
        assertEquals(
            LyricsContentFingerprint.calculate(STRUCTURED_LRC, reviewed.rows.map { it.toDigestRow() }),
            reviewed.contentFingerprint,
        )
        assertEquals(reviewed.contentFingerprint, repository.lastReviewed!!.contentFingerprint)
        assertTrue(repository.reviewedBundles.single().sourceFingerprint != reviewed.contentFingerprint)
        assertEquals(listOf("en", "en", "en"), repository.lastLineLanguages)
    }

    @Test
    fun confirmLanguageAloneNeverSavesAndSheetDismissOrChangeKeepsOrInvalidatesConfirmation() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        setGuidedScreen(composeRule, registry, repository = repository)
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        assertEquals(0, repository.persistCalls)

        // Dismissing the sheet after choosing other values keeps prior language and confirmation.
        composeRule.onNodeWithTag("source_language_row").performClick()
        composeRule.waitForTag("language_sheet_title")
        composeRule.onNodeWithTag("sheet_language_ja").performClick()
        composeRule.onNodeWithTag("sheet_mixed_toggle").performClick()
        pressSystemBack()
        composeRule.waitUntilGone("language_sheet_title")
        composeRule.onNodeWithTag("source_language_row").assert(hasText("英语", substring = true))
        composeRule.onNodeWithTag("confirm_import").assertIsDisplayed()
        assertEquals(0, repository.persistCalls)

        // Applying a changed language/mixed choice invalidates confirmation; still no save.
        composeRule.onNodeWithTag("source_language_row").performClick()
        composeRule.waitForTag("language_sheet_title")
        composeRule.onNodeWithTag("sheet_language_ja").performClick()
        composeRule.onNodeWithTag("sheet_mixed_toggle").performClick()
        composeRule.onNodeWithTag("sheet_language_done").performClick()
        composeRule.waitUntilGone("language_sheet_title")
        composeRule.onNodeWithTag("source_language_row")
            .assert(hasText("日语", substring = true))
            .assert(hasText("混合", substring = true))
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_language")
            .assertIsDisplayed()
            .assert(hasText("日语", substring = true))
        assertEquals(0, repository.persistCalls)

        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        assertEquals(0, repository.persistCalls)
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(1, repository.persistCalls)
        val reviewed = repository.lastReviewed!!
        assertEquals("ja", reviewed.primaryLanguage)
        assertTrue(reviewed.isMixedLanguage)
        // Confirming another primary language never rewrites per-line languages.
        assertEquals(listOf("en", "en"), reviewed.lineLanguages)
        assertEquals(listOf("en", "en"), repository.lastLineLanguages)
        assertEquals(VALID_LRC, reviewed.sourceText)
        assertEquals(
            ReviewedLyricsBuilder.build(VALID_LRC, "fixture.flac", "fixture.lrc")
                .withLanguageConfirmation("ja", true)
                .contentFingerprint,
            reviewed.contentFingerprint,
        )
    }

    @Test
    fun inconclusiveDetectionRequiresChoosingSourceLanguageBeforeConfirming() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        setGuidedScreen(composeRule, registry, repository = repository)
        registry.audioResults.add(audioSelection())
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/digits"))
        composeRule.openGuidedImport()
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")

        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("numbers.lrc")
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("不拆分")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 0 句有译文")
        composeRule.onNodeWithTag("language_unknown_reason").assertIsDisplayed()
        composeRule.onNodeWithTag("choose_source_language").assertIsDisplayed().assertIsEnabled()
        composeRule.assertMinTouchTarget("choose_source_language")
        composeRule.onNodeWithTag("confirm_language").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        assertEquals(0, repository.persistCalls)

        composeRule.onNodeWithTag("choose_source_language").performClick()
        composeRule.waitForTag("language_sheet_title")
        composeRule.onNodeWithTag("language_sheet_hint")
            .assert(hasText("无法确定语言，请根据原文选择。"))
        composeRule.onNodeWithTag("sheet_language_done").assertIsNotEnabled()
        composeRule.onNodeWithTag("sheet_language_en").performClick()
        composeRule.onNodeWithTag("sheet_language_done").assertIsEnabled().performClick()
        composeRule.waitUntilGone("language_sheet_title")

        composeRule.onNodeWithTag("source_language_row")
            .assertIsDisplayed()
            .assert(hasText("英语", substring = true))
        composeRule.onNodeWithTag("confirm_language")
            .assertIsDisplayed()
            .assert(hasText("确认语言 · 英语", substring = true))
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        assertEquals(0, repository.persistCalls)

        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(1, repository.persistCalls)
        val reviewed = repository.lastReviewed!!
        assertEquals("en", reviewed.primaryLanguage)
        assertFalse(reviewed.isMixedLanguage)
        // Lines with no decisive script stay null instead of copying the primary language.
        assertEquals(listOf(null, null), reviewed.lineLanguages)
        assertEquals(listOf(null, null), repository.lastLineLanguages)
        assertEquals(INCONCLUSIVE_LRC, reviewed.sourceText)
    }

    @Test
    fun saveFailureKeepsPreferencesAndRetryReusesTheSameImmutableReviewedResult() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        val store = com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore()
        setGuidedScreen(composeRule, registry, repository = repository, routeStore = store)
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        val preferencesBefore = store.preferences.value
        assertEquals(0, repository.persistCalls)

        repository.nextError = RuntimeException("磁盘已满，写入失败。")
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_error_notice")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("磁盘已满，写入失败。"))
        composeRule.onNodeWithTag("confirm_import")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(hasText("重试导入"))
        composeRule.onNodeWithTag("import_success_confirmation").assertDoesNotExist()
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("fixture.lrc")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(2)
        composeRule.onNodeWithTag("source_language_row").assertIsDisplayed()
        assertEquals(1, repository.persistCalls)
        assertEquals(0, repository.persistCompleted)
        assertTrue(repository.items.isEmpty())
        assertEquals(1, repository.reviewedCalls.size)
        assertEquals(preferencesBefore, store.preferences.value)

        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(2, repository.persistCalls)
        assertEquals(1, repository.persistCompleted)
        assertEquals(1, repository.items.size)
        assertEquals(2, repository.reviewedCalls.size)
        assertSame(repository.reviewedCalls[0], repository.reviewedCalls[1])
        assertSame(repository.reviewedBundles[0], repository.reviewedBundles[1])
        assertEquals(preferencesBefore, store.preferences.value)
        assertEquals(VALID_LRC, repository.lastReviewed!!.sourceText)
        assertEquals(
            ReviewedLyricsBuilder.build(VALID_LRC, "fixture.flac", "fixture.lrc").contentFingerprint,
            repository.lastReviewed!!.contentFingerprint,
        )
    }

    @Test
    fun replacingLyricsOrAudioRebuildsReviewedResultAndInvalidatesConfirmation() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        setGuidedScreen(composeRule, registry, repository = repository)
        composeRule.enterReviewFromLibrary(registry)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")

        // Replacing lyrics rebuilds the preview and requires confirmation again.
        composeRule.onNodeWithTag("change_lyrics").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { registry.deliverPendingLrc(lrcSelection("content://fixture/lrc/2")) }
        composeRule.waitUntil(10_000) { nodeHasText("check_lrc_name", "alternate.lrc") }
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("1 句 · 0 句有译文")
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()

        // Replacing audio also invalidates confirmation while keeping the lyrics.
        composeRule.onNodeWithTag("import_toolbar_back").performClick()
        composeRule.waitForTag("continue_to_review")
        composeRule.onNodeWithTag("change_audio").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { registry.deliverPendingAudio(audioSelection("content://fixture/audio/2")) }
        composeRule.waitUntil(10_000) { nodeHasText("audio_file_name", "new.flac") }
        composeRule.onNodeWithTag("continue_to_review").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("check_audio_name").assertTextEquals("new.flac")
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("alternate.lrc")
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()

        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(1, repository.persistCalls)
        val reviewed = repository.lastReviewed!!
        assertEquals(ALTERNATE_LRC, reviewed.sourceText)
        assertEquals("new.flac", reviewed.audioFileName)
        assertEquals("alternate.lrc", reviewed.lyricsFileName)
        assertEquals(
            ReviewedLyricsBuilder.build(ALTERNATE_LRC, "new.flac", "alternate.lrc").contentFingerprint,
            reviewed.contentFingerprint,
        )
    }

    @Test
    fun splitRulesRebuildPreviewCountsRequireReconfirmationAndRememberCustomSeparator() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        val ruleStore = com.lyricautopsy.app.lyricimport.InMemoryLyricImportPreferencesStore()
        setGuidedScreen(
            composeRule,
            registry,
            repository = repository,
            lyricRuleStore = ruleStore,
        )
        enterBilingualReview(registry)

        // Default NONE keeps the bilingual lines whole with zero translations.
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("不拆分")
        composeRule.onNodeWithTag("split_rule_NONE").assertIsSelected()
        composeRule.onAllNodesWithTag("split_rule_TAB").assertCountEquals(1)
        composeRule.onAllNodesWithTag("split_rule_SPACES").assertCountEquals(1)
        composeRule.onAllNodesWithTag("split_rule_CUSTOM").assertCountEquals(1)
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("5 句 · 0 句有译文")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(5)
        composeRule.onAllNodesWithTag("lrc_preview_translation").assertCountEquals(0)
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        assertEquals(0, repository.persistCalls)

        // TAB splits only the tab line, updates both counts and invalidates confirmation.
        composeRule.onNodeWithTag("split_rule_TAB").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("split_rule_TAB").assertIsSelected()
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("制表符")
        composeRule.waitUntil(5_000) { nodeHasText("lrc_preview_summary", "5 句 · 1 句有译文") }
        composeRule.onAllNodesWithTag("lrc_preview_translation").assertCountEquals(1)
        composeRule.onNodeWithText("抱紧我").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        assertEquals(0, repository.persistCalls)

        // A second rule change mid-confirmation requires confirmation again.
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        composeRule.onNodeWithTag("split_rule_SPACES").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("连续空格")
        composeRule.waitUntil(5_000) { nodeHasText("lrc_preview_summary", "5 句 · 0 句有译文") }
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()

        // CUSTOM without a separator is a recoverable error; 填写分隔符 focuses input.
        composeRule.onNodeWithTag("split_rule_CUSTOM").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("自定义分隔符")
        composeRule.onNodeWithTag("custom_separator_input").assertIsDisplayed()
        composeRule.waitForTag("import_error_notice")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("请输入分隔符。"))
        composeRule.onNodeWithTag("fill_separator").assertIsDisplayed()
        composeRule.assertMinTouchTarget("fill_separator")
        composeRule.onNodeWithTag("focus_separator")
            .assertIsDisplayed()
            .assert(hasText("填写分隔符"))
        composeRule.assertMinTouchTarget("focus_separator")
        composeRule.onNodeWithTag("confirm_language").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
        assertEquals(0, repository.persistCalls)

        composeRule.onNodeWithTag("fill_separator").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("custom_separator_input").fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Focused) == true
            }
        }
        // Back closes the keyboard/focus first instead of leaving the review step.
        pressSystemBack()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("check_lrc_name").assertIsDisplayed()
        composeRule.onNodeWithTag("split_rule_row").assertIsDisplayed()

        // Literal punctuation separator splits only the matching line.
        composeRule.onNodeWithTag("custom_separator_input").performClick()
        composeRule.onNodeWithTag("custom_separator_input").performTextInput("|")
        composeRule.waitUntil(5_000) { nodeHasText("lrc_preview_summary", "5 句 · 1 句有译文") }
        composeRule.onAllNodesWithTag("lrc_preview_translation").assertCountEquals(1)
        composeRule.onNodeWithText("我记得每个转弯").assertIsDisplayed()
        composeRule.onNodeWithTag("import_error_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("custom_separator_input").performImeAction()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()

        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals(1, repository.persistCalls)
        val reviewed = repository.lastReviewed!!
        assertEquals("CUSTOM", reviewed.splitRule)
        assertEquals("|", reviewed.separator)
        assertEquals(5, reviewed.rows.size)
        assertEquals(1, reviewed.rows.count { it.translationText != null })
        val splitRow = reviewed.rows.single { it.translationText != null }
        assertEquals("I remember every turn", splitRow.normalizedOriginal)
        assertEquals("我记得每个转弯", splitRow.translationText)
        assertEquals(5, splitRow.translationRow)
        assertEquals(5, splitRow.rawLineNumber)
        // Only a successful save remembers the rule and its exact separator.
        assertEquals("CUSTOM", ruleStore.preferences.value.splitRule)
        assertEquals("|", ruleStore.preferences.value.separator)

        // A fresh flow after 继续导入 starts with the remembered valid rule/separator.
        composeRule.onNodeWithTag("continue_import").performClick()
        composeRule.waitForTag("select_audio")
        enterBilingualReviewAfterFreshFlow(registry)
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("自定义分隔符")
        composeRule.onNodeWithTag("custom_separator_input").assert(hasText("|"))
        composeRule.waitUntil(5_000) { nodeHasText("lrc_preview_summary", "5 句 · 1 句有译文") }
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_import").assertDoesNotExist()
    }

    @Test
    fun failedSaveLeavesRememberedSplitRulePreferencesUntouched() {
        val registry = ControlledResultRegistry()
        val repository = FakeImportRepository()
        val ruleStore = com.lyricautopsy.app.lyricimport.InMemoryLyricImportPreferencesStore()
        setGuidedScreen(
            composeRule,
            registry,
            repository = repository,
            lyricRuleStore = ruleStore,
        )
        enterBilingualReview(registry)

        composeRule.onNodeWithTag("split_rule_TAB").performClick()
        composeRule.waitForTag("confirm_language")
        assertEquals("NONE", ruleStore.preferences.value.splitRule)
        assertNull(ruleStore.preferences.value.separator)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("confirm_import")
        repository.nextError = RuntimeException("磁盘已满，写入失败。")
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_error_notice")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("磁盘已满，写入失败。"))
        assertEquals(1, repository.persistCalls)
        assertEquals("NONE", ruleStore.preferences.value.splitRule)
        assertNull(ruleStore.preferences.value.separator)
        // Retry still uses the selected rule and remembers it only after the commit.
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("import_success_confirmation")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(hasTestTag("open_saved_track") and isEnabled())
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("TAB", ruleStore.preferences.value.splitRule)
        assertNull(ruleStore.preferences.value.separator)
        assertEquals("TAB", repository.lastReviewed!!.splitRule)
    }

    private fun enterBilingualReview(registry: ControlledResultRegistry) {
        registry.audioResults.add(audioSelection())
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/bilingual"))
        composeRule.openGuidedImport()
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
    }

    private fun enterBilingualReviewAfterFreshFlow(registry: ControlledResultRegistry) {
        registry.audioResults.add(audioSelection())
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/bilingual"))
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
    }

    private fun pressSystemBack() {
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    private fun nodeHasText(tag: String, text: String): Boolean =
        composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().any { node ->
            node.config.getOrNull(SemanticsProperties.Text)
                ?.any { it.text == text } == true
        }
}
