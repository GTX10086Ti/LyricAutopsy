package com.lyricautopsy.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaSourceEntity

/** Learner-facing diagnostics shown only after the data sheet disclosure is opened. */
@Composable
fun DataDiagnosticsDisclosure(
    tracks: List<LibraryTrack>,
    mediaSources: Map<Long, List<MediaSourceEntity>>,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("data_diagnostics_details"),
    ) {
        if (tracks.isEmpty()) {
            Text("本机曲库暂无歌曲诊断信息。")
        } else {
            tracks.forEach { track ->
                Column(modifier = Modifier.testTag("data_diagnostic_song_${track.trackId}")) {
                    Text(
                        "${track.title ?: "未命名歌曲"} · 歌曲标识 ${track.externalUuid}",
                    )
                    Text("来源指纹：${track.sourceFingerprint}")
                    mediaSources[track.trackId].orEmpty().forEach { source ->
                        Text("媒体位置：${source.locator}")
                        Text("文件权限：${source.permissionState}")
                        source.permissionDetail?.let {
                            Text("权限详情：$it")
                        }
                        Text("媒体状态：${source.healthState}")
                    }
                }
            }
        }
    }
}
