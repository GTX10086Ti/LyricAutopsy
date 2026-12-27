package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.VocabularyManagementScreen
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.review.ReviewDetailScreen
import com.lyricautopsy.app.review.observeReviewUserContent
import com.lyricautopsy.app.review.ReviewLexemeEntry
import com.lyricautopsy.app.review.ReviewQueueMode
import com.lyricautopsy.app.review.ReviewQueueState
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchResultKind
import com.lyricautopsy.app.study.RoomLearningScopeRepository
import com.lyricautopsy.app.study.RoomStudyPreferenceRepository
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.usercontent.ImportedFieldsLookup
import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 04 UI contract over real Room: 新建词条 from vocabulary management
 * validates language and headword, defaults 加入学习范围 to checked, saves FORCE
 * or IGNORE for the new entry alone, writes nothing on cancel, keeps duplicate
 * identities independent, edits/resets creation snapshots including blanks,
 * and shows the created entry in detail, search and review.
 */
@RunWith(AndroidJUnit4::class)
class LexemeCreationUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var repository: RoomLexemeLibraryRepository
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
        repository = RoomLexemeLibraryRepository(
            database = database,
            now = { 1_000L + uuidCounter },
            newExternalUuid = {
                uuidCounter++
                "ticket04-uuid-$uuidCounter"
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
    fun managementFormValidatesSavesBothStudyChoicesAndCancelWritesNothing() = runBlocking {
        composeRule.setContent {
            MaterialTheme {
                VocabularyManagementScreen(
                    dao = database.vocabularyDao(),
                    onBack = {},
                    scopeRepository = RoomLearningScopeRepository(database),
                    initialLanguage = "ja",
                    lexemeLibraryRepository = repository,
                )
            }
        }

        awaitTag("open_new_lexeme")
        clickTag("open_new_lexeme")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOn()

        // Blank headword: inline error, nothing written.
        clickTag("new_lexeme_save")
        awaitTag("new_lexeme_headword_error")
        composeRule.onNodeWithTag("new_lexeme_headword_error")
            .assertTextContains(LexemeCreationPolicy.HEADWORD_REQUIRED)
        assertEquals(0, lexemeCount())
        assertTrue(preferences().isEmpty())

        // Missing language: inline error, still nothing written.
        clickTag("new_lexeme_language_ja")
        clickTag("new_lexeme_save")
        awaitTag("new_lexeme_language_error")
        composeRule.onNodeWithTag("new_lexeme_language_error")
            .assertTextContains(LexemeCreationPolicy.LANGUAGE_REQUIRED)
        assertEquals(0, lexemeCount())
        assertTrue(preferences().isEmpty())

        // Checked 加入学习范围 saves FORCE and the first entry is the default.
        clickTag("new_lexeme_language_ja")
        composeRule.onNodeWithTag("new_lexeme_headword").performScrollTo()
            .performTextInput("残って")
        composeRule.onNodeWithTag("new_lexeme_reading").performScrollTo()
            .performTextInput("のこって")
        composeRule.onNodeWithTag("new_lexeme_meaning").performScrollTo()
            .performTextInput("留下（て形）")
        composeRule.onNodeWithTag("new_lexeme_part_of_speech").performScrollTo()
            .performTextInput("动词")
        composeRule.onNodeWithTag("new_lexeme_recall_cue").performScrollTo()
            .performTextInput("歌词里的て形")
        clickTag("new_lexeme_save")
        awaitTag("new_lexeme_notice")
        composeRule.onNodeWithTag("new_lexeme_notice").assertTextContains("强制学习", substring = true)
        awaitTagGone("new_lexeme_headword")
        val first = database.lexemeDao().lexemes().single()
        assertTrue(first.learnerCreated)
        assertEquals("残って", first.normalizedForm)
        assertEquals("のこって", first.reading)
        assertEquals("留下（て形）", first.baseMeaning)
        assertEquals("动词", first.partOfSpeech)
        assertEquals("歌词里的て形", first.recallCue)
        assertEquals(1, first.recognitionDefault)
        assertEquals("ticket04-uuid-1", first.externalUuid)
        assertEquals(listOf(first.lexemeId to "FORCE"), preferences())

        // Unchecked 加入学习范围 saves IGNORE for the duplicate only; it is not default.
        clickTag("open_new_lexeme")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOn()
        composeRule.onNodeWithTag("new_lexeme_headword").performScrollTo()
            .performTextInput("残って")
        composeRule.onNodeWithTag("new_lexeme_join_scope").performScrollTo().performClick()
        composeRule.onNodeWithTag("new_lexeme_join_scope").assertIsOff()
        clickTag("new_lexeme_save")
        awaitTagGone("new_lexeme_headword")
        awaitTag("new_lexeme_notice")
        composeRule.onNodeWithTag("new_lexeme_notice").assertTextContains("忽略", substring = true)
        val rows = database.lexemeDao().lexemes().sortedBy { it.lexemeId }
        assertEquals(2, rows.size)
        assertEquals("残って", rows[0].normalizedForm)
        assertEquals("残って", rows[1].normalizedForm)
        assertEquals(1, rows[0].recognitionDefault)
        assertNull(rows[1].recognitionDefault)
        assertEquals("ticket04-uuid-2", rows[1].externalUuid)
        assertNull(rows[1].baseMeaning)
        assertNull(rows[1].reading)
        assertEquals(
            listOf(rows[0].lexemeId to "FORCE", rows[1].lexemeId to "IGNORE"),
            preferences(),
        )
        assertTrue(database.lexemeDao().recognitionDefaultViolations().isEmpty())

        // Cancel after typing writes no entry, no preference and consumes no UUID.
        clickTag("open_new_lexeme")
        awaitTag("new_lexeme_headword")
        composeRule.onNodeWithTag("new_lexeme_headword").performScrollTo()
            .performTextInput("キャンセル")
        clickTag("new_lexeme_cancel")
        awaitTagGone("new_lexeme_headword")
        assertEquals(2, lexemeCount())
        assertEquals(2, preferences().size)
        assertEquals(2, uuidCounter)
        assertEquals(
            listOf(rows[0].lexemeId to "FORCE", rows[1].lexemeId to "IGNORE"),
            preferences(),
        )
    }

    @Test
    fun savedDetailEditsResetsAndSearchKeepsCreatedIdentitiesIndependent() = runBlocking {
        // Imported dictionary data must never fill a created entry's blank values.
        database.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("ja", "残って", "残って", "のこって"),
        )
        database.vocabularyDictionaryDao().insertSenses(
            listOf(VocabularySenseEntity("ja", "残って", 0, "动词", "导入释义", null, "のこって")),
        )
        val first = repository.create(
            NewLexemeDraft(language = "ja", headword = "残って", recallCue = "歌词里的て形"),
        ) as com.lyricautopsy.app.library.LexemeCreationOutcome.Created
        val peer = repository.create(
            NewLexemeDraft(language = "ja", headword = "残って", meaning = "另一义", includeInStudyScope = false),
        ) as com.lyricautopsy.app.library.LexemeCreationOutcome.Created

        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = first.lexemeId,
                    dao = database.lexemeDao(),
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = userContent,
                    studyRepository = studyRepository,
                    now = 2_000L,
                    lexemeLibraryRepository = repository,
                    close = {},
                )
            }
        }

        awaitTag("lexeme_detail_headword")
        composeRule.onNodeWithTag("lexeme_detail_headword").assertTextContains("残って")
        composeRule.onNodeWithTag("lexeme_detail_learner_created").assertExists()
        composeRule.onNodeWithTag("lexeme_detail_recall_cue")
            .assertTextContains("区分提示：歌词里的て形")
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assertTextContains("暂无释义", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assertTextContains("暂无读音", substring = true)

        // Edit meaning, pronunciation and recall cue.
        scrollToTag("lexeme_detail_correct")
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_meaning_override_field")
        composeRule.onNodeWithTag("lexeme_meaning_override_field").performScrollTo()
            .performTextInput("留下的て形")
        composeRule.onNodeWithTag("lexeme_pronunciation_override_field").performScrollTo()
            .performTextInput("のこって")
        composeRule.onNodeWithTag("lexeme_recall_cue_field").performScrollTo()
            .performTextReplacement("新的区分提示")
        composeRule.onNodeWithTag("lexeme_recall_cue_save").performScrollTo().performClick()
        composeRule.onNodeWithTag("lexeme_meaning_override_save").performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT) {
            runBlocking {
                val row = database.lexemeDao().lexemeById(first.lexemeId)
                val content = contentOf(first.lexemeId)
                row?.recallCue == "新的区分提示" &&
                    content?.meaningOverride == "留下的て形" &&
                    content?.readingOverride == "のこって"
            }
        }
        composeRule.onNodeWithTag("lexeme_correction_close").performScrollTo().performClick()
        awaitTagGone("lexeme_meaning_override_field")

        awaitTagText("lexeme_detail_meaning", "留下的て形")
        awaitTagText("lexeme_detail_meaning", "我的纠正")
        awaitTagText("lexeme_detail_pronunciation", "のこって")
        awaitTagText("lexeme_detail_recall_cue", "新的区分提示")
        val rowEdited = requireNotNull(database.lexemeDao().lexemeById(first.lexemeId))
        // The creation snapshot columns stay untouched; edits live in the override layer.
        assertNull(rowEdited.baseMeaning)
        assertNull(rowEdited.reading)
        assertNull(rowEdited.ipa)

        // Peer identity is untouched by editing this entry.
        val peerRow = requireNotNull(database.lexemeDao().lexemeById(peer.lexemeId))
        assertEquals("另一义", peerRow.baseMeaning)
        assertNull(peerRow.recallCue)
        assertNull(peerRow.recognitionDefault)
        assertTrue(contentOf(peer.lexemeId)?.meaningOverride == null)

        // Reset deletes only the overrides and restores the confirmed blanks.
        scrollToTag("lexeme_detail_correct")
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_meaning_override_field")
        composeRule.onNodeWithTag("lexeme_meaning_override_clear").performScrollTo().performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_override_clear").performScrollTo().performClick()
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { database.userContentDao().overrides().isEmpty() }
        }
        composeRule.onNodeWithTag("lexeme_correction_close").performScrollTo().performClick()
        awaitTagGone("lexeme_meaning_override_field")
        awaitTagText("lexeme_detail_meaning", "暂无释义")
        awaitTagText("lexeme_detail_pronunciation", "暂无读音")
        composeRule.onNodeWithTag("lexeme_detail_recall_cue")
            .assertTextContains("区分提示：新的区分提示")
        val rowReset = requireNotNull(database.lexemeDao().lexemeById(first.lexemeId))
        assertNull(rowReset.baseMeaning)
        assertNull(rowReset.reading)
        assertTrue(rowReset.learnerCreated)

        // Search returns each created identity once; overrides follow their own identity.
        val search = SearchRepositoryImpl(database.searchDao())
        val hits = search.search("残って").first().filter { it.kind == SearchResultKind.LEXEME }
        assertEquals(2, hits.size)
        assertEquals(setOf(first.lexemeId, peer.lexemeId), hits.mapNotNull { it.lexemeId }.toSet())
        userContent.setOverride(first.lexemeId, com.lyricautopsy.app.data.UserOverrideField.MEANING, "只改甲")
        val editedHits = search.search("只改甲").first().filter { it.kind == SearchResultKind.LEXEME }
        assertEquals(listOf(first.lexemeId), editedHits.mapNotNull { it.lexemeId })
        assertNull(contentOf(peer.lexemeId)?.meaningOverride)
        assertEquals("另一义", requireNotNull(database.lexemeDao().lexemeById(peer.lexemeId)).baseMeaning)
    }

    @Test
    fun reviewAnswerShowsCreatedSnapshotWithoutContextsAndIgnoresImportedFallback() = runBlocking {
        val filled = repository.create(
            NewLexemeDraft(
                language = "ja",
                headword = "残って",
                meaning = "留下的て形",
                writtenReading = "のこって",
                recallCue = "歌词里的て形",
            ),
        ) as com.lyricautopsy.app.library.LexemeCreationOutcome.Created
        val importedLookup = ImportedFieldsLookup { _, _ ->
            flowOf(ImportedLexemeFields(meaning = "导入释义", reading = "导入读音"))
        }

        composeRule.setContent {
            MaterialTheme {
                ReviewDetailScreen(
                    queue = ReviewQueueState(
                        languageTag = "ja",
                        mode = ReviewQueueMode.SINGLE,
                        orderedLexemeIds = listOf(filled.lexemeId),
                    ),
                    entries = listOf(ReviewLexemeEntry(filled.lexemeId, "ja", "残って")),
                    rating = ReviewRating.KNOW,
                    lexemeId = filled.lexemeId,
                    onExit = {},
                    onRerate = {},
                    onNext = {},
                    contextsFlow = flowOf(emptyList()),
                    userContentRepository = userContent,
                    importedFieldsLookup = importedLookup,
                    lexemeRecordFlow = database.lexemeDao().observeHeadword(filled.lexemeId),
                    lexemeLibraryRepository = repository,
                )
            }
        }
        awaitTag("review_detail_answer")
        composeRule.onNodeWithTag("review_detail_base_meaning")
            .assertTextContains("释义：留下的て形")
        composeRule.onNodeWithTag("review_detail_meaning_source")
            .assertTextContains("自建词条", substring = true)
        composeRule.onNodeWithTag("review_detail_pronunciation")
            .assertTextContains("读音（假名）：のこって", substring = true)
        composeRule.onNodeWithTag("review_detail_learner_created").assertExists()
        composeRule.onNodeWithTag("review_detail_recall_cue")
            .assertTextContains("区分提示：歌词里的て形")
        Unit
    }

    // --- helpers ------------------------------------------------------------

    private suspend fun lexemeCount(): Int = database.lexemeDao().lexemes().size

    private suspend fun contentOf(lexemeId: Long): com.lyricautopsy.app.usercontent.LexemeUserContent? =
        observeReviewUserContent(userContent, lexemeId).first()

    private suspend fun preferences(): List<Pair<Long, String>> =
        database.openHelper.readableDatabase.query(
            "SELECT lexemeId, preference FROM lexeme_study_preferences ORDER BY lexemeId ASC",
            emptyArray(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
            }
        }

    private fun clickTag(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
    }

    private fun scrollToTag(tag: String) {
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
