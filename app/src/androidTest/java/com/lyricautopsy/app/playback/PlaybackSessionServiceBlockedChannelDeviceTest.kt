package com.lyricautopsy.app.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.Player
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.di.BaselineContentModule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 09: app-wide notification permission alone does not prove the media
 * notification can be shown. With POST_NOTIFICATIONS granted, blocking only the
 * Media3 playback channel must trigger the unavailable fallback for both the
 * full song and the current line, including later resume attempts. Restoring
 * the channel brings normal off-screen playback back.
 */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class PlaybackSessionServiceBlockedChannelDeviceTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var playback: PlaybackController

    private lateinit var context: Context
    private lateinit var notificationManager: NotificationManager
    private lateinit var wavFile: File
    private var controller: MediaController? = null

    @Before
    fun setUp() {
        hiltRule.inject()
        context = InstrumentationRegistry.getInstrumentation().targetContext
        notificationManager = context.getSystemService(NotificationManager::class.java)
        assertTrue(
            "POST_NOTIFICATIONS must be granted for this check",
            NotificationManagerCompat.from(context).areNotificationsEnabled(),
        )
        wavFile = File(context.cacheDir, "t09-blocked-channel-tone.wav")
        writeToneWav(wavFile, durationMs = 8_000)
        onMain { playback.setVolume(0f) }
        context.startService(Intent(context, PlaybackSessionService::class.java))
        awaitUntil("the playback service is running") { PlaybackSessionService.isRunning }
        val token = SessionToken(
            context,
            ComponentName(context, PlaybackSessionService::class.java),
        )
        controller = MediaController.Builder(context, token)
            .buildAsync()
            .get(15, TimeUnit.SECONDS)
        onMain {
            playback.submitNowPlaying(
                NowPlayingMetadata(
                    trackId = TRACK,
                    title = SONG_TITLE,
                    artist = ARTIST,
                    lines = mapOf(LINE_1 to CURRENT_LINE),
                ),
            )
        }
        // Media3 creates the playback channel when it first posts the media
        // notification. Play briefly so the channel exists before blocking it.
        onMain { playback.playTrack(TRACK, uri()) }
        awaitUntil("the playback channel is created by Media3") {
            notificationManager.getNotificationChannel(BackgroundPlaybackAvailability.PLAYBACK_CHANNEL_ID) != null &&
                currentNotification() != null
        }
        onMain { playback.pauseMain() }
    }

    @After
    fun tearDown() {
        onMain { controller?.release() }
        controller = null
        onMain { playback.release() }
        context.stopService(Intent(context, PlaybackSessionService::class.java))
        awaitUntil("the playback service stops") { !PlaybackSessionService.isRunning }
        // If Android kept a user-locked blocked importance, remove the channel
        // so Media3 recreates it with its default importance on the next
        // notification and later tests start clean.
        if (notificationManager.getNotificationChannel(PLAYBACK_CHANNEL_ID)?.importance !=
            NotificationManager.IMPORTANCE_LOW
        ) {
            notificationManager.deleteNotificationChannel(PLAYBACK_CHANNEL_ID)
        }
        notificationManager.deleteNotificationChannel(UNRELATED_CHANNEL_ID)
        Thread.sleep(1_200L)
        wavFile.delete()
    }

    @Test
    fun blockedPlaybackChannelStopsSongAndCurrentLineAndRestoresNormalPlayback() {
        assertEquals(
            NotificationManager.IMPORTANCE_LOW,
            notificationManager.getNotificationChannel(PLAYBACK_CHANNEL_ID)?.importance,
        )
        assertTrue(BackgroundPlaybackAvailability.canContinue(context))

        // A blocked unrelated channel leaves the playback channel and app-wide
        // availability untouched.
        notificationManager.deleteNotificationChannel(UNRELATED_CHANNEL_ID)
        notificationManager.createNotificationChannel(
            NotificationChannel(UNRELATED_CHANNEL_ID, "Unrelated", NotificationManager.IMPORTANCE_NONE),
        )
        assertEquals(
            NotificationManager.IMPORTANCE_NONE,
            notificationManager.getNotificationChannel(UNRELATED_CHANNEL_ID)?.importance,
        )
        assertEquals(
            PlaybackNotificationChannelState.ENABLED,
            BackgroundPlaybackAvailability.playbackChannelState(context),
        )
        assertTrue("a blocked unrelated channel must not affect playback", BackgroundPlaybackAvailability.canContinue(context))
        onMain {
            playback.setReaderOffScreen(true)
            playback.playTrack(TRACK, uri())
        }
        awaitUntil("off-screen song plays with an unrelated channel blocked") {
            onMain { playback.mainPositionMs() } >= 400L
        }
        assertTrue(onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) })
        onMain {
            playback.pauseMain()
            playback.setReaderOffScreen(false)
        }

        // Full song: block only the playback channel while the song plays in
        // the foreground, then leave the reader. Android promotes a blocked
        // channel back to IMPORTANCE_LOW when a foreground-service notification
        // is posted, so blocking happens after the channel was created by
        // playback, as it does when a learner disables it in Settings.
        onMain {
            playback.setReaderOffScreen(false)
            playback.playTrack(TRACK, uri())
        }
        awaitUntil("full song plays before blocking") { onMain { playback.mainPositionMs() } >= 500L }
        val playingPosition = onMain { playback.mainPositionMs() }
        blockPlaybackChannel()
        onMain {
            playback.setReaderOffScreen(true)
            // Mirrors TrackDetailScreen's ON_STOP when availability is false.
            if (!BackgroundPlaybackAvailability.canContinue(context)) playback.pauseMain()
        }
        val pausedPosition = onMain { playback.mainPositionMs() }
        assertTrue("expected MainPaused but was ${playback.state.value}", playback.state.value is PlaybackState.MainPaused)
        assertFalse(onMain { playback.isMainPlaying() })
        assertNull("no notification while the playback channel is blocked", currentNotification())
        awaitUntil("session withdraws Play for the blocked full song") {
            !onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }
        runCatching { onMain { controller!!.play() } }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        sendMediaButton(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        Thread.sleep(600L)
        assertEquals(
            NotificationManager.IMPORTANCE_NONE,
            notificationManager.getNotificationChannel(PLAYBACK_CHANNEL_ID)?.importance,
        )
        assertTrue("the song stays paused", playback.state.value is PlaybackState.MainPaused)
        assertFalse("no off-screen resume", onMain { playback.isMainPlaying() })
        assertEquals(pausedPosition, onMain { playback.mainPositionMs() })
        assertFalse(onMain { controller!!.playWhenReady })
        assertTrue("parked position survived", abs(pausedPosition - playingPosition) <= 500L)

        // Current line: restore the channel, start a current line in the
        // foreground, block only the playback channel, then leave the reader.
        setPlaybackChannelImportance(NotificationManager.IMPORTANCE_LOW)
        onMain {
            playback.setReaderOffScreen(false)
            playback.playTrack(TRACK, uri())
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_1,
                    uri = uri(),
                    startMs = 0L,
                    endMs = 5_000L,
                    loop = true,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                    repeatCount = 3,
                ),
            )
        }
        awaitUntil("current line plays before blocking") {
            onMain { playback.previewPositionMs() ?: 0L } >= 300L
        }
        val songBeforeLine = onMain { playback.mainPositionMs() }
        blockPlaybackChannel()
        onMain {
            playback.setReaderOffScreen(true)
            // Mirrors TrackDetailScreen's ON_STOP for a current line.
            if (!BackgroundPlaybackAvailability.canContinue(context)) playback.stopPreview()
        }
        val parked = playback.state.value as PlaybackState.MainPausedForPreview
        assertFalse(onMain { playback.isMainPlaying() })
        assertFalse(onMain { playback.isPreviewPlaying() })
        assertNull("no notification for the blocked line", currentNotification())
        awaitUntil("session withdraws Play for the blocked line") {
            !onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        runCatching { onMain { controller!!.play() } }
        Thread.sleep(500L)
        assertEquals(parked, playback.state.value)
        assertFalse(onMain { playback.isMainPlaying() })
        assertFalse(onMain { playback.isPreviewPlaying() })
        assertTrue("parked song position survived", abs(parked.resumePositionMs - songBeforeLine) <= 600L)

        // Restore the original channel importance: background playback works
        // again off screen for both the full song and the current line.
        setPlaybackChannelImportance(NotificationManager.IMPORTANCE_LOW)
        onMain {
            playback.setReaderOffScreen(true)
            playback.playTrack(TRACK, uri())
        }
        awaitUntil("Media3 recreates the playback channel with its default importance") {
            notificationManager.getNotificationChannel(PLAYBACK_CHANNEL_ID)?.importance ==
                NotificationManager.IMPORTANCE_LOW
        }
        assertEquals(
            PlaybackNotificationChannelState.ENABLED,
            BackgroundPlaybackAvailability.playbackChannelState(context),
        )
        assertTrue(BackgroundPlaybackAvailability.canContinue(context))
        awaitUntil("restored full song plays off screen") { onMain { playback.mainPositionMs() } >= 400L }
        assertNotNull("the media notification returns", currentNotification())
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        awaitUntil("headphone click pauses the restored song") {
            playback.state.value is PlaybackState.MainPaused
        }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        awaitUntil("headphone click resumes the restored song") {
            playback.state.value is PlaybackState.PlayingMain
        }
        assertTrue(onMain { playback.isMainPlaying() })

        onMain {
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_1,
                    uri = uri(),
                    startMs = 0L,
                    endMs = 5_000L,
                    loop = true,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                    repeatCount = 0,
                ),
            )
        }
        awaitUntil("restored current line plays off screen") {
            onMain { playback.previewPositionMs() ?: 0L } >= 300L
        }
        awaitUntil("line controls return with the restored channel") {
            onMain { controller!!.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT) }
        }
        assertNotNull("the line notification is shown", currentNotification())
    }

    /** Disables only the Media3 playback channel, keeping app notifications on. */
    private fun blockPlaybackChannel() {
        notificationManager.createNotificationChannel(
            NotificationChannel(PLAYBACK_CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_NONE),
        )
        assertEquals(
            NotificationManager.IMPORTANCE_NONE,
            notificationManager.getNotificationChannel(PLAYBACK_CHANNEL_ID)?.importance,
        )
        assertTrue("app notifications stay enabled", NotificationManagerCompat.from(context).areNotificationsEnabled())
        assertEquals(
            PlaybackNotificationChannelState.BLOCKED,
            BackgroundPlaybackAvailability.playbackChannelState(context),
        )
        assertFalse("blocked channel must make background unavailable", BackgroundPlaybackAvailability.canContinue(context))
    }

    /**
     * Resets the playback channel to [importance] while the foreground service
     * is stopped, then restarts the service and its controller so all later
     * checks run against the same app-wide setup. IMPORTANCE_LOW is Media3's
     * default: the channel is deleted here and recreated by its provider on
     * the next notification.
     */
    private fun setPlaybackChannelImportance(importance: Int) {
        onMain { controller?.release() }
        controller = null
        onMain { playback.release() }
        context.stopService(Intent(context, PlaybackSessionService::class.java))
        awaitUntil("the playback service stops before channel change") { !PlaybackSessionService.isRunning }
        notificationManager.deleteNotificationChannel(PLAYBACK_CHANNEL_ID)
        awaitUntil("the playback channel is deleted") {
            notificationManager.getNotificationChannel(PLAYBACK_CHANNEL_ID) == null
        }
        if (importance != NotificationManager.IMPORTANCE_LOW) {
            notificationManager.createNotificationChannel(
                NotificationChannel(PLAYBACK_CHANNEL_ID, "Playback", importance),
            )
            assertEquals(importance, notificationManager.getNotificationChannel(PLAYBACK_CHANNEL_ID)?.importance)
        }
        // IMPORTANCE_LOW is Media3's default channel importance; its provider
        // recreates the channel when it next posts the media notification.
        context.startService(Intent(context, PlaybackSessionService::class.java))
        awaitUntil("the playback service restarts") { PlaybackSessionService.isRunning }
        val token = SessionToken(
            context,
            ComponentName(context, PlaybackSessionService::class.java),
        )
        controller = MediaController.Builder(context, token)
            .buildAsync()
            .get(15, TimeUnit.SECONDS)
        onMain {
            playback.submitNowPlaying(
                NowPlayingMetadata(
                    trackId = TRACK,
                    title = SONG_TITLE,
                    artist = ARTIST,
                    lines = mapOf(LINE_1 to CURRENT_LINE),
                ),
            )
        }
    }

    private fun uri(): String = "file://${wavFile.absolutePath}"

    private fun currentNotification(): Notification? =
        notificationManager.activeNotifications.firstOrNull {
            it.packageName == context.packageName &&
                it.id == DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID
        }?.notification

    private fun sendMediaButton(keyCode: Int) {
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
            .setComponent(ComponentName(context, PlaybackSessionService::class.java))
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        context.startService(intent)
    }

    private fun <T> onMain(block: () -> T): T {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun awaitUntil(label: String, timeoutMs: Long = 12_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50L)
        }
        throw AssertionError("timed out waiting for $label; state=${playback.state.value}")
    }

    private fun writeToneWav(file: File, durationMs: Int) {
        val sampleRate = 44_100
        val frameCount = sampleRate * durationMs / 1_000
        val bytesPerSample = 2
        val dataSize = frameCount * bytesPerSample
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeBytes("RIFF")
            out.writeIntLe(36 + dataSize)
            out.writeBytes("WAVE")
            out.writeBytes("fmt ")
            out.writeIntLe(16)
            out.writeShortLe(1)
            out.writeShortLe(1)
            out.writeIntLe(sampleRate)
            out.writeIntLe(sampleRate * bytesPerSample)
            out.writeShortLe(bytesPerSample)
            out.writeShortLe(16)
            out.writeBytes("data")
            out.writeIntLe(dataSize)
            val amplitude = 8_000.0
            for (frame in 0 until frameCount) {
                val sample = (sin(2 * PI * 220.0 * frame / sampleRate) * amplitude).toInt()
                out.writeShortLe(sample)
            }
        }
    }

    private fun DataOutputStream.writeIntLe(value: Int) {
        writeByte(value and 0xFF)
        writeByte((value shr 8) and 0xFF)
        writeByte((value shr 16) and 0xFF)
        writeByte((value shr 24) and 0xFF)
    }

    private fun DataOutputStream.writeShortLe(value: Int) {
        writeByte(value and 0xFF)
        writeByte((value shr 8) and 0xFF)
    }

    private companion object {
        const val PLAYBACK_CHANNEL_ID = BackgroundPlaybackAvailability.PLAYBACK_CHANNEL_ID
        const val UNRELATED_CHANNEL_ID = "t09-unrelated-channel"
        const val TRACK = 7L
        const val LINE_1 = 101L
        const val SONG_TITLE = "Ticket 09 Blocked Channel Song"
        const val ARTIST = "Ticket 09 Artist"
        const val CURRENT_LINE = "This is the current lyric line"
    }
}
