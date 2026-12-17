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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.audioimport.SingleSongImportDraft
import com.lyricautopsy.app.audioimport.SingleSongImportFlow
import com.lyricautopsy.app.audioimport.SingleSongImportStep
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Ticket 24 evidence for S1.03–04, S5.01–03 · Stories 9–11, 48, 51–52.
 *
 * Run once per display configuration; filenames include width/theme/font so
 * the adb setups produce one complete matrix. Captures go to device Downloads
 * and are pulled outside the repository.
 */
@RunWith(AndroidJUnit4::class)
class Ticket24ScreenshotTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val evidenceFolder = "lyric-ticket-24-evidence"

    private fun configurationLabel(): String {
        val configuration = composeRule.activity.resources.configuration
        val fontScale = if (abs(configuration.fontScale - 1.3f) < 0.05f) "1.3x" else "1.0x"
        val dark = (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        return "${configuration.screenWidthDp}dp_${if (dark) "dark" else "light"}_$fontScale"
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

    @Test
    fun captureS501UnavailableDetailWithRecoveryAction() {
        val media = MutableStateFlow<MediaSourceEntity?>(
            MediaSourceEntity(
                mediaSourceId = 1L,
                trackId = 7L,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://provider/audio/riverbend",
                healthState = MediaHealthState.STALE_PERMISSION.storageKey,
                permissionState = "PERSISTED",
                permissionDetail = "保存的读取权限已失效，请重新关联音频。",
                createdAt = 0L,
            ),
        )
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
                            mediaSourceDataSource = object : TrackMediaSourceDataSource {
                                override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
                                    media
                            },
                            onRelinkAudio = {},
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        capture("S5-01-unavailable-detail")
    }

    @Test
    fun captureS103TemporaryWarningBesideFilename() {
        val draft = SingleSongImportDraft(
            step = SingleSongImportStep.LYRICS,
            audio = AudioImportDraft(
                uriString = "content://provider/audio/riverbend-temp",
                fileName = "Riverbend.mp3",
                permissionState = AudioUriPermissionState.NotPersistable,
                durationMs = 40_000L,
            ),
        )
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        SingleSongImportFlow(
                            draft = draft,
                            reviewed = null,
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
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        capture("S1-03-temp-warning-import")
    }

    @Test
    fun captureS501LibraryUnavailableWithRelinkAction() {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TrackLibrarySection(
                            items = listOf(
                                LibraryTrack(
                                    trackId = 7L,
                                    externalUuid = "riverbend-uuid",
                                    title = "Riverbend",
                                    artist = "Lin Yue",
                                    durationMs = 40_000L,
                                    primaryLanguage = "en",
                                    sourceFingerprint = "fingerprint-7",
                                    mediaHealthState = MediaHealthState.STALE_PERMISSION.storageKey,
                                    mediaPermissionState = "PERSISTED",
                                    mediaPermissionDetail = "保存的读取权限已失效，请重新关联音频。",
                                    audioLocator = "content://provider/audio/riverbend",
                                ),
                            ),
                            onRelinkTrack = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        capture("S5-01-library-unavailable-relink")
    }

    private object ScreenshotLines : LyricLineDataSource {
        private fun line(order: Int, text: String, translation: String?) = LyricLineEntity(
            lyricLineId = order.toLong(),
            trackId = 7L,
            versionUuid = "v1",
            lineOrder = order,
            rawStartTimeMs = order * 5_000L,
            rawEndTimeMs = null,
            rawLineNumber = order,
            rawText = "[00:${"%02d".format(order * 5)}.00]$text",
            startTimeMs = order * 5_000L,
            endTimeMs = order * 5_000L + 5_000L,
            timingSource = LyricTimingSource.DERIVED.storageKey,
            normalizedText = text,
            language = "en",
            inlineTimingMs = null,
            validityState = LyricLineValidityState.VALID.storageKey,
            lineKey = "en|$text|1",
            translationText = translation,
            translationRow = translation?.let { order },
        )

        private val rows = listOf(
            line(1, "The rain has left the avenue", "雨已离开长街"),
            line(2, "Hold me close", "抱紧我"),
            line(3, "Let the streetlights lead us home", "让街灯带我们回家"),
        )

        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> =
            MutableStateFlow(rows)

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            MutableStateFlow(
                rows.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = rows.getOrNull(index - 1),
                        next = rows.getOrNull(index + 1),
                    )
                },
            )
    }
}
