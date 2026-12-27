package com.lyricautopsy.app.pronunciation

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.LyricAutopsyApp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.library.MediaHealthSnapshot
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.vocabulary.VocabularyImportEnvironment
import com.lyricautopsy.app.vocabulary.VocabularyImportInteractor
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PronunciationLibraryShellDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase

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

    private class RecordingLauncher(
        private val result: ExternalLinkLaunchResult = ExternalLinkLaunchResult.OPENED,
    ) : ExternalLinkLauncher {
        val urls = mutableListOf<String>()
        override fun launch(url: String): ExternalLinkLaunchResult {
            urls += url
            return result
        }
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = 30_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTagGone(tag: String, timeoutMillis: Long = 30_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(text: String, timeoutMillis: Long = 30_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun renderApp(
        launcher: ExternalLinkLauncher,
        catalog: PronunciationResourceCatalog = PronunciationResourceCatalog.default(),
    ) {
        composeRule.setContent {
            LyricAutopsyApp(
                contentProvider = object : BaselineContentProvider {
                    override fun summary(destination: PrimaryDestination) = "本地歌曲"
                },
                audioImportDraftFactory = AudioImportDraftFactory(EmptyAudioEnvironment),
                lrcImportInteractor = LrcImportInteractor(EmptyLrcEnvironment),
                trackImporter = object : TrackImporter {
                    override fun createBundle(
                        audioDraft: AudioImportDraft,
                        lrcFileName: String?,
                        lrcResult: LrcParseResult,
                    ): TrackBundle = error("Not used by this navigation test")
                },
                trackImportRepository = EmptyTrackImportRepository,
                lyricLineDataSource = EmptyLyricLines,
                lexemeDataSource = database.lexemeDao(),
                searchRepository = SearchRepositoryImpl(database.searchDao()),
                database = database,
                vocabularyImportInteractor = VocabularyImportInteractor(EmptyVocabularyEnvironment),
                importRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
                pronunciationResourceCatalog = catalog,
                pronunciationLinkLauncher = launcher,
            )
        }
        waitForTag("open_data_and_backup")
    }

    private fun openLibraryFromOverflow() {
        composeRule.onNodeWithTag("open_data_and_backup").performClick()
        composeRule.onNodeWithTag("open_pronunciation_library").performClick()
        waitForTag("pronunciation_library_title")
    }

    private fun seedDictionary(language: String, form: String) {
        runBlocking {
            val dao = database.vocabularyDictionaryDao()
            dao.insertEntry(
                VocabularyEntryEntity(
                    language = language,
                    normalizedForm = form,
                    displayForm = form,
                    searchKey = vocabularySearchKey(language, form),
                ),
            )
            dao.insertSenses(
                listOf(
                    VocabularySenseEntity(
                        language = language,
                        normalizedForm = form,
                        senseOrder = 0,
                        partOfSpeech = "noun",
                        meaning = "词义",
                        ipa = null,
                        reading = if (language == "ja") "よみ" else null,
                    ),
                ),
            )
        }
    }

    private fun seedPack(language: String, packUuid: String, recordingUuid: String) {
        val db = database.openHelper.writableDatabase
        db.execSQL(
            "INSERT INTO pronunciation_packs " +
                "(packUuid, language, packageId, version, displayName, enabled, priority, generation) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf(packUuid, language, "lyricautopsy.$language.everyday", "1.0.0", "测试发音包", 1, 0, "gen-1"),
        )
        db.execSQL(
            "INSERT INTO pronunciation_recordings " +
                "(recordingUuid, packUuid, sourceId, normalizedForm, readingKey, label, " +
                "sourceOrder, contentSha256, byteSize, durationMs, relativePath) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf(
                recordingUuid,
                packUuid,
                "source-1",
                "残る",
                "のこる",
                "女声",
                0,
                "sha256",
                123L,
                456L,
                "audio/$recordingUuid.mp3",
            ),
        )
    }

    @Test
    fun cleanInstallOffersOptionalResourcesFromOverflowWithoutAutomaticOpen() {
        val launcher = RecordingLauncher()
        renderApp(launcher)

        openLibraryFromOverflow()
        composeRule.onNodeWithTag("pronunciation_library_title").assertTextContains("发音库")
        composeRule.onNodeWithTag("installed_resources_empty")
            .performScrollTo()
            .assertTextContains("尚未安装日语资源", substring = true)
        composeRule.onNodeWithTag("pronunciation_open_downloads").performScrollTo().assertIsDisplayed()
        assertTrue(launcher.urls.isEmpty())

        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForText("尚未安装英语资源")
        composeRule.onNodeWithTag("pronunciation_language_en").assertIsSelected()
        assertTrue(launcher.urls.isEmpty())

        composeRule.onNodeWithTag("pronunciation_open_downloads").performScrollTo().performClick()
        waitForTag("downloads_sheet_title")
        composeRule.onNodeWithTag("downloads_card_ja").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("downloads_card_en").performScrollTo().assertIsDisplayed()
        PronunciationLanguage.entries.forEach { language ->
            ResourceKind.entries.forEach { kind ->
                composeRule.onNodeWithTag("resource_action_${language.tag}_${kind.name.lowercase()}")
                    .performScrollTo()
                    .assertTextContains("未发布", substring = true)
            }
        }
        assertTrue(launcher.urls.isEmpty())

        composeRule.onNodeWithTag("resource_action_ja_combined").performScrollTo().performClick()
        waitForTag("downloads_sheet_notice")
        composeRule.onNodeWithTag("downloads_sheet_notice")
            .assertTextContains("尚未发布", substring = true)
        assertTrue(launcher.urls.isEmpty())

        composeRule.onNodeWithTag("downloads_sheet_close").performClick()
        waitForTagGone("downloads_sheet_title")
        composeRule.onNodeWithTag("pronunciation_library_back").performClick()
        waitForTagGone("pronunciation_library_title")
        composeRule.onNodeWithTag("destination_SongLearning").assertIsDisplayed()
        assertTrue(launcher.urls.isEmpty())
    }

    @Test
    fun upgradedLibraryShowsInstalledCountsAndLocalImportReturnsWithoutChangingState() {
        seedDictionary("ja", "残る")
        seedDictionary("ja", "明日")
        seedDictionary("en", "saw")
        seedPack("ja", "pack-ja", "rec-ja-1")
        val launcher = RecordingLauncher()
        renderApp(launcher)

        openLibraryFromOverflow()
        waitForTag("installed_resources_summary")
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("词典 2 词 · 发音包 1 · 录音 1 条", substring = true)
        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForText("词典 1 词 · 发音包 0 · 录音 0 条")
        composeRule.onNodeWithTag("pronunciation_language_ja").performClick()
        waitForText("词典 2 词 · 发音包 1 · 录音 1 条")
        assertTrue(launcher.urls.isEmpty())

        composeRule.onNodeWithTag("pronunciation_import_local").performScrollTo().performClick()
        waitForTag("vocabulary_import_title")
        composeRule.onNodeWithTag("vocabulary_import_title").assertTextContains("导入预览", substring = true)
        waitForTagGone("pronunciation_library_title")
        assertTrue(launcher.urls.isEmpty())

        // Returning from the picker preview without choosing a file keeps the library intact.
        composeRule.onNodeWithTag("vocabulary_import_back").performClick()
        waitForTag("vocabulary_japanese")
        composeRule.onNodeWithTag("vocabulary_japanese").assertIsSelected()
        composeRule.onNodeWithText("词典词头：2").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_back").performClick()
        waitForTag("destination_SongLearning")

        openLibraryFromOverflow()
        waitForTag("installed_resources_summary")
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("词典 2 词 · 发音包 1 · 录音 1 条", substring = true)
        composeRule.onNodeWithTag("pronunciation_language_ja").assertIsSelected()
        assertTrue(launcher.urls.isEmpty())
    }

    @Test
    fun verifiedTestDestinationOpensOnlyOnTapThroughTheShell() {
        val url = "https://example.test/lyricautopsy/ja-audio.zip"
        val catalog = PronunciationResourceCatalog.withVerified(
            PronunciationLanguage.JAPANESE,
            ResourceKind.AUDIO,
            url,
        )
        val launcher = RecordingLauncher()
        renderApp(launcher, catalog)

        openLibraryFromOverflow()
        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForText("尚未安装英语资源")
        composeRule.onNodeWithTag("pronunciation_language_ja").performClick()
        waitForText("尚未安装日语资源")
        composeRule.onNodeWithTag("pronunciation_open_downloads").performScrollTo().performClick()
        waitForTag("downloads_sheet_title")
        composeRule.onNodeWithTag("resource_action_ja_audio")
            .performScrollTo()
            .assertTextContains("已验证", substring = true)
        assertTrue("opening the sheet must not launch a browser", launcher.urls.isEmpty())

        composeRule.onNodeWithTag("resource_action_ja_audio").performScrollTo().performClick()
        waitForTag("downloads_sheet_notice")
        composeRule.onNodeWithTag("downloads_sheet_notice")
            .assertTextContains("已在外部浏览器打开", substring = true)
        assertEquals(listOf(url), launcher.urls)

        composeRule.onNodeWithTag("downloads_sheet_close").performClick()
        waitForTagGone("downloads_sheet_title")
        composeRule.onNodeWithTag("pronunciation_library_back").performClick()
        waitForTagGone("pronunciation_library_title")
        assertEquals(listOf(url), launcher.urls)
    }

    @Test
    fun installedManifestHasNoInternetPermission() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requested = info.requestedPermissions?.toList().orEmpty()
        assertFalse(
            "INTERNET must not be requested by optional resource links",
            requested.contains(Manifest.permission.INTERNET),
        )
        assertFalse(
            "ACCESS_NETWORK_STATE must not be requested",
            requested.contains(Manifest.permission.ACCESS_NETWORK_STATE),
        )
        assertTrue(requested.none { it.contains("INTERNET", ignoreCase = true) })
    }

    private object EmptyLyricLines : LyricLineDataSource {
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(emptyList())
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            observeLyricLines(trackId).map { emptyList() }
    }

    private object EmptyTrackImportRepository : TrackImportRepository {
        override val library: Flow<List<LibraryTrack>> = flowOf(emptyList())
        override suspend fun persist(
            bundle: TrackBundle,
            externalUuid: String?,
            primaryLanguage: String?,
            isMixedLanguage: Boolean,
            lineLanguages: List<String?>?,
        ): TrackImportResult = error("Not used by this navigation test")
        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)
        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null
        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()
        override suspend fun relinkMedia(trackId: Long, draft: AudioImportDraft): TrackRelinkResult =
            error("Not used by this navigation test")
    }

    private object EmptyAudioEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String) = true
    }

    private object EmptyLrcEnvironment : LrcImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused"
        override fun readText(uriString: String) = ""
    }

    private object EmptyVocabularyEnvironment : VocabularyImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused.csv"
        override fun readBytes(uriString: String) = ByteArray(0)
    }
}
