package com.lyricautopsy.app.vocabulary

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.VocabularyManagementScreen
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val REMOVAL_TIMEOUT = 10_000L

/**
 * Ticket 11 through the real management surface: 移除 is offered only where a
 * language has imported entries, the confirmation names the language and its
 * consequences, dismissal changes nothing, confirmation returns that language
 * to its empty state with a notice, the other language and learner data stay
 * intact, and an injected failure rolls back with an available retry.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyDictionaryRemovalUiDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var userContentRepository: UserContentRepository

    @Before
    fun openDatabase() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userContentRepository = UserContentRepositoryImpl(
            database.userContentDao(),
            database.lexemeDao(),
        )
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = REMOVAL_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTagGone(tag: String, timeoutMillis: Long = REMOVAL_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(text: String, timeoutMillis: Long = REMOVAL_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun renderManagement(repository: VocabularyDictionaryImportRepository) {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    VocabularyManagementScreen(
                        dao = database.vocabularyDao(),
                        onBack = {},
                        dictionaryImportRepository = repository,
                        membershipRepository = RoomVocabularyMembershipRepository(database),
                    )
                }
            }
        }
        waitForTag("vocabulary_english")
    }

    @Test
    fun removalNamesLanguageAndConsequencesDismissPreservesThenConfirmEmptiesOnlyThatLanguage() {
        val dueAt = 1_900_000_000_000L
        var lexemeId = 0L
        runBlocking {
            seedEntry("en", "rain", "rain", "noun", "雨", "/reɪn/")
            seedEntry("en", "happy", "happy", "adjective", "高兴", "/ˈhæpi/")
            seedEntry("ja", "明日", "明日", "名詞", "明天", null, "あす")
            setLanguageState("en", "SELECTED", 1L)
            setLanguageState("ja", "ALL", 1L)
            database.vocabularyDao().insertGroup(
                VocabularyGroupEntity("en", "ielts", "IELTS", selected = true),
            )
            database.vocabularyDao().insertGroup(
                VocabularyGroupEntity("ja", "n5", "N5", selected = true),
            )
            database.vocabularyMembershipDao().insertMemberships(
                listOf(
                    VocabularyMembershipEntity("en", "ielts", "rain"),
                    VocabularyMembershipEntity("ja", "n5", "明日"),
                ),
            )
            val line = seedTrackAndLine("I sat by the rain.")
            lexemeId = seedLexeme(line, "rain", "en", REMOVAL_UUID, baseMeaning = "雨")
            userContentRepository.setNote(lexemeId, "保留笔记")
            userContentRepository.addTag(lexemeId, "重点")
            userContentRepository.setFamiliarity(lexemeId, Familiarity.LEARNING)
            userContentRepository.setHidden(lexemeId, true)
            userContentRepository.setOverride(lexemeId, UserOverrideField.MEANING, "我的纠正")
            database.reviewStateDao().upsertState(
                ReviewStateEntity(
                    lexemeId = lexemeId,
                    lastRating = "FUZZY",
                    lastReviewedAt = NOW,
                    dueAt = dueAt,
                    reviewCount = 3,
                    updatedAt = NOW,
                ),
            )
            database.practiceClipDao().insert(
                PracticeClipEntity(
                    externalUuid = "ui-clip-1",
                    trackId = line.trackId,
                    sourceVersionUuid = line.versionUuid,
                    lyricLineId = line.lyricLineId,
                    lineKey = "line-1",
                    lineOrder = 1,
                    contextText = line.normalizedText,
                    occurrenceId = null,
                    utf16Start = 12,
                    utf16End = 16,
                    selectedText = "rain",
                    name = "练习片段",
                    startMs = 1_000L,
                    endMs = 3_000L,
                    source = PRACTICE_CLIP_SOURCE_SONG,
                    estimated = false,
                    createdAt = NOW,
                ),
            )
        }

        val repo = RoomVocabularyDictionaryImportRepository(database)
        renderManagement(repo)
        waitForText("词典词头：2")
        waitForTag("remove_dictionary")
        waitForText("范围：已选分组（1） · 分组成员：1")
        waitForText("IELTS · 1 词")

        // Dialog names the language and explains the loss and what is kept.
        composeRule.onNodeWithTag("remove_dictionary").performScrollTo().performClick()
        waitForTag("remove_dictionary_dialog")
        composeRule.onNodeWithTag("remove_dictionary_dialog_name")
            .assertTextContains("英语", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_dialog_name")
            .assertTextContains("2 个词头", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_consequences")
            .assertTextContains("英语", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_consequences")
            .assertTextContains("导入查词数据", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_consequences")
            .assertTextContains("后续识别候选", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_consequences")
            .assertTextContains("内置词典", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_consequences")
            .assertTextContains("分组成员", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_consequences")
            .assertTextContains("其他语言", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_consequences")
            .assertTextContains("练习片段", substring = true)

        // Cancel changes nothing.
        composeRule.onNodeWithTag("remove_dictionary_cancel").performClick()
        waitForTagGone("remove_dictionary_dialog")
        assertEquals(2, count("vocabulary_entries", "en"))
        assertEquals(2, count("vocabulary_senses", "en"))
        assertEquals(1L, runBlocking { database.lexemeDao().dictionaryRevisionFor("en") })
        waitForText("词典词头：2")
        composeRule.onNodeWithTag("remove_dictionary").assertIsDisplayed()

        // Back / dismiss changes nothing either and stays on management.
        composeRule.onNodeWithTag("remove_dictionary").performScrollTo().performClick()
        waitForTag("remove_dictionary_dialog")
        Espresso.pressBack()
        waitForTagGone("remove_dictionary_dialog")
        waitForText("词库管理")
        assertEquals(2, count("vocabulary_entries", "en"))
        assertEquals(1L, runBlocking { database.lexemeDao().dictionaryRevisionFor("en") })
        waitForText("词典词头：2")

        // Japanese tab names its own language and count in the dialog.
        composeRule.onNodeWithTag("vocabulary_japanese").performClick()
        waitForText("词典词头：1")
        composeRule.onNodeWithTag("remove_dictionary").performScrollTo().performClick()
        waitForTag("remove_dictionary_dialog")
        composeRule.onNodeWithTag("remove_dictionary_dialog_name")
            .assertTextContains("日语", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_dialog_name")
            .assertTextContains("1 个词头", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_cancel").performClick()
        waitForTagGone("remove_dictionary_dialog")
        composeRule.onNodeWithTag("vocabulary_english").performClick()
        waitForText("词典词头：2")

        // Confirm removes English only, shows the empty state and a notice.
        composeRule.onNodeWithTag("remove_dictionary").performScrollTo().performClick()
        waitForTag("remove_dictionary_dialog")
        composeRule.onNodeWithTag("remove_dictionary_confirm").performClick()
        waitForTagGone("remove_dictionary_dialog")
        waitForText("词典为空")
        waitForTag("vocabulary_remove_notice")
        composeRule.onNodeWithTag("vocabulary_remove_notice")
            .assertTextContains("英语", substring = true)
        composeRule.onNodeWithTag("vocabulary_remove_notice")
            .assertTextContains("2 个词头", substring = true)
        composeRule.waitUntil(REMOVAL_TIMEOUT) {
            composeRule.onAllNodesWithTag("remove_dictionary").fetchSemanticsNodes().isEmpty()
        }
        // Scope and group memberships remain visible after dictionary removal.
        waitForText("范围：已选分组（1） · 分组成员：1")
        waitForText("IELTS · 1 词")

        runBlocking {
            assertEquals(0, count("vocabulary_entries", "en"))
            assertEquals(0, count("vocabulary_senses", "en"))
            assertEquals(2L, database.lexemeDao().dictionaryRevisionFor("en"))
            assertEquals("SELECTED" to 2L, languageStateRow("en"))
            // Other language dictionary and its revision are untouched.
            assertEquals(1, count("vocabulary_entries", "ja"))
            assertEquals(1, count("vocabulary_senses", "ja"))
            assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("ja"))
            assertEquals("ALL" to 1L, languageStateRow("ja"))
            // Group memberships, personal content, history, due dates and clips stay.
            assertEquals(2L, count("vocabulary_memberships"))
            assertEquals(listOf("rain"), membershipForms("en", "ielts"))
            assertEquals(listOf("明日"), membershipForms("ja", "n5"))
            assertEquals(1L, count("lexemes"))
            assertEquals(1L, count("occurrences"))
            assertEquals(1L, count("practice_clips"))
            assertEquals(1L, count("user_lexeme_content"))
            assertEquals(1L, count("user_overrides"))
            assertEquals(1L, count("tags"))
            assertEquals(1L, count("lexeme_tags"))
            assertEquals(1L, count("review_states"))
            val lexeme = database.lexemeDao().findByExternalUuid(REMOVAL_UUID)!!
            assertEquals("雨", lexeme.baseMeaning)
            assertEquals("保留笔记", userContentRepository.observeContent(lexemeId).first()!!.note)
            assertEquals(listOf("重点"), userContentRepository.observeTags(lexemeId).first())
            assertEquals(
                "我的纠正",
                userContentRepository.observeOverride(lexemeId, UserOverrideField.MEANING).first(),
            )
            assertEquals(dueAt, database.reviewStateDao().stateFor(lexemeId)!!.dueAt)
            assertEquals(3, database.reviewStateDao().stateFor(lexemeId)!!.reviewCount)
        }

        // The other language still offers 移除 with its count.
        composeRule.onNodeWithTag("vocabulary_japanese").performClick()
        waitForText("词典词头：1")
        waitForTag("remove_dictionary")
        composeRule.onNodeWithTag("remove_dictionary").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_english").performClick()
        waitForText("词典为空")
        assertTrue(composeRule.onAllNodesWithTag("remove_dictionary").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun injectedFailureKeepsDictionaryAndRetryRemovesOnce() {
        runBlocking {
            seedEntry("en", "rain", "rain", "noun", "雨", "/reɪn/")
            setLanguageState("en", "ALL", 1L)
        }
        var failNext = false
        val repo = RoomVocabularyDictionaryImportRepository(database) {
            if (failNext) {
                failNext = false
                throw IllegalStateException("注入移除失败")
            }
        }
        renderManagement(repo)
        waitForText("词典词头：1")
        composeRule.onNodeWithTag("remove_dictionary").performScrollTo().performClick()
        waitForTag("remove_dictionary_dialog")

        // Injected failure keeps the dialog open with a rollback explanation.
        failNext = true
        composeRule.onNodeWithTag("remove_dictionary_confirm").performClick()
        waitForTag("remove_dictionary_error")
        composeRule.onNodeWithTag("remove_dictionary_error")
            .assertTextContains("未修改任何内容", substring = true)
        composeRule.onNodeWithTag("remove_dictionary_dialog").assertIsDisplayed()
        assertEquals(1, count("vocabulary_entries", "en"))
        assertEquals(1, count("vocabulary_senses", "en"))
        assertEquals(1L, runBlocking { database.lexemeDao().dictionaryRevisionFor("en") })

        // Retrying succeeds, commits once and bumps the revision once.
        composeRule.onNodeWithTag("remove_dictionary_confirm").performClick()
        waitForTagGone("remove_dictionary_dialog")
        waitForText("词典为空")
        waitForTag("vocabulary_remove_notice")
        composeRule.onNodeWithTag("vocabulary_remove_notice")
            .assertTextContains("1 个词头", substring = true)
        assertEquals(0, count("vocabulary_entries", "en"))
        assertEquals(0, count("vocabulary_senses", "en"))
        assertEquals(2L, runBlocking { database.lexemeDao().dictionaryRevisionFor("en") })
        composeRule.waitUntil(REMOVAL_TIMEOUT) {
            composeRule.onAllNodesWithTag("remove_dictionary").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun removeActionIsHiddenForAnEmptyLanguageAndShownOnlyWhereEntriesExist() {
        runBlocking {
            seedEntry("ja", "明日", "明日", "名詞", "明天", null, "あす")
            setLanguageState("ja", "ALL", 1L)
        }
        renderManagement(RoomVocabularyDictionaryImportRepository(database))
        waitForText("词典为空")
        assertTrue(composeRule.onAllNodesWithTag("remove_dictionary").fetchSemanticsNodes().isEmpty())

        composeRule.onNodeWithTag("vocabulary_japanese").performClick()
        waitForText("词典词头：1")
        waitForTag("remove_dictionary")
        composeRule.onNodeWithTag("remove_dictionary").assertIsDisplayed()
    }

    // --- fixtures & helpers -------------------------------------------------

    private fun setLanguageState(language: String, scopeMode: String, revision: Long) {
        database.openHelper.writableDatabase.execSQL(
            "INSERT OR REPLACE INTO vocabulary_language_state (language, scopeMode, dictionaryRevision) " +
                "VALUES (?, ?, ?)",
            arrayOf<Any>(language, scopeMode, revision),
        )
    }

    private fun languageStateRow(language: String): Pair<String, Long> =
        database.openHelper.readableDatabase.query(
            "SELECT scopeMode, dictionaryRevision FROM vocabulary_language_state WHERE language = ?",
            arrayOf(language),
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0) to cursor.getLong(1)
        }

    private fun count(table: String): Long =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getLong(0)
        }

    private fun count(table: String, language: String): Long =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM $table WHERE language = ?", arrayOf(language))
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getLong(0)
            }

    private fun membershipForms(language: String, groupKey: String): List<String> =
        runBlocking {
            database.vocabularyMembershipDao().membershipForms(language, groupKey).sorted()
        }

    private suspend fun seedEntry(
        language: String,
        normalized: String,
        display: String,
        pos: String?,
        meaning: String?,
        ipa: String?,
        reading: String? = null,
    ) {
        val dao = database.vocabularyDictionaryDao()
        dao.insertEntry(
            VocabularyEntryEntity(
                language = language,
                normalizedForm = normalized,
                displayForm = display,
                searchKey = normalized,
            ),
        )
        dao.insertSenses(
            listOf(
                VocabularySenseEntity(language, normalized, 0, pos, meaning, ipa, reading),
            ),
        )
    }

    private suspend fun seedTrackAndLine(text: String): LyricLineEntity {
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "removal-track-uuid",
                title = "Rain Song",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "removal-fingerprint",
                createdAt = NOW,
            ),
        )
        database.trackDao().insertLyricLines(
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
                    language = "en",
                    inlineTimingMs = null,
                    validityState = LyricLineValidityState.VALID.storageKey,
                ),
            ),
        )
        return database.trackDao().observeLyricLines(trackId).first().single()
    }

    private suspend fun seedLexeme(
        line: LyricLineEntity,
        form: String,
        language: String,
        uuid: String,
        baseMeaning: String?,
    ): Long {
        val write = LexemeWrite(
            lexeme = LexemeEntity(
                externalUuid = uuid,
                language = language,
                normalizedForm = form,
                displayForm = form,
                partOfSpeech = "noun",
                ipa = null,
                reading = null,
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
                    utf16Start = 12,
                    utf16End = 16,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = NOW,
                ),
            ),
        )
        database.lexemeDao().upsertLexemesForVersion(line.trackId, line.versionUuid, listOf(write))
        return database.lexemeDao().findByExternalUuid(uuid)!!.lexemeId
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val REMOVAL_UUID = "88888888-aaaa-bbbb-cccc-444444444444"
    }
}
