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
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.NO_OTHER_APP_HANDLER_MESSAGE
import com.lyricautopsy.app.fileimport.PickerRoute
import com.lyricautopsy.app.language.LanguageDetector
import com.lyricautopsy.app.language.TrackLanguageDetection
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
 * Ticket 03 evidence screenshots. Run once per display configuration
 * (wm size / font_scale / night mode); filenames derive from that configuration.
 */
@RunWith(AndroidJUnit4::class)
class Ticket03ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val audio = AudioImportDraft(
        uriString = "content://fixture/audio/1",
        fileName = "Riverbend_Live.wav",
        permissionState = AudioUriPermissionState.Persisted,
        durationMs = 225_000L,
    )

    private data class CaptureState(
        val label: String,
        val draft: SingleSongImportDraft,
        val audioRoute: PickerRoute = PickerRoute.SYSTEM,
        val lrcRoute: PickerRoute = PickerRoute.SYSTEM,
        val routeSheet: RouteSheetUiState? = null,
    )

    private fun audioOnly(): SingleSongImportDraft {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        return draft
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
            Thread.sleep(180)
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
        val resolver = instrumentation.targetContext.contentResolver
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

    private companion object {
        const val EVIDENCE_FOLDER = "lyric-ticket-03-evidence"
    }

    @Test
    fun captureRouteSelectionStates() {
        val sheetWithHandler = RouteSheetUiState(
            kind = ImportFileKind.AUDIO,
            currentRoute = PickerRoute.SYSTEM,
            otherAppHandlerLabel = "MT 管理器",
        )
        val sheetWithoutHandler = RouteSheetUiState(
            kind = ImportFileKind.AUDIO,
            currentRoute = PickerRoute.SYSTEM,
            otherAppHandlerLabel = null,
        )
        val states = listOf(
            CaptureState(
                label = "S1-02-route-sheet-audio",
                draft = SingleSongImportDraft(routeSheetKind = ImportFileKind.AUDIO),
                routeSheet = sheetWithHandler,
            ),
            CaptureState(
                label = "S1-02-route-sheet-no-other-app",
                draft = SingleSongImportDraft(routeSheetKind = ImportFileKind.AUDIO),
                routeSheet = sheetWithoutHandler,
            ),
            CaptureState(
                label = "S1-01-remembered-other-route-audio",
                draft = SingleSongImportDraft(),
                audioRoute = PickerRoute.OTHER_APP,
            ),
            CaptureState(
                label = "S1-08-remembered-other-route-lyrics",
                draft = audioOnly(),
                audioRoute = PickerRoute.OTHER_APP,
                lrcRoute = PickerRoute.OTHER_APP,
            ),
            CaptureState(
                label = "S1-06-missing-handler-fallback",
                draft = audioOnly().copy(pickerNotice = NO_OTHER_APP_HANDLER_MESSAGE),
                audioRoute = PickerRoute.OTHER_APP,
                lrcRoute = PickerRoute.SYSTEM,
            ),
            CaptureState(
                label = "S1-05-lrc-empty-file-rejected",
                draft = audioOnly().copy(
                    lrcError = "empty.lrc：文件为空，请重新选择包含带时间戳歌词的 .lrc 文件。",
                ),
            ),
            CaptureState(
                label = "S1-05-lrc-wrong-content-rejected",
                draft = audioOnly().copy(
                    lrcError = "notes.txt：第 1 行：歌词行缺少 [mm:ss.xx] 时间戳，请检查文件内容或重新选择 .lrc 文件。",
                ),
            ),
        )
        var current by mutableStateOf(states.first())
        composeRule.setContent {
            EvidenceFrame {
                val reviewed: ReviewedLyrics? = current.draft.lrcRawText?.let { raw ->
                    ReviewedLyricsBuilder.build(
                        sourceText = raw,
                        audioFileName = current.draft.audio?.fileName ?: "",
                        lyricsFileName = current.draft.lrcFileName,
                    )
                }?.withLanguageConfirmation(
                    current.draft.languageTag,
                    current.draft.mixedLanguage,
                )
                val detection: TrackLanguageDetection? = reviewed?.let {
                    LanguageDetector.detect(it.rows.map { row -> row.normalizedOriginal })
                }
                SingleSongImportFlow(
                    draft = current.draft,
                    reviewed = reviewed,
                    detection = detection,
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
                    audioRoute = current.audioRoute,
                    lrcRoute = current.lrcRoute,
                    routeSheetState = current.routeSheet,
                    onOpenRouteSheet = {},
                    onSelectRoute = { _, _ -> },
                    onDismissRouteSheet = {},
                )
            }
        }
        settle()
        try {
            Thread.sleep(250)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        states.forEach { state ->
            composeRule.runOnIdle { current = state }
            settle()
            if (state.routeSheet != null) {
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("route_sheet_title")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                settle()
            } else {
                composeRule.waitUntil(5_000) {
                    composeRule.onAllNodesWithTag("route_sheet_title")
                        .fetchSemanticsNodes().isEmpty()
                }
            }
            capture(state.label)
        }
        // Dismiss any open sheet before the activity closes.
        composeRule.runOnIdle { current = states.last().copy(routeSheet = null) }
        settle()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("route_sheet_title").fetchSemanticsNodes().isEmpty()
        }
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
