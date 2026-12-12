package com.lyricautopsy.app.lyricimport

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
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
