package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.audioimport.SingleSongImportDraft
import com.lyricautopsy.app.audioimport.SingleSongImportFlow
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
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackStage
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
 * Ticket 06 evidence screenshots for S2.04–07 and S3.01/S3.05–06.
 * Run once per display configuration (wm size / font_scale / night mode);
 * filenames derive from the current configuration so the matrix is self-describing.
 */
@RunWith(AndroidJUnit4::class)
class Ticket06ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val bilingualSource = "[ti:晚风]\n" +
        "[00:06.00]The rain has left the avenue\n" +
        "[00:12.00]Hold me close\t抱紧我\n" +
        "[00:17.00]Let the streetlights lead us home\n" +
        "[00:22.00]I remember every turn | 我记得每个转弯\n" +
        "[00:28.00]We follow the river\n"

    private val spacesSource = "[ti:晚风]\n" +
        "[00:06.00]Hold me close  抱紧我\n" +
        "[00:12.00]Let the streetlights lead us home\n"

    private val audio = AudioImportDraft(
        uriString = "content://fixture/audio/1",
        fileName = "Riverbend_Live.wav",
        permissionState = AudioUriPermissionState.Persisted,
        durationMs = 225_000L,
    )

    private data class S2State(
        val label: String,
        val source: String,
        val rule: String,
        val separator: String,
        val confirmed: Boolean,
    )

    private val s2States = listOf(
        S2State("S2-04-custom-separator-valid", bilingualSource, "CUSTOM", "|", confirmed = false),
        S2State("S2-04-custom-empty-error", bilingualSource, "CUSTOM", "", confirmed = false),
        S2State("S2-05-tab-split-reconfirm", bilingualSource, "TAB", "", confirmed = false),
        S2State("S2-06-spaces-split", spacesSource, "SPACES", "", confirmed = false),
        S2State("S2-07-none-whole", bilingualSource, "NONE", "", confirmed = false),
    )

    private fun draftFor(state: S2State): SingleSongImportDraft {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = "晚风双语.lrc",
            rawText = state.source,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        draft = draft.selectSplitRule(state.rule)
        if (state.rule == "CUSTOM") {
            draft = draft.changeCustomSeparator(state.separator)
        }
        if (state.confirmed) draft = draft.confirmLanguage()
        return draft
    }

    private fun reviewedFor(state: S2State): ReviewedLyrics? {
        if (draftFor(state).splitRuleError != null) return null
        return runCatching {
            ReviewedLyricsBuilder.build(
                sourceText = state.source,
                audioFileName = audio.fileName,
                lyricsFileName = "晚风双语.lrc",
                splitRule = state.rule,
                separator = if (state.rule == "CUSTOM") state.separator else null,
            )
        }.getOrNull()?.withLanguageConfirmation("en", false)
    }

    private fun configurationLabel(): String {
        val configuration = composeRule.activity.resources.configuration
        val widthDp = configuration.screenWidthDp
        val fontScale = if (abs(configuration.fontScale - 1.3f) < 0.05f) "1.3x" else "1.0x"
        val dark = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return "${widthDp}dp_${if (dark) "dark" else "light"}_$fontScale"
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

    private fun capture(stateLabel: String) {
        settle()
        val fileName = "${stateLabel}_${configurationLabel()}.png"
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        val dir = java.io.File(
            instrumentation.targetContext.getExternalFilesDir(null),
            EVIDENCE_FOLDER,
        ).apply { mkdirs() }
        java.io.File(dir, fileName).outputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
    }

    private companion object {
        const val EVIDENCE_FOLDER = "lyric-ticket-06-evidence"
    }

    @Test
    fun captureTicket06States() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs: SharedPreferences = context.getSharedPreferences(
            "ticket06_screenshot_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        val practicePrefsStore = SharedPreferencesPracticePreferencesStore(prefs)
        val controller = ScreenshotPlaybackController()
        val lines = screenshotLines()
        val mediaSource = MutableStateFlow<MediaSourceEntity?>(
            MediaSourceEntity(
                mediaSourceId = 1L,
                trackId = 7L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://media/ticket06-track",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = 0L,
            ),
        )
        val lyricDataSource = ScreenshotLyricDataSource(lines)
        val lexemeDataSource = ScreenshotLexemeDataSource(
            listOf(
                LineLexeme(
                    occurrenceId = 1L,
                    lexemeId = 11L,
                    lyricLineId = 1L,
                    lineOrder = 1,
                    language = "en",
                    surface = "close",
                    utf16Start = 8,
                    utf16End = 13,
                    normalizedForm = "close",
                    displayForm = "close",
                    partOfSpeech = "verb",
                    ipa = null,
                    reading = null,
                    baseMeaning = "关闭",
                    meaningSource = "DICTIONARY",
                    contextualMeaning = "关闭",
                    provenance = "DICTIONARY",
                    lineText = "Hold me close",
                    lineStartMs = 1_000L,
                    lineEndMs = 3_000L,
                ),
            ),
        )
        var mode by mutableStateOf("S2")
        var currentS2 by mutableStateOf(s2States.first())

        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                        if (mode == "S2") {
                            val draft = draftFor(currentS2)
                            SingleSongImportFlow(
                                draft = draft,
                                reviewed = reviewedFor(currentS2),
                                detection = null,
                                savedTrack = null,
                                onToolbarBack = {},
                                onToolbarClose = {},
                                onPickAudio = {},
                                onPickLyrics = {},
                                onContinue = {},
                                onConfirmLanguage = {},
                                onOpenLanguageSheet = {},
                                onCloseLanguageSheet = {},
                                onChooseSheetLanguage = {},
                                onToggleSheetMixed = {},
                                onApplyLanguageSheet = {},
                                onConfirmImport = {},
                                onRetryImport = {},
                                onDismissDiscard = {},
                                onConfirmDiscard = {},
                                onOpenSavedTrack = {},
                                onContinueImport = {},
                            )
                        } else {
                            TrackDetailScreen(
                                track = TrackDetailIdentity(
                                    trackId = 7L,
                                    title = "Riverbend",
                                    artist = "Lin Yue",
                                    trackDurationMs = 40_000L,
                                ),
                                lyricLineDataSource = lyricDataSource,
                                onBack = {},
                                mediaSourceDataSource = object : TrackMediaSourceDataSource {
                                    override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
                                        mediaSource
                                },
                                playback = controller,
                                lexemeDataSource = lexemeDataSource,
                                lexemeExtraction = null,
                                practicePreferencesStore = practicePrefsStore,
                                practiceWaveformLoader = PracticeWaveformLoader {
                                    PracticeWaveformLoadResult.Ready(flatEnvelope(0.25f))
                                },
                            )
                        }
                    }
                }
            }
        }
        settle()
        try {
            Thread.sleep(250)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }

        s2States.forEach { state ->
            composeRule.runOnIdle { currentS2 = state }
            settle()
            capture(state.label)
        }

        // S3 reading evidence with originals at 16 sp, translation 14 sp, time 12 sp.
        composeRule.runOnIdle { mode = "S3" }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("lyric_study_body").fetchSemanticsNodes().isNotEmpty()
        }
        settle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        settle()
        capture("S3-01-reader-translations-visible")

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("mode_lexemes"))
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        settle()
        capture("S3-05-lexeme-original-only")

        composeRule.onNodeWithTag("mode_lyrics").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("lyric_study_body").fetchSemanticsNodes().isNotEmpty()
        }
        settle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_1"))
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        settle()
        capture("S3-06-original-practice-expanded")
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_1"))
        composeRule.onNodeWithTag("practice_expand_1").performClick()
        settle()

        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("original_line_1"))
        composeRule.onNodeWithTag("original_line_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("preview_status"))
        settle()
        capture("S3-06-preview-original-interval-only")
    }

    private fun screenshotLines(): List<LyricLineEntity> = listOf(
        LyricLineEntity(
            lyricLineId = 1L,
            trackId = 7L,
            lineOrder = 1,
            rawStartTimeMs = 1_000L,
            rawEndTimeMs = null,
            rawLineNumber = 1,
            rawText = "[00:01.00]Hold me close | 抱紧我",
            startTimeMs = 1_000L,
            endTimeMs = 3_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = "Hold me close",
            language = "en",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
            translationText = "抱紧我",
            translationRow = 1,
        ),
        LyricLineEntity(
            lyricLineId = 2L,
            trackId = 7L,
            lineOrder = 2,
            rawStartTimeMs = 3_000L,
            rawEndTimeMs = null,
            rawLineNumber = 2,
            rawText = "[00:03.00]Let the streetlights lead us home | 让街灯带我们回家",
            startTimeMs = 3_000L,
            endTimeMs = 5_500L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = "Let the streetlights lead us home",
            language = "en",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
            translationText = "让街灯带我们回家",
            translationRow = 2,
        ),
        LyricLineEntity(
            lyricLineId = 3L,
            trackId = 7L,
            lineOrder = 3,
            rawStartTimeMs = 5_500L,
            rawEndTimeMs = null,
            rawLineNumber = 3,
            rawText = "[00:05.50]We follow the river",
            startTimeMs = 5_500L,
            endTimeMs = 8_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = "We follow the river",
            language = "en",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
        ),
    )

    private class ScreenshotLyricDataSource(
        initialLines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        private val lines = MutableStateFlow(initialLines)
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = lines
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            lines.map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }

    private class ScreenshotLexemeDataSource(rows: List<LineLexeme>) : LexemeDataSource {
        private val flow = MutableStateFlow(rows)
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flow.map { rows -> rows.filter { it.lyricLineId == lyricLineId } }
        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flow
    }

    private class ScreenshotPlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        private var position = 0L
        override fun playTrack(trackId: Long, uri: String) {
            state.value = PlaybackState.PlayingMain(trackId, position)
        }
        override fun pauseMain() {
            state.value = PlaybackState.MainPaused(7L, position)
        }
        override fun previewLine(
            trackId: Long, uri: String, lineId: Long, startMs: Long, endMs: Long, loop: Boolean,
        ) {
            state.value = PlaybackState.Previewing(
                lineId = lineId,
                loop = loop,
                startMs = startMs,
                endMs = endMs,
                purpose = com.lyricautopsy.app.playback.PlaybackPurpose.LYRIC_PREVIEW,
            )
        }
        override fun previewLine(request: PreviewRequest) = previewLine(
            request.trackId, request.uri, request.lineId, request.startMs, request.endMs, request.loop,
        )
        override fun retryMain(uri: String) {}
        override fun retryPreview() {}
        override fun stopPreview() {
            if (state.value is PlaybackState.Previewing) state.value = PlaybackState.Idle
        }
        override fun restoreMainIfAppropriate() {}
        override fun release() { state.value = PlaybackState.Idle }
        override fun mainPositionMs(): Long = position
        override fun mainDurationMs(): Long = 40_000L
        override fun seekMain(positionMs: Long) { position = positionMs }
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = state.value is PlaybackState.PlayingMain
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) {}
    }
}
