package com.lyricautopsy.app.playback

import android.os.Handler
import android.os.Looper

/**
 * Timer seam for the speaking gap between practice passes. The policy decides
 * when to wait; the coordinator hands the wait to this scheduler. Controlled
 * tests fire the callback explicitly instead of sleeping on a real clock.
 */
interface PracticeGapScheduler {
    fun schedule(waitMs: Long, onElapsed: () -> Unit)
    fun cancel()
}

/**
 * Default for JVM seams that never schedule a gap. Production injects
 * [HandlerPracticeGapScheduler], so a real practice loop always has a timer.
 */
object NoOpPracticeGapScheduler : PracticeGapScheduler {
    override fun schedule(waitMs: Long, onElapsed: () -> Unit) = Unit
    override fun cancel() = Unit
}

/** Posts the next pass on the main player thread after the learner's gap. */
class HandlerPracticeGapScheduler : PracticeGapScheduler {
    private val handler = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    override fun schedule(waitMs: Long, onElapsed: () -> Unit) {
        cancel()
        val runnable = Runnable {
            pending = null
            onElapsed()
        }
        pending = runnable
        handler.postDelayed(runnable, waitMs)
    }

    override fun cancel() {
        pending?.let(handler::removeCallbacks)
        pending = null
    }
}
