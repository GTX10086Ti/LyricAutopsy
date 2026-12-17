package com.lyricautopsy.app.library

import android.content.Context
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.LyricAutopsyApp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.audioimport.AndroidAudioImportEnvironment
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.GrammarPackEntity
import com.lyricautopsy.app.data.GrammarPackLineEntity
import com.lyricautopsy.app.data.GrammarPackPointEntity
import com.lyricautopsy.app.data.LYRIC_SPLIT_RULE_NONE
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.grammar.GRAMMAR_PACK_SCHEMA_VERSION
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.grammar.RoomGrammarPackStateSource
import com.lyricautopsy.app.grammar.lyricsFingerprintOf
import com.lyricautopsy.app.lexicon.LexemeExtraction
import com.lyricautopsy.app.lexicon.LexemeExtractionResult
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Ticket 19 · S4.09, S3.01–06, S4.02–03 · Stories 27–28, 30, 32, 39–44, 47
 * · Database §§5–6, 8.
 *
 * Real app shell over an in-memory Room v14 database with the same Song's two
 * versions, equal line keys, distinct translations, timings, grammar packs and
 * hidden hints. The Song plays at 6 s with a practice loop and a practice
 * editor open; opening 歌词管理 from Song details leaves the reader composed and
 * the same player untouched. Tapping B stops the old loop/preview and practice,
 * repositions the highlight from the live playhead (6 s on B's own timing),
 * keeps translation visibility, and restores A → B → A without ratings or
 * cross-version Occurrences. Back returns to the reader at the same position.
 */
@RunWith(AndroidJUnit4::class)
class LyricVersionSwitchShellDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var playback: ShellPlayback
    private lateinit var extraction: RecordingExtraction
    private lateinit var fixture: ShellFixture

    private data class ShellFixture(
        val song: Long,
        val external: String,
        val versionA: String,
        val versionB: String,
        val lineAIds: List<Long>,
        val lineBIds: List<Long>,
        val lexemeAId: Long,
        val lexemeBId: Long,
    )

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        playback = ShellPlayback()
        extraction = RecordingExtraction()
        fixture = runBlocking { seedFixture() }
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
    }

    private fun line(
        order: Int,
        text: String,
        startMs: Long,
        translation: String?,
    ) = LyricLineEntity(
        trackId = 0L,
        versionUuid = "",
        lineOrder = order,
        rawStartTimeMs = startMs,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[$startMs]$text",
        startTimeMs = startMs,
        endTimeMs = startMs + 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "key-$order",
        translationText = translation,
        translationRow = if (translation != null) order else null,
    )

    private fun lexemeWrite(
        lexeme: LexemeEntity,
        lineId: Long,
        surface: String,
        start: Int,
    ) = LexemeWrite(
        lexeme = lexeme,
        occurrences = listOf(
            OccurrenceEntity(
                lexemeId = 0L,
                lyricLineId = lineId,
                language = lexeme.language,
                surface = surface,
                utf16Start = start,
                utf16End = start + surface.length,
                contextualMeaning = null,
                provenance = null,
                createdAt = 1_700_000_000_000L,
            ),
        ),
    )

    private suspend fun seedPack(
        external: String,
        versionUuid: String,
        lines: List<LyricLineEntity>,
        target: LyricLineEntity,
        label: String,
        quote: String,
        explanation: String,
        pointKey: String,
    ): Long {
        val packId = database.grammarPackDao().insertPack(
            GrammarPackEntity(
                trackExternalUuid = external,
                schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
                source = "fixture-$label",
                model = "fixture-model",
                promptVersion = "grammar-request-v3",
                explanationLanguage = "zh",
                lyricsFingerprint = lyricsFingerprintOf(lines),
                trackFingerprint = "fingerprint-$external",
                primaryLanguage = target.language,
                batchIndex = 1,
                batchTotal = 1,
                packGeneratedAt = 1_700_000_000_000L,
                importedAt = 1_700_000_100_000L,
                versionUuid = versionUuid,
            ),
        )
        val packLineId = database.grammarPackDao().insertLine(
            GrammarPackLineEntity(
                packId = packId,
                lineKey = target.lineKey,
                lineOrder = target.lineOrder,
                text = target.normalizedText,
                textHash = "hash-$label",
                language = target.language,
            ),
        )
        database.grammarPackDao().insertPoint(
            GrammarPackPointEntity(
                lineId = packLineId,
                type = "collocation",
                quote = quote,
                explanation = explanation,
                order = 1,
                pointKey = pointKey,
            ),
        )
        UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
            .setGrammarPointHidden(
                trackExternalUuid = external,
                versionUuid = versionUuid,
                lineKey = target.lineKey,
                pointKey = pointKey,
                hidden = true,
            )
        return packId
    }

    private suspend fun seedFixture(): ShellFixture {
        val stamp = System.nanoTime()
        val external = "ticket19-shell-$stamp"
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = external,
                title = "晚风",
                artist = "林悦",
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "fingerprint-$external",
                createdAt = 1_700_000_000_000L,
            ),
        )
        database.lyricVersionDao().insert(
            LyricVersionEntity(
                versionUuid = "v-a-$stamp",
                trackId = trackId,
                displayName = "原版.lrc",
                fileName = "a.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                splitRule = LYRIC_SPLIT_RULE_NONE,
                separator = null,
                contentFingerprint = null,
                createdAt = 1_000L,
            ),
        )
        database.lyricVersionDao().insert(
            LyricVersionEntity(
                versionUuid = "v-b-$stamp",
                trackId = trackId,
                displayName = "校订版.lrc",
                fileName = "b.lrc",
                primaryLanguage = "ja",
                isMixedLanguage = true,
                splitRule = LYRIC_SPLIT_RULE_NONE,
                separator = null,
                contentFingerprint = null,
                createdAt = 2_000L,
            ),
        )
        val versionA = "v-a-$stamp"
        val versionB = "v-b-$stamp"
        assertEquals(1, database.trackLyricStateDao().activate(trackId, external, versionA))
        assertEquals(1, database.trackLyricStateDao().setShowTranslations(trackId, false))
        database.trackDao().insertLyricLinesForVersion(
            trackId, versionA,
            listOf(
                line(1, "A first", 1_000L, "甲一"),
                line(2, "A second", 5_000L, "甲二"),
                line(3, "A third", 9_000L, null),
            ),
        )
        database.trackDao().insertLyricLinesForVersion(
            trackId, versionB,
            listOf(
                line(1, "B beta", 2_000L, "乙一"),
                line(2, "B second", 7_000L, "乙二"),
                line(3, "B third", 11_000L, null),
            ),
        )
        val tracks = database.trackDao()
        tracks.insertMediaSource(
            MediaSourceEntity(
                trackId = trackId,
                sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                locator = "content://ticket19/audio-$stamp",
                healthState = MediaHealthState.HEALTHY.storageKey,
                permissionState = "GRANTED",
                permissionDetail = null,
                createdAt = 0L,
                recordingRevision = 7,
            ),
        )
        val linesA = database.lexemeDao().lyricLinesForVersion(trackId, versionA)
        val linesB = database.lexemeDao().lyricLinesForVersion(trackId, versionB)
        // A's records are seeded while A is active.
        val lexemeA = LexemeEntity(
            externalUuid = "lexeme-a-$stamp",
            language = "en",
            normalizedForm = "alpha",
            displayForm = "alpha",
            partOfSpeech = "noun",
            ipa = null,
            baseMeaning = null,
            meaningSource = null,
            createdAt = 1_700_000_000_000L,
        )
        database.lexemeDao().upsertLexemesForVersion(
            trackId, versionA, listOf(lexemeWrite(lexemeA, linesA[0].lyricLineId, "first", 2)),
        )
        val storedA = requireNotNull(database.lexemeDao().findLexeme("en", "alpha"))
        seedPack(
            external, versionA, linesA, linesA[1], "A", "A second", "A说明", "pt-a",
        )
        // B's records are seeded while B is temporarily active, then A is restored.
        assertEquals(1, database.trackLyricStateDao().activate(trackId, versionA, versionB))
        val lexemeB = LexemeEntity(
            externalUuid = "lexeme-b-$stamp",
            language = "en",
            normalizedForm = "beta",
            displayForm = "beta",
            partOfSpeech = "noun",
            ipa = null,
            baseMeaning = null,
            meaningSource = null,
            createdAt = 1_700_000_000_000L,
        )
        database.lexemeDao().upsertLexemesForVersion(
            trackId, versionB, listOf(lexemeWrite(lexemeB, linesB[0].lyricLineId, "beta", 2)),
        )
        val storedB = requireNotNull(database.lexemeDao().findLexeme("en", "beta"))
        seedPack(
            external, versionB, linesB, linesB[0], "B", "beta", "B说明", "pt-b",
        )
        assertEquals(1, database.trackLyricStateDao().activate(trackId, versionB, versionA))
        return ShellFixture(
            song = trackId,
            external = external,
            versionA = versionA,
            versionB = versionB,
            lineAIds = linesA.map { it.lyricLineId },
            lineBIds = linesB.map { it.lyricLineId },
            lexemeAId = storedA.lexemeId,
            lexemeBId = storedB.lexemeId,
        )
    }

    private fun renderApp() {
        val lifecycleOwner = object : LifecycleOwner {
            val lifecycleRegistry = LifecycleRegistry(this)
            override val lifecycle: Lifecycle get() = lifecycleRegistry
        }
        composeRule.runOnUiThread {
            lifecycleOwner.lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
        val registryOwner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I : Any?, O : Any?> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) = Unit
            }
        }
        val userContentRepository = UserContentRepositoryImpl(
            database.userContentDao(), database.lexemeDao(),
        )
        val grammarPackDao = database.grammarPackDao()
        val grammarStateSource: GrammarPackStateSource =
            RoomGrammarPackStateSource(grammarPackDao, database.trackDao())
        val versionSource = RoomLyricVersionManagementSource(
            database.lyricVersionDao(), database.trackLyricStateDao(),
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
        val noopLrc = object : LrcImportEnvironment {
            override fun resolveDisplayName(uriString: String) = "unused.lrc"
            override fun readText(uriString: String) = ""
        }
        val noopImporter = object : TrackImporter {
            override fun createBundle(
                audioDraft: AudioImportDraft,
                lrcFileName: String?,
                lrcResult: com.lyricautopsy.app.lyricimport.LrcParseResult,
            ) = error("unused")
        }
        val draftFactory = AudioImportDraftFactory(AndroidAudioImportEnvironment(context))
        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides registryOwner,
                LocalLifecycleOwner provides lifecycleOwner,
            ) {
                MaterialTheme {
                    LyricAutopsyApp(
                        contentProvider = object : BaselineContentProvider {
                            override fun summary(destination: PrimaryDestination) = destination.name
                        },
                        audioImportDraftFactory = draftFactory,
                        lrcImportInteractor = LrcImportInteractor(noopLrc),
                        trackImporter = noopImporter,
                        trackImportRepository = repository,
                        lyricLineDataSource = database.trackDao(),
                        trackMediaSourceDataSource = database.trackDao(),
                        playbackController = playback,
                        lexemeDataSource = database.lexemeDao(),
                        lexemeExtractionService = extraction,
                        userContentRepository = userContentRepository,
                        trackLibraryDataSource = database.trackDao(),
                        grammarPackDao = grammarPackDao,
                        grammarPackStateSource = grammarStateSource,
                        userContentDao = database.userContentDao(),
                        practiceClipDao = database.practiceClipDao(),
                        trackLyricStateDao = database.trackLyricStateDao(),
                        database = database,
                        lyricVersionManagementSource = versionSource,
                    )
                }
            }
        }
    }

    private fun openSongAndPlayAtSixSeconds() {
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("open_track_${fixture.song}"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        // The library row carries no version label or switcher (Ticket 18 rule).
        composeRule.onAllNodesWithText("原版.lrc").assertCountEquals(0)
        composeRule.onAllNodesWithText("校订版.lrc").assertCountEquals(0)
        composeRule.onNodeWithTag("open_track_${fixture.song}").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithText("A first", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.runOnUiThread { playback.startMain(fixture.song, 6_000L) }
        // 6 s falls on A's second line (starts at 5 s): follow-playback repositions.
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            runCatching {
                composeRule.onNodeWithTag("current_lyric_text")
                    .assertTextContains("A second", substring = true)
            }.isSuccess
        }
    }

    private fun revealAFirstLineAndOpenPractice() {
        // Hidden-mode single-line reveal on A line 1.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("translation_reveal_line_1"))
        composeRule.onNodeWithTag("translation_reveal_line_1").assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("lyric_line_translation_1").assertTextEquals("甲一")
            }.isSuccess
        }
        // Open 精听 on line 2 and start its practice loop.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_2"))
        composeRule.onNodeWithTag("practice_expand_2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("practice_editor_2"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_loop"))
        composeRule.onNodeWithTag("practice_loop").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            playback.state.value is PlaybackState.Previewing
        }
        val preview = playback.state.value as PlaybackState.Previewing
        assertEquals(fixture.lineAIds[1], preview.lineId)
        assertTrue(preview.loop)
        assertEquals(PlaybackPurpose.PRACTICE, preview.purpose)
    }

    private fun openManagementFromDetail() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("menu_lyric_management"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("menu_lyric_management").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_row_${fixture.versionB}"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lyric_management_title").assertTextEquals("歌词管理")
        composeRule.onNodeWithTag("lyric_version_switch_hint")
            .assertTextEquals(LYRIC_VERSION_SWITCH_HINT)
    }

    @Test
    fun switchingVersionKeepsPlaybackPositionStopsPracticeAndRestoresBothVersions() {
        renderApp()
        openSongAndPlayAtSixSeconds()
        revealAFirstLineAndOpenPractice()

        // Opening 歌词管理 overlays the still-composed reader: the main player
        // and the live preview are untouched, and no work is released.
        val previewRequestsBefore = playback.previewRequests.size
        openManagementFromDetail()
        assertTrue(playback.state.value is PlaybackState.Previewing)
        assertEquals(0, playback.releaseCalls)
        assertEquals(previewRequestsBefore, playback.previewRequests.size)
        composeRule.onNodeWithTag("lyric_version_row_${fixture.versionA}").assertIsSelected()
        composeRule.onNodeWithTag("lyric_version_current_${fixture.versionA}")
            .assertTextEquals("当前")

        // Tap B: the guarded transaction commits, the old loop/practice stop,
        // and the same player is parked at the same 6 s playhead.
        composeRule.onNodeWithTag("lyric_version_row_${fixture.versionB}").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            runCatching {
                composeRule.onNodeWithTag("lyric_version_switch_notice")
                    .assertTextEquals("已启用「校订版.lrc」")
            }.isSuccess
        }
        assertEquals(0, playback.releaseCalls)
        assertTrue("old loop preview must be stopped", playback.stopPreviewCalls > 0)
        assertEquals(previewRequestsBefore, playback.previewRequests.size)
        assertEquals(PlaybackState.PlayingMain(fixture.song, 6_000L), playback.state.value)
        assertEquals(6_000L, playback.mainPositionMs())
        runBlocking {
            assertEquals(fixture.versionB, database.trackLyricStateDao().stateFor(fixture.song)?.activeVersionUuid)
            val track = database.trackDao().findByExternalUuid(fixture.external)!!
            assertEquals("ja", track.primaryLanguage)
            assertTrue(track.isMixedLanguage)
            assertFalse(database.trackLyricStateDao().stateFor(fixture.song)!!.showTranslations)
        }
        // Extraction after commit targets the new active version.
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            extraction.calls.contains(fixture.song to fixture.versionB)
        }
        composeRule.onNodeWithTag("lyric_version_row_${fixture.versionB}").assertIsSelected()
        composeRule.onNodeWithTag("lyric_version_row_${fixture.versionA}").assertIsNotSelected()

        // Return to the same playback position: B lyrics, B highlight from B's
        // own timing, hidden translation preference, cleared reveal and practice.
        composeRule.onNodeWithTag("lyric_management_back").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_management_screen"))
                .fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithText("B beta", substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            runCatching {
                composeRule.onNodeWithTag("current_lyric_text")
                    .assertTextContains("B beta", substring = true)
            }.isSuccess
        }
        // At 6 s B's first line (starts at 2 s, next at 7 s) is highlighted.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_1"))
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        composeRule.onAllNodesWithText("A second", substring = true).assertCountEquals(0)
        composeRule.onNodeWithTag("lyric_line_text_1").assertTextContains("B beta", substring = true)
        // Global preference stayed visible=false: B's translation is hidden with 译 affordance.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("translation_reveal_line_1"))
        composeRule.onNodeWithTag("translation_reveal_line_1").assertIsDisplayed()
        composeRule.onAllNodes(hasTestTag("lyric_line_translation_1"))
            .assertCountEquals(0)
        // At 6 s B's selected line is 1 (its 精听 row is present and collapsed);
        // the old practice editor on line 2 was cleared by the switch.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_1"))
        composeRule.onNodeWithTag("practice_expand_1").assertIsDisplayed()
        composeRule.onAllNodes(hasTestTag("practice_editor_1")).assertCountEquals(0)
        composeRule.onAllNodes(hasTestTag("practice_editor_2")).assertCountEquals(0)
        // Lexemes and grammar hints follow B.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("mode_lexemes"))
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("lexeme_card_${fixture.lexemeBId}"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodes(hasTestTag("lexeme_card_${fixture.lexemeAId}"))
            .assertCountEquals(0)
        composeRule.onNodeWithTag("lexeme_card_${fixture.lexemeBId}").performClick()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("grammar_hints"))
        composeRule.onNodeWithTag("grammar_hints").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("B说明", substring = true, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithText("A说明", substring = true, useUnmergedTree = true)
            .assertCountEquals(0)

        // Switch back to A: the same player is still at 6 s and A's row for the
        // previously revealed line is hidden again (single-line reveal cleared).
        composeRule.onNodeWithTag("mode_lyrics").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_study_body"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        openManagementFromDetail()
        composeRule.onNodeWithTag("lyric_version_row_${fixture.versionA}").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            runCatching {
                composeRule.onNodeWithTag("lyric_version_switch_notice")
                    .assertTextEquals("已启用「原版.lrc」")
            }.isSuccess
        }
        assertEquals(0, playback.releaseCalls)
        assertEquals(PlaybackState.PlayingMain(fixture.song, 6_000L), playback.state.value)
        composeRule.onNodeWithTag("lyric_management_back").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithText("A second", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            runCatching {
                composeRule.onNodeWithTag("current_lyric_text")
                    .assertTextContains("A second", substring = true)
            }.isSuccess
        }
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_2"))
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("translation_reveal_line_1"))
        composeRule.onNodeWithTag("translation_reveal_line_1").assertIsDisplayed()
        composeRule.onAllNodes(hasTestTag("lyric_line_translation_1"))
            .assertCountEquals(0)

        // Shared learning records were never rewritten; Occurrences stay one per version.
        runBlocking {
            assertEquals(fixture.versionA, database.trackLyricStateDao().stateFor(fixture.song)?.activeVersionUuid)
            val track = database.trackDao().findByExternalUuid(fixture.external)!!
            assertEquals("en", track.primaryLanguage)
            assertFalse(track.isMixedLanguage)
            assertFalse(database.trackLyricStateDao().stateFor(fixture.song)!!.showTranslations)
            assertTrue(database.reviewStateDao().states().isEmpty())
            assertTrue(database.reviewEventDao().events().isEmpty())
            val occurrences = database.lexemeDao().occurrences()
            assertEquals(2, occurrences.size)
            assertEquals(1, occurrences.count { it.lyricLineId == fixture.lineAIds[0] })
            assertEquals(1, occurrences.count { it.lyricLineId == fixture.lineBIds[0] })
            assertTrue(occurrences.none { it.lyricLineId == fixture.lineAIds[1] || it.lyricLineId == fixture.lineBIds[1] })
        }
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

    /**
     * Mirrors the real coordinator's observable contract for this flow: a
     * preview parks a PlayingMain snapshot, stopPreview returns to that parked
     * main state and release stops everything. Any accidental release or extra
     * preview request is visible in the assertions.
     */
    private class ShellPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        private var mainTrackId = 0L
        private var position = 0L
        private var parked: PlaybackState.PlayingMain? = null
        val previewRequests = mutableListOf<PreviewRequest>()
        var stopPreviewCalls = 0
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

        override fun previewLine(request: PreviewRequest) {
            previewRequests += request
            (state.value as? PlaybackState.PlayingMain)?.let { parked = it }
            state.value = PlaybackState.Previewing(
                lineId = request.lineId,
                loop = request.loop,
                startMs = request.startMs,
                endMs = request.endMs,
                purpose = request.purpose,
                speed = request.speed,
                repeatCount = request.repeatCount,
                gapMs = request.gapMs,
            )
        }

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) = previewLine(PreviewRequest(trackId, lineId, uri, startMs, endMs, loop))

        override fun stopPreview() {
            stopPreviewCalls += 1
            if (state.value is PlaybackState.Previewing) {
                state.value = parked ?: PlaybackState.MainPausedForPreview(
                    mainTrackId, position, wasPlaying = false,
                )
                parked = null
            }
        }

        override fun release() {
            releaseCalls += 1
            state.value = PlaybackState.Idle
            parked = null
        }

        override fun restoreMainIfAppropriate() {
            if (state.value !is PlaybackState.Previewing) {
                parked?.let { state.value = it }
            }
        }

        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun mainPositionMs(): Long = position
        override fun mainDurationMs(): Long = 40_000L
        override fun seekMain(positionMs: Long) {
            position = positionMs
            when (val current = state.value) {
                is PlaybackState.PlayingMain -> state.value = current.copy(positionMs = positionMs)
                is PlaybackState.MainPaused -> state.value = current.copy(positionMs = positionMs)
                else -> Unit
            }
        }
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = state.value is PlaybackState.PlayingMain
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
