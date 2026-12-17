package com.lyricautopsy.app.library

import android.content.Context
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.LyricAutopsyApp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.AndroidAudioImportEnvironment
import com.lyricautopsy.app.audioimport.ControlledResultRegistry
import com.lyricautopsy.app.audioimport.FakeLrcEnvironment
import com.lyricautopsy.app.audioimport.READ_ONLY_GRANT
import com.lyricautopsy.app.audioimport.RegistryOwner
import com.lyricautopsy.app.audioimport.lrcSelection
import com.lyricautopsy.app.audioimport.waitForTag
import com.lyricautopsy.app.audioimport.waitUntilGone
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_TAB
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.grammar.RoomGrammarPackStateSource
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.library.LyricVersionSwitchOutcome
import com.lyricautopsy.app.lyricimport.InMemoryLyricImportPreferencesStore
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LyricImportPreferences
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 20 · S4.07, S4.09–10, S2.07, S2.12–13, S6.05–06 · Stories 31–32, 35,
 * 38, 52 · Database §§4–7, 8.
 *
 * Real app shell over an in-memory Room v14 database: Song details → ⋮ →
 * 歌词管理 → 导入歌词 with an unavailable recording. The lyrics-only flow skips
 * audio, reuses the remembered rule and language confirmation, saves and
 * activates a new version while the same player keeps its Song and playhead,
 * the Song identity, recording row and predecessor stay intact, and
 * version-specific extraction runs only after commit. An injected activation
 * failure changes nothing and the same request can be retried.
 */
@RunWith(AndroidJUnit4::class)
class LyricVersionAddShellDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var playback: ShellPlayback
    private lateinit var extraction: RecordingExtraction
    private lateinit var registry: ControlledResultRegistry
    private lateinit var ruleStore: InMemoryLyricImportPreferencesStore
    private lateinit var routeStore: InMemoryImportRoutePreferencesStore
    private var songId = 0L
    private val external = "ticket20-shell-${UUID.randomUUID()}"
    private val addedSource = "[00:01.00]New original\t新译文\n[00:03.00]Second line\n"
    private val media = MediaSourceEntity(
        trackId = 0L,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = "content://fixture/unavailable-recording.flac",
        healthState = MediaHealthState.ERROR.storageKey,
        permissionState = "ERROR",
        permissionDetail = "录音不可用，请重新关联",
        createdAt = 1_700_000_000_000L,
        recordingRevision = 7,
    )

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        playback = ShellPlayback()
        extraction = RecordingExtraction()
        registry = ControlledResultRegistry()
        ruleStore = InMemoryLyricImportPreferencesStore(
            LyricImportPreferences(splitRule = LYRIC_SPLIT_RULE_TAB),
        )
        routeStore = InMemoryImportRoutePreferencesStore()
        songId = seed()
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    private fun seed(): Long = runBlocking {
        val id = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = external,
                title = "Shell Song",
                artist = "Fixture Artist",
                durationMs = 40_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "ticket20-shell-fp",
                createdAt = 1_700_000_000_000L,
            ),
        )
        database.trackDao().insertLyricLinesForVersion(
            id,
            external,
            listOf(
                LyricLineEntity(
                    trackId = 0L,
                    versionUuid = "",
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = 3_000L,
                    rawLineNumber = 1,
                    rawText = "[00:01.00]Old line",
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.RAW.storageKey,
                    normalizedText = "Old line",
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        database.trackDao().insertMediaSource(media.copy(trackId = id))
        id
    }

    private fun renderApp() {
        val lifecycleOwner = object : LifecycleOwner {
            val lifecycleRegistry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = lifecycleRegistry
        }
        composeRule.runOnUiThread {
            lifecycleOwner.lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
        val lrcEnvironment = FakeLrcEnvironment(
            textByUri = { uri -> if (uri.endsWith("/added")) addedSource else "[00:01.00]Unused\n" },
            nameByUri = { uri -> if (uri.endsWith("/added")) "新增版.lrc" else "unused.lrc" },
        )
        val grammarPackDao = database.grammarPackDao()
        val grammarStateSource: GrammarPackStateSource =
            RoomGrammarPackStateSource(grammarPackDao, database.trackDao())
        val versionSource = RoomLyricVersionManagementSource(
            database.lyricVersionDao(),
            database.trackLyricStateDao(),
            database,
        )
        val repository = object : TrackImportRepository {
            override val library: Flow<List<LibraryTrack>> =
                database.trackDao().observeLibrary()
            override suspend fun persist(
                bundle: TrackBundle,
                externalUuid: String?,
                primaryLanguage: String?,
                isMixedLanguage: Boolean,
                lineLanguages: List<String?>?,
            ) = error("unused")
            override fun observeMediaHealth(trackId: Long) = flowOf(null)
            override suspend fun refreshMediaHealth(trackId: Long) = null
            override suspend fun refreshLibraryMediaHealth() = emptyList<MediaHealthSnapshot>()
            override suspend fun relinkMedia(trackId: Long, draft: AudioImportDraft) =
                TrackRelinkResult.TrackNotFound
        }
        val noopImporter = object : TrackImporter {
            override fun createBundle(
                audioDraft: AudioImportDraft,
                lrcFileName: String?,
                lrcResult: com.lyricautopsy.app.lyricimport.LrcParseResult,
            ) = error("unused")
        }
        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides RegistryOwner(registry),
                LocalLifecycleOwner provides lifecycleOwner,
            ) {
                MaterialTheme {
                    LyricAutopsyApp(
                        contentProvider = object : BaselineContentProvider {
                            override fun summary(destination: PrimaryDestination) = destination.name
                        },
                        audioImportDraftFactory = AudioImportDraftFactory(
                            AndroidAudioImportEnvironment(context),
                        ),
                        lrcImportInteractor = LrcImportInteractor(lrcEnvironment),
                        trackImporter = noopImporter,
                        trackImportRepository = repository,
                        lyricLineDataSource = database.trackDao(),
                        trackMediaSourceDataSource = database.trackDao(),
                        playbackController = playback,
                        lexemeDataSource = database.lexemeDao(),
                        lexemeExtractionService = extraction,
                        userContentRepository = UserContentRepositoryImpl(
                            database.userContentDao(),
                            database.lexemeDao(),
                        ),
                        trackLibraryDataSource = database.trackDao(),
                        grammarPackDao = grammarPackDao,
                        grammarPackStateSource = grammarStateSource,
                        userContentDao = database.userContentDao(),
                        practiceClipDao = database.practiceClipDao(),
                        importRoutePreferencesStore = routeStore,
                        lyricImportPreferencesStore = ruleStore,
                        trackLyricStateDao = database.trackLyricStateDao(),
                        database = database,
                        lyricVersionManagementSource = versionSource,
                    )
                }
            }
        }
    }

    private fun openSongDetailsAndManagement() {
        composeRule.waitForTag("open_track_$songId", timeout = 15_000L)
        composeRule.onAllNodesWithText("原有歌词", substring = true).assertCountEquals(0)
        composeRule.onNodeWithTag("open_track_$songId").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            composeRule.onAllNodesWithText("Old line", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnUiThread { playback.startMain(songId, 6_000L) }
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.waitForTag("menu_lyric_management", timeout = 10_000L)
        composeRule.onNodeWithTag("menu_lyric_management").performClick()
        composeRule.waitForTag("lyric_version_row_$external", timeout = 10_000L)
        composeRule.onNodeWithTag("lyric_management_title").assertTextEquals("歌词管理")
    }

    private fun openAddFlowAndPick() {
        composeRule.onNodeWithTag("add_lyrics_version").performClick()
        composeRule.waitForTag("add_lyrics_flow")
        composeRule.onNodeWithTag("add_lyrics_heading").assertTextEquals("为 Shell Song 添加歌词")
        composeRule.onAllNodesWithText("选择音频", substring = true).assertCountEquals(0)
        registry.lrcResults.addLast(lrcSelection("content://fixture/lrc/added", READ_ONLY_GRANT))
        composeRule.onNodeWithTag("select_lrc_lyrics").performClick()
        composeRule.waitForTag("check_lrc_name", timeout = 10_000L)
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag("lrc_preview_summary").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("check_lrc_name").assertTextEquals("新增版.lrc")
        composeRule.onNodeWithTag("split_rule_value").assertTextEquals("制表符")
        composeRule.onNodeWithTag("lrc_preview_summary").assertTextEquals("2 句 · 1 句有译文")
        composeRule.onNodeWithTag("confirm_language").assertTextContains("确认语言 · 英语", substring = true)
        composeRule.onNodeWithTag("confirm_language").performClick()
        composeRule.waitForTag("save_add_version")
        composeRule.onNodeWithTag("save_add_version").assertTextEquals("保存并启用")
    }

    @Test
    fun addFromManagementKeepsPlaybackSongRecordingAndTriggersExtractionOnlyAfterCommit() =
        runBlocking {
            val trackBefore = database.trackDao().findByExternalUuid(external)!!
            val mediaBefore = database.trackDao().mediaSourcesForTrack(songId)
            renderApp()
            openSongDetailsAndManagement()
            // Detail-open extraction targeted only the current legacy version.
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                extraction.calls.any { it == (songId to external) }
            }
            val callsBeforeAdd = extraction.calls.toList()
            assertEquals(PlaybackState.PlayingMain(songId, 6_000L), playback.state.value)

            openAddFlowAndPick()
            assertEquals(1, database.lyricVersionDao().countForTrack(songId))
            assertEquals(external, database.trackLyricStateDao().activeVersionUuid(songId))

            // Injected failure after lines were inserted: nothing is committed,
            // the player never changes and no extraction starts for a new version.
            database.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER inject_shell_add_fail BEFORE UPDATE ON track_lyric_state " +
                    "BEGIN SELECT RAISE(ABORT, 'injected shell failure'); END",
            )
            try {
                composeRule.onNodeWithTag("save_add_version").performClick()
                composeRule.waitForTag("retry_add_version")
                composeRule.onNodeWithTag("import_error_message")
                    .assertTextContains("injected shell failure", substring = true)
                composeRule.waitUntilGone("add_lyrics_busy_progress")
                assertEquals(1, database.lyricVersionDao().countForTrack(songId))
                assertEquals(external, database.trackLyricStateDao().activeVersionUuid(songId))
                assertEquals(PlaybackState.PlayingMain(songId, 6_000L), playback.state.value)
                assertEquals(0, playback.releaseCalls)
                assertEquals(callsBeforeAdd, extraction.calls)
                assertEquals(mediaBefore, database.trackDao().mediaSourcesForTrack(songId))
                assertEquals(trackBefore, database.trackDao().findByExternalUuid(external)!!)
            } finally {
                runCatching {
                    database.openHelper.writableDatabase.execSQL("DROP TRIGGER inject_shell_add_fail")
                }
            }

            // Retry commits once: the same player keeps the same Song/playhead,
            // the recording row is untouched, and extraction now targets the new version.
            composeRule.onNodeWithTag("retry_add_version").performClick()
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                composeRule.onAllNodesWithText("已启用「新增版.lrc」", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.waitUntilGone("add_lyrics_flow")
            val newVersion = database.lyricVersionDao().versionsForTrack(songId)
                .single { it.versionUuid != external }
            composeRule.waitUntil(timeoutMillis = 10_000L) {
                extraction.calls.any { it == (songId to newVersion.versionUuid) }
            }
            assertEquals(2, database.lyricVersionDao().countForTrack(songId))
            assertEquals(newVersion.versionUuid, database.trackLyricStateDao().activeVersionUuid(songId))
            assertEquals(addedSource, database.lyricVersionSourceDao().sourceFor(newVersion.versionUuid))
            assertEquals(
                2,
                database.lexemeDao().lyricLinesForVersion(songId, newVersion.versionUuid).size,
            )
            assertEquals(1, database.lexemeDao().lyricLinesForVersion(songId, external).size)
            assertEquals(mediaBefore, database.trackDao().mediaSourcesForTrack(songId))
            val trackAfter = database.trackDao().findByExternalUuid(external)!!
            assertEquals(trackBefore, trackAfter)
            // Playback is the same main player at the same playhead, never released.
            assertEquals(0, playback.releaseCalls)
            assertEquals(PlaybackState.PlayingMain(songId, 6_000L), playback.state.value)
            assertEquals(6_000L, playback.mainPositionMs())

            // Returning to the reader keeps the same player and shows the new
            // version's lyrics while the old version stays in management.
            composeRule.onNodeWithTag("lyric_management_back").performClick()
            composeRule.waitUntil(timeoutMillis = 15_000L) {
                composeRule.onAllNodesWithText("New original", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(PlaybackState.PlayingMain(songId, 6_000L), playback.state.value)
            assertEquals(0, playback.releaseCalls)
        }

    private class RecordingExtraction : LexemeExtraction {
        val calls = mutableListOf<Pair<Long, String>>()
        override suspend fun extractTrack(
            trackId: Long,
            versionUuid: String,
        ): LexemeExtractionResult {
            calls += trackId to versionUuid
            return LexemeExtractionResult.Extracted(0, 0, 0)
        }
    }

    private class ShellPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        private var mainTrackId = 0L
        private var position = 0L
        var releaseCalls = 0

        fun startMain(trackId: Long, positionMs: Long) {
            mainTrackId = trackId
            position = positionMs
            state.value = PlaybackState.PlayingMain(trackId, positionMs)
        }

        override fun playTrack(trackId: Long, uri: String) = startMain(trackId, 0L)

        override fun pauseMain() {
            if (state.value is PlaybackState.PlayingMain) {
                state.value = PlaybackState.MainPaused(mainTrackId, position)
            }
        }

        override fun previewLine(request: PreviewRequest) = Unit

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) = Unit

        override fun stopPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun mainPositionMs(): Long = position
        override fun mainDurationMs(): Long = 40_000L
        override fun seekMain(positionMs: Long) {
            position = positionMs
            val current = state.value
            if (current is PlaybackState.PlayingMain) {
                state.value = current.copy(positionMs = positionMs)
            }
        }
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = state.value is PlaybackState.PlayingMain
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit

        override fun release() {
            releaseCalls += 1
            state.value = PlaybackState.Idle
        }
    }
}
