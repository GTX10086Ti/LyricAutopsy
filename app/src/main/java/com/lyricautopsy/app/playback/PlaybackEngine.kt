package com.lyricautopsy.app.playback

/** Media3 clipping range: sentence-level precision, never sample-level. */
data class ClipRange(
    val startMs: Long,
    val endMs: Long,
)

/** Callbacks the coordinator needs; deliberately not a position callback. */
interface PlaybackEngineListener {
    fun onEnded(engine: PlaybackEngine)

    fun onError(engine: PlaybackEngine, message: String)
}

/**
 * Minimal player seam. Keeping it this small lets the coordinator be unit
 * tested with a fake engine, while [Media3PlaybackEngine] is the only class
 * that talks to ExoPlayer.
 */
interface PlaybackEngine {
    val isPreview: Boolean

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
