package com.lyricautopsy.app.audioimport

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.test.core.app.ApplicationProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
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
import com.lyricautopsy.app.library.TrackRelinkPreview
import com.lyricautopsy.app.library.RelinkImpact
import com.lyricautopsy.app.library.ReviewedImportCandidate
import com.lyricautopsy.app.library.ReviewedImportRequest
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioImportUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pickerContractsRequestAudioAndTextDocuments() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val audioIntent = OpenAudioDocument().createIntent(context, AudioImportMimeTypes.ACCEPTED.toTypedArray())
        val lyricsIntent = com.lyricautopsy.app.lyricimport.OpenLrcDocument().createIntent(context, Unit)

        assertEquals("audio/*", audioIntent.type)
        assertEquals("text/*", lyricsIntent.type)
        assertArrayEquals(
            arrayOf(
                "text/plain",
                "text/x-lrc",
                "application/x-lrc",
                "application/lrc",
                "application/octet-stream",
            ),
            lyricsIntent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )
        assertFalse("*/*" in lyricsIntent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES).orEmpty())
    }

    @Test
    fun getContentChooserContractsWrapOpenableGetContentIntents() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val audioChooser = GetContentAudioDocument().createIntent(
            context,
            AudioImportMimeTypes.ACCEPTED.toTypedArray(),
        )
        val lrcChooser = com.lyricautopsy.app.lyricimport.GetContentLrcDocument()
            .createIntent(context, Unit)

        assertEquals(Intent.ACTION_CHOOSER, audioChooser.action)
        assertEquals(Intent.ACTION_CHOOSER, lrcChooser.action)
        @Suppress("DEPRECATION")
        val audioTarget = audioChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        @Suppress("DEPRECATION")
        val lrcTarget = lrcChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_GET_CONTENT, audioTarget.action)
        assertEquals(Intent.ACTION_GET_CONTENT, lrcTarget.action)
        assertTrue(audioTarget.hasCategory(Intent.CATEGORY_OPENABLE))
        assertTrue(lrcTarget.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("audio/*", audioTarget.type)
        assertEquals("text/*", lrcTarget.type)
        assertTrue(audioTarget.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(lrcTarget.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertArrayEquals(
            AudioImportMimeTypes.ACCEPTED.toTypedArray(),
            audioTarget.getStringArrayExtra(Intent.EXTRA_MIME_TYPES),
        )
        val lrcMimes = lrcTarget.getStringArrayExtra(Intent.EXTRA_MIME_TYPES).orEmpty()
        assertTrue("text/plain" in lrcMimes)
        assertTrue("application/octet-stream" in lrcMimes)

        val returned = Intent().setData(Uri.parse("content://helper/audio/1")).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val parsedAudio = GetContentAudioDocument().parseResult(
            android.app.Activity.RESULT_OK,
            returned,
        )
        val parsedLrc = com.lyricautopsy.app.lyricimport.GetContentLrcDocument().parseResult(
            android.app.Activity.RESULT_OK,
            returned,
        )
        assertEquals("content://helper/audio/1", parsedAudio?.uriString)
        assertTrue(parsedAudio!!.intentFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("content://helper/audio/1", parsedLrc?.uriString)
        assertEquals(
            null,
            GetContentAudioDocument().parseResult(android.app.Activity.RESULT_CANCELED, returned),
        )
    }

    @Test
    fun androidAudioValidationAcceptsDecodableWavAndRejectsFakeAudioBytes() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val validFile = java.io.File.createTempFile("valid-track", ".wav", context.cacheDir)
        val invalidFile = java.io.File.createTempFile("invalid-track", ".mp3", context.cacheDir)
        try {
            validFile.writeBytes(pcmWav(durationMs = 200))
            invalidFile.writeBytes("this is not audio".toByteArray())
            val platform = AndroidAudioImportEnvironment(context)
            val environment = object : AudioImportEnvironment by platform {
                override fun resolveDisplayName(uriString: String) =
                    Uri.parse(uriString).lastPathSegment ?: "audio.wav"

                override fun resolveMimeType(uriString: String): String? = null

                override fun persistReadPermission(uriString: String) {
                    throw SecurityException("local test file is session-only")
                }

                override fun hasPersistedReadPermission(uriString: String) = false
            }
            val factory = AudioImportDraftFactory(environment)
            val readOnlyGrant = UriGrantSnapshot(hasReadPermission = true, canPersistReadPermission = false)

            val playable = factory.createDraft(Uri.fromFile(validFile).toString(), readOnlyGrant)
            val invalid = factory.createDraft(Uri.fromFile(invalidFile).toString(), readOnlyGrant)

            assertTrue(playable.canProceedToLyrics)
            assertTrue(invalid.permissionState is AudioUriPermissionState.Error)
            assertFalse(invalid.canProceedToLyrics)
        } finally {
            validFile.delete()
            invalidFile.delete()
        }
    }

    private fun pcmWav(durationMs: Int): ByteArray {
        val sampleRate = 8_000
        val samples = sampleRate * durationMs / 1_000
        val dataLength = samples
        return java.nio.ByteBuffer.allocate(44 + dataLength)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray())
            .putInt(36 + dataLength)
            .put("WAVEfmt ".toByteArray())
            .putInt(16)
            .putShort(1.toShort())
            .putShort(1.toShort())
            .putInt(sampleRate)
            .putInt(sampleRate)
            .putShort(1.toShort())
            .putShort(8.toShort())
            .put("data".toByteArray())
            .putInt(dataLength)
            .put(ByteArray(dataLength) { 0x80.toByte() })
            .array()
    }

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
        composeRule.onNodeWithText("可持久读取", substring = true).assertIsDisplayed()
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

        composeRule.onNodeWithText("仅本次会话可读", substring = true)
            .assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsEnabled()
    }

    @Test
    fun audioActionsAreDisabledWhileAnotherImportStepIsInFlight() {
        composeRule.setContent {
            MaterialTheme {
                AudioImportDraftSection(
                    draft = AudioImportDraft(
                        uriString = "content://provider/audio/43",
                        fileName = "Paper Satellites.mp3",
                        permissionState = AudioUriPermissionState.Persisted,
                    ),
                    onSelectAudio = {},
                    onCancel = {},
                    onNext = {},
                    interactionEnabled = false,
                )
            }
        }

        composeRule.onNodeWithTag("select_audio").assertIsNotEnabled()
        composeRule.onNodeWithTag("cancel_audio_selection").assertIsNotEnabled()
        composeRule.onNodeWithTag("next_import_step").assertIsNotEnabled()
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
        val reason = "所选文件没有可播放的音频内容，请重新选择音频文件。"
        val repository = RelinkFakeRepository(
            relinkResult = TrackRelinkResult.Rejected(
                trackId = 2L,
                healthState = MediaHealthState.ERROR,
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
                        audioImportDraftFactory = AudioImportDraftFactory(UnplayableAudioEnvironment),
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
        assertTrue(repository.lastDraft?.permissionState is AudioUriPermissionState.Error)
        composeRule.onNodeWithTag("relink_status")
            .assertIsDisplayed()
            .assertTextContains(reason, substring = true)
        composeRule.onNodeWithTag("retry_relink").assertIsDisplayed()
        composeRule.onNodeWithTag("track_import_status").assertDoesNotExist()
        composeRule.onNodeWithText("已重新关联音频；歌词与学习数据保持不变。")
            .assertIsNotDisplayed()
    }

    @Test
    fun guidedFlowEmptyStepShowsIllustrationProgressAndReachablePickerAction() {
        val registry = ControlledResultRegistry()
        val focus = mutableListOf<Boolean>()
        setGuidedScreen(composeRule, registry, onFlowFocus = { focus += it })

        composeRule.onNodeWithTag("open_import_song").assertIsDisplayed().performClick()
        composeRule.waitForTag("import_toolbar_title")
        composeRule.onNodeWithTag("import_toolbar_title").assertIsDisplayed()
        composeRule.onNodeWithTag("import_progress_rail").assertIsDisplayed()
        composeRule.onNodeWithTag("import_step_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("import_illustration_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_step_heading").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_import_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed().assertIsEnabled()
        composeRule.onNodeWithTag("picker_source_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("import_scroll_body").assertExists()
        composeRule.onNodeWithTag("track_library_section").assertDoesNotExist()
        composeRule.onNodeWithTag("language_pack_section").assertDoesNotExist()
        composeRule.onNodeWithTag("import_toolbar_close").assertDoesNotExist()
        composeRule.assertMinTouchTarget("select_audio")
        composeRule.assertMinTouchTarget("import_toolbar_back")
        assertEquals(true, focus.last())
    }

    @Test
    fun guidedFlowTemporaryAudioWarningShowsDurationAndChangeAction() {
        val registry = ControlledResultRegistry()
        setGuidedScreen(
            composeRule,
            registry,
            audioEnvironment = NotPersistableEnvironment(durationMs = 200_000L),
        )
        composeRule.openGuidedImport()
        registry.audioResults.add(audioSelection(flags = READ_ONLY_GRANT))
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")

        composeRule.onNodeWithTag("audio_file_name").assertTextContains("loose.flac")
        composeRule.onNodeWithTag("audio_file_duration").assertIsDisplayed()
        composeRule.onNodeWithText("时长：3:20").assertIsDisplayed()
        composeRule.onNodeWithTag("audio_temp_warning")
            .assertIsDisplayed()
            .assertTextContains("仅临时可读，失效后可重新关联")
        composeRule.onNodeWithContentDescription("更换音频").assertIsDisplayed()
        composeRule.assertMinTouchTarget("change_audio")
        composeRule.onNodeWithTag("select_lrc_lyrics").assertIsDisplayed().assertIsEnabled()
        composeRule.assertMinTouchTarget("select_lrc_lyrics")
    }

    @Test
    fun reviewPreviewScrollsContinuouslyWhileLanguageAndPrimaryActionStayVisible() {
        val registry = ControlledResultRegistry()
        setGuidedScreen(
            composeRule,
            registry,
            lrcEnvironment = FakeLrcEnvironment(),
        )
        registry.audioResults.add(audioSelection())
        registry.lrcResults.add(lrcSelection("content://fixture/lrc/long"))
        composeRule.openGuidedImport()
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")

        composeRule.onNodeWithTag("check_lrc_name").assertTextContains("long.lrc")
        composeRule.onNodeWithTag("change_lyrics").assertIsDisplayed()
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(80)
        composeRule.onNodeWithTag("source_language_row").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()

        composeRule.onNodeWithTag("import_scroll_body").performSemanticsAction(
            SemanticsActions.ScrollBy,
        ) { action -> action(0f, 5_000f) }
        composeRule.waitForIdle()

        // The fixed footer remains visible while the preview scrolls inside the middle region.
        composeRule.onNodeWithTag("source_language_row").assertIsDisplayed()
        composeRule.onNodeWithTag("confirm_language").assertIsDisplayed()
        composeRule.onNodeWithTag("import_toolbar_title").assertIsDisplayed()
        composeRule.onNodeWithTag("lrc_preview_list").assertExists()
        composeRule.onAllNodesWithTag("lrc_preview_line").assertCountEquals(80)
    }

    @Test
    fun duplicateReviewShowsChoicesAndOpensSelectedSong() {
        verifyDuplicateChoices(exactLyrics = true)
    }

    @Test
    fun differentLyricsOfferAlignedActionsAndAllowAddingVersion() {
        verifyDuplicateChoices(exactLyrics = false)
    }

    private fun verifyDuplicateChoices(exactLyrics: Boolean) {
        val repository = FakeImportRepository(initialItems = listOf(libraryFixture(2L)))
        repository.decisionRequestNext = ReviewedImportRequest(
            token = "fixture-token",
            externalUuid = "retry-stable-song-uuid",
            sourceFingerprint = "fingerprint",
            expectedCandidates = emptyList(),
            candidates = listOf(
                ReviewedImportCandidate(2L, "existing-2", "Existing song", exactLyrics = exactLyrics),
            ),
            evidenceUncertain = false,
        )
        val registry = ControlledResultRegistry()
        var openedTrack: LibraryTrack? = null
        registry.audioResults.add(audioSelection())
        registry.lrcResults.add(lrcSelection())
        setGuidedScreen(composeRule, registry, repository = repository, onOpenTrack = { openedTrack = it })
        composeRule.openGuidedImport()
        composeRule.onNodeWithTag("select_audio").performClick()
        composeRule.waitForTag("select_lrc_lyrics")
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name")
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.onNodeWithTag("confirm_import").performClick()
        composeRule.waitForTag("duplicate_decision_dialog")

        composeRule.onNodeWithTag("duplicate_target_2").assertIsDisplayed()
        val addVersion = composeRule.onNodeWithTag("duplicate_add_version")
        if (exactLyrics) addVersion.assertIsNotEnabled() else addVersion.assertIsEnabled()
        val actions = listOf(
            "duplicate_open_existing", "duplicate_add_version", "duplicate_save_independent", "duplicate_cancel",
        ).map { composeRule.onNodeWithTag(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
        actions.zipWithNext().forEach { (above, below) ->
            assertTrue("Expected aligned duplicate actions: $actions",
                above.left == below.left && above.right == below.right && above.bottom <= below.top)
        }
        // Capture the observable decision surface as a screenshot artifact in the test result.
        val screenshot = composeRule.onNodeWithTag("duplicate_decision_dialog").captureToImage()
        assertTrue(screenshot.width > 0 && screenshot.height > 0)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        context.cacheDir.resolve("ticket23-duplicate-decision.png").outputStream().use { stream ->
            screenshot.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream)
        }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("screencap -p /sdcard/Download/ticket23-duplicate-decision.png")
            .close()

        composeRule.onNodeWithTag("duplicate_open_existing").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { openedTrack != null }
        assertEquals(2L, openedTrack?.trackId)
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

    private object UnplayableAudioEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unusable.flac"
        override fun containsAudioTrack(uriString: String) = false
        override fun persistReadPermission(uriString: String) = Unit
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

        override suspend fun previewRelink(trackId: Long, draft: AudioImportDraft): TrackRelinkPreview? =
            items.value.firstOrNull { it.trackId == trackId }?.let { track ->
                TrackRelinkPreview(
                    trackId = trackId,
                    expectedPrimary = null,
                    oldDurationMs = track.durationMs,
                    proposedDurationMs = draft.durationMs,
                    proposedLocator = draft.uriString,
                    impact = RelinkImpact(0, 0, false),
                )
            }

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
