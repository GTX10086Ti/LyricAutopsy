package com.lyricautopsy.app.library

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 17 / P12 through the app's real settings sheet and SharedPreferences
 * store. The document hand-off is injected at the same seam production uses for
 * SAF, so no storage permission, network or external app is involved.
 */
@RunWith(AndroidJUnit4::class)
class PracticePreferencesTransferDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var store: SharedPreferencesPracticePreferencesStore
    private lateinit var uiStore: MutableState<SharedPreferencesPracticePreferencesStore>
    private val exported = mutableListOf<String>()
    private var nextRead: PracticePreferencesFileRead = PracticePreferencesFileRead.Cancelled
    private var layoutApplyCalls = 0
    private val transfer = PracticePreferencesTransfer(
        source = PracticePreferencesDocumentSource { callback -> callback(nextRead) },
        destination = PracticePreferencesDocumentDestination { json, callback ->
            exported += json
            callback(null)
        },
    )

    @Before
    fun freshPreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        prefs = context.getSharedPreferences(
            "practice_prefs_ticket17_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        prefs.edit().clear().commit()
        store = SharedPreferencesPracticePreferencesStore(prefs)
        exported.clear()
        layoutApplyCalls = 0
        nextRead = PracticePreferencesFileRead.Cancelled
    }

    @Test
    fun exportContainsOnlySettingsAndImportRestoresEveryChoiceAfterRestart() {
        store.setLayout(PracticeLayout.WORDS)
        store.setDragStepMs(200L)
        store.setNudgeStepMs(50L)
        store.setSpeed(0.5f)
        store.setRepeatCount(0)
        store.setGapMs(-1L)
        store.setAutoAudition(false)
        setDialog(store)

        composeRule.onNodeWithTag("practice_settings_export").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(1, exported.size)
        val json = exported.single()
        assertEquals(
            "{\"version\":1,\"settings\":{\"layout\":\"words\",\"drag\":200,\"fine\":50," +
                "\"speed\":0.5,\"count\":0,\"gap\":-1,\"auto\":false}}",
            json,
        )
        listOf("lyric", "startMs", "endMs", "uri", "clip", "note", "review").forEach {
            assertFalse("export leaked $it", json.contains(it, ignoreCase = true))
        }
        composeRule.onNodeWithTag("practice_settings_transfer_status").assertExists()

        // Change every selector in the same sheet, then import the saved file.
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_layout_option_waveform")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_drag_2000").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_fine_500").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_speed_1").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_count_3").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_gap_1000").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_auto").performScrollTo().performClick()
        assertEquals(PracticeLayout.WAVEFORM, store.preferences.value.layout)
        assertEquals(2_000L, store.preferences.value.dragStepMs)

        nextRead = PracticePreferencesFileRead.Text(json)
        composeRule.onNodeWithTag("practice_settings_import").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertPreferences(store.preferences.value, PracticeLayout.WORDS, 200L, 50L, 0.5f, 0, -1L, false)
        assertEquals(1, layoutApplyCalls)
        composeRule.onNodeWithTag("practice_settings_transfer_status").assertExists()

        // A new store over the same file models an app restart.
        val restarted = SharedPreferencesPracticePreferencesStore(prefs)
        setDialog(restarted)
        assertEquals(PracticeLayout.WORDS, restarted.preferences.value.layout)
        composeRule.onNodeWithTag("practice_settings_layout_selector").assertExists()
        composeRule.onNodeWithTag("practice_settings_drag_200").assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_fine_50").assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_speed_0.5").assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_count_0").assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_gap_-1").assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_auto").assertExists()
        assertFalse(restarted.preferences.value.autoAudition)
    }

    @Test
    fun legacyDocumentKeepsLayoutAndEveryRejectionLeavesAllPreferencesUntouched() {
        store.setLayout(PracticeLayout.WORDS)
        store.setDragStepMs(2_000L)
        store.setSpeed(0.75f)
        store.setRepeatCount(5)
        store.setGapMs(2_000L)
        setDialog(store)
        val untouched = prefs.all.toMap()

        val rejected = listOf(
            PracticePreferencesFileRead.Cancelled,
            PracticePreferencesFileRead.Unreadable("无法读取所选文件：测试故障"),
            PracticePreferencesFileRead.Text("""{"version":2,"settings":{}}"""),
            PracticePreferencesFileRead.Text("""{"settings":{"drag":1000}}"""),
            PracticePreferencesFileRead.Text("""{"version":1}"""),
            PracticePreferencesFileRead.Text(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":1,"count":0,"auto":true}}""",
            ),
            PracticePreferencesFileRead.Text(
                """{"version":1,"settings":{"drag":300,"fine":200,"speed":1,"count":0,"gap":0,"auto":true}}""",
            ),
            PracticePreferencesFileRead.Text(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":1.5,"count":0,"gap":0,"auto":true}}""",
            ),
            PracticePreferencesFileRead.Text(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":"0.5","count":0,"gap":0,"auto":true}}""",
            ),
            PracticePreferencesFileRead.Text(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":0.51,"count":0,"gap":0,"auto":true}}""",
            ),
            PracticePreferencesFileRead.Text(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":0.5000001,"count":0,"gap":0,"auto":true}}""",
            ),
            PracticePreferencesFileRead.Text(
                """{"version":1,"settings":{"drag":1000,"fine":200,"speed":1,"count":0,"gap":0,"auto":"yes"}}""",
            ),
            PracticePreferencesFileRead.Text(
                """{"version":1,"segments":[{"line":1,"text":"hi","startMs":0,"endMs":100}]}""",
            ),
            PracticePreferencesFileRead.Text("""{"version":1,"settings":{"drag":""""),
        )
        rejected.forEach { read ->
            nextRead = read
            composeRule.onNodeWithTag("practice_settings_import").performScrollTo().performClick()
            composeRule.waitForIdle()
            assertEquals("a rejected import changed preferences: $read", untouched, prefs.all.toMap())
            composeRule.onNodeWithTag("practice_settings_transfer_status").assertExists()
        }
        assertEquals(0, layoutApplyCalls)

        val legacy = """{"version":1,"settings":{"drag":500,"fine":100,"speed":0.75,"count":5,"gap":2000,"auto":true}}"""
        nextRead = PracticePreferencesFileRead.Text(legacy)
        composeRule.onNodeWithTag("practice_settings_import").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertPreferences(store.preferences.value, PracticeLayout.WORDS, 500L, 100L, 0.75f, 5, 2_000L, true)
        assertEquals(0, layoutApplyCalls)
    }

    /**
     * Ticket 33: the reset contract is what the learner can see, not how many
     * times a cancellation callback fired. Playback-request assertions for the
     * same reset live in TrackDetailPlaybackUiTest, through the app shell.
     */
    @Test
    fun resetRestoresAllDefaultsShownInTheSheet() {
        store.setLayout(PracticeLayout.WORDS)
        store.setDragStepMs(200L)
        store.setNudgeStepMs(50L)
        store.setSpeed(0.5f)
        store.setRepeatCount(3)
        store.setGapMs(-1L)
        store.setAutoAudition(false)
        setDialog(store)

        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("逐词拼选", substring = true)
        composeRule.onNodeWithTag("practice_settings_speed_0.5").assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_count_3").assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_gap_-1").assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_auto").assertIsOff()

        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("波形选段", substring = true)
        composeRule.onNodeWithTag("practice_settings_drag_1000").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_fine_200").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_speed_1").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_count_0").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_gap_0").performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag("practice_settings_auto").performScrollTo().assertIsOn()
        assertPreferences(
            store.preferences.value,
            PracticeLayout.WAVEFORM,
            1_000L,
            200L,
            1f,
            0,
            0L,
            true,
        )

        // A second reset with Waveform already selected leaves the same visible
        // defaults; there is no layout change to cancel.
        composeRule.onNodeWithTag("practice_settings_reset").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_settings_layout_selector")
            .assertTextContains("波形选段", substring = true)
        composeRule.onNodeWithTag("practice_settings_speed_1").performScrollTo().assertIsSelected()
        assertPreferences(
            store.preferences.value,
            PracticeLayout.WAVEFORM,
            1_000L,
            200L,
            1f,
            0,
            0L,
            true,
        )
    }

    private fun setDialog(value: SharedPreferencesPracticePreferencesStore) {
        if (!::uiStore.isInitialized) {
            uiStore = mutableStateOf(value)
            // Compose allows one setContent per test; a restart is modelled by
            // swapping the store the same sheet observes.
            composeRule.setContent {
                MaterialTheme {
                    val current = uiStore.value
                    PracticeSettingsDialog(
                        preferences = current.preferences.collectAsState().value,
                        onChangeLayout = { current.setLayout(it) },
                        onChangeDragStep = { current.setDragStepMs(it) },
                        onChangeNudgeStep = { current.setNudgeStepMs(it) },
                        onChangeAutoAudition = { current.setAutoAudition(it) },
                        onChangeSpeed = { current.setSpeed(it) },
                        onChangeRepeatCount = { current.setRepeatCount(it) },
                        onChangeGapMs = { current.setGapMs(it) },
                        onReset = {
                            if (current.preferences.value.layout != PracticePreferences.DEFAULT_LAYOUT) {
                                layoutApplyCalls += 1
                            }
                            current.reset()
                        },
                        onApplyPreferences = { current.applyAll(it) },
                        onBeforeLayoutApply = { layoutApplyCalls += 1 },
                        onDismiss = {},
                        preferencesTransfer = transfer,
                    )
                }
            }
        } else {
            composeRule.runOnIdle { uiStore.value = value }
        }
        composeRule.waitForIdle()
    }

    private fun assertPreferences(
        actual: PracticePreferences,
        layout: PracticeLayout,
        drag: Long,
        fine: Long,
        speed: Float,
        count: Int,
        gap: Long,
        auto: Boolean,
    ) {
        assertEquals(layout, actual.layout)
        assertEquals(drag, actual.dragStepMs)
        assertEquals(fine, actual.nudgeStepMs)
        assertEquals(speed, actual.speed)
        assertEquals(count, actual.repeatCount)
        assertEquals(gap, actual.gapMs)
        assertEquals(auto, actual.autoAudition)
    }
}
