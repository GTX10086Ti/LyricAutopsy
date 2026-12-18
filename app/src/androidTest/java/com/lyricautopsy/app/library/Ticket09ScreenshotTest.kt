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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.printToLog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Ticket 09 evidence for S3.05–06: reliable word timing on the sung original
 * and the V1.1 fallback when a stored span cannot be trusted.
 * Run once per display configuration; filenames include width/theme/font.
 */
@RunWith(AndroidJUnit4::class)
class Ticket09ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val evidenceFolder = "lyric-ticket-09-evidence"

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

    private val storedSpans =
        "[{\"utf16Start\":0,\"utf16End\":19,\"timeMs\":12000}," +
            "{\"utf16Start\":20,\"utf16End\":22,\"timeMs\":12350}," +
            "{\"utf16Start\":23,\"utf16End\":27,\"timeMs\":12800}]"

    private fun line(text: String, spans: String?) = LyricLineEntity(
        lyricLineId = 3L,
        trackId = 7L,
        lineOrder = 3,
        rawStartTimeMs = 12_000L,
        rawEndTimeMs = null,
        rawLineNumber = 3,
        rawText = "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home",
        startTimeMs = 12_000L,
        endTimeMs = 14_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = "12000,12350,12800",
        validityState = LyricLineValidityState.VALID.storageKey,
        inlineRangesJson = spans,
    )

    private fun renderDetail(
        lines: List<LyricLineEntity>,
        lexemes: List<LineLexeme> = emptyList(),
        initialLexemeId: Long? = null,
    ) {
        val prefs = SharedPreferencesPracticePreferencesStore(
            InstrumentationRegistry.getInstrumentation().targetContext
                .getSharedPreferences("ticket09", Context.MODE_PRIVATE),
        )
        prefs.setLayout(PracticeLayout.WORDS)
        val media = MutableStateFlow<MediaSourceEntity?>(
            MediaSourceEntity(
                mediaSourceId = 1L,
                trackId = 7L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://media/ticket09",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = 0L,
            ),
        )
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TrackDetailScreen(
                            track = TrackDetailIdentity(
                                trackId = 7L,
                                title = "Riverbend",
                                artist = "Lin Yue",
                                trackDurationMs = 40_000L,
                                initialLexemeId = initialLexemeId,
                            ),
                            lyricLineDataSource = Ticket09LyricDataSource(lines),
                            onBack = {},
                            mediaSourceDataSource = object : TrackMediaSourceDataSource {
                                override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = media
                            },
                            playback = Ticket09PlaybackController(),
                            lexemeDataSource = Ticket09LexemeDataSource(lexemes),
                            practicePreferencesStore = prefs,
                            practiceWaveformLoader = PracticeWaveformLoader { flatEnvelope() },
                        )
                    }
                }
            }
        }
    }

    /** S3.06 practice state rendered directly so the word chips stay reachable
     *  at 320 dp / 1.3× where the full song list is below the fold. */
    private fun renderPracticeCard(line: LyricLineEntity) {
        val prefs = SharedPreferencesPracticePreferencesStore(
            InstrumentationRegistry.getInstrumentation().targetContext
                .getSharedPreferences("ticket09-practice", Context.MODE_PRIVATE),
        )
        prefs.setLayout(PracticeLayout.WORDS)
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        PracticeContextCard(
                            line = line,
                            contextKey = "ticket09",
                            tagPrefix = "ticket09",
                            uri = "content://media/ticket09",
                            audioAvailable = true,
                            playback = Ticket09PlaybackController(),
                            preferenceStore = prefs,
                            activePracticeKey = "ticket09",
                            onRequestPracticeOwnership = {},
                            trackDurationMs = 40_000L,
                            wordTimingSource = EnhancedLrcWordTimingSource,
                        )
                    }
                }
            }
        }
    }

    private fun openPracticeCardWords() {
        composeRule.onNodeWithTag("ticket09_practice_expand").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ticket09_practice_words").assertIsDisplayed()
    }

    private fun flatEnvelope(): PracticeWaveformLoadResult.Ready =
        PracticeWaveformLoadResult.Ready(WaveformEnvelope(FloatArray(64) { 0.25f }, 625, 40_000L))

    @Test
    fun captureS306SecondGoAfterEmoji() {
        renderPracticeCard(line("Hold me close 😀 go go home", storedSpans))
        openPracticeCardWords()
        composeRule.onNodeWithTag("ticket09_practice_word_5").performClick()
        capture("S3-06-word-timing-second-go")
    }

    @Test
    fun captureS306FallbackWhenSpanUnreliable() {
        renderPracticeCard(line("Hold me close 😀 go GO home", storedSpans))
        openPracticeCardWords()
        composeRule.onNodeWithTag("ticket09_practice_word_5").performClick()
        capture("S3-06-word-timing-fallback")
    }

    @Test
    fun captureS305LexemeContextUsesOriginalWordTiming() {
        val stored = line("Hold me close 😀 go go home", storedSpans)
        val lexeme = LineLexeme(
            occurrenceId = 111L, lexemeId = 11L, lyricLineId = stored.lyricLineId,
            lineOrder = 3, language = "en", surface = "go", utf16Start = 20, utf16End = 22,
            normalizedForm = "go", displayForm = "go", partOfSpeech = "noun", ipa = null,
            reading = null, baseMeaning = "去", meaningSource = "DICTIONARY",
            contextualMeaning = null, provenance = null,
            lineText = stored.normalizedText, lineStartMs = stored.startTimeMs,
            lineEndMs = stored.endTimeMs, lineRawText = stored.rawText,
            lineRawStartMs = stored.rawStartTimeMs, lineRawEndMs = stored.rawEndTimeMs,
            lineInlineTimingMs = stored.inlineTimingMs, lineTimingSource = stored.timingSource,
        )
        renderDetail(listOf(stored), listOf(lexeme), initialLexemeId = 11L)
        composeRule.onNodeWithTag("lexeme_expanded").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme11_practice_expand").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme11_practice_words").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme11_practice_word_1").performClick()
        capture("S3-05-lexeme-context-original-only")
    }

    private class Ticket09LyricDataSource(initial: List<LyricLineEntity>) : LyricLineDataSource {
        private val lines = MutableStateFlow(initial)
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = lines
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            lines.map { current ->
                current.mapIndexed { i, line ->
                    LyricLineContext(line, current.getOrNull(i - 1), current.getOrNull(i + 1))
                }
            }
    }

    private class Ticket09LexemeDataSource(rows: List<LineLexeme>) : LexemeDataSource {
        private val flow = MutableStateFlow(rows)
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flow.map { list -> list.filter { it.lyricLineId == lyricLineId } }
        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flow
    }

    private class Ticket09PlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun previewLine(trackId: Long, uri: String, lineId: Long, startMs: Long, endMs: Long, loop: Boolean) = Unit
        override fun previewLine(request: PreviewRequest) = Unit
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun mainDurationMs(): Long = 40_000L
        override fun seekMain(positionMs: Long) = Unit
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
