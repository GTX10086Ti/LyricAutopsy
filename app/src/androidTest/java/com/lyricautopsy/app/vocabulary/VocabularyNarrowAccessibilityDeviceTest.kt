package com.lyricautopsy.app.vocabulary

import android.content.ContentValues
import android.content.Intent
import android.content.Context
import android.view.inputmethod.InputMethodManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.core.app.ActivityOptionsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.library.SharedPreferencesStudyMarkerPreferenceStore
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchScreen
import com.lyricautopsy.app.study.RoomLearningScopeRepository
import com.lyricautopsy.app.study.RoomStudyEligibilityRepository
import com.lyricautopsy.app.study.SCOPE_FIXED_NOW
import com.lyricautopsy.app.study.seedAfterTheRainFixture
import com.lyricautopsy.app.study.seedAfterTheRainSong
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import com.lyricautopsy.app.usercontent.RoomImportedFieldsLookup
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 23 · narrow screen, enlarged text and visible keyboard checks.
 *
 * Run with `wm size 900x1600`, `wm density 450` (320dp width) and
 * `settings put system font_scale 1.3` (see RUNBOOK). Assertions cover
 * accessible names, focus, selected states, error states, readable muted
 * search results, reachable confirmations, IME insets and Back controls.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyNarrowAccessibilityDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: LyricAutopsyDatabase
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val evidenceFolder = "lyric-ticket-23-evidence"

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
    }

    @Test
    fun searchKeepsMutedResultsReadableWithKeyboardAndAccessibleClearControl() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        database.seedAfterTheRainSong(ids)
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SearchScreen(
                        repository = SearchRepositoryImpl(database.searchDao()),
                        onOpenResult = {},
                    )
                }
            }
        }
        awaitTag("search_query")
        composeRule.onNodeWithTag("search_query").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_query").assertIsFocused()
        composeRule.onNodeWithTag("search_query").performTextInput("ha")
        awaitTag("search_result_title_${ids.happy}")
        // Contextual row first, then the quieter "无歌曲" dictionary row.
        composeRule.onNodeWithTag("search_result_song_count_${ids.happy}", useUnmergedTree = true)
            .assertTextEquals("1 首歌曲")
        scrollUntilTag("search_result_title_dict_en_habit")

        // Accessible names on the clear icon action.
        composeRule.onNodeWithContentDescription("清空搜索").assertExists()
        composeRule.onNodeWithTag("search_result_title_dict_en_habit", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("search_result_song_count_dict_en_habit", useUnmergedTree = true)
            .assertTextEquals("无歌曲")

        requestKeyboard()
        val keyboardVisible = waitForKeyboardVisible()
        capture("a11y_search_keyboard_visible")
        recordMetric("a11y-search config=${configurationLabel()} keyboardVisible=$keyboardVisible " +
            "focused=true clearAction=清空搜索 muted=无歌曲")
        capture("a11y_search_muted_results")
        assertTrue("soft keyboard should be visible for the focused search field", keyboardVisible)
    }

    @Test
    fun importErrorsAcknowledgementAndConfirmStayReachableWithKeyboardVisible() {
        val registry = NarrowRegistry()
        val environment = object : VocabularyImportEnvironment {
            override fun resolveDisplayName(uriString: String): String = "commute.csv"
            override fun readBytes(uriString: String): ByteArray = commuteCsv.toByteArray(Charsets.UTF_8)
        }
        registry.results.addLast(
            VocabularySelectionResult(COMMUTE_URI, Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        var backCalls = 0
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    CompositionLocalProvider(
                        LocalActivityResultRegistryOwner provides NarrowRegistryOwner(registry),
                    ) {
                        VocabularyImportScreen(
                            interactor = VocabularyImportInteractor(environment),
                            onBack = { backCalls += 1 },
                            dictionaryImportRepository = RoomVocabularyDictionaryImportRepository(database),
                            membershipImportRepository = RoomVocabularyMembershipRepository(database),
                            combinedImportRepository = RoomVocabularyCombinedImportRepository(database),
                            registryProvider = { registry },
                        )
                    }
                }
            }
        }
        awaitTag("select_vocabulary_file")
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        awaitTag("vocabulary_file_name")
        mapColumn("headword", 0)
        awaitTextInTag("vocabulary_valid_count", "有效：4 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("错误：1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_preview_reason_6")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("缺少词头", substring = true)

        // Turn on membership so a destination text field can hold focus and
        // raise the IME while the error acknowledgement and confirm remain usable.
        composeRule.onNodeWithTag("use_membership").performScrollTo().performClick()
        awaitTag("destination_group_input")
        composeRule.onNodeWithTag("destination_group_input").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("destination_group_input").assertIsFocused()
        composeRule.onNodeWithTag("destination_group_input").performTextInput("通勤词汇")

        requestKeyboard()
        val keyboardVisible = waitForKeyboardVisible()
        assertTrue("soft keyboard should be visible for the destination field", keyboardVisible)
        capture("a11y_import_keyboard_visible")

        // Error acknowledgement and the final confirm stay reachable via scroll.
        composeRule.onNodeWithTag("vocabulary_import_scroll")
            .performScrollToNode(hasTestTag("vocabulary_acknowledge_errors"))
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors")
            .assertIsDisplayed()
            .assertIsOff()
            .performClick()
        composeRule.waitUntil(5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm")
                    .assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("vocabulary_import_scroll")
            .performScrollToNode(hasTestTag("vocabulary_import_confirm"))
        composeRule.onNodeWithTag("vocabulary_import_confirm")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertTextContains("确认导入", substring = true)

        // The back control sits outside the scrollable preview column.
        composeRule.onNodeWithTag("vocabulary_import_back").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("返回").assertExists()
        composeRule.onNodeWithTag("vocabulary_import_back").performClick()
        composeRule.waitForIdle()
        assertTrue("back control should invoke the caller's onBack", backCalls >= 1)

        recordMetric("a11y-import config=${configurationLabel()} keyboardVisible=$keyboardVisible " +
            "ackReachable=true confirmReachable=true errorRowReadable=true backCalls=$backCalls")
        capture("a11y_import_keyboard")
    }

    @Test
    fun readerControlsExposeAccessibleNamesAndVisibleSelectionAtNarrowScale() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        val trackId = database.seedAfterTheRainSong(ids)
        val version = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        val prefs = context.getSharedPreferences("a11y_markers", android.content.Context.MODE_PRIVATE)
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    TrackDetailScreen(
                        track = TrackDetailIdentity(
                            trackId = trackId,
                            title = "After the Rain",
                            trackDurationMs = 30_000L,
                            primaryLanguage = "en",
                        ),
                        lyricLineDataSource = database.trackDao(),
                        onBack = {},
                        lexemeDataSource = database.lexemeDao(),
                        userContentRepository = UserContentRepositoryImpl(
                            database.userContentDao(), database.lexemeDao(),
                        ),
                        importedFieldsLookup = RoomImportedFieldsLookup(database.lexemeDao()),
                        scopeRepository = RoomLearningScopeRepository(database),
                        studyEligibilityRepository = RoomStudyEligibilityRepository(database),
                        studyMarkerPreferencesStore = SharedPreferencesStudyMarkerPreferenceStore(prefs),
                        activeVersionUuid = version,
                        now = { SCOPE_FIXED_NOW },
                    )
                }
            }
        }
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("study_scope_summary"))
        awaitTag("study_scope_summary")
        composeRule.onNodeWithTag("study_scope_summary")
            .assertTextContains("本曲 8 词 · 范围内 4 · 可标记 3", substring = true)
        composeRule.onNodeWithContentDescription("学习范围摘要，点击调整学习范围").assertExists()
        composeRule.onNodeWithContentDescription("学习标记").assertIsOn()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("current_lyric_text"))
        composeRule.onNodeWithTag("current_lyric_text").assertIsDisplayed()
        scrollUntilTag("lyric_line_1", "lyric_study_body")
        composeRule.onNodeWithTag("lyric_line_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        recordMetric("a11y-reader config=${configurationLabel()} summaryDescription=true toggleChecked=true rowSelected=true")
        capture("a11y_reader_selection")
    }

    private fun mapColumn(columnKey: String, index: Int) {
        composeRule.onNodeWithTag("map_$columnKey").performScrollTo().performClick()
        awaitTag("map_${columnKey}_col_$index")
        composeRule.onNodeWithTag("map_${columnKey}_col_$index").performClick()
        composeRule.waitForIdle()
    }

    private fun awaitTag(tag: String, timeoutMillis: Long = 15_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun scrollUntilTag(tag: String, listTag: String = "search_results") {
        for (index in 0..40) {
            if (composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
            ) return
            if (runCatching { composeRule.onNodeWithTag(listTag).performScrollToIndex(index) }
                .isFailure
            ) break
            composeRule.waitForIdle()
        }
        error("Could not bring $tag into view by scrolling $listTag")
    }

    private fun awaitTextInTag(tag: String, text: String, timeoutMillis: Long = 15_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(text) } == true ||
                    node.config.getOrNull(SemanticsProperties.EditableText)?.text?.contains(text) == true
            }
        }
    }

    private fun requestKeyboard() {
        composeRule.runOnIdle {
            val view = composeRule.activity.window.decorView.findFocus()
                ?: composeRule.activity.window.decorView
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
        }
        composeRule.waitForIdle()
    }

    private fun waitForKeyboardVisible(): Boolean {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            composeRule.waitForIdle()
            var visible = false
            composeRule.runOnIdle {
                val insets = ViewCompat.getRootWindowInsets(composeRule.activity.window.decorView)
                visible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            if (visible) return true
            Thread.sleep(100L)
        }
        return false
    }

    private fun configurationLabel(): String {
        val configuration = composeRule.activity.resources.configuration
        val fontScale = if (abs(configuration.fontScale - 1.3f) < 0.05f) "1.3x" else "1.0x"
        val dark = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return "${configuration.screenWidthDp}dp_${if (dark) "dark" else "light"}_$fontScale"
    }

    private fun capture(scene: String) {
        composeRule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        try {
            Thread.sleep(200)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        val fileName = "${scene}_${configurationLabel()}.png"
        val resolver = instrumentation.targetContext.contentResolver
        resolver.delete(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${MediaStore.Downloads.DISPLAY_NAME}=?",
            arrayOf(fileName),
        )
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "image/png")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/$evidenceFolder")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create Downloads entry for $fileName")
        resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            ?: error("Could not open output stream for $uri")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }

    private fun recordMetric(line: String) {
        val dir = context.getExternalFilesDir(null) ?: return
        File(dir, "LA-v13-metrics.txt").appendText(line + "\n", Charsets.UTF_8)
    }

    private class NarrowRegistry : ActivityResultRegistry() {
        val results = ArrayDeque<VocabularySelectionResult?>()
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            @Suppress("UNCHECKED_CAST")
            val deliver: (VocabularySelectionResult?) -> Unit = { value ->
                dispatchResult(requestCode, value as O)
            }
            if (results.isNotEmpty()) deliver(results.removeFirst())
        }
    }

    private class NarrowRegistryOwner(
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ActivityResultRegistryOwner

    private companion object {
        const val COMMUTE_URI = "content://narrow/commute.csv"
        const val commuteCsv = "headword,language,pos,meaning,ipa\n" +
            "harmony,en,adjective,和谐,/ˈhɑːməni/\n" +
            "happy,en,adjective,快乐,\n" +
            "habit,en,noun,旧习,\n" +
            "rain,en,noun,雨,\n" +
            ",en,noun,缺少,\n"
    }
}
