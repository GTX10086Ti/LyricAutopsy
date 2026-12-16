package com.lyricautopsy.app.library

import android.content.res.Configuration
import android.graphics.Bitmap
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
import androidx.compose.ui.test.performScrollToNode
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
 * Ticket 08 evidence for S2.02–03, S2.08 and S3.06.
 * Run once per display configuration; filenames include the active layout.
 */
@RunWith(AndroidJUnit4::class)
class Ticket08ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val audio = AudioImportDraft(
        uriString = "content://fixture/audio/ticket08",
        fileName = "Riverbend_Live.wav",
        permissionState = AudioUriPermissionState.Persisted,
        durationMs = 40_000L,
    )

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

    private fun scrollPairingPreviewIntoView(stateLabel: String) {
        // At narrow widths the seven rule chips push the preview below the fold.
        // Show the paired originals/translations, which is the evidence for S2.02–03.
        if (stateLabel.startsWith("S2-02") || stateLabel.startsWith("S2-03")) {
            composeRule.onNodeWithTag("import_scroll_body")
                .performScrollToNode(hasTestTag("lrc_preview_line"))
        }
    }

    private fun capture(stateLabel: String) {
        settle()
        scrollPairingPreviewIntoView(stateLabel)
        settle()
        saveScreenshot("${stateLabel}_${configurationLabel()}.png")
    }

    private fun saveScreenshot(fileName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        val resolver = instrumentation.targetContext.contentResolver
        // Remove any stale row from an earlier run so MediaStore never suffixes
        // the display name with (1)/(2) or collides on the same _data path.
        resolver.delete(
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${android.provider.MediaStore.Downloads.DISPLAY_NAME}=?",
            arrayOf(fileName),
        )
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "image/png")
            put(
                android.provider.MediaStore.Downloads.RELATIVE_PATH,
                "${android.os.Environment.DIRECTORY_DOWNLOADS}/$EVIDENCE_FOLDER",
            )
            put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(
            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            values,
        ) ?: error("Could not create Downloads entry for $fileName")
        resolver.openOutputStream(uri)?.use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        } ?: error("Could not open output stream for $uri")
        values.clear()
        values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }

    private fun importDraft(rule: String): SingleSongImportDraft {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/ticket08",
            fileName = "同时间戳.lrc",
            rawText = sameTimestampSource,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        return draft.selectSplitRule(rule).confirmLanguage()
    }

    private fun importReviewed(rule: String): ReviewedLyrics =
        ReviewedLyricsBuilder.build(
            sourceText = if (rule == "UNTIMED_NEXT") adjacentUntimedSource else sameTimestampSource,
            audioFileName = audio.fileName,
            lyricsFileName = if (rule == "UNTIMED_NEXT") "相邻译文.lrc" else "同时间戳.lrc",
            splitRule = rule,
        )

    @Test
    fun captureS202SameTimestampPairing() {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        SingleSongImportFlow(
                            draft = importDraft("SAME_TIME"),
                            reviewed = importReviewed("SAME_TIME"),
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
                    }
                }
            }
        }
        capture("S2-02-same-timestamp-pairing")
    }

    @Test
    fun captureS203AdjacentUntimedPairing() {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/ticket08",
            fileName = "相邻译文.lrc",
            rawText = adjacentUntimedSource,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        draft = draft.selectSplitRule("UNTIMED_NEXT").confirmLanguage()
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        SingleSongImportFlow(
                            draft = draft,
                            reviewed = importReviewed("UNTIMED_NEXT"),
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
                    }
                }
            }
        }
        capture("S2-03-adjacent-untimed-pairing")
    }

    @Test
    fun captureS208RecoverablePairingError() {
        val source = "[00:06.00]The rain has left the avenue\n没有时间的原句\n第二条无时间文本\n"
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/ticket08",
            fileName = "缺失时间.lrc",
            rawText = source,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        draft = draft.selectSplitRule("UNTIMED_NEXT")
        val buildError = (
            ReviewedLyricsBuilder.buildOutcome(
                sourceText = source,
                audioFileName = audio.fileName,
                lyricsFileName = "缺失时间.lrc",
                splitRule = "UNTIMED_NEXT",
            ) as ReviewedLyricsBuilder.BuildOutcome.RecoverableError
        ).message
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        SingleSongImportFlow(
                            draft = draft,
                            reviewed = null,
                            reviewedBuildError = buildError,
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
                    }
                }
            }
        }
        capture("S2-08-recoverable-pairing-error")
    }

    @Test
    fun captureS306PreviewUsesOriginalIntervalOnly() {
        val controller = Ticket08PlaybackController()
        val mediaSource = MutableStateFlow<MediaSourceEntity?>(
            MediaSourceEntity(
                mediaSourceId = 1L,
                trackId = 8L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://media/ticket08",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = null,
                createdAt = 0L,
            ),
        )
        val lines = listOf(
            LyricLineEntity(
                lyricLineId = 1L,
                trackId = 8L,
                lineOrder = 1,
                rawStartTimeMs = 12_000L,
                rawEndTimeMs = null,
                rawLineNumber = 4,
                rawText = "[00:12.00]Hold me close",
                startTimeMs = 12_000L,
                endTimeMs = 17_000L,
                timingSource = LyricTimingSource.DERIVED.storageKey,
                normalizedText = "Hold me close",
                language = "en",
                inlineTimingMs = null,
                validityState = LyricLineValidityState.VALID.storageKey,
                translationText = "抱紧我",
                translationRow = 5,
            ),
        )
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TrackDetailScreen(
                            track = TrackDetailIdentity(
                                trackId = 8L,
                                title = "Riverbend",
                                artist = "Lin Yue",
                                trackDurationMs = 40_000L,
                            ),
                            lyricLineDataSource = Ticket08LyricDataSource(lines),
                            onBack = {},
                            mediaSourceDataSource = object : TrackMediaSourceDataSource {
                                override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
                                    mediaSource
                            },
                            playback = controller,
                            lexemeDataSource = Ticket08LexemeDataSource(emptyList()),
                            lexemeExtraction = null,
                            practicePreferencesStore = com.lyricautopsy.app.library
                                .SharedPreferencesPracticePreferencesStore(
                                    androidx.test.platform.app.InstrumentationRegistry
                                        .getInstrumentation().targetContext
                                        .getSharedPreferences("ticket08", android.content.Context.MODE_PRIVATE),
                                ),
                            practiceWaveformLoader = PracticeWaveformLoader {
                                PracticeWaveformLoadResult.Ready(flatEnvelope(0.25f))
                            },
                        )
                    }
                }
            }
        }
        settle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("original_line_1"))
        composeRule.onNodeWithTag("original_line_1").performClick()
        settle()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("preview_status"))
        settle()
        saveScreenshot("S3-06-preview-original-interval-only_${configurationLabel()}.png")
    }

    private companion object {
        const val EVIDENCE_FOLDER = "lyric-ticket-08-evidence"
        val sameTimestampSource: String
            get() = buildStoryboardSource(sameTimestamp = true)

        val adjacentUntimedSource: String
            get() = buildStoryboardSource(sameTimestamp = false)

        private fun buildStoryboardSource(sameTimestamp: Boolean): String {
            val orig = listOf(
                "The rain has left the avenue",
                "Hold me close",
                "Let the streetlights lead us home",
                "I remember every turn",
                "We follow the river",
                "Until the morning comes",
            )
            val cn = listOf(
                "雨已离开长街",
                "抱紧我",
                "让街灯带我们回家",
                "每个转弯我都记得",
                "",
                "直到清晨来临",
            )
            val times = listOf(6, 12, 17, 22, 28, 34)
            return buildString {
                appendLine("[ti:晚风]")
                orig.indices.forEach { index ->
                    val stamp = String.format("00:%02d.00", times[index])
                    appendLine("[$stamp]${orig[index]}")
                    if (cn[index].isNotEmpty()) {
                        if (sameTimestamp) {
                            appendLine("[$stamp]${cn[index]}")
                        } else {
                            appendLine(cn[index])
                        }
                    }
                }
            }
        }
    }

    private class Ticket08LyricDataSource(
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

    private class Ticket08LexemeDataSource(rows: List<LineLexeme>) : LexemeDataSource {
        private val flow = MutableStateFlow(rows)
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flow.map { rows -> rows.filter { it.lyricLineId == lyricLineId } }
        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flow
    }

    private class Ticket08PlaybackController : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        private var position = 12_000L
        override fun playTrack(trackId: Long, uri: String) {
            state.value = PlaybackState.PlayingMain(trackId, position)
        }
        override fun pauseMain() {
            state.value = PlaybackState.MainPaused(8L, position)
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
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() {
            if (state.value is PlaybackState.Previewing) state.value = PlaybackState.Idle
        }
        override fun restoreMainIfAppropriate() = Unit
        override fun release() { state.value = PlaybackState.Idle }
        override fun mainPositionMs(): Long = position
        override fun mainDurationMs(): Long = 40_000L
        override fun seekMain(positionMs: Long) { position = positionMs }
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = state.value is PlaybackState.PlayingMain
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}