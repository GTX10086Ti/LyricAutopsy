package com.lyricautopsy.app.audioimport

import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.library.MediaHealthSnapshot
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.lyricimport.LrcSelectionResult
import com.lyricautopsy.app.lyricimport.OpenLrcDocument
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackBundleFingerprint
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T02.8 end-to-end import fixtures driven through the real SongLearningScreen:
 * valid, malformed and interrupted imports all produce observable states.
 */
@RunWith(AndroidJUnit4::class)
class ImportStateFlowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun importPermissionFailureShowsLocalRecoveryAndCanRetry() {
        val environment = RecoverablePermissionEnvironment()
        setScreen(
            ArrayDeque(listOf(audioSelection(), audioSelection())),
            ScriptedRepository(),
            CountingTrackImporter(),
            CountingLrcEnvironment(VALID_LRC),
            audioEnvironment = environment,
        )

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("import_state_failure").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("import_state_failure")
            .assert(hasText("请从「内部存储」中的 Download 文件夹重新选择歌曲音频", substring = true))
        composeRule.onAllNodesWithText("No persistable permission grants found", substring = true)
            .assertCountEquals(0)
        composeRule.onAllNodesWithText("UID 10148", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("content://fixture/audio/1", substring = true)
            .assertCountEquals(0)

        composeRule.onNodeWithTag("reselect_files_after_failure")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("import_state_audio_chosen").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("audio_uri_status").assertExists()
        composeRule.onNodeWithTag("next_import_step").assertIsEnabled()
    }

    @Test
    fun validFixtureShowsWaitingParsingWritingAndSuccessStates() {
        val repository = ScriptedRepository()
        val importer = CountingTrackImporter()
        val lrc = CountingLrcEnvironment(VALID_LRC)
        var openedTrackId: Long? = null
        setScreen(
            ArrayDeque(listOf(audioSelection())), repository, importer, lrc,
            onOpenTrack = { openedTrackId = it.trackId },
        )

        composeRule.onNodeWithTag("import_state_waiting").assertExists()
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("audio_file_name").assertExists()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("import_state_audio_chosen").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("import_state_audio_chosen").assertExists()

        composeRule.onNodeWithTag("next_import_step").assertIsEnabled().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) {
            lrc.readCalls == 1 && importer.createBundleCalls == 1
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("track_bundle_summary").assertExists()
        composeRule.onNodeWithTag("import_state_lyrics_parsed").assertExists()

        // The detected language is only a suggestion; saving stays blocked until
        // the user confirms it explicitly.
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().assertIsNotEnabled()
        composeRule.onAllNodesWithText("请先确认语言后再保存到曲库。")
            .assertCountEquals(1)
        composeRule.onNodeWithTag("confirm_language").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_state_language_confirmed").assertExists()

        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { repository.persistCompleted == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("import_state_success").assertExists()
        composeRule.onNodeWithText("歌曲已保存到本机曲库。", substring = true).assertExists()
        composeRule.onNodeWithTag("save_track_to_library").assertDoesNotExist()
        composeRule.onNodeWithTag("select_audio").assertDoesNotExist()
        composeRule.onNodeWithTag("next_import_step").assertDoesNotExist()
        composeRule.onNodeWithTag("open_saved_track").assertIsEnabled().performClick()
        assertEquals(1L, openedTrackId)
        composeRule.onNodeWithTag("import_another_song").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_state_success").assertDoesNotExist()
        composeRule.onNodeWithTag("audio_import_hint").assertExists()
        composeRule.onNodeWithTag("track_bundle_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("cancel_import").assertExists()
        assertEquals(1, repository.items.size)
    }

    @Test
    fun relinkingLibraryTrackKeepsConfirmedImportSaveableAfterSuccess() {
        val repository = ScriptedRepository(
            relinkResult = TrackRelinkResult.Success(
                trackId = 2L,
                healthState = MediaHealthState.HEALTHY,
            ),
            initialItems = listOf(existingTrack(2L)),
        )
        val importer = CountingTrackImporter()
        setScreen(
            ArrayDeque(listOf(audioSelection(), audioSelection())),
            repository,
            importer,
            CountingLrcEnvironment(VALID_LRC),
        )

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.onNodeWithTag("next_import_step").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { importer.createBundleCalls == 1 }
        composeRule.onNodeWithTag("confirm_language").performScrollTo().performClick()
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().assertIsEnabled()

        composeRule.onNodeWithTag("relink_audio_2").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.relinkCalls == 1 }
        composeRule.onNodeWithText("已重新关联音频；歌词与学习数据保持不变。")
            .performScrollTo()
            .assertExists()
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("save_track_to_library").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { repository.persistCompleted == 1 }

        assertEquals(1, repository.persistCompleted)
    }

    @Test
    fun failedRelinkingLibraryTrackKeepsConfirmedImportSaveable() {
        val repository = ScriptedRepository(
            relinkResult = TrackRelinkResult.Rejected(
                trackId = 2L,
                healthState = MediaHealthState.NOT_PERSISTABLE,
                reason = "无法持久保存读取权限，请从内部存储重新选择。",
            ),
            initialItems = listOf(existingTrack(2L)),
        )
        val importer = CountingTrackImporter()
        setScreen(
            ArrayDeque(listOf(audioSelection(), audioSelection())),
            repository,
            importer,
            CountingLrcEnvironment(VALID_LRC),
        )

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.onNodeWithTag("next_import_step").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { importer.createBundleCalls == 1 }
        composeRule.onNodeWithTag("confirm_language").performScrollTo().performClick()

        composeRule.onNodeWithTag("relink_audio_2").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.relinkCalls == 1 }
        composeRule.onNodeWithText("导入失败（阶段：写入曲库）", substring = true)
            .performScrollTo()
            .assertExists()
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().assertIsEnabled()
        composeRule.onNodeWithTag("save_track_to_library").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { repository.persistCompleted == 1 }

        assertEquals(1, repository.persistCompleted)
    }

    @Test
    fun languageGateReasonIsShownOnceWhileImportWaitsForConfirmation() {
        val repository = ScriptedRepository()
        val importer = CountingTrackImporter()
        setScreen(
            ArrayDeque(listOf(audioSelection())),
            repository,
            importer,
            CountingLrcEnvironment(VALID_LRC),
        )

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.onNodeWithTag("next_import_step").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { importer.createBundleCalls == 1 }

        composeRule.onAllNodesWithText("请先确认语言后再保存到曲库。")
            .assertCountEquals(1)
        composeRule.onNodeWithTag("track_import_status").assertDoesNotExist()
    }

    @Test
    fun invalidAudioIsRejectedNearItsCardAndCanBeReselected() {
        val repository = ScriptedRepository()
        setScreen(
            ArrayDeque(listOf(audioSelection())),
            repository,
            CountingTrackImporter(),
            CountingLrcEnvironment(VALID_LRC),
            audioEnvironment = TextFileAudioEnvironment,
        )

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("import_state_failure").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("audio_file_name").assertExists()
        composeRule.onNodeWithTag("audio_uri_status")
            .assert(hasText("所选文件不是可识别的音频文件", substring = true))
        composeRule.onNodeWithTag("next_import_step").assertIsNotEnabled()
        composeRule.onNodeWithTag("select_audio").assertExists()
        assertEquals(0, repository.persistStarted)
    }

    @Test
    fun replacingAudioClearsConfirmedLyricsBeforeTheNewFileCanBeSaved() {
        val repository = ScriptedRepository()
        val importer = CountingTrackImporter()
        val lrc = CountingLrcEnvironment(VALID_LRC)
        setScreen(
            ArrayDeque(listOf(audioSelection(), audioSelection())),
            repository,
            importer,
            lrc,
        )

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("import_state_audio_chosen").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("next_import_step").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { importer.createBundleCalls == 1 }
        composeRule.onNodeWithTag("confirm_language").performScrollTo().performClick()
        composeRule.onNodeWithTag("select_audio").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("import_state_audio_chosen").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("track_bundle_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("language_confirmation_section").assertDoesNotExist()
        composeRule.onNodeWithTag("save_track_to_library").assertIsNotEnabled()
        assertEquals(0, repository.persistStarted)
    }

    @Test
    fun malformedFixtureFailsAtParsingStageWithNextActionAndNoWrites() {
        val repository = ScriptedRepository()
        val importer = CountingTrackImporter()
        val lrc = CountingLrcEnvironment(MALFORMED_LRC)
        setScreen(ArrayDeque(listOf(audioSelection())), repository, importer, lrc)

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("next_import_step").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { lrc.readCalls == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("import_state_failure").assertExists()
        composeRule.onNodeWithText("导入失败（阶段：解析歌词）", substring = true).assertExists()
        composeRule.onNodeWithTag("import_failure_next_action")
            .assert(hasText("重新选择文件", substring = true))
        composeRule.onNodeWithTag("reselect_files_after_failure").assertExists()
        composeRule.onNodeWithTag("track_bundle_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("track_library_empty").assertExists()
        assertEquals(0, importer.createBundleCalls)
        assertEquals(0, repository.persistStarted)
        assertTrue(repository.items.isEmpty())
    }

    @Test
    fun interruptedFixtureCancelsWithoutWritingAndCanRestartSuccessfully() {
        val repository = ScriptedRepository().apply { hangNext = true }
        val importer = CountingTrackImporter()
        val lrc = CountingLrcEnvironment(VALID_LRC)
        setScreen(
            ArrayDeque(listOf(audioSelection(), audioSelection())),
            repository,
            importer,
            lrc,
        )

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("next_import_step").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { importer.createBundleCalls == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("confirm_language").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().performClick()
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { repository.persistStarted == 1 }
        composeRule.waitForIdle()
        assertEquals(1, repository.persistStarted)
        composeRule.onNodeWithTag("import_state_writing").assertExists()
        composeRule.onNodeWithTag("select_audio").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("next_import_step").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("select_language_ja").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("mixed_language_toggle").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().assertIsNotEnabled()

        composeRule.onNodeWithTag("cancel_import").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("import_state_waiting").assertExists()
        composeRule.onNodeWithTag("audio_import_hint").assertExists()
        composeRule.onNodeWithTag("audio_uri_status").assertDoesNotExist()
        composeRule.onNodeWithTag("lrc_preview_line").assertDoesNotExist()
        composeRule.onNodeWithTag("track_bundle_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("track_import_status").assertDoesNotExist()
        composeRule.onNodeWithTag("track_library_empty").assertExists()
        assertEquals(0, repository.persistCompleted)
        assertTrue(repository.items.isEmpty())
        composeRule.waitForIdle()
        assertEquals(0, repository.persistCompleted)

        // A cancelled run must not keep writing; a fresh run starts clean.
        composeRule.onNodeWithTag("select_audio").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("next_import_step").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { importer.createBundleCalls == 2 }
        composeRule.waitForIdle()
        // A fresh run starts unconfirmed again, so the user must confirm once more.
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("confirm_language").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("save_track_to_library").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { repository.persistCompleted == 1 }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("import_state_success").assertExists()
        assertEquals(1, repository.items.size)
    }

    @Test
    fun reselectAfterFailureClearsAudioWarningAndEveryDraft() {
        val repository = ScriptedRepository()
        val importer = CountingTrackImporter()
        val lrc = CountingLrcEnvironment(MALFORMED_LRC)
        // The second audio picker result is null: the user backs out of SAF.
        // No stale audio warning or draft may survive that restart.
        setScreen(
            ArrayDeque(listOf(audioSelection(flags = READ_ONLY_GRANT), null)),
            repository,
            importer,
            lrc,
            audioEnvironment = NotPersistableEnvironment,
        )

        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("仅本次会话可读", substring = true).assertExists()
        composeRule.onNodeWithTag("next_import_step").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { lrc.readCalls == 1 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_state_failure").assertExists()

        composeRule.onNodeWithTag("reselect_files_after_failure").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("import_state_waiting").assertExists()
        composeRule.onNodeWithTag("audio_import_hint").assertExists()
        composeRule.onNodeWithTag("audio_uri_status").assertDoesNotExist()
        composeRule.onNodeWithText("仅本次会话可读", substring = true)
            .assertDoesNotExist()
        composeRule.onNodeWithTag("lrc_parse_error").assertDoesNotExist()
        composeRule.onNodeWithTag("track_bundle_summary").assertDoesNotExist()
        composeRule.onNodeWithTag("reselect_files_after_failure").assertDoesNotExist()
        composeRule.onNodeWithTag("cancel_import").assertExists()
        assertEquals(0, repository.persistStarted)
    }

    private fun setScreen(
        audioResults: ArrayDeque<AudioSelectionResult?>,
        repository: ScriptedRepository,
        importer: CountingTrackImporter,
        lrcEnvironment: CountingLrcEnvironment,
        audioEnvironment: AudioImportEnvironment = PersistedEnvironment,
        onOpenTrack: (LibraryTrack) -> Unit = {},
    ) {
        val registry = ScriptedResultRegistry(audioResults, lrcSelection())
        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides RegistryOwner(registry),
            ) {
                MaterialTheme {
                    SongLearningScreen(
                        contentProvider = object : BaselineContentProvider {
                            override fun summary(destination: PrimaryDestination) = destination.name
                        },
                        audioImportDraftFactory = AudioImportDraftFactory(audioEnvironment),
                        lrcImportInteractor = LrcImportInteractor(lrcEnvironment),
                        trackImporter = importer,
                        trackImportRepository = repository,
                        onOpenTrack = onOpenTrack,
                    )
                }
            }
        }
    }

    private fun audioSelection(flags: Int = FULL_GRANT): AudioSelectionResult =
        AudioSelectionResult("content://fixture/audio/1", flags)

    private fun lrcSelection(): LrcSelectionResult =
        LrcSelectionResult(
            "content://fixture/lrc/1",
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )

    private class ScriptedResultRegistry(
        private val audioResults: ArrayDeque<AudioSelectionResult?>,
        private val lrcResult: LrcSelectionResult?,
    ) : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            @Suppress("UNCHECKED_CAST")
            when (contract) {
                is OpenAudioDocument ->
                    dispatchResult(requestCode, audioResults.removeFirstOrNull() as O)
                is OpenLrcDocument -> dispatchResult(requestCode, lrcResult as O)
            }
        }
    }

    private class RegistryOwner(
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ActivityResultRegistryOwner

    private class CountingLrcEnvironment(private val text: String) : LrcImportEnvironment {
        @Volatile
        var readCalls = 0

        override fun resolveDisplayName(uriString: String): String = "fixture.lrc"

        override fun readText(uriString: String): String {
            readCalls += 1
            return text
        }
    }

    private class CountingTrackImporter : TrackImporter {
        @Volatile
        var createBundleCalls = 0

        override fun createBundle(
            audioDraft: AudioImportDraft,
            lrcFileName: String?,
            lrcResult: LrcParseResult,
        ): TrackBundle {
            createBundleCalls += 1
            val rawLines = lrcResult.lines.map { it.rawLine }
            return TrackBundle(
                draftId = "fixture-bundle",
                metadata = AudioMetadata("Fixture Song", "Fixture Artist", 225_000L),
                mediaLocator = TrackMediaLocator.from(audioDraft),
                lyrics = TrackLyrics(lrcFileName, lrcResult, rawLines),
                sourceFingerprint = TrackBundleFingerprint.calculate(
                    audioDraft.uriString,
                    rawLines,
                ),
            )
        }
    }

    private class ScriptedRepository(
        private val relinkResult: TrackRelinkResult = TrackRelinkResult.TrackNotFound,
        initialItems: List<LibraryTrack> = emptyList(),
    ) : TrackImportRepository {
        private val itemsFlow = MutableStateFlow(initialItems)
        override val library: Flow<List<LibraryTrack>> = itemsFlow.asStateFlow()
        val items: List<LibraryTrack> get() = itemsFlow.value

        @Volatile
        var hangNext = false

        @Volatile
        var persistStarted = 0

        @Volatile
        var persistCompleted = 0

        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)

        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null

        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()

        override suspend fun relinkMedia(
            trackId: Long,
            draft: AudioImportDraft,
        ): TrackRelinkResult {
            relinkCalls += 1
            return relinkResult
        }

        var relinkCalls = 0
            private set

        override suspend fun persist(
            bundle: TrackBundle,
            externalUuid: String?,
            primaryLanguage: String?,
            isMixedLanguage: Boolean,
            lineLanguages: List<String?>?,
        ): TrackImportResult {
            persistStarted += 1
            if (hangNext) {
                hangNext = false
                // Simulates a write in flight: cancelling the import job ends
                // this call with CancellationException and writes no library row.
                awaitCancellation()
            }
            persistCompleted += 1
            val trackId = itemsFlow.value.size + 1L
            val uuid = externalUuid ?: "fixture-uuid-$trackId"
            itemsFlow.value = itemsFlow.value + LibraryTrack(
                trackId = trackId,
                externalUuid = uuid,
                title = bundle.title,
                artist = bundle.artist,
                durationMs = bundle.durationMs,
                primaryLanguage = null,
                sourceFingerprint = bundle.sourceFingerprint,
                mediaHealthState = MediaHealthState.HEALTHY.storageKey,
            )
            return TrackImportResult.Saved(trackId, uuid)
        }
    }

    private fun existingTrack(trackId: Long) = LibraryTrack(
        trackId = trackId,
        externalUuid = "existing-$trackId",
        title = "Existing song",
        artist = "Existing artist",
        durationMs = 180_000L,
        primaryLanguage = "en",
        sourceFingerprint = "existing-fingerprint-$trackId",
        mediaHealthState = MediaHealthState.STALE_PERMISSION.storageKey,
    )

    private object PersistedEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "fixture.flac"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String): Boolean = true
    }

    private class RecoverablePermissionEnvironment : AudioImportEnvironment {
        private var persistCalls = 0

        override fun resolveDisplayName(uriString: String): String = "fixture.flac"
        override fun persistReadPermission(uriString: String) {
            persistCalls += 1
            if (persistCalls == 1) {
                throw SecurityException(
                    "No persistable permission grants found for UID 10148 and Uri content://fixture/audio/1",
                )
            }
        }
        override fun hasPersistedReadPermission(uriString: String): Boolean = persistCalls > 1
    }

    private object NotPersistableEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String): String = "loose.flac"
        override fun persistReadPermission(uriString: String) =
            throw SecurityException("权限不可持久保存")
        override fun hasPersistedReadPermission(uriString: String): Boolean = false
    }

    private object TextFileAudioEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "notes.txt"
        override fun resolveMimeType(uriString: String) = "text/plain"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String) = true
    }

    private companion object {
        const val VALID_LRC = "[00:03.00]Hello\n[00:05.00]World\n"
        const val MALFORMED_LRC = "[00:xy]Bad bracket\n"
        val READ_ONLY_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val FULL_GRANT =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
    }
}
