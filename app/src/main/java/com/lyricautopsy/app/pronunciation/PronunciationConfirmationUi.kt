package com.lyricautopsy.app.pronunciation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.library.formatPronunciationDuration

/**
 * Ticket 23: list eligible-but-unconfirmed pack files for one entry. Confirming a
 * row is the explicit action; 取消 or dismissing writes nothing and creates no
 * pronunciation target.
 */
@Composable
fun PendingPronunciationListDialog(
    headword: String,
    rows: List<AmbiguousPackRecording>,
    confirming: Boolean = false,
    confirmEnabled: Boolean = true,
    onConfirm: (AmbiguousPackRecording) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!confirming) onDismiss() },
        modifier = Modifier.testTag("lexeme_pronunciation_pending_list_dialog"),
        title = {
            Text(
                text = "待确认发音",
                modifier = Modifier.testTag("lexeme_pronunciation_pending_list_title"),
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "「$headword」有 ${rows.size} 份录音读音待确认。确认后仅归入本词条，" +
                        "不会设为默认发音，也不会影响其他同名词条。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                rows.forEach { row ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = row.label,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                text = "待确认",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Text(
                            text = "${row.sourceLabel} · ${formatPronunciationDuration(row.durationMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { onConfirm(row) },
                            enabled = confirmEnabled && !confirming,
                            modifier = Modifier.testTag(
                                "lexeme_pronunciation_pending_confirm_${row.recordingUuid}",
                            ),
                        ) { Text("确认归属") }
                        HorizontalDivider()
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !confirming,
                modifier = Modifier.testTag("lexeme_pronunciation_pending_close"),
            ) { Text("取消") }
        },
    )
}
