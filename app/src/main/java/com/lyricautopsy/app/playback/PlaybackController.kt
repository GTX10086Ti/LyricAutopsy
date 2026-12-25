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
}
