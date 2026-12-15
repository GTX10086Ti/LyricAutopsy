package com.lyricautopsy.app.audioimport

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.fileimport.IMPORT_ROUTE_PREFS_NAME
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.ImportRoutePreferences
import com.lyricautopsy.app.fileimport.ImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.NO_OTHER_APP_HANDLER_MESSAGE
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.fileimport.SharedPreferencesImportRoutePreferencesStore
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ImportRouteFlowTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun defaultSystemRouteAndArrowSheetBackReturnsFocusAndBlocksBusyLaunches() {
        val registry = ControlledResultRegistry()
        val store = InMemoryImportRoutePreferencesStore()
        val resolver = FakePickerRouteResolver(
            audioHandlerLabel = "MT 管理器",
            lrcHandlerLabel = "MT 管理器",
        )
        setGuidedScreen(
            composeRule,
            registry,
            routeStore = store,
            routeResolver = resolver,
        )
        composeRule.openGuidedImport()

        composeRule.onNodeWithTag("picker_source_hint").assert(hasText("通过系统选择器打开"))
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("select_audio_route")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertContentDescriptionEquals("切换音频选择方式")
        composeRule.assertMinTouchTarget("select_audio")
        composeRule.assertMinTouchTarget("select_audio_route")
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)

        composeRule.runOnUiThread { composeRule.activity.window.decorView.requestFocus() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("select_audio_route").performClick()
        composeRule.waitForTag("route_sheet_title")
        composeRule.onNodeWithTag("route_sheet_title").assertTextContains("选择音频的方式")
        composeRule.onNodeWithTag("route_option_system")
            .assertIsDisplayed()
            .assertIsSelected()
            .assert(hasText("系统选择器"))
            .assert(hasText("Android 文件"))
        composeRule.onNodeWithTag("route_option_other_app")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assert(hasText("其他应用"))
            .assert(hasText("MT 管理器", substring = true))
        composeRule.onNodeWithTag("route_sheet_close").assertContentDescriptionEquals("关闭")
        composeRule.assertMinTouchTarget("route_option_system")
        composeRule.assertMinTouchTarget("route_option_other_app")
        composeRule.assertMinTouchTarget("route_sheet_close")
        assertEquals(0, registry.audioLaunchCount)

        // Back closes the sheet first, keeps the step and returns focus to the arrow.
        composeRule.onNodeWithTag("import_toolbar_title").assertIsDisplayed()
        pressSystemBack()
        composeRule.waitUntilGone("route_sheet_title")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_toolbar_title").assertIsDisplayed()
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("select_audio_route")
                .fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Focused) == true
                }
        }
        composeRule.onNodeWithTag("select_audio_route").assertIsFocused()
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)
        assertEquals(0, registry.audioLaunchCount)

        // Choosing Open Document launches the SAF contract and locks repeats while busy.
        composeRule.onNodeWithTag("select_audio_route").performClick()
        composeRule.waitForTag("route_option_system")
        composeRule.onNodeWithTag("route_option_system").performClick()
        composeRule.waitUntilGone("route_sheet_title")
        composeRule.waitForIdle()
        assertEquals(1, registry.audioSystemLaunchCount)
        assertEquals(0, registry.audioOtherLaunchCount)
        composeRule.onNodeWithTag("select_audio").assertIsNotEnabled()
        composeRule.onNodeWithTag("select_audio_route").assertIsNotEnabled()
        composeRule.onNodeWithTag("select_audio").performClick()
        assertEquals(1, registry.audioLaunchCount)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)

        registry.deliverPendingAudio(audioSelection())
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("select_lrc_route")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertContentDescriptionEquals("切换歌词选择方式")
        composeRule.assertMinTouchTarget("select_lrc_route")
        composeRule.onNodeWithTag("picker_source_hint").assert(hasText("通过系统选择器打开"))
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.lyrics)

        composeRule.onNodeWithTag("select_lrc_route").performClick()
        composeRule.waitForTag("route_sheet_title")
        composeRule.onNodeWithTag("route_sheet_title").assertTextContains("选择歌词的方式")
        composeRule.onNodeWithTag("route_sheet_close").performClick()
        composeRule.waitUntilGone("route_sheet_title")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_toolbar_title").assertIsDisplayed()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("select_lrc_route")
                .fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Focused) == true
                }
        }
        composeRule.onNodeWithTag("select_lrc_route").assertIsFocused()
    }

    @Test
    fun mixedDirectionsPersistIndependentlyAcrossRestart() {
        val prefsName = "ticket03_routes_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        try {
            val registry = ControlledResultRegistry()
            val resolver = FakePickerRouteResolver(
                audioHandlerLabel = "MT 管理器",
                lrcHandlerLabel = "MT 管理器",
            )
            val storeState = mutableStateOf<ImportRoutePreferencesStore>(
                SharedPreferencesImportRoutePreferencesStore(prefs),
            )
            val generation = mutableIntStateOf(0)
            composeRule.setContent {
                val store = storeState.value
                key(generation.intValue) {
                    CompositionLocalProvider(
                        LocalActivityResultRegistryOwner provides RegistryOwner(registry),
                    ) {
                        LyricAutopsyTheme {
                            SongLearningScreen(
                                contentProvider = testContentProvider(),
                                audioImportDraftFactory = AudioImportDraftFactory(FakeAudioEnvironment()),
                                lrcImportInteractor = LrcImportInteractor(FakeLrcEnvironment()),
                                trackImporter = CountingTrackImporter(),
                                trackImportRepository = FakeImportRepository(),
                                importRoutePreferencesStore = store,
                                pickerRouteResolver = resolver,
                            )
                        }
                    }
                }
            }

            // Session 1: audio through other app, lyrics through the system picker.
            openFlow()
            composeRule.onNodeWithTag("select_audio_route").performClick()
            composeRule.waitForTag("route_option_other_app")
            composeRule.onNodeWithTag("route_option_other_app").assertIsEnabled().performClick()
            composeRule.waitUntilGone("route_sheet_title")
            composeRule.waitForIdle()
            assertEquals(1, registry.audioOtherLaunchCount)
            assertEquals(0, registry.audioSystemLaunchCount)
            registry.deliverPendingAudio(audioSelection())
            composeRule.waitForTag("select_lrc_lyrics")
            assertEquals(PickerRoute.OTHER_APP, storeState.value.preferences.value.audio)
            assertEquals(PickerRoute.SYSTEM, storeState.value.preferences.value.lyrics)
            composeRule.onNodeWithTag("picker_source_hint").assert(hasText("通过系统选择器打开"))

            registry.lrcResults.add(lrcSelection())
            composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
            composeRule.waitForTag("check_lrc_name")
            assertEquals(1, registry.lrcSystemLaunchCount)
            assertEquals(0, registry.lrcOtherLaunchCount)
            assertEquals(PickerRoute.OTHER_APP, storeState.value.preferences.value.audio)
            assertEquals(PickerRoute.SYSTEM, storeState.value.preferences.value.lyrics)

            // Restart: a new store instance reads the app-private preferences.
            restart(
                storeState,
                generation,
                SharedPreferencesImportRoutePreferencesStore(prefs),
            )
            openFlow()
            composeRule.onNodeWithTag("picker_source_hint").assert(hasText("通过其他应用打开"))
            composeRule.onNodeWithTag("select_audio_route").performClick()
            composeRule.waitForTag("route_option_other_app")
            composeRule.onNodeWithTag("route_option_other_app").assertIsSelected()
            composeRule.onNodeWithTag("route_sheet_close").performClick()
            composeRule.waitUntilGone("route_sheet_title")

            // Session 2 switches audio to the system picker (mixed direction 2)
            // and then chooses other app for lyrics.
            composeRule.onNodeWithTag("select_audio_route").performClick()
            composeRule.waitForTag("route_option_system")
            composeRule.onNodeWithTag("route_option_system").performClick()
            composeRule.waitUntilGone("route_sheet_title")
            composeRule.waitForIdle()
            assertEquals(1, registry.audioSystemLaunchCount)
            assertEquals(1, registry.audioOtherLaunchCount)
            registry.deliverPendingAudio(audioSelection())
            composeRule.waitForTag("select_lrc_lyrics")
            assertEquals(PickerRoute.SYSTEM, storeState.value.preferences.value.audio)
            assertEquals(PickerRoute.SYSTEM, storeState.value.preferences.value.lyrics)
            // Cancelled selection did not change memory before this success.
            composeRule.onNodeWithTag("picker_source_hint").assert(hasText("通过系统选择器打开"))

            composeRule.onNodeWithTag("select_lrc_route").performClick()
            composeRule.waitForTag("route_option_other_app")
            composeRule.onNodeWithTag("route_option_other_app").performClick()
            composeRule.waitUntilGone("route_sheet_title")
            composeRule.waitForIdle()
            assertEquals(1, registry.lrcOtherLaunchCount)
            registry.deliverPendingLrc(lrcSelection())
            composeRule.waitForTag("check_lrc_name")
            assertEquals(PickerRoute.SYSTEM, storeState.value.preferences.value.audio)
            assertEquals(PickerRoute.OTHER_APP, storeState.value.preferences.value.lyrics)

            // Restart again: both mixed directions are remembered separately.
            restart(
                storeState,
                generation,
                SharedPreferencesImportRoutePreferencesStore(prefs),
            )
            assertEquals(PickerRoute.SYSTEM, storeState.value.preferences.value.audio)
            assertEquals(PickerRoute.OTHER_APP, storeState.value.preferences.value.lyrics)
            openFlow()
            composeRule.onNodeWithTag("picker_source_hint").assert(hasText("通过系统选择器打开"))
        } finally {
            context.deleteSharedPreferences(prefsName)
        }
    }

    @Test
    fun cancelledFailedAndOutOfOrderResultsKeepDraftPreviewAndPreference() {
        val registry = ControlledResultRegistry()
        val store = InMemoryImportRoutePreferencesStore()
        val resolver = FakePickerRouteResolver(
            audioHandlerLabel = "MT 管理器",
            lrcHandlerLabel = "MT 管理器",
        )
        setGuidedScreen(
            composeRule,
            registry,
            routeStore = store,
            routeResolver = resolver,
        )
        composeRule.openGuidedImport()

        // Audio candidate chosen through other app is cancelled: memory stays system.
        composeRule.onNodeWithTag("select_audio_route").performClick()
        composeRule.waitForTag("route_option_other_app")
        composeRule.onNodeWithTag("route_option_other_app").performClick()
        composeRule.waitUntilGone("route_sheet_title")
        composeRule.waitForIdle()
        val cancelledAudioLaunch = registry.audioDeliveries.lastIndex
        registry.deliverPendingAudio(null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_step_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("select_audio").assertIsEnabled()
        composeRule.onNodeWithTag("audio_selected_card").assertDoesNotExist()
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)
        assertEquals(1, registry.audioOtherLaunchCount)

        // Out-of-order success from the cancelled launch is ignored.
        registry.deliverAudioForLaunch(cancelledAudioLaunch, audioSelection())
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_selected_card").assertDoesNotExist()
        composeRule.onNodeWithTag("import_step_audio").assertIsDisplayed()

        // Successful other-app audio selection is remembered.
        composeRule.onNodeWithTag("select_audio_route").performClick()
        composeRule.waitForTag("route_option_other_app")
        composeRule.onNodeWithTag("route_option_other_app").performClick()
        composeRule.waitUntilGone("route_sheet_title")
        composeRule.waitForIdle()
        registry.deliverPendingAudio(audioSelection())
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("audio_file_name").assertTextContains("fixture.flac")
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.audio)

        // Superseded LRC attempt: system launch cancelled, other-app launch pending.
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForIdle()
        val supersededLrcLaunch = registry.lrcDeliveries.lastIndex
        registry.deliverPendingLrc(null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("select_lrc_route").performClick()
        composeRule.waitForTag("route_option_other_app")
        composeRule.onNodeWithTag("route_option_other_app").performClick()
        composeRule.waitUntilGone("route_sheet_title")
        composeRule.waitForIdle()
        registry.deliverLrcForLaunch(supersededLrcLaunch, lrcSelection())
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsNotEnabled()
        composeRule.onNodeWithTag("check_lrc_name").assertDoesNotExist()
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.lyrics)

        // File-specific wrong-content rejection keeps the audio card and preference.
        registry.deliverPendingLrc(lrcSelection("content://fixture/lrc/wrong"))
        composeRule.waitForTag("retry_select_lyrics")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("notes.txt", substring = true))
            .assert(hasText("时间戳", substring = true))
            .assert(hasText("重新选择", substring = true))
        composeRule.onNodeWithTag("audio_file_name").assertTextContains("fixture.flac")
        composeRule.onNodeWithTag("check_lrc_name").assertDoesNotExist()
        composeRule.onNodeWithTag("retry_select_lyrics").assertIsDisplayed().assertIsEnabled()
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.lyrics)

        // Retry uses the remembered system route and succeeds; the failed
        // other-app attempt did not change remembered lyrics memory.
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/2"))
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("check_lrc_name").assertTextContains("alternate.lrc")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(1)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.lyrics)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.audio)
        assertEquals(1, registry.lrcOtherLaunchCount)
        assertEquals(2, registry.lrcSystemLaunchCount)
    }

    @Test
    fun missingHandlerFallsBackWithExplanationKeepsDraftAndDoesNotAdvance() {
        val registry = ControlledResultRegistry()
        val store = InMemoryImportRoutePreferencesStore(
            ImportRoutePreferences(audio = PickerRoute.OTHER_APP, lyrics = PickerRoute.OTHER_APP),
        )
        val resolver = FakePickerRouteResolver()
        setGuidedScreen(
            composeRule,
            registry,
            routeStore = store,
            routeResolver = resolver,
        )
        composeRule.openGuidedImport()

        // Remembered other-app route with no handler displays the system fallback.
        composeRule.onNodeWithTag("picker_source_hint").assert(hasText("通过系统选择器打开"))
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("picker_route_notice")
        composeRule.onNodeWithTag("picker_route_notice")
            .assertIsDisplayed()
            .assert(hasText(NO_OTHER_APP_HANDLER_MESSAGE))
        assertEquals(1, registry.audioSystemLaunchCount)
        assertEquals(0, registry.audioOtherLaunchCount)
        composeRule.onNodeWithTag("import_step_audio").assertIsDisplayed()

        // Cancelling the fallback picker keeps draft, explanation and remembered route.
        registry.deliverPendingAudio(null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_step_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_route_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("select_audio").assertIsEnabled()
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.audio)
        composeRule.onNodeWithTag("import_step_audio").assert(hasText("音频", substring = true))

        // A successful system selection clears the notice and remembers system.
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForIdle()
        registry.deliverPendingAudio(audioSelection())
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("audio_file_name").assertTextContains("fixture.flac")
        composeRule.onNodeWithTag("picker_route_notice").assertDoesNotExist()
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.lyrics)

        // Missing remembered LRC handler falls back on step 2 and keeps the audio card.
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("picker_route_notice")
        composeRule.onNodeWithTag("picker_route_notice").assert(hasText(NO_OTHER_APP_HANDLER_MESSAGE))
        assertEquals(1, registry.lrcSystemLaunchCount)
        assertEquals(0, registry.lrcOtherLaunchCount)
        registry.deliverPendingLrc(null)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_step_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_file_name").assertTextContains("fixture.flac")
        composeRule.onNodeWithTag("picker_route_notice").assertIsDisplayed()
        composeRule.onNodeWithTag("check_lrc_name").assertDoesNotExist()
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.lyrics)

        registry.lrcResults.add(lrcSelection())
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("picker_route_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("check_lrc_name").assertTextContains("fixture.lrc")
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(2)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.lyrics)
    }

    @Test
    fun genericMimeAudioStreamAcceptedAndLrcRejectionsStayFileSpecific() {
        val registry = ControlledResultRegistry()
        val audioEnvironment = FakeAudioEnvironment(
            displayNameById = mapOf("1" to "recording.bin"),
            mimeType = "application/octet-stream",
        )
        val lrcEnvironment = FakeLrcEnvironment()
        setGuidedScreen(
            composeRule,
            registry,
            audioEnvironment = audioEnvironment,
            lrcEnvironment = lrcEnvironment,
        )
        composeRule.openGuidedImport()

        registry.audioResults.add(audioSelection("content://fixture/audio/1"))
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("audio_file_name").assertTextContains("recording.bin")
        composeRule.onNodeWithTag("audio_file_duration").assertTextContains("时长：3:45")
        composeRule.onNodeWithTag("import_step_lyrics").assertIsDisplayed()

        // Zero-byte/empty LRC rejection.
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/empty"))
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("retry_select_lyrics")
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("empty.lrc", substring = true))
            .assert(hasText("为空", substring = true))
            .assert(hasText("重新选择", substring = true))
        composeRule.onNodeWithTag("import_step_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_file_name").assertTextContains("recording.bin")
        composeRule.onNodeWithTag("check_lrc_name").assertDoesNotExist()

        // Unreadable LRC rejection.
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/unreadable"))
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForTag("retry_select_lyrics")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("import_error_message")
                .fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Text)
                        ?.any { it.text.contains("无法读取") } == true
                }
        }
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("fixture.lrc", substring = true))
            .assert(hasText("无法读取", substring = true))
        composeRule.onNodeWithTag("import_step_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("check_lrc_name").assertDoesNotExist()

        // Plain wrong-content rejection keeps the retry action and does not advance.
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/wrong"))
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForTag("retry_select_lyrics")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("import_error_message")
                .fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(SemanticsProperties.Text)
                        ?.any { it.text.contains("notes.txt") } == true
                }
        }
        composeRule.onNodeWithTag("import_error_message")
            .assert(hasText("notes.txt", substring = true))
            .assert(hasText("时间戳", substring = true))
            .assert(hasText("重新选择", substring = true))
        composeRule.onNodeWithTag("import_step_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("check_lrc_name").assertDoesNotExist()

        // Valid content still advances.
        registry.lrcResults.add(lrcSelection())
        composeRule.onNodeWithTag("retry_select_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("check_lrc_name").assertTextContains("fixture.lrc")
        composeRule.onNodeWithTag("import_error_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
    }

    @Test
    fun busyPickerBlocksArrowAndSheetCannotReopenWhileValidating() {
        val audioLatch = java.util.concurrent.CountDownLatch(1)
        val registry = ControlledResultRegistry()
        setGuidedScreen(
            composeRule,
            registry,
            audioEnvironment = FakeAudioEnvironment(persistLatch = audioLatch),
        )
        try {
            composeRule.openGuidedImport()
            registry.audioResults.add(audioSelection())
            composeRule.onNodeWithTag("select_audio").performClick()
            composeRule.waitForTag("import_busy_progress")
            composeRule.onNodeWithTag("select_audio_route").assertIsNotEnabled()
            composeRule.onNodeWithTag("select_audio_route").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("route_sheet_title").assertDoesNotExist()
            assertEquals(1, registry.audioSystemLaunchCount)
            audioLatch.countDown()
            composeRule.waitForTag("select_lrc_lyrics")
        } finally {
            audioLatch.countDown()
        }
    }

    private fun openFlow() {
        composeRule.onNodeWithTag("open_import_song").performClick()
        composeRule.waitForTag("import_toolbar_title")
    }

    private fun restart(
        storeState: androidx.compose.runtime.MutableState<ImportRoutePreferencesStore>,
        generation: androidx.compose.runtime.MutableIntState,
        newStore: ImportRoutePreferencesStore,
    ) {
        composeRule.runOnIdle {
            storeState.value = newStore
            generation.intValue += 1
        }
        composeRule.waitForIdle()
        composeRule.waitUntilGone("import_toolbar_title")
        composeRule.onNodeWithTag("open_import_song").assertIsDisplayed()
    }

    private fun pressSystemBack() {
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    private fun testContentProvider() = object : BaselineContentProvider {
        override fun summary(destination: PrimaryDestination): String = when (destination) {
            PrimaryDestination.SongLearning -> "学歌：从本地曲库导入歌曲，浏览歌词并学习词条。"
            PrimaryDestination.GlobalReview -> "背词：在本地复习已收藏的词条，并查看它们在歌曲中的出现位置。"
        }
    }
}
