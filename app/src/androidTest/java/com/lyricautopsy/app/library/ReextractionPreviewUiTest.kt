package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.lexicon.ReextractionAffectedClip
import com.lyricautopsy.app.lexicon.ReextractionApplyOutcome
import com.lyricautopsy.app.lexicon.ReextractionBatchPreview
import com.lyricautopsy.app.lexicon.ReextractionChange
import com.lyricautopsy.app.lexicon.ReextractionChangeKind
import com.lyricautopsy.app.lexicon.ReextractionPreview
import com.lyricautopsy.app.lexicon.ReextractionPreviewOutcome
import com.lyricautopsy.app.lexicon.ReextractionPreviewSource
import com.lyricautopsy.app.lexicon.ReextractionSpan
import com.lyricautopsy.app.lexicon.ReextractionUnavailableLanguage
import com.lyricautopsy.app.lexicon.ReextractionUnavailableReason
import com.lyricautopsy.app.lexicon.RecognitionSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Ticket 19 UI contract: read-only preview, explanations and overflow entry. */
@RunWith(AndroidJUnit4::class)
class ReextractionPreviewUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun previewShowsSongVersionLineTimeSpansReadingSourceAndAffectedClip() {
        val source = FakePreviewSource(ReextractionPreviewOutcome.Ready(samplePreview()))
        var backCalls = 0
        composeRule.setContent {
            MaterialTheme {
                ReextractionPreviewScreen(
                    source = source,
                    trackId = 7L,
                    expectedVersionUuid = "version-a",
                    onBack = { backCalls += 1 },
                )
            }
        }

        awaitTag("reextraction_preview_song_title")
        composeRule.onNodeWithTag("reextraction_preview_title").assert(hasText("重新提取词条"))
        composeRule.onNodeWithTag("reextraction_preview_song_title").assert(hasText("夜の空"))
        composeRule.onNodeWithTag("reextraction_preview_version")
            .assert(hasText("原版.lrc", substring = true))
        composeRule.onNodeWithTag("reextraction_preview_readonly_hint")
            .assert(hasText("只读", substring = true))
        composeRule.onNodeWithTag("reextraction_count_additions").assert(hasText("0"))
        composeRule.onNodeWithTag("reextraction_count_replacements").assert(hasText("1"))
        composeRule.onNodeWithTag("reextraction_count_removals").assert(hasText("0"))
        composeRule.onNodeWithTag("reextraction_count_unresolved").assert(hasText("0"))
        composeRule.onNodeWithTag("reextraction_change_0_line_number")
            .assert(hasText("第 2 句"))
        composeRule.onNodeWithTag("reextraction_change_0_time").assert(hasText("00:14"))
        composeRule.onNodeWithTag("reextraction_change_0_kind").assert(hasText("替换位置"))
        composeRule.onNodeWithTag("reextraction_change_0_line")
            .assert(hasText("心臓の音", substring = true))
        composeRule.onNodeWithTag("reextraction_change_0_before")
            .assert(hasText("心", substring = true))
            .assert(hasText("0–1", substring = true))
        composeRule.onNodeWithTag("reextraction_change_0_proposed")
            .assert(hasText("心臓", substring = true))
            .assert(hasText("0–2", substring = true))
        composeRule.onNodeWithTag("reextraction_change_0_meta")
            .assert(hasText("しんぞう", substring = true))
            .assert(hasText("心脏", substring = true))
            .assert(hasText("导入词典", substring = true))
        composeRule.onNodeWithTag("reextraction_affected_clips_summary")
            .assert(hasText("1 个精听片段受影响", substring = true))
        composeRule.onNodeWithTag("reextraction_change_0_clip_9")
            .assert(hasText("心の音", substring = true))
            .assert(hasText("解除旧位置关联", substring = true))
        // Ticket 20: the explicit confirmation shows the number of changes.
        composeRule.onNodeWithTag("reextraction_preview_confirm")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(hasText("确认替换 1 处"))

        composeRule.onNodeWithTag("reextraction_preview_cancel").performClick()
        composeRule.runOnIdle { assertEquals(1, backCalls) }
        composeRule.onNodeWithTag("reextraction_preview_back").performClick()
        composeRule.runOnIdle { assertEquals(2, backCalls) }
        assertEquals(listOf(7L to "version-a"), source.calls)
    }

    @Test
    fun noChangesAndUnavailableLanguageExplainTheReturnPath() {
        val preview = ReextractionPreview(
            trackId = 7L,
            songTitle = "夜の空",
            versionUuid = "version-a",
            versionName = "原版.lrc",
            changes = emptyList(),
            unavailableLanguages = listOf(
                ReextractionUnavailableLanguage(
                    languageTag = "ja",
                    displayName = "日语",
                    reason = ReextractionUnavailableReason.PACK_NOT_INSTALLED,
                    lineCount = 2,
                ),
            ),
        )
        val source = FakePreviewSource(ReextractionPreviewOutcome.Ready(preview))
        composeRule.setContent {
            MaterialTheme {
                ReextractionPreviewScreen(
                    source = source,
                    trackId = 7L,
                    expectedVersionUuid = "version-a",
                    onBack = {},
                )
            }
        }

        awaitTag("reextraction_no_changes")
        composeRule.onNodeWithTag("reextraction_no_changes")
            .assert(hasText("没有新的变化", substring = true))
            .assert(hasText("保持不变", substring = true))
        composeRule.onNodeWithTag("reextraction_unavailable_languages")
            .assert(hasText("语言数据不可用", substring = true))
        composeRule.onNodeWithTag("reextraction_unavailable_ja", useUnmergedTree = true)
            .assert(hasText("未安装", substring = true))
            .assert(hasText("保持原样", substring = true))
        composeRule.onNodeWithTag("reextraction_preview_return_hint")
            .assert(hasText("取消后返回歌曲", substring = true))
        composeRule.onNodeWithTag("reextraction_preview_back").assertIsDisplayed()
        composeRule.onNodeWithTag("reextraction_preview_cancel").assertIsDisplayed()
    }

    @Test
    fun unavailableAndStaleOutcomesAreExplained() {
        val source = FakePreviewSource(
            ReextractionPreviewOutcome.Unavailable("无法读取重新提取预览：本机数据不可用"),
        )
        composeRule.setContent {
            MaterialTheme {
                ReextractionPreviewScreen(
                    source = source,
                    trackId = 7L,
                    expectedVersionUuid = "version-a",
                    onBack = {},
                )
            }
        }

        awaitTag("reextraction_preview_unavailable")
        composeRule.onNodeWithTag("reextraction_preview_unavailable")
            .assert(hasText("无法读取重新提取预览", substring = true))
        composeRule.onNodeWithTag("reextraction_preview_back").assertIsDisplayed()
    }

    @Test
    fun staleVersionWhileOpenIsExplainedAndRemainsReadOnly() {
        val source = FakePreviewSource(ReextractionPreviewOutcome.Ready(samplePreview()))
        composeRule.setContent {
            MaterialTheme {
                ReextractionPreviewScreen(
                    source = source,
                    trackId = 7L,
                    expectedVersionUuid = "version-a",
                    currentActiveVersionUuid = "version-b",
                    onBack = {},
                )
            }
        }

        awaitTag("reextraction_preview_stale_banner")
        composeRule.onNodeWithTag("reextraction_preview_stale_banner")
            .assert(hasText("当前歌词版本已切换", substring = true))
            .assert(hasText("不会修改任何数据", substring = true))
        composeRule.onNodeWithTag("reextraction_preview_confirm").assertIsNotEnabled()
    }

    @Test
    fun confirmAppliesReviewedChangesAndShowsAppliedSummary() {
        val preview = samplePreview()
        val applied = ReextractionApplyOutcome.Applied(
            songCount = 1,
            changeCount = 1,
            newLexemes = 1,
            affectedClipsDetached = 1,
        )
        val source = FakePreviewSource(
            ReextractionPreviewOutcome.Ready(preview),
            applyResults = listOf(applied),
        )
        composeRule.setContent {
            MaterialTheme {
                ReextractionPreviewScreen(
                    source = source,
                    trackId = 7L,
                    expectedVersionUuid = "version-a",
                    onBack = {},
                )
            }
        }

        awaitTag("reextraction_preview_confirm")
        composeRule.onNodeWithTag("reextraction_preview_confirm").performClick()
        awaitTag("reextraction_apply_applied")
        composeRule.onNodeWithTag("reextraction_apply_applied")
            .assert(hasText("已应用 1 处更改", substring = true))
            .assert(hasText("解除 1 个精听片段", substring = true))
        composeRule.runOnIdle {
            assertEquals(1, source.appliedBatches.size)
            assertEquals(listOf(preview), source.appliedBatches.single().songs)
        }
        composeRule.onNodeWithTag("reextraction_preview_confirm").assertDoesNotExist()
    }

    @Test
    fun failedApplyOffersRetryAndStaleApplyRequiresFreshPreview() {
        val preview = samplePreview()
        val source = FakePreviewSource(
            ReextractionPreviewOutcome.Ready(preview),
            applyResults = listOf(
                ReextractionApplyOutcome.Failed("应用重新提取失败，未修改任何内容：注入失败"),
                ReextractionApplyOutcome.Stale("相关导入词典已更新或移除，请重新预览。"),
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                ReextractionPreviewScreen(
                    source = source,
                    trackId = 7L,
                    expectedVersionUuid = "version-a",
                    onBack = {},
                )
            }
        }

        awaitTag("reextraction_preview_confirm")
        composeRule.onNodeWithTag("reextraction_preview_confirm").performClick()
        awaitTag("reextraction_apply_error")
        composeRule.onNodeWithTag("reextraction_apply_error")
            .assert(hasText("未修改任何内容", substring = true))
            .assert(hasText("重试", substring = true))
        composeRule.onNodeWithTag("reextraction_preview_confirm")
            .assertIsEnabled()
            .performClick()
        awaitTag("reextraction_apply_stale")
        composeRule.onNodeWithTag("reextraction_apply_stale")
            .assert(hasText("重新预览", substring = true))
        composeRule.onNodeWithTag("reextraction_preview_confirm").assertIsNotEnabled()
        composeRule.onNodeWithTag("reextraction_apply_refresh").performScrollTo().performClick()
        awaitTag("reextraction_preview_confirm")
        composeRule.onNodeWithTag("reextraction_preview_confirm").assertIsEnabled()
    }

    @Test
    fun songOverflowOffersReextractionPreviewForTheDisplayedActiveVersion() {
        var requestedVersion: String? = "unset"
        val lines = listOf(
            LyricLineEntity(
                lyricLineId = 1L,
                trackId = 7L,
                versionUuid = "version-a",
                lineOrder = 1,
                rawStartTimeMs = 14_000L,
                rawEndTimeMs = 17_000L,
                rawLineNumber = 1,
                rawText = "心臓の音",
                startTimeMs = 14_000L,
                endTimeMs = 17_000L,
                timingSource = LyricTimingSource.DERIVED.storageKey,
                normalizedText = "心臓の音",
                language = "ja",
                inlineTimingMs = null,
                validityState = LyricLineValidityState.VALID.storageKey,
            ),
        )
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(trackId = 7L, title = "夜の空"),
                    lyricLineDataSource = FakeLines(lines),
                    onBack = {},
                    activeVersionUuid = "version-a",
                    onOpenReextractionPreview = { requestedVersion = it },
                )
            }
        }

        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("menu_reextraction_preview")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("menu_reextraction_preview")
            .assertIsDisplayed()
            .assert(hasText("重新提取词条"))
            .performClick()
        composeRule.runOnIdle { assertEquals("version-a", requestedVersion) }
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun samplePreview(): ReextractionPreview = ReextractionPreview(
        trackId = 7L,
        songTitle = "夜の空",
        versionUuid = "version-a",
        versionName = "原版.lrc",
        changes = listOf(
            ReextractionChange(
                kind = ReextractionChangeKind.REPLACEMENT,
                lineId = 2L,
                lineKey = "ja|心臓の音|1",
                lineOrder = 2,
                originalText = "心臓の音",
                startTimeMs = 14_000L,
                endTimeMs = 17_000L,
                language = "ja",
                before = ReextractionSpan(
                    surface = "心",
                    utf16Start = 0,
                    utf16End = 1,
                    normalizedForm = "心",
                    reading = "こころ",
                    meaning = "心；内心",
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
                    source = RecognitionSource.IMPORTED,
                ),
                affectedClips = listOf(
                    ReextractionAffectedClip(
                        clipId = 9L,
                        externalUuid = "clip-9",
                        name = "心の音",
                        occurrenceId = 21L,
                        lineKey = "ja|心臓の音|1",
                        contextText = "心臓の音",
                        selectedText = "心",
                        startMs = 14_000L,
                        endMs = 16_000L,
                    ),
                ),
            ),
        ),
    )

    private class FakePreviewSource(
        private val outcome: ReextractionPreviewOutcome,
        private val applyResults: List<ReextractionApplyOutcome> = emptyList(),
    ) : ReextractionPreviewSource {
        val calls = mutableListOf<Pair<Long, String?>>()
        val appliedBatches = mutableListOf<ReextractionBatchPreview>()
        private var applyIndex = 0

        override suspend fun preview(
            trackId: Long,
            expectedVersionUuid: String?,
        ): ReextractionPreviewOutcome {
            calls += trackId to expectedVersionUuid
            return outcome
        }

        override suspend fun apply(batch: ReextractionBatchPreview): ReextractionApplyOutcome {
            appliedBatches += batch
            val result = applyResults.getOrNull(applyIndex)
                ?: ReextractionApplyOutcome.Unavailable("未配置应用结果")
            applyIndex += 1
            return result
        }
    }

    private class FakeLines(
        private val lines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(lines)

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flowOf(lines).map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }
}
