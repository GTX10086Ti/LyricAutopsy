package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.review.ReviewDetailScreen
import com.lyricautopsy.app.review.ReviewLexemeEntry
import com.lyricautopsy.app.review.ReviewQueueMode
import com.lyricautopsy.app.review.ReviewQueueState
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.review.ReviewRecallScreen
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 10 through the real repository and existing screens: detail editor,
 * reset of one field, revealed review answer provenance and clue-free recall.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyCorrectionUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var repository: UserContentRepository

    @Before
    fun openDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        userContentDao = database.userContentDao()
        repository = UserContentRepositoryImpl(userContentDao, lexemeDao)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun editIconAndCorrectActionOpenTheSameEditorAndSaveBothFields() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        repository.setNote(lexemeId, "保留的笔记")
        repository.addTag(lexemeId, "chorus")
        repository.setFamiliarity(lexemeId, Familiarity.LEARNING)
        repository.setHidden(lexemeId, true)
        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "FUZZY",
                lastReviewedAt = NOW,
                dueAt = 1_800_000_000_000L,
                reviewCount = 3,
                updatedAt = NOW,
            ),
        )

        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(lexemeId, lexemeDao, null, null, null, repository) {}
            }
        }
        awaitTag("lexeme_detail_meaning")
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assert(hasText("/ˈlɪŋɡər/ · 内置词典"))
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assert(hasText("逗留 · 内置词典"))

        // The edit icon opens the editor.
        clickTag("lexeme_detail_edit")
        awaitTag("lexeme_meaning_override_field")
        composeRule.onNodeWithTag("lexeme_pronunciation_override_field").assertExists()
        // Dismissing a draft writes nothing.
        inputTag("lexeme_meaning_override_field", "草稿")
        clickTag("lexeme_correction_cancel")
        composeRule.waitForIdle()
        assertNull(runBlocking { repository.observeOverride(lexemeId, UserOverrideField.MEANING).first() })
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assert(hasText("逗留 · 内置词典"))

        // The text action opens the same editor.
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_meaning_override_field")
        inputTag("lexeme_meaning_override_field", "久久不散")
        inputTag("lexeme_pronunciation_override_field", "/ˈlɪŋɡə/")
        clickTag("lexeme_meaning_override_save")
        awaitOverride(lexemeId, UserOverrideField.MEANING, "久久不散")
        awaitOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")

        clickTag("lexeme_correction_close")
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTagCount("lexeme_detail_meaning", "久久不散 · 我的纠正")
        }
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assert(hasText("/ˈlɪŋɡə/ · 我的纠正"))
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assert(hasText("久久不散 · 我的纠正"))

        // Reset only the pronunciation against a changed built-in fallback.
        lexemeDao.refreshLexemeDictionaryFields(
            lexemeId = lexemeId,
            displayForm = "linger",
            partOfSpeech = "verb",
            ipa = "/ˈlɪŋə(r)/",
            reading = null,
            baseMeaning = "新释义",
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        )
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_pronunciation_override_clear")
        clickTag("lexeme_pronunciation_override_clear")
        awaitOverride(lexemeId, UserOverrideField.IPA, null)
        clickTag("lexeme_correction_close")
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTagCount("lexeme_detail_pronunciation", "/ˈlɪŋə(r)/ · 内置词典")
        }
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assert(hasText("久久不散 · 我的纠正"))

        // The other correction, note, tags, familiarity, hidden flag and schedule survive.
        assertEquals("久久不散", repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        val content = repository.observeContent(lexemeId).first()!!
        assertEquals("保留的笔记", content.note)
        assertEquals(listOf("chorus"), repository.observeTags(lexemeId).first())
        assertEquals(Familiarity.LEARNING, content.familiarity)
        assertEquals(true, content.hidden)
        val state = database.reviewStateDao().stateFor(lexemeId)!!
        assertEquals(1_800_000_000_000L, state.dueAt)
        assertEquals(3, state.reviewCount)

        // Reset the meaning too; the changed built-in fallback is revealed.
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_meaning_override_clear")
        clickTag("lexeme_meaning_override_clear")
        awaitOverride(lexemeId, UserOverrideField.MEANING, null)
        clickTag("lexeme_correction_close")
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTagCount("lexeme_detail_meaning", "新释义 · 内置词典")
        }
    }

    @Test
    fun japaneseEditorOffersKanaAndSavesTheReadingIndependently() = runBlocking {
        val line = seedTrackAndLine("声だけが残っている。", language = "ja", trackUuid = "track-ja")
        val lexemeId = seedLexeme(
            line = line,
            form = "残る",
            language = "ja",
            uuid = "uuid-ja",
            baseMeaning = "残留",
            reading = "のこる",
        )
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(lexemeId, lexemeDao, null, null, null, repository) {}
            }
        }
        awaitTag("lexeme_detail_pronunciation")
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assert(hasText("のこる · 内置词典"))
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_pronunciation_override_field")
        inputTag("lexeme_meaning_override_field", "留下")
        inputTag("lexeme_pronunciation_override_field", "のこり")
        clickTag("lexeme_meaning_override_save")
        awaitOverride(lexemeId, UserOverrideField.MEANING, "留下")
        awaitOverride(lexemeId, UserOverrideField.READING, "のこり")
        clickTag("lexeme_correction_close")
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTagCount("lexeme_detail_pronunciation", "のこり · 我的纠正")
        }
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assert(hasText("留下 · 我的纠正"))
        assertNull(repository.observeOverride(lexemeId, UserOverrideField.IPA).first())
    }

    @Test
    fun resetWithMissingFallbackShowsMissingLabelsAndKeepsOtherCorrection() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        lexemeDao.refreshLexemeDictionaryFields(
            lexemeId = lexemeId,
            displayForm = "linger",
            partOfSpeech = null,
            ipa = null,
            reading = null,
            baseMeaning = null,
            meaningSource = null,
        )
        repository.setNote(lexemeId, "保留笔记")
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "我的释义")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/x/")
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(lexemeId, lexemeDao, null, null, null, repository) {}
            }
        }
        awaitTag("lexeme_detail_pronunciation")
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_pronunciation_override_clear")
        clickTag("lexeme_pronunciation_override_clear")
        awaitOverride(lexemeId, UserOverrideField.IPA, null)
        clickTag("lexeme_correction_close")
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTagCount("lexeme_detail_pronunciation", "暂无读音")
        }
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assert(hasText("我的释义 · 我的纠正"))
        assertEquals("我的释义", repository.observeOverride(lexemeId, UserOverrideField.MEANING).first())
        assertEquals("保留笔记", repository.observeContent(lexemeId).first()!!.note)
    }

    @Test
    fun revealedReviewAnswerShowsMyCorrectionForChangedFieldsAndRecallStaysClueFree() = runBlocking {
        val lineA = seedTrackAndLine("Every memory seems to linger here.", trackUuid = "track-a")
        val lexemeId = seedLexeme(lineA, "linger", "en")
        val lineB = seedTrackAndLine("Linger in the dark.", trackUuid = "track-b")
        seedOccurrenceFor(lineB, "linger", "en", UUID)
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "久久不散")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")

        val contextsFlow = lexemeDao.observeLexemeContexts(lexemeId, "en")
        val entry = ReviewLexemeEntry(lexemeId, "en", "linger")
        val queue = ReviewQueueState(
            languageTag = "en",
            mode = ReviewQueueMode.SINGLE,
            orderedLexemeIds = listOf(lexemeId),
        )
        composeRule.setContent {
            MaterialTheme {
                ReviewDetailScreen(
                    queue = queue,
                    entries = listOf(entry),
                    rating = ReviewRating.FUZZY,
                    lexemeId = lexemeId,
                    onExit = {},
                    onRerate = {},
                    onNext = {},
                    contextsFlow = contextsFlow,
                    userContentRepository = repository,
                )
            }
        }
        awaitTag("review_detail_pronunciation")
        composeRule.onNodeWithTag("review_detail_pronunciation")
            .assertTextEquals("IPA：/ˈlɪŋɡə/ · 我的纠正")
        composeRule.onNodeWithTag("review_detail_meaning_source")
            .assertTextEquals("释义来源：我的纠正")
        composeRule.onNodeWithTag("review_detail_base_meaning")
            .assertTextEquals("释义：久久不散")
        // Both Songs' active occurrences remain readable as contexts.
        assertEquals(2, composeRule.onAllNodesWithTag("review_context_track").fetchSemanticsNodes().size)
    }

    @Test
    fun recallRemainsClueFreeWhileCorrectionsAreStored() = runBlocking {
        val line = seedTrackAndLine("Every memory seems to linger in the dark.")
        val lexemeId = seedLexeme(line, "linger", "en")
        repository.setOverride(lexemeId, UserOverrideField.MEANING, "久久不散")
        repository.setOverride(lexemeId, UserOverrideField.IPA, "/ˈlɪŋɡə/")
        val entry = ReviewLexemeEntry(lexemeId, "en", "linger")
        composeRule.setContent {
            MaterialTheme {
                ReviewRecallScreen(
                    queue = ReviewQueueState(
                        languageTag = "en",
                        mode = ReviewQueueMode.SINGLE,
                        orderedLexemeIds = listOf(lexemeId),
                    ),
                    entries = listOf(entry),
                    onExit = {},
                    onSelectRating = { _, _ -> },
                )
            }
        }
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        listOf("久久不散", "我的纠正", "/ˈlɪŋɡə/", "IPA", "释义").forEach { token ->
            composeRule.onAllNodes(hasText(token, substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().let { assertEquals("recall leaked $token", 0, it.size) }
        }
    }

    // --- helpers ------------------------------------------------------------

    private fun clickTag(tag: String) {
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun inputTag(tag: String, text: String) {
        composeRule.onNodeWithTag(tag).performScrollTo().performTextInput(text)
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasTestTag(tag))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitOverride(lexemeId: Long, field: UserOverrideField, expected: String?) {
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { repository.observeOverride(lexemeId, field).first() } == expected
        }
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(
        tag: String,
        expected: String,
    ): Boolean = onAllNodes(androidx.compose.ui.test.hasTestTag(tag))
        .fetchSemanticsNodes().any { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
                ?.any { it.text.contains(expected) } == true
        }

    private suspend fun seedTrackAndLine(
        text: String,
        language: String = "en",
        trackUuid: String = "track-uuid",
    ): LyricLineEntity {
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "$trackUuid-${System.nanoTime()}",
                title = "Song $trackUuid",
                artist = null,
                durationMs = null,
                primaryLanguage = language,
                sourceFingerprint = "$trackUuid-fingerprint-${System.nanoTime()}",
                createdAt = NOW,
            ),
        )
        trackDao.insertLyricLines(
            listOf(
                LyricLineEntity(
                    trackId = trackId,
                    lineOrder = 1,
                    rawStartTimeMs = 1_000L,
                    rawEndTimeMs = null,
                    rawLineNumber = 1,
                    rawText = text,
                    startTimeMs = 1_000L,
                    endTimeMs = 3_000L,
                    timingSource = LyricTimingSource.DERIVED.storageKey,
                    normalizedText = text,
                    language = language,
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        return trackDao.observeLyricLines(trackId).first().single()
    }

    private suspend fun seedLexeme(
        line: LyricLineEntity,
        form: String,
        language: String,
        uuid: String = UUID,
        baseMeaning: String? = "逗留",
        reading: String? = null,
    ): Long {
        val write = LexemeWrite(
            lexeme = LexemeEntity(
                externalUuid = uuid,
                language = language,
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = "verb",
                ipa = if (language == "en") "/ˈlɪŋɡər/" else null,
                reading = reading,
                baseMeaning = baseMeaning,
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = NOW,
            ),
            occurrences = listOf(
                OccurrenceEntity(
                    lexemeId = 0L,
                    lyricLineId = line.lyricLineId,
                    language = language,
                    surface = form,
                    utf16Start = 0,
                    utf16End = form.length.coerceAtMost(line.normalizedText.length),
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
        lexemeDao.upsertLexemesForVersion(line.trackId, line.versionUuid, listOf(write))
        return lexemeDao.findByExternalUuid(uuid)!!.lexemeId
    }

    private suspend fun seedOccurrenceFor(
        line: LyricLineEntity,
        form: String,
        language: String,
        uuid: String,
    ): Long {
        val existing = lexemeDao.findByExternalUuid(uuid)!!
        val write = LexemeWrite(
            lexeme = existing.copy(),
            occurrences = listOf(
                OccurrenceEntity(
                    lexemeId = 0L,
                    lyricLineId = line.lyricLineId,
                    language = language,
                    surface = form,
                    utf16Start = 0,
                    utf16End = form.length,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
        lexemeDao.upsertLexemesForVersion(line.trackId, line.versionUuid, listOf(write))
        return lexemeDao.findByExternalUuid(uuid)!!.lexemeId
    }

    private companion object {
        const val TIMEOUT = 5_000L
        const val NOW = 1_700_000_000_000L
        const val UUID = "77777777-aaaa-bbbb-cccc-444444444444"
    }
}
