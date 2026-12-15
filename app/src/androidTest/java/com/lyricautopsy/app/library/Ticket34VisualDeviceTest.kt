package com.lyricautopsy.app.library

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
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
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import javax.inject.Inject

/**
 * Ticket 34 visual evidence. Screenshots are captured by the device's own
 * `screencap` so they show exactly what a learner sees in the Hilt app shell
 * at 360 dp. The parent records the storyboard comparison from these PNGs.
 */
@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
@RunWith(AndroidJUnit4::class)
class Ticket34VisualDeviceTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var trackDao: TrackDao

    @Inject
    lateinit var database: LyricAutopsyDatabase

    private var trackId = 0L
    private lateinit var previousFontScale: String
    private lateinit var previousNightMode: String
    private var previousWindowOverride: String? = null

    private val longJapaneseLine =
        "夕暮れが静かに残って、遠くの駅から帰る人たちの声が聞こえて、私はまだその場に立ち尽くしていました"

    @Before
    fun prepare() {
        hiltRule.inject()
        previousFontScale = shell("settings get system font_scale").trim()
        previousNightMode = Regex("Night mode:\\s*(yes|no|auto)")
            .find(shell("cmd uimode night"))?.groupValues?.get(1) ?: "auto"
        previousWindowOverride = Regex("(?m)^Override size:\\s*(\\d+x\\d+)\\s*$")
            .find(shell("wm size"))?.groupValues?.get(1)
        // The storyboard comparison starts from the default Waveform layout;
        // earlier tests may have left Words or Compact in the app preferences.
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("listening_practice_preferences", Context.MODE_PRIVATE)
            .edit().clear().commit()
        shell("mkdir -p /sdcard/LyricAutopsyT34")
        shell("wm size 720x1280")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.activity.resources.configuration.screenWidthDp in 340..380
        }
        trackId = seedTrack()
    }

    @After
    fun restore() {
        if (previousFontScale.isBlank() || previousFontScale == "null") {
            shell("settings delete system font_scale")
        } else {
            shell("settings put system font_scale $previousFontScale")
        }
        shell("cmd uimode night $previousNightMode")
        previousWindowOverride?.let { shell("wm size $it") } ?: shell("wm size reset")
        if (trackId != 0L) {
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM tracks WHERE id = ?",
                arrayOf(trackId),
            )
        }
        composeRule.waitForIdle()
    }

    @Test
    fun captureStoryboardComparisonScreenshots() {
        listOf("1.0" to "no", "1.0" to "yes", "1.3" to "no", "1.3" to "yes")
            .forEach { (scale, night) ->
                applyDisplay(scale, night)
                openDetail()
                selectLongJapaneseLine()
                val theme = if (night == "yes") "dark" else "light"
                val collapsedName = if (theme == "light" && scale == "1.3") {
                    "t34_long_japanese_collapsed_light_1.3_360dp"
                } else {
                    "t34_collapsed_${theme}_${scale}_360dp"
                }
                capture(collapsedName)

                expandPractice()
                // The preference store caches its flow, so choose the
                // storyboard's default explicitly rather than assuming a
                // previous test did not leave Words or Compact selected.
                chooseLayout("waveform")
                capture("t34_expanded_${theme}_${scale}_360dp")

                if (theme == "light" && scale == "1.0") {
                    captureLayoutVariants()
                }

                composeRule.onNodeWithTag("track_detail_back").performClick()
                composeRule.waitForIdle()
            }
    }

    @Test
    fun keyboardReachabilityWaveform() = checkKeyboardReachability("waveform")

    @Test
    fun keyboardReachabilityCompact() = checkKeyboardReachability("compact")

    @Test
    fun keyboardReachabilityWords() = checkKeyboardReachability("words")

    private fun checkKeyboardReachability(layout: String) {
        applyDisplay("1.3", "no")
        openDetail()
        selectLongJapaneseLine()
        expandPractice()
        chooseLayout(layout)
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_end_time_input").performScrollTo()
        waitForInputDisplayed()
        composeRule.onNodeWithTag("practice_end_time_input").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { keyboardShown() }

        val body = composeRule.onNodeWithTag("lyric_study_body")
        val before = composeRule.onNodeWithTag("practice_end_time_input")
            .fetchSemanticsNode().boundsInRoot.top
        body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -240f) }
        composeRule.waitForIdle()
        val after = composeRule.onNodeWithTag("practice_end_time_input")
            .fetchSemanticsNode().boundsInRoot.top
        org.junit.Assert.assertNotEquals(
            "$layout: the lyric list did not scroll with the keyboard open",
            before,
            after,
        )
        // The active input can be brought back with the keyboard still up.
        body.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 240f) }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_end_time_input").performScrollTo()
        waitForInputDisplayed()
        capture("t34_keyboard_${layout}_light_1.3_360dp")
        shell("input keyevent 4")
        composeRule.waitUntil(timeoutMillis = 10_000) { !keyboardShown() }
        composeRule.waitForIdle()
    }

    private fun waitForInputDisplayed() {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("practice_end_time_input")
                .fetchSemanticsNodes().any { node ->
                    val bounds = node.boundsInRoot
                    bounds.height > 0f && bounds.top < 1_200f && bounds.bottom > 0f
                }
        }
    }

    private fun captureLayoutVariants() {
        listOf("waveform", "compact", "words").forEach { layout ->
            chooseLayout(layout)
            composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
            if (layout == "compact") {
                capture("t34_compact_options_closed_light_1.0_360dp")
                composeRule.onNodeWithTag("practice_options_toggle").performClick()
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("practice_speed_0.5").assertIsDisplayed()
                capture("t34_compact_options_open_light_1.0_360dp")
                composeRule.onNodeWithTag("practice_options_toggle").performClick()
                composeRule.waitForIdle()
            } else {
                capture("t34_layout_${layout}_light_1.0_360dp")
            }
        }
    }

    private fun chooseLayout(layout: String) {
        composeRule.onNodeWithTag("practice_layout_selector").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_layout_option_$layout").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
    }

    private fun applyDisplay(fontScale: String, night: String) {
        shell("settings put system font_scale $fontScale")
        shell("cmd uimode night $night")
        composeRule.waitUntil(timeoutMillis = 10_000) {
            kotlin.math.abs(
                composeRule.activity.resources.configuration.fontScale - fontScale.toFloat(),
            ) < 0.01f
        }
        composeRule.waitForIdle()
    }

    private fun openDetail() {
        composeRule.onNodeWithTag("destination_SongLearning").performClick()
        composeRule.onNodeWithTag("open_track_$trackId").performScrollTo()
        composeRule.onNodeWithTag("open_track_$trackId").performClick()
        composeRule.waitForIdle()
    }

    private fun selectLongJapaneseLine() {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_3"))
        composeRule.onNodeWithTag("lyric_line_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("original_line_3"))
        composeRule.waitForIdle()
    }

    private fun expandPractice() {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_3"))
        composeRule.onNodeWithTag("practice_expand_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_editor_3").assertIsDisplayed()
    }

    private fun capture(name: String) {
        composeRule.waitForIdle()
        shell("screencap -p /sdcard/LyricAutopsyT34/$name.png")
    }

    private fun keyboardShown(): Boolean = shell("dumpsys input_method")
        .contains("mInputShown=true")

    private fun seedTrack(): Long = runBlocking {
        val uuid = UUID.randomUUID().toString()
        trackDao.insertTrackWithMediaSource(
            track = TrackEntity(
                externalUuid = uuid,
                title = "Ticket 34 visual fixture",
                artist = "Test fixture",
                durationMs = 12_000L,
                primaryLanguage = "ja",
                sourceFingerprint = "ticket34-$uuid",
                createdAt = System.currentTimeMillis(),
            ),
            mediaSource = MediaSourceEntity(
                trackId = 0L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://lyricautopsy.test/ticket34",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = System.currentTimeMillis(),
            ),
            lyricLines = listOf(
                line(1, "最初の短い行", 0L, 1_500L),
                line(2, "次の短い行", 1_500L, 3_000L),
                line(3, longJapaneseLine, 3_000L, 5_500L),
                line(4, "そのあとの短い行", 5_500L, 7_000L),
                line(5, "最後の短い行", 7_000L, 8_500L),
            ),
        )
    }

    private fun line(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 0L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "ja",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun shell(command: String): String {
        val descriptor = InstrumentationRegistry.getInstrumentation()
            .uiAutomation
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
            .bufferedReader()
            .use { it.readText() }
    }
}
