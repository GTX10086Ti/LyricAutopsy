package com.lyricautopsy.app.playback

import android.content.Context
import androidx.core.app.NotificationManagerCompat

/**
 * Ticket 05: whether background continuation is actually controllable. Audio
 * only continues off screen while the media notification can be shown (on API
 * 33+ this covers the POST_NOTIFICATIONS permission) and the playback session
 * service that owns it is running.
 */
object BackgroundPlaybackAvailability {
    fun canContinue(context: Context): Boolean = canContinue(
        notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled(),
        serviceRunning = PlaybackSessionService.isRunning,
    )

    /** Pure combination of the two conditions, so JVM tests can lock the rule. */
    fun canContinue(notificationsEnabled: Boolean, serviceRunning: Boolean): Boolean =
        notificationsEnabled && serviceRunning
}
