package com.lyricautopsy.app.library

import android.content.ContentValues
import android.content.res.Configuration
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.espresso.Espresso
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Ticket 18 evidence for S4.01–04 · Stories 30, 33–34, 46.
 *
 * Run once per display configuration; filenames include width/theme/font so
 * the adb setups produce one complete matrix. Captures go to the device
 * Downloads folder and are pulled outside the repository.
 */
@RunWith(AndroidJUnit4::class)
class Ticket18ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val evidenceFolder = "lyric-ticket-18-evidence"

    private class ScreenshotSource(
        versions: List<LyricVersionSummary>,
    ) : LyricVersionManagementSource {
        val state = MutableStateFlow(versions)
        override fun observeVersions(trackId: Long): Flow<List<LyricVersionSummary>> = state
        override suspend fun renameVersion(
            trackId: Long,
            versionUuid: String,
            newName: String,
        ): LyricVersionRenameOutcome {
            val trimmed = newName.trim()
            state.value = state.value.map {
                if (it.versionUuid == versionUuid) it.copy(displayName = trimmed) else it
            }
            return LyricVersionRenameOutcome.Renamed(trimmed)
        }
    }

    private fun configurationLabel(): String {
        val c = composeRule.activity.resources.configuration
        val fontScale = if (abs(c.fontScale - 1.3f) < 0.05f) "1.3x" else "1.0x"
        val dark = (c.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return "${c.screenWidthDp}dp_${if (dark) "dark" else "light"}_$fontScale"
    }

    private fun settle() {
        composeRule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        try {
            Thread.sleep(180)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        composeRule.waitForIdle()
    }

    private fun capture(state: String) {
        settle()
        saveScreenshot("${state}_${configurationLabel()}.png")
    }

    private fun saveScreenshot(fileName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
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

    private fun demoVersions() = listOf(
        LyricVersionSummary(
            versionUuid = "v1",
            displayName = "晚风双语.lrc",
            fileName = "晚风双语.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 1_797_000_000_000L,
            lineCount = 6,
            translatedLineCount = 1,
            wordTimedLineCount = 0,
            isActive = true,
        ),
        LyricVersionSummary(
            versionUuid = "v2",
            displayName = "晚风 · 校订版",
            fileName = "校订版.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 1_796_000_000_000L,
            lineCount = 8,
            translatedLineCount = 5,
            wordTimedLineCount = 3,
            isActive = false,
        ),
        LyricVersionSummary(
            versionUuid = "v3",
            displayName = "原有歌词",
            fileName = null,
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 1_790_000_000_000L,
            lineCount = 0,
            translatedLineCount = 0,
            wordTimedLineCount = 0,
            isActive = false,
        ),
    )

    private fun renderManagement(versions: List<LyricVersionSummary>) {
        val source = ScreenshotSource(versions)
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        LyricVersionManagementScreen(
                            source = source,
                            trackId = 7L,
                            trackTitle = "Riverbend",
                            onBack = {},
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_row_v1"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        settle()
    }

    @Test
    fun captureS402VersionList() {
        renderManagement(demoVersions())
        capture("S4-02-version-list")
    }

    @Test
    fun captureS403CurrentVersionProtectionMenu() {
        renderManagement(demoVersions())
        composeRule.onNodeWithTag("lyric_version_overflow_v1").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_menu_delete_protected_v1"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        capture("S4-03-current-version-menu")
    }

    @Test
    fun captureS403SoleVersionProtectionMenu() {
        val sole = LyricVersionSummary(
            versionUuid = "only",
            displayName = "晚风双语.lrc",
            fileName = "晚风双语.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 1_797_000_000_000L,
            lineCount = 6,
            translatedLineCount = 1,
            wordTimedLineCount = 0,
            isActive = true,
        )
        val source = ScreenshotSource(listOf(sole))
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        LyricVersionManagementScreen(
                            source = source,
                            trackId = 7L,
                            trackTitle = "Riverbend",
                            onBack = {},
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_row_only"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lyric_version_overflow_only").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_menu_delete_protected_only"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        capture("S4-03b-sole-version-menu")
    }

    @Test
    fun captureS404RenameDialog() {
        openRenameDialog()
        // Target the rename dialog's own window so dismissal cannot send Back
        // to the dialog when the IME is already hidden (for example with a
        // hardware keyboard attached).
        composeRule.onNodeWithTag("lyric_version_rename_input").performClick()
        Espresso.onView(isRoot()).inRoot(isDialog()).perform(closeSoftKeyboard())
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_rename_dialog"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
        capture("S4-04-rename-dialog")
    }

    private fun openRenameDialog() {
        renderManagement(demoVersions())
        composeRule.onNodeWithTag("lyric_version_overflow_v2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_menu_rename_v2"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lyric_version_menu_rename_v2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_rename_dialog"))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun captureS401DetailOverflowEntry() {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TrackDetailScreen(
                            track = TrackDetailIdentity(
                                trackId = 7L,
                                title = "Riverbend",
                                artist = "Lin Yue",
                                trackDurationMs = 40_000L,
                            ),
                            lyricLineDataSource = ScreenshotLines,
                            onBack = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("menu_lyric_management"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        capture("S4-01-detail-overflow")
    }

    private object ScreenshotLines : LyricLineDataSource {
        private fun line(
            order: Int,
            text: String,
            startMs: Long,
            translation: String,
        ) = LyricLineEntity(
            lyricLineId = order.toLong(),
            trackId = 7L,
            versionUuid = "v1",
            lineOrder = order,
            rawStartTimeMs = startMs,
            rawEndTimeMs = null,
            rawLineNumber = order,
            rawText = "[00:${startMs / 1000}.00]$text",
            startTimeMs = startMs,
            endTimeMs = startMs + 5_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = text,
            language = "en",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
            lineKey = "en|$text|1",
            translationText = translation,
            translationRow = order,
        )

        private val lines = listOf(
            line(1, "The rain has left the avenue", 6_000L, "雨已离开长街"),
            line(2, "Hold me close", 12_000L, "抱紧我"),
            line(3, "Let the streetlights lead us home", 17_000L, "让街灯带我们回家"),
        )
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(lines)
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flowOf(lines).map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }
}
