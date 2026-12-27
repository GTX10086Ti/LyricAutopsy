package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.review.observeReviewUserContent
import com.lyricautopsy.app.study.RoomStudyPreferenceRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import com.lyricautopsy.app.vocabulary.RoomVocabularyDictionaryImportRepository
import com.lyricautopsy.app.vocabulary.VocabularyColumnMapping
import com.lyricautopsy.app.vocabulary.VocabularyDictionaryApplyOutcome
import com.lyricautopsy.app.vocabulary.VocabularyImportConfiguration
import com.lyricautopsy.app.vocabulary.VocabularyImportDelimiter
import com.lyricautopsy.app.vocabulary.VocabularyImportUses
import com.lyricautopsy.app.vocabulary.previewVocabularyImport
import kotlinx.coroutines.flow.first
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
 * Ticket 06 UI journey over real Room v16 and the real Compose surfaces: a
 * dictionary head lists every sense in order, the second sense opens 创建独立词条
 * prefilled with headword/meaning/POS/reading, cancelling writes nothing, an
 * explicit save stores only the confirmed edited values (including deliberate
 * blanks), the saved detail edits and resets back to that snapshot, and the
 * source dictionary/detail stays reference-only.
 */
@RunWith(AndroidJUnit4::class)
class DictionarySenseCreationUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var library: RoomLexemeLibraryRepository
    private lateinit var userContent: UserContentRepositoryImpl
    private lateinit var studyRepository: RoomStudyPreferenceRepository
    private var uuidCounter = 0

    @Before
    fun openDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        uuidCounter = 0
        library = RoomLexemeLibraryRepository(
            database = database,
            now = { 1_000L + uuidCounter },
            newExternalUuid = {
                uuidCounter++
                "t06-uuid-$uuidCounter"
            },
        )
        userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        studyRepository = RoomStudyPreferenceRepository(database)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun senseSelectionPrefillsEditorCancelWritesNothingAndSaveStoresConfirmedSnapshot() = runBlocking {
        importBankDictionary()
        assertReferenceOnlyCounts()

        composeRule.setContent {
            MaterialTheme {
                DictionarySenseCreationHost(
                    language = "en",
                    normalizedForm = "bank",
                    displayForm = "bank",
                )
            }
        }

        awaitTag("lexeme_detail_headword")
        composeRule.onNodeWithTag("lexeme_detail_headword").assertTextContains("bank")
        composeRule.onNodeWithTag("lexeme_detail_dictionary_only")
            .assertTextContains("只读", substring = true)
        assertReferenceOnlyCounts()

        scrollDetailTo("lexeme_sense_create_imported_2")
        composeRule.onNodeWithTag("lexeme_alternative_imported_0")
            .assertTextContains("导入词典 · 释义 1：noun · 银行 · IPA：/bæŋk/", substring = true)
        composeRule.onNodeWithTag("lexeme_alternative_imported_1")
            .assertTextContains("导入词典 · 释义 2：noun · 河岸 · IPA：/bæŋk/", substring = true)
        composeRule.onNodeWithTag("lexeme_alternative_imported_2")
            .assertTextContains("导入词典 · 释义 3：verb · 存款 · IPA：/bæŋk/", substring = true)
        for (index in 0..2) {
            composeRule.onNodeWithTag("lexeme_sense_create_imported_$index").assertExists()
        }

        // Open 创建独立词条 on the second sense: prefilled, editable, nothing saved yet.
        clickTag("lexeme_sense_create_imported_1")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_language_en").assertIsSelected()
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("bank"))
        composeRule.onNodeWithTag("new_lexeme_meaning").assert(hasText("河岸"))
        composeRule.onNodeWithTag("new_lexeme_part_of_speech").assert(hasText("noun"))
        composeRule.onNodeWithTag("new_lexeme_reading").assert(hasText("/bæŋk/"))
        assertEquals("", editableText("new_lexeme_recall_cue"))
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOn()
        assertReferenceOnlyCounts()

        // Cancel writes no lexeme, preference, learning record or identity.
        clickTag("new_lexeme_cancel")
        awaitTagGone("new_lexeme_headword")
        assertReferenceOnlyCounts()
        assertEquals(0, uuidCounter)

        // Reopen the second sense, edit meaning, clear POS and reading, uncheck scope.
        scrollDetailTo("lexeme_sense_create_imported_1")
        clickTag("lexeme_sense_create_imported_1")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_meaning").performScrollTo()
            .performTextReplacement("河岸（确认）")
        composeRule.onNodeWithTag("new_lexeme_part_of_speech").performScrollTo()
            .performTextReplacement("")
        composeRule.onNodeWithTag("new_lexeme_reading").performScrollTo()
            .performTextReplacement("")
        composeRule.onNodeWithTag("new_lexeme_join_scope").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_lexeme_save").performClick()

        // Saved detail opens for the new independent entry.
        awaitTag("lexeme_detail_learner_created")
        awaitTagGone("new_lexeme_headword")
        val created = database.lexemeDao().lexemes().single()
        assertTrue(created.learnerCreated)
        assertEquals("t06-uuid-1", created.externalUuid)
        assertEquals("bank", created.displayForm)
        assertEquals("bank", created.normalizedForm)
        assertEquals("河岸（确认）", created.baseMeaning)
        assertNull(created.partOfSpeech)
        assertNull(created.ipa)
        assertNull(created.reading)
        assertNull(created.recallCue)
        assertNull(created.meaningSource)
        assertEquals(1, created.recognitionDefault)
        assertEquals(listOf(created.lexemeId to "IGNORE"), preferences())
        assertEquals(1, uuidCounter)

        // The source dictionary rows and reference-only counts are untouched.
        val dictionary = database.vocabularyDictionaryDao()
        assertEquals("bank", dictionary.entry("en", "bank")?.displayForm)
        assertEquals(
            listOf("noun:银行:/bæŋk/", "noun:河岸:/bæŋk/", "verb:存款:/bæŋk/"),
            dictionary.senses("en", "bank").map { "${it.partOfSpeech}:${it.meaning}:${it.ipa}" },
        )
        assertReferenceOnlyCounts(lexemeCount = 1, preferenceCount = 1)

        // Saved detail shows the confirmed snapshot and deliberate blanks.
        composeRule.onNodeWithTag("lexeme_detail_learner_created").assertExists()
        composeRule.onNodeWithTag("lexeme_detail_headword").assertTextContains("bank")
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assertTextContains("河岸（确认） · 自建词条", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assertTextContains("暂无读音", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_part_of_speech").assertDoesNotExist()

        // Edit meaning, pronunciation and recall cue.
        scrollDetailTo("lexeme_detail_correct")
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_meaning_override_field")
        composeRule.onNodeWithTag("lexeme_meaning_override_field").performScrollTo()
            .performTextReplacement("河岸（编辑）")
        composeRule.onNodeWithTag("lexeme_pronunciation_override_field").performScrollTo()
            .performTextReplacement("/bæŋk əd/")
        composeRule.onNodeWithTag("lexeme_recall_cue_field").performScrollTo()
            .performTextReplacement("河岸提示")
        composeRule.onNodeWithTag("lexeme_recall_cue_save").performScrollTo().performClick()
        composeRule.onNodeWithTag("lexeme_meaning_override_save").performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT) {
            runBlocking {
                val content = observeReviewUserContent(userContent, created.lexemeId).first()
                database.lexemeDao().lexemeById(created.lexemeId)?.recallCue == "河岸提示" &&
                    content?.meaningOverride == "河岸（编辑）" &&
                    content?.ipaOverride == "/bæŋk əd/"
            }
        }
        composeRule.onNodeWithTag("lexeme_correction_close").performScrollTo().performClick()
        awaitTagGone("lexeme_meaning_override_field")
        scrollDetailTo("lexeme_detail_meaning")
        awaitTagText("lexeme_detail_meaning", "河岸（编辑）")
        awaitTagText("lexeme_detail_meaning", "我的纠正")
        awaitTagText("lexeme_detail_pronunciation", "/bæŋk əd/")
        scrollDetailTo("lexeme_detail_recall_cue")
        awaitTagText("lexeme_detail_recall_cue", "河岸提示")

        // Reset deletes only the overrides; snapshot and blank return, cue remains.
        scrollDetailTo("lexeme_detail_correct")
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_meaning_override_field")
        composeRule.onNodeWithTag("lexeme_meaning_override_clear").performScrollTo().performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_override_clear").performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { database.userContentDao().overrides().isEmpty() }
        }
        composeRule.onNodeWithTag("lexeme_correction_close").performScrollTo().performClick()
        awaitTagGone("lexeme_meaning_override_field")
        scrollDetailTo("lexeme_detail_meaning")
        awaitTagText("lexeme_detail_meaning", "河岸（确认）")
        awaitTagText("lexeme_detail_pronunciation", "暂无读音")
        composeRule.onNodeWithTag("lexeme_detail_part_of_speech").assertDoesNotExist()
        scrollDetailTo("lexeme_detail_recall_cue")
        composeRule.onNodeWithTag("lexeme_detail_recall_cue")
            .assertTextContains("区分提示：河岸提示")
        val afterReset = requireNotNull(database.lexemeDao().lexemeById(created.lexemeId))
        assertEquals("河岸（确认）", afterReset.baseMeaning)
        assertNull(afterReset.partOfSpeech)
        assertNull(afterReset.ipa)
        assertNull(afterReset.reading)
        assertTrue(afterReset.learnerCreated)

        // Removing the dictionary must not leak imported values into the created entry.
        val removal = RoomVocabularyDictionaryImportRepository(database).remove("en")
        assertTrue(removal is com.lyricautopsy.app.vocabulary.VocabularyDictionaryRemoveOutcome.Removed)
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { database.vocabularyDictionaryDao().countEntriesForLanguage("en") == 0 }
        }
        awaitTagText("lexeme_detail_meaning", "河岸（确认）")
        awaitTagText("lexeme_detail_pronunciation", "暂无读音")
        composeRule.onNodeWithTag("lexeme_detail_part_of_speech").assertDoesNotExist()
        assertReferenceOnlyCounts(lexemeCount = 1, preferenceCount = 1)
    }

    @Test
    fun extractedDetailOffersSenseCreationWithoutChangingTheExtractedRow() = runBlocking {
        importBankDictionary()
        val extractedId = database.lexemeDao().insertLexeme(
            LexemeEntity(
                externalUuid = "t06-extracted-bank",
                language = "en",
                normalizedForm = "bank",
                displayForm = "bank",
                partOfSpeech = "noun",
                ipa = "/bæŋk/",
                baseMeaning = "内置释义：银行",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 10L,
                learnerCreated = false,
                recognitionDefault = 1,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                ExtractedSenseCreationHost(extractedId)
            }
        }
        awaitTag("lexeme_detail_meaning")
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assertTextContains("内置释义：银行 · 内置词典", substring = true)
        scrollDetailTo("lexeme_sense_create_imported_1")
        composeRule.onNodeWithTag("lexeme_alternative_imported_1")
            .assertTextContains("导入词典 · 释义 2：noun · 河岸 · IPA：/bæŋk/", substring = true)
        composeRule.onNodeWithTag("lexeme_sense_create_builtin").assertExists()
        clickTag("lexeme_sense_create_imported_1")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").assert(hasText("bank"))
        composeRule.onNodeWithTag("new_lexeme_meaning").assert(hasText("河岸"))
        composeRule.onNodeWithTag("new_lexeme_part_of_speech").assert(hasText("noun"))
        composeRule.onNodeWithTag("new_lexeme_reading").assert(hasText("/bæŋk/"))
        clickTag("new_lexeme_cancel")
        awaitTagGone("new_lexeme_headword")
        assertEquals(1, database.lexemeDao().lexemes().size)
        assertEquals(0, uuidCounter)

        // Reopen and save an edited value; the extracted row keeps its own fields.
        scrollDetailTo("lexeme_sense_create_imported_1")
        clickTag("lexeme_sense_create_imported_1")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_meaning").performScrollTo()
            .performTextReplacement("河岸（独立）")
        composeRule.onNodeWithTag("new_lexeme_save").performClick()
        awaitTag("lexeme_detail_learner_created")
        awaitTagGone("new_lexeme_headword")
        val rows = database.lexemeDao().lexemes().sortedBy { it.lexemeId }
        assertEquals(2, rows.size)
        val extracted = rows.single { it.lexemeId == extractedId }
        assertFalse(extracted.learnerCreated)
        assertEquals("内置释义：银行", extracted.baseMeaning)
        assertEquals("noun", extracted.partOfSpeech)
        assertEquals("/bæŋk/", extracted.ipa)
        assertEquals(1, extracted.recognitionDefault)
        val created = rows.single { it.lexemeId != extractedId }
        assertTrue(created.learnerCreated)
        assertEquals("t06-uuid-1", created.externalUuid)
        assertEquals("河岸（独立）", created.baseMeaning)
        assertEquals("noun", created.partOfSpeech)
        assertEquals("/bæŋk/", created.ipa)
        assertNull(created.recognitionDefault)
        assertEquals(listOf(created.lexemeId to "FORCE"), preferences())
        assertEquals(0, tableCount("occurrences"))
        assertEquals(0, tableCount("review_states"))
        assertEquals(0, tableCount("review_events"))
        assertEquals(0, tableCount("pronunciation_targets"))
        assertEquals(0, tableCount("pronunciation_links"))
        assertEquals(0, tableCount("pronunciation_recordings"))
    }

    // --- host composables ---------------------------------------------------

    @Composable
    private fun DictionarySenseCreationHost(
        language: String,
        normalizedForm: String,
        displayForm: String,
    ) {
        var createdId by remember { mutableStateOf<Long?>(null) }
        val openId = createdId
        if (openId == null) {
            LexemeLookup(
                language = language,
                normalizedForm = normalizedForm,
                displayForm = displayForm,
                dao = database.lexemeDao(),
                onBack = {},
                lexemeLibraryRepository = library,
                onOpenLexeme = { createdId = it },
            )
        } else {
            LexemeLookup(
                id = openId,
                dao = database.lexemeDao(),
                lyrics = null,
                media = null,
                playback = null,
                userContentRepository = userContent,
                studyRepository = studyRepository,
                now = 2_000L,
                lexemeLibraryRepository = library,
                close = {},
            )
        }
    }

    @Composable
    private fun ExtractedSenseCreationHost(extractedId: Long) {
        var createdId by remember { mutableStateOf<Long?>(null) }
        val openId = createdId
        if (openId == null) {
            LexemeLookup(
                id = extractedId,
                dao = database.lexemeDao(),
                lyrics = null,
                media = null,
                playback = null,
                userContentRepository = userContent,
                studyRepository = studyRepository,
                now = 2_000L,
                lexemeLibraryRepository = library,
                onOpenLexeme = { createdId = it },
                close = {},
            )
        } else {
            LexemeLookup(
                id = openId,
                dao = database.lexemeDao(),
                lyrics = null,
                media = null,
                playback = null,
                userContentRepository = userContent,
                studyRepository = studyRepository,
                now = 2_000L,
                lexemeLibraryRepository = library,
                close = {},
            )
        }
    }

    // --- fixtures & helpers -------------------------------------------------

    private suspend fun importBankDictionary() {
        val rows = previewVocabularyImport(
            "headword,language,pos,meaning,ipa,kana\n" +
                "bank,en,noun,银行,/bæŋk/,\n" +
                "bank,en,noun,河岸,/bæŋk/,\n" +
                "bank,en,verb,存款,/bæŋk/,\n",
            VocabularyImportConfiguration(
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
                uses = VocabularyImportUses(dictionary = true, membership = false),
                mapping = VocabularyColumnMapping(
                    headword = 0,
                    language = 1,
                    partOfSpeech = 2,
                    meaning = 3,
                    ipa = 4,
                    kana = 5,
                ),
                defaultLanguage = SupportedLanguage.ENGLISH,
            ),
        ).validRows
        val repository = RoomVocabularyDictionaryImportRepository(database)
        val plan = repository.plan(rows)
        assertTrue(repository.apply(plan) is VocabularyDictionaryApplyOutcome.Applied)
        assertEquals(1, database.vocabularyDictionaryDao().countEntriesForLanguage("en"))
        assertEquals(3, database.vocabularyDictionaryDao().senses("en", "bank").size)
    }

    private suspend fun assertReferenceOnlyCounts(
        lexemeCount: Int = 0,
        preferenceCount: Int = 0,
    ) {
        assertEquals(lexemeCount, database.lexemeDao().lexemes().size)
        assertEquals(preferenceCount, preferences().size)
        assertEquals(0, tableCount("occurrences"))
        assertEquals(0, tableCount("review_states"))
        assertEquals(0, tableCount("review_events"))
        assertEquals(0, tableCount("user_lexeme_content"))
        assertEquals(0, tableCount("user_overrides"))
        assertEquals(0, tableCount("pronunciation_targets"))
        assertEquals(0, tableCount("pronunciation_links"))
        assertEquals(0, tableCount("pronunciation_recordings"))
        assertEquals(0, tableCount("pronunciation_packs"))
    }

    private suspend fun preferences(): List<Pair<Long, String>> =
        database.openHelper.readableDatabase.query(
            "SELECT lexemeId, preference FROM lexeme_study_preferences ORDER BY lexemeId ASC",
            emptyArray(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
            }
        }

    private fun tableCount(table: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun editableText(tag: String): String {
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        return node.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
    }

    private fun clickTag(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
    }

    private fun scrollDetailTo(tag: String) {
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_detail_list").performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTagGone(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun awaitTagText(tag: String, token: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)
                    ?.any { it.text.contains(token) } == true
            }
        }
    }

    private companion object {
        const val TIMEOUT = 30_000L
    }
}
