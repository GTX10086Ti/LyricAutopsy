package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioUriPermissionState
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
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
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TrackLibraryUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun libraryRowOverflowLinksToLyricManagementWithoutVersionLabels() {
        var opened: LibraryTrack? = null
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(libraryTrack(6L, MediaHealthState.HEALTHY)),
                    onOpenLyricManagement = { opened = it },
                )
            }
        }

        // Rows stay free of version labels, counts, 当前 or direct switching.
        composeRule.onAllNodesWithText("版本", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("歌词管理", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("当前", substring = true).assertCountEquals(0)
        composeRule.onNodeWithContentDescription("歌曲更多操作").assertIsDisplayed()

        composeRule.onNodeWithTag("library_overflow_6").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("歌词管理").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("library_menu_lyric_management_6")
            .assertIsDisplayed()
            .assertTextEquals("歌词管理")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(6L, opened?.trackId)
        assertEquals("Midnight Static", opened?.title)
        composeRule.onNodeWithTag("library_menu_lyric_management_6").assertDoesNotExist()
        composeRule.onAllNodesWithText("版本", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("当前", substring = true).assertCountEquals(0)
    }

    @Test
    fun legacyTitleUsesResolvedAudioDisplayName() {
        val legacyTrack = LibraryTrack(
            trackId = 27L,
            externalUuid = "external-27",
            title = null,
            artist = null,
            durationMs = 80_000L,
            primaryLanguage = "en",
            sourceFingerprint = "fingerprint-27",
        ).copy(title = "Harbor Lights")
        composeRule.setContent {
            MaterialTheme { TrackLibrarySection(items = listOf(legacyTrack)) }
        }

        composeRule.onNodeWithText("Harbor Lights").assertIsDisplayed()
        composeRule.onNodeWithText("歌手：未知歌手").assertIsDisplayed()
    }

    @Test
    fun libraryShowsTitleArtistDurationAndExplicitUnknownLanguage() {
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(
                        LibraryTrack(
                            trackId = 1L,
                            externalUuid = "external-1",
                            title = "Midnight Static",
                            artist = "Paper Satellites",
                            durationMs = 225_000L,
                            primaryLanguage = null,
                            sourceFingerprint = "fingerprint-1",
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithTag("track_library_section").assertIsDisplayed()
        composeRule.onNodeWithText("Midnight Static").assertIsDisplayed()
        composeRule.onNodeWithText("歌手：Paper Satellites").assertIsDisplayed()
        composeRule.onNodeWithText("时长：3:45").assertIsDisplayed()
        composeRule.onNodeWithText("语言：未知（待检测）").assertIsDisplayed()
        composeRule.onNodeWithText("external-1").assertDoesNotExist()
        composeRule.onNodeWithText("fingerprint-1").assertDoesNotExist()
        composeRule.onNodeWithTag("library_media_health_1").assertDoesNotExist()
    }

    @Test
    fun libraryShowsMediaHealthAndRelinkActionForUnhealthyTrack() {
        var relinkedTrackId: Long? = null
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(
                        libraryTrack(1L, MediaHealthState.HEALTHY),
                        libraryTrack(2L, MediaHealthState.STALE_PERMISSION),
                    ),
                    onRelinkTrack = { relinkedTrackId = it },
                )
            }
        }

        composeRule.onNodeWithTag("library_media_unavailable_1").assertDoesNotExist()
        composeRule.onNodeWithTag("relink_audio_1").assertIsNotDisplayed()
        composeRule.onNodeWithTag("library_media_unavailable_2")
            .assertIsDisplayed()
            .assertTextEquals("音频不可用")
        composeRule.onNodeWithTag("relink_audio_2").assertIsDisplayed().performClick()

        assertEquals(2L, relinkedTrackId)
    }

    @Test
    fun libraryShowsTemporaryWarningWithoutOfferingRelinkAndKeepsTheRowPlayable() {
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(
                        libraryTrack(3L, MediaHealthState.NOT_PERSISTABLE).copy(
                            mediaPermissionState = "NOT_PERSISTABLE",
                        ),
                        libraryTrack(5L, MediaHealthState.HEALTHY).copy(
                            mediaPermissionState = "APP_PRIVATE",
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithTag("library_media_temporary_3")
            .assertIsDisplayed()
            .assertTextEquals("仅临时可读，失效后可重新关联")
        composeRule.onNodeWithTag("library_media_unavailable_3").assertDoesNotExist()
        composeRule.onNodeWithTag("relink_audio_3").assertDoesNotExist()
        composeRule.onNodeWithTag("open_track_3").assertIsDisplayed()
        composeRule.onNodeWithTag("library_media_unavailable_5").assertDoesNotExist()
        composeRule.onNodeWithTag("library_media_temporary_5").assertDoesNotExist()
    }

    @Test
    fun libraryCardOpensPerLineDetailWithTheWholeRow() {
        var opened: LibraryTrack? = null
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(libraryTrack(4L, MediaHealthState.HEALTHY)),
                    onOpenTrack = { opened = it },
                )
            }
        }

        composeRule.onNodeWithTag("open_track_4").assertIsDisplayed().performClick()

        // The detail header needs title/artist/duration, not just the row id.
        assertEquals(4L, opened?.trackId)
        assertEquals("Midnight Static", opened?.title)
        assertEquals("Paper Satellites", opened?.artist)
        assertEquals(225_000L, opened?.durationMs)
    }

    @Test
    fun libraryDistinguishesInitialLoadingFromAnEmptyLibrary() {
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(items = emptyList(), isLoading = true)
            }
        }

        composeRule.onNodeWithTag("track_library_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("track_library_empty").assertDoesNotExist()
    }

    @Test
    fun unavailableLegacySongUsesApprovedFallbackLabelsWithoutShowingLocator() {
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(
                        LibraryTrack(
                            trackId = 19L,
                            externalUuid = "private-id",
                            title = null,
                            artist = " ",
                            durationMs = 125_000L,
                            primaryLanguage = "en",
                            sourceFingerprint = "private-fingerprint",
                            mediaHealthState = MediaHealthState.STALE_PERMISSION.storageKey,
                        ),
                    ),
                )
            }
        }

        composeRule.onNodeWithText("未命名歌曲").assertIsDisplayed()
        composeRule.onNodeWithText("歌手：未知歌手").assertIsDisplayed()
        composeRule.onNodeWithText("private-id").assertDoesNotExist()
        composeRule.onNodeWithText("private-fingerprint").assertDoesNotExist()
        composeRule.onNodeWithTag("relink_audio_19").assertIsDisplayed()
    }

    @Test
    fun savedBundleAppearsInLibrary() {
        val repository = FakeTrackImportRepository()
        setPersistenceContent(repository)

        composeRule.onNodeWithTag("save_track_to_library").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.persistCount == 1 }

        composeRule.onNodeWithTag("import_success_confirmation").assertIsDisplayed()
        composeRule.onNodeWithTag("track_import_status").assertIsNotDisplayed()
        composeRule.onNodeWithTag("open_saved_track").assertIsEnabled()
        composeRule.onNodeWithTag("track_library_section").assertDoesNotExist()
        composeRule.onNodeWithTag("import_another_song").performClick()
        composeRule.onNodeWithTag("library_track_1").assertIsDisplayed()
        composeRule.onNodeWithText("Midnight Static").assertIsDisplayed()
        composeRule.onNodeWithText("歌手：Paper Satellites").assertIsDisplayed()
        composeRule.onNodeWithText("时长：3:45").assertIsDisplayed()
        composeRule.onNodeWithText("语言：未知（待检测）").assertIsDisplayed()
        assertEquals(1, repository.itemCount)
    }

    @Test
    fun duplicateSaveIsExplicitAndDoesNotAddAnotherCard() {
        val repository = FakeTrackImportRepository()
        repository.duplicateNext = true
        repository.seedExistingTrack(libraryTrack(1L, MediaHealthState.HEALTHY))
        setPersistenceContent(repository)

        composeRule.onNodeWithTag("save_track_to_library").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.persistCount == 1 }

        composeRule.onNodeWithText("已找到这首歌曲的本机记录。").assertIsDisplayed()
        composeRule.onNodeWithTag("track_import_status").assertIsNotDisplayed()
        composeRule.onNodeWithTag("open_saved_track").assertIsEnabled()
        composeRule.onNodeWithTag("import_another_song").performClick()
        composeRule.onNodeWithTag("library_track_1").assertIsDisplayed()
        assertEquals(1, repository.itemCount)
        composeRule.onNodeWithTag("library_track_2").assertDoesNotExist()
    }

    @Test
    fun saveIsBlockedWhileAudioOrLyricsAreChanging() {
        val repository = FakeTrackImportRepository()
        val state = mutableStateOf<ImportState>(ImportState.Waiting)
        composeRule.setContent {
            MaterialTheme {
                TrackImportPersistenceSection(
                    bundle = sampleBundle(),
                    repository = repository,
                    importState = state.value,
                    onImportStateChange = { state.value = it },
                    onReselectFiles = {},
                    languageGate = com.lyricautopsy.app.language.LanguageGate(
                        com.lyricautopsy.app.model.SupportedLanguage.ENGLISH,
                        isMixedLanguage = false,
                        confirmed = true,
                    ),
                )
            }
        }

        listOf(ImportState.ValidatingAudio, ImportState.Parsing, ImportState.Writing).forEach { busy ->
            state.value = busy
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("save_track_to_library").assertIsNotEnabled().performClick()
        }
        assertEquals(0, repository.persistCount)
    }

    @Test
    fun writeFailureShowsStageAndReselectActionRecovers() {
        var reselectCalls = 0
        val repository = FakeTrackImportRepository().apply {
            failNext = RuntimeException("模拟写库失败")
        }
        setPersistenceContent(repository, onReselectFiles = { reselectCalls += 1 })

        composeRule.onNodeWithTag("save_track_to_library").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.persistCount == 1 }

        composeRule.onNodeWithTag("track_import_status").assertIsDisplayed()
        composeRule.onNodeWithText("导入失败（阶段：写入曲库）：模拟写库失败").assertIsDisplayed()
        composeRule.onNodeWithTag("reselect_files_after_failure").assertIsDisplayed().performClick()

        assertEquals(1, reselectCalls)
        composeRule.onNodeWithTag("reselect_files_after_failure").assertIsNotDisplayed()
        composeRule.onNodeWithTag("track_import_status").assertIsNotDisplayed()
        composeRule.onNodeWithTag("save_track_to_library").assertIsNotEnabled()
    }

    @Test
    fun recompositionDoesNotRefreshMediaHealthAgain() {
        val repository = FakeTrackImportRepository()
        composeRule.setContent {
            var tick by remember { mutableIntStateOf(0) }
            val bundle = remember { sampleBundle() }
            val importState = remember { mutableStateOf<ImportState>(ImportState.Waiting) }
            MaterialTheme {
                Column {
                    // Any state change re-runs this content lambda; the health
                    // refresh must not ride along with it.
                    Button(
                        onClick = { tick += 1 },
                        modifier = Modifier.testTag("force_recompose"),
                    ) {
                        Text("recompose")
                    }
                    // Reading the tick here is what recomposes the section below.
                    Text("tick $tick", modifier = Modifier.testTag("recompose_marker"))
                    TrackImportPersistenceSection(
                        bundle = bundle,
                        repository = repository,
                        importState = importState.value,
                        onImportStateChange = { importState.value = it },
                        onReselectFiles = {},
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) { repository.refreshCalls == 1 }

        repeat(2) {
            composeRule.onNodeWithTag("force_recompose").performClick()
            composeRule.waitForIdle()
        }

        assertEquals(1, repository.refreshCalls)
    }

    private fun setPersistenceContent(
        repository: FakeTrackImportRepository,
        onReselectFiles: () -> Unit = {},
    ) {
        composeRule.setContent {
            val bundleState = remember { mutableStateOf<TrackBundle?>(sampleBundle()) }
            val importState = remember { mutableStateOf<ImportState>(ImportState.Waiting) }
            MaterialTheme {
                TrackImportPersistenceSection(
                    bundle = bundleState.value,
                    repository = repository,
                    importState = importState.value,
                    onImportStateChange = { importState.value = it },
                    onReselectFiles = {
                        bundleState.value = null
                        onReselectFiles()
                    },
                )
            }
        }
    }

    private fun libraryTrack(
        trackId: Long,
        healthState: MediaHealthState,
    ) = LibraryTrack(
        trackId = trackId,
        externalUuid = "external-$trackId",
        title = "Midnight Static",
        artist = "Paper Satellites",
        durationMs = 225_000L,
        primaryLanguage = null,
        sourceFingerprint = "fingerprint-$trackId",
        mediaHealthState = healthState.storageKey,
    )

    private fun sampleBundle(): TrackBundle {
        val draft = AudioImportDraft(
            uriString = "content://provider/audio/17",
            fileName = "Midnight Static.flac",
            permissionState = AudioUriPermissionState.Persisted,
        )
        val parseResult = LrcParseResult(
            lines = listOf(
                ParsedLyricLine(3_000L, "Hello", "[00:03.00]Hello", 1),
                ParsedLyricLine(5_000L, "World", "[00:05.00]World", 2),
            ),
        )
        val rawLines = parseResult.lines.map { it.rawLine }
        return TrackBundle(
            draftId = "draft-1",
            metadata = AudioMetadata("Midnight Static", "Paper Satellites", 225_000L),
            mediaLocator = TrackMediaLocator.from(draft),
            lyrics = TrackLyrics("Midnight Static.lrc", parseResult, rawLines),
            sourceFingerprint = TrackBundleFingerprint.calculate(draft.uriString, rawLines),
        )
    }

    private class FakeTrackImportRepository : TrackImportRepository {
        private val items = MutableStateFlow<List<LibraryTrack>>(emptyList())
        val itemCount: Int get() = items.value.size

        fun seedExistingTrack(track: LibraryTrack) {
            items.value = listOf(track)
        }
        override val library: Flow<List<LibraryTrack>> = items.asStateFlow()
        var persistCount = 0
            private set
        var duplicateNext = false
        var failNext: RuntimeException? = null
        var relinkCount = 0
            private set
        var refreshCalls = 0
            private set
        var lastPrimaryLanguage: String? = null
            private set
        var lastIsMixedLanguage: Boolean = false
            private set
        var lastLineLanguages: List<String?>? = null
            private set

        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)

        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null

        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> {
            refreshCalls += 1
            return emptyList()
        }

        override suspend fun relinkMedia(
            trackId: Long,
            draft: AudioImportDraft,
        ): TrackRelinkResult {
            relinkCount += 1
            items.value = items.value.map { item ->
                if (item.trackId == trackId) {
                    item.copy(mediaHealthState = MediaHealthState.HEALTHY.storageKey)
                } else {
                    item
                }
            }
            return TrackRelinkResult.Success(trackId, MediaHealthState.HEALTHY)
        }

        override suspend fun persist(
            bundle: TrackBundle,
            externalUuid: String?,
            primaryLanguage: String?,
            isMixedLanguage: Boolean,
            lineLanguages: List<String?>?,
        ): TrackImportResult {
            persistCount += 1
            lastPrimaryLanguage = primaryLanguage
            lastIsMixedLanguage = isMixedLanguage
            lastLineLanguages = lineLanguages
            failNext?.let { throw it }
            if (duplicateNext) {
                return TrackImportResult.Duplicate(
                    trackId = 1L,
                    externalUuid = externalUuid ?: "existing-uuid",
                    reason = DuplicateReason.SOURCE_FINGERPRINT,
                )
            }
            val stableUuid = externalUuid ?: UUID.randomUUID().toString()
            val trackId = items.value.size + 1L
            items.value = items.value + LibraryTrack(
                trackId = trackId,
                externalUuid = stableUuid,
                title = bundle.title,
                artist = bundle.artist,
                durationMs = bundle.durationMs,
                primaryLanguage = null,
                sourceFingerprint = bundle.sourceFingerprint,
            )
            return TrackImportResult.Saved(trackId = trackId, externalUuid = stableUuid)
        }
    }
}
