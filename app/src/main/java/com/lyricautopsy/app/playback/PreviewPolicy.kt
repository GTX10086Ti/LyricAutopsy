package com.lyricautopsy.app.playback

import kotlin.math.roundToLong

/**
 * Pure decision layer for full-song playback and lyric-line previews.
 *
 * The rules it enforces, mapped to the playback specification:
 * - Before the first preview, the main player is paused and its position + play
 *   state are snapshot once.
 * - Consecutive previews reuse that first snapshot and never resume the main
 *   player, so switching lines does not briefly restart the full song.
 * - An ordinary lyric preview that reaches its own end resumes the full song
 *   automatically when it started while the song was playing (prototype rule:
 *   single slice ends on its own -> stop the slice, resume the full song).
 * - Practice, auditions and the reader's current line take the audio over:
 *   their snapshot keeps the parked track and position but never the permission
 *   to resume, so a later 原句 preview cannot hand the song back.
 * - Ticket 02: the reader's current line ([PlaybackPurpose.CURRENT_LINE]) is
 *   managed pass by pass like practice and can be paused and resumed on the
 *   same pass; it never restarts the pass or resumes the full song by itself.
 * - A preview stopped by the user or replaced by another selection parks the
 *   main player instead; it is resumed only on an explicit request, so
 *   consecutive previews never restart the full song in between.
 * - Leaving the surface stops the preview and drops the snapshot, so no preview
 *   can keep playing without visible context.
 * - An error is recorded without dropping the snapshot, so a later retry can
 *   still restore the full song and no learning state is touched.
 *
 * Every method returns the commands the coordinator must execute; the ordered
 * list is the single observable contract between decisions and players.
 */
class PreviewPolicy {
    var state: PlaybackState = PlaybackState.Idle
        private set

    var snapshot: MainSnapshot? = null
        private set

    /** Invalidated by every stop, replacement or interruption of a gap. */
    private var gapGeneration = 0L

    /** The user started (or resumed) the full song; any preview intent is moot. */
    fun onMainPlayed(trackId: Long, positionMs: Long): List<PlaybackCommand> {
        val previous = state
        val commands = previous.stopQueuedGap()
        snapshot = null
        state = PlaybackState.PlayingMain(trackId = trackId, positionMs = positionMs)
        return commands
    }

    /** The user paused the full song; no auto-resume intent may survive this. */
    fun onMainPaused(trackId: Long, positionMs: Long): List<PlaybackCommand> {
        val previous = state
        val commands = previous.stopQueuedGap()
        snapshot = null
        state = PlaybackState.MainPaused(trackId = trackId, positionMs = positionMs)
        return commands
    }

    /**
     * The full song played to its end; nothing is left to restore.
     *
     * While a preview owns the audio focus the main player is merely paused, so
     * a stale main event must not overwrite the live preview state: doing so
     * would strand a still-playing preview player with no visible stop control.
     */
    fun onMainEnded(): List<PlaybackCommand> {
        if (state is PlaybackState.Previewing) return emptyList()
        snapshot = null
        state = PlaybackState.Idle
        return emptyList()
    }

    /**
     * Starts (or switches to) a line preview. [main] is read live from the main
     * player; it is null when no main player exists yet.
     */
    fun startPreview(
        request: PreviewRequest,
        main: MainPlaybackInfo?,
    ): List<PlaybackCommand> {
        val previousState = state
        val commands = previousState.cancelQueuedGap().toMutableList()
        gapGeneration += 1
        val previous = snapshot
        // Ticket 24: only an ordinary lyric preview may hand the song back by
        // itself. Practice and its automatic audition take the audio over, so
        // their snapshot keeps the track and position but drops the resume
        // permission; a later 原句 inherits that parked snapshot.
        val mayResume = request.purpose == PlaybackPurpose.LYRIC_PREVIEW
        // A snapshot from the same track always wins: the second preview must
        // keep the position and play state recorded before the first one.
        val sameTrackSnapshot = previous?.takeIf { it.trackId == request.trackId }
        val nextSnapshot = when {
            main != null && main.isPlaying -> {
                MainSnapshot(main.trackId, main.positionMs, wasPlaying = mayResume)
            }
            sameTrackSnapshot != null ->
                if (mayResume) sameTrackSnapshot else sameTrackSnapshot.copy(wasPlaying = false)
            main != null -> MainSnapshot(main.trackId, main.positionMs, wasPlaying = false)
            else -> null
        }
        if (main != null && main.isPlaying) {
            commands += PlaybackCommand.PauseMain(main.positionMs)
        }
        snapshot = nextSnapshot
        state = PlaybackState.Previewing(
            lineId = request.lineId,
            loop = request.loop,
            startMs = request.startMs,
            endMs = request.endMs,
            purpose = request.purpose,
            speed = request.speed,
            repeatCount = request.repeatCount,
            pass = 1,
            totalPasses = request.totalPasses,
            gapMs = request.gapMs,
        )
        commands += PlaybackCommand.StartPreview(request)
        return commands
    }

    /**
     * The preview reached its own end (the clip finished playing).
     *
     * Prototype rule: a slice that ends by itself stops the slice and, when the
     * full song was playing before the first ordinary preview, resumes it from
     * the snapshotted position. A preview that was merely stopped or replaced
     * goes through [previewFinished] instead and never auto-resumes.
     */
    fun previewEnded(): List<PlaybackCommand> {
        val preview = state as? PlaybackState.Previewing ?: return emptyList()
        // Ticket 02: a paused pass is not over. A late completion must not
        // finish it, advance it or resume the full song.
        if (preview.paused) return emptyList()
        // A completion delivered while the learner is speaking belongs to the
        // pass that already ended; it must not add another pass.
        if (preview.waiting) return emptyList()
        // A user-managed loop counts each pass itself: replay until the planned
        // pass is reached, then finish quietly on the last one. Practice and
        // the reader's current line share the counting rules while keeping
        // their purposes distinguishable. repeatCount == 0 means unlimited and
        // never finishes by itself.
        if (preview.purpose.usesManagedPasses() && preview.loop) {
            val hasNextPass = preview.totalPasses == 0 || preview.pass < preview.totalPasses
            if (hasNextPass) {
                val waitMs = gapDurationMs(preview)
                if (waitMs > 0L) {
                    gapGeneration += 1
                    val token = gapGeneration
                    state = preview.copy(waiting = true, gapWaitMs = waitMs, gapToken = token)
                    return listOf(PlaybackCommand.SchedulePracticeGap(waitMs, token))
                }
                state = preview.copy(pass = preview.pass + 1)
                return listOf(PlaybackCommand.ReplayPreview)
            }
            state = parkedState()
            return listOf(PlaybackCommand.FinishPreview)
        }
        val saved = snapshot
        if (preview.purpose == PlaybackPurpose.LYRIC_PREVIEW && saved != null && saved.wasPlaying) {
            snapshot = null
            state = PlaybackState.PlayingMain(
                trackId = saved.trackId,
                positionMs = saved.positionMs,
            )
            return listOf(
                PlaybackCommand.FinishPreview,
                PlaybackCommand.PlayMain(saved.positionMs),
            )
        }
        state = parkedState()
        return listOf(PlaybackCommand.FinishPreview)
    }

    /**
     * The speaking gap elapsed. Only the token created for the current wait may
     * start the next pass; a late timer from a stopped or revised loop is inert.
     */
    fun gapElapsed(token: Long): List<PlaybackCommand> {
        val preview = state as? PlaybackState.Previewing ?: return emptyList()
        if (preview.paused) return emptyList()
        if (!preview.waiting || preview.gapToken != token) return emptyList()
        state = preview.copy(
            pass = preview.pass + 1,
            waiting = false,
            gapWaitMs = 0L,
            gapToken = 0L,
        )
        return listOf(PlaybackCommand.ReplayPreview)
    }

    /**
     * Ticket 02: pauses the live preview on its current pass. The pass, the
     * planned pass count, the speed, the gap setting and the parked full-song
     * snapshot all stay intact. A queued speaking gap is cancelled so the next
     * pass cannot start while paused; resuming schedules that wait again.
     */
    fun pausePreview(): List<PlaybackCommand> {
        val preview = state as? PlaybackState.Previewing ?: return emptyList()
        if (preview.paused) return emptyList()
        val commands = preview.cancelQueuedGap().toMutableList()
        commands += PlaybackCommand.PausePreview
        // Clearing the token makes a late timer from the cancelled gap inert.
        state = preview.copy(paused = true, gapToken = 0L)
        return commands
    }

    /**
     * Ticket 02: resumes only a paused preview. A paused pass continues on the
     * same engine without a seek or another pass; a paused gap is scheduled
     * again so the next planned pass still follows its speaking wait. The full
     * song is never resumed here.
     */
    fun resumePreview(): List<PlaybackCommand> {
        val preview = state as? PlaybackState.Previewing ?: return emptyList()
        if (!preview.paused) return emptyList()
        if (preview.waiting) {
            gapGeneration += 1
            val token = gapGeneration
            state = preview.copy(paused = false, gapToken = token)
            return listOf(PlaybackCommand.SchedulePracticeGap(preview.gapWaitMs, token))
        }
        state = preview.copy(paused = false)
        return listOf(PlaybackCommand.ResumePreview)
    }

    /**
     * The preview was stopped by the user or replaced by a selection change.
     * The main player stays parked: no automatic resume, so consecutive
     * previews never briefly restart the full song.
     */
    fun previewFinished(): List<PlaybackCommand> {
        val preview = state as? PlaybackState.Previewing ?: return emptyList()
        val commands = preview.cancelQueuedGap().toMutableList()
        commands += PlaybackCommand.FinishPreview
        state = parkedState()
        return commands
    }

    /**
     * Same decision as [previewFinished] for a live preview. A preview error
     * also returns to the parked state, so switching lines after a failure does
     * not leave the user stuck on an error banner.
     */
    fun stopPreview(): List<PlaybackCommand> {
        if (state is PlaybackState.Previewing) return previewFinished()
        val error = state as? PlaybackState.Error
        if (error != null && error.stage == PlaybackStage.PREVIEW) {
            state = parkedState()
            return listOf(PlaybackCommand.FinishPreview)
        }
        return emptyList()
    }

    /**
     * Explicit resume. Only a snapshot recorded while the full song was playing
     * may be resumed, and only from its recorded position.
     */
    fun restoreMain(): List<PlaybackCommand> {
        val saved = snapshot ?: return emptyList()
        if (!saved.wasPlaying) return emptyList()
        val commands = state.stopQueuedGap().toMutableList()
        state = PlaybackState.PlayingMain(saved.trackId, saved.positionMs)
        commands += PlaybackCommand.PlayMain(saved.positionMs)
        return commands
    }

    /**
     * A player failure is recorded as [PlaybackState.Error]. The snapshot and
     * every learning-data concern stay untouched, so a retry remains possible.
     *
     * A main-player failure that arrives while a preview is playing is ignored:
     * the main player is paused during a preview, so the event describes a
     * player the user is not listening to and must not replace the live preview
     * state (that would leave a playing preview with no stop control).
     */
    fun onError(stage: PlaybackStage, message: String): List<PlaybackCommand> {
        val current = state as? PlaybackState.Previewing
        if (stage == PlaybackStage.MAIN && current != null) {
            // A stale main error while a pass is playing is irrelevant, but a
            // queued speaking gap must not survive an audio failure.
            return if (current.waiting) previewFinished() else emptyList()
        }
        val commands = current?.cancelQueuedGap().orEmpty().toMutableList()
        if (stage == PlaybackStage.PREVIEW) {
            // The broken preview player must go away, but the full-song
            // snapshot is deliberately kept.
            commands += PlaybackCommand.FinishPreview
        }
        state = PlaybackState.Error(stage = stage, message = message)
        return commands
    }

    /** Page exit / disposal: stop the preview and drop the snapshot. */
    fun release(): List<PlaybackCommand> {
        val commands = state.cancelQueuedGap().toMutableList()
        snapshot = null
        state = PlaybackState.Idle
        commands += PlaybackCommand.FinishPreview
        commands += PlaybackCommand.ReleasePlayers
        return commands
    }

    /**
     * Ticket 18: a ready foreground headword recording takes the audio.
     *
     * An active or paused line, its loop plan and any queued speaking gap are
     * ended and the preview player is released; a boundary audition is a
     * practice request and goes the same way. The full song is parked at the
     * position it must resume from, and the state becomes [PlaybackState.MainPaused]
     * so the notification keeps an explicit play action and nothing restarts by
     * itself after the recording ends.
     *
     * A main-player failure is left alone: nothing is audible, so there is no
     * position to park and the learner's retry stays available.
     */
    fun parkForPronunciation(main: MainPlaybackInfo?): List<PlaybackCommand> {
        val previous = state
        if (previous is PlaybackState.Error && previous.stage == PlaybackStage.MAIN) {
            return previous.cancelQueuedGap()
        }
        val commands = previous.cancelQueuedGap().toMutableList()
        // A gap timer already handed to the scheduler must stay inert.
        gapGeneration += 1
        if (previous is PlaybackState.Previewing) {
            commands += PlaybackCommand.FinishPreview
        }
        val saved = snapshot
        snapshot = null
        val liveMain = main?.takeIf { it.trackId > 0L }
        val trackId = when {
            liveMain != null -> liveMain.trackId
            previous is PlaybackState.PlayingMain -> previous.trackId
            previous is PlaybackState.MainPaused -> previous.trackId
            previous is PlaybackState.MainPausedForPreview -> previous.trackId
            previous is PlaybackState.Previewing && saved != null -> saved.trackId
            else -> 0L
        }
        val positionMs = when {
            liveMain != null -> liveMain.positionMs
            previous is PlaybackState.PlayingMain -> previous.positionMs
            previous is PlaybackState.MainPaused -> previous.positionMs
            previous is PlaybackState.MainPausedForPreview -> previous.resumePositionMs
            previous is PlaybackState.Previewing && saved != null -> saved.positionMs
            else -> 0L
        }
        if (liveMain != null && liveMain.isPlaying) {
            commands += PlaybackCommand.PauseMain(liveMain.positionMs)
        }
        state = if (trackId > 0L) {
            PlaybackState.MainPaused(trackId = trackId, positionMs = positionMs)
        } else {
            PlaybackState.Idle
        }
        return commands
    }

    private fun gapDurationMs(preview: PlaybackState.Previewing): Long = when (preview.gapMs) {
        1_000L, 2_000L -> preview.gapMs
        -1L -> {
            val sourceDuration = (preview.endMs - preview.startMs).coerceAtLeast(0L)
            val speed = preview.speed.coerceAtLeast(0.01f)
            (sourceDuration.toDouble() / speed.toDouble()).roundToLong().coerceAtLeast(0L)
        }
        else -> 0L
    }

    /** Cancellation commands are emitted only when a gap is actually queued. */
    private fun PlaybackState.cancelQueuedGap(): List<PlaybackCommand> {
        val preview = this as? PlaybackState.Previewing
        return if (preview?.waiting == true) listOf(PlaybackCommand.CancelPracticeGap) else emptyList()
    }

    /** Interruptions that also need the paused preview player released. */
    private fun PlaybackState.stopQueuedGap(): List<PlaybackCommand> {
        val commands = cancelQueuedGap().toMutableList()
        if (commands.isNotEmpty()) commands += PlaybackCommand.FinishPreview
        return commands
    }

    private fun parkedState(): PlaybackState {
        val saved = snapshot ?: return PlaybackState.Idle
        return PlaybackState.MainPausedForPreview(
            trackId = saved.trackId,
            resumePositionMs = saved.positionMs,
            wasPlaying = saved.wasPlaying,
        )
    }
}
