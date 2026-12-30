package com.lyricautopsy.app.migration

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale
private const val MIGRATION_EXPORT_MIME = "application/octet-stream"

/**
 * T16.9's entry point, hosted on the main screen rather than behind a new
 * primary destination (the prototype puts migration in settings).
 *
 * Nothing queries Room here: the controller owns the export job and exposes a
 * StateFlow. The SAF document is opened only after the preview was shown and
 * the learner confirmed, so a large preview never creates a half-written file.
 */
@Composable
fun MigrationExportControls(
    controller: MigrationExportUiController?,
    modifier: Modifier = Modifier,
    /** Test/preview seam: hands over a destination instead of launching SAF. */
    onRequestDestination: (
        (
            policy: MigrationMediaPolicy,
            includeDictionaries: Boolean,
            handOff: (MigrationExportDestination) -> Unit,
        ) -> Unit
    )? = null,
    /** Ticket 28 test seam carrying the pronunciation inclusion options. */
    onRequestDestinationWithOptions: (
        (
            policy: MigrationMediaPolicy,
            includeDictionaries: Boolean,
            pronunciationOptions: MigrationPronunciationExportOptions,
            handOff: (MigrationExportDestination) -> Unit,
        ) -> Unit
    )? = null,
) {
    if (controller == null) {
        Text(
            text = "完整本地备份不可用：本机数据层未就绪",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.testTag("migration_export_unavailable"),
        )
        return
    }

    val state by controller.state.collectAsState(initial = MigrationExportUiState())
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    var policy by rememberSaveable { mutableStateOf(MigrationMediaPolicy.METADATA_ONLY) }
    var includeDictionaries by rememberSaveable { mutableStateOf(true) }
    var includePersonalMedia by rememberSaveable { mutableStateOf(true) }
    var includePackMedia by rememberSaveable { mutableStateOf(false) }
    val pronunciationOptions = MigrationPronunciationExportOptions(
        includePersonalMediaBytes = includePersonalMedia,
        includePackMediaBytes = includePackMedia,
    )
    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(MIGRATION_EXPORT_MIME),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        controller.start(
            policy,
            SafMigrationExportDestination(context, uri),
            includeDictionaries,
            pronunciationOptions,
        )
    }

    val running = when (state.phase) {
        MigrationExportPhase.PREPARING,
        MigrationExportPhase.WRITING,
        MigrationExportPhase.VERIFYING,
        MigrationExportPhase.PUBLISHING,
        MigrationExportPhase.CANCELLING,
        -> true
        else -> false
    }

    fun beginExport() {
        when {
            onRequestDestinationWithOptions != null -> {
                onRequestDestinationWithOptions(policy, includeDictionaries, pronunciationOptions) { destination ->
                    controller.start(policy, destination, includeDictionaries, pronunciationOptions)
                }
            }
            onRequestDestination != null -> {
                onRequestDestination(policy, includeDictionaries) { destination ->
                    controller.start(policy, destination, includeDictionaries)
                }
            }
            else -> {
                createDocument.launch(
                    if (policy == MigrationMediaPolicy.WITH_AUDIO ||
                        includePersonalMedia || includePackMedia
                    ) {
                        "lyricautopsy-backup-with-audio.zip"
                    } else {
                        "lyricautopsy-backup.json"
                    },
                )
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag("migration_export_toggle"),
        ) {
            Text(if (expanded) "收起完整备份" else "导出完整备份")
        }
        if (!expanded) return@Column

        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = policy == MigrationMediaPolicy.METADATA_ONLY,
                onClick = { policy = MigrationMediaPolicy.METADATA_ONLY },
                modifier = Modifier.testTag("migration_export_policy_meta"),
            )
            Text("歌曲、歌词、词条与复习记录（不含音频）")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = policy == MigrationMediaPolicy.WITH_AUDIO,
                onClick = { policy = MigrationMediaPolicy.WITH_AUDIO },
                modifier = Modifier.testTag("migration_export_policy_audio"),
            )
            Text("连同音频文件")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = includeDictionaries,
                onCheckedChange = { includeDictionaries = it },
                modifier = Modifier.testTag("migration_export_include_dictionaries"),
            )
            Text("包含导入词典")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = includePersonalMedia,
                onCheckedChange = { includePersonalMedia = it },
                modifier = Modifier.testTag("migration_export_include_personal_media"),
            )
            Text("包含个人发音文件（共享文件只打包一次）")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = includePackMedia,
                onCheckedChange = { includePackMedia = it },
                modifier = Modifier.testTag("migration_export_include_pack_media"),
            )
            Text("包含已安装发音包音频（体积较大，需自行选择）")
        }
        Text(
            text = "默认只导出个人录音与发音偏好；不复制内置资源，已安装发音包音频需单独勾选。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("migration_export_pronunciation_note"),
        )
        Text(
            text = if (includeDictionaries) {
                "默认包含已导入的参考词典（全部词条与有序释义），换机后可直接查询、更新或移除。"
            } else {
                "不包含已导入的参考词典，可减小备份体积；歌曲、歌词版本、练习片段、" +
                    "学习进度、个人纠正（含读音）、笔记、标签、分组与未匹配成员、" +
                    "学习范围与学习偏好都会保留，换机后需要重新导入词典。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("migration_export_include_dictionaries_note"),
        )
        Row {
            TextButton(
                onClick = { controller.prepare(policy, includeDictionaries, pronunciationOptions) },
                enabled = !running,
                modifier = Modifier.testTag("migration_export_preview"),
            ) {
                Text("预览导出内容")
            }
            TextButton(
                onClick = { beginExport() },
                enabled = state.preview != null && !running,
                modifier = Modifier.testTag("migration_export_start"),
            ) {
                Text("选择文件并导出")
            }
            if (running) {
                TextButton(
                    onClick = { controller.cancel() },
                    modifier = Modifier.testTag("migration_export_cancel"),
                ) {
                    Text("取消导出")
                }
            }
            if (state.canRetry) {
                TextButton(
                    onClick = { controller.retry() },
                    modifier = Modifier.testTag("migration_export_retry"),
                ) {
                    Text("重试")
                }
            }
        }

        state.preview?.let { preview ->
            Text(
                text = "歌曲 ${preview.summary.tracks} 首",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_export_song_count"),
            )
            Text(
                text = "词条 ${preview.summary.lexemes} 个",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_export_lexeme_count"),
            )
            Text(
                text = "复习记录 ${preview.summary.reviewEvents} 条",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_export_event_count"),
            )
            Text(
                text = "音频 ${preview.summary.audioFiles} 个",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_export_audio_count"),
            )
            Text(
                text = preview.audioEstimate.learnerDescription(),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_export_estimate"),
            )
            Text(
                text = preview.pronunciationEstimate.describe(),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_export_pronunciation_estimate"),
            )
            if (preview.policy == MigrationMediaPolicy.METADATA_ONLY) {
                Text(
                    text = "此备份文件未加密，可直接查看内容。请妥善保存。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("migration_export_plaintext_notice"),
                )
            }
        }

        state.progress?.let { progress ->
            Text(
                text = progress.label,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("migration_export_progress")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .height(4.dp),
            )
        }
        state.failure?.let { failure ->
            Text(
                text = "导出失败：$failure",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .testTag("migration_export_failure")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (state.phase == MigrationExportPhase.CANCELLED) {
            Text(
                text = "导出已取消，未留下不完整的备份文件。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("migration_export_cancelled")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (state.phase == MigrationExportPhase.SUCCEEDED) {
            Text(
                text = "已导出完整迁移包；请先校验文件再用于换机导入。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("migration_export_success")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

private fun MigrationAudioEstimate.learnerDescription(): String {
    if (!copiesAudio) {
        return "导入后需要为歌曲重新选择本机音频文件。"
    }

    val megabytes = totalBytes.toDouble() / (1024.0 * 1024.0)
    return buildString {
        append("音频文件预计占用约 ")
        append(String.format(Locale.ROOT, "%.2f MB", megabytes))
        append("。")
        if (unknownSizeCount > 0) {
            append("部分音频文件大小无法读取，实际体积可能更多。")
        }
    }
}
