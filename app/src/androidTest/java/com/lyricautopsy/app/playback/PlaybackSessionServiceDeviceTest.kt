package com.lyricautopsy.app.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.view.KeyEvent
import androidx.media3.common.C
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 04 and Ticket 06: the thin media session service, its notification,
 * its line controls and the headphone keys against a real generated 8 s WAV.
 * Playback is muted so no audio output is required; the emulator is slow, so
 * waits are generous.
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
    private lateinit var audioManager: AudioManager
    private var controller: MediaController? = null
    private val focusRequests = mutableListOf<AudioFocusRequest>()

    @Before
    fun setUp() {
        hiltRule.inject()
        context = InstrumentationRegistry.getInstrumentation().targetContext
        notificationManager = context.getSystemService(NotificationManager::class.java)
        audioManager = context.getSystemService(AudioManager::class.java)
        grantNotificationPermission()
        wavFile = File(context.cacheDir, "t04-session-tone.wav")
        writeToneWav(wavFile, durationMs = 8_000)
        onMain { playback.setVolume(0f) }
        context.startService(Intent(context, PlaybackSessionService::class.java))
        awaitServiceRunning()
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
                    lines = mapOf(
                        LINE_1 to CURRENT_LINE,
                        LINE_2 to SECOND_LINE,
                        LINE_3 to THIRD_LINE,
                    ),
                ),
            )
        }
    }

    @After
    fun tearDown() {
        focusRequests.forEach { audioManager.abandonAudioFocusRequest(it) }
        focusRequests.clear()
        onMain { controller?.release() }
        controller = null
        onMain { playback.release() }
        // Each test method gets its own Hilt graph, so the service created in
        // the previous test still holds that test's coordinator. Destroy it so
        // the next test starts a service bound to its own coordinator.
        context.stopService(Intent(context, PlaybackSessionService::class.java))
        awaitServiceStopped()
        // Android's notification service rate-limits enqueues per package;
        // let the limiter decay so the next test's notification is not shed.
        Thread.sleep(1_200L)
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
            it.actions?.size == 3
        }
        paceNotifications()
        val title = playingNotification.extras
            .getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = playingNotification.extras
            .getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("notification title was '$title'", title.contains(SONG_TITLE))
        assertTrue("notification text was '$text'", text.contains(CURRENT_LINE))

        // Ticket 06: previous line, play/pause and next line, in that order.
        val actions = playingNotification.actions
        assertNotNull(actions)
        assertEquals(3, actions!!.size)
        val described = actions.mapNotNull { it.title?.toString() }
        assertEquals("every line control has a description", 3, described.size)
        assertEquals("the line controls are distinct", 3, described.toSet().size)
        val pauseActionTitle = actions[1].title?.toString()

        awaitUntil("preview advances") {
            onMain { playback.previewPositionMs() ?: 0L } >= 1_200L
        }
        actions[1].actionIntent.send()
        awaitUntil("notification action pauses the preview") {
            (playback.state.value as? PlaybackState.Previewing)?.paused == true
        }
        val pausedState = playback.state.value as PlaybackState.Previewing
        assertEquals(1, pausedState.pass)
        assertFalse(onMain { playback.isPreviewPlaying() })

        // The notification now offers the play action for the paused pass and
        // keeps both line controls while the line is still the current request.
        val pausedNotification = awaitNotification("paused preview play action") {
            it.actions?.size == 3 && it.actions[1].title?.toString() != pauseActionTitle
        }
        paceNotifications()
        val pausedActions = pausedNotification.actions
        assertNotNull(pausedActions)
        assertEquals(3, pausedActions!!.size)
        val pausedAt = onMain { playback.previewPositionMs() ?: 0L }
        assertTrue("paused at ${pausedAt}ms", pausedAt >= 1_000L)

        pausedActions[1].actionIntent.send()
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

        // Stopping for good removes the notification and every control.
        onMain { playback.release() }
        assertEquals(PlaybackState.Idle, playback.state.value)
        awaitUntil("notification disappears after release") { currentNotification() == null }
        awaitUntil("idle exposes no controls") {
            val commands = onMain { controller!!.availableCommands }
            !commands.contains(Player.COMMAND_PLAY_PAUSE) &&
                !commands.contains(Player.COMMAND_SEEK_TO_NEXT) &&
                !commands.contains(Player.COMMAND_SEEK_TO_PREVIOUS)
        }
    }

    @Test
    fun sessionFollowsTheAudibleEngineAndOffersPlayPauseAndLineControls() {
        // Nothing is playing yet: no notification and no playback control.
        assertNull(currentNotification())
        awaitUntil("idle session offers no controls") {
            val commands = onMain { controller!!.availableCommands }
            !commands.contains(Player.COMMAND_PLAY_PAUSE) &&
                !commands.contains(Player.COMMAND_SEEK_TO_NEXT) &&
                !commands.contains(Player.COMMAND_SEEK_TO_PREVIOUS)
        }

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
        // The full song has no line queue to step through, so it offers only
        // play/pause rather than dead previous/next line controls.
        assertEquals(1, mainNotification.actions?.size)

        val commands = onMain { controller!!.availableCommands }
        assertTrue("play/pause must be offered", commands.contains(Player.COMMAND_PLAY_PAUSE))
        assertTrue("metadata is needed by the notification", commands.contains(Player.COMMAND_GET_METADATA))
        assertFalse(
            "the full song has no previous line",
            commands.containsAny(
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            ),
        )
        assertFalse(
            "the full song has no next line",
            commands.containsAny(
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            ),
        )
        assertFalse(
            "seeking is not offered",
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

        // A line preview becomes the audible player; the session follows it and
        // now offers the line controls alongside play/pause.
        paceNotifications()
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
                ?.contains(CURRENT_LINE) == true && it.actions?.size == 3
        }
        val lineTitle = lineNotification.extras
            .getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        assertTrue("notification title was '$lineTitle'", lineTitle.contains(SONG_TITLE))
        awaitUntil("a previewed line offers previous and next line") {
            val lineCommands = onMain { controller!!.availableCommands }
            lineCommands.contains(Player.COMMAND_SEEK_TO_PREVIOUS) &&
                lineCommands.contains(Player.COMMAND_SEEK_TO_NEXT)
        }
        assertFalse(
            "seeking inside the line stays absent",
            onMain { controller!!.availableCommands }
                .contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
        )

        // Stopping the preview parks the song: nothing is audible, so the
        // notification disappears instead of advertising parked audio.
        onMain { playback.stopPreview() }
        assertTrue(playback.state.value is PlaybackState.MainPausedForPreview)
        awaitUntil("notification disappears after preview stops") {
            currentNotification() == null
        }
    }

    /**
     * Ticket 06: a single headphone click pauses and resumes a looping current
     * line without losing the pass or the parked full-song position.
     */
    @Test
    fun headphoneSingleClickPausesAndResumesALoopingLineKeepingPassAndParkedSong() {
        onMain { playback.playTrack(TRACK, uri()) }
        awaitUntil("full song starts") {
            onMain { playback.mainPositionMs() } >= 500L
        }
        val parkedPosition = onMain { playback.mainPositionMs() }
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
                    repeatCount = 3,
                ),
            )
        }
        awaitNotification("looping line notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(CURRENT_LINE) == true && it.actions?.size == 3
        }
        paceNotifications()
        awaitUntil("looping line advances") {
            onMain { playback.previewPositionMs() ?: 0L } >= 700L
        }

        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        awaitUntil("single headphone click pauses the looping line") {
            (playback.state.value as? PlaybackState.Previewing)?.paused == true
        }
        val paused = playback.state.value as PlaybackState.Previewing
        assertEquals(1, paused.pass)
        assertEquals(3, paused.totalPasses)
        assertTrue(paused.loop)
        assertEquals(PlaybackPurpose.CURRENT_LINE, paused.purpose)
        assertFalse(onMain { playback.isPreviewPlaying() })
        assertFalse("the parked full song never resumes by itself", onMain { playback.isMainPlaying() })
        val pausedAt = onMain { playback.previewPositionMs() ?: 0L }
        assertTrue("paused at ${pausedAt}ms", pausedAt >= 500L)

        sendMediaButton(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        awaitUntil("second headphone click resumes the same pass") {
            (playback.state.value as? PlaybackState.Previewing)?.paused == false
        }
        val resumed = playback.state.value as PlaybackState.Previewing
        assertEquals(1, resumed.pass)
        assertEquals(3, resumed.totalPasses)
        assertTrue(resumed.loop)
        assertTrue(onMain { playback.isPreviewPlaying() })
        val resumedAt = onMain { playback.previewPositionMs() ?: 0L }
        assertTrue(
            "resumed at ${resumedAt}ms after pausing at ${pausedAt}ms; the pass restarted",
            resumedAt + 300L >= pausedAt,
        )

        // The parked full-song position survived the headphone pause/resume.
        onMain { playback.stopPreview() }
        val parked = playback.state.value as PlaybackState.MainPausedForPreview
        assertEquals(TRACK, parked.trackId)
        assertTrue(
            "parked at ${parked.resumePositionMs}ms, interrupted at ${parkedPosition}ms",
            abs(parked.resumePositionMs - parkedPosition) <= 400L,
        )
    }

    /**
     * Ticket 06: the next and previous headphone keys step through the playable
     * lines of the background queue and leave playback untouched at either end.
     */
    @Test
    fun headphoneNextAndPreviousKeysStepThroughTheBackgroundQueueAndHoldAtBoundaries() {
        submitQueue()
        onMain {
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_1,
                    uri = uri(),
                    startMs = 200L,
                    endMs = 3_000L,
                    loop = true,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                    repeatCount = 0,
                ),
            )
        }
        awaitNotification("line one notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(CURRENT_LINE) == true && it.actions?.size == 3
        }
        paceNotifications()

        sendMediaButton(KeyEvent.KEYCODE_MEDIA_NEXT)
        awaitUntil("next key moves to the second line") {
            (playback.state.value as? PlaybackState.Previewing)?.lineId == LINE_2
        }
        val second = playback.state.value as PlaybackState.Previewing
        assertEquals(3_000L, second.startMs)
        assertEquals(5_800L, second.endMs)
        assertTrue("the loop flag is carried over", second.loop)
        assertEquals(PlaybackPurpose.CURRENT_LINE, second.purpose)
        awaitNotification("second line notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(SECOND_LINE) == true
        }
        paceNotifications()

        sendMediaButton(KeyEvent.KEYCODE_MEDIA_NEXT)
        awaitUntil("next key moves to the third line") {
            (playback.state.value as? PlaybackState.Previewing)?.lineId == LINE_3
        }
        val third = playback.state.value as PlaybackState.Previewing
        assertEquals(5_800L, third.startMs)
        assertEquals(7_900L, third.endMs)
        assertTrue(third.loop)
        awaitNotification("third line notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(THIRD_LINE) == true
        }
        paceNotifications()

        // At the last playable line the current line and the engine stay as
        // they are: next never restarts, stops or replaces anything.
        awaitEarlyInLinePass(LINE_3)
        val lastEngine = onMain { playback.activePlaybackEngine() }
        val lastState = playback.state.value
        sendMediaButton(KeyEvent.KEYCODE_MEDIA_NEXT)
        Thread.sleep(400L)
        assertEquals("the last line stays selected", lastState, playback.state.value)
        assertSame("the playing engine is untouched at the last line", lastEngine, onMain { playback.activePlaybackEngine() })
        assertTrue("the last line keeps playing", onMain { playback.isPreviewPlaying() })

        sendMediaButton(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        awaitUntil("previous key moves back to the second line") {
            (playback.state.value as? PlaybackState.Previewing)?.lineId == LINE_2
        }
        awaitNotification("second line notification again") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(SECOND_LINE) == true
        }
        paceNotifications()
        sendMediaButton(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        awaitUntil("previous key moves back to the first line") {
            (playback.state.value as? PlaybackState.Previewing)?.lineId == LINE_1
        }
        awaitNotification("first line notification again") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(CURRENT_LINE) == true
        }
        paceNotifications()

        // At the first playable line the current line and engine stay untouched.
        awaitEarlyInLinePass(LINE_1)
        val firstEngine = onMain { playback.activePlaybackEngine() }
        val firstState = playback.state.value
        sendMediaButton(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        Thread.sleep(400L)
        assertEquals("the first line stays selected", firstState, playback.state.value)
        assertSame("the playing engine is untouched at the first line", firstEngine, onMain { playback.activePlaybackEngine() })
        assertTrue("the first line keeps playing", onMain { playback.isPreviewPlaying() })
    }

    /**
     * Ticket 06: the notification itself offers previous line, play/pause and
     * next line; its line actions reach the same queue navigation and the
     * notification text follows the line that is playing.
     */
    @Test
    fun notificationLineControlsStepThroughTheQueueAndUpdateTheShownLine() {
        submitQueue()
        onMain {
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_1,
                    uri = uri(),
                    startMs = 200L,
                    endMs = 3_000L,
                    loop = true,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                    repeatCount = 0,
                ),
            )
        }
        val firstNotification = awaitNotification("line one notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(CURRENT_LINE) == true && it.actions?.size == 3
        }
        val firstActions = firstNotification.actions!!
        val previousTitle = firstActions[0].title?.toString()
        val nextTitle = firstActions[2].title?.toString()
        assertNotNull(previousTitle)
        assertNotNull(nextTitle)
        assertTrue(previousTitle != nextTitle)
        paceNotifications()

        firstActions[2].actionIntent.send()
        awaitUntil("notification next line moves to the second line") {
            (playback.state.value as? PlaybackState.Previewing)?.lineId == LINE_2
        }
        val second = playback.state.value as PlaybackState.Previewing
        assertEquals(3_000L, second.startMs)
        assertEquals(5_800L, second.endMs)
        assertTrue("the notification navigation carries the loop flag", second.loop)
        val secondNotification = awaitNotification("second line notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(SECOND_LINE) == true && it.actions?.size == 3
        }
        paceNotifications()

        secondNotification.actions!![2].actionIntent.send()
        awaitUntil("notification next line moves to the third line") {
            (playback.state.value as? PlaybackState.Previewing)?.lineId == LINE_3
        }
        awaitNotification("third line notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(THIRD_LINE) == true && it.actions?.size == 3
        }
        paceNotifications()
        // At the last line the notification controls leave playback untouched.
        awaitEarlyInLinePass(LINE_3)
        val lastEngine = onMain { playback.activePlaybackEngine() }
        val lastState = playback.state.value
        val lastNotification = awaitNotification("last line notification controls") {
            it.actions?.size == 3
        }
        lastNotification.actions!![2].actionIntent.send()
        Thread.sleep(400L)
        assertEquals("the last line stays selected", lastState, playback.state.value)
        assertSame(lastEngine, onMain { playback.activePlaybackEngine() })

        val afterNext = awaitNotification("last line notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(THIRD_LINE) == true && it.actions?.size == 3
        }
        afterNext.actions!![0].actionIntent.send()
        awaitUntil("notification previous line moves to the second line") {
            (playback.state.value as? PlaybackState.Previewing)?.lineId == LINE_2
        }
        val backNotification = awaitNotification("second line notification again") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(SECOND_LINE) == true && it.actions?.size == 3
        }
        paceNotifications()
        backNotification.actions!![0].actionIntent.send()
        awaitUntil("notification previous line moves to the first line") {
            (playback.state.value as? PlaybackState.Previewing)?.lineId == LINE_1
        }
        awaitNotification("first line notification again") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(CURRENT_LINE) == true
        }
        paceNotifications()
        // At the first line the notification's previous action leaves playback
        // untouched too.
        awaitEarlyInLinePass(LINE_1)
        val firstEngine = onMain { playback.activePlaybackEngine() }
        val firstState = playback.state.value
        val returnedNotification = awaitNotification("first line notification controls") {
            it.actions?.size == 3
        }
        returnedNotification.actions!![0].actionIntent.send()
        Thread.sleep(400L)
        assertEquals("the first line stays selected", firstState, playback.state.value)
        assertSame(firstEngine, onMain { playback.activePlaybackEngine() })
    }

    /**
     * Ticket 06: the session activity the notification's tap uses is an
     * explicit activity entry point that is kept while a line plays.
     */
    @Test
    fun sessionActivityIsKeptForTheNotificationTap() {
        submitQueue()
        onMain {
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_1,
                    uri = uri(),
                    startMs = 200L,
                    endMs = 3_000L,
                    loop = false,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                ),
            )
        }
        val notification = awaitNotification("line notification with content intent") {
            it.contentIntent != null && it.actions?.size == 3
        }
        assertNotNull(notification.contentIntent)
        val sessionActivity = onMain { controller!!.sessionActivity }
        assertNotNull("the session exposes an activity to return to", sessionActivity)
        paceNotifications()

        onMain { playback.playNextLine() }
        awaitUntil("line two notification") {
            currentNotification()?.extras?.getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()?.contains(SECOND_LINE) == true
        }
        val afterNext = awaitNotification("session activity still present") {
            it.contentIntent != null
        }
        assertNotNull(afterNext.contentIntent)
    }

    /**
     * Ticket 06: after playback stops for good the next playback in the same
     * service shows the notification again with its controls.
     */
    @Test
    fun notificationReturnsForANewLineAfterRelease() {
        onMain {
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_1,
                    uri = uri(),
                    startMs = 200L,
                    endMs = 3_000L,
                    loop = false,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                ),
            )
        }
        awaitNotification("first preview notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(CURRENT_LINE) == true && it.actions?.size == 3
        }
        onMain { controller?.release() }
        controller = null
        onMain { playback.release() }
        assertEquals(PlaybackState.Idle, playback.state.value)
        awaitUntil("notification disappears after release") { currentNotification() == null }
        paceNotifications()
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
                    lines = mapOf(LINE_2 to SECOND_LINE),
                ),
            )
            playback.previewLine(
                PreviewRequest(
                    trackId = TRACK,
                    lineId = LINE_2,
                    uri = uri(),
                    startMs = 3_000L,
                    endMs = 5_800L,
                    loop = false,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                ),
            )
        }
        awaitNotification("second preview notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(SECOND_LINE) == true && it.actions?.size == 3
        }
    }

    /**
     * Ticket 07: another app taking permanent audio focus pauses the active
     * engine. The coordinator, reader and session must reflect that pause so
     * the notification offers Play and one headphone click resumes the same
     * pass at the held position, with the parked full song untouched.
     */
    @Test
    fun permanentAudioFocusLossShowsPlayActionAndFirstHeadphoneClickResumesCurrentLine() {
        onMain { playback.playTrack(TRACK, uri()) }
        awaitUntil("full song starts") {
            onMain { playback.mainPositionMs() } >= 500L
        }
        val parkedPosition = onMain { playback.mainPositionMs() }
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
                    repeatCount = 3,
                ),
            )
        }
        val playingNotification = awaitNotification("playing line notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(CURRENT_LINE) == true && it.actions?.size == 3
        }
        paceNotifications()
        val pauseActionTitle = playingNotification.actions!![1].title?.toString()
        awaitUntil("looping line advances") {
            onMain { playback.previewPositionMs() ?: 0L } >= 700L
        }

        val focus = takeAudioFocus(AudioManager.AUDIOFOCUS_GAIN)
        awaitUntil("permanent focus loss pauses the current line") {
            (playback.state.value as? PlaybackState.Previewing)?.paused == true
        }
        assertFalse(onMain { playback.isPreviewPlaying() })
        assertFalse("the parked full song never resumes by itself", onMain { playback.isMainPlaying() })
        val paused = playback.state.value as PlaybackState.Previewing
        assertEquals(1, paused.pass)
        assertEquals(3, paused.totalPasses)
        assertTrue(paused.loop)
        assertEquals(PlaybackPurpose.CURRENT_LINE, paused.purpose)
        val pausedAt = onMain { playback.previewPositionMs() ?: 0L }
        assertTrue("paused at ${pausedAt}ms", pausedAt >= 500L)
        awaitUntil("session offers Play after focus loss") { !onMain { controller!!.playWhenReady } }
        val pausedNotification = awaitNotification("play action after focus loss") {
            it.actions?.size == 3 && it.actions[1].title?.toString() != pauseActionTitle
        }
        paceNotifications()
        assertNotNull("the notification keeps its line controls", pausedNotification.actions)

        // A single headphone click must resume, not pause a second time.
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        awaitUntil("first headphone click resumes the line") {
            (playback.state.value as? PlaybackState.Previewing)?.paused == false
        }
        assertTrue(onMain { playback.isPreviewPlaying() })
        assertTrue(onMain { controller!!.playWhenReady })
        val resumed = playback.state.value as PlaybackState.Previewing
        assertEquals(1, resumed.pass)
        assertEquals(3, resumed.totalPasses)
        assertTrue(resumed.loop)
        assertEquals(PlaybackPurpose.CURRENT_LINE, resumed.purpose)
        val resumedAt = onMain { playback.previewPositionMs() ?: 0L }
        assertTrue(
            "resumed at ${resumedAt}ms after pausing at ${pausedAt}ms; the pass restarted",
            resumedAt + 300L >= pausedAt,
        )

        releaseAudioFocus(focus)
        onMain { playback.stopPreview() }
        val parked = playback.state.value as PlaybackState.MainPausedForPreview
        assertEquals(TRACK, parked.trackId)
        assertTrue(
            "parked at ${parked.resumePositionMs}ms, interrupted at ${parkedPosition}ms",
            abs(parked.resumePositionMs - parkedPosition) <= 400L,
        )
    }

    /**
     * Ticket 07: permanent focus loss during full-song playback also leaves the
     * session offering Play, and the first headphone click resumes at the held
     * position.
     */
    @Test
    fun permanentAudioFocusLossShowsPlayActionAndFirstHeadphoneClickResumesFullSong() {
        onMain { playback.playTrack(TRACK, uri()) }
        awaitUntil("full song starts") {
            onMain { playback.mainPositionMs() } >= 700L
        }
        val playingNotification = awaitNotification("playing song notification") {
            it.actions?.size == 1
        }
        paceNotifications()
        val pauseActionTitle = playingNotification.actions!![0].title?.toString()

        val focus = takeAudioFocus(AudioManager.AUDIOFOCUS_GAIN)
        awaitUntil("permanent focus loss pauses the full song") {
            playback.state.value is PlaybackState.MainPaused
        }
        assertFalse(onMain { playback.isMainPlaying() })
        val pausedAt = onMain { playback.mainPositionMs() }
        assertTrue("paused at ${pausedAt}ms", pausedAt >= 500L)
        awaitUntil("session offers Play after full-song focus loss") {
            !onMain { controller!!.playWhenReady }
        }
        val pausedNotification = awaitNotification("play action after full-song focus loss") {
            it.actions?.size == 1 && it.actions[0].title?.toString() != pauseActionTitle
        }
        paceNotifications()
        assertNotNull("the full song keeps its play control", pausedNotification.actions)

        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        awaitUntil("first headphone click resumes the full song") {
            playback.state.value is PlaybackState.PlayingMain
        }
        assertTrue(onMain { playback.isMainPlaying() })
        assertTrue(onMain { controller!!.playWhenReady })
        val resumedAt = onMain { playback.mainPositionMs() }
        assertTrue(
            "resumed at ${resumedAt}ms after pausing at ${pausedAt}ms; the song restarted",
            resumedAt + 400L >= pausedAt,
        )
        releaseAudioFocus(focus)
    }

    /**
     * Ticket 07: transient suppression and ducking stay with Media3, and a
     * user pause during an interruption is not undone when focus returns.
     */
    @Test
    fun transientFocusLossKeepsMedia3BehaviourAndUserPauseStaysPaused() {
        onMain { playback.playTrack(TRACK, uri()) }
        awaitUntil("full song starts") {
            onMain { playback.mainPositionMs() } >= 600L
        }

        // Ducking keeps the song playing with Media3's own volume reduction.
        val duck = takeAudioFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        Thread.sleep(400L)
        assertTrue("ducking keeps the song playing", onMain { playback.isMainPlaying() })
        assertTrue(playback.state.value is PlaybackState.PlayingMain)
        releaseAudioFocus(duck)

        // Transient suppression pauses the engine but keeps the play intent,
        // so focus return resumes it automatically.
        val transient = takeAudioFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        awaitUntil("transient focus loss suppresses playback") {
            !onMain { playback.isMainPlaying() }
        }
        assertTrue("transient loss keeps the coordinator's play intent", playback.state.value is PlaybackState.PlayingMain)
        assertTrue(onMain { controller!!.playWhenReady })
        releaseAudioFocus(transient)
        awaitUntil("playback resumes when transient focus returns") {
            onMain { playback.isMainPlaying() }
        }

        paceNotifications()
        val interrupted = takeAudioFocus(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        awaitUntil("transient focus loss suppresses playback again") {
            !onMain { playback.isMainPlaying() }
        }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        awaitUntil("user pause during the interruption is recorded") {
            playback.state.value is PlaybackState.MainPaused
        }
        releaseAudioFocus(interrupted)
        Thread.sleep(1_000L)
        assertFalse("a user pause during an interruption stays paused", onMain { playback.isMainPlaying() })
        assertFalse("the session does not resume on focus return", onMain { controller!!.playWhenReady })
    }

    // ---- Ticket 08: available background off screen -----------------------

    /** Ticket 08: with notifications available, off-screen controls still work. */
    @Test
    fun availableBackgroundKeepsOffScreenPlayPauseAndHeadphoneToggleWorking() {
        assertTrue("notifications must be granted", BackgroundPlaybackAvailability.canContinue(context))
        onMain { playback.setReaderOffScreen(true) }
        onMain { playback.playTrack(TRACK, uri()) }
        awaitUntil("full song starts off screen") { onMain { playback.mainPositionMs() } >= 500L }
        awaitUntil("session keeps Play/Pause off screen") {
            onMain { controller!!.isCommandAvailable(Player.COMMAND_PLAY_PAUSE) }
        }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        awaitUntil("headphone click pauses the off-screen song") {
            playback.state.value is PlaybackState.MainPaused
        }
        assertFalse(onMain { playback.isMainPlaying() })
        val pausedAt = onMain { playback.mainPositionMs() }
        sendMediaButton(KeyEvent.KEYCODE_HEADSETHOOK)
        awaitUntil("second headphone click resumes the off-screen song") {
            playback.state.value is PlaybackState.PlayingMain
        }
        assertTrue(onMain { playback.isMainPlaying() })
        assertTrue(onMain { playback.mainPositionMs() } + 400L >= pausedAt)
    }

    /** Takes permanent or transient focus as another app would. */
    private fun takeAudioFocus(gain: Int): AudioFocusRequest {
        val request = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setOnAudioFocusChangeListener { }
            .build()
        val result = audioManager.requestAudioFocus(request)
        assertEquals("audio focus gain $gain must be granted, got $result", AudioManager.AUDIOFOCUS_REQUEST_GRANTED, result)
        focusRequests += request
        return request
    }

    private fun releaseAudioFocus(request: AudioFocusRequest) {
        audioManager.abandonAudioFocusRequest(request)
        focusRequests -= request
    }

    /**
     * Waits until [lineId] is inside a pass away from the loop boundary, so a
     * boundary press can be asserted against the same pass and engine.
     */
    private fun awaitEarlyInLinePass(lineId: Long) {
        awaitUntil("line $lineId plays early in a pass") {
            val preview = playback.state.value as? PlaybackState.Previewing
            preview?.lineId == lineId &&
                (onMain { playback.previewPositionMs() ?: 0L }) in 100L..600L
        }
    }

    private fun submitQueue() {
        onMain {
            playback.submitBackgroundQueue(
                BackgroundLineQueue(
                    trackId = TRACK,
                    uri = uri(),
                    lines = listOf(
                        BackgroundLine(LINE_1, 200L, 3_000L),
                        BackgroundLine(LINE_2, 3_000L, 5_800L),
                        BackgroundLine(LINE_3, 5_800L, 7_900L),
                    ),
                ),
            )
        }
    }

    /**
     * Ticket 06: a media button key event reaches the session exactly like a
     * headphone click or a notification action does (ACTION_MEDIA_BUTTON).
     */
    private fun sendMediaButton(keyCode: Int) {
        val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
            .setComponent(ComponentName(context, PlaybackSessionService::class.java))
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        context.startService(intent)
    }

    private fun uri(): String = "file://${wavFile.absolutePath}"

    /** Makes sure the service finished onCreate before a controller connects. */
    private fun awaitServiceRunning() {
        val deadline = System.currentTimeMillis() + 5_000L
        while (!PlaybackSessionService.isRunning && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L)
        }
    }

    /** Waits for the previous test's service instance to be gone. */
    private fun awaitServiceStopped() {
        val deadline = System.currentTimeMillis() + 10_000L
        while (PlaybackSessionService.isRunning && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L)
        }
    }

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
        val view = controller?.let { ctrl ->
            onMain {
                "pb=${ctrl.playbackState} empty=${ctrl.currentTimeline.isEmpty} " +
                    "meta=${ctrl.mediaMetadata.subtitle} cmd=${ctrl.availableCommands}"
            }
        }
        val all = notificationManager.activeNotifications
            .filter { it.packageName == context.packageName }
            .joinToString { "${it.id}:${it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)}" }
        throw AssertionError(
            "timed out waiting for notification: $label; last=${last?.let(::describe)}; " +
                "all=[$all]; serviceRunning=${PlaybackSessionService.isRunning}; " +
                "state=${playback.state.value}; controllerView=$view",
        )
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

    /**
     * Android's notification service sheds enqueues when one package updates
     * too many notifications per second; each state change rebuilds the media
     * notification twice, so fast test clicks need a small gap between steps.
     */
    private fun paceNotifications() {
        Thread.sleep(800L)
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
        const val LINE_2 = 102L
        const val LINE_3 = 103L
        const val SONG_TITLE = "Ticket 04 Test Song"
        const val ARTIST = "Ticket 04 Artist"
        const val CURRENT_LINE = "This is the current lyric line"
        const val SECOND_LINE = "This is the second lyric line"
        const val THIRD_LINE = "This is the third lyric line"
    }
}
