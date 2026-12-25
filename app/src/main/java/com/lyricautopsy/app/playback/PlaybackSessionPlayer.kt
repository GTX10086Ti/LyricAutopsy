package com.lyricautopsy.app.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Ticket 04: the single [Player] the system media session talks to.
 *
 * It never creates, owns or releases a player. It reads the coordinator's
 * current state and the engine that is audible right now, and routes play and
 * pause back to the coordinator's own methods (including the resumable preview
 * pause from Ticket 02). While the full song or a line is active the underlying
 * engine's platform player is observed only so position and completion changes
 * refresh the session state.
 *
 * Threading: built with the main looper, which is the coordinator's player
 * thread, so every session callback already arrives where the coordinator
 * requires it and no cross-thread messaging is introduced.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackSessionPlayer(
    private val coordinator: PlaybackController,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private var observedPlatformPlayer: Player? = null

    private val engineEvents = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            invalidateState()
        }
    }

    private val ownershipChanged: () -> Unit = {
        followActiveEngine()
        invalidateState()
    }

    init {
        coordinator.addActiveEngineListener(ownershipChanged)
        followActiveEngine()
    }

    override fun getState(): State {
        val presentation = playbackSessionPresentation(
            state = coordinator.state.value,
            nowPlaying = coordinator.nowPlaying(),
        )
        val builder = State.Builder().setAvailableCommands(AVAILABLE_COMMANDS)
        if (!presentation.active) {
            // Media3 hides the notification while the playlist is empty and the
            // playback state is idle.
            return builder
                .setPlaybackState(Player.STATE_IDLE)
                .setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaylist(emptyList())
                .build()
        }
        val engine = coordinator.activePlaybackEngine()
        val durationMs = engine?.durationMs() ?: 0L
        val positionMs = (engine?.positionMs() ?: 0L).let { position ->
            if (durationMs > 0L) position.coerceIn(0L, durationMs) else position.coerceAtLeast(0L)
        }
        val metadata = MediaMetadata.Builder()
            .setTitle(presentation.title)
            .setArtist(presentation.artist)
            // The notification shows the current line as its content text;
            // the provider falls back to the artist when no line is playing.
            .setSubtitle(presentation.lineText)
            .build()
        val item = MediaItemData.Builder(ITEM_UID)
            .setMediaItem(MediaItem.Builder().setMediaId(presentation.mediaId).build())
            .setMediaMetadata(metadata)
            .setIsSeekable(false)
            .setDurationUs(if (durationMs > 0L) Util.msToUs(durationMs) else C.TIME_UNSET)
            .build()
        return builder
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(presentation.playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaylist(listOf(item))
            .setCurrentMediaItemIndex(0)
            .setContentPositionMs(positionMs)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        // Session callbacks run on the main looper, the coordinator's thread.
        when (val state = coordinator.state.value) {
            is PlaybackState.Previewing ->
                if (playWhenReady) coordinator.resumePreview() else coordinator.pausePreview()
            is PlaybackState.PlayingMain -> if (!playWhenReady) coordinator.pauseMain()
            is PlaybackState.MainPaused -> if (playWhenReady) coordinator.resumeMain()
            else -> Unit
        }
        followActiveEngine()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        coordinator.removeActiveEngineListener(ownershipChanged)
        observedPlatformPlayer?.removeListener(engineEvents)
        observedPlatformPlayer = null
        return Futures.immediateVoidFuture()
    }

    /** Follows a change of ownership between the main and preview engines. */
    private fun followActiveEngine() {
        val next = coordinator.activePlaybackEngine()?.platformPlayer
        if (next === observedPlatformPlayer) return
        observedPlatformPlayer?.removeListener(engineEvents)
        observedPlatformPlayer = next
        next?.addListener(engineEvents)
    }

    private companion object {
        /** One stable timeline item; the line identity travels in the media id. */
        const val ITEM_UID = "lyricautopsy-playback"

        /**
         * Ticket 04: only play/pause plus the read-only getters the notification
         * needs. Seeking and previous/next are deliberately absent until later
         * tickets add them.
         */
        val AVAILABLE_COMMANDS: Player.Commands = Player.Commands.Builder()
            .add(Player.COMMAND_PLAY_PAUSE)
            .add(Player.COMMAND_GET_TIMELINE)
            .add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
            .add(Player.COMMAND_GET_METADATA)
            .add(Player.COMMAND_RELEASE)
            .build()
    }
}
