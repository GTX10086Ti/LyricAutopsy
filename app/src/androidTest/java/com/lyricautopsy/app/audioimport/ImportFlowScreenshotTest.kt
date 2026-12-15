package com.lyricautopsy.app.audioimport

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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.language.LanguageDetector
import com.lyricautopsy.app.language.TrackLanguageDetection
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

/**
 * Captures labeled Android screenshots for Ticket 02 evidence. Run once per
 * display configuration (wm size / font_scale / night mode); filenames derive
 * from the current configuration so the matrix is self-describing.
 */
@RunWith(AndroidJUnit4::class)
class ImportFlowScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val evidenceText = """
        [00:06.00]The rain has left the avenue
        [00:12.00]Hold me close
        [00:17.00]Let the streetlights lead us home
        [00:22.00]I remember every turn
        [00:28.00]We follow the river
        [00:34.00]Until the morning comes
    """.trimIndent() + "\n"

    private val audio = AudioImportDraft(
        uriString = "content://fixture/audio/1",
        fileName = "Riverbend_Live.wav",
        permissionState = AudioUriPermissionState.Persisted,
        durationMs = 225_000L,
    )
    private val temporaryAudio = AudioImportDraft(
        uriString = "content://fixture/audio/temp",
        fileName = "Riverbend.mp3",
        permissionState = AudioUriPermissionState.NotPersistable,
        durationMs = 225_000L,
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

    private fun capture(stateLabel: String) {
        settle()
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val directory = File(
            InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null),
            "ticket02_screenshots",
        ).apply { mkdirs() }
        val file = File(directory, "${stateLabel}_${configurationLabel()}.png")
        FileOutputStream(file).use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
        }
        assertTrue("Screenshot was not written: ${file.absolutePath}", file.length() > 0L)
    }

    private fun audioOnly(selection: AudioImportDraft = audio): SingleSongImportDraft {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, selection)
        return draft
    }

    private fun atReview(
        confirmed: Boolean = false,
        selection: AudioImportDraft = audio,
    ): SingleSongImportDraft {
        var draft = audioOnly(selection)
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = "晚风双语.lrc",
            rawText = evidenceText,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        if (confirmed) draft = draft.confirmLanguage()
        return draft
    }

    @Test
    fun captureLibraryEntry() {
        val repository = FakeImportRepository(
            initialItems = listOf(
                LibraryTrack(
                    trackId = 1L,
                    externalUuid = "uuid-1",
                    title = "Riverbend",
                    artist = "Lin Yue",
                    durationMs = 225_000L,
                    primaryLanguage = "en",
                    sourceFingerprint = "a".repeat(64),
                    mediaHealthState = MediaHealthState.HEALTHY.storageKey,
                ),
                LibraryTrack(
                    trackId = 2L,
                    externalUuid = "uuid-2",
                    title = "Midnight Static",
                    artist = "Paper Satellites",
                    durationMs = 210_000L,
                    primaryLanguage = "en",
                    sourceFingerprint = "b".repeat(64),
                    mediaHealthState = MediaHealthState.HEALTHY.storageKey,
                ),
            ),
        )
        composeRule.setContent {
            EvidenceFrame {
                SongLearningScreen(
                    contentProvider = object : com.lyricautopsy.app.baseline.BaselineContentProvider {
                        override fun summary(destination: com.lyricautopsy.app.PrimaryDestination): String =
                            "学歌：从本地曲库导入歌曲，浏览歌词并学习词条。"
                    },
                    audioImportDraftFactory = AudioImportDraftFactory(FakeAudioEnvironment()),
                    lrcImportInteractor = LrcImportInteractor(FakeLrcEnvironment()),
                    trackImporter = CountingTrackImporter(),
                    trackImportRepository = repository,
                    importRoutePreferencesStore =
                        com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore(),
                    pickerRouteResolver = FakePickerRouteResolver(),
                )
            }
        }
        settle()
        capture("S1-07-library-entry")
    }

    @Test
    fun captureGuidedImportStates() {
        val states = listOf(
            "S1-01-audio-empty" to SingleSongImportDraft(),
            "S1-05-audio-unsupported-error" to SingleSongImportDraft(
                audioError = "所选文件不是可识别的音频文件，请重新选择音频。",
            ),
            "S1-09-audio-revisited-selected" to audioOnly().goPreviousStep(),
            "S1-08-lyrics-empty" to audioOnly(),
            "S1-03-lyrics-temporary-grant" to audioOnly(temporaryAudio),
            "S1-10a-lyrics-revisited-selected" to atReview().goPreviousStep(),
            "S2-07-review-unconfirmed" to atReview(),
            "S2-12-language-sheet-open" to atReview().openLanguageSheet(),
            "S2-07-review-confirmed" to atReview(confirmed = true),
            "S2-save-failure-retry" to atReview(confirmed = true)
                .beginSaving()
                .failSaving("写入本机曲库失败，请重试导入。"),
            "S1-discard-confirmation" to atReview().copy(discardConfirmOpen = true),
            "S2-11-success-saved" to atReview(confirmed = true)
                .beginSaving()
                .completeSaving(
                    ImportedSongSuccess(
                        trackId = 1L,
                        externalUuid = "uuid-1",
                        title = "Riverbend",
                        languageTag = "en",
                        isMixedLanguage = false,
                        message = "歌曲已保存到本机曲库。",
                    ),
                ),
        )
        val savedTrack = LibraryTrack(
            trackId = 1L,
            externalUuid = "uuid-1",
            title = "Riverbend",
            artist = "Lin Yue",
            durationMs = 225_000L,
            primaryLanguage = "en",
            sourceFingerprint = "a".repeat(64),
            mediaHealthState = MediaHealthState.HEALTHY.storageKey,
        )
        var current by mutableStateOf(SingleSongImportDraft())
        composeRule.setContent {
            EvidenceFrame {
                val reviewed: ReviewedLyrics? = current.lrcRawText?.let { raw ->
                    ReviewedLyricsBuilder.build(
                        sourceText = raw,
                        audioFileName = current.audio?.fileName ?: "",
                        lyricsFileName = current.lrcFileName,
                    )
                }?.withLanguageConfirmation(current.languageTag, current.mixedLanguage)
                val detection: TrackLanguageDetection? = reviewed?.let {
                    LanguageDetector.detect(it.rows.map { row -> row.normalizedOriginal })
                }
                SingleSongImportFlow(
                    draft = current,
                    reviewed = reviewed,
                    detection = detection,
                    savedTrack = if (current.success != null) savedTrack else null,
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
        settle()
        try {
            Thread.sleep(250)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        states.forEach { (label, draft) ->
            composeRule.runOnIdle { current = draft }
            settle()
            if (draft.languageSheetOpen) {
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("language_sheet_title")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                settle()
            } else {
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("language_sheet_title")
                        .fetchSemanticsNodes().isEmpty()
                }
            }
            if (draft.discardConfirmOpen) {
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("discard_dialog")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                settle()
            } else {
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("discard_dialog")
                        .fetchSemanticsNodes().isEmpty()
                }
            }
            capture(label)
        }
        // Ensure dialogs/sheets leave the screen before the activity closes.
        composeRule.runOnIdle { current = SingleSongImportDraft() }
        settle()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("language_sheet_title").fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag("discard_dialog").fetchSemanticsNodes().isEmpty()
        }
        settle()
    }
}

@Composable
private fun EvidenceFrame(content: @Composable () -> Unit) {
    LyricAutopsyTheme {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Box(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                content()
            }
        }
    }
}
