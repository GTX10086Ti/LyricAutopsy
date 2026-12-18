package com.lyricautopsy.app.library

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Cooperative cancellation checkpoint for one import run.
 *
 * The gate guarantees that a cancelled run does not start a *new* database
 * write, and does not publish the success/failure of a write that finished
 * after the user cancelled. It is a checkpoint, not a rollback: a write that
 * has already begun is protected by Room's single @Transaction entry point,
 * which never leaves half-written Track / MediaSource / LyricLine rows.
 * Cancelling therefore does not delete a record that already committed —
 * removing a committed track is a separate user action outside import.
 *
 * The host replaces the gate whenever a new import run starts, so a stale job
 * keeps holding a cancelled gate and can never report success for a discarded
 * run.
 */
/** Outcome of a guarded import write, keeping pre-write cancellation distinct from a late one. */
sealed interface ImportWriteOutcome<out T> {
    data class Committed<T>(val value: T) : ImportWriteOutcome<T>

    /** Cancelled before the write started; no rows were touched. */
    data object CancelledBeforeWrite : ImportWriteOutcome<Nothing>

    /**
     * The write had already committed when cancellation arrived. The committed
     * rows must not be reported or cleaned up as a rollback.
     */
    data class CancelledAfterCommit<T>(val value: T) : ImportWriteOutcome<T>
}

class ImportCancellationGate {
    @Volatile
    private var cancelled = false

    val isCancelled: Boolean get() = cancelled

    fun cancel() {
        cancelled = true
    }

    /**
     * Runs [block] only while this import run is active. Returns null when the
     * run was cancelled before the write, or when it was cancelled while the
     * write was in flight, so callers neither write nor publish a stale
     * success/failure state. The coroutine is also checked via [ensureActive]
     * right before [block], so a cancelled job cannot begin a write.
     */
    suspend fun <T> runIfActive(block: suspend () -> T): T? {
        if (cancelled) return null
        currentCoroutineContext().ensureActive()
        val value = block()
        return if (cancelled) null else value
    }

    /**
     * Like [runIfActive] but reports whether a cancelled attempt never wrote
     * ([ImportWriteOutcome.CancelledBeforeWrite]) or committed before the
     * cancellation arrived ([ImportWriteOutcome.CancelledAfterCommit]).
     */
    suspend fun <T> runTracked(block: suspend () -> T): ImportWriteOutcome<T> {
        if (cancelled) return ImportWriteOutcome.CancelledBeforeWrite
        currentCoroutineContext().ensureActive()
        val value = block()
        return if (cancelled) {
            ImportWriteOutcome.CancelledAfterCommit(value)
        } else {
            ImportWriteOutcome.Committed(value)
        }
    }
}
