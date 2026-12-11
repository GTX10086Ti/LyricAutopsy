package com.lyricautopsy.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaSourceEntity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DataDiagnosticsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun disclosureShowsRealSongIdentityFingerprintAndPermissionDetails() {
        val track = LibraryTrack(
            trackId = 27L,
            externalUuid = "song-external-id-27",
            title = "潮のあと",
            artist = "歌手",
            durationMs = 1000L,
            primaryLanguage = "ja",
            sourceFingerprint = "a".repeat(64),
        )
        val media = MediaSourceEntity(
            mediaSourceId = 3L,
            trackId = track.trackId,
            sourceKind = "LOCAL_FILE",
            locator = "content://media/local/song-27",
            healthState = "HEALTHY",
            permissionState = "PERSISTED_READ_GRANT",
            permissionDetail = "已保留读取权限",
            createdAt = 1L,
        )

        composeRule.setContent {
            MaterialTheme {
                DataDiagnosticsDisclosure(listOf(track), mapOf(track.trackId to listOf(media)))
            }
        }

        composeRule.onNodeWithTag("data_diagnostics_details").assertIsDisplayed()
        composeRule.onNodeWithTag("data_diagnostic_song_27").assertIsDisplayed()
        composeRule.onNodeWithText("潮のあと · 歌曲标识 song-external-id-27").assertIsDisplayed()
        composeRule.onNodeWithText("来源指纹：${"a".repeat(64)}").assertIsDisplayed()
        composeRule.onNodeWithText("媒体位置：content://media/local/song-27").assertIsDisplayed()
        composeRule.onNodeWithText("文件权限：PERSISTED_READ_GRANT").assertIsDisplayed()
        composeRule.onNodeWithText("权限详情：已保留读取权限").assertIsDisplayed()
    }
}
