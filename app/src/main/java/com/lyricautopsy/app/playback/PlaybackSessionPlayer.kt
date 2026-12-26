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
    private val backgroundAvailable: () -> Boolean = { true },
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
        val state = coordinator.state.value
        val presentation = playbackSessionPresentation(
            state = state,
            nowPlaying = coordinator.nowPlaying(),
        )
        val builder = State.Builder().setAvailableCommands(availableCommandsFor(state))
        if (!presentation.active || !mayControl(state)) {
            // Media3 hides the notification while the playlist is empty and the
            // playback state is idle. Off screen without a notification or
            // service, the session also withdraws Play so a late controller or
            // headphone command cannot restart uncontrollable audio.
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
        val state = coordinator.state.value
        // Ticket 08: reject a command that arrives after the unavailable
        // fallback, without touching the parked position.
        if (!mayControl(state)) return Futures.immediateVoidFuture()
        when (state) {
            is PlaybackState.Previewing ->
                if (playWhenReady) coordinator.resumePreview() else coordinator.pausePreview()
            is PlaybackState.PlayingMain -> if (!playWhenReady) coordinator.pauseMain()
            is PlaybackState.MainPaused -> if (playWhenReady) coordinator.resumeMain()
            else -> Unit
        }
        followActiveEngine()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        // Ticket 06: previous/next line arrive from the headphone keys and the
        // notification's line controls. The session exposes one stable item, so
        // Media3 has no adjacent item to move to and routes both the
        // seek-to-next/previous and the media-item variants here. The
        // coordinator's background queue owns the actual line navigation and
        // leaves everything untouched at either boundary; no position inside the
        // line is ever seeked.
        if (!mayControl(coordinator.state.value)) return Futures.immediateVoidFuture()
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            -> coordinator.playNextLine()
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            -> coordinator.playPreviousLine()
            else -> return Futures.immediateVoidFuture()
        }
        // The coordinator publishes a new preview synchronously, so the
        // ownership listener already follows the replacement engine and
        // refreshes the state; the completed future makes SimpleBasePlayer read
        // the new coordinator state as well. At a boundary nothing published,
        // so the state and the playing engine stay untouched.
        return Futures.immediateVoidFuture()
    }

    /** Ticket 08: lets the hosting service refresh commands when availability changes. */
    fun refreshState() = invalidateState()

    override fun handleRelease(): ListenableFuture<*> {
        coordinator.removeActiveEngineListener(ownershipChanged)
        observedPlatformPlayer?.removeListener(engineEvents)
        observedPlatformPlayer = null
        return Futures.immediateVoidFuture()
    }

    /** Ticket 08: applies the background decision to commands arriving off screen. */
    private fun mayControl(state: PlaybackState): Boolean =
        BackgroundPlaybackPolicy.mayControlOffScreen(
            state = state,
            offScreen = coordinator.isReaderOffScreen(),
            backgroundAvailable = backgroundAvailable(),
        )

    /**
     * Ticket 06/08: nothing but release while no audio is active or while the
     * reader is off screen without a controllable background, so no controller
     * or notification can offer a control for silent audio; play/pause for the
     * full song; and play/pause plus previous/next line only while a line is
     * previewed, where the background queue navigation applies.
     */
    private fun availableCommandsFor(state: PlaybackState): Player.Commands {
        if (!mayControl(state)) return IDLE_COMMANDS
        return when (state) {
            // Ticket 06: previous/next line belong to the reader's current line
            // only; practice and audition previews keep play/pause and are never
            // stepped through the background queue.
            is PlaybackState.Previewing ->
                if (state.purpose == PlaybackPurpose.CURRENT_LINE) LINE_COMMANDS else SONG_COMMANDS
            is PlaybackState.PlayingMain, is PlaybackState.MainPaused -> SONG_COMMANDS
            PlaybackState.Idle,
            is PlaybackState.MainPausedForPreview,
            is PlaybackState.Error,
            -> IDLE_COMMANDS
        }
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

        /** No active audio: nothing can be played, paused or skipped. */
        val IDLE_COMMANDS: Player.Commands = Player.Commands.Builder()
            .add(Player.COMMAND_RELEASE)
            .build()

        /**
         * Ticket 04: play/pause plus the read-only getters the notification
         * needs for the full song. There is no current line to step through, so
         * the notification offers no previous/next line for the full song.
         */
        val SONG_COMMANDS: Player.Commands = Player.Commands.Builder()
            .add(Player.COMMAND_PLAY_PAUSE)
            .add(Player.COMMAND_GET_TIMELINE)
            .add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
            .add(Player.COMMAND_GET_METADATA)
            .add(Player.COMMAND_RELEASE)
            .build()

        /**
         * Ticket 06: while a line is previewed the notification adds previous
         * and next line. Media3's default provider shows those two buttons for
         * COMMAND_SEEK_TO_PREVIOUS/NEXT, and both the notification actions and
         * the headphone keys reach the coordinator's queue navigation; seeking
         * inside the line stays absent.
         */
        val LINE_COMMANDS: Player.Commands = SONG_COMMANDS.buildUpon()
            .add(Player.COMMAND_SEEK_TO_PREVIOUS)
            .add(Player.COMMAND_SEEK_TO_NEXT)
            .build()
    }
}
