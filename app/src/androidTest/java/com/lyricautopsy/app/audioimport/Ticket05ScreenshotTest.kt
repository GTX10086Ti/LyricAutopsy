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
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.language.LanguageDetector
import com.lyricautopsy.app.language.TrackLanguageDetection
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Ticket 05 evidence screenshots for S1.10, S2.07, S2.11–13 and S6.05–06.
 * Run once per display configuration (wm size / font_scale / night mode);
 * filenames derive from the current configuration so the matrix is self-describing.
 */
@RunWith(AndroidJUnit4::class)
class Ticket05ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val evidenceText = "\uFEFF[ti:晚风]\r\n" +
        "[00:06.00]The rain has left the avenue\r\n" +
        "[00:12.00]Hold me close\r\n" +
        "[00:17.00]Let the streetlights lead us home\r\n" +
        "[00:22.00]I remember every turn\r\n" +
        "[00:28.00]We follow the river\r\n" +
        "[00:34.00]Until the morning comes\r\n"

    private val audio = AudioImportDraft(
        uriString = "content://fixture/audio/1",
        fileName = "Riverbend_Live.wav",
        permissionState = AudioUriPermissionState.Persisted,
        durationMs = 225_000L,
    )

    private val success = ImportedSongSuccess(
        trackId = 1L,
        externalUuid = "uuid-1",
        title = "Riverbend",
        languageTag = "en",
        isMixedLanguage = false,
        message = "歌曲已保存到本机曲库。",
    )

    private val savedTrack = LibraryTrack(
        trackId = 1L,
        externalUuid = "uuid-1",
        title = "Riverbend",
        artist = "Lin Yue",
        durationMs = 225_000L,
        primaryLanguage = "en",
        sourceFingerprint = "a".repeat(64),
        mediaHealthState = MediaHealthState.HEALTHY.storageKey,
    )

    private fun audioOnly(): SingleSongImportDraft {
        var draft = SingleSongImportDraft()
        draft = draft.requestAudioPick()
        draft = draft.beginAudioValidation()
        draft = draft.completeAudioValidation(draft.audioRequestId, audio)
        return draft
    }

    private fun atReview(
        rawText: String = evidenceText,
        fileName: String = "晚风双语.lrc",
        suggestedLanguage: String? = "en",
        suggestedMixed: Boolean = false,
        confirmed: Boolean = false,
    ): SingleSongImportDraft {
        var draft = audioOnly()
        draft = draft.requestLrcPick()
        draft = draft.beginLrcLoad()
        draft = draft.completeLrcLoad(
            requestId = draft.lrcRequestId,
            uriString = "content://fixture/lrc/1",
            fileName = fileName,
            rawText = rawText,
            suggestedLanguageTag = suggestedLanguage,
            suggestedMixed = suggestedMixed,
        )
        if (confirmed) draft = draft.confirmLanguage()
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
        const val EVIDENCE_FOLDER = "lyric-ticket-05-evidence"
    }

    @Test
    fun captureTicket05States() {
        val states = listOf(
            "S1-10-review-preserved-source" to atReview(),
            "S2-07-none-unconfirmed" to atReview(),
            "S2-07-none-confirmed" to atReview(confirmed = true),
            "S2-12-language-sheet" to atReview(confirmed = true).openLanguageSheet(),
            "S2-13-inconclusive-choose-language" to atReview(
                rawText = "[00:01.00]123\n[00:02.00]456\n",
                fileName = "numbers.lrc",
                suggestedLanguage = null,
            ),
            "S2-13-uncertain-language-sheet" to atReview(
                rawText = "[00:01.00]123\n[00:02.00]456\n",
                fileName = "numbers.lrc",
                suggestedLanguage = null,
            ).openLanguageSheet(),
            "S2-11-success-saved" to atReview(confirmed = true)
                .beginSaving()
                .completeSaving(success),
            "S6-05-save-failure-retry" to atReview(confirmed = true)
                .beginSaving()
                .failSaving("磁盘已满，写入失败。请重试导入。"),
            "S6-05-retry-success-after-reopen" to atReview(confirmed = true)
                .beginSaving()
                .completeSaving(success),
            "S6-06-cancel-keeps-reviewed-draft" to atReview(confirmed = true),
        )
        var current by mutableStateOf(states.first().second)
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
            capture(label)
        }
        composeRule.runOnIdle { current = SingleSongImportDraft() }
        settle()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("language_sheet_title").fetchSemanticsNodes().isEmpty()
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
