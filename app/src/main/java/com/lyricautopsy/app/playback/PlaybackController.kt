package com.lyricautopsy.app.playback

import kotlinx.coroutines.flow.StateFlow

/**
 * The only playback API the UI may call; composables never build a player.
 *
 * All methods must be invoked on the platform player thread (the main thread).
 */
interface PlaybackController {
    val state: StateFlow<PlaybackState>

    /** Full song from [uri]; resumes at a parked snapshot position when one exists. */
    fun playTrack(trackId: Long, uri: String)

    fun pauseMain()

    /** Pauses the main player as needed, then plays one clipped lyric line. */
    fun previewLine(
        trackId: Long,
        uri: String,
        lineId: Long,
        startMs: Long,
        endMs: Long,
        loop: Boolean,
    )

    /**
     * Overload for callers that already own a [PreviewRequest]: the fields are
     * listed once, so the request object stays the single description of a
     * line preview. Forwards to the field-based method above.
     */
    fun previewLine(request: PreviewRequest) {
        previewLine(
            trackId = request.trackId,
            uri = request.uri,
            lineId = request.lineId,
            startMs = request.startMs,
            endMs = request.endMs,
            loop = request.loop,
        )
    }

    /**
     * Retries the full song after a main-player failure. A failed player is
     * idle, so this prepares the media again before seeking back to the parked
     * position and playing; a plain resume would stay silent.
     */
    fun retryMain(uri: String)

    /** Replays the most recent line preview after a PREVIEW-stage failure. */
    fun retryPreview()

    /** Stops and releases the preview player; the main player stays parked. */
    fun stopPreview()

    /**
     * Ticket 02: pauses the current clipped preview without losing its pass,
     * loop plan or parked full-song position. Follows the same main-thread
     * contract as every other method here.
     */
    fun pausePreview() = Unit

    /**
     * Ticket 02: resumes a paused preview from the same pass. Never restarts
     * the pass, never adds one and never resumes the full song.
     */
    fun resumePreview() = Unit

    /**
     * Ticket 03: song detail submits the playable line queue for background
     * previous/next navigation. A new submission replaces the previous queue
     * wholesale, never merges; null drops it. In-memory only, dropped on
     * [release], and the same main-thread contract as every other method here.
     */
    fun submitBackgroundQueue(queue: BackgroundLineQueue?) = Unit

    /** Ticket 03: steps to the next playable line, carrying over the loop plan. */
    fun playNextLine() = Unit

    /** Ticket 03: steps to the previous playable line, carrying over the loop plan. */
    fun playPreviousLine() = Unit

    /** Explicit "resume full song": only when it was playing before the preview. */
    fun restoreMainIfAppropriate()

    /**
     * Ticket 04: the engine the system media session should follow right now:
     * the preview engine while a line is played, held or paused, the main
     * engine while the full song is playing or paused, and null when no audio
     * is active. The coordinator stays the only owner of the engines.
     */
    fun activePlaybackEngine(): PlaybackEngine? = null

    /**
     * Ticket 04: called on the main thread whenever the active engine may have
     * changed, including a same-state replacement of the preview engine. Lets
     * the thin media session shell follow ownership changes without polling.
     */
    fun addActiveEngineListener(listener: () -> Unit) = Unit

    fun removeActiveEngineListener(listener: () -> Unit) = Unit

    /**
     * Ticket 04: resumes the paused full song from its paused position using
     * the recording remembered from the last [playTrack]/[retryMain]. No-op
     * unless the full song is paused; used by the session's play action.
     */
    fun resumeMain() = Unit

    /**
     * Ticket 04: song title, artist and line texts shown by the media
     * notification. Submitted by song detail; null drops it. In-memory only,
     * dropped on [release], same main-thread contract as every other method.
     */
    fun submitNowPlaying(metadata: NowPlayingMetadata?) = Unit

    /** Ticket 04: the submitted notification metadata, or null when none. */
    fun nowPlaying(): NowPlayingMetadata? = null

    /** Stops everything and frees both players; safe to call twice. */
    fun release()

    fun mainPositionMs(): Long

    /** Duration of the prepared main song, or zero while unknown. */
    fun mainDurationMs(): Long = 0L

    /** Seek the full song without changing whether it is playing. */
    fun seekMain(positionMs: Long) = Unit

    fun previewPositionMs(): Long?

    fun isMainPlaying(): Boolean

    fun isPreviewPlaying(): Boolean

    /** Position reached when the last preview ended; null until one ended. */
    fun lastPreviewEndPositionMs(): Long?

    /** Quiet playback, used by instrumented tests so no audio is required. */
    fun setVolume(volume: Float)

    /**
     * Ticket 08: whether the reader is off screen. Song detail sets this on
     * lifecycle ON_STOP/ON_START; the media session combines it with
     * [BackgroundPlaybackAvailability] to withdraw controls when no
     * notification can be shown. Interface defaults keep test fakes compiling.
     */
    fun setReaderOffScreen(offScreen: Boolean) = Unit

    /** Ticket 08: the last foreground/background state reported by the reader. */
    fun isReaderOffScreen(): Boolean = false

    /**
     * Ticket 18: the latest visible headword recording is actually ready, so
     * foreground speech takes the audio. Parks the full song at the position it
     * must resume from, ends an active or paused line with its queued practice
     * gap and releases the preview player. Nothing resumes the song afterwards:
     * only an explicit play/resume does.
     */
    fun parkForPronunciation() = Unit

    /**
     * Ticket 18: called on the main thread just before playback the learner
     * started through the app, the notification or the headphones. A foreground
     * headword recording cancels itself here, before the song reaches the
     * output, so the two can never overlap.
     */
    fun addPlaybackInterruptionListener(listener: (PlaybackInterruption) -> Unit) = Unit

    fun removePlaybackInterruptionListener(listener: (PlaybackInterruption) -> Unit) = Unit
}
