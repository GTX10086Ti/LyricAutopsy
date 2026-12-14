package com.lyricautopsy.app.playback

/**
 * Ticket 37: screen-scoped coordination of practice audio. One instance is
 * shared by the song's lyric editor and every practice card on the same
 * screen. Starting 原句 or 单句循环 on one card advances [epoch] and cancels the
 * shared [scheduler], so a boundary audition queued by another card becomes
 * stale *before* the new playback request reaches the player.
 *
 * [claim] records the most recent playback start. A card whose editor is
 * disposed or whose screen stops after another card started can check
 * [isCurrentPlayback] before calling `stopPreview`, keeping the new request
 * safe from the previous card's cleanup.
 *
 * Pure and clock-free: callers pass the clock value to [queueEdit]/[consume],
 * exactly as with [BoundaryAuditionScheduler].
 */
class PracticeAuditionCoordinator(
    val scheduler: BoundaryAuditionScheduler = BoundaryAuditionScheduler(),
) {
    private var epoch = 0L
    private var claim = NO_CLAIM

    /** The epoch a queued audition belongs to. */
    fun currentEpoch(): Long = epoch

    /** Records a completed boundary edit on the shared debouncer. */
    fun queueEdit(edit: BoundaryEdit, nowMs: Long): PendingBoundaryAudition =
        scheduler.onEdit(edit, nowMs)

    /** Consumes a queued audition on the shared debouncer. */
    fun consume(token: Long, nowMs: Long): BoundaryAuditionRange? =
        scheduler.consume(token, nowMs)

    /**
     * Drops every pending audition and advances the epoch without claiming
     * playback. Used for cancellations, stops and hand-offs.
     */
    fun invalidateAuditions(): Long {
        epoch += 1
        scheduler.cancel()
        return epoch
    }

    /**
     * Called immediately before a playback request. Invalidates every other
     * card's pending audition and marks this request as the newest claim.
     */
    fun beginPlayback(): Long {
        val next = invalidateAuditions()
        claim = next
        return next
    }

    /** True while [claimedEpoch] is still the newest playback on this screen. */
    fun isCurrentPlayback(claimedEpoch: Long): Boolean =
        claimedEpoch != NO_CLAIM && claimedEpoch == claim

    /** The learner stopped explicitly; no cleanup owns playback any more. */
    fun releasePlayback() {
        claim = NO_CLAIM
    }

    companion object {
        const val NO_CLAIM = -1L
    }
}
