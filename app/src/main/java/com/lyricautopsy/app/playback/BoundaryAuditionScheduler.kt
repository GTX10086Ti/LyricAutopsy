package com.lyricautopsy.app.playback

/**
 * Debounce and clipping rules for automatic audition of the last edited
 * boundary. This is a pure state machine: callers pass the clock value in, so
 * the 330 ms wait and the 950 ms window are testable without real-time sleeps.
 *
 * Only *completed* edits are recorded. Focus changes, invalid direct input and
 * an unfinished drag never call [onEdit], so they stay silent by construction.
 */
class BoundaryAuditionScheduler(
    private val debounceMs: Long = DEFAULT_DEBOUNCE_MS,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    private var generation = 0L
    private var pendingWait: PendingBoundaryAudition? = null
    private var pendingEdit: BoundaryEdit? = null

    /** Records a completed edit and returns the wait the UI must observe. */
    fun onEdit(edit: BoundaryEdit, nowMs: Long): PendingBoundaryAudition {
        generation += 1
        val wait = PendingBoundaryAudition(
            token = generation,
            startedAtMs = nowMs,
            dueAtMs = saturatedAdd(nowMs, debounceMs),
        )
        pendingWait = wait
        pendingEdit = edit
        return wait
    }

    fun hasPending(): Boolean = pendingWait != null

    fun pendingToken(): Long? = pendingWait?.token

    /**
     * Consumes the pending audition when its wait has elapsed. A stale token
     * (the edit was replaced or cancelled) never produces a request.
     */
    fun consume(token: Long, nowMs: Long): BoundaryAuditionRange? {
        val wait = pendingWait ?: return null
        if (wait.token != token || nowMs < wait.dueAtMs) return null
        val edit = pendingEdit ?: return null
        pendingWait = null
        pendingEdit = null
        return clippedRange(edit)
    }

    /** Drops any pending sound and invalidates in-flight waits. */
    fun cancel() {
        generation += 1
        pendingWait = null
        pendingEdit = null
    }

    private fun clippedRange(edit: BoundaryEdit): BoundaryAuditionRange = if (edit.focusEnd) {
        BoundaryAuditionRange(
            startMs = maxOf(edit.startMs, saturatedSubtract(edit.endMs, windowMs)),
            endMs = edit.endMs,
        )
    } else {
        BoundaryAuditionRange(
            startMs = edit.startMs,
            endMs = minOf(edit.endMs, saturatedAdd(edit.startMs, windowMs)),
        )
    }

    companion object {
        const val DEFAULT_DEBOUNCE_MS = 330L
        const val DEFAULT_WINDOW_MS = 950L
    }
}

/** Which boundary a completed edit changed. `true` means the exclusive end. */
data class BoundaryEdit(
    val focusEnd: Boolean,
    val startMs: Long,
    val endMs: Long,
)

/** The clipped interval an audition must request, inside the selection. */
data class BoundaryAuditionRange(
    val startMs: Long,
    val endMs: Long,
)

/** The debounce window for one pending audition. */
data class PendingBoundaryAudition(
    val token: Long,
    val startedAtMs: Long,
    val dueAtMs: Long,
)

private fun saturatedAdd(value: Long, delta: Long): Long =
    if (delta > 0L && value > Long.MAX_VALUE - delta) Long.MAX_VALUE else value + delta

private fun saturatedSubtract(value: Long, delta: Long): Long =
    if (delta > 0L && value < Long.MIN_VALUE + delta) Long.MIN_VALUE else value - delta
