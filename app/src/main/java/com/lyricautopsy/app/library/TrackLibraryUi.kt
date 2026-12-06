package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.formatTrackDuration
import kotlinx.coroutines.launch

/** Save action plus the local library list, both hosted inside Song Learning. */
@Composable
fun TrackImportPersistenceSection(
    bundle: TrackBundle?,
    repository: TrackImportRepository,
    importState: ImportState,
    onImportStateChange: (ImportState) -> Unit,
    onReselectFiles: () -> Unit,
    onRelinkTrack: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) { repository.refreshLibraryMediaHealth() }
    val library by repository.library.collectAsState(initial = emptyList())
    val isSaving = importState is ImportState.Writing
    val hasFailed = importState is ImportState.Failure
    val scope = rememberCoroutineScope()
    val statusText = importState.statusText()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(
            onClick = {
                val currentBundle = bundle ?: return@Button
                if (isSaving || hasFailed) return@Button
                onImportStateChange(ImportState.Writing)
                scope.launch {
                    try {
                        val message = when (val result = repository.persist(currentBundle)) {
                            is TrackImportResult.Saved ->
                                "已保存到本机曲库：${result.externalUuid}"
                            is TrackImportResult.Duplicate ->
                                "该歌曲已存在，已复用原记录：${result.reason.displayLabel()}。"
                        }
                        onImportStateChange(ImportState.Success(message))
                    } catch (exception: RuntimeException) {
                        onImportStateChange(
                            ImportState.Failure(
                                stage = ImportStage.WRITING,
                                reason = exception.message ?: "未知错误",
                            ),
                        )
                    }
                }
            },
            enabled = bundle != null && !isSaving && !hasFailed,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("save_track_to_library"),
        ) {
            Text("保存到本机曲库")
        }
        if (statusText != null) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("track_import_status"),
            )
        }
        if (hasFailed) {
            TextButton(
                onClick = {
                    onImportStateChange(ImportState.Waiting)
                    onReselectFiles()
                },
                modifier = Modifier.testTag("reselect_files_after_failure"),
            ) {
                Text("重新选择文件")
            }
        }
        TrackLibrarySection(items = library, onRelinkTrack = onRelinkTrack)
    }
}

@Composable
fun TrackLibrarySection(
    items: List<LibraryTrack>,
    onRelinkTrack: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("track_library_section"),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "本机曲库",
                style = MaterialTheme.typography.titleMedium,
            )
            if (items.isEmpty()) {
                Text(
                    text = "曲库暂无歌曲；导入并保存后会出现在这里。",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("track_library_empty"),
                )
            } else {
                items.forEach { item ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("library_track_${item.trackId}"),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "标题：${item.title ?: "未知标题"}",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = "歌手：${item.artist ?: "未知歌手"}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "时长：${formatTrackDuration(item.durationMs)}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "语言：${item.primaryLanguage.languageLabel()}",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "外部 ID：${item.externalUuid}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "来源指纹：${item.sourceFingerprint.take(12)}…（媒体 URI + 歌词）",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.testTag("library_fingerprint_${item.trackId}"),
                            )
                            Text(
                                text = "媒体：${item.mediaHealthState.healthLabel()}",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("library_media_health_${item.trackId}"),
                            )
                            if (!item.mediaHealthState.isHealthy()) {
                                Button(
                                    onClick = { onRelinkTrack(item.trackId) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("relink_audio_${item.trackId}"),
                                ) {
                                    Text("重新关联音频")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun String?.languageLabel(): String {
    if (this == null) return "未知（待检测）"
    val language = SupportedLanguage.entries.firstOrNull { it.tag == this }
    return if (language == null) this else "${language.name.lowercase().replaceFirstChar { it.uppercaseChar() }}（$this）"
}

private fun String?.healthLabel(): String = when (this) {
    MediaHealthState.HEALTHY.storageKey -> "健康"
    MediaHealthState.STALE_PERMISSION.storageKey -> "读取权限已失效，需重新关联"
    MediaHealthState.NOT_PERSISTABLE.storageKey -> "无法持久保存读取权限"
    MediaHealthState.ERROR.storageKey -> "不可用（错误）"
    MediaHealthState.PENDING.storageKey -> "检查中"
    else -> "未知"
}

private fun String?.isHealthy(): Boolean = this == MediaHealthState.HEALTHY.storageKey
