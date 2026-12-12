package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportStatusUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun importStatusSectionShowsEveryPipelineState() {
        val cases = listOf(
            ImportState.Waiting to "import_state_waiting",
            ImportState.ValidatingAudio to "import_state_validating_audio",
            ImportState.AudioChosen to "import_state_audio_chosen",
            ImportState.Parsing to "import_state_parsing",
            ImportState.LyricsParsed to "import_state_lyrics_parsed",
            ImportState.LanguageConfirmed to "import_state_language_confirmed",
            ImportState.Writing to "import_state_writing",
            ImportState.Interrupted to "import_state_interrupted",
            ImportState.ActionSuccess("操作完成") to "import_state_action_success",
            ImportState.Success("已保存") to "import_state_success",
            ImportState.Failure(ImportStage.WRITING, "写库失败") to "import_state_failure",
        )
        val state = mutableStateOf<ImportState>(ImportState.Waiting)
        composeRule.setContent {
            MaterialTheme { ImportStatusSection(importState = state.value) }
        }

        cases.forEachIndexed { index, (phase, tag) ->
            state.value = phase
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("import_status_section").assertIsDisplayed()
            composeRule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assert(hasText(phase.progressText(), substring = true))
            composeRule.onNodeWithTag("import_current_state")
                .assert(hasText(phase.stateLabel(), substring = true))
            cases.filterIndexed { other, _ -> other != index }.forEach { (_, otherTag) ->
                composeRule.onNodeWithTag(otherTag).assertDoesNotExist()
            }
        }
    }

    @Test
    fun failureShowsItsStageAndEachRecoveryAction() {
        val state = mutableStateOf<ImportState>(
            ImportState.Failure(ImportStage.WRITING, "模拟失败"),
        )
        composeRule.setContent {
            MaterialTheme { ImportStatusSection(importState = state.value) }
        }

        listOf(
            ImportRecoveryAction.RESELECT_FILES,
            ImportRecoveryAction.RETRY,
            ImportRecoveryAction.RELINK_AUDIO,
        ).forEach { action ->
            state.value = ImportState.Failure(ImportStage.WRITING, "模拟失败", action)
            composeRule.waitForIdle()

            composeRule.onNodeWithTag("import_state_failure").assertIsDisplayed()
            composeRule.onNodeWithText("导入失败（写入曲库）：模拟失败").assertIsDisplayed()
            composeRule.onNodeWithTag("import_failure_next_action")
                .assert(hasText(action.displayLabel, substring = true))
            composeRule.onNodeWithTag("import_failure_next_action")
                .assert(hasText(action.hint, substring = true))
        }
    }

    @Test
    fun cancelImportIsOfferedWhileWaitingParsingAndWritingAndCallsBack() {
        val state = mutableStateOf<ImportState>(ImportState.Waiting)
        var cancellations = 0
        composeRule.setContent {
            MaterialTheme {
                TrackImportPersistenceSection(
                    bundle = sampleBundle(),
                    repository = IdleRepository(),
                    importState = state.value,
                    onImportStateChange = { state.value = it },
                    onReselectFiles = {},
                    onCancelImport = {
                        cancellations += 1
                        state.value = ImportState.Waiting
                    },
                )
            }
        }

        listOf(
            ImportState.Waiting,
            ImportState.ValidatingAudio,
            ImportState.AudioChosen,
            ImportState.Parsing,
            ImportState.LyricsParsed,
            ImportState.LanguageConfirmed,
            ImportState.Writing,
        ).forEach { phase ->
            state.value = phase
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(phase.stateTag()).assertExists()
            composeRule.onNodeWithTag("cancel_import").assertExists().performClick()
        }
        assertEquals(7, cancellations)

        state.value = ImportState.Success("完成")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_state_success").assertExists()
        composeRule.onNodeWithTag("cancel_import").assertDoesNotExist()

        state.value = ImportState.Failure(
            ImportStage.WRITING,
            "写库失败",
            ImportRecoveryAction.RETRY,
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("cancel_import").assertDoesNotExist()
        composeRule.onNodeWithTag("reselect_files_after_failure").assertExists()
        composeRule.onNodeWithTag("retry_import_after_failure").assertExists()
        composeRule.onNodeWithTag("relink_after_failure").assertDoesNotExist()
    }

    @Test
    fun writeFailureNamesTheWritingStageAndOffersRetryAndReselect() {
        val repository = IdleRepository().apply {
            failPersist = RuntimeException("模拟写库失败")
        }
        val state = mutableStateOf<ImportState>(ImportState.Waiting)
        composeRule.setContent {
            MaterialTheme {
                TrackImportPersistenceSection(
                    bundle = sampleBundle(),
                    repository = repository,
                    importState = state.value,
                    onImportStateChange = { state.value = it },
                    onReselectFiles = {},
                )
            }
        }

        composeRule.onNodeWithTag("save_track_to_library").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.persistCount == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("import_state_failure").assertExists()
        composeRule.onNodeWithText("导入失败（阶段：写入曲库）：模拟写库失败").assertExists()
        composeRule.onNodeWithTag("import_failure_next_action")
            .assert(hasText("重试导入", substring = true))
        composeRule.onNodeWithTag("retry_import_after_failure").assertExists()
        composeRule.onNodeWithTag("reselect_files_after_failure").assertExists()
    }

    private fun sampleBundle(): TrackBundle {
        val parsed = LrcParseResult(
            lines = listOf(ParsedLyricLine(3_000L, "Hello", "[00:03.00]Hello", 1)),
        )
        val raw = parsed.lines.map { it.rawLine }
        return TrackBundle(
            draftId = "fixture-bundle",
            metadata = AudioMetadata("Fixture Song", "Fixture Artist", 225_000L),
            mediaLocator = TrackMediaLocator(
                "content://fixture/audio/1",
                AudioUriPermissionState.Persisted,
            ),
            lyrics = TrackLyrics("fixture.lrc", parsed, raw),
            sourceFingerprint = TrackBundleFingerprint.calculate(
                "content://fixture/audio/1",
                raw,
            ),
        )
    }

    private class IdleRepository : TrackImportRepository {
        private val items = MutableStateFlow<List<LibraryTrack>>(emptyList())
        override val library: Flow<List<LibraryTrack>> = items.asStateFlow()
        var failPersist: RuntimeException? = null
        var persistCount = 0
            private set

        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)

        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null

        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()

        override suspend fun relinkMedia(
            trackId: Long,
            draft: com.lyricautopsy.app.audioimport.AudioImportDraft,
        ): TrackRelinkResult = TrackRelinkResult.TrackNotFound

        override suspend fun persist(
            bundle: TrackBundle,
            externalUuid: String?,
            primaryLanguage: String?,
            isMixedLanguage: Boolean,
            lineLanguages: List<String?>?,
        ): TrackImportResult {
            persistCount += 1
            failPersist?.let { throw it }
            return TrackImportResult.Saved(1L, "fixture-uuid")
        }
    }
}
