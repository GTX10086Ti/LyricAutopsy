package com.lyricautopsy.app.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
 * Ticket 04: the thin media session service, its notification and its
 * play/pause action against a real generated 8 s WAV. Playback is muted so no
 * audio output is required; the emulator is slow, so waits are generous.
 */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class PlaybackSessionServiceDeviceTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var playback: PlaybackController

    private lateinit var context: Context
    private lateinit var wavFile: File
    private lateinit var notificationManager: NotificationManager
    private var controller: MediaController? = null

    @Before
    fun setUp() {
        hiltRule.inject()
        context = InstrumentationRegistry.getInstrumentation().targetContext
        notificationManager = context.getSystemService(NotificationManager::class.java)
        grantNotificationPermission()
        wavFile = File(context.cacheDir, "t04-session-tone.wav")
        writeToneWav(wavFile, durationMs = 8_000)
        onMain { playback.setVolume(0f) }
        context.startService(Intent(context, PlaybackSessionService::class.java))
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
        wavFile.delete()
    }

    @Test
    fun notificationNamesSongAndCurrentLineAndItsActionPausesAndResumesThePreview() {
        onMain {
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_1,
                    uri = uri(),
                    startMs = 0L,
                    endMs = 7_000L,
                    loop = true,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                    repeatCount = 0,
                ),
            )
        }
        assertTrue(playback.state.value is PlaybackState.Previewing)

        val playingNotification = awaitNotification("playing preview") {
            it.actions?.isNotEmpty() == true
        }
        val title = playingNotification.extras
            .getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = playingNotification.extras
            .getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("notification title was '$title'", title.contains(SONG_TITLE))
        assertTrue("notification text was '$text'", text.contains(CURRENT_LINE))

        // Ticket 04: only play/pause is offered, no previous/next line yet.
        val actions = playingNotification.actions
        assertNotNull(actions)
        assertEquals(1, actions!!.size)
        val pauseActionTitle = actions.first().title?.toString()

        awaitUntil("preview advances") {
            onMain { playback.previewPositionMs() ?: 0L } >= 1_200L
        }
        actions.first().actionIntent.send()
        awaitUntil("notification action pauses the preview") {
            (playback.state.value as? PlaybackState.Previewing)?.paused == true
        }
        val pausedState = playback.state.value as PlaybackState.Previewing
        assertEquals(1, pausedState.pass)
        assertFalse(onMain { playback.isPreviewPlaying() })

        // The notification now offers the play action for the paused pass.
        val pausedNotification = awaitNotification("paused preview play action") {
            it.actions?.firstOrNull()?.title?.toString() != pauseActionTitle
        }
        val pausedActions = pausedNotification.actions
        assertNotNull(pausedActions)
        val pausedAt = onMain { playback.previewPositionMs() ?: 0L }
        assertTrue("paused at ${pausedAt}ms", pausedAt >= 1_000L)

        pausedActions!!.first().actionIntent.send()
        awaitUntil("notification action resumes the preview") {
            (playback.state.value as? PlaybackState.Previewing)?.paused == false
        }
        val resumedState = playback.state.value as PlaybackState.Previewing
        assertEquals(1, resumedState.pass)
        assertTrue(onMain { playback.isPreviewPlaying() })
        val resumedAt = onMain { playback.previewPositionMs() ?: 0L }
        assertTrue(
            "resumed at ${resumedAt}ms after pausing at ${pausedAt}ms; the pass restarted",
            resumedAt + 300L >= pausedAt,
        )

        // Stopping for good removes the notification.
        onMain { playback.release() }
        assertEquals(PlaybackState.Idle, playback.state.value)
        awaitUntil("notification disappears after release") { currentNotification() == null }
    }

    @Test
    fun sessionFollowsTheAudibleEngineAndOffersOnlyPlayPause() {
        // Nothing is playing yet: no notification is shown.
        assertNull(currentNotification())

        onMain { playback.playTrack(TRACK, uri()) }
        awaitUntil("full song starts") {
            onMain { playback.mainPositionMs() } >= 600L
        }
        val mainNotification = awaitNotification("full song notification") {
            it.actions?.isNotEmpty() == true
        }
        val mainTitle = mainNotification.extras
            .getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        assertTrue("notification title was '$mainTitle'", mainTitle.contains(SONG_TITLE))
        val mainText = mainNotification.extras
            .getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse("a full song has no current line: '$mainText'", mainText.contains(CURRENT_LINE))

        val commands = onMain { controller!!.availableCommands }
        assertTrue("play/pause must be offered", commands.contains(Player.COMMAND_PLAY_PAUSE))
        assertTrue("metadata is needed by the notification", commands.contains(Player.COMMAND_GET_METADATA))
        assertFalse(
            "previous line belongs to Ticket 06",
            commands.containsAny(
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            ),
        )
        assertFalse(
            "next line belongs to Ticket 06",
            commands.containsAny(
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            ),
        )
        assertFalse(
            "seeking is not offered yet",
            commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
        )

        // Pause and resume the full song through the session; the coordinator
        // remembers the recording and resumes from the paused position.
        onMain { controller!!.pause() }
        awaitUntil("session pauses the full song") {
            playback.state.value is PlaybackState.MainPaused
        }
        assertFalse(onMain { playback.isMainPlaying() })
        val mainPausedAt = onMain { playback.mainPositionMs() }
        assertTrue("paused at ${mainPausedAt}ms", mainPausedAt >= 400L)

        onMain { controller!!.play() }
        awaitUntil("session resumes the full song") {
            playback.state.value is PlaybackState.PlayingMain
        }
        assertTrue(onMain { playback.isMainPlaying() })
        val mainResumedAt = onMain { playback.mainPositionMs() }
        assertTrue(
            "main resumed at ${mainResumedAt}ms after pausing at ${mainPausedAt}ms",
            mainResumedAt + 500L >= mainPausedAt,
        )

        // A line preview becomes the audible player; the session follows it.
        onMain {
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_1,
                    uri = uri(),
                    startMs = 0L,
                    endMs = 6_000L,
                    loop = true,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                    repeatCount = 0,
                ),
            )
        }
        assertTrue(playback.state.value is PlaybackState.Previewing)
        val lineNotification = awaitNotification("preview notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(CURRENT_LINE) == true
        }
        val lineTitle = lineNotification.extras
            .getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        assertTrue("notification title was '$lineTitle'", lineTitle.contains(SONG_TITLE))

        // Stopping the preview parks the song: nothing is audible, so the
        // notification disappears instead of advertising parked audio.
        onMain { playback.stopPreview() }
        assertTrue(playback.state.value is PlaybackState.MainPausedForPreview)
        awaitUntil("notification disappears after preview stops") {
            currentNotification() == null
        }
    }

    private fun uri(): String = "file://${wavFile.absolutePath}"

    private fun grantNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, permission)
    }

    private fun currentNotification(): Notification? =
        notificationManager.activeNotifications.firstOrNull {
            it.packageName == context.packageName &&
                it.id == DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID
        }?.notification

    private fun awaitNotification(
        label: String,
        timeoutMs: Long = 15_000L,
        condition: (Notification) -> Boolean,
    ): Notification {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: Notification? = null
        while (System.currentTimeMillis() < deadline) {
            last = currentNotification()
            if (last != null && condition(last)) return last
            Thread.sleep(50L)
        }
        throw AssertionError("timed out waiting for notification: $label; last=${last?.let(::describe)}")
    }

    private fun describe(notification: Notification): String {
        val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)
        val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)
        val actions = notification.actions?.map { it.title?.toString() }
        return "title=$title text=$text actions=$actions"
    }

    /** ExoPlayer may only be touched on its own thread (the main thread). */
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
            out.writeShortLe(1) // PCM
            out.writeShortLe(1) // mono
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
        const val TRACK = 7L
        const val LINE_1 = 101L
        const val SONG_TITLE = "Ticket 04 Test Song"
        const val ARTIST = "Ticket 04 Artist"
        const val CURRENT_LINE = "This is the current lyric line"
    }
}
