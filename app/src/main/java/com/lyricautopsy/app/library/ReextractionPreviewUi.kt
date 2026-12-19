package com.lyricautopsy.app.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.lexicon.ReextractionChange
import com.lyricautopsy.app.lexicon.ReextractionChangeKind
import com.lyricautopsy.app.lexicon.ReextractionPreview
import com.lyricautopsy.app.lexicon.ReextractionPreviewOutcome
import com.lyricautopsy.app.lexicon.ReextractionPreviewSource
import com.lyricautopsy.app.lexicon.ReextractionSpan

/** mm:ss clock used by the preview's line timestamps, matching the storyboard. */
fun formatReextractionClock(timeMs: Long): String {
    val totalSeconds = timeMs.coerceAtLeast(0L) / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
}

/**
 * Ticket 19 · S5.07 · Stories 23, 34, 45 · T09 · Database §5.
 *
 * Read-only comparison of the Song's active Lyric version. It lists proposed
 * additions, replacements, removals, unresolved overlaps and affected clips
 * without writing anything; the confirmation path belongs to Ticket 20.
 */
@Composable
fun ReextractionPreviewScreen(
    source: ReextractionPreviewSource,
    trackId: Long,
    expectedVersionUuid: String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    currentActiveVersionUuid: String? = null,
) {
    var outcome by remember(trackId, expectedVersionUuid) {
        mutableStateOf<ReextractionPreviewOutcome?>(null)
    }
    LaunchedEffect(source, trackId, expectedVersionUuid) {
        outcome = null
        outcome = runCatching { source.preview(trackId, expectedVersionUuid) }
            .getOrElse { error ->
                ReextractionPreviewOutcome.Unavailable(
                    "无法读取重新提取预览：${error.message ?: "本机数据不可用"}",
                )
            }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("reextraction_preview_screen"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TextButton(
                onClick = onBack,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("reextraction_preview_back"),
            ) {
                Text("返回歌曲")
            }
            Text(
                text = "重新提取词条",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .weight(1f)
                    .testTag("reextraction_preview_title")
                    .semantics { heading() },
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("reextraction_preview_body"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "仅当前歌词版本 · 只读对比；取消不会修改歌词位置、片段或学习记录。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reextraction_preview_readonly_hint"),
            )
            when (val state = outcome) {
                null -> Text(
                    text = "正在读取当前歌词版本…",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("reextraction_preview_loading"),
                )
                is ReextractionPreviewOutcome.Unavailable -> PreviewMessageCard(
                    message = state.message,
                    tag = "reextraction_preview_unavailable",
                )
                is ReextractionPreviewOutcome.Stale -> PreviewMessageCard(
                    message = state.message,
                    tag = "reextraction_preview_stale",
                )
                is ReextractionPreviewOutcome.Ready -> PreviewContent(
                    preview = state.preview,
                    staleNotice = if (
                        !currentActiveVersionUuid.isNullOrBlank() &&
                        currentActiveVersionUuid != state.preview.versionUuid
                    ) {
                        "当前歌词版本已切换，此预览已失效，不会修改任何数据。请返回歌曲后重新打开。"
                    } else {
                        null
                    },
                )
            }
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("reextraction_preview_cancel"),
            ) {
                Text("取消")
            }
            Text(
                text = "取消后返回歌曲；本页只读，不会应用任何更改，确认操作将在后续步骤提供。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reextraction_preview_return_hint"),
            )
        }
    }
}

@Composable
private fun PreviewMessageCard(
    message: String,
    tag: String,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag(tag),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun PreviewContent(
    preview: ReextractionPreview,
    staleNotice: String?,
) {
    if (staleNotice != null) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("reextraction_preview_stale_banner"),
        ) {
            Text(
                text = staleNotice,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(16.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
    Text(
        text = preview.songTitle,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("reextraction_preview_song_title")
            .semantics { heading() },
    )
    Text(
        text = "歌词版本：${preview.versionName}",
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("reextraction_preview_version"),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PreviewCount(
            label = "新增位置",
            count = preview.additions.size,
            tag = "reextraction_count_additions",
            modifier = Modifier.weight(1f),
        )
        PreviewCount(
            label = "替换位置",
            count = preview.replacements.size,
            tag = "reextraction_count_replacements",
            modifier = Modifier.weight(1f),
        )
        PreviewCount(
            label = "移除位置",
            count = preview.removals.size,
            tag = "reextraction_count_removals",
            modifier = Modifier.weight(1f),
        )
        PreviewCount(
            label = "未解决重叠",
            count = preview.unresolved.size,
            tag = "reextraction_count_unresolved",
            modifier = Modifier.weight(1f),
        )
    }
    if (preview.unavailableLanguages.isNotEmpty()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("reextraction_unavailable_languages"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "部分语言数据不可用，相关行保持原样",
                    style = MaterialTheme.typography.titleMedium,
                )
                preview.unavailableLanguages.forEach { language ->
                    Text(
                        text = language.explanation,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.testTag(
                            "reextraction_unavailable_${language.languageTag ?: "unknown"}",
                        ),
                    )
                }
            }
        }
    }
    if (!preview.hasApplicableChanges) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("reextraction_no_changes"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "没有新的变化",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "原位置、练习片段、笔记与复习记录保持不变。可直接返回歌曲。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    val affectedClips = preview.affectedClips
    if (affectedClips.isNotEmpty()) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("reextraction_affected_clips_summary"),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "${affectedClips.size} 个精听片段受影响",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "仅预览，不会修改；确认后也只解除旧位置关联，保留原文、时间和录音。" +
                        "原词条的笔记与复习记录留在原词条上。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
    preview.changes.forEachIndexed { index, change ->
        PreviewChangeCard(change = change, index = index)
    }
}

@Composable
private fun PreviewCount(
    label: String,
    count: Int,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Card(modifier = modifier) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag(tag),
            )
        }
    }
}

@Composable
private fun PreviewChangeCard(
    change: ReextractionChange,
    index: Int,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("reextraction_change_$index"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "第 ${change.lineOrder} 句",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.testTag("reextraction_change_${index}_line_number"),
                )
                Text(
                    text = formatReextractionClock(change.startTimeMs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("reextraction_change_${index}_time"),
                )
            }
            Text(
                text = change.kind.label,
                style = MaterialTheme.typography.labelLarge,
                color = when (change.kind) {
                    ReextractionChangeKind.UNRESOLVED_OVERLAP -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.testTag("reextraction_change_${index}_kind"),
            )
            Text(
                text = "原句：${change.originalText}",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("reextraction_change_${index}_line"),
            )
            Text(
                text = "当前：${change.before?.let(::spanLabel) ?: "无"}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("reextraction_change_${index}_before"),
            )
            Text(
                text = "确认后：${change.proposed?.let(::spanLabel) ?: "无"}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("reextraction_change_${index}_proposed"),
            )
            change.proposed?.let { proposed ->
                val meta = buildList {
                    proposed.reading?.let { add(it) }
                    proposed.ipa?.takeIf { proposed.reading == null }?.let { add(it) }
                    proposed.meaning?.let { add(it) }
                    proposed.source?.let { add(it.label) }
                }.joinToString(" · ")
                Text(
                    text = meta.ifEmpty { "—" },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("reextraction_change_${index}_meta"),
                )
            }
            change.before?.let { before ->
                val beforeReading = before.reading ?: before.ipa
                if (beforeReading != null) {
                    Text(
                        text = "当前读音：$beforeReading",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("reextraction_change_${index}_before_reading"),
                    )
                }
            }
            change.note?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("reextraction_change_${index}_note"),
                )
            }
            change.affectedClips.forEach { clip ->
                Text(
                    text = "片段「${clip.name}」 " +
                        "${formatReextractionClock(clip.startMs)}–${formatReextractionClock(clip.endMs)}" +
                        " · 解除旧位置关联，保留原文、时间和录音",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(
                        "reextraction_change_${index}_clip_${clip.clipId}",
                    ),
                )
            }
        }
    }
}

private fun spanLabel(span: ReextractionSpan): String =
    "${span.surface}（位置 ${span.rangeLabel}，词条 ${span.normalizedForm}）"
