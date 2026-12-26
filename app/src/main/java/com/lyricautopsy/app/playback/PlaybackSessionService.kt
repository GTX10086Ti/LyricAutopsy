package com.lyricautopsy.app.playback

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Ticket 04: thin system shell around the single playback coordinator.
 *
 * The service hosts one [MediaSession] whose player delegates to the
 * coordinator; it never creates, owns or releases the main or preview engine.
 * The coordinator stays the only owner of the players and the only source of
 * playback state. All session work runs on the main thread (the session
 * player's application looper), which is the thread the coordinator already
 * requires, so the existing threading contract is unchanged.
 *
 * Media3 shows the media notification only while the session player exposes a
 * non-idle item: the song while playing or paused and the current line while
 * playing, held or paused. Idle, parked and error states expose no item, so no
 * notification is left behind for audio that is not playing.
 *
 * Ticket 06: tapping the notification opens [com.lyricautopsy.app.MainActivity]
 * through the session activity, which carries the song and current line
 * identity the notification is showing. The activity is refreshed whenever the
 * coordinator publishes a new song or line.
 */
@AndroidEntryPoint
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackSessionService : MediaSessionService() {
    @Inject
    lateinit var playback: PlaybackController

    private var sessionPlayer: PlaybackSessionPlayer? = null
    private var session: MediaSession? = null
    private var sessionEntryPoint: PlaybackSessionEntryPoint? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Ticket 08: POST_NOTIFICATIONS changes and channel blocking do not deliver
     * a reliable broadcast to a background service. Watching the boolean
     * availability once a second lets the session restore or withdraw its
     * controls promptly without ever starting audio by itself.
     *
     * A true -> false transition while the reader is off screen must also apply
     * the unavailable fallback that the reader's ON_STOP applies when leaving
     * the foreground: without a notification or service, the engine must not
     * keep sounding silently after the controls are withdrawn.
     */
    private var lastBackgroundAvailable = false
    private val availabilityWatcher = object : Runnable {
        override fun run() {
            val available = BackgroundPlaybackAvailability.canContinue(this@PlaybackSessionService)
            if (available != lastBackgroundAvailable) {
                lastBackgroundAvailable = available
                if (!available && playback.isReaderOffScreen()) {
                    stopUncontrollableAudio()
                }
                sessionPlayer?.refreshState()
            }
            mainHandler.postDelayed(this, AVAILABILITY_CHECK_MS)
        }
    }

    /**
     * Same unavailable fallback as [com.lyricautopsy.app.library.TrackDetailUi]'s
     * ON_STOP, without touching the reader's lifecycle rules: park the full song
     * at its position or stop the current line (which cancels a scheduled gap
     * and preserves the parked song position). The coordinator remains the only
     * engine owner; restoring availability never resumes audio automatically.
     */
    private fun stopUncontrollableAudio() {
        when (playback.state.value) {
            is PlaybackState.PlayingMain -> playback.pauseMain()
            is PlaybackState.Previewing -> playback.stopPreview()
            else -> Unit
        }
    }

    /**
     * Ticket 06: called on the main thread whenever the coordinator publishes a
     * state or metadata change. The activity update is posted rather than run
     * inline: a previous/next command arrives while Media3 is already inside a
     * controller command, and updating the session activity from inside that
     * callback would interleave with the controller callbacks that refresh the
     * notification. Posting keeps the session activity one main-loop turn ahead
     * of the notification rebuild it belongs to.
     */
    private val contentChanged: () -> Unit = {
        mainHandler.post { updateSessionActivity() }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        // Ticket 04: notification title is the song, notification text is the
        // current line (falling back to the artist for the full song).
        setMediaNotificationProvider(PlaybackNotificationProvider(this))
        val initialEntryPoint = currentEntryPoint()
        sessionEntryPoint = initialEntryPoint
        playback.addActiveEngineListener(contentChanged)
        val player = PlaybackSessionPlayer(playback) {
            BackgroundPlaybackAvailability.canContinue(this)
        }
        lastBackgroundAvailable = BackgroundPlaybackAvailability.canContinue(this)
        mainHandler.post(availabilityWatcher)
        val created = MediaSession.Builder(this, player)
            // Ticket 06: a tap opens that song with that line selected.
            .setSessionActivity(PlaybackSessionEntry.pendingIntent(this, initialEntryPoint))
            // Ticket 06: a single headphone click pauses or resumes the line.
            .setCallback(HeadsethookPlayPauseCallback(player))
            .build()
        sessionPlayer = player
        session = created
        // Registered directly so the notification controller connects even
        // when no external MediaController is bound.
        addSession(created)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        playback.removeActiveEngineListener(contentChanged)
        mainHandler.removeCallbacksAndMessages(null)
        session?.release()
        session = null
        sessionPlayer?.release()
        sessionPlayer = null
        sessionEntryPoint = null
        isRunning = false
        super.onDestroy()
    }

    private fun currentEntryPoint(): PlaybackSessionEntryPoint? =
        playbackSessionEntryPoint(playback.state.value, playback.nowPlaying())

    private fun updateSessionActivity() {
        val currentSession = session ?: return
        val current = currentEntryPoint()
        if (current == sessionEntryPoint) return
        sessionEntryPoint = current
        currentSession.setSessionActivity(PlaybackSessionEntry.pendingIntent(this, current))
    }

    companion object {
        /** How often the session checks whether background availability changed. */
        private const val AVAILABILITY_CHECK_MS = 1_000L

        /**
         * Ticket 05: true while the session service exists and can host
         * playback. The background policy never continues audio without it.
         */
        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * Ticket 04: makes sure the session service exists while the app is in
         * front. Starting it is idempotent and does not itself post a
         * notification; Media3 only promotes it while audio is playing.
         */
        fun start(context: Context) {
            context.startService(Intent(context, PlaybackSessionService::class.java))
        }
    }
}

/**
 * Ticket 04: the default media notification names the song in its title and
 * shows the current line as its text; the full song falls back to the artist.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private class PlaybackNotificationProvider(context: Context) :
    DefaultMediaNotificationProvider(context) {
    override fun getNotificationContentText(metadata: MediaMetadata): CharSequence? =
        metadata.subtitle ?: super.getNotificationContentText(metadata)
}

/**
 * Ticket 06: a single headphone click is [KeyEvent.KEYCODE_HEADSETHOOK]. With
 * the media notification controller connected, Media3 1.4.1 only maps that key
 * to a double-tap "next line" and drops the single click, so the hook is routed
 * here through the session player's own play/pause path — the same resumable
 * pause/resume the notification and [KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE] use.
 * Other keys stay with Media3, and the key is not consumed while no audio is
 * active, so nothing answers for silent playback.
 *
 * Callbacks arrive on the application handler, the main thread the coordinator
 * and the session player already require.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private class HeadsethookPlayPauseCallback(
    private val player: PlaybackSessionPlayer,
) : MediaSession.Callback {
    override fun onMediaButtonEvent(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
        mediaButtonIntent: Intent,
    ): Boolean {
        val keyEvent = keyEventOf(mediaButtonIntent) ?: return false
        if (keyEvent.action != KeyEvent.ACTION_DOWN || keyEvent.repeatCount != 0) return false
        if (keyEvent.keyCode != KeyEvent.KEYCODE_HEADSETHOOK) return false
        if (!player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) return false
        player.playWhenReady = !player.playWhenReady
        return true
    }

    @Suppress("DEPRECATION")
    private fun keyEventOf(intent: Intent): KeyEvent? =
        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
}
