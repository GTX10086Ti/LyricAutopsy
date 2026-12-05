package com.lyricautopsy.app.trackbundle

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrackBundleSummaryUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun summaryShowsMetadataLyricCountAndStableDraftId() {
        setSummary(sampleBundle().toSummary())

        composeRule.onNodeWithTag("track_bundle_summary").assertIsDisplayed()
        composeRule.onNodeWithTag("track_bundle_title").assertIsDisplayed()
        composeRule.onNodeWithText("标题：Midnight Static", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("歌手：Paper Satellites", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("时长：3:45", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("歌词行数：2 行", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("缺失字段：无", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("track_bundle_draft_id").assertIsDisplayed()
        composeRule.onNodeWithText("不会写入数据库", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("track_bundle_metadata_error").assertDoesNotExist()
    }

    @Test
    fun missingFieldsAndReadErrorAreSurfaced() {
        val bundle = sampleBundle().copy(
            metadata = AudioMetadata(
                title = null,
                artist = null,
                durationMs = null,
                readError = "无法读取音频元数据：文件已移动",
            ),
        )

        setSummary(bundle.toSummary())

        composeRule.onNodeWithText("标题：未知标题", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("歌手：未知歌手", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("时长：未知时长", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("缺失字段：标题、歌手、时长", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("track_bundle_metadata_error").assertIsDisplayed()
        composeRule.onNodeWithText("无法读取音频元数据：文件已移动", substring = true).assertIsDisplayed()
    }

    private fun setSummary(summary: TrackBundleSummary) {
        composeRule.setContent {
            MaterialTheme {
                TrackBundleSummarySection(summary = summary)
            }
        }
    }

    private fun sampleBundle(): TrackBundle {
        val audioDraft = AudioImportDraft(
            uriString = "content://provider/audio/17",
            fileName = "Midnight Static.flac",
            permissionState = AudioUriPermissionState.Persisted,
        )
        val parseResult = LrcParseResult(
            lines = listOf(
                ParsedLyricLine(3_000L, "Hello", "[00:03.00]Hello", 1),
                ParsedLyricLine(5_000L, "World", "[00:05.00]World", 2),
            ),
        )
        val rawLines = parseResult.lines.map { it.rawLine }
        val fingerprint = TrackBundleFingerprint.calculate(audioDraft.uriString, rawLines)
        return TrackBundle(
            draftId = "track-bundle-$fingerprint",
            metadata = AudioMetadata("Midnight Static", "Paper Satellites", 225_000L),
            mediaLocator = TrackMediaLocator.from(audioDraft),
            lyrics = TrackLyrics("Midnight Static.lrc", parseResult, rawLines),
            sourceFingerprint = fingerprint,
        )
    }
}
