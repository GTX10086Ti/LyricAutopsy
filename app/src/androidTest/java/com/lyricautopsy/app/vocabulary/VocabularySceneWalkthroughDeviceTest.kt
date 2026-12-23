package com.lyricautopsy.app.vocabulary

import android.content.ContentValues
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.getOrNull
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.VocabularyManagementScreen
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.library.ExternalAnnotationDialog
import com.lyricautopsy.app.library.LexemeLookup
import com.lyricautopsy.app.lexicon.ReextractionAffectedClip
import com.lyricautopsy.app.lexicon.ReextractionApplyOutcome
import com.lyricautopsy.app.lexicon.ReextractionBatchPreview
import com.lyricautopsy.app.lexicon.ReextractionChange
import com.lyricautopsy.app.lexicon.ReextractionChangeKind
import com.lyricautopsy.app.lexicon.ReextractionPreview
import com.lyricautopsy.app.lexicon.ReextractionPreviewOutcome
import com.lyricautopsy.app.lexicon.ReextractionPreviewSource
import com.lyricautopsy.app.lexicon.ReextractionSpan
import com.lyricautopsy.app.lexicon.RecognitionSource
import com.lyricautopsy.app.library.ReextractionPreviewScreen
import com.lyricautopsy.app.library.SharedPreferencesStudyMarkerPreferenceStore
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.migration.MigrationDataSummary
import com.lyricautopsy.app.migration.MigrationAudioEstimate
import com.lyricautopsy.app.migration.MigrationExportDestination
import com.lyricautopsy.app.migration.MigrationExportPhase
import com.lyricautopsy.app.migration.MigrationExportPreview
import com.lyricautopsy.app.migration.MigrationExportUiController
import com.lyricautopsy.app.migration.MigrationExportUiState
import com.lyricautopsy.app.migration.MigrationExportControls
import com.lyricautopsy.app.migration.MigrationMediaPolicy
import com.lyricautopsy.app.review.ReviewHomeScreen
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchScreen
import com.lyricautopsy.app.study.LearningScopeScreen
import com.lyricautopsy.app.study.RoomLearningScopeRepository
import com.lyricautopsy.app.study.RoomStudyEligibilityRepository
import com.lyricautopsy.app.study.RoomStudyPreferenceRepository
import com.lyricautopsy.app.study.SCOPE_FIXED_NOW
import com.lyricautopsy.app.study.seedAfterTheRainFixture
import com.lyricautopsy.app.study.seedAfterTheRainSong
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import com.lyricautopsy.app.usercontent.RoomImportedFieldsLookup
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.io.OutputStream
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 23 · ten-scene walkthrough on the real production screens and a real
 * in-memory Room library seeded with the Storyboard acceptance fixture.
 *
 * Each scene asserts its learner-visible result and captures a PNG to
 * Download/lyric-ticket-23-evidence named with the live configuration
 * (`<width>dp_<light|dark>_<font>x.png`), so the same class can be re-run
 * under light/dark and narrow/large-text configurations.
 */
@RunWith(AndroidJUnit4::class)
class VocabularySceneWalkthroughDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: LyricAutopsyDatabase
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val evidenceFolder = "lyric-ticket-23-evidence"

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
    }

    @Test
    fun scene01SongReaderWithStudyMarkers() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        val trackId = database.seedAfterTheRainSong(ids)
        val version = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        val prefs = context.getSharedPreferences("scene01_markers", android.content.Context.MODE_PRIVATE)
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    TrackDetailScreen(
                        track = TrackDetailIdentity(
                            trackId = trackId,
                            title = "After the Rain",
                            trackDurationMs = 30_000L,
                            primaryLanguage = "en",
                        ),
                        lyricLineDataSource = database.trackDao(),
                        onBack = {},
                        lexemeDataSource = database.lexemeDao(),
                        userContentRepository = UserContentRepositoryImpl(
                            database.userContentDao(), database.lexemeDao(),
                        ),
                        importedFieldsLookup = RoomImportedFieldsLookup(database.lexemeDao()),
                        scopeRepository = RoomLearningScopeRepository(database),
                        studyEligibilityRepository = RoomStudyEligibilityRepository(database),
                        studyMarkerPreferencesStore = SharedPreferencesStudyMarkerPreferenceStore(prefs),
                        activeVersionUuid = version,
                        now = { SCOPE_FIXED_NOW },
                    )
                }
            }
        }
        awaitTextInTag("study_scope_summary", "本曲 8 词 · 范围内 4 · 可标记 3")
        composeRule.onNodeWithTag("study_marker_toggle").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("current_lyric_text"))
        composeRule.onNodeWithTag("current_lyric_text")
            .assertTextContains("happy harbor fade quiet rain light dream silver")
        capture("scene01_song_reader")
    }

    @Test
    fun scene02LearningScopePreview() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        database.seedAfterTheRainSong(ids)
        val scopeRepository = RoomLearningScopeRepository(database)
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LearningScopeScreen(
                        repository = scopeRepository,
                        initialLanguage = "en",
                        onBack = {},
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        awaitTextInTag("scope_proposal_totals", "已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_mode_selected").performScrollTo().performClick()
        composeRule.onNodeWithTag("scope_group_cet-4").performScrollTo().performClick()
        awaitTextInTag("scope_proposal_totals", "已保存 4 → 应用后 7")
        composeRule.onNodeWithTag("scope_proposal_totals")
            .assertTextContains("应用后 7", substring = true)
        capture("scene02_learning_scope")
    }

    @Test
    fun scene03LexemeDetailWithImportedReading() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        database.seedAfterTheRainSong(ids)
        database.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "happy", "happy", "happy"),
        )
        database.vocabularyDictionaryDao().insertSenses(
            listOf(VocabularySenseEntity("en", "happy", 0, "adjective", "快乐", "/ˈhæpi/", null)),
        )
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LexemeLookup(
                        id = ids.happy,
                        dao = database.lexemeDao(),
                        lyrics = database.trackDao(),
                        media = null,
                        playback = null,
                        userContentRepository = UserContentRepositoryImpl(
                            database.userContentDao(), database.lexemeDao(),
                        ),
                        studyRepository = RoomStudyPreferenceRepository(database),
                        now = SCOPE_FIXED_NOW,
                        close = {},
                    )
                }
            }
        }
        awaitTag("lexeme_detail_headword")
        composeRule.onNodeWithTag("lexeme_detail_headword").assertTextContains("happy")
        awaitTextContains("快乐", substring = true)
        capture("scene03_lexeme_detail")
    }

    @Test
    fun scene04GlobalSearchContextFirst() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        database.seedAfterTheRainSong(ids)
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SearchScreen(
                        repository = SearchRepositoryImpl(database.searchDao()),
                        onOpenResult = {},
                    )
                }
            }
        }
        awaitTag("search_query")
        composeRule.onNodeWithTag("search_query").performTextInput("ha")
        awaitTag("search_result_title_${ids.happy}")
        // The lexeme and its lyric-line hit share the same numeric result id;
        // assert the contextual song count before scrolling to quieter rows.
        awaitTextInTag("search_result_song_count_${ids.happy}", "1 首歌曲")
        scrollUntilTag("search_result_title_dict_en_habit")
        composeRule.onNodeWithTag("search_result_title_dict_en_habit", useUnmergedTree = true)
            .assertTextContains("habit")
        capture("scene04_global_search")
    }

    @Test
    fun scene05VocabularyManagement() = runBlocking {
        database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        val interactor = VocabularyImportInteractor(
            object : VocabularyImportEnvironment {
                override fun resolveDisplayName(uriString: String): String = "commute.csv"
                override fun readBytes(uriString: String): ByteArray = ByteArray(0)
            },
        )
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    VocabularyManagementScreen(
                        dao = database.vocabularyDao(),
                        onBack = {},
                        vocabularyImportInteractor = interactor,
                        dictionaryImportRepository = RoomVocabularyDictionaryImportRepository(database),
                        membershipRepository = RoomVocabularyMembershipRepository(database),
                        combinedImportRepository = RoomVocabularyCombinedImportRepository(database),
                        scopeRepository = RoomLearningScopeRepository(database),
                    )
                }
            }
        }
        awaitTextContains("词库管理")
        awaitTextContains("词典词头：3")
        composeRule.onNodeWithTag("open_vocabulary_import").assertIsDisplayed()
        capture("scene05_vocabulary_management")
    }

    @Test
    fun scene06ImportPreviewWithRejectedRow() {
        val registry = SceneActivityResultRegistry()
        val environment = object : VocabularyImportEnvironment {
            override fun resolveDisplayName(uriString: String): String = "commute.csv"
            override fun readBytes(uriString: String): ByteArray = commuteCsv.toByteArray(Charsets.UTF_8)
        }
        registry.results.addLast(
            VocabularySelectionResult(COMMUTE_URI, Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    CompositionLocalProvider(
                        LocalActivityResultRegistryOwner provides SceneRegistryOwner(registry),
                    ) {
                        VocabularyImportScreen(
                            interactor = VocabularyImportInteractor(environment),
                            onBack = {},
                            dictionaryImportRepository = RoomVocabularyDictionaryImportRepository(database),
                            membershipImportRepository = RoomVocabularyMembershipRepository(database),
                            combinedImportRepository = RoomVocabularyCombinedImportRepository(database),
                            registryProvider = { registry },
                        )
                    }
                }
            }
        }
        awaitTag("select_vocabulary_file")
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        awaitTag("vocabulary_file_name")
        listOf("headword" to 0, "language" to 1, "pos" to 2, "meaning" to 3, "ipa" to 4)
            .forEach { (key, index) -> mapColumn(key, index) }
        awaitTextInTag("vocabulary_valid_count", "有效：4 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count")
            .assertTextContains("错误：1 行", substring = true)
        capture("scene06_import_preview")
    }

    @Test
    fun scene07ReextractionPreview() {
        val source = object : ReextractionPreviewSource {
            override suspend fun preview(
                trackId: Long,
                expectedVersionUuid: String?,
            ): ReextractionPreviewOutcome = ReextractionPreviewOutcome.Ready(shinzoPreview())

            override suspend fun apply(
                batch: ReextractionBatchPreview,
            ): ReextractionApplyOutcome = ReextractionApplyOutcome.Unavailable("只读场景")
        }
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ReextractionPreviewScreen(
                        source = source,
                        trackId = 7L,
                        expectedVersionUuid = "version-a",
                        onBack = {},
                    )
                }
            }
        }
        awaitTag("reextraction_preview_song_title")
        composeRule.onNodeWithTag("reextraction_preview_song_title").assertTextContains("夜の空")
        composeRule.onNodeWithTag("reextraction_change_0_before")
            .assertTextContains("心", substring = true)
        composeRule.onNodeWithTag("reextraction_change_0_proposed")
            .assertTextContains("心臓", substring = true)
        capture("scene07_reextraction_preview")
    }

    @Test
    fun scene08ReviewQueueHome() = runBlocking {
        // The review home samples the real wall clock for due counts; seed the
        // fixture at that instant and keep the scheduled card in the future.
        val wallNow = System.currentTimeMillis()
        database.seedAfterTheRainFixture(
            now = wallNow,
            futureOffsetMs = 86_400_000L,
        )
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ReviewHomeScreen(
                        repository = ReviewRepositoryImpl(database.lexemeDao()),
                        scopeRepository = RoomLearningScopeRepository(database),
                        now = { wallNow },
                    )
                }
            }
        }
        awaitTag("review_count_en")
        composeRule.onNodeWithTag("review_count_en")
            .assertTextContains("到期 1 · 新词 1 · 范围内 4", substring = true)
        awaitTag("review_count_ja")
        composeRule.onNodeWithTag("review_count_ja")
            .assertTextContains("到期 1 · 新词 2 · 范围内 3", substring = true)
        capture("scene08_review_home")
    }

    @Test
    fun scene09ExternalAnnotationPrompt() = runBlocking {
        val ids = database.seedAfterTheRainFixture(now = SCOPE_FIXED_NOW)
        val trackId = database.seedAfterTheRainSong(ids)
        val version = requireNotNull(database.trackDao().activeVersionUuidFor(trackId))
        val line = database.lexemeDao().lyricLinesForVersion(trackId, version).first()
        val lexemes = database.lexemeDao().observeLineLexemes(line.lyricLineId).first()
        val studyRows = RoomStudyEligibilityRepository(database)
            .observeScopeRows(listOf("en", "ja"), SCOPE_FIXED_NOW).first()
        composeRule.setContent {
            LyricAutopsyTheme {
                ExternalAnnotationDialog(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "After the Rain",
                        trackDurationMs = 30_000L,
                        primaryLanguage = "en",
                    ),
                    lines = listOf(line),
                    lexemes = lexemes,
                    studyRows = studyRows,
                    targetVersionUuid = version,
                    onDismiss = {},
                )
            }
        }
        awaitTextContains("外部标注 · 准备提示词")
        composeRule.onNodeWithTag("external_scope_all").assertIsSelected()
        composeRule.onNodeWithTag("external_match_count").assertTextContains("全部原文 · 1 句")
        capture("scene09_external_annotation")
    }

    @Test
    fun scene10DataAndBackupExportChoice() {
        val controller = SceneExportController()
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    MigrationExportControls(controller = controller)
                }
            }
        }
        awaitTag("migration_export_toggle")
        composeRule.onNodeWithTag("migration_export_toggle").performClick()
        composeRule.onNodeWithTag("migration_export_include_dictionaries").assertIsOn()
        controller.emit(
            MigrationExportUiState(
                phase = MigrationExportPhase.READY,
                preview = MigrationExportPreview(
                    policy = MigrationMediaPolicy.METADATA_ONLY,
                    summary = MigrationDataSummary(
                        tracks = 4,
                        lexemes = 11,
                        reviewEvents = 6,
                        practiceClips = 3,
                    ),
                    audioEstimate = MigrationAudioEstimate(
                        copiesAudio = false,
                        candidateCount = 0,
                        fileCount = 0,
                        totalBytes = 0L,
                        unknownSizeCount = 0,
                    ),
                    includeDictionaries = true,
                ),
            ),
        )
        awaitTag("migration_export_start")
        composeRule.onNodeWithTag("migration_export_include_dictionaries_note")
            .assertTextContains("参考词典", substring = true)
        capture("scene10_data_backup")
    }

    // --- scene helpers ------------------------------------------------------

    private fun mapColumn(columnKey: String, index: Int) {
        composeRule.onNodeWithTag("map_$columnKey").performScrollTo().performClick()
        awaitTag("map_${columnKey}_col_$index")
        composeRule.onNodeWithTag("map_${columnKey}_col_$index").performClick()
        composeRule.waitForIdle()
    }

    private fun awaitTag(tag: String, timeoutMillis: Long = 15_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun scrollUntilTag(tag: String, listTag: String = "search_results") {
        for (index in 0..40) {
            if (composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
            ) return
            if (runCatching { composeRule.onNodeWithTag(listTag).performScrollToIndex(index) }
                .isFailure
            ) break
            composeRule.waitForIdle()
        }
        error("Could not bring $tag into view by scrolling $listTag")
    }

    private fun awaitTextInTag(tag: String, text: String, timeoutMillis: Long = 15_000L) {
        composeRule.waitUntil(timeoutMillis) {
            val merged = composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes()
            val unmerged = composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes()
            (merged + unmerged).any { node ->
                node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
                    ?.any { it.text.contains(text) } == true ||
                    node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.EditableText)
                        ?.text?.contains(text) == true
            }
        }
    }

    private fun awaitTextContains(text: String, substring: Boolean = false, timeoutMillis: Long = 15_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = substring), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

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
            Thread.sleep(200)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        composeRule.waitForIdle()
    }

    private fun capture(scene: String) {
        settle()
        saveScreenshot("${scene}_${configurationLabel()}.png")
    }

    private fun saveScreenshot(fileName: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // UiAutomation can return null while a dialog window is being composed;
        // retry, then fall back to the Compose root capture.
        var bitmap = instrumentation.uiAutomation.takeScreenshot()
        repeat(3) {
            if (bitmap == null) {
                Thread.sleep(250)
                bitmap = instrumentation.uiAutomation.takeScreenshot()
            }
        }
        if (bitmap == null) {
            bitmap = runCatching { composeRule.onRoot().captureToImage().asAndroidBitmap() }
                .getOrNull()
        }
        check(bitmap != null) { "Could not capture a screenshot for $fileName" }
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

    private fun shinzoPreview(): ReextractionPreview = ReextractionPreview(
        trackId = 7L,
        songTitle = "夜の空",
        versionUuid = "version-a",
        versionName = "原版.lrc",
        changes = listOf(
            ReextractionChange(
                kind = ReextractionChangeKind.REPLACEMENT,
                lineId = 2L,
                lineKey = "ja|心臓の音|1",
                lineOrder = 2,
                originalText = "心臓の音",
                startTimeMs = 14_000L,
                endTimeMs = 17_000L,
                language = "ja",
                before = ReextractionSpan(
                    surface = "心",
                    utf16Start = 0,
                    utf16End = 1,
                    normalizedForm = "心",
                    reading = "こころ",
                    meaning = "心；内心",
                    occurrenceId = 21L,
                    lexemeId = 3L,
                ),
                proposed = ReextractionSpan(
                    surface = "心臓",
                    utf16Start = 0,
                    utf16End = 2,
                    normalizedForm = "心臓",
                    reading = "しんぞう",
                    meaning = "心脏",
                    source = RecognitionSource.IMPORTED,
                ),
                affectedClips = listOf(
                    ReextractionAffectedClip(
                        clipId = 9L,
                        externalUuid = "clip-9",
                        name = "心の音",
                        occurrenceId = 21L,
                        lineKey = "ja|心臓の音|1",
                        contextText = "心臓の音",
                        selectedText = "心",
                        startMs = 14_000L,
                        endMs = 16_000L,
                    ),
                ),
            ),
        ),
    )

    private class SceneExportController : MigrationExportUiController {
        private val mutableState = MutableStateFlow(MigrationExportUiState())
        override val state: StateFlow<MigrationExportUiState> = mutableState
        fun emit(next: MigrationExportUiState) {
            mutableState.value = next
        }

        override fun prepare(policy: MigrationMediaPolicy, includeDictionaries: Boolean) = Unit
        override fun start(
            policy: MigrationMediaPolicy,
            destination: MigrationExportDestination,
            includeDictionaries: Boolean,
        ) = Unit

        override fun cancel() = Unit
        override fun retry() = Unit
    }

    private class SceneActivityResultRegistry : ActivityResultRegistry() {
        val results = ArrayDeque<VocabularySelectionResult?>()
        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            @Suppress("UNCHECKED_CAST")
            val deliver: (VocabularySelectionResult?) -> Unit = { value ->
                dispatchResult(requestCode, value as O)
            }
            if (results.isNotEmpty()) deliver(results.removeFirst())
        }
    }

    private class SceneRegistryOwner(
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ActivityResultRegistryOwner

    private companion object {
        const val COMMUTE_URI = "content://scene/commute.csv"
        const val commuteCsv = "headword,language,pos,meaning,ipa\n" +
            "harmony,en,adjective,和谐,/ˈhɑːməni/\n" +
            "happy,en,adjective,快乐,\n" +
            "habit,en,noun,旧习,\n" +
            "rain,en,noun,雨,\n" +
            ",en,noun,缺少,\n"
    }
}
