package com.lyricautopsy.app.migration

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * T16.9's Compose contract: the preview is on screen before the SAF document is
 * opened, and progress / cancel / retry are all reachable from the controls.
 * The SAF picker is replaced by the same destination callback seam the app uses
 * for previews and tests.
 */
@RunWith(AndroidJUnit4::class)
class MigrationExportUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun previewShowsCountsAndExposesProgressCancelAndRetry() {
        val controller = FakeController()
        val destination = FakeDestination()
        var pickedPolicy: MigrationMediaPolicy? = null
        var pickedIncludeDictionaries: Boolean? = null

        composeRule.setContent {
            MaterialTheme {
                MigrationExportControls(
                    controller = controller,
                    onRequestDestination = { policy, includeDictionaries, handOff ->
                        pickedPolicy = policy
                        pickedIncludeDictionaries = includeDictionaries
                        handOff(destination)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("migration_export_toggle").performClick()
        composeRule.onNodeWithTag("migration_export_policy_audio").performClick()
        composeRule.onNodeWithTag("migration_export_preview").performClick()
        assertEquals(MigrationMediaPolicy.WITH_AUDIO, controller.preparedPolicy)
        assertEquals(true, controller.preparedIncludeDictionaries)

        controller.emit(
            MigrationExportUiState(
                phase = MigrationExportPhase.READY,
                preview = MigrationExportPreview(
                    policy = MigrationMediaPolicy.WITH_AUDIO,
                    summary = MigrationDataSummary(
                        tracks = 4,
                        lexemes = 2,
                        reviewEvents = 6,
                        audioFiles = 3,
                    ),
                    audioEstimate = MigrationAudioEstimate(
                        copiesAudio = true,
                        candidateCount = 3,
                        fileCount = 3,
                        totalBytes = 2_000_000L,
                        unknownSizeCount = 0,
                    ),
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_export_song_count")
            .assertIsDisplayed().assertTextContains("歌曲 4", substring = true)
        composeRule.onNodeWithTag("migration_export_counts").assertDoesNotExist()
        composeRule.onNodeWithTag("migration_export_lexeme_count")
            .assertIsDisplayed().assertTextContains("词条 2", substring = true)
        composeRule.onNodeWithTag("migration_export_event_count")
            .assertIsDisplayed().assertTextContains("复习记录 6", substring = true)
        composeRule.onNodeWithTag("migration_export_audio_count")
            .assertIsDisplayed().assertTextContains("音频 3", substring = true)
        composeRule.onNodeWithTag("migration_export_estimate")
            .assertTextContains("1.91 MB", substring = true)
        composeRule.onAllNodes(hasText("Manifest", substring = true)).assertCountEquals(0)
        composeRule.onAllNodes(hasText("relink", substring = true)).assertCountEquals(0)

        composeRule.onNodeWithTag("migration_export_start").assertIsEnabled().performClick()
        assertEquals(MigrationMediaPolicy.WITH_AUDIO, pickedPolicy)
        assertEquals(true, pickedIncludeDictionaries)
        assertEquals(destination, controller.startedDestination)
        assertEquals(true, controller.startedIncludeDictionaries)

        controller.emit(
            MigrationExportUiState(
                phase = MigrationExportPhase.PUBLISHING,
                preview = controller.state.value.preview,
                progress = MigrationExportProgress(
                    MigrationExportPhase.PUBLISHING,
                    "正在写入所选文件",
                    512L,
                    1024L,
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_export_progress")
            .assertIsDisplayed().assertTextContains("正在写入所选文件", substring = true)
        composeRule.onNodeWithTag("migration_export_cancel").assertIsEnabled().performClick()
        assertEquals(1, controller.cancelCount)

        controller.emit(
            MigrationExportUiState(
                phase = MigrationExportPhase.FAILED,
                preview = controller.state.value.preview,
                failure = "模拟写入失败",
                canRetry = true,
            ),
        )
        composeRule.onNodeWithTag("migration_export_failure")
            .assertIsDisplayed().assertTextContains("模拟写入失败", substring = true)
        composeRule.onNodeWithTag("migration_export_retry").assertIsEnabled().performClick()
        assertEquals(1, controller.retryCount)
    }

    @Test
    fun metadataOnlyPreviewExplainsThatTheBackupIsUnencryptedWithoutFormatJargon() {
        val controller = FakeController()
        composeRule.setContent {
            MaterialTheme {
                MigrationExportControls(controller = controller)
            }
        }
        composeRule.onNodeWithTag("migration_export_toggle").performClick()
        controller.emit(
            MigrationExportUiState(
                phase = MigrationExportPhase.READY,
                preview = MigrationExportPreview(
                    policy = MigrationMediaPolicy.METADATA_ONLY,
                    summary = MigrationDataSummary(tracks = 1, lexemes = 1),
                    audioEstimate = MigrationAudioEstimate(
                        copiesAudio = false,
                        candidateCount = 0,
                        fileCount = 0,
                        totalBytes = 0,
                        unknownSizeCount = 0,
                    ),
                ),
            ),
        )

        composeRule.onNodeWithTag("migration_export_plaintext_notice")
            .assertIsDisplayed().assertTextContains("未加密", substring = true)
        composeRule.onAllNodes(hasText("Manifest", substring = true)).assertCountEquals(0)
    }

    @Test
    fun includeImportedDictionariesIsOnByDefaultAndExplainsWhatRemainsWhenDisabled() {
        val controller = FakeController()
        val destination = FakeDestination()
        var pickedIncludeDictionaries: Boolean? = null

        composeRule.setContent {
            MaterialTheme {
                MigrationExportControls(
                    controller = controller,
                    onRequestDestination = { _, includeDictionaries, handOff ->
                        pickedIncludeDictionaries = includeDictionaries
                        handOff(destination)
                    },
                )
            }
        }
        composeRule.onNodeWithTag("migration_export_toggle").performClick()
        composeRule.onNodeWithTag("migration_export_include_dictionaries")
            .assertIsDisplayed()
            .assertIsOn()
        composeRule.onNodeWithTag("migration_export_include_dictionaries_note")
            .assertTextContains("参考词典", substring = true)

        // Media choices stay independent from the dictionary choice.
        composeRule.onNodeWithTag("migration_export_policy_audio").performClick()
        composeRule.onNodeWithTag("migration_export_include_dictionaries").performClick()
        composeRule.onNodeWithTag("migration_export_include_dictionaries_note")
            .assertTextContains("歌曲", substring = true)
        composeRule.onNodeWithTag("migration_export_include_dictionaries_note")
            .assertTextContains("个人纠正", substring = true)
        composeRule.onNodeWithTag("migration_export_include_dictionaries_note")
            .assertTextContains("学习范围", substring = true)
        composeRule.onNodeWithTag("migration_export_include_dictionaries_note")
            .assertTextContains("重新导入词典", substring = true)

        composeRule.onNodeWithTag("migration_export_preview").performClick()
        assertEquals(MigrationMediaPolicy.WITH_AUDIO, controller.preparedPolicy)
        assertEquals(false, controller.preparedIncludeDictionaries)

        controller.emit(
            MigrationExportUiState(
                phase = MigrationExportPhase.READY,
                preview = MigrationExportPreview(
                    policy = MigrationMediaPolicy.WITH_AUDIO,
                    summary = MigrationDataSummary(tracks = 1, lexemes = 1),
                    audioEstimate = MigrationAudioEstimate(
                        copiesAudio = true,
                        candidateCount = 1,
                        fileCount = 1,
                        totalBytes = 1_024L,
                        unknownSizeCount = 0,
                    ),
                    includeDictionaries = false,
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_export_start").performClick()
        assertEquals(false, pickedIncludeDictionaries)
        assertEquals(false, controller.startedIncludeDictionaries)
    }

    @Test
    fun pronunciationInclusionOptionsDefaultToPersonalOnlyAndArePassedThroughPreviewAndExport() {
        val controller = FakeController()
        val destination = FakeDestination()
        var pickedOptions: MigrationPronunciationExportOptions? = null

        composeRule.setContent {
            MaterialTheme {
                MigrationExportControls(
                    controller = controller,
                    onRequestDestinationWithOptions = { _, _, options, handOff ->
                        pickedOptions = options
                        handOff(destination)
                    },
                )
            }
        }
        composeRule.onNodeWithTag("migration_export_toggle").performClick()
        composeRule.onNodeWithTag("migration_export_include_personal_media")
            .assertIsDisplayed().assertIsOn()
        composeRule.onNodeWithTag("migration_export_include_pack_media")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("migration_export_pronunciation_note")
            .assertIsDisplayed().assertTextContains("已安装发音包音频需单独勾选", substring = true)
        composeRule.onNodeWithTag("migration_export_preview").performClick()
        assertEquals(
            MigrationPronunciationExportOptions(true, false),
            controller.preparedPronunciationOptions,
        )

        composeRule.onNodeWithTag("migration_export_include_personal_media").performClick()
        composeRule.onNodeWithTag("migration_export_include_pack_media").performClick()
        controller.emit(
            MigrationExportUiState(
                phase = MigrationExportPhase.READY,
                preview = MigrationExportPreview(
                    policy = MigrationMediaPolicy.METADATA_ONLY,
                    summary = MigrationDataSummary(tracks = 1, lexemes = 1),
                    audioEstimate = MigrationAudioEstimate(false, 0, 0, 0L, 0),
                    pronunciationOptions = MigrationPronunciationExportOptions(false, true),
                    pronunciationEstimate = MigrationPronunciationMediaEstimate(0, 0L, 3, 3_000L, 2),
                ),
            ),
        )
        composeRule.onNodeWithTag("migration_export_pronunciation_estimate")
            .assertIsDisplayed().assertTextContains("个人发音文件 0 个", substring = true)
            .assertTextContains("发音包 2 个", substring = true)
            .assertTextContains("含 3 条音频", substring = true)
        composeRule.onNodeWithTag("migration_export_start").performClick()
        assertEquals(MigrationPronunciationExportOptions(false, true), pickedOptions)
        assertEquals(MigrationPronunciationExportOptions(false, true), controller.startedPronunciationOptions)
    }

    private class FakeController : MigrationExportUiController {
        private val mutableState = MutableStateFlow(MigrationExportUiState())
        override val state: StateFlow<MigrationExportUiState> = mutableState

        var preparedPolicy: MigrationMediaPolicy? = null
        var preparedIncludeDictionaries: Boolean? = null
        var preparedPronunciationOptions: MigrationPronunciationExportOptions? = null
        var startedDestination: MigrationExportDestination? = null
        var startedIncludeDictionaries: Boolean? = null
        var startedPronunciationOptions: MigrationPronunciationExportOptions? = null
        var cancelCount: Int = 0
        var retryCount: Int = 0

        fun emit(next: MigrationExportUiState) {
            mutableState.value = next
        }

        override fun prepare(policy: MigrationMediaPolicy, includeDictionaries: Boolean) {
            preparedPolicy = policy
            preparedIncludeDictionaries = includeDictionaries
        }

        override fun prepare(
            policy: MigrationMediaPolicy,
            includeDictionaries: Boolean,
            pronunciationOptions: MigrationPronunciationExportOptions,
        ) {
            preparedPolicy = policy
            preparedIncludeDictionaries = includeDictionaries
            preparedPronunciationOptions = pronunciationOptions
        }

        override fun start(
            policy: MigrationMediaPolicy,
            destination: MigrationExportDestination,
            includeDictionaries: Boolean,
        ) {
            startedDestination = destination
            startedIncludeDictionaries = includeDictionaries
        }

        override fun start(
            policy: MigrationMediaPolicy,
            destination: MigrationExportDestination,
            includeDictionaries: Boolean,
            pronunciationOptions: MigrationPronunciationExportOptions,
        ) {
            startedDestination = destination
            startedIncludeDictionaries = includeDictionaries
            startedPronunciationOptions = pronunciationOptions
        }

        override fun cancel() {
            cancelCount++
        }

        override fun retry() {
            retryCount++
        }
    }

    private class FakeDestination : MigrationExportDestination {
        private val output = ByteArrayOutputStream()
        override fun openOutput(): OutputStream = output
        override fun delete() {
            output.reset()
        }
    }
}
