package com.lyricautopsy.app.pronunciation

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import com.lyricautopsy.app.playback.PlaybackController

/** Ticket 22: preview boundary for a not-yet-saved audio URI pick. */
interface PersonalAudioPreviewer {
    fun preview(
        uriString: String,
        onSpeaking: () -> Unit = {},
        onFinished: () -> Unit = {},
        onFailed: (String) -> Unit = {},
    )

    fun stop()
}

/**
 * Ticket 22: foreground preview of a not-yet-saved personal audio pick. Cancelling
 * the creation form, picking a replacement file or starting a new preview stops
 * and releases the previous player without writing storage. Song playback is
 * parked before the preview sounds so the two never overlap.
 */
class PersonalAudioUriPreview(
    private val context: Context,
    private val playback: PlaybackController? = null,
) : PersonalAudioPreviewer {
    private var player: MediaPlayer? = null

    override fun preview(
        uriString: String,
        onSpeaking: () -> Unit,
        onFinished: () -> Unit,
        onFailed: (String) -> Unit,
    ) {
        stop()
        val mediaPlayer = MediaPlayer()
        player = mediaPlayer
        try {
            mediaPlayer.setDataSource(context, Uri.parse(uriString))
            mediaPlayer.setOnPreparedListener { prepared ->
                if (player !== prepared) return@setOnPreparedListener
                onSpeaking()
                playback?.parkForPronunciation()
                if (player !== prepared) return@setOnPreparedListener
                runCatching { prepared.start() }.onFailure {
                    if (player === prepared) {
                        stop()
                        onFailed("无法播放所选音频")
                    }
                }
            }
            mediaPlayer.setOnCompletionListener { completed ->
                if (player !== completed) return@setOnCompletionListener
                onFinished()
                stop()
            }
            mediaPlayer.setOnErrorListener { errored, _, _ ->
                if (player === errored) {
                    stop()
                    onFailed("无法播放所选音频")
                }
                true
            }
            mediaPlayer.prepareAsync()
        } catch (exception: RuntimeException) {
            if (player === mediaPlayer) {
                stop()
                onFailed(
                    exception.message?.takeIf { it.isNotBlank() } ?: "无法播放所选音频",
                )
            }
        }
    }

    override fun stop() {
        val current = player ?: return
        player = null
        runCatching { current.stop() }
        runCatching { current.release() }
    }
}
