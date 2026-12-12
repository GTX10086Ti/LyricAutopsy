package com.lyricautopsy.app.trackbundle

import com.lyricautopsy.app.library.SongDisplayName
import java.io.Serializable

/** Small Saveable-friendly view of the bundle for the import summary UI. */
data class TrackBundleSummary(
    val title: String,
    val artist: String,
    val duration: String,
    val lyricLines: String,
    val missingFields: String,
    val draftId: String,
    val metadataError: String?,
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

fun formatTrackDuration(durationMs: Long?): String {
    if (durationMs == null || durationMs < 0L) return "未知时长"
    val minutes = durationMs / 60_000L
    val seconds = (durationMs / 1_000L) % 60L
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

private fun TrackMetadataField.displayLabel(): String = when (this) {
    TrackMetadataField.TITLE -> "标题"
    TrackMetadataField.ARTIST -> "歌手"
    TrackMetadataField.DURATION -> "时长"
}

fun TrackBundle.toSummary(): TrackBundleSummary = TrackBundleSummary(
    title = "标题：${SongDisplayName.title(metadata.title)}",
    artist = "歌手：${SongDisplayName.artist(metadata.artist)}",
    duration = "时长：${formatTrackDuration(metadata.durationMs)}",
    lyricLines = "歌词行数：$lyricLineCount 行",
    missingFields = if (missingFields.isEmpty()) {
        "缺失字段：无"
    } else {
        "缺失字段：${missingFields.joinToString("、") { it.displayLabel() }}"
    },
    draftId = draftId,
    metadataError = metadata.readError?.let { "部分音频信息无法读取；歌曲仍可保存。" },
)
