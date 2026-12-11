package com.lyricautopsy.app.migration

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.InputStream

/** SAF OpenDocument for a local migration package; no cloud provider is contacted. */
class OpenMigrationPackageDocument : ActivityResultContract<Unit, String?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    override fun parseResult(resultCode: Int, intent: Intent?): String? {
        if (resultCode != Activity.RESULT_OK) return null
        return intent?.data?.toString()
    }
}

/**
 * T17 entry point, hosted next to the export controls in the same data-tools
 * area: no new primary destination and no Room query in this composable.
 *
 * The document is only opened to build a preview; the controller discards it
 * on cancel without ever calling the write service. Merge and replace are two
 * separate buttons and are disabled while conflicts are blocking.
 */
@Composable
fun MigrationImportControls(
    controller: MigrationImportUiController?,
    modifier: Modifier = Modifier,
    /** Test seam: hands over a reopenable stream instead of launching SAF. */
    onRequestDocument: (((() -> InputStream) -> Unit) -> Unit)? = null,
) {
    if (controller == null) {
        Text(
            text = "迁移包导入不可用：本机数据层未就绪",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.testTag("migration_import_unavailable"),
        )
        return
    }

    val state by controller.state.collectAsState(initial = MigrationImportUiState())
    val context = LocalContext.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val openDocument = rememberLauncherForActivityResult(OpenMigrationPackageDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        controller.prepare { context.contentResolver.openInputStream(Uri.parse(uri))!! }
    }

    fun chooseDocument() {
        if (onRequestDocument != null) {
            onRequestDocument { stream -> controller.prepare(stream) }
        } else {
            openDocument.launch(Unit)
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.testTag("migration_import_toggle"),
        ) {
            Text(if (expanded) "收起迁移包导入" else "从本地迁移包导入")
        }
        if (!expanded) return@Column

        TextButton(
            onClick = ::chooseDocument,
            enabled = state.phase != MigrationImportPhase.PREPARING &&
                state.phase != MigrationImportPhase.WRITING,
            modifier = Modifier.testTag("migration_import_choose"),
        ) { Text("选择迁移包并预览") }

        state.preview?.let { preview ->
            Text(
                text = "导出版本 ${preview.appVersionName} · schema ${preview.schemaVersion}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_import_version"),
            )
            Text(
                text = preview.countsLabel(),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("migration_import_counts"),
            )
            Text(
                text = "校验通过 ${preview.verifiedSections.size} 个数据段；" +
                    "已核对 ${preview.verifiedAudioEntries.size} 个音频条目",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("migration_import_verified"),
            )
            preview.conflicts.forEach { conflict ->
                Text(
                    text = "${conflict.kind.name}：${conflict.detail}" +
                        if (conflict.blocking) "（必须先处理冲突）" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (conflict.blocking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .testTag("migration_import_conflict_${conflict.kind.name}"),
                )
            }
            preview.audio.forEach { audio ->
                val label = if (audio.state == MigrationAudioImportState.PACKED) {
                    "音频已打包：${audio.entryName}"
                } else {
                    "需要重新关联音频：${audio.trackUuid}（${audio.reason.orEmpty()}）"
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag(
                        if (audio.state == MigrationAudioImportState.PACKED) {
                            "migration_import_packed_${audio.trackUuid}"
                        } else {
                            "migration_import_relink_${audio.trackUuid}"
                        },
                    ),
                )
            }

            Row {
                Button(
                    onClick = { controller.confirm(MigrationImportMode.MERGE) },
                    enabled = !preview.isBlocked && state.phase == MigrationImportPhase.READY,
                    modifier = Modifier.testTag("migration_import_merge"),
                ) { Text("合并导入") }
                Button(
                    onClick = { controller.confirm(MigrationImportMode.REPLACE) },
                    enabled = !preview.isBlocked && state.phase == MigrationImportPhase.READY,
                    modifier = Modifier.padding(start = 8.dp).testTag("migration_import_replace"),
                ) { Text("替换导入") }
                TextButton(
                    onClick = { controller.cancel() },
                    modifier = Modifier.testTag("migration_import_cancel"),
                ) { Text("取消") }
            }
            if (preview.isBlocked) {
                Text(
                    text = "包内冲突无法自动合并；请取消导入并重新整理备份。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier
                        .testTag("migration_import_blocked")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        if (state.failure != null) {
            Text(
                text = "导入失败：${state.failure}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .testTag("migration_import_failure")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (state.canRetry) {
            TextButton(
                onClick = { controller.retry() },
                modifier = Modifier.testTag("migration_import_retry"),
            ) { Text("重试导入") }
        }
        if (state.phase == MigrationImportPhase.CANCELLED) {
            Text(
                text = "已取消导入，本机数据未发生变化。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("migration_import_cancelled")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        state.result?.let { result ->
            Text(
                text = "${result.mode.label}完成：新增歌曲 ${result.insertedTracks} 首，" +
                    "保留 ${result.keptTracks} 首；需要重新关联 ${result.relinkTracks} 首。",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .testTag("migration_import_success")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
