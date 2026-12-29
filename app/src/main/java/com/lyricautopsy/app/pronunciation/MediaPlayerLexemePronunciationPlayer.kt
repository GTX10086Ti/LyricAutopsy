package com.lyricautopsy.app.pronunciation

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import java.io.File

/**
 * Ticket 18: prepares one private recording without sounding it and plays it
 * exactly once when the coordinator has parked the song for it.
 *
 * Readiness is the decoder's: [MediaPlayer.prepareAsync] must accept the file
 * before [LexemePronunciationPlayerListener.onReady] fires, so a corrupt or
 * vanished file fails before anything is paused. Every stop detaches the
 * platform listeners first, so a completion or error delivered by a replaced
 * player can never reach the current request.
 */
class MediaPlayerLexemePronunciationPlayer(
    context: Context,
    private val gate: PronunciationAudioGate = AndroidPronunciationAudioGate(context.applicationContext),
) : LexemePronunciationPlayer {
    private var current: MediaPlayer? = null
    private var listener: LexemePronunciationPlayerListener? = null
    private var prepared = false

    private val gateListener = object : PronunciationAudioGate.Listener {
        override fun onLost() {
            // Stop first: no remaining sample may reach another output.
            val outgoing = listener
            stop()
            outgoing?.onInterrupted("音频输出或焦点已中断")
        }
    }

    override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
        this.listener = listener
        if (!file.isFile || !file.canRead()) {
            stop()
            listener.onFailed("该录音文件不可用")
            return
        }
        // Watch the output from preparation on, but take no focus yet: a word
        // being decoded must not pause the song by itself.
        gate.startWatching(gateListener)
        val player = MediaPlayer()
        current = player
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            player.setDataSource(file.absolutePath)
            player.setOnPreparedListener {
                prepared = true
                this.listener?.onReady()
            }
            player.setOnCompletionListener { this.listener?.onCompleted() }
            player.setOnErrorListener { _, _, _ ->
                val outgoing = this.listener
                stop()
                outgoing?.onFailed("该录音无法解码")
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            val outgoing = this.listener
            stop()
            outgoing?.onFailed("该录音无法解码")
        }
    }

    override fun arm(): Boolean {
        val player = current ?: return false
        if (!prepared) return false
        if (!gate.acquireFocus()) return false
        // Pin the output the learner is already using, so the word can never
        // drift to the loudspeaker between the handoff and the first sample.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            gate.preferredOutputDevice()?.let { runCatching { player.setPreferredDevice(it) } }
        }
        return true
    }

    override fun start(): Boolean {
        val player = current ?: return false
        if (!prepared) return false
        return try {
            player.start()
            true
        } catch (_: Exception) {
            val outgoing = listener
            stop()
            outgoing?.onFailed("无法播放该录音")
            false
        }
    }

    override fun stop() {
        val outgoing = current
        current = null
        prepared = false
        listener = null
        if (outgoing != null) {
            // Detach before stop/release: some players deliver a final
            // completion while being torn down, and it belongs to a request
            // that has already been replaced.
            runCatching { outgoing.setOnPreparedListener(null) }
            runCatching { outgoing.setOnCompletionListener(null) }
            runCatching { outgoing.setOnErrorListener(null) }
            runCatching { outgoing.stop() }
            runCatching { outgoing.release() }
        }
        gate.release()
    }
}
