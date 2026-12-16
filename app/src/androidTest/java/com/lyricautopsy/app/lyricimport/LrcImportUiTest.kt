package com.lyricautopsy.app.lyricimport

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.audioimport.SingleSongImportDraft
import com.lyricautopsy.app.audioimport.SingleSongImportFlow
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LrcImportUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun previewShowsStartTimeAndTextForEveryTimestamp() {
        setSection(
            fileName = "Midnight Static.lrc",
            previewRows = listOf(
                "00:12.00  Every memory seems to linger",
                "00:24.50  Every memory seems to linger",
            ),
        )

        composeRule.onNodeWithTag("lrc_file_name").assertIsDisplayed()
        composeRule.onNodeWithText("Midnight Static.lrc", substring = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(2)
        composeRule.onNodeWithText("00:12.00  Every memory seems to linger").assertIsDisplayed()
        composeRule.onNodeWithText("00:24.50  Every memory seems to linger").assertIsDisplayed()
        composeRule.onNodeWithText("不会写入", substring = true).assertIsDisplayed()
    }

    @Test
    fun parseFailureShowsCause() {
        setSection(errorMessage = "第 2 行：时间戳秒数超出范围（00–59）")

        composeRule.onNodeWithTag("lrc_parse_error").assertIsDisplayed()
        composeRule.onNodeWithText("第 2 行：时间戳秒数超出范围（00–59）", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("reselect_lrc_file").assertIsDisplayed()
    }

    @Test
    fun hintIsShownAfterAudioSelectionBeforeLrcSelection() {
        setSection(audioSelected = true)

        composeRule.onNodeWithTag("lrc_import_hint").assertIsDisplayed()
        composeRule.onNodeWithText("下一步：选择 LRC", substring = true).assertIsDisplayed()
    }

    @Test
    fun spaceBoundaryRuleShowsSplitPreviewAndInvalidatesWhenReturningToNone() {
        val source = "[00:12.00]Hold me close 抱紧我\n"
        val audio = AudioImportDraft(
            uriString = "content://fixture/audio/1",
            fileName = "fixture.flac",
            permissionState = AudioUriPermissionState.Persisted,
            durationMs = 60_000L,
        )
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = "partial.lrc",
            rawText = source,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        draft = draft.confirmLanguage()
        assertTrue(draft.languageConfirmed)
        draft = draft.selectSplitRule("SPACE_BOUNDARY")
        assertFalse(draft.languageConfirmed)
        var currentDraft by mutableStateOf(draft)
        var currentReviewed by mutableStateOf(
            ReviewedLyricsBuilder.build(
                sourceText = source,
                audioFileName = "fixture.flac",
                lyricsFileName = "partial.lrc",
                splitRule = "SPACE_BOUNDARY",
            ),
        )

        composeRule.setContent {
            LyricAutopsyTheme {
                SingleSongImportFlow(
                    draft = currentDraft,
                    reviewed = currentReviewed,
                    detection = null,
                    savedTrack = null,
                    onToolbarBack = {},
                    onToolbarClose = {},
                    onPickAudio = {},
                    onPickLyrics = {},
                    onContinue = {},
                    onConfirmLanguage = {},
                    onOpenLanguageSheet = {},
                    onCloseLanguageSheet = {},
                    onChooseSheetLanguage = {},
                    onToggleSheetMixed = {},
                    onApplyLanguageSheet = {},
                    onConfirmImport = {},
                    onRetryImport = {},
                    onDismissDiscard = {},
                    onConfirmDiscard = {},
                    onOpenSavedTrack = {},
                    onContinueImport = {},
                )
            }
        }

        composeRule.onNodeWithTag("split_rule_value")
            .assertTextEquals("单空格 · 语言边界")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("1 句 · 1 句有译文")
        composeRule.onNodeWithText("Hold me close").assertIsDisplayed()
        composeRule.onNodeWithText("抱紧我").assertIsDisplayed()

        draft = draft.selectSplitRule("NONE")
        assertFalse(draft.languageConfirmed)
        composeRule.runOnIdle {
            currentDraft = draft
            currentReviewed = ReviewedLyricsBuilder.build(
                sourceText = source,
                audioFileName = "fixture.flac",
                lyricsFileName = "partial.lrc",
            )
        }
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("不拆分")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("1 句 · 0 句有译文")
        composeRule.onNodeWithText("Hold me close 抱紧我").assertIsDisplayed()
        composeRule.onAllNodesWithTag("lrc_preview_translation").assertCountEquals(0)
    }

    @Test
    fun adjacentUntimedOnNoneRuleShowsRecoverableErrorAndReselectLyrics() {
        val source = "[00:12.00]Hold me close\n抱紧我\n"
        val audio = AudioImportDraft(
            uriString = "content://fixture/audio/1",
            fileName = "fixture.flac",
            permissionState = AudioUriPermissionState.Persisted,
            durationMs = 60_000L,
        )
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = "相邻译文.lrc",
            rawText = source,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        draft = draft.selectSplitRule("NONE")
        val buildError = (
            ReviewedLyricsBuilder.buildOutcome(
                sourceText = source,
                audioFileName = "fixture.flac",
                lyricsFileName = "相邻译文.lrc",
            ) as ReviewedLyricsBuilder.BuildOutcome.RecoverableError
        ).message

        composeRule.setContent {
            LyricAutopsyTheme {
                SingleSongImportFlow(
                    draft = draft,
                    reviewed = null,
                    reviewedBuildError = buildError,
                    detection = null,
                    savedTrack = null,
                    onToolbarBack = {},
                    onToolbarClose = {},
                    onPickAudio = {},
                    onPickLyrics = {},
                    onContinue = {},
                    onConfirmLanguage = {},
                    onOpenLanguageSheet = {},
                    onCloseLanguageSheet = {},
                    onChooseSheetLanguage = {},
                    onToggleSheetMixed = {},
                    onApplyLanguageSheet = {},
                    onConfirmImport = {},
                    onRetryImport = {},
                    onDismissDiscard = {},
                    onConfirmDiscard = {},
                    onOpenSavedTrack = {},
                    onContinueImport = {},
                )
            }
        }

        composeRule.onNodeWithTag("import_error_message").assertTextContains("第 2 行", substring = true)
        composeRule.onAllNodesWithTag("reselect_lrc_file").assertCountEquals(2)
    }

    @Test
    fun sameTimeThirdTextShowsNumberedErrorAndReselectLyrics() {
        showPairingError(
            source = "[00:12.00]Hold me close\n[00:12.00]抱紧我\n[00:12.00]Third\n",
            fileName = "三行.lrc",
            rule = "SAME_TIME",
        )
        composeRule.onNodeWithTag("import_error_message").assertTextContains("第 3 行", substring = true)
        composeRule.onAllNodesWithTag("reselect_lrc_file").assertCountEquals(2)
    }

    @Test
    fun untimedNextUnpairedShowsNumberedErrorAndReselectLyrics() {
        showPairingError(
            source = "[00:01.00]Hello\n第一句译文\n孤立的译文\n",
            fileName = "孤立译文.lrc",
            rule = "UNTIMED_NEXT",
        )
        composeRule.onNodeWithTag("import_error_message").assertTextContains("第 3 行", substring = true)
        composeRule.onAllNodesWithTag("reselect_lrc_file").assertCountEquals(2)
    }

    private fun showPairingError(source: String, fileName: String, rule: String) {
        val audio = AudioImportDraft(
            uriString = "content://fixture/audio/1",
            fileName = "fixture.flac",
            permissionState = AudioUriPermissionState.Persisted,
            durationMs = 60_000L,
        )
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = fileName,
            rawText = source,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        draft = draft.selectSplitRule(rule)
        val buildError = (
            ReviewedLyricsBuilder.buildOutcome(
                sourceText = source,
                audioFileName = "fixture.flac",
                lyricsFileName = fileName,
                splitRule = rule,
            ) as ReviewedLyricsBuilder.BuildOutcome.RecoverableError
        ).message
        composeRule.setContent {
            LyricAutopsyTheme {
                SingleSongImportFlow(
                    draft = draft,
                    reviewed = null,
                    reviewedBuildError = buildError,
                    detection = null,
                    savedTrack = null,
                    onToolbarBack = {},
                    onToolbarClose = {},
                    onPickAudio = {},
                    onPickLyrics = {},
                    onContinue = {},
                    onConfirmLanguage = {},
                    onOpenLanguageSheet = {},
                    onCloseLanguageSheet = {},
                    onChooseSheetLanguage = {},
                    onToggleSheetMixed = {},
                    onApplyLanguageSheet = {},
                    onConfirmImport = {},
                    onRetryImport = {},
                    onDismissDiscard = {},
                    onConfirmDiscard = {},
                    onOpenSavedTrack = {},
                    onContinueImport = {},
                )
            }
        }
    }

    @Test
    fun previewShowsPartialTranslationAndLiteralRegexPunctuationSeparator() {
        val source = "[00:01.00]Hold me close | 抱紧我\n[00:03.00]Untranslated line\n"
        val audio = AudioImportDraft(
            uriString = "content://fixture/audio/1",
            fileName = "fixture.flac",
            permissionState = AudioUriPermissionState.Persisted,
            durationMs = 60_000L,
        )
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = "partial.lrc",
            rawText = source,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        draft = draft.selectSplitRule("CUSTOM").changeCustomSeparator("|")
        val reviewed = ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "fixture.flac",
            lyricsFileName = "partial.lrc",
            splitRule = "CUSTOM",
            separator = "|",
        ).withLanguageConfirmation("en", false)

        composeRule.setContent {
            LyricAutopsyTheme {
                SingleSongImportFlow(
                    draft = draft,
                    reviewed = reviewed,
                    detection = null,
                    savedTrack = null,
                    onToolbarBack = {},
                    onToolbarClose = {},
                    onPickAudio = {},
                    onPickLyrics = {},
                    onContinue = {},
                    onConfirmLanguage = {},
                    onOpenLanguageSheet = {},
                    onCloseLanguageSheet = {},
                    onChooseSheetLanguage = {},
                    onToggleSheetMixed = {},
                    onApplyLanguageSheet = {},
                    onConfirmImport = {},
                    onRetryImport = {},
                    onDismissDiscard = {},
                    onConfirmDiscard = {},
                    onOpenSavedTrack = {},
                    onContinueImport = {},
                )
            }
        }

        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("自定义分隔符")
        composeRule.onNodeWithTag("custom_separator_input").assertTextContains("|")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 1 句有译文")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(2)
        composeRule.onAllNodesWithTag("lrc_preview_translation").assertCountEquals(1)
        composeRule.onNodeWithText("Hold me close").assertIsDisplayed()
        composeRule.onNodeWithText("抱紧我").assertIsDisplayed()
        composeRule.onNodeWithText("Untranslated line").assertIsDisplayed()
    }

    private fun setSection(
        audioSelected: Boolean = false,
        fileName: String? = null,
        previewRows: List<String> = emptyList(),
        errorMessage: String? = null,
    ) {
        composeRule.setContent {
            MaterialTheme {
                LrcImportSection(
                    audioSelected = audioSelected,
                    fileName = fileName,
                    previewRows = previewRows,
                    errorMessage = errorMessage,
                )
            }
        }
    }
}
