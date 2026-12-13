package com.lyricautopsy.app.playback

/**
 * Pure decision layer for full-song playback and lyric-line previews.
 *
 * The rules it enforces, mapped to the playback specification:
 * - Before the first preview, the main player is paused and its position + play
 *   state are snapshot once.
 * - Consecutive previews reuse that first snapshot and never resume the main
 *   player, so switching lines does not briefly restart the full song.
 * - A preview that reaches its own end resumes the full song automatically when
 *   it was playing before the first preview (prototype rule: single slice ends
 *   on its own -> stop the slice, resume the full song).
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

    /** The user started (or resumed) the full song; any preview intent is moot. */
    fun onMainPlayed(trackId: Long, positionMs: Long): List<PlaybackCommand> {
        snapshot = null
        state = PlaybackState.PlayingMain(trackId = trackId, positionMs = positionMs)
        return emptyList()
    }

    /** The user paused the full song; no auto-resume intent may survive this. */
    fun onMainPaused(trackId: Long, positionMs: Long): List<PlaybackCommand> {
        snapshot = null
        state = PlaybackState.MainPaused(trackId = trackId, positionMs = positionMs)
        return emptyList()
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
        val commands = mutableListOf<PlaybackCommand>()
        val previous = snapshot
        // A snapshot from the same track always wins: the second preview must
        // keep the position and play state recorded before the first one.
        val keepPrevious = previous != null && previous.trackId == request.trackId
        val nextSnapshot = when {
            main != null && main.isPlaying -> {
                MainSnapshot(main.trackId, main.positionMs, wasPlaying = true)
            }
            keepPrevious -> previous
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
        )
        commands += PlaybackCommand.StartPreview(request)
        return commands
    }

    /**
     * The preview reached its own end (the clip finished playing).
     *
     * Prototype rule: a slice that ends by itself stops the slice and, when the
     * full song was playing before the first preview, resumes it from the
     * snapshotted position. A preview that was merely stopped or replaced goes
     * through [previewFinished] instead and never auto-resumes.
     */
    fun previewEnded(): List<PlaybackCommand> {
        val preview = state as? PlaybackState.Previewing ?: return emptyList()
        // A user-managed practice loop counts each pass itself: replay until
        // the planned pass is reached, then finish quietly on the last one.
        // repeatCount == 0 means unlimited and never finishes by itself.
        if (preview.purpose == PlaybackPurpose.PRACTICE && preview.loop) {
            val hasNextPass = preview.totalPasses == 0 || preview.pass < preview.totalPasses
            if (hasNextPass) {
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
     * The preview was stopped by the user or replaced by a selection change.
     * The main player stays parked: no automatic resume, so consecutive
     * previews never briefly restart the full song.
     */
    fun previewFinished(): List<PlaybackCommand> {
        if (state !is PlaybackState.Previewing) return emptyList()
        state = parkedState()
        return listOf(PlaybackCommand.FinishPreview)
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
        state = PlaybackState.PlayingMain(saved.trackId, saved.positionMs)
        return listOf(PlaybackCommand.PlayMain(saved.positionMs))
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
        if (stage == PlaybackStage.MAIN && state is PlaybackState.Previewing) {
            return emptyList()
        }
        val commands = mutableListOf<PlaybackCommand>()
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
        snapshot = null
        state = PlaybackState.Idle
        return listOf(PlaybackCommand.FinishPreview, PlaybackCommand.ReleasePlayers)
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
