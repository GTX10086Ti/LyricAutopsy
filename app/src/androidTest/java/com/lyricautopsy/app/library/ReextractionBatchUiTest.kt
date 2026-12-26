package com.lyricautopsy.app.library

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.VocabularyManagementScreen
import com.lyricautopsy.app.lexicon.ReextractionAffectedClip
import com.lyricautopsy.app.lexicon.ReextractionApplyOutcome
import com.lyricautopsy.app.lexicon.ReextractionBatchPreview
import com.lyricautopsy.app.lexicon.ReextractionBatchPreviewOutcome
import com.lyricautopsy.app.lexicon.ReextractionChange
import com.lyricautopsy.app.lexicon.ReextractionChangeKind
import com.lyricautopsy.app.lexicon.ReextractionPreview
import com.lyricautopsy.app.lexicon.ReextractionPreviewOutcome
import com.lyricautopsy.app.lexicon.ReextractionPreviewSource
import com.lyricautopsy.app.lexicon.ReextractionSongTarget
import com.lyricautopsy.app.lexicon.ReextractionSpan
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Ticket 20 UI contract: multi-Song selection, totals, confirmation, cancel and stale previews. */
@RunWith(AndroidJUnit4::class)
class ReextractionBatchUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun batchSelectsMultipleSongsShowsTotalsAndAffectedClipsThenAppliesTogether() {
        val targets = listOf(
            ReextractionSongTarget(7L, "夜の空", "version-a", "原版.lrc", "ja"),
            ReextractionSongTarget(8L, "After the Rain", "version-b", "v2.lrc", "en"),
        )
        val previews = listOf(
            samplePreview(
                trackId = 7L,
                title = "夜の空",
                versionUuid = "version-a",
                versionName = "原版.lrc",
                language = "ja",
            ),
            samplePreview(
                trackId = 8L,
                title = "After the Rain",
                versionUuid = "version-b",
                versionName = "v2.lrc",
                language = "en",
            ).copy(changes = emptyList()),
        )
        val batch = ReextractionBatchPreview(previews)
        val source = FakeBatchSource(
            targets = targets,
            previewOutcome = ReextractionBatchPreviewOutcome.Ready(batch),
            applyResults = listOf(
                ReextractionApplyOutcome.Applied(
                    songCount = 2,
                    changeCount = 1,
                    newLexemes = 1,
                    affectedClipsDetached = 1,
                ),
            ),
        )
        var appliedCallback: ReextractionApplyOutcome.Applied? = null
        composeRule.setContent {
            MaterialTheme {
                ReextractionBatchScreen(
                    source = source,
                    initialLanguage = "ja",
                    onBack = {},
                    onApplied = { appliedCallback = it },
                )
            }
        }

        awaitTag("reextraction_song_select_7")
        composeRule.onNodeWithTag("reextraction_song_title_7", useUnmergedTree = true).assert(hasText("夜の空"))
        composeRule.onNodeWithTag("reextraction_song_version_7", useUnmergedTree = true)
            .assert(hasText("原版.lrc", substring = true))
        // Starts in the current language; the English song appears under 全部.
        composeRule.onAllNodesWithTag("reextraction_song_select_8").assertCountEquals(0)
        composeRule.onNodeWithTag("reextraction_song_select_7").performClick()
        composeRule.onNodeWithTag("reextraction_filter_all").performClick()
        awaitTag("reextraction_song_select_8")
        composeRule.onNodeWithTag("reextraction_song_select_8").performClick()
        composeRule.onNodeWithTag("reextraction_batch_selection_summary")
            .assert(hasText("已选 2 首歌曲", substring = true))
        composeRule.onNodeWithTag("reextraction_batch_preview")
            .assertIsEnabled()
            .performClick()

        awaitTag("reextraction_batch_summary")
        composeRule.onNodeWithTag("reextraction_batch_summary")
            .assert(hasText("已选 2 首歌曲", substring = true))
            .assert(hasText("仅当前歌词版本", substring = true))
        composeRule.onNodeWithTag("reextraction_batch_total_changes", useUnmergedTree = true)
            .assert(hasText("共 1 处更改"))
        composeRule.onNodeWithTag("reextraction_batch_affected_clips", useUnmergedTree = true)
            .assert(hasText("1 个精听片段受影响", substring = true))
        composeRule.onNodeWithTag("reextraction_song_7_preview_version")
            .assert(hasText("原版.lrc", substring = true))
        composeRule.onNodeWithTag("reextraction_song_8_preview_version")
            .assert(hasText("v2.lrc", substring = true))
        composeRule.onNodeWithTag("reextraction_song_8_no_changes")
            .assert(hasText("没有新的变化", substring = true))
        composeRule.onNodeWithTag("reextraction_batch_confirm")
            .assert(hasText("确认替换 1 处"))
            .performClick()

        awaitTag("reextraction_batch_applied")
        composeRule.onNodeWithTag("reextraction_batch_applied")
            .assert(hasText("已应用 1 处更改", substring = true))
        composeRule.runOnIdle {
            assertEquals(listOf(listOf(7L, 8L)), source.previewRequests)
            assertEquals(listOf(batch), source.appliedBatches)
        }
        composeRule.onNodeWithTag("reextraction_batch_done").performClick()
        composeRule.runOnIdle {
            assertEquals(1, appliedCallback?.changeCount)
            assertEquals(2, appliedCallback?.songCount)
        }
    }

    @Test
    fun batchCancelLeavesLibraryUntouched() {
        val preview = samplePreview(
            trackId = 7L,
            title = "夜の空",
            versionUuid = "version-a",
            versionName = "原版.lrc",
            language = "ja",
        )
        val batch = ReextractionBatchPreview(listOf(preview))
        val source = FakeBatchSource(
            targets = listOf(
                ReextractionSongTarget(7L, "夜の空", "version-a", "原版.lrc", "ja"),
            ),
            previewOutcome = ReextractionBatchPreviewOutcome.Ready(batch),
        )
        var backCalls = 0
        composeRule.setContent {
            MaterialTheme {
                ReextractionBatchScreen(
                    source = source,
                    initialLanguage = "ja",
                    onBack = { backCalls += 1 },
                )
            }
        }

        awaitTag("reextraction_song_select_7")
        composeRule.onNodeWithTag("reextraction_song_select_7").performClick()
        composeRule.onNodeWithTag("reextraction_batch_preview").performClick()
        awaitTag("reextraction_batch_confirm")
        composeRule.onNodeWithTag("reextraction_batch_cancel").performClick()
        composeRule.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(emptyList<ReextractionBatchPreview>(), source.appliedBatches)
        }
    }

    @Test
    fun batchStaleApplyRequiresFreshPreviewThenApplies() {
        val preview = samplePreview(
            trackId = 7L,
            title = "夜の空",
            versionUuid = "version-a",
            versionName = "原版.lrc",
            language = "ja",
        )
        val batch = ReextractionBatchPreview(listOf(preview))
        val source = FakeBatchSource(
            targets = listOf(
                ReextractionSongTarget(7L, "夜の空", "version-a", "原版.lrc", "ja"),
            ),
            previewOutcome = ReextractionBatchPreviewOutcome.Ready(batch),
            applyResults = listOf(
                ReextractionApplyOutcome.Stale("相关导入词典已更新或移除，请重新预览。"),
                ReextractionApplyOutcome.Applied(
                    songCount = 1,
                    changeCount = 1,
                    newLexemes = 1,
                    affectedClipsDetached = 1,
                ),
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                ReextractionBatchScreen(
                    source = source,
                    initialLanguage = "ja",
                    onBack = {},
                )
            }
        }

        awaitTag("reextraction_song_select_7")
        composeRule.onNodeWithTag("reextraction_song_select_7").performClick()
        composeRule.onNodeWithTag("reextraction_batch_preview").performClick()
        awaitTag("reextraction_batch_confirm")
        composeRule.onNodeWithTag("reextraction_batch_confirm").performClick()
        awaitTag("reextraction_batch_stale")
        composeRule.onNodeWithTag("reextraction_batch_stale")
            .assert(hasText("重新预览", substring = true))
        composeRule.onNodeWithTag("reextraction_batch_confirm").assertIsNotEnabled()
        composeRule.onNodeWithTag("reextraction_batch_refresh").performScrollTo().performClick()
        awaitTag("reextraction_batch_confirm")
        composeRule.onNodeWithTag("reextraction_batch_confirm").assertIsEnabled()
        composeRule.onNodeWithTag("reextraction_batch_confirm").performClick()
        awaitTag("reextraction_batch_applied")
        composeRule.runOnIdle {
            assertEquals(2, source.previewRequests.size)
            assertEquals(2, source.appliedBatches.size)
        }
    }

    @Test
    fun batchWithNoChangesOffersReturnWithoutConfirmation() {
        val preview = samplePreview(
            trackId = 7L,
            title = "夜の空",
            versionUuid = "version-a",
            versionName = "原版.lrc",
            language = "ja",
        ).copy(changes = emptyList())
        val source = FakeBatchSource(
            targets = listOf(
                ReextractionSongTarget(7L, "夜の空", "version-a", "原版.lrc", "ja"),
            ),
            previewOutcome = ReextractionBatchPreviewOutcome.Ready(
                ReextractionBatchPreview(listOf(preview)),
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                ReextractionBatchScreen(
                    source = source,
                    initialLanguage = "ja",
                    onBack = {},
                )
            }
        }

        awaitTag("reextraction_song_select_7")
        composeRule.onNodeWithTag("reextraction_song_select_7").performClick()
        composeRule.onNodeWithTag("reextraction_batch_preview").performClick()
        awaitTag("reextraction_batch_no_changes")
        composeRule.onNodeWithTag("reextraction_batch_no_changes")
            .assert(hasText("没有新的变化", substring = true))
        composeRule.onAllNodesWithTag("reextraction_batch_confirm").assertCountEquals(0)
    }

    @Test
    fun managementOpensMultiSongReextractionForCurrentLanguage() {
        val source = FakeBatchSource(
            targets = listOf(
                ReextractionSongTarget(7L, "夜の空", "version-a", "原版.lrc", "ja"),
                ReextractionSongTarget(8L, "After the Rain", "version-b", "v2.lrc", "en"),
            ),
            previewOutcome = ReextractionBatchPreviewOutcome.Unavailable("未使用"),
        )
        composeRule.setContent {
            MaterialTheme {
                VocabularyManagementScreen(
                    dao = null,
                    onBack = {},
                    reextractionPreviewSource = source,
                )
            }
        }

        awaitTag("open_reextraction_batch")
        composeRule.onNodeWithTag("open_reextraction_batch")
            .assertIsDisplayed()
            .assert(hasText("重新提取词条"))
            .performClick()
        awaitTag("reextraction_batch_screen")
        composeRule.onNodeWithTag("reextraction_filter_ja").performClick()
        awaitTag("reextraction_song_select_7")
        composeRule.onNodeWithTag("reextraction_song_title_7", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("reextraction_song_title_8", useUnmergedTree = true).assertDoesNotExist()
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun samplePreview(
        trackId: Long,
        title: String,
        versionUuid: String,
        versionName: String,
        language: String,
    ): ReextractionPreview = ReextractionPreview(
        trackId = trackId,
        songTitle = title,
        versionUuid = versionUuid,
        versionName = versionName,
        changes = listOf(
            ReextractionChange(
                kind = ReextractionChangeKind.REPLACEMENT,
                lineId = 2L,
                lineKey = "$language|心臓の音|1",
                lineOrder = 2,
                originalText = if (language == "ja") "心臓の音" else "happy rain",
                startTimeMs = 14_000L,
                endTimeMs = 17_000L,
                language = language,
                before = ReextractionSpan(
                    surface = "心",
                    utf16Start = 0,
                    utf16End = 1,
                    normalizedForm = "心",
                    reading = "こころ",
                    occurrenceId = 21L,
                    lexemeId = 3L,
                ),
                proposed = ReextractionSpan(
                    surface = "心臓",
                    utf16Start = 0,
                    utf16End = 2,
                    normalizedForm = "心臓",
                    reading = "しんぞう",
                    meaning = "心脏",
                ),
                affectedClips = listOf(
                    ReextractionAffectedClip(
                        clipId = 9L,
                        externalUuid = "clip-9",
                        name = "心の音",
                        occurrenceId = 21L,
                        lineKey = "$language|心臓の音|1",
                        contextText = "心臓の音",
                        selectedText = "心",
                        startMs = 14_000L,
                        endMs = 16_000L,
                    ),
                ),
            ),
        ),
    )

    private class FakeBatchSource(
        private val targets: List<ReextractionSongTarget>,
        private val previewOutcome: ReextractionBatchPreviewOutcome,
        private val applyResults: List<ReextractionApplyOutcome> = emptyList(),
    ) : ReextractionPreviewSource {
        val previewRequests = mutableListOf<List<Long>>()
        val appliedBatches = mutableListOf<ReextractionBatchPreview>()
        private var applyIndex = 0

        override suspend fun availableSongs(): List<ReextractionSongTarget> = targets

        override suspend fun previewSongs(
            trackIds: List<Long>,
        ): ReextractionBatchPreviewOutcome {
            previewRequests += trackIds
            return previewOutcome
        }

        override suspend fun apply(batch: ReextractionBatchPreview): ReextractionApplyOutcome {
            appliedBatches += batch
            val result = applyResults.getOrNull(applyIndex)
                ?: ReextractionApplyOutcome.Unavailable("未配置应用结果")
            applyIndex += 1
            return result
        }

        override suspend fun preview(
            trackId: Long,
            expectedVersionUuid: String?,
        ): ReextractionPreviewOutcome = ReextractionPreviewOutcome.Unavailable("未使用")
    }
}
