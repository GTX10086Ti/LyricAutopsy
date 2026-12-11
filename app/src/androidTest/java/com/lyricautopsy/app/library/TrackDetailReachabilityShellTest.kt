package com.lyricautopsy.app.library

import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import javax.inject.Inject

/** Reachability through the real Hilt activity shell at a compact device size. */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class TrackDetailReachabilityShellTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var trackDao: TrackDao

    @Inject
    lateinit var database: LyricAutopsyDatabase

    @Test
    fun lastLineAndNavigationControlsAreReachableAtOneAndOnePointThreeScale() {
        hiltRule.inject()
        val previousFontScale = shell("settings get system font_scale").trim()
        val previousWindow = shell("wm size").trim()
        val previousWindowOverride = Regex("(?m)^Override size:\\s*(\\d+x\\d+)\\s*$")
            .find(previousWindow)
            ?.groupValues
            ?.get(1)
        val testTrackId = seedTrack()

        try {
            // The MuMu device is density 320 dpi; 720x1280 px gives a fixed
            // 360x640 dp app window for this real Activity/Hilt flow.
            shell("wm size 720x1280")
            composeRule.waitUntil(timeoutMillis = 10_000) {
                val configuration = composeRule.activity.resources.configuration
                configuration.screenWidthDp in 340..380 &&
                    configuration.screenHeightDp in 580..680
            }

            listOf("1.0", "1.3").forEach { scale ->
                shell("settings put system font_scale $scale")
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    kotlin.math.abs(
                        composeRule.activity.resources.configuration.fontScale - scale.toFloat(),
                    ) < 0.01f
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("destination_SongLearning").performClick()
                composeRule.onNodeWithTag("open_track_$testTrackId").performScrollTo()
                composeRule.onNodeWithTag("open_track_$testTrackId").performClick()

                composeRule.onNodeWithTag("lyric_study_body")
                    .performScrollToNode(hasTestTag("lyric_line_40"))
                composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
                composeRule.onNodeWithTag("lyric_line_40").assertIsDisplayed().performClick()
                composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Shell line 40")
                composeRule.onNodeWithTag("line_previous").assertIsDisplayed().assertIsEnabled()
                composeRule.onNodeWithTag("line_next").assertIsDisplayed().assertIsNotEnabled()

                composeRule.onNodeWithTag("line_previous").performClick()
                composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Shell line 39")
                composeRule.onNodeWithTag("line_previous").assertIsDisplayed().assertIsEnabled()
                composeRule.onNodeWithTag("line_next").assertIsDisplayed().assertIsEnabled()
                composeRule.onNodeWithTag("line_next").performClick()
                composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Shell line 40")
                composeRule.onNodeWithTag("track_detail_song_title").assertIsDisplayed()
                composeRule.onNodeWithTag("track_detail_back").performClick()
            }
        } finally {
            // Restore global device settings even when an assertion fails.
            if (previousFontScale.isBlank() || previousFontScale == "null") {
                shell("settings delete system font_scale")
            } else {
                shell("settings put system font_scale $previousFontScale")
            }
            previousWindowOverride?.let { shell("wm size $it") } ?: shell("wm size reset")
            composeRule.waitForIdle()
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM tracks WHERE id = ?",
                arrayOf(testTrackId),
            )
            composeRule.waitForIdle()
        }
    }

    private fun seedTrack(): Long = runBlocking {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        trackDao.insertTrackWithMediaSource(
            track = TrackEntity(
                externalUuid = id,
                title = "Reachability shell fixture",
                artist = "Test fixture",
                durationMs = 40_000L,
                primaryLanguage = null,
                sourceFingerprint = "shell-$id",
                createdAt = now,
            ),
            mediaSource = MediaSourceEntity(
                trackId = 0L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://lyricautopsy.test/reachability",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = now,
            ),
            lyricLines = (1..40).map { order ->
                val start = (order - 1) * 1_000L
                LyricLineEntity(
                    trackId = 0L,
                    lineOrder = order,
                    rawStartTimeMs = start,
                    rawEndTimeMs = start + 1_000L,
                    rawLineNumber = order,
                    rawText = "[raw]Shell line $order",
                    startTimeMs = start,
                    endTimeMs = start + 1_000L,
                    timingSource = LyricTimingSource.RAW.storageKey,
                    normalizedText = "Shell line $order",
                    language = null,
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                )
            },
        )
    }

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation()
            .uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader()
            .use { it.readText() }
    }
}
