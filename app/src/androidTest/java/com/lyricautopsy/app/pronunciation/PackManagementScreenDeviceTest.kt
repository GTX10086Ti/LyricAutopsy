package com.lyricautopsy.app.pronunciation

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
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
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 16 · the 发音库 management surface: per-language priority order, the
 * enabled and disabled states, and the removal preview that names the whole
 * imported dictionary and each selected pack with its counts and estimated
 * saving before anything is deleted.
 */
@RunWith(AndroidJUnit4::class)
class PackManagementScreenDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString()
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var repository: PronunciationPackRepository

    @Before
    fun setUp() {
        rootDir = File(context.filesDir, "ticket16-screen-$token")
        workRoot = File(context.cacheDir, "ticket16-screen-work-$token")
        rootDir.mkdirs()
        workRoot.mkdirs()
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PronunciationPackRepository(
            database,
            AndroidPronunciationPackEnvironment(
                context,
                rootDir,
                workRoot,
                AndroidPronunciationAudioProbe(),
            ),
        )
    }

    @After
    fun tearDown() {
        if (::database.isInitialized) runCatching { database.close() }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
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

    private fun waitForTaggedText(tag: String, text: String, timeoutMillis: Long = 10_000L) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasTestTag(tag) and hasText(text, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun renderScreen() {
        composeRule.setContent {
            LyricAutopsyTheme {
                PronunciationLibraryScreen(
                    onBack = {},
                    onLocalImport = {},
                    resourceDao = database.pronunciationResourceDao(),
                    management = repository,
                )
            }
        }
        waitForTag("pronunciation_library_title")
        composeRule.waitForIdle()
    }

    private fun seedDictionary(language: String, forms: List<String>) {
        runBlocking {
            val dao = database.vocabularyDictionaryDao()
            forms.forEach { form ->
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
    }

    private fun seedPack(
        language: String,
        packUuid: String,
        displayName: String,
        priority: Int,
        recordingUuid: String,
        byteSize: Long,
        enabled: Boolean = true,
    ) {
        val db = database.openHelper.writableDatabase
        db.execSQL(
            "INSERT INTO pronunciation_packs " +
                "(packUuid, language, packageId, version, displayName, enabled, priority, generation) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf(
                packUuid,
                language,
                "lyricautopsy.$language.$packUuid",
                "1.0.0",
                displayName,
                if (enabled) 1 else 0,
                priority,
                "gen-$packUuid",
            ),
        )
        db.execSQL(
            "INSERT INTO pronunciation_recordings " +
                "(recordingUuid, packUuid, sourceId, normalizedForm, readingKey, label, " +
                "sourceOrder, contentSha256, byteSize, durationMs, relativePath) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf(
                recordingUuid,
                packUuid,
                "source-$recordingUuid",
                "残る",
                "のこる",
                "女声",
                0,
                "sha256",
                byteSize,
                456L,
                "audio/$recordingUuid.mp3",
            ),
        )
    }

    private fun seedReceipt(language: String, packageId: String) {
        database.openHelper.writableDatabase.execSQL(
            "INSERT OR REPLACE INTO dictionary_package_receipts " +
                "(language, packageId, version, appliedRevision) VALUES (?, ?, '1.0.0', 2)",
            arrayOf(language, packageId),
        )
    }

    private suspend fun priorities(language: String): List<Pair<String, Int>> =
        database.pronunciationPackDao().packsForLanguage(language).map { it.packUuid to it.priority }

    @Test
    fun priorityOrderAndEnabledStateAreVisibleAndSurviveReordering() = runBlocking<Unit> {
        seedPack("ja", "pack-a", "日语日常发音包", priority = 0, recordingUuid = "rec-a", byteSize = 5_000L)
        seedPack("ja", "pack-b", "日语补充包", priority = 1, recordingUuid = "rec-b", byteSize = 3_000L)
        seedPack("en", "pack-en", "英语日常发音包", priority = 0, recordingUuid = "rec-en", byteSize = 2_000L)
        renderScreen()

        waitForTag("installed_packs_list")
        composeRule.onNodeWithTag("installed_pack_priority_pack-a").assertTextContains("优先 1")
        composeRule.onNodeWithTag("installed_pack_priority_pack-b").assertTextContains("优先 2")

        // Moving the second pack up swaps the language priority and its labels.
        composeRule.onNodeWithTag("pack_priority_up_pack-b").performScrollTo().performClick()
        waitForTaggedText("installed_pack_priority_pack-b", "优先 1")
        composeRule.onNodeWithTag("installed_pack_priority_pack-a").assertTextContains("优先 2")
        assertEquals(listOf("pack-b" to 0, "pack-a" to 1), priorities("ja"))
        // The other language keeps its own order.
        assertEquals(listOf("pack-en" to 0), priorities("en"))

        // Disabling is visible and keeps the pack listed with its priority.
        composeRule.onNodeWithTag("pack_toggle_pack-a").performScrollTo().performClick()
        waitForTag("installed_pack_disabled_pack-a")
        composeRule.onNodeWithTag("installed_pack_disabled_pack-a").assertTextContains("已停用")
        composeRule.onNodeWithTag("installed_pack_priority_pack-a").assertTextContains("优先 2")
        assertFalse(requireNotNull(database.pronunciationPackDao().findPack("pack-a")).enabled)
        assertEquals(1, requireNotNull(database.pronunciationPackDao().findPack("pack-a")).priority)

        // Re-enabling restores the same order and hides the disabled label.
        composeRule.onNodeWithTag("pack_toggle_pack-a").performScrollTo().performClick()
        waitForTagGone("installed_pack_disabled_pack-a")
        assertTrue(requireNotNull(database.pronunciationPackDao().findPack("pack-a")).enabled)

        // The English pack is unaffected by the Japanese reorder.
        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForTag("installed_packs_list")
        composeRule.onNodeWithTag("installed_pack_priority_pack-en").assertTextContains("优先 1")
        composeRule.onNodeWithTag("pack_toggle_pack-en").assertIsDisplayed()
    }

    @Test
    fun removalPreviewNamesEachScopeWithCountsAndSavingsAndCancellingChangesNothing() = runBlocking<Unit> {
        seedDictionary("ja", listOf("残る", "明日"))
        seedDictionary("en", listOf("saw"))
        seedPack("ja", "pack-a", "日语日常发音包", priority = 0, recordingUuid = "rec-a", byteSize = 5_000L)
        seedPack("ja", "pack-b", "日语补充包", priority = 1, recordingUuid = "rec-b", byteSize = 3_000L)
        seedReceipt("ja", "lyricautopsy.ja.pack-a")
        renderScreen()

        waitForTag("installed_packs_list")
        composeRule.onNodeWithTag("installed_resources_remove").performScrollTo().performClick()
        waitForTag("pack_removal_title")
        waitForTag("pack_removal_summary")

        // Nothing selected: no scope, no saving and a blocked confirmation.
        composeRule.onNodeWithTag("pack_removal_scope").assertTextContains("未选择", substring = true)
        composeRule.onNodeWithTag("pack_removal_summary").assertTextContains("录音 0 条", substring = true)
        composeRule.onNodeWithTag("pack_removal_confirm").assertIsNotEnabled()

        // Dictionary-only preview names the entire imported dictionary for the language.
        composeRule.onNodeWithTag("pack_removal_dictionary").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_removal_scope")
            .assertTextContains("日语 · 整本导入词典", substring = true)
        composeRule.onNodeWithTag("pack_removal_summary")
            .assertTextContains("词典 2 词", substring = true)
        composeRule.onNodeWithTag("pack_removal_summary")
            .assertTextContains("预计释放", substring = true)

        // Adding a pack turns it into a joint removal naming both scopes.
        composeRule.onNodeWithTag("pack_removal_pack_pack-b").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_removal_scope")
            .assertTextContains("日语补充包", substring = true)
        composeRule.onNodeWithTag("pack_removal_summary")
            .assertTextContains("录音 1 条", substring = true)
        composeRule.onNodeWithTag("pack_removal_summary")
            .assertTextContains("词典 2 词", substring = true)

        // Cancelling keeps every installed row and every receipt.
        composeRule.onNodeWithTag("pack_removal_cancel").performScrollTo().performClick()
        waitForTagGone("pack_removal_title")
        assertEquals(2, database.vocabularyDictionaryDao().countEntriesForLanguage("ja"))
        assertEquals(2, repository.removalInventory("ja").packs.size)
        assertEquals(1, database.pronunciationPackDao().dictionaryReceipts("ja").size)
    }

    @Test
    fun packOnlyRemovalUpdatesTheListAndKeepingTheDictionaryKeepsItsReceipts() = runBlocking<Unit> {
        seedDictionary("ja", listOf("残る", "明日"))
        seedPack("ja", "pack-a", "日语日常发音包", priority = 0, recordingUuid = "rec-a", byteSize = 5_000L)
        seedPack("ja", "pack-b", "日语补充包", priority = 1, recordingUuid = "rec-b", byteSize = 3_000L)
        seedReceipt("ja", "lyricautopsy.ja.pack-a")
        renderScreen()

        waitForTag("installed_packs_list")
        composeRule.onNodeWithTag("pack_remove_pack-b").performScrollTo().performClick()
        waitForTag("pack_removal_summary")
        // The pack action preselects that pack and keeps the dictionary unchecked.
        composeRule.onNodeWithTag("pack_removal_scope").assertTextContains("日语补充包", substring = true)
        composeRule.onNodeWithTag("pack_removal_summary").assertTextContains("将移除：录音 1 条", substring = true)

        composeRule.onNodeWithTag("pack_removal_confirm").performScrollTo().performClick()
        waitForTag("installed_resources_notice")
        composeRule.onNodeWithTag("installed_resources_notice")
            .assertTextContains("释放约", substring = true)
        waitForTagGone("installed_pack_row_pack-b")
        assertNull(database.pronunciationPackDao().findPack("pack-b"))
        assertEquals(1, repository.removalInventory("ja").packs.size)
        assertEquals("音频移除保留词典条目", 2, database.vocabularyDictionaryDao().countEntriesForLanguage("ja"))
        assertEquals("只移除音频时不得清除回执", 1, database.pronunciationPackDao().dictionaryReceipts("ja").size)
        composeRule.onNodeWithTag("installed_pack_priority_pack-a").assertTextContains("优先 1")
    }

    @Test
    fun jointRemovalLeavesTheEmptyStateAndClearsOnlyThatLanguagesDictionary() = runBlocking<Unit> {
        seedDictionary("ja", listOf("残る"))
        seedDictionary("en", listOf("saw"))
        seedPack("ja", "pack-a", "日语日常发音包", priority = 0, recordingUuid = "rec-a", byteSize = 5_000L)
        seedPack("en", "pack-en", "英语日常发音包", priority = 0, recordingUuid = "rec-en", byteSize = 2_000L)
        seedReceipt("ja", "lyricautopsy.ja.pack-a")
        renderScreen()

        waitForTag("installed_resources_remove")
        composeRule.onNodeWithTag("installed_resources_remove").performScrollTo().performClick()
        waitForTag("pack_removal_summary")
        composeRule.onNodeWithTag("pack_removal_dictionary").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_removal_pack_pack-a").performScrollTo().performClick()
        composeRule.onNodeWithTag("pack_removal_summary").assertTextContains("词典 1 词", substring = true)
        composeRule.onNodeWithTag("pack_removal_confirm").performScrollTo().performClick()

        waitForTag("installed_resources_empty")
        composeRule.onNodeWithTag("installed_resources_empty")
            .assertTextContains("尚未安装日语资源", substring = true)
        composeRule.onNodeWithTag("installed_resources_notice")
            .assertTextContains("整本导入词典 1 词", substring = true)
        assertEquals(0, database.vocabularyDictionaryDao().countEntriesForLanguage("ja"))
        assertEquals(0, database.pronunciationPackDao().dictionaryReceipts("ja").size)

        // The other language keeps its dictionary, its pack and its receipts.
        composeRule.onNodeWithTag("pronunciation_language_en").performClick()
        waitForTag("installed_packs_list")
        composeRule.onNodeWithTag("installed_resources_summary")
            .performScrollTo()
            .assertTextContains("词典 1 词 · 发音包 1 · 录音 1 条", substring = true)
        assertEquals(1, database.vocabularyDictionaryDao().countEntriesForLanguage("en"))
    }
}
