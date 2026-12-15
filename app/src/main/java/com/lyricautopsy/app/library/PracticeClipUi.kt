package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.PracticeClipEntity
import java.util.UUID

/**
 * Ticket 09: a free range gets a line number plus a per-line sequence; a
 * full-line selection gets the original line, and a text/occurrence selection
 * gets the sung text. The learner can always edit this suggestion.
 */
internal fun suggestPracticeClipName(
    line: LyricLineEntity,
    startMs: Long,
    endMs: Long,
    selectedText: String?,
    sequence: Int,
): String {
    val selected = selectedText?.trim().orEmpty()
    if (selected.isNotEmpty()) return selected
    val timing = LyricTimingLayers.from(line).normalized
    val coversLine = kotlin.math.abs(startMs - timing.startTimeMs) <= 1L &&
        kotlin.math.abs(endMs - timing.endTimeMs) <= 1L
    return if (coversLine && line.normalizedText.isNotBlank()) {
        line.normalizedText
    } else {
        "第 ${line.lineOrder} 句 · 片段 $sequence"
    }
}

/** Builds one durable clip row; the audio file is never copied. */
internal fun buildPracticeClip(
    line: LyricLineEntity,
    name: String,
    startMs: Long,
    endMs: Long,
    source: String,
    estimated: Boolean = false,
    occurrenceId: Long? = null,
    utf16Start: Int? = null,
    utf16End: Int? = null,
    selectedText: String? = null,
    createdAt: Long = System.currentTimeMillis(),
): PracticeClipEntity = PracticeClipEntity(
    externalUuid = UUID.randomUUID().toString(),
    trackId = line.trackId,
    sourceVersionUuid = line.versionUuid.takeIf(String::isNotBlank),
    lyricLineId = line.lyricLineId,
    lineKey = line.lineKey,
    lineOrder = line.lineOrder,
    contextText = line.normalizedText,
    occurrenceId = occurrenceId,
    utf16Start = utf16Start,
    utf16End = utf16End,
    selectedText = selectedText,
    name = name,
    startMs = startMs,
    endMs = endMs,
    source = source,
    estimated = estimated,
    // createdAt plus the immutable row id is the persisted creation order;
    // the suggested sequence is only a naming hint at save time.
    createdAt = createdAt,
)

internal fun formatPracticeClipDuration(durationMs: Long): String {
    val safe = durationMs.coerceAtLeast(0L)
    return "${safe / 1_000L}.${(safe % 1_000L).toString().padStart(3, '0')}s"
}

/** Naming sheet: shows the exact range and lets the learner replace the hint. */
@Composable
internal fun PracticeClipSaveDialog(
    rangeLabel: String,
    initialName: String,
    tagPrefix: String = "",
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    fun tag(suffix: String) = if (tagPrefix.isEmpty()) suffix else "${tagPrefix}_$suffix"
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.testTag(tag("practice_save_dialog")),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("保存练习片段", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = rangeLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag(tag("practice_save_range")),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("片段名称") },
                    modifier = Modifier.fillMaxWidth().testTag(tag("practice_save_name")),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag(tag("practice_save_cancel")),
                    ) { Text("取消") }
                    FilledTonalButton(
                        onClick = { onConfirm(name) },
                        enabled = name.isNotBlank(),
                        modifier = Modifier.testTag(tag("practice_save_confirm")),
                    ) { Text("保存") }
                }
            }
        }
    }
}

/**
 * Ticket 10: a rename sheet edits only the clip's name. The caller writes the
 * new name through the DAO; cancelling leaves the row untouched.
 */
@Composable
internal fun PracticeClipRenameDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable(initialName) { mutableStateOf(initialName) }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.testTag("practice_clip_rename_dialog"),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("重命名练习片段", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("片段名称") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("practice_clip_rename_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("practice_clip_rename_cancel"),
                    ) { Text("取消") }
                    FilledTonalButton(
                        onClick = { onConfirm(name) },
                        enabled = name.isNotBlank(),
                        modifier = Modifier.testTag("practice_clip_rename_confirm"),
                    ) { Text("确定") }
                }
            }
        }
    }
}

/**
 * The storyboard's 练习片段 screen, scoped to the current song.
 *
 * Ticket 10: browsing and management do not depend on playable audio. The
 * caller supplies an explanation for a missing/shorter recording and a relink
 * action; each row can be renamed or removed without touching the song.
 */
@Composable
internal fun PracticeClipListDialog(
    title: String,
    clips: List<PracticeClipEntity>,
    onDismiss: () -> Unit,
    onAudition: (PracticeClipEntity) -> Unit,
    onReopen: (PracticeClipEntity) -> Unit,
    audioUnavailableReason: String? = null,
    relinkFeedback: String? = null,
    onRelinkAudio: (() -> Unit)? = null,
    clipIssue: (PracticeClipEntity) -> String? = { null },
    onRename: (PracticeClipEntity, String) -> Unit = { _, _ -> },
    onDelete: (PracticeClipEntity) -> Unit = {},
) {
    var renamingClip by remember { mutableStateOf<PracticeClipEntity?>(null) }
    var menuClipId by remember { mutableStateOf<Long?>(null) }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth().testTag("practice_clips_screen"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("practice_clips_back"),
                    ) { Text("回到精听") }
                }
                Text(
                    text = "共 ${clips.size} 个练习片段",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "最近保存的片段排在前面 · 原句时间不变",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (audioUnavailableReason != null) {
                    Text(
                        text = audioUnavailableReason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .testTag("practice_clips_audio_unavailable")
                            .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
                    )
                }
                if (onRelinkAudio != null) {
                    TextButton(
                        onClick = onRelinkAudio,
                        modifier = Modifier.testTag("practice_clips_relink"),
                    ) { Text("重新关联音频") }
                }
                if (relinkFeedback != null) {
                    Text(
                        text = relinkFeedback,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .testTag("practice_clips_relink_feedback")
                            .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
                    )
                }
                if (clips.isEmpty()) {
                    Text(
                        text = "还没有片段。选好一段，点「保存」即可在这里复练。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                clips.forEach { clip ->
                    val issue = clipIssue(clip)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { if (issue == null) onAudition(clip) },
                                    modifier = Modifier
                                        .heightIn(min = 40.dp)
                                        .testTag("practice_clip_audition_${clip.id}")
                                        .semantics {
                                            contentDescription = "试听 ${clip.name}"
                                        },
                                ) { Text("▶") }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = clip.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.testTag("practice_clip_name"),
                                    )
                                    Text(
                                        text = "${clip.source} · 第 ${clip.lineOrder} 句 · " +
                                            formatPracticeClipDuration(clip.endMs - clip.startMs) +
                                            if (clip.estimated) " · 估算" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("practice_clip_source_${clip.id}"),
                                    )
                                }
                                TextButton(
                                    onClick = { menuClipId = clip.id },
                                    modifier = Modifier.testTag("practice_clip_manage_${clip.id}"),
                                ) { Text("管理") }
                                DropdownMenu(
                                    expanded = menuClipId == clip.id,
                                    onDismissRequest = { menuClipId = null },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("重命名") },
                                        onClick = {
                                            menuClipId = null
                                            renamingClip = clip
                                        },
                                        modifier = Modifier.testTag("practice_clip_rename_${clip.id}"),
                                    )
                                    DropdownMenuItem(
                                        onClick = {
                                            menuClipId = null
                                            onDelete(clip)
                                        },
                                        text = { Text("删除") },
                                        modifier = Modifier.testTag("practice_clip_delete_${clip.id}"),
                                    )
                                }
                            }
                            Text(
                                text = clip.contextText,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${formatEditorTime(clip.startMs)} – " +
                                        formatEditorTime(clip.endMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = { onReopen(clip) },
                                    modifier = Modifier.testTag("practice_clip_reopen_${clip.id}"),
                                ) { Text("练这一段") }
                            }
                            if (clipIssue(clip) != null) {
                                Text(
                                    text = clipIssue(clip)!!,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.testTag("practice_clip_out_of_bounds_${clip.id}"),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    renamingClip?.let { clip ->
        PracticeClipRenameDialog(
            initialName = clip.name,
            onDismiss = { renamingClip = null },
            onConfirm = { newName ->
                renamingClip = null
                if (newName.isNotBlank()) onRename(clip, newName.trim())
            },
        )
    }
}
