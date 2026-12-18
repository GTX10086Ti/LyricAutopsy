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
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.audioimport.SingleSongImportDraft
import com.lyricautopsy.app.audioimport.SingleSongImportFlow
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Ticket 07 evidence for S2.01 — 单空格 · 语言边界.
 * Run once per display configuration; filenames include the active layout.
 */
@RunWith(AndroidJUnit4::class)
class Ticket07ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val source = "[ti:晚风]\n" +
        "[00:06.00]The rain has left the avenue\n" +
        "[00:12.00]Hold me close 抱紧我\n" +
        "[00:17.00]Hello 世界 Goodbye\n"

    private val audio = AudioImportDraft(
        uriString = "content://fixture/audio/1",
        fileName = "Riverbend_Live.wav",
        permissionState = AudioUriPermissionState.Persisted,
        durationMs = 225_000L,
    )

    private fun draft(rule: String): SingleSongImportDraft {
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
            rawText = source,
            suggestedLanguageTag = "en",
            suggestedMixed = false,
        )
        return draft.selectSplitRule(rule)
    }

    private fun reviewed(rule: String): ReviewedLyrics =
        ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = audio.fileName,
            lyricsFileName = "晚风双语.lrc",
            splitRule = rule,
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
        composeRule.onNodeWithTag("import_scroll_body")
            .performScrollToNode(hasTestTag("split_rule_row"))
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

    @Test
    fun captureTicket07S201SpaceBoundary() {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
                        SingleSongImportFlow(
                            draft = draft("SPACE_BOUNDARY"),
                            reviewed = reviewed("SPACE_BOUNDARY"),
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
        settle()
        capture("S2-01-space-boundary-split")
    }

    private companion object {
        const val EVIDENCE_FOLDER = "lyric-ticket-07-evidence"
    }
}