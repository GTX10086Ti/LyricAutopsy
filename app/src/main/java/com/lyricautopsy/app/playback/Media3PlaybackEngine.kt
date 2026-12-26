package com.lyricautopsy.app.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** Builds real ExoPlayer-backed engines; the only place Android playback lives. */
class Media3PlaybackEngineFactory(
    private val context: Context,
) : PlaybackEngineFactory {
    override fun create(isPreview: Boolean): PlaybackEngine =
        Media3PlaybackEngine(context = context, isPreview = isPreview)
}

/**
 * One ExoPlayer behind [PlaybackEngine].
 *
 * A preview uses [MediaItem.ClippingConfiguration] for the line start and end,
 * so the clip boundary comes from the media item instead of a position poll.
 * Repeat mode ONE loops the clipped item; OFF plays it once.
 */
class Media3PlaybackEngine(
    context: Context,
    override val isPreview: Boolean,
) : PlaybackEngine {
    /**
     * Ticket 04: media audio focus and a local wake lock keep a playing line
     * or song audible with the screen off; focus loss follows Media3's own
     * pause/duck/resume policy.
     */
    private val player: ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            /* handleAudioFocus= */ true,
        )
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    /** Ticket 04: the media session follows this player while the engine is audible. */
    override val platformPlayer: Player
        get() = player

    override var listener: PlaybackEngineListener? = null

    init {
        player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        listener?.onEnded(this@Media3PlaybackEngine)
                    }
                }

                /**
                 * Ticket 07: a permanent AUDIOFOCUS_LOSS makes Media3 set
                 * playWhenReady=false with this reason. Transient loss keeps
                 * playWhenReady=true and only changes the playback suppression
                 * reason (or ducks the volume), so it does not reach here and
                 * Media3's own pause/duck/resume policy stays intact.
                 */
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                        listener?.onPermanentAudioFocusLoss(this@Media3PlaybackEngine)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    listener?.onError(
                        this@Media3PlaybackEngine,
                        error.errorCodeName.ifBlank { "音频无法播放" },
                    )
                }
            },
        )
    }

    override fun prepare(uri: String, clip: ClipRange?, loop: Boolean) {
        val builder = MediaItem.Builder().setUri(uri)
        if (clip != null) {
            builder.setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clip.startMs)
                    .setEndPositionMs(clip.endMs)
                    .build(),
            )
        }
        player.setMediaItem(builder.build())
        player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.prepare()
    }

    override fun play() {
        player.play()
    }

    override fun pause() {
        player.pause()
    }

    override fun stop() {
        player.stop()
    }

    override fun seekTo(positionMs: Long) {
        player.seekTo(positionMs)
    }

    override fun positionMs(): Long = player.currentPosition.coerceAtLeast(0L)

    override fun durationMs(): Long = player.duration.takeIf { it >= 0L } ?: 0L

    override fun isPlaying(): Boolean = player.isPlaying

    override fun setVolume(volume: Float) {
        player.volume = volume.coerceIn(0f, 1f)
    }

    /**
     * Playback rate changes only the player clock. The clipping configuration
     * keeps the original source timestamps, and the long-lived main player is
     * never touched, so ordinary song speed is unaffected.
     */
    override fun setSpeed(speed: Float) {
        player.playbackParameters = PlaybackParameters(speed.coerceIn(0.1f, 2f))
    }

    override fun release() {
        player.release()
    }
}
