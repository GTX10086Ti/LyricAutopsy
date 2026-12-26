package com.lyricautopsy.app.playback

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.MainActivity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.di.BaselineContentModule
import com.lyricautopsy.app.library.APP_PRIVATE_PERMISSION
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import javax.inject.Inject
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 06: tapping the media notification opens the app on the song and line
 * the notification shows, through the activity entry point that carries the
 * song and line identity, and a line change from the notification is reflected
 * in the reader.
 */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class PlaybackNotificationReturnDeviceTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var playback: PlaybackController

    @Inject
    lateinit var database: LyricAutopsyDatabase

    @Inject
    lateinit var trackDao: TrackDao

    private lateinit var context: Context
    private var wavFile: File? = null
    private var trackId = 0L

    @Before
    fun setUp() {
        hiltRule.inject()
        context = InstrumentationRegistry.getInstrumentation().targetContext
        trackId = 0L
        wavFile = null
    }

    @After
    fun tearDown() {
        onMain { playback.release() }
        context.stopService(Intent(context, PlaybackSessionService::class.java))
        val deadline = System.currentTimeMillis() + 5_000L
        while (PlaybackSessionService.isRunning && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L)
        }
        wavFile?.delete()
        if (trackId != 0L) {
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM tracks WHERE id = ?",
                arrayOf(trackId),
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun notificationTapOpensThatSongWithThatLineSelectedAndFollowsLineChanges() {
        grantNotificationPermission()
        // A file inside the app's private files directory keeps the media
        // health probe (which runs when the reader opens) playable.
        val wav = File(context.filesDir, "t06-return-tone.wav")
        wavFile = wav
        writeToneWav(wav, durationMs = 6_000)
        val fileUri = "file://${wav.absolutePath}"

        val unique = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val firstText = "First notification line"
        val secondText = "Second notification line"
        val thirdText = "Third notification line"
        val insertedTrackId = runBlocking {
            trackDao.insertTrackWithMediaSource(
                TrackEntity(
                    externalUuid = "t06-return-$unique",
                    title = SONG_TITLE,
                    artist = ARTIST,
                    durationMs = 6_000L,
                    primaryLanguage = "en",
                    sourceFingerprint = "t06-return-$unique",
                    createdAt = now,
                ),
                MediaSourceEntity(
                    trackId = 0L,
                    sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                    locator = fileUri,
                    healthState = MediaHealthState.HEALTHY.storageKey,
                    permissionState = APP_PRIVATE_PERMISSION,
                    permissionDetail = null,
                    createdAt = now,
                ),
                listOf(
                    lyricLine(order = 1, text = firstText, start = 0L, end = 2_000L),
                    lyricLine(order = 2, text = secondText, start = 2_000L, end = 4_000L),
                    lyricLine(order = 3, text = thirdText, start = 4_000L, end = 6_000L),
                ),
            )
        }
        trackId = insertedTrackId
        val lineIds = runBlocking {
            trackDao.observeLyricLines(insertedTrackId).first().sortedBy { it.lineOrder }
        }
        assertEquals(3, lineIds.size)

        context.startService(Intent(context, PlaybackSessionService::class.java))
        onMain {
            playback.setVolume(0f)
            playback.submitNowPlaying(
                NowPlayingMetadata(
                    trackId = insertedTrackId,
                    title = SONG_TITLE,
                    artist = ARTIST,
                    lines = mapOf(
                        lineIds[0].lyricLineId to firstText,
                        lineIds[1].lyricLineId to secondText,
                        lineIds[2].lyricLineId to thirdText,
                    ),
                ),
            )
            playback.submitBackgroundQueue(
                BackgroundLineQueue(
                    trackId = insertedTrackId,
                    uri = fileUri,
                    lines = listOf(
                        BackgroundLine(lineIds[0].lyricLineId, 0L, 2_000L),
                        BackgroundLine(lineIds[1].lyricLineId, 2_000L, 4_000L),
                        BackgroundLine(lineIds[2].lyricLineId, 4_000L, 6_000L),
                    ),
                ),
            )
            playback.previewLine(
                PreviewRequest(
                    trackId = insertedTrackId,
                    lineId = lineIds[1].lyricLineId,
                    uri = fileUri,
                    startMs = 2_000L,
                    endMs = 4_000L,
                    loop = true,
                    purpose = PlaybackPurpose.CURRENT_LINE,
                    repeatCount = 0,
                ),
            )
        }
        val playing = playback.state.value as PlaybackState.Previewing
        assertEquals(lineIds[1].lyricLineId, playing.lineId)

        val notification = awaitNotification("second line notification") {
            it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.contains(secondText) == true && it.actions?.size == 3
        }
        assertNotNull(notification.contentIntent)
        assertEquals(3, notification.actions?.size)

        // Tap the notification exactly as the system would: the session activity
        // opens MainActivity with the song and line identity.
        notification.contentIntent.send()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodes(hasTextTag("current_lyric_text", secondText))
                .fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodes(
                    hasTestTag("track_detail_song_title") and hasText(SONG_TITLE),
                ).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals(secondText)
        composeRule.onNodeWithTag("track_detail_song_title").assertTextEquals(SONG_TITLE)
        scrollToLyricRow("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        // Tapping the notification never interrupts the line it advertises.
        val stillPlaying = playback.state.value as PlaybackState.Previewing
        assertEquals(lineIds[1].lyricLineId, stillPlaying.lineId)
        assertTrue(onMain { playback.isPreviewPlaying() })

        // A line change made from the notification while the reader is open
        // selects the new playing line, so the screen and the audio agree.
        Thread.sleep(800L)
        val secondNotification = awaitNotification("second line controls") {
            it.actions?.size == 3 &&
                it.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                    ?.contains(secondText) == true
        }
        secondNotification.actions!![2].actionIntent.send()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            val state = playback.state.value as? PlaybackState.Previewing
            state?.lineId == lineIds[2].lyricLineId &&
                composeRule.onAllNodes(hasTextTag("current_lyric_text", thirdText))
                    .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals(thirdText)
        scrollToLyricRow("lyric_line_3")
        composeRule.onNodeWithTag("lyric_line_3").assertIsSelected()
        assertTrue(onMain { playback.isPreviewPlaying() })
    }

    private fun scrollToLyricRow(tag: String) {
        composeRule.onNodeWithTag("lyric_study_body").performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun entryPointIntentCarriesSongAndLineIdentity() {
        val playingLine = PlaybackSessionEntryPoint(trackId = 42L, lineId = 99L)
        assertEquals(
            playingLine,
            PlaybackSessionEntry.parse(PlaybackSessionEntry.intent(context, playingLine)),
        )
        val fullSong = PlaybackSessionEntryPoint(trackId = 42L, lineId = null)
        assertEquals(
            fullSong,
            PlaybackSessionEntry.parse(PlaybackSessionEntry.intent(context, fullSong)),
        )
        // An ordinary launcher/restored intent names no playback entry point.
        assertNull(PlaybackSessionEntry.parse(Intent(context, MainActivity::class.java)))
        assertNull(PlaybackSessionEntry.parse(null))
        // The session activity PendingIntent is always available, with or
        // without an active line.
        assertNotNull(PlaybackSessionEntry.pendingIntent(context, playingLine))
        assertNotNull(PlaybackSessionEntry.pendingIntent(context, null))
    }

    private fun hasTextTag(tag: String, text: String) = hasTestTag(tag) and hasText(text)

    private fun lyricLine(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        trackId = 0L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = end,
        rawLineNumber = order,
        rawText = text,
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.RAW.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun grantNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) return
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(context.packageName, permission)
    }

    private fun currentNotification(): Notification? =
        context.getSystemService(NotificationManager::class.java)
            .activeNotifications
            .firstOrNull {
                it.packageName == context.packageName &&
                    it.id == androidx.media3.session.DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID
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
        val text = last?.extras?.getCharSequence(Notification.EXTRA_TEXT)
        val actions = last?.actions?.map { it.title?.toString() }
        throw AssertionError(
            "timed out waiting for notification: $label; text=$text actions=$actions",
        )
    }

    private fun <T> onMain(block: () -> T): T {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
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
        const val SONG_TITLE = "Notification Return Song"
        const val ARTIST = "Ticket 06 Artist"
    }
}
