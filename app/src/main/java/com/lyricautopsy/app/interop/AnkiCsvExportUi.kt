package com.lyricautopsy.app.interop

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SAF hand-off for the T18 interoperability snapshot, following the same
 * pattern as the user-content and Grammar Pack exports: `CreateDocument` for
 * the file, blocking IO on [Dispatchers.IO], no new navigation destination and
 * no database write.
 *
 * The non-backup warning and the column mapping are behind a "说明" toggle so
 * the fixed export area stays one row high (lexeme cards and Grammar Pack
 * state must remain visible), but both are part of the screen rather than only
 * the docs. An interop snapshot must never be mistaken for T16's complete
 * migration package.
 */
@Composable
fun AnkiCsvExportControls(
    source: AnkiCsvExportSource?,
    sink: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var showInfo by remember { mutableStateOf(false) }
    var showMapping by remember { mutableStateOf(false) }
    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(ANKI_CSV_MIME_TYPE),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val currentSource = source ?: return@rememberLauncherForActivityResult
        scope.launch {
            status = runCatching {
                val csv = buildAnkiCsv(currentSource)
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri)
                        ?: error("无法写入所选文件")
                    stream.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
                }
                "已导出 Anki/CSV 互操作快照（不是完整备份）"
            }.getOrElse { "导出失败：${it.message ?: "无法生成文件"}" }
        }
    }

    fun beginExport() {
        val currentSource = source ?: return
        if (sink != null) {
            // Same builder as the SAF branch; tests capture the exact file text.
            scope.launch {
                status = runCatching {
                    val csv = buildAnkiCsv(currentSource)
                    sink(csv)
                    "已导出 Anki/CSV 互操作快照（不是完整备份）"
                }.getOrElse { "导出失败：${it.message ?: "无法生成文件"}" }
            }
        } else {
            createDocument.launch(ANKI_CSV_FILE_NAME)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(
                onClick = { beginExport() },
                enabled = source != null,
                modifier = Modifier.testTag("export_anki_csv"),
            ) {
                Text(if (source != null) "导出 Anki/CSV（非完整备份）" else "互操作导出不可用")
            }
            TextButton(
                onClick = { showInfo = !showInfo },
                modifier = Modifier.testTag("anki_csv_toggle_info"),
            ) {
                Text(if (showInfo) "收起说明" else "说明")
            }
        }
        status?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("anki_csv_export_status"),
            )
        }
        if (showInfo) {
            Text(
                text = ANKI_CSV_NOT_BACKUP_NOTICE,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("anki_csv_not_backup_notice"),
            )
            Text(
                text = ANKI_CSV_IMPORT_HINT,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("anki_csv_import_hint"),
            )
            TextButton(
                onClick = { showMapping = !showMapping },
                modifier = Modifier.testTag("anki_csv_toggle_mapping"),
            ) {
                Text(if (showMapping) "隐藏字段映射" else "查看字段映射")
            }
            if (showMapping) {
                Text(
                    text = fieldMappingDocument(),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .heightIn(max = 180.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("anki_csv_field_mapping"),
                )
            }
        }
    }
}

/** Single build path for both export branches, always off the main thread. */
private suspend fun buildAnkiCsv(source: AnkiCsvExportSource): String =
    withContext(Dispatchers.Default) { exportAnkiCsv(source) }
