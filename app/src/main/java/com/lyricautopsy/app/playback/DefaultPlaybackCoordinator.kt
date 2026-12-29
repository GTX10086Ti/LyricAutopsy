package com.lyricautopsy.app.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Applies [PreviewPolicy] decisions to two real players: one long-lived main
 * player and one short-lived preview player.
 *
 * Threading: every method must be called on the platform player thread (the
 * main thread on Android). [Media3PlaybackEngine] creates its ExoPlayer there,
 * so no cross-thread messaging is needed and state changes stay synchronous.
 */
class DefaultPlaybackCoordinator(
    private val engineFactory: PlaybackEngineFactory,
    private val policy: PreviewPolicy = PreviewPolicy(),
    private val gapScheduler: PracticeGapScheduler = NoOpPracticeGapScheduler,
    private val backgroundQueue: BackgroundLineQueuePolicy = BackgroundLineQueuePolicy(),
) : PlaybackController {
    private val _state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    override val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var mainEngine: PlaybackEngine? = null
    private var previewEngine: PlaybackEngine? = null
    private var mainTrackId: Long? = null
    private var mainPrepared = false
    private var lastMainPositionMs = 0L
    private var lastPreviewRequest: PreviewRequest? = null
    private var lastPreviewEnd: Long? = null
    private var mainUri: String? = null
    private var nowPlayingMetadata: NowPlayingMetadata? = null
    private val activeEngineListeners = mutableListOf<() -> Unit>()
    private val interruptionListeners = mutableListOf<(PlaybackInterruption) -> Unit>()
    private var volume: Float = 1f
    @Volatile
    private var readerOffScreen = false

    private val listener = object : PlaybackEngineListener {
        override fun onEnded(engine: PlaybackEngine) {
            when (engine) {
                previewEngine -> {
                    // Ticket 02: a late completion from a paused pass is not an
                    // end, so it neither records an end nor finishes the pass.
                    val preview = policy.state as? PlaybackState.Previewing
                    if (preview?.paused != true) {
                        // Read the parked position before the engine is released.
                        lastPreviewEnd = engine.positionMs().takeIf { it > 0L }
                            ?: lastPreviewRequest?.let { it.endMs - it.startMs }
                    }
                    // Natural end of a slice: stop the slice and resume the
                    // full song when it was playing before the first preview.
                    applyCommands(policy.previewEnded())
                }
                mainEngine -> applyCommands(policy.onMainEnded())
                else -> Unit
            }
        }

        override fun onError(engine: PlaybackEngine, message: String) {
            val stage = when (engine) {
                previewEngine -> PlaybackStage.PREVIEW
                mainEngine -> PlaybackStage.MAIN
                // A player can notify after it was replaced. Its failure has
                // no bearing on the currently owned preview or main player.
                else -> return
            }
            if (stage == PlaybackStage.MAIN) {
                // An ExoPlayer that failed is IDLE: it must be prepared again
                // before any seek/play, so remember where we were and mark it
                // unprepared so a retry goes through prepare().
                lastMainPositionMs = engine.positionMs().takeIf { it > 0L } ?: lastMainPositionMs
                mainPrepared = false
            }
            // The snapshot and all learning data survive an error untouched.
            applyCommands(policy.onError(stage, message))
        }

        override fun onPermanentAudioFocusLoss(engine: PlaybackEngine) {
            // Ticket 07: Media3 paused this engine itself; reflect that pause
            // in the policy so the reader, notification and media session offer
            // Play and the first headphone click resumes at the held position.
            // A replaced engine is no longer the owned one, so its callback is
            // inert; a parked main engine must not overwrite a live preview.
            when (engine) {
                previewEngine -> applyCommands(policy.pausePreview())
                mainEngine -> {
                    // Only a live full song can be paused by focus loss; a
                    // parked main player during a preview has no focus to lose.
                    if (policy.state !is PlaybackState.PlayingMain) return
                    val position = engine.positionMs()
                    lastMainPositionMs = position
                    applyCommands(policy.onMainPaused(mainTrackId ?: 0L, position))
                }
                else -> Unit
            }
        }
    }

    override fun playTrack(trackId: Long, uri: String) {
        // Ticket 18: the learner asked for the song, so any foreground headword
        // recording is cancelled before this audio reaches the output.
        notifyInterruption(PlaybackInterruption.USER_PLAYBACK)
        // An explicit "play full song" cancels any preview intent.
        if (policy.state is PlaybackState.Previewing) {
            applyCommands(policy.stopPreview())
        }
        val resumePosition = policy.snapshot
            ?.takeIf { it.trackId == trackId }
            ?.positionMs
            ?: (policy.state as? PlaybackState.MainPaused)
                ?.takeIf { it.trackId == trackId }
                ?.positionMs
            ?: (policy.state as? PlaybackState.MainPausedForPreview)
                ?.takeIf { it.trackId == trackId }
                ?.resumePositionMs
        val engine = ensureMainEngine()
        mainTrackId = trackId
        mainUri = uri
        mainPrepared = false
        engine.prepare(uri = uri, clip = null, loop = false)
        mainPrepared = true
        if (resumePosition != null && resumePosition > 0L) engine.seekTo(resumePosition)
        lastMainPositionMs = resumePosition ?: 0L
        engine.play()
        applyCommands(policy.onMainPlayed(trackId, resumePosition ?: 0L))
    }

    override fun pauseMain() {
        val engine = mainEngine ?: return
        val position = engine.positionMs()
        engine.pause()
        lastMainPositionMs = position
        applyCommands(policy.onMainPaused(mainTrackId ?: 0L, position))
    }

    override fun retryMain(uri: String) {
        if (policy.state is PlaybackState.Previewing) return
        val trackId = mainTrackId ?: policy.snapshot?.trackId ?: return
        // Ticket 18: a retry is a deliberate play, so speech goes silent first.
        notifyInterruption(PlaybackInterruption.USER_PLAYBACK)
        val engine = ensureMainEngine()
        // A failed ExoPlayer is IDLE, so only a fresh prepare() can recover it;
        // seeking + playing alone would leave it silent while the UI claims to
        // have retried.
        val resumePosition = policy.snapshot
            ?.takeIf { it.trackId == trackId }
            ?.positionMs
            ?: lastMainPositionMs
        mainTrackId = trackId
        mainUri = uri
        mainPrepared = false
        engine.prepare(uri = uri, clip = null, loop = false)
        mainPrepared = true
        if (resumePosition > 0L) engine.seekTo(resumePosition)
        lastMainPositionMs = resumePosition
        engine.play()
        applyCommands(policy.onMainPlayed(trackId, resumePosition))
    }

    override fun retryPreview() {
        if (policy.state !is PlaybackState.Error) return
        val request = lastPreviewRequest ?: return
        previewLine(request)
    }

    override fun previewLine(
        trackId: Long,
        uri: String,
        lineId: Long,
        startMs: Long,
        endMs: Long,
        loop: Boolean,
    ) {
        previewLine(
            PreviewRequest(
                trackId = trackId,
                lineId = lineId,
                uri = uri,
                startMs = startMs,
                endMs = endMs,
                loop = loop,
            ),
        )
    }

    override fun previewLine(request: PreviewRequest) {
        // Ticket 18: a learner-requested line (from the app, the notification or
        // the headphones) cancels foreground speech before it can overlap. An
        // automatic boundary audition is a transition, not a playback request,
        // so it leaves a pronunciation that is still being prepared pending.
        if (request.purpose != PlaybackPurpose.AUDITION) {
            notifyInterruption(PlaybackInterruption.USER_PLAYBACK)
        }
        if (request.endMs <= request.startMs) {
            // An invalid range is not a playable request, so it must never be
            // retried as if it were the previous line.
            lastPreviewRequest = null
            applyCommands(
                policy.onError(
                    PlaybackStage.PREVIEW,
                    "该行的结束时间必须晚于开始时间（${request.startMs} → ${request.endMs}）",
                ),
            )
            return
        }
        val main = if (mainPrepared) {
            // Label the main player with the song it actually holds, not the
            // preview request's song: a review answer can practise a context
            // from a different track, and the policy's keepPrevious decision
            // depends on this identity to preserve the parked "was playing"
            // state of the interrupted song.
            mainEngine?.let {
                MainPlaybackInfo(mainTrackId ?: request.trackId, it.positionMs(), it.isPlaying())
            }
        } else {
            null
        }
        applyCommands(policy.startPreview(request, main))
    }

    override fun stopPreview() {
        applyCommands(policy.stopPreview())
    }

    override fun pausePreview() {
        // Ticket 02: the policy keeps the pass, plan and snapshot; the player
        // is only held on its current position.
        applyCommands(policy.pausePreview())
    }

    override fun resumePreview() {
        // Ticket 02: continues the same paused pass without seeking or replaying.
        // Ticket 18: resuming is a deliberate play, so speech is cancelled first.
        notifyInterruption(PlaybackInterruption.USER_PLAYBACK)
        applyCommands(policy.resumePreview())
    }

    override fun submitBackgroundQueue(queue: BackgroundLineQueue?) {
        // Ticket 03: the playback layer owns the queue independently of any
        // composition; a submission replaces the previous one wholesale.
        backgroundQueue.submit(queue)
    }

    override fun playNextLine() {
        navigateBackgroundLine(BackgroundLineDirection.NEXT)
    }

    override fun playPreviousLine() {
        navigateBackgroundLine(BackgroundLineDirection.PREVIOUS)
    }

    private fun navigateBackgroundLine(direction: BackgroundLineDirection) {
        // Ticket 03: only a live preview names the line being played. Without
        // one, or at a boundary, nothing is called on the engines so playback
        // stays untouched.
        val playing = policy.state as? PlaybackState.Previewing ?: return
        // Ticket 06: the background queue only steps through the reader's
        // current line. An intensive-listening draft or an audition keeps its
        // purpose and is never replaced by a current-line request.
        if (playing.purpose != PlaybackPurpose.CURRENT_LINE) return
        val request = backgroundQueue.navigate(
            BackgroundPlaybackPlan(
                lineId = playing.lineId,
                loop = playing.loop,
                speed = playing.speed,
                repeatCount = playing.repeatCount,
                gapMs = playing.gapMs,
            ),
            direction,
        ) ?: return
        previewLine(request)
    }

    override fun restoreMainIfAppropriate() {
        if (policy.state is PlaybackState.Previewing) return
        applyCommands(policy.restoreMain())
    }

    override fun activePlaybackEngine(): PlaybackEngine? = when (policy.state) {
        // Ticket 04: the session follows the audible engine; a paused pass is
        // still held by the preview engine and a waiting gap by the same one.
        is PlaybackState.Previewing -> previewEngine
        is PlaybackState.PlayingMain, is PlaybackState.MainPaused -> mainEngine
        else -> null
    }

    override fun addActiveEngineListener(listener: () -> Unit) {
        if (listener !in activeEngineListeners) activeEngineListeners += listener
    }

    override fun removeActiveEngineListener(listener: () -> Unit) {
        activeEngineListeners -= listener
    }

    override fun parkForPronunciation() {
        // Ticket 18: read the live main player before the policy decides, so the
        // parked position is the one the learner actually heard. A failed main
        // engine is idle and is not prepared, so it reports no live position.
        val liveMain = mainEngine
            ?.takeIf { mainPrepared }
            ?.let { MainPlaybackInfo(mainTrackId ?: 0L, it.positionMs(), it.isPlaying()) }
        applyCommands(policy.parkForPronunciation(liveMain))
        // Screen-owned interruptions (a pending boundary audition) belong to the
        // playback the recording just replaced.
        notifyInterruption(PlaybackInterruption.PRONUNCIATION_HANDOFF)
    }

    override fun addPlaybackInterruptionListener(listener: (PlaybackInterruption) -> Unit) {
        if (listener !in interruptionListeners) interruptionListeners += listener
    }

    override fun removePlaybackInterruptionListener(listener: (PlaybackInterruption) -> Unit) {
        interruptionListeners -= listener
    }

    private fun notifyInterruption(reason: PlaybackInterruption) {
        if (interruptionListeners.isEmpty()) return
        // Copy: a listener may cancel speech, which never changes this list, but
        // keeping the iteration stable avoids surprises from dispose callbacks.
        interruptionListeners.toList().forEach { it(reason) }
    }

    override fun resumeMain() {
        // Ticket 04: the media session's play action; the coordinator still
        // owns the main engine and the remembered recording locator.
        val paused = policy.state as? PlaybackState.MainPaused ?: return
        val uri = mainUri ?: return
        playTrack(paused.trackId, uri)
    }

    override fun submitNowPlaying(metadata: NowPlayingMetadata?) {
        // Ticket 04: song detail owns the displayed texts; the playback layer
        // only holds them for the media notification.
        nowPlayingMetadata = metadata
        publish()
    }

    override fun nowPlaying(): NowPlayingMetadata? = nowPlayingMetadata

    override fun setReaderOffScreen(offScreen: Boolean) {
        // Ticket 08: publish only so the media session re-evaluates its
        // commands; no engine is touched and no audio starts on ON_START.
        if (readerOffScreen == offScreen) return
        readerOffScreen = offScreen
        publish()
    }

    override fun isReaderOffScreen(): Boolean = readerOffScreen

    override fun release() {
        readerOffScreen = false
        // Ticket 04: notification metadata ends with the song, like the queue.
        nowPlayingMetadata = null
        applyCommands(policy.release())
        // Ticket 03: leaving the song drops the queue so no stale line can be
        // reached afterwards.
        backgroundQueue.clear()
        mainTrackId = null
        mainUri = null
        mainPrepared = false
        lastMainPositionMs = 0L
        lastPreviewRequest = null
        lastPreviewEnd = null
    }

    override fun mainPositionMs(): Long = mainEngine?.positionMs() ?: 0L

    override fun mainDurationMs(): Long = mainEngine?.durationMs() ?: 0L

    override fun seekMain(positionMs: Long) {
        val engine = mainEngine ?: return
        if (!mainPrepared || policy.state is PlaybackState.Previewing) return
        val currentTrackId = when (val current = policy.state) {
            is PlaybackState.PlayingMain -> current.trackId
            is PlaybackState.MainPaused -> current.trackId
            is PlaybackState.MainPausedForPreview -> current.trackId
            else -> return
        }
        if (currentTrackId != mainTrackId) return
        val target = positionMs.coerceAtLeast(0L).let { requested ->
            val duration = engine.durationMs()
            if (duration > 0L) requested.coerceAtMost(duration) else requested
        }
        engine.seekTo(target)
        lastMainPositionMs = target
        when (policy.state) {
            is PlaybackState.PlayingMain ->
                applyCommands(policy.onMainPlayed(currentTrackId, target))
            is PlaybackState.MainPaused,
            is PlaybackState.MainPausedForPreview,
            -> applyCommands(policy.onMainPaused(currentTrackId, target))
            else -> publish()
        }
    }

    override fun previewPositionMs(): Long? = previewEngine?.positionMs()

    override fun isMainPlaying(): Boolean = mainEngine?.isPlaying() == true

    override fun isPreviewPlaying(): Boolean = previewEngine?.isPlaying() == true

    override fun lastPreviewEndPositionMs(): Long? = lastPreviewEnd

    override fun setVolume(volume: Float) {
        this.volume = volume
        mainEngine?.setVolume(volume)
        previewEngine?.setVolume(volume)
    }

    private fun ensureMainEngine(): PlaybackEngine =
        mainEngine ?: engineFactory.create(false).also {
            it.listener = listener
            it.setVolume(volume)
            mainEngine = it
        }

    private fun applyCommands(commands: List<PlaybackCommand>) {
        commands.forEach(::execute)
        publish()
    }

    private fun execute(command: PlaybackCommand) {
        when (command) {
            is PlaybackCommand.PauseMain -> mainEngine?.let {
                it.pause()
                it.seekTo(command.positionMs)
                lastMainPositionMs = command.positionMs
            }
            is PlaybackCommand.PlayMain -> mainEngine?.let {
                it.seekTo(command.resumePositionMs)
                it.play()
            }
            is PlaybackCommand.StartPreview -> startPreviewEngine(command.request)
            PlaybackCommand.ReplayPreview -> previewEngine?.let {
                // Reuse the same engine: detach/attach never happens, so a
                // completion from the previous pass cannot reach a new pass.
                it.seekTo(0L)
                it.play()
            }
            is PlaybackCommand.SchedulePracticeGap -> {
                previewEngine?.pause()
                gapScheduler.schedule(command.waitMs) {
                    applyCommands(policy.gapElapsed(command.token))
                }
            }
            PlaybackCommand.CancelPracticeGap -> gapScheduler.cancel()
            PlaybackCommand.PausePreview -> previewEngine?.pause()
            PlaybackCommand.ResumePreview -> previewEngine?.play()
            PlaybackCommand.FinishPreview -> releasePreviewEngine()
            PlaybackCommand.ReleasePlayers -> {
                releasePreviewEngine()
                mainEngine?.release()
                mainEngine = null
            }
        }
    }

    private fun startPreviewEngine(request: PreviewRequest) {
        // Always replace the preview player: no clip is reused across lines.
        releasePreviewEngine()
        lastPreviewRequest = request
        lastPreviewEnd = null
        val engine = engineFactory.create(true)
        engine.listener = listener
        engine.setVolume(volume)
        engine.setSpeed(request.speed)
        // Policy-managed loops are counted pass by pass, so the engine plays
        // each pass once and never loops by itself. Other looping purposes keep
        // Media3's own repeat mode.
        val engineLoop = request.loop && !request.purpose.usesManagedPasses()
        engine.prepare(
            uri = request.uri,
            clip = ClipRange(startMs = request.startMs, endMs = request.endMs),
            loop = engineLoop,
        )
        engine.play()
        previewEngine = engine
    }

    private fun releasePreviewEngine() {
        // Detach before stop/release: some players deliver a final completion
        // synchronously while being torn down. That callback belongs to the
        // outgoing preview and must not finish the replacement request or add
        // a pass to a newer selection.
        val outgoing = previewEngine
        previewEngine = null
        if (outgoing != null) {
            outgoing.listener = null
            outgoing.stop()
            outgoing.release()
        }
    }

    private fun publish() {
        _state.value = policy.state
        // Ticket 04: notify even when the published state value is unchanged,
        // because a same-state preview request replaces the preview engine.
        activeEngineListeners.toList().forEach { it() }
    }
}
