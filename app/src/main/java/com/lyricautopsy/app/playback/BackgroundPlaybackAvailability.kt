package com.lyricautopsy.app.playback

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider

/** State of the Media3 playback notification channel on API 26+. */
enum class PlaybackNotificationChannelState {
    /**
     * The channel does not exist yet: Media3 creates it with its default
     * importance when it first posts the media notification. Awaiting first
     * creation is not the same as the learner having disabled a channel.
     */
    NOT_YET_CREATED,

    /** The playback channel exists and can show notifications. */
    ENABLED,

    /** The playback channel exists but the learner disabled it. */
    BLOCKED,
}

/**
 * Ticket 05/09: whether background continuation is actually controllable. Audio
 * only continues off screen while the media notification can be shown (on API
 * 33+ this covers the POST_NOTIFICATIONS permission), the playback channel used
 * by the Media3 notification provider is not disabled, and the playback session
 * service that owns it is running.
 */
object BackgroundPlaybackAvailability {
    /** The channel used by [PlaybackNotificationProvider] (Media3's default). */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    const val PLAYBACK_CHANNEL_ID: String = DefaultMediaNotificationProvider.DEFAULT_CHANNEL_ID

    fun canContinue(context: Context): Boolean = canContinue(
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
        serviceRunning = PlaybackSessionService.isRunning,
        channelState = playbackChannelState(context),
    )

    /** Reads only the playback channel; blocked unrelated channels are ignored. */
    fun playbackChannelState(context: Context): PlaybackNotificationChannelState {
        val importance = context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(PLAYBACK_CHANNEL_ID)
            ?.importance
        return playbackChannelStateOf(
            importance?.let { mapOf(PLAYBACK_CHANNEL_ID to it) }.orEmpty(),
        )
    }

    /** Pure channel-state classification from the app's channel importances. */
    fun playbackChannelStateOf(channels: Map<String, Int>): PlaybackNotificationChannelState =
        when (channels[PLAYBACK_CHANNEL_ID]) {
            null -> PlaybackNotificationChannelState.NOT_YET_CREATED
            NotificationManager.IMPORTANCE_NONE -> PlaybackNotificationChannelState.BLOCKED
            else -> PlaybackNotificationChannelState.ENABLED
        }

    /** Pure combination of the app-wide, service and playback-channel checks. */
    fun canContinue(
        notificationsEnabled: Boolean,
        serviceRunning: Boolean,
        channelState: PlaybackNotificationChannelState = PlaybackNotificationChannelState.NOT_YET_CREATED,
    ): Boolean = notificationsEnabled && serviceRunning &&
        channelState != PlaybackNotificationChannelState.BLOCKED
}
