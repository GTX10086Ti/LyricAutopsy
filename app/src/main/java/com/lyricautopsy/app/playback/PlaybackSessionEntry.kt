package com.lyricautopsy.app.playback

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.lyricautopsy.app.MainActivity

/**
 * Ticket 06: the activity entry point the media notification's tap opens.
 *
 * The intent names the song and, when a line is playing, the line, so the app
 * can open that exact passage through the same reader deep link that search
 * and review already use. One request code with FLAG_UPDATE_CURRENT keeps only
 * the latest song/line: a tap always lands on what the notification shows now.
 */
object PlaybackSessionEntry {
    const val EXTRA_TRACK_ID = "com.lyricautopsy.app.playback.extra.TRACK_ID"
    const val EXTRA_LINE_ID = "com.lyricautopsy.app.playback.extra.LINE_ID"

    private const val REQUEST_CODE = 6060

    /** Explicit intent for [MainActivity], delivered cold or to a singleTop instance. */
    fun intent(context: Context, entryPoint: PlaybackSessionEntryPoint): Intent =
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_TRACK_ID, entryPoint.trackId)
            .apply {
                entryPoint.lineId?.let { putExtra(EXTRA_LINE_ID, it) }
            }

    /**
     * Song and line requested by a tap on the notification, or null for any
     * other launch of the activity (launcher, restored task, ordinary intent).
     */
    fun parse(intent: Intent?): PlaybackSessionEntryPoint? {
        val from = intent ?: return null
        val trackId = from.getLongExtra(EXTRA_TRACK_ID, 0L)
        if (trackId <= 0L) return null
        val lineId = from.getLongExtra(EXTRA_LINE_ID, 0L).takeIf { it > 0L }
        return PlaybackSessionEntryPoint(trackId = trackId, lineId = lineId)
    }

    /**
     * Immutable PendingIntent for the session's activity. With [entryPoint]
     * null the app only comes to the front: no stale song or line is carried
     * when there is no active playback.
     */
    fun pendingIntent(context: Context, entryPoint: PlaybackSessionEntryPoint?): PendingIntent {
        val intent = if (entryPoint != null) {
            intent(context, entryPoint)
        } else {
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
