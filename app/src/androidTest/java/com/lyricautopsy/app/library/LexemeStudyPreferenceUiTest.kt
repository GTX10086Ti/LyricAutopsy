package com.lyricautopsy.app.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.UserContentDao
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.study.RoomStudyPreferenceRepository
import com.lyricautopsy.app.study.SCOPE_FIXED_NOW
import com.lyricautopsy.app.study.StudyPreference
import com.lyricautopsy.app.study.StudyPreferenceRepository
import com.lyricautopsy.app.study.seedAfterTheRainFixture
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.first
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
 * Ticket 14 detail-view contract through the real Room database and
 * repositories: group badges, separate Study preference and Familiarity
 * controls with effective reasons, immediate persistence, independent hidden
 * toggle, preserved history/due dates and read-only dictionary-only detail.
 */
@RunWith(AndroidJUnit4::class)
class LexemeStudyPreferenceUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var lexemeDao: LexemeDao
    private lateinit var userContentDao: UserContentDao
    private lateinit var userContentRepository: UserContentRepository
    private lateinit var studyRepository: StudyPreferenceRepository

    @Before
    fun openDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        lexemeDao = database.lexemeDao()
        userContentDao = database.userContentDao()
        userContentRepository = UserContentRepositoryImpl(userContentDao, lexemeDao)
        studyRepository = RoomStudyPreferenceRepository(database)
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun detailShowsGroupBadgesAndSeparatePreferenceAndFamiliarityReasons() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        renderDetail(ids.harbor)

        awaitTag("lexeme_study_section")
        composeRule.onNodeWithTag("lexeme_detail_groups")
            .assertTextContains("IELTS", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_groups")
            .assertTextContains("CET-6", substring = true)
        scrollToTag("lexeme_preference_follow")
        composeRule.onNodeWithTag("lexeme_preference_follow").assertIsSelected()
        composeRule.onNodeWithTag("lexeme_study_groups")
            .assertTextContains("IELTS", substring = true)
        composeRule.onNodeWithTag("lexeme_study_groups")
            .assertTextContains("CET-6", substring = true)
        awaitTagText("lexeme_preference_reason", "跟随分组")
        awaitTagText("lexeme_preference_reason", "已选分组 IELTS")
        awaitTagText("lexeme_preference_reason", "已纳入学习范围")
        composeRule.onNodeWithTag("lexeme_study_familiarity_unknown").assertIsSelected()
        awaitTagText("lexeme_mastery_reason", "未知")
        awaitTagText("lexeme_mastery_reason", "已到期")
        // Separate controls: the labels exist independently.
        composeRule.onNodeWithText("学习偏好").assertExists()
        composeRule.onNodeWithText("熟悉度").assertExists()
        Unit
    }

    @Test
    fun preferenceAndFamiliarityApplyImmediatelyAndHiddenStaysIndependent() = runBlocking {
        val ids = database.seedAfterTheRainFixture()
        userContentRepository.setNote(ids.rain, "保留的笔记")
        val harborStateBefore = requireNotNull(database.reviewStateDao().stateFor(ids.harbor))
        val renderNonce = mutableIntStateOf(0)
        val target = mutableStateOf(ids.rain)
        composeRule.setContent {
            MaterialTheme {
                key(renderNonce.intValue) {
                    LexemeLookup(
                        id = target.value,
                        dao = lexemeDao,
                        lyrics = null,
                        media = null,
                        playback = null,
                        userContentRepository = userContentRepository,
                        studyRepository = studyRepository,
                        now = SCOPE_FIXED_NOW,
                        close = {},
                    )
                }
            }
        }

        awaitTag("lexeme_study_section")
        scrollToTag("lexeme_preference_follow")
        composeRule.onNodeWithTag("lexeme_preference_follow").assertIsSelected()
        awaitTagText("lexeme_preference_reason", "跟随分组")
        awaitTagText("lexeme_preference_reason", "不属于已选分组 IELTS")
        awaitTagText("lexeme_preference_reason", "未纳入学习范围")

        // Force rain: applies immediately, reason updates, eligibility enters scope.
        clickTag("lexeme_preference_force")
        awaitPreference(ids.rain, StudyPreference.FORCE)
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}") } == "FORCE"
        }
        awaitSelected("lexeme_preference_force")
        awaitTagText("lexeme_preference_reason", "强制学习")
        awaitTagText("lexeme_preference_reason", "已纳入学习范围")
        awaitTagText("lexeme_mastery_reason", "新词")
        // Familiarity, hidden and history were not touched.
        awaitSelected("lexeme_study_familiarity_unknown")
        val rainForcedContent = requireNotNull(userContentDao.content(ids.rain))
        assertTrue(rainForcedContent.hidden)
        assertEquals(Familiarity.UNKNOWN.storageKey, rainForcedContent.familiarity)
        assertEquals("保留的笔记", rainForcedContent.note)
        assertNull(database.reviewStateDao().stateFor(ids.rain))
        assertEquals(harborStateBefore, database.reviewStateDao().stateFor(ids.harbor))
        assertEquals(0, database.reviewEventDao().count())

        // Familiarity chip applies immediately without resetting preference or hidden.
        clickTag("lexeme_study_familiarity_known")
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { userContentDao.content(ids.rain)?.familiarity } == Familiarity.KNOWN.storageKey
        }
        awaitSelected("lexeme_study_familiarity_known")
        awaitSelected("lexeme_preference_force")
        awaitTagText("lexeme_preference_reason", "强制学习")
        awaitTagText("lexeme_mastery_reason", "已掌握")
        awaitTagText("lexeme_mastery_reason", "不会作为新词")
        val rainMastered = requireNotNull(userContentDao.content(ids.rain))
        assertTrue(rainMastered.hidden)
        assertEquals("保留的笔记", rainMastered.note)
        assertNull(database.reviewStateDao().stateFor(ids.rain))
        assertEquals(0, database.reviewEventDao().count())

        // The hidden toggle remains independent of preference and familiarity.
        scrollToTag("lexeme_detail_correct")
        clickTag("lexeme_detail_correct")
        awaitTag("lexeme_hidden_toggle")
        composeRule.onNodeWithTag("lexeme_hidden_toggle")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { userContentDao.content(ids.rain)?.hidden } == false
        }
        clickTag("lexeme_correction_close")
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag("lexeme_hidden_toggle").fetchSemanticsNodes().isEmpty()
        }
        val rainUnhidden = requireNotNull(userContentDao.content(ids.rain))
        assertEquals(false, rainUnhidden.hidden)
        assertEquals(Familiarity.KNOWN.storageKey, rainUnhidden.familiarity)
        assertEquals("保留的笔记", rainUnhidden.note)
        assertEquals(
            "FORCE",
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"),
        )
        scrollToTag("lexeme_preference_force")
        awaitSelected("lexeme_preference_force")

        // Ignore excludes automatically while keeping familiarity, visibility and history.
        clickTag("lexeme_preference_ignore")
        awaitPreference(ids.rain, StudyPreference.IGNORE)
        awaitSelected("lexeme_preference_ignore")
        awaitTagText("lexeme_preference_reason", "忽略")
        awaitTagText("lexeme_preference_reason", "保留查询、听力与学习历史")
        awaitSelected("lexeme_study_familiarity_known")
        assertEquals(false, requireNotNull(userContentDao.content(ids.rain)).hidden)
        assertEquals(harborStateBefore, database.reviewStateDao().stateFor(ids.harbor))
        assertEquals(0, database.reviewEventDao().count())

        // Returning to FOLLOW deletes only rain's row and restores the group reason.
        clickTag("lexeme_preference_follow")
        composeRule.waitUntil(TIMEOUT) {
            runBlocking { text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}") } == null
        }
        awaitSelected("lexeme_preference_follow")
        awaitTagText("lexeme_preference_reason", "不属于已选分组 IELTS")
        awaitSelected("lexeme_study_familiarity_known")

        // Change a choice, then reopen the same lexeme as from another Song:
        // the single stored choice is shown again after a fresh composition.
        clickTag("lexeme_preference_force")
        awaitPreference(ids.rain, StudyPreference.FORCE)
        assertTrue(runBlocking { studyRepository.observeLexemeDetail(ids.rain, SCOPE_FIXED_NOW).first() } != null)
        scrollToTag("lexeme_preference_force")
        composeRule.runOnUiThread { renderNonce.intValue += 1 }
        awaitTag("lexeme_study_section")
        scrollToTag("lexeme_preference_force")
        awaitSelected("lexeme_preference_force")
        awaitTagText("lexeme_preference_reason", "强制学习")
        awaitSelected("lexeme_study_familiarity_known")
        assertEquals(
            "FORCE",
            text("SELECT preference FROM lexeme_study_preferences WHERE lexemeId = ${ids.rain}"),
        )
        assertEquals(0, database.reviewEventDao().count())
        Unit
    }

    @Test
    fun ungroupedLexemeShowsNoGroupBadgeAndExplainsSkip() = runBlocking {
        database.seedAfterTheRainFixture()
        val soloId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "ticket14-solo",
                language = "en",
                normalizedForm = "solo",
                displayForm = "solo",
                partOfSpeech = null,
                ipa = null,
                reading = null,
                baseMeaning = null,
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = SCOPE_FIXED_NOW,
            ),
        )
        renderDetail(soloId)

        awaitTag("lexeme_study_section")
        composeRule.onNodeWithTag("lexeme_detail_groups")
            .assertTextContains("暂无分组", substring = true)
        scrollToTag("lexeme_preference_follow")
        composeRule.onNodeWithTag("lexeme_study_groups")
            .assertTextContains("暂无分组", substring = true)
        awaitTagText("lexeme_preference_reason", "跟随分组")
        awaitTagText("lexeme_preference_reason", "不属于已选分组 IELTS")
        awaitTagText("lexeme_preference_reason", "未纳入学习范围")
        Unit
    }

    @Test
    fun dictionaryOnlyDetailHasNoStudyPreferenceOrFamiliarityControls() = runBlocking {
        database.vocabularyDictionaryDao().insertEntry(
            VocabularyEntryEntity("en", "habit", "habit", "habit"),
        )
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "ielts", "IELTS", selected = true),
        )
        database.vocabularyMembershipDao().insertMemberships(
            listOf(VocabularyMembershipEntity("en", "ielts", "habit")),
        )
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    language = "en",
                    normalizedForm = "habit",
                    displayForm = "habit",
                    dao = lexemeDao,
                    onBack = {},
                )
            }
        }
        awaitTag("lexeme_detail_meaning")
        composeRule.onNodeWithTag("lexeme_detail_groups")
            .assertTextContains("IELTS", substring = true)
        composeRule.onNodeWithTag("lexeme_study_section").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_preference_follow").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_study_familiarity_unknown").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_detail_correct").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_detail_edit").assertDoesNotExist()
        composeRule.onAllNodesWithTag("lexeme_preference_force").fetchSemanticsNodes().let {
            assertTrue(it.isEmpty())
        }
        assertNull(lexemeDao.findLexeme("en", "habit"))
        Unit
    }

    // --- helpers ------------------------------------------------------------

    private fun renderDetail(lexemeId: Long) {
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    id = lexemeId,
                    dao = lexemeDao,
                    lyrics = null,
                    media = null,
                    playback = null,
                    userContentRepository = userContentRepository,
                    studyRepository = studyRepository,
                    now = SCOPE_FIXED_NOW,
                    close = {},
                )
            }
        }
    }

    private fun clickTag(tag: String) {
        composeRule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun scrollToTag(tag: String) {
        // The detail list's Room flows can settle after the first tag appears;
        // measure/scroll only once Compose is idle to avoid a stale item index.
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_detail_list")
            .performScrollToNode(hasTestTag(tag))
        composeRule.waitForIdle()
    }

    private fun awaitSelected(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Selected) == true
            }
        }
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(TIMEOUT) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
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

    private suspend fun awaitPreference(lexemeId: Long, expected: StudyPreference) {
        composeRule.waitUntil(TIMEOUT) {
            runBlocking {
                val detail = studyRepository.observeLexemeDetail(lexemeId, SCOPE_FIXED_NOW).first()
                detail?.preference == expected
            }
        }
    }

    private fun text(sql: String): String? =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }

    private companion object {
        const val TIMEOUT = 30_000L
    }
}
