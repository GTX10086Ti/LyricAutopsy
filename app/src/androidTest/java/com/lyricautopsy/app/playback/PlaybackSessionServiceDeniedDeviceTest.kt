package com.lyricautopsy.app.playback

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.KeyEvent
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
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 08: a separate device check for denied notifications. Android kills
 * the app process when POST_NOTIFICATIONS is revoked, so run this class after
 * revoking the permission externally and with
 * `-Pandroid.testInstrumentationRunnerArguments.keepNotificationsDenied=true`.
 * The runner must not re-grant the permission; [setUp] verifies the denied
 * state and the running service before any Play command is sent.
 */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class PlaybackSessionServiceDeniedDeviceTest {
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assertEquals(
                "POST_NOTIFICATIONS must be denied before this check",
                PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS),
            )
        }
        assertFalse(
            "background availability must be false with notifications denied",
            BackgroundPlaybackAvailability.canContinue(context),
        )
        wavFile = File(context.cacheDir, "t08-denied-tone.wav")
        writeToneWav(wavFile, durationMs = 8_000)
        onMain { playback.setVolume(0f) }
        context.startService(Intent(context, PlaybackSessionService::class.java))
        awaitUntil("the playback service is running") { PlaybackSessionService.isRunning }
        assertTrue("the service is running with notifications denied", PlaybackSessionService.isRunning)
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

    @After
    fun tearDown() {
        onMain { controller?.release() }
        controller = null
        onMain { playback.release() }
        context.stopService(Intent(context, PlaybackSessionService::class.java))
        awaitUntil("the playback service stops") { !PlaybackSessionService.isRunning }
        if (::wavFile.isInitialized) wavFile.delete()
    }

    /**
     * Ticket 08: with notifications denied and the service running, leaving the
     * reader pauses a playing song, stops a current line and withdraws Play.
     * Late controller Play and headphone toggles stay silent at the parked
     * position; returning to the foreground or restoring availability permits
     * an explicit resume without starting audio automatically.
     *
     * One method because revoking POST_NOTIFICATIONS inside the test process
     * kills it, so all phases share the externally denied permission.
     */
    @Test
    fun deniedNotificationsEnforceOffScreenPolicyAndRecoverExplicitly() {
        onMain {
            playback.setReaderOffScreen(false)
            playback.playTrack(TRACK, uri())
        }
        awaitUntil("full song starts before leaving") { onMain { playback.mainPositionMs() } >= 600L }
        val playingPosition = onMain { playback.mainPositionMs() }

        // Mirrors the reader's ON_STOP when background availability is false.
        onMain {
            playback.setReaderOffScreen(true)
            playback.pauseMain()
        }
        val pausedPosition = onMain { playback.mainPositionMs() }
        assertTrue(playback.state.value is PlaybackState.MainPaused)
        assertFalse(onMain { playback.isMainPlaying() })
        assertNull("no notification while denied", currentNotification())
        awaitUntil("session withdraws Play off screen") {
            !onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }

        // A late controller Play and both headphone toggles must stay silent.
        runCatching { onMain { controller!!.play() } }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        sendMediaButton(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        Thread.sleep(600L)
        assertTrue("the song stays paused", playback.state.value is PlaybackState.MainPaused)
        assertFalse("no off-screen resume", onMain { playback.isMainPlaying() })
        assertEquals(pausedPosition, onMain { playback.mainPositionMs() })
        assertFalse(onMain { controller!!.playWhenReady })
        assertFalse(onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) })
        assertNull(currentNotification())
        assertTrue("the parked position is preserved", abs(pausedPosition - playingPosition) <= 500L)

        // Returning to the foreground restores controls without playing.
        onMain { playback.setReaderOffScreen(false) }
        awaitUntil("foreground restores Play") {
            onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }
        assertFalse("returning starts no audio", onMain { playback.isMainPlaying() })
        assertTrue(playback.state.value is PlaybackState.MainPaused)
        assertEquals(pausedPosition, onMain { playback.mainPositionMs() })

        onMain { controller!!.play() }
        awaitUntil("explicit resume plays the parked song") {
            playback.state.value is PlaybackState.PlayingMain
        }
        assertTrue(onMain { playback.isMainPlaying() })
        assertTrue(
            "resumed at ${onMain { playback.mainPositionMs() }}ms after pausing at ${pausedPosition}ms",
            onMain { playback.mainPositionMs() } + 500L >= pausedPosition,
        )

        // An already paused song also stays silent off screen when unavailable.
        onMain { playback.pauseMain() }
        val alreadyPausedPosition = onMain { playback.mainPositionMs() }
        onMain { playback.setReaderOffScreen(true) }
        awaitUntil("Play is withdrawn for an already paused song") {
            !onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        Thread.sleep(500L)
        assertFalse(onMain { playback.isMainPlaying() })
        assertEquals(alreadyPausedPosition, onMain { playback.mainPositionMs() })

        // A current line is stopped by ON_STOP; its parked song position
        // survives a late headset toggle and a late controller Play.
        onMain { playback.setReaderOffScreen(false) }
        onMain {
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
        awaitUntil("current line plays") { onMain { playback.previewPositionMs() ?: 0L } >= 300L }
        val songBeforeLine = onMain { playback.mainPositionMs() }
        onMain {
            playback.setReaderOffScreen(true)
            playback.stopPreview()
        }
        val parked = playback.state.value as PlaybackState.MainPausedForPreview
        assertEquals(TRACK, parked.trackId)
        assertFalse(onMain { playback.isMainPlaying() })
        assertFalse(onMain { playback.isPreviewPlaying() })
        awaitUntil("session withdraws Play for the stopped line") {
            !onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        runCatching { onMain { controller!!.play() } }
        Thread.sleep(500L)
        assertEquals(parked, playback.state.value)
        assertFalse(onMain { playback.isMainPlaying() })
        assertFalse(onMain { playback.isPreviewPlaying() })
        assertTrue(
            "the stopped preview holds no position",
            onMain { playback.previewPositionMs() == null || playback.previewPositionMs() == 0L },
        )
        assertTrue("parked song position survived", abs(parked.resumePositionMs - songBeforeLine) <= 600L)

        // A paused full song still has Play withdrawn while unavailable off
        // screen. Restoring notification availability while staying off screen
        // restores that explicit control without starting audio automatically.
        onMain {
            playback.setReaderOffScreen(false)
            playback.playTrack(TRACK, uri())
        }
        awaitUntil("full song restarts") { onMain { playback.mainPositionMs() } >= 400L }
        onMain {
            playback.pauseMain()
            playback.setReaderOffScreen(true)
        }
        val pausedAt = onMain { playback.mainPositionMs() }
        assertTrue(playback.state.value is PlaybackState.MainPaused)
        awaitUntil("Play is withdrawn for the paused full song") {
            !onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(BackgroundPlaybackAvailability.canContinue(context))
        awaitUntil("restored availability offers Play off screen") {
            onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }
        assertFalse("restoring availability starts no audio", onMain { playback.isMainPlaying() })
        assertEquals(pausedAt, onMain { playback.mainPositionMs() })
        onMain { controller!!.play() }
        awaitUntil("explicit resume after recovery plays the paused song") {
            playback.state.value is PlaybackState.PlayingMain
        }
        assertTrue(onMain { playback.isMainPlaying() })
        assertTrue(onMain { playback.mainPositionMs() } + 400L >= pausedAt)
    }

    private fun uri(): String = "file://${wavFile.absolutePath}"

    private fun currentNotification(): android.app.Notification? =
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
        /** Restores the runner's usual granted state after the denial class. */
        @AfterClass
        @JvmStatic
        fun restoreNotificationPermission() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.uiAutomation.grantRuntimePermission(
                instrumentation.targetContext.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
        }

        const val TRACK = 7L
        const val LINE_1 = 101L
        const val SONG_TITLE = "Ticket 08 Denied Song"
        const val ARTIST = "Ticket 08 Artist"
        const val CURRENT_LINE = "This is the current lyric line"
    }
}
