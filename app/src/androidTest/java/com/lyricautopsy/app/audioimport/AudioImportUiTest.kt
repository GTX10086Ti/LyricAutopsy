package com.lyricautopsy.app.audioimport

import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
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
import com.lyricautopsy.app.trackbundle.AudioMetadata
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.trackbundle.TrackLyrics
import com.lyricautopsy.app.trackbundle.TrackMediaLocator
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioImportUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun nextStepIsDisabledBeforeAudioSelection() {
        setDraft(null)

        composeRule.onNodeWithTag("select_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_import_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsNotEnabled()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsNotDisplayed()
    }

    @Test
    fun persistedDraftShowsFileNameUriStateCancelAndEnablesNextStep() {
        setDraft(
            AudioImportDraft(
                uriString = "content://provider/audio/42",
                fileName = "Midnight Static.flac",
                permissionState = AudioUriPermissionState.Persisted,
            ),
        )

        composeRule.onNodeWithTag("audio_file_name").assertIsDisplayed()
        composeRule.onNodeWithText("Midnight Static.flac", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("audio_uri_status").assertIsDisplayed()
        composeRule.onNodeWithText("读取权限已持久保存", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsEnabled()
    }

    @Test
    fun notPersistableDraftExposesStatusAndKeepsNextStepAvailable() {
        setDraft(
            AudioImportDraft(
                uriString = "content://provider/audio/43",
                fileName = "Paper Satellites.mp3",
                permissionState = AudioUriPermissionState.NotPersistable,
            ),
        )

        composeRule.onNodeWithText("此来源不支持持久保存读取权限，仅本次会话可读", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsEnabled()
    }

    @Test
    fun errorDraftExposesMessageAndDisablesNextStep() {
        setDraft(
            AudioImportDraft(
                uriString = "content://provider/audio/44",
                fileName = "broken.mp3",
                permissionState = AudioUriPermissionState.Error("无法持久保存读取权限：系统拒绝"),
            ),
        )

        composeRule.onNodeWithText("无法持久保存读取权限：系统拒绝", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsNotEnabled()
    }

    @Test
    fun cancelActionClearsTheDraft() {
        var cancelled = false
        composeRule.setContent {
            MaterialTheme {
                AudioImportDraftSection(
                    draft = AudioImportDraft(
                        uriString = "content://provider/audio/45",
                        fileName = "rain.flac",
                        permissionState = AudioUriPermissionState.Persisted,
                    ),
                    onSelectAudio = {},
                    onCancel = { cancelled = true },
                    onNext = {},
                )
            }
        }

        composeRule.onNodeWithTag("cancel_audio_selection").performClick()
        assertTrue(cancelled)
    }

    @Test
    fun rejectedRelinkShowsFailureReasonInsteadOfSuccessMessage() {
        val reason = "所选音频无法持久保存读取权限，仅本次会话可读。"
        val repository = RelinkFakeRepository(
            relinkResult = TrackRelinkResult.Rejected(
                trackId = 2L,
                healthState = MediaHealthState.NOT_PERSISTABLE,
                reason = reason,
            ),
        )
        val selection = AudioSelectionResult(
            uriString = "content://provider/audio/unusable",
            intentFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
        val registry = AudioSelectionResultRegistry(selection)
        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides FakeActivityResultRegistryOwner(registry),
            ) {
                MaterialTheme {
                    SongLearningScreen(
                        contentProvider = object : BaselineContentProvider {
                            override fun summary(destination: PrimaryDestination) =
                                destination.name
                        },
                        audioImportDraftFactory = AudioImportDraftFactory(RejectedPermissionEnvironment),
                        lrcImportInteractor = LrcImportInteractor(NoopLrcImportEnvironment),
                        trackImporter = NoopTrackImporter,
                        trackImportRepository = repository,
                    )
                }
            }
        }

        composeRule.onNodeWithTag("relink_audio_2")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.relinkCalls == 1 }

        assertEquals(1, repository.relinkCalls)
        assertEquals(AudioUriPermissionState.NotPersistable, repository.lastDraft?.permissionState)
        composeRule.onNodeWithText(
            "导入失败（阶段：写入曲库）：$reason",
            substring = true,
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("已重新关联音频；歌词与学习数据保持不变。")
            .assertIsNotDisplayed()
    }

    private fun setDraft(draft: AudioImportDraft?) {
        composeRule.setContent {
            MaterialTheme {
                AudioImportDraftSection(
                    draft = draft,
                    onSelectAudio = {},
                    onCancel = {},
                    onNext = {},
                )
            }
        }
    }

    private class AudioSelectionResultRegistry(
        private val selection: AudioSelectionResult,
    ) : ActivityResultRegistry() {
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            if (contract is OpenAudioDocument) {
                @Suppress("UNCHECKED_CAST")
                dispatchResult(requestCode, selection as O)
            }
        }
    }

    private class FakeActivityResultRegistryOwner(
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ActivityResultRegistryOwner

    private object RejectedPermissionEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unusable.flac"
        override fun persistReadPermission(uriString: String) = throw SecurityException("权限不可持久保存")
        override fun hasPersistedReadPermission(uriString: String) = false
    }

    private object NoopLrcImportEnvironment : LrcImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused.lrc"
        override fun readText(uriString: String) = ""
    }

    private object NoopTrackImporter : TrackImporter {
        override fun createBundle(
            audioDraft: AudioImportDraft,
            lrcFileName: String?,
            lrcResult: LrcParseResult,
        ) = TrackBundle(
            draftId = "draft-unused",
            metadata = AudioMetadata("unused", "unused", 1_000L),
            mediaLocator = TrackMediaLocator.from(audioDraft),
            lyrics = TrackLyrics(
                fileName = lrcFileName,
                parseResult = lrcResult,
                rawLines = lrcResult.lines.map { it.rawLine },
            ),
            sourceFingerprint = "unused-fingerprint",
        )
    }

    private class RelinkFakeRepository(
        private val relinkResult: TrackRelinkResult,
    ) : TrackImportRepository {
        private val items = MutableStateFlow(
            listOf(
                LibraryTrack(
                    trackId = 2L,
                    externalUuid = "external-2",
                    title = "Unhealthy Track",
                    artist = "Unknown",
                    durationMs = 180_000L,
                    primaryLanguage = null,
                    sourceFingerprint = "fingerprint-2",
                    mediaHealthState = MediaHealthState.STALE_PERMISSION.storageKey,
                ),
            ),
        )
        override val library: Flow<List<LibraryTrack>> = items.asStateFlow()
        var relinkCalls = 0
            private set
        var lastDraft: AudioImportDraft? = null
            private set

        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)

        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null

        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()

        override suspend fun relinkMedia(
            trackId: Long,
            draft: AudioImportDraft,
        ): TrackRelinkResult {
            relinkCalls += 1
            lastDraft = draft
            return relinkResult
        }

        override suspend fun persist(
            bundle: TrackBundle,
            externalUuid: String?,
            primaryLanguage: String?,
            isMixedLanguage: Boolean,
            lineLanguages: List<String?>?,
        ): TrackImportResult = error("persist is not used in relink test")
    }
}
