package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineEntity

/**
 * Ticket 14 / storyboard `external()`: scope selection, repeated-context target
 * chips, a read-only prompt preview and the two explicit copy buttons.
 *
 * The dialog is an overlay over the song detail; it never writes library data.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExternalAnnotationDialog(
    track: TrackDetailIdentity,
    lines: List<LyricLineEntity>,
    lexemes: List<LineLexeme>,
    clipboard: ExternalPromptClipboard? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val fallbackClipboard = remember(context) { AndroidExternalPromptClipboard(context) }
    val sink = clipboard ?: fallbackClipboard

    var scope by remember { mutableStateOf(ExternalAnnotationScope.ALL) }
    val targets = remember(lines, lexemes) { buildExternalAnnotationTargets(lines, lexemes) }
    // No key: a later occurrence emission must not clear the learner's chips.
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    val selectedTargets = remember(targets, selectedIds) {
        targets.filter { it.stableId in selectedIds }
    }
    val song = remember(track) {
        ExternalAnnotationSong(
            title = track.displayTitle,
            artist = SongDisplayName.artistOrNull(track.artist),
            durationMs = track.trackDurationMs?.takeIf { it > 0L },
        )
    }
    val canCopy = scope == ExternalAnnotationScope.ALL || selectedTargets.isNotEmpty()
    val preview = if (scope == ExternalAnnotationScope.TARGETED && selectedTargets.isEmpty()) {
        "请先选择至少一个目标词条。"
    } else {
        buildExternalAnnotationPrompt(
            scope = scope,
            song = song,
            lines = lines,
            targets = selectedTargets,
            includeLyrics = true,
        )
    }

    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().testTag("external_annotation_dialog")) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "外部标注 · 准备提示词",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("external_annotation_close"),
                    ) { Text("关闭") }
                }
                Text(
                    text = "复制后自行交给外部工具；应用不联网、不上传音频，文件仅在本地读取。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text("范围", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = scope == ExternalAnnotationScope.ALL,
                        onClick = { scope = ExternalAnnotationScope.ALL },
                        label = { Text("全部词条") },
                        modifier = Modifier.testTag("external_scope_all"),
                    )
                    FilterChip(
                        selected = scope == ExternalAnnotationScope.TARGETED,
                        onClick = { scope = ExternalAnnotationScope.TARGETED },
                        label = { Text("指定词条") },
                        modifier = Modifier.testTag("external_scope_targeted"),
                    )
                }
                if (scope == ExternalAnnotationScope.TARGETED) {
                    Text(
                        text = if (selectedTargets.isEmpty()) {
                            "至少选择一个词条。重复出现按所在句与本句序号区分。"
                        } else {
                            "已选 ${selectedTargets.size} 项 · 保留原句词形和大小写"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        targets.forEach { target ->
                            FilterChip(
                                selected = target.stableId in selectedIds,
                                onClick = {
                                    selectedIds = if (target.stableId in selectedIds) {
                                        selectedIds - target.stableId
                                    } else {
                                        selectedIds + target.stableId
                                    }
                                },
                                label = { Text(target.chipLabel) },
                                modifier = Modifier.testTag("external_target_${target.stableId}"),
                            )
                        }
                    }
                }
                Text(
                    text = "提示词预览（只读）",
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("external_prompt_preview"),
                )
                Text(
                    text = "预览含歌词；「仅复制提示词」不含歌词，「连同歌词复制」包含编号原句。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("external_copy_scope_note"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            sink.copyPrompt(
                                buildExternalAnnotationPrompt(
                                    scope = scope,
                                    song = song,
                                    lines = lines,
                                    targets = selectedTargets,
                                    includeLyrics = false,
                                ),
                            )
                        },
                        enabled = canCopy,
                        modifier = Modifier.testTag("external_copy_prompt"),
                    ) { Text("仅复制提示词") }
                    Button(
                        onClick = {
                            sink.copyPrompt(
                                buildExternalAnnotationPrompt(
                                    scope = scope,
                                    song = song,
                                    lines = lines,
                                    targets = selectedTargets,
                                    includeLyrics = true,
                                ),
                            )
                        },
                        enabled = canCopy,
                        modifier = Modifier.testTag("external_copy_with_lyrics"),
                    ) { Text("连同歌词复制") }
                }
            }
        }
    }
}
