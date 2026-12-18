package com.lyricautopsy.app.library

/** Time range retained by a lyric line or learner clip. */
data class RelinkTimeRange(val startMs: Long, val endMs: Long)
data class RelinkImpact(val unavailableLines: Int, val unavailableClips: Int, val requiresWarning: Boolean)

/** Counts each clip once; unknown replacement duration treats timed material as at risk. */
fun calculateRelinkImpact(
    oldDurationMs: Long?, newDurationMs: Long?, linesByVersion: Map<String, List<RelinkTimeRange>>,
    clips: List<RelinkTimeRange>,
): RelinkImpact {
    val lineRanges = linesByVersion.values.flatten()
    val atRisk: (RelinkTimeRange) -> Boolean = { range ->
        newDurationMs == null || range.startMs >= newDurationMs || range.endMs > newDurationMs
    }
    val wasAvailable: (RelinkTimeRange) -> Boolean = { range -> oldDurationMs == null || range.endMs <= oldDurationMs }
    val newlyUnavailable: (RelinkTimeRange) -> Boolean = { range -> wasAvailable(range) && atRisk(range) }
    val lines = lineRanges.count(newlyUnavailable)
    val affectedClips = clips.count(newlyUnavailable)
    return RelinkImpact(lines, affectedClips, lines + affectedClips > 0 && (oldDurationMs == null || newDurationMs == null || newDurationMs < oldDurationMs))
}
