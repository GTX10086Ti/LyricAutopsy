package com.lyricautopsy.app.lyricimport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.ui.StudySectionCard
import com.lyricautopsy.app.ui.TertiaryStudyButton

/**
 * Preview-only LRC section. Rows are plain formatted strings supplied by the
 * host screen; nothing here reads or writes a repository.
 */
@Composable
fun LrcImportSection(
    audioSelected: Boolean,
    fileName: String?,
    previewRows: List<String>,
    errorMessage: String?,
    onReselectLyrics: () -> Unit = {},
    interactionEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "LRC 歌词",
            style = MaterialTheme.typography.titleMedium,
        )
        when {
            errorMessage != null -> StudySectionCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LrcFileHeader(fileName)
                    Text(
                        text = "解析失败：$errorMessage",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("lrc_parse_error"),
                    )
                    Text(
                        text = "请重新选择 LRC 文件；失败不会写入任何数据。",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TertiaryStudyButton(
                        onClick = onReselectLyrics,
                        enabled = interactionEnabled,
                        modifier = Modifier.fillMaxWidth().testTag("reselect_lrc_file"),
                    ) { Text("重新选择 LRC") }
                }
            }

            previewRows.isNotEmpty() -> StudySectionCard {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LrcFileHeader(fileName)
                    Text(
                        text = "解析预览 · ${previewRows.size} 行 · 仅预览，不会写入数据库",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Column(
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        previewRows.forEach { row ->
                            Text(
                                text = row,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("lrc_preview_line"),
                            )
                        }
                    }
                }
            }

            audioSelected -> Text(
                text = "尚未选择 LRC 文件。点击「下一步：选择 LRC」后在这里预览解析结果。",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("lrc_import_hint"),
            )
        }
    }
}

@Composable
private fun LrcFileHeader(
    fileName: String?,
    modifier: Modifier = Modifier,
) {
    if (fileName != null) {
        Text(
            text = "文件名：$fileName",
            style = MaterialTheme.typography.bodyMedium,
            modifier = modifier.testTag("lrc_file_name"),
        )
    }
}
