package com.lyricautopsy.app.playback

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.library.isLyricRangeAvailable
import com.lyricautopsy.app.library.isPreviewable

/** One playable line of the song the learner is listening to. */
data class BackgroundLine(
    val lineId: Long,
    val startMs: Long,
    val endMs: Long,
)

/**
 * Ticket 03: the in-memory queue of lines the learner can step through with
 * previous/next while the screen is off. Song detail submits it whole whenever
 * the song opens, the displayed lyric version changes or the recording
 * changes; a submission replaces the previous queue, never merges. It carries
 * the song identity, the audio locator and the ordered playable lines, and is
 * never persisted, so it does not survive process death.
 */
data class BackgroundLineQueue(
    val trackId: Long,
    val uri: String,
    val lines: List<BackgroundLine>,
    /** Displayed lyric version the lines were built from; null when untagged. */
    val versionUuid: String? = null,
    /** Recording revision the locator and ranges were checked against, when known. */
    val recordingRevision: Int? = null,
)

/**
 * Tickets 03/10: a line enters the background queue only when the reader's
 * 原句 check ([isPreviewable]) accepts its normalized timing and its range
 * lies within the known recording ([isLyricRangeAvailable]). The 50 ms minimum
 * stays confined to practice editing, so every line the reader can preview
 * (including a valid 40 ms line) is reachable by previous/next.
 */
fun isBackgroundPlayableLine(line: LyricLineEntity, recordingDurationMs: Long?): Boolean =
    isPreviewable(line) && isLyricRangeAvailable(line, recordingDurationMs)

/**
 * Tickets 03/10: pure builder for the queue song detail submits. Unplayable
 * lines are skipped here, so previous/next never lands on invalid timing, an
 * empty or reversed range or a range beyond the known recording. Line order
 * is the displayed snapshot order.
 */
fun buildBackgroundLineQueue(
    trackId: Long,
    uri: String,
    lines: List<LyricLineEntity>,
    recordingDurationMs: Long?,
    versionUuid: String? = null,
    recordingRevision: Int? = null,
): BackgroundLineQueue = BackgroundLineQueue(
    trackId = trackId,
    uri = uri,
    lines = lines.asSequence()
        .filter { isBackgroundPlayableLine(it, recordingDurationMs) }
        .map {
            BackgroundLine(
                lineId = it.lyricLineId,
                startMs = it.startTimeMs,
                endMs = it.endTimeMs,
            )
        }
        .toList(),
    versionUuid = versionUuid,
    recordingRevision = recordingRevision,
)

/** Which way background navigation steps through the queue. */
enum class BackgroundLineDirection { NEXT, PREVIOUS }

/**
 * Ticket 03: the facts of the playing request that previous/next carries over
 * to the adjacent line: the line identity and the single-line loop plan. A
 * one-shot (loop = false) stays one-shot; a loop keeps its pass count, speed
 * and gap so the single-line loop plan stays intact.
 */
data class BackgroundPlaybackPlan(
    val lineId: Long,
    val loop: Boolean,
    val speed: Float = 1f,
    val repeatCount: Int = 0,
    val gapMs: Long = 0L,
)

/**
 * Ticket 03: pure queue-navigation policy; no Android and no player.
 *
 * - [submit] replaces the held queue wholesale, never merges; null drops it,
 *   so a stale version or recording can never be reached.
 * - [navigate] returns the request for the adjacent playable line, or null at
 *   the first and last playable line (also when no queue is held or the
 *   playing line is not in it). Null means keep the current line and leave
 *   playback untouched.
 * - The target is always a [PlaybackPurpose.CURRENT_LINE] request carrying the
 *   loop flag and single-line plan of the request that was playing.
 */
class BackgroundLineQueuePolicy {
    var queue: BackgroundLineQueue? = null
        private set

    /** Wholesale replace: a new submission never merges with the previous queue. */
    fun submit(queue: BackgroundLineQueue?) {
        this.queue = queue
    }

    /** Dropped on release so no stale line is reachable after leaving the song. */
    fun clear() {
        queue = null
    }

    fun navigate(
        playing: BackgroundPlaybackPlan,
        direction: BackgroundLineDirection,
    ): PreviewRequest? {
        val current = queue ?: return null
        val index = current.lines.indexOfFirst { it.lineId == playing.lineId }
        if (index < 0) return null
        val targetIndex = when (direction) {
            BackgroundLineDirection.NEXT -> index + 1
            BackgroundLineDirection.PREVIOUS -> index - 1
        }
        val target = current.lines.getOrNull(targetIndex) ?: return null
        return PreviewRequest(
            trackId = current.trackId,
            lineId = target.lineId,
            uri = current.uri,
            startMs = target.startMs,
            endMs = target.endMs,
            loop = playing.loop,
            purpose = PlaybackPurpose.CURRENT_LINE,
            speed = playing.speed,
            repeatCount = playing.repeatCount,
            gapMs = playing.gapMs,
        )
    }
}
