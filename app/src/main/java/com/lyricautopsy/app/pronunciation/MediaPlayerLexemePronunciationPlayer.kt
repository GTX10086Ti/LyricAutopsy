package com.lyricautopsy.app.pronunciation

import android.media.MediaPlayer
import java.io.File

/**
 * Ticket 17: plays one private recording once through the platform decoder.
 * A tap always restarts the file from the beginning; completion and errors
 * release the player so nothing is left holding the output.
 */
class MediaPlayerLexemePronunciationPlayer : LexemePronunciationPlayer {
    private var current: MediaPlayer? = null

    override fun play(file: File): Boolean {
        if (!file.isFile || !file.canRead()) return false
        stop()
        val player = MediaPlayer()
        return try {
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { stop() }
            player.setOnErrorListener { _, _, _ ->
                stop()
                true
            }
            player.prepare()
            player.start()
            current = player
            true
        } catch (_: Exception) {
            runCatching { player.release() }
            false
        }
    }

    override fun stop() {
        val player = current ?: return
        current = null
        runCatching { player.stop() }
        runCatching { player.release() }
    }
}
