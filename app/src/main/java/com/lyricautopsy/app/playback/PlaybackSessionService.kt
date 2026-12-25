package com.lyricautopsy.app.playback

import android.content.Context
import android.content.Intent
import androidx.media3.common.MediaMetadata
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
 */
@AndroidEntryPoint
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
class PlaybackSessionService : MediaSessionService() {
    @Inject
    lateinit var playback: PlaybackController

    private var sessionPlayer: PlaybackSessionPlayer? = null
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        // Ticket 04: notification title is the song, notification text is the
        // current line (falling back to the artist for the full song).
        setMediaNotificationProvider(PlaybackNotificationProvider(this))
        val player = PlaybackSessionPlayer(playback)
        val created = MediaSession.Builder(this, player).build()
        sessionPlayer = player
        session = created
        // Registered directly so the notification controller connects even
        // when no external MediaController is bound.
        addSession(created)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        session?.release()
        session = null
        sessionPlayer?.release()
        sessionPlayer = null
        isRunning = false
        super.onDestroy()
    }

    companion object {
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
