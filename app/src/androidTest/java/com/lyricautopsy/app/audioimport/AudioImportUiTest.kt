package com.lyricautopsy.app.audioimport

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioImportUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun nextStepIsDisabledBeforeAudioSelection() {
        setDraft(null)

        composeRule.onNodeWithTag("select_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_import_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsNotEnabled()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsNotDisplayed()
    }

    @Test
    fun persistedDraftShowsFileNameUriStateCancelAndEnablesNextStep() {
        setDraft(
            AudioImportDraft(
                uriString = "content://provider/audio/42",
                fileName = "Midnight Static.flac",
                permissionState = AudioUriPermissionState.Persisted,
            ),
        )

        composeRule.onNodeWithTag("audio_file_name").assertIsDisplayed()
        composeRule.onNodeWithText("Midnight Static.flac", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("audio_uri_status").assertIsDisplayed()
        composeRule.onNodeWithText("读取权限已持久保存", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsEnabled()
    }

    @Test
    fun notPersistableDraftExposesStatusAndKeepsNextStepAvailable() {
        setDraft(
            AudioImportDraft(
                uriString = "content://provider/audio/43",
                fileName = "Paper Satellites.mp3",
                permissionState = AudioUriPermissionState.NotPersistable,
            ),
        )

        composeRule.onNodeWithText("此来源不支持持久保存读取权限，仅本次会话可读", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsEnabled()
    }

    @Test
    fun errorDraftExposesMessageAndDisablesNextStep() {
        setDraft(
            AudioImportDraft(
                uriString = "content://provider/audio/44",
                fileName = "broken.mp3",
                permissionState = AudioUriPermissionState.Error("无法持久保存读取权限：系统拒绝"),
            ),
        )

        composeRule.onNodeWithText("无法持久保存读取权限：系统拒绝", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsNotEnabled()
    }

    @Test
    fun cancelActionClearsTheDraft() {
        var cancelled = false
        composeRule.setContent {
            MaterialTheme {
                AudioImportDraftSection(
                    draft = AudioImportDraft(
                        uriString = "content://provider/audio/45",
                        fileName = "rain.flac",
                        permissionState = AudioUriPermissionState.Persisted,
                    ),
                    onSelectAudio = {},
                    onCancel = { cancelled = true },
                    onNext = {},
                )
            }
        }

        composeRule.onNodeWithTag("cancel_audio_selection").performClick()
        assertTrue(cancelled)
    }

    private fun setDraft(draft: AudioImportDraft?) {
        composeRule.setContent {
            MaterialTheme {
                AudioImportDraftSection(
                    draft = draft,
                    onSelectAudio = {},
                    onCancel = {},
                    onNext = {},
                )
            }
        }
    }
}
