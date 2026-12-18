package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.trackbundle.formatTrackDuration

/** Reader and review use normalized intervals; an interval beyond known media is never clamped into playability. */
fun lyricRangeUnavailableReason(line: LyricLineEntity, recordingDurationMs: Long?): String? {
    val duration = recordingDurationMs?.takeIf { it > 0L } ?: return null
    if (line.endTimeMs <= duration) return null
    return "该句时间 ${formatTrackDuration(line.startTimeMs)}–${formatTrackDuration(line.endTimeMs)} 超出当前录音时长 ${formatTrackDuration(duration)}，无法播放。"
}

fun isLyricRangeAvailable(line: LyricLineEntity, recordingDurationMs: Long?): Boolean =
    lyricRangeUnavailableReason(line, recordingDurationMs) == null
