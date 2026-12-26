package com.lyricautopsy.app.playback

import androidx.media3.common.Player

/** Media3 clipping range: sentence-level precision, never sample-level. */
data class ClipRange(
    val startMs: Long,
    val endMs: Long,
)

/** Callbacks the coordinator needs; deliberately not a position callback. */
interface PlaybackEngineListener {
    fun onEnded(engine: PlaybackEngine)

    fun onError(engine: PlaybackEngine, message: String)

    /**
     * Ticket 07: another app took audio focus permanently and the engine paused
     * itself. Transient suppression and ducking stay with Media3 and never
     * arrive here, so they keep its own resume/duck behaviour.
     */
    fun onPermanentAudioFocusLoss(engine: PlaybackEngine) = Unit
}

/**
 * Minimal player seam. Keeping it this small lets the coordinator be unit
 * tested with a fake engine, while [Media3PlaybackEngine] is the only class
 * that talks to ExoPlayer.
 */
interface PlaybackEngine {
    val isPreview: Boolean

    /**
     * Ticket 04: the platform player behind this engine, or null for test
     * engines. The media session only reads and observes it; the coordinator
     * remains the only owner of the engine and its lifetime.
     */
    val platformPlayer: Player?
        get() = null

    var listener: PlaybackEngineListener?

    fun prepare(uri: String, clip: ClipRange?, loop: Boolean)

    fun play()

    fun pause()

    fun stop()

    fun seekTo(positionMs: Long)

    fun positionMs(): Long

    fun durationMs(): Long = 0L

    fun isPlaying(): Boolean

    fun setVolume(volume: Float)

    /** Playback rate for a preview engine; source clip times stay unscaled. */
    fun setSpeed(speed: Float) = Unit

    fun release()
}

fun interface PlaybackEngineFactory {
    /** A preview engine is short-lived; the main engine is long-lived. */
    fun create(isPreview: Boolean): PlaybackEngine
}
