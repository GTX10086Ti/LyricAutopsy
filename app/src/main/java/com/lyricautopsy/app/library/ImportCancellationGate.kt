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
}
