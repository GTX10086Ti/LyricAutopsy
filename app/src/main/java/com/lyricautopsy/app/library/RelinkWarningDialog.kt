package com.lyricautopsy.app.library

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.lyricautopsy.app.trackbundle.formatTrackDuration

@Composable
fun RelinkWarningDialog(preview: TrackRelinkPreview, onCancel: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("更换音频") },
        text = { Text("原音频 ${formatTrackDuration(preview.oldDurationMs)}，新音频 ${formatTrackDuration(preview.proposedDurationMs)}。${preview.impact.unavailableLines} 行歌词、${preview.impact.unavailableClips} 个精听片段可能超出时长。音频同步可能不同，不会调整已保存时间。") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("继续更换") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("取消") } },
    )
}
