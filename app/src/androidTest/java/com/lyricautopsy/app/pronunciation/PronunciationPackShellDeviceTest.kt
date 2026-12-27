package com.lyricautopsy.app.pronunciation

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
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
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PronunciationPackShellDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var sourceDir: File

    private class QueuePicker : PronunciationPackPicker {
        val queue = ArrayDeque<String?>()
        override fun pick(onResult: (PronunciationPackSelection?) -> Unit) {
            onResult(queue.removeFirstOrNull()?.let { PronunciationPackSelection(it, hasReadGrant = true) })
        }
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        rootDir = File(context.filesDir, "pronunciation-shell-$token")
        workRoot = File(context.cacheDir, "pronunciation-shell-work-$token")
        sourceDir = File(context.cacheDir, "pronunciation-shell-src-$token")
        rootDir.mkdirs()
        workRoot.mkdirs()
        sourceDir.mkdirs()
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
        sourceDir.deleteRecursively()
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

    private fun japaneseZip(): File {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 240)
        return PronunciationPackFixtures.zip(
            file = File(sourceDir, "ja-pack.zip"),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.ja.everyday",
                version = "1.0.0",
                name = "日语日常发音包",
                language = "ja",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "ja-1,残る,のこる,女声,audio/ja_000001.mp3",
                "ja-2,残る,のこる,男声,audio/ja_000002.wav",
                "ja-3,明日,あした,女声,audio/ja_000003.mp3",
            ),
            audio = mapOf(
                "audio/ja_000001.mp3" to mp3,
                "audio/ja_000002.wav" to wav,
                "audio/ja_000003.mp3" to mp3,
            ),
        )
    }

    private fun englishZip(): File {
        val mp3 = PronunciationPackFixtures.mp3Bytes()
        val wav = PronunciationPackFixtures.wavBytes(durationMs = 260, frequency = 550.0)
        return PronunciationPackFixtures.zip(
            file = File(sourceDir, "en-pack.zip"),
            manifest = PronunciationPackFixtures.manifestJson(
                packageId = "lyricautopsy.en.everyday",
                version = "2.0.0",
                name = "English Everyday Pronunciation",
                language = "en",
            ),
            table = PronunciationPackFixtures.tableCsv(
                "en-1,Record,ˈrɛkɔːd,男声,audio/en_000001.mp3",
                "en-2,beautiful,ˈbjuːtɪfəl,女声,audio/en_000002.wav",
            ),
            audio = mapOf(
                "audio/en_000001.mp3" to mp3,
                "audio/en_000002.wav" to wav,
            ),
        )
    }

    private fun renderApp(picker: QueuePicker) {
        val environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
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
                    ): TrackBundle = error("Not used by this test")
                },
                trackImportRepository = EmptyTrackImportRepository,
                lyricLineDataSource = EmptyLyricLines,
                lexemeDataSource = database.lexemeDao(),
                searchRepository = SearchRepositoryImpl(database.searchDao()),
                database = database,
                vocabularyImportInteractor = VocabularyImportInteractor(EmptyVocabularyEnvironment),
                importRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
                pronunciationPackEnvironment = environment,
                pronunciationPackPicker = picker,
            )
        }
        waitForTag("open_data_and_backup")
    }

    private fun openLibrary() {
        composeRule.onNodeWithTag("open_data_and_backup").performClick()
        composeRule.onNodeWithTag("open_pronunciation_library").performClick()
        waitForTag("pronunciation_library_title")
    }

    @Test
    fun importsBothLanguagesThroughLibraryAndShowsInstalledPacks() {
        val picker = QueuePicker()
        picker.queue.addLast(Uri.fromFile(japaneseZip()).toString())
        picker.queue.addLast(Uri.fromFile(englishZip()).toString())
        renderApp(picker)
        openLibrary()

        composeRule.onNodeWithTag("pronunciation_import_pack")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        waitForTag("pack_import_title")
        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_meta")
            .assertTextContains("日语", substring = true)
        composeRule.onNodeWithTag("pack_preview_valid")
            .assertTextContains("可用录音 3 条", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("已安装录音 3 条", substring = true)
        composeRule.onNodeWithTag("pack_import_done").performScrollTo().performClick()
        waitForTagGone("pack_import_title")
        waitForText("发音包 1 · 录音 3 条")
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("发音包 1 · 录音 3 条", substring = true)
        composeRule.onNodeWithTag("installed_packs_title").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodes(hasText("日语日常发音包", substring = true))
            .fetchSemanticsNodes()
            .let { assertEquals(1, it.size) }

        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForText("尚未安装英语资源")
        composeRule.onNodeWithTag("pronunciation_import_pack").performScrollTo().performClick()
        waitForTag("pack_import_title")
        composeRule.onNodeWithTag("pack_import_select").performScrollTo().performClick()
        waitForTag("pack_preview_summary")
        composeRule.onNodeWithTag("pack_preview_meta")
            .assertTextContains("英语", substring = true)
        composeRule.onNodeWithTag("pack_preview_valid")
            .assertTextContains("可用录音 2 条", substring = true)
        composeRule.onNodeWithTag("pack_import_confirm").performScrollTo().performClick()
        waitForTag("pack_import_applied")
        composeRule.onNodeWithTag("pack_import_applied_counts")
            .assertTextContains("已安装录音 2 条", substring = true)
        composeRule.onNodeWithTag("pack_import_done").performScrollTo().performClick()
        waitForTagGone("pack_import_title")
        waitForText("发音包 1 · 录音 2 条")
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("发音包 1 · 录音 2 条", substring = true)
        composeRule.onAllNodes(hasText("English Everyday Pronunciation", substring = true))
            .fetchSemanticsNodes()
            .let { assertEquals(1, it.size) }

        composeRule.onNodeWithTag("pronunciation_language_ja").performClick()
        waitForText("发音包 1 · 录音 3 条")
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("发音包 1 · 录音 3 条", substring = true)
        composeRule.onNodeWithTag("pronunciation_library_back").performClick()
        waitForTagGone("pronunciation_library_title")
        composeRule.onNodeWithTag("destination_SongLearning").assertIsDisplayed()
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
        ): TrackImportResult = error("Not used by this test")
        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)
        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null
        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()
        override suspend fun relinkMedia(trackId: Long, draft: AudioImportDraft): TrackRelinkResult =
            error("Not used by this test")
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
