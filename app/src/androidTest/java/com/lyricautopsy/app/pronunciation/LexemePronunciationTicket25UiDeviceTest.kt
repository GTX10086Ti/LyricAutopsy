package com.lyricautopsy.app.pronunciation

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationTargetEntity
import com.lyricautopsy.app.library.LexemeLibraryRepository
import com.lyricautopsy.app.library.RoomLexemeLibraryRepository
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchScreen
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyColumnMapping
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryApplyOutcome
import com.lyricautopsy.app.vocabulary.VocabularyImportConfiguration
import com.lyricautopsy.app.vocabulary.VocabularyImportUses
import com.lyricautopsy.app.vocabulary.previewVocabularyImport
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Ticket 25: Compose journeys from 发音存疑 filtered search into detached recovery. */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket25UiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dbName: String
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var environment: AndroidPronunciationPackEnvironment

    @Before
    fun setUp() {
        val token = System.nanoTime().toString()
        dbName = "ticket25ui-$token.db"
        rootDir = File(context.filesDir, "ticket25ui-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket25ui-work-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = openDatabase()
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        context.deleteDatabase(dbName)
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
    }

    private fun openDatabase(): LyricAutopsyDatabase =
        Room.databaseBuilder(context, LyricAutopsyDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()

    private fun flags() = RoomPronunciationFlagRepository(
        database, database.pronunciationPackDao(), database.lexemeDao(),
    )

    private fun resolver() = RoomDetachedPronunciationResolutionRepository(
        database, RoomLexemeLibraryRepository(database),
    )

    private fun library(): LexemeLibraryRepository = RoomLexemeLibraryRepository(database)

    private fun importCsv(csv: String) = runBlocking {
        val preview = previewVocabularyImport(
            rawText = csv,
            configuration = VocabularyImportConfiguration(
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = false),
                mapping = VocabularyColumnMapping(headword = 0, kana = 1, meaning = 2, partOfSpeech = 3),
                defaultLanguage = SupportedLanguage.JAPANESE,
            ),
        )
        assertTrue(preview.rejectedRows.isEmpty() && preview.validRows.isNotEmpty())
        val repo = RoomVocabularyDictionaryImportRepository(database)
        assertTrue(repo.apply(repo.plan(preview.validRows)) is VocabularyDictionaryApplyOutcome.Applied)
    }

    private fun removeDictionary() = runBlocking {
        val packRepo = PronunciationPackRepository(database, environment)
        val outcome = packRepo.removeSelection(
            planPackRemoval(packRepo.removalInventory("ja"), dictionary = true, packUuids = emptySet()),
        )
        assertTrue(outcome is PackRemovalOutcome.Removed)
    }

    private fun seedDetachedHead(head: String, reading: String, note: String): Long = runBlocking {
        importCsv("headword,reading,meaning,pos\n$head,$reading,原释义,名词\n其他词,ほか,其他释义,名词")
        val owner = LexemePronunciationOwner(0L, "ja", head, reading)
        flags().saveFlagAndNote(owner, head, true, note)
        val targetId = database.pronunciationPackDao().targetIdForOwner(owner)!!
        removeDictionary()
        targetId
    }

    private fun setSearchContent(
        lexemeLibraryRepository: LexemeLibraryRepository? = library(),
    ) {
        val flagRepo = flags()
        val resolverRepo = resolver()
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(
                    repository = SearchRepositoryImpl(database.searchDao()),
                    onOpenResult = {},
                    showHeader = false,
                    pronunciationFlagRepository = flagRepo,
                    lexemeLibraryRepository = lexemeLibraryRepository,
                    detachedPronunciationResolver = resolverRepo,
                )
            }
        }
        composeRule.onNodeWithTag("search_filter_flagged").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("search_filter_flagged").assertIsSelected()
    }

    @Test
    fun detachedCardShowsRemovedBadgeAndNoteAndCancelVersusClearFlag() {
        val targetId = seedDetachedHead("夕凪", "ゆうなぎ", "yuunagi 备注")
        val originalRow = runBlocking { database.pronunciationPackDao().targetById(targetId) }
        setSearchContent()

        val cardTag = "search_result_lexeme_dict_ja_夕凪"
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_result_source_removed_dict_ja_夕凪")
            .assertIsDisplayed()
        composeRule.onNodeWithText("原词典已移除").assertIsDisplayed()

        // Note narrowing still finds the detached head.
        composeRule.onNodeWithTag("search_query").performTextInput("yuunagi")
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_query").performTextClearance()

        // Open detached detail via card 打开 action, then Cancel -> nothing written.
        composeRule.onNodeWithTag("search_open_lexeme_dict_ja_夕凪").performClick()
        composeRule.onNodeWithTag("detached_pronunciation_detail").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_detail_headword").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_detail_note").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_create_lexeme").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_link_existing").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_cancel").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("detached_cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(cardTag).assertIsDisplayed()
        runBlocking { assertEquals(originalRow, database.pronunciationPackDao().targetById(targetId)) }

        // Reopen -> 取消存疑 clears flag, retains note, removes card immediately.
        composeRule.onNodeWithTag("search_open_lexeme_dict_ja_夕凪").performClick()
        composeRule.onNodeWithTag("detached_clear_flag").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(composeRule.onAllNodesWithTag("detached_pronunciation_detail").fetchSemanticsNodes().isEmpty())
        runBlocking {
            val after = database.pronunciationPackDao().targetById(targetId)!!
            assertFalse(after.flagged)
            assertEquals("yuunagi 备注", after.readingNote)
        }
    }

    @Test
    fun createLexemeFromDetachedCancelThenSaveMovesFlagAndNoteAndSurvivesRestart() = runBlocking {
        val targetId = seedDetachedHead("夕凪", "ゆうなぎ", "create-note")
        setSearchContent()
        val cardTag = "search_result_lexeme_dict_ja_夕凪"
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_open_lexeme_dict_ja_夕凪").performClick()
        composeRule.onNodeWithTag("detached_create_lexeme").performClick()
        composeRule.onNodeWithTag("new_lexeme_save").assertIsDisplayed()
        composeRule.onNodeWithTag("new_lexeme_cancel").performClick()
        composeRule.waitForIdle()
        // Cancel create: detached detail still open and DB untouched.
        composeRule.onNodeWithTag("detached_pronunciation_detail").assertIsDisplayed()
        assertEquals(0, database.lexemeDao().lexemes().size)
        assertNull(database.pronunciationPackDao().targetById(targetId)!!.lexemeId)

        composeRule.onNodeWithTag("detached_create_lexeme").performClick()
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(cardTag).fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag("detached_pronunciation_detail").fetchSemanticsNodes().isEmpty()
        }
        val newLexemes = database.lexemeDao().lexemes()
        assertEquals(1, newLexemes.size)
        val createdId = newLexemes.single().lexemeId
        assertEquals(targetId, database.pronunciationPackDao().targetIdForLexeme(createdId))
        val movedRow = database.pronunciationPackDao().targetById(targetId)!!
        assertEquals(createdId, movedRow.lexemeId)
        assertTrue(movedRow.flagged)
        assertEquals("create-note", movedRow.readingNote)
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())

        database.close()
        database = openDatabase()
        assertEquals(
            PronunciationFlagState(true, "create-note"),
            flags().observeFlag(LexemePronunciationOwner(createdId, "ja", "夕凪", null)).first(),
        )
    }

    @Test
    fun linkExistingTwoPeersRequiresExplicitSelectionPreviewsConflictAndCancelOrConfirm() {
        val ids = runBlocking {
            importCsv("headword,reading,meaning,pos\n生,なま,生的,名词")
            val aId = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = "t25-ui-a", language = "ja", normalizedForm = "生", displayForm = "生",
                    partOfSpeech = "名词", ipa = null, reading = "なま", baseMeaning = "生的",
                    meaningSource = null, createdAt = 1L, learnerCreated = true, recallCue = null,
                    recognitionDefault = 1,
                ),
            )
            val bId = database.lexemeDao().insertLexeme(
                LexemeEntity(
                    externalUuid = "t25-ui-b", language = "ja", normalizedForm = "生", displayForm = "生",
                    partOfSpeech = "名词", ipa = null, reading = "せい", baseMeaning = "学生",
                    meaningSource = null, createdAt = 2L, learnerCreated = true, recallCue = null,
                    recognitionDefault = null,
                ),
            )
            database.pronunciationPackDao().insertTarget(
                PronunciationTargetEntity(
                    lexemeId = bId, dictionarySource = null, language = "ja", normalizedForm = "生",
                    displayForm = "生", flagged = false, readingNote = "目标B备注",
                ),
            )
            flags().saveFlagAndNote(LexemePronunciationOwner(0L, "ja", "生", "なま"), "生", true, "源备注")
            val srcTargetId = database.pronunciationPackDao().targetIdForOwner(
                LexemePronunciationOwner(0L, "ja", "生", "なま"),
            )!!
            removeDictionary()
            Triple(srcTargetId, aId, bId)
        }
        val (srcTargetId, aId, bId) = ids
        setSearchContent()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("search_open_lexeme_dict_ja_生").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_open_lexeme_dict_ja_生").performClick()
        composeRule.onNodeWithTag("detached_link_existing").performClick()
        composeRule.onNodeWithTag("detached_link_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_link_confirm").assertIsNotEnabled()

        // Choose candidate B explicitly -> conflict preview appears; Confirm only after selection.
        composeRule.onNodeWithTag("detached_link_candidate_$bId").performClick()
        composeRule.onNodeWithTag("detached_conflict_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_note_conflict_hint").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_merge_note").assertIsDisplayed()
        composeRule.onNodeWithTag("detached_link_confirm").assertIsEnabled()

        // Cancel preview -> nothing written anywhere.
        composeRule.onNodeWithTag("detached_link_cancel").performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("detached_pronunciation_detail").fetchSemanticsNodes().isEmpty()
        }
        runBlocking {
            assertNotNull(database.pronunciationPackDao().targetById(srcTargetId))
            assertEquals("源备注", database.pronunciationPackDao().targetById(srcTargetId)!!.readingNote)
        }

        // Repeat and confirm -> annotation moves only to B; old dictionary-only card gone.
        composeRule.onNodeWithTag("search_open_lexeme_dict_ja_生").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("detached_link_existing").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("detached_link_existing").performScrollTo().performClick()
        composeRule.onNodeWithTag("detached_link_candidate_$bId").performScrollTo().performClick()
        composeRule.onNodeWithTag("detached_link_confirm").performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("search_result_lexeme_dict_ja_生").fetchSemanticsNodes().isEmpty()
        }
        runBlocking {
            assertNull(database.pronunciationPackDao().targetById(srcTargetId))
            val bTarget = database.pronunciationPackDao().targetById(
                database.pronunciationPackDao().targetIdForLexeme(bId)!!,
            )!!
            assertEquals(bId, bTarget.lexemeId)
            assertTrue(bTarget.flagged)
            assertEquals("目标B备注", bTarget.readingNote)
            assertTrue(database.pronunciationPackDao().allTargets().none {
                it.dictionarySource != null && it.normalizedForm == "生"
            })
            assertEquals(aId, database.lexemeDao().lexemes().first { it.reading == "なま" }.lexemeId)
            assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())
        }
    }

    @Test
    fun reimportWhileFilteredSearchVisibleReconnectsLiveWithoutCopyOrEnrollment() = runBlocking {
        val targetId = seedDetachedHead("夕凪", "ゆうなぎ", "live-reconnect-note")
        setSearchContent()
        val badgeTag = "search_result_source_removed_dict_ja_夕凪"
        val cardTag = "search_result_lexeme_dict_ja_夕凪"
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(badgeTag).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, database.lexemeDao().lexemes().size)
        importCsv("headword,reading,meaning,pos\n夕凪,ゆうなぎ,傍晚的海风,名词\n其他词,ほか,其他释义,名词")
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(badgeTag).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(cardTag).assertIsDisplayed()
        assertEquals(0, database.lexemeDao().lexemes().size)
        assertTrue(database.reviewStateDao().states().isEmpty())
        assertEquals(targetId, database.pronunciationPackDao().targetById(targetId)!!.id)
        assertEquals(1, database.pronunciationPackDao().allTargets().count { it.normalizedForm == "夕凪" })
    }
}
