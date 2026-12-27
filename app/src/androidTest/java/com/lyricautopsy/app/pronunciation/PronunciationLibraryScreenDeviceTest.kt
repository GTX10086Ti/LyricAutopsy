package com.lyricautopsy.app.pronunciation

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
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
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PronunciationLibraryScreenDeviceTest {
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

    private fun waitForTag(tag: String, timeoutMillis: Long = 10_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTagGone(tag: String, timeoutMillis: Long = 10_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(text: String, timeoutMillis: Long = 10_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun renderScreen(
        catalog: PronunciationResourceCatalog = PronunciationResourceCatalog.default(),
        launcher: ExternalLinkLauncher = RecordingLauncher(),
        onLocalImport: (PronunciationLanguage) -> Unit = {},
    ) {
        composeRule.setContent {
            LyricAutopsyTheme {
                PronunciationLibraryScreen(
                    onBack = {},
                    onLocalImport = onLocalImport,
                    resourceDao = database.pronunciationResourceDao(),
                    catalog = catalog,
                    linkLauncher = launcher,
                )
            }
        }
        waitForTag("pronunciation_library_title")
        composeRule.waitForIdle()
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
    fun cleanInstallShowsOptionalResourcesAndOpensNothingWithoutTap() {
        val launcher = RecordingLauncher()
        renderScreen(launcher = launcher)

        composeRule.onNodeWithTag("pronunciation_library_title").assertTextContains("发音库")
        composeRule.onNodeWithTag("pronunciation_library_offline_card").assertIsDisplayed()
        composeRule.onNodeWithTag("pronunciation_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("installed_resources_empty")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("尚未安装日语资源", substring = true)
        composeRule.onNodeWithTag("optional_resources_title").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pronunciation_import_local").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("pronunciation_open_downloads").performScrollTo().assertIsDisplayed()
        assertTrue("composition must not open a link", launcher.urls.isEmpty())

        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForText("尚未安装英语资源")
        composeRule.onNodeWithTag("pronunciation_language_en").assertIsSelected()
        assertTrue("language selection must not open a link", launcher.urls.isEmpty())

        composeRule.onNodeWithTag("pronunciation_open_downloads").performScrollTo().performClick()
        waitForTag("downloads_sheet_title")
        composeRule.onNodeWithTag("downloads_sheet_subtitle")
            .assertTextContains("正式资源单独发布", substring = true)
        composeRule.onNodeWithTag("downloads_sheet_subtitle")
            .assertTextContains("不会自动下载", substring = true)
        listOf("downloads_card_ja", "downloads_card_en").forEach { tag ->
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        }
        PronunciationLanguage.entries.forEach { language ->
            ResourceKind.entries.forEach { kind ->
                composeRule.onNodeWithTag("resource_action_${language.tag}_${kind.name.lowercase()}")
                    .performScrollTo()
                    .assertIsDisplayed()
                    .assertTextContains(kind.label, substring = true)
                    .assertTextContains("未发布", substring = true)
            }
        }
        assertTrue("opening the sheet must not open a link", launcher.urls.isEmpty())

        composeRule.onNodeWithTag("resource_action_ja_combined").performScrollTo().performClick()
        waitForTag("downloads_sheet_notice")
        composeRule.onNodeWithTag("downloads_sheet_notice")
            .assertTextContains("尚未发布", substring = true)
        assertTrue("an unreleased tap must never launch", launcher.urls.isEmpty())

        composeRule.onNodeWithTag("downloads_sheet_close").performClick()
        waitForTagGone("downloads_sheet_title")
        composeRule.onNodeWithTag("installed_resources_empty")
            .performScrollTo()
            .assertTextContains("尚未安装英语资源", substring = true)
        assertTrue(launcher.urls.isEmpty())
    }

    @Test
    fun verifiedTestDestinationOpensOnlyOnTapAndReturningLeavesInstalledStateUntouched() {
        seedDictionary("ja", "残る")
        seedDictionary("ja", "明日")
        seedDictionary("en", "saw")
        seedPack("ja", "pack-ja", "rec-ja-1")
        val japaneseUrl = "https://example.test/lyricautopsy/ja-combined.zip"
        val englishUrl = "https://example.test/lyricautopsy/en-dictionary.zip"
        val catalog = PronunciationResourceCatalog(
            listOf(
                OptionalResource(
                    PronunciationLanguage.JAPANESE,
                    ResourceKind.COMBINED,
                    ResourceDestination.Verified(japaneseUrl),
                ),
                OptionalResource(
                    PronunciationLanguage.ENGLISH,
                    ResourceKind.DICTIONARY,
                    ResourceDestination.Verified(englishUrl),
                ),
            ),
        )
        val launcher = RecordingLauncher()
        renderScreen(catalog = catalog, launcher = launcher)

        waitForTag("installed_resources_summary")
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("词典 2 词 · 发音包 1 · 录音 1 条", substring = true)
        assertTrue("composition must not open a link", launcher.urls.isEmpty())

        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForTag("installed_resources_summary")
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("词典 1 词 · 发音包 0 · 录音 0 条", substring = true)
        assertTrue("language switch must not open a link", launcher.urls.isEmpty())

        composeRule.onNodeWithTag("pronunciation_open_downloads").performScrollTo().performClick()
        waitForTag("downloads_sheet_title")
        composeRule.onNodeWithTag("resource_action_ja_combined")
            .performScrollTo()
            .assertTextContains("已验证", substring = true)
        composeRule.onNodeWithTag("resource_action_ja_dictionary")
            .performScrollTo()
            .assertTextContains("未发布", substring = true)
        composeRule.onNodeWithTag("resource_action_en_dictionary")
            .performScrollTo()
            .assertTextContains("已验证", substring = true)
        composeRule.onNodeWithTag("resource_action_en_combined")
            .performScrollTo()
            .assertTextContains("未发布", substring = true)
        assertTrue(launcher.urls.isEmpty())

        composeRule.onNodeWithTag("resource_action_ja_combined").performScrollTo().performClick()
        waitForTag("downloads_sheet_notice")
        composeRule.onNodeWithTag("downloads_sheet_notice")
            .assertTextContains("已在外部浏览器打开", substring = true)
        assertEquals(listOf(japaneseUrl), launcher.urls)

        composeRule.onNodeWithTag("resource_action_ja_dictionary").performScrollTo().performClick()
        waitForText("尚未发布")
        assertEquals(listOf(japaneseUrl), launcher.urls)

        composeRule.onNodeWithTag("resource_action_en_dictionary").performScrollTo().performClick()
        composeRule.waitUntil(5_000) { launcher.urls.size == 2 }
        assertEquals(listOf(japaneseUrl, englishUrl), launcher.urls)

        // Returning from the browser leaves selection and installed content intact.
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("downloads_sheet_close").performClick()
        waitForTagGone("downloads_sheet_title")
        composeRule.onNodeWithTag("pronunciation_language_en").assertIsSelected()
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("词典 1 词 · 发音包 0 · 录音 0 条", substring = true)
        composeRule.onNodeWithTag("pronunciation_language_ja").performClick()
        waitForText("词典 2 词 · 发音包 1 · 录音 1 条")
        assertEquals(2, launcher.urls.size)
    }

    @Test
    fun noBrowserShowsUserVisibleMessageAndKeepsState() {
        seedDictionary("en", "saw")
        val url = "https://example.test/lyricautopsy/en-combined.zip"
        val catalog = PronunciationResourceCatalog.withVerified(
            PronunciationLanguage.ENGLISH,
            ResourceKind.COMBINED,
            url,
        )
        val launcher = RecordingLauncher(ExternalLinkLaunchResult.NO_BROWSER)
        renderScreen(catalog = catalog, launcher = launcher)

        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForText("词典 1 词 · 发音包 0 · 录音 0 条")
        composeRule.onNodeWithTag("pronunciation_open_downloads").performScrollTo().performClick()
        waitForTag("downloads_sheet_title")
        composeRule.onNodeWithTag("resource_action_en_combined").performScrollTo().performClick()
        waitForTag("downloads_sheet_notice")
        composeRule.onNodeWithTag("downloads_sheet_notice")
            .assertTextContains("未找到可用的浏览器", substring = true)
        assertEquals(listOf(url), launcher.urls)
        composeRule.onNodeWithTag("downloads_sheet_title").assertIsDisplayed()

        composeRule.onNodeWithTag("downloads_sheet_close").performClick()
        waitForTagGone("downloads_sheet_title")
        composeRule.onNodeWithTag("pronunciation_language_en").assertIsSelected()
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("词典 1 词 · 发音包 0 · 录音 0 条", substring = true)
        assertEquals(1, launcher.urls.size)
    }

    @Test
    fun localImportCallbacksCarrySelectedLanguage() {
        val imported = mutableListOf<PronunciationLanguage>()
        renderScreen(onLocalImport = { imported += it })

        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        composeRule.onNodeWithTag("pronunciation_import_local")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("pronunciation_library_import").performClick()
        assertEquals(listOf(PronunciationLanguage.ENGLISH, PronunciationLanguage.ENGLISH), imported)
    }

    @Test
    fun externalBrowserIntentUsesActionViewWithExactHttpsUrlAndNewTask() {
        val url = "https://example.test/lyricautopsy/ja-combined.zip"
        val intent = externalResourceViewIntent(url)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(Uri.parse(url), intent.data)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }
}
