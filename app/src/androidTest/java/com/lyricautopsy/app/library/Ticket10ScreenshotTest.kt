package com.lyricautopsy.app.library

import android.content.Context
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.review.ReviewLexemeEntry
import com.lyricautopsy.app.review.ReviewQueueMode
import com.lyricautopsy.app.review.ReviewQueueState
import com.lyricautopsy.app.review.ReviewRecallScreen
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Ticket 10 evidence for S3.01–06 and S6.03. Run once per display
 * configuration; filenames include width/theme/font so the six adb setups
 * produce one complete matrix.
 */
@RunWith(AndroidJUnit4::class)
class Ticket10ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val evidenceFolder = "lyric-ticket-10-evidence"
    private val showTranslations = MutableStateFlow(true)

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
            Thread.sleep(120)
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
        val values = android.content.ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "image/png")
            put(MediaStore.Downloads.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/$evidenceFolder")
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

    private fun renderReader() {
        showTranslations.value = true
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TrackDetailScreen(
                            track = TrackDetailIdentity(
                                trackId = 10L,
                                title = "Bilingual Study",
                                artist = "Lin Yue",
                                trackDurationMs = 60_000L,
                            ),
                            lyricLineDataSource = FakeLines(lines()),
                            onBack = {},
                            showTranslationsFlow = showTranslations,
                            onSetShowTranslations = { showTranslations.value = it },
                            activeVersionUuid = "version-A",
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun tap(tag: String) {
        composeRule.onNodeWithTag("lyric_study_body").performScrollToNode(hasTestTag(tag))
        composeRule.onNodeWithTag(tag)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    @Test
    fun captureS301DefaultVisible() {
        renderReader()
        capture("S3-01-default-visible")
    }

    @Test
    fun captureS302SingleHiddenWithViewAffordance() {
        renderReader()
        tap("translation_tap_line_2")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("translation_view_line_2"))
        capture("S3-02-single-hidden")
    }

    @Test
    fun captureS303GlobalHiddenWithCompactReveal() {
        renderReader()
        tap("translation_global_toggle")
        capture("S3-03-global-hidden")
    }

    @Test
    fun captureS304TemporaryReveal() {
        renderReader()
        tap("translation_global_toggle")
        tap("translation_reveal_line_2")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_translation_2"))
        capture("S3-04-temporary-reveal")
    }

    @Test
    fun captureS301LongWrappedPair() {
        renderReader()
        composeRule.onNodeWithTag("lyric_study_body").performScrollToNode(hasTestTag("lyric_line_3"))
        capture("S3-01-long-wrapped-pair")
    }

    @Test
    fun captureS301MissingTranslation() {
        renderReader()
        composeRule.onNodeWithTag("lyric_study_body").performScrollToNode(hasTestTag("lyric_line_4"))
        capture("S3-01-missing-translation")
    }

    @Test
    fun captureS603RecallPromptClueFree() {
        val entries = listOf(ReviewLexemeEntry(9L, "en", "river"))
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        ReviewRecallScreen(
                            queue = ReviewQueueState.fromEntries(entries, ReviewQueueMode.SINGLE, "en"),
                            entries = entries,
                            onExit = {},
                            onSelectRating = { _: ReviewRating, _: Long -> Unit },
                        )
                    }
                }
            }
        }
        capture("S6-03-recall-clue-free")
    }

    private fun lines() = listOf(
        line(1, "Hold me close", "抱紧我"),
        line(2, "Second line", "第二句译文"),
        line(
            3,
            "Let the river carry every memory home through the long night",
            "让这条河带着我们所有的记忆穿过漫长的夜晚回到家中",
        ),
        line(4, "A line without any translation at all"),
    )

    private fun line(order: Int, text: String, translation: String? = null) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 10L,
        lineOrder = order,
        rawStartTimeMs = order * 5_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[$order]$text",
        startTimeMs = order * 5_000L,
        endTimeMs = (order + 1) * 5_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        translationText = translation,
        translationRow = if (translation == null) null else order,
    )

    private class FakeLines(lines: List<LyricLineEntity>) : LyricLineDataSource {
        private val flow = MutableStateFlow(lines)
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flow
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flow.map { current ->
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
