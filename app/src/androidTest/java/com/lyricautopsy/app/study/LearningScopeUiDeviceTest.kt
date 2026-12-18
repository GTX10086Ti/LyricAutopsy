package com.lyricautopsy.app.study

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Ticket 13 scope editor through the real production screen and Room repository. */
@RunWith(AndroidJUnit4::class)
class LearningScopeUiDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: LyricAutopsyDatabase
    private val closed = AtomicBoolean(false)
    private val openState = mutableStateOf(true)
    private val componentKey = mutableStateOf(0)

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
        Unit
    }

    private fun renderScope(repository: LearningScopeRepository, initialLanguage: String = "en") {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (openState.value) {
                        key(componentKey.value) {
                            LearningScopeScreen(
                                repository = repository,
                                initialLanguage = initialLanguage,
                                onBack = {
                                    closed.set(true)
                                    openState.value = false
                                },
                            )
                        }
                    }
                }
            }
        }
        Unit
    }

    private fun reopenScope(initialLanguage: String = "en") {
        composeRule.runOnUiThread {
            closed.set(false)
            componentKey.value += 1
            openState.value = true
        }
        Unit
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        Unit
    }

    private fun waitForTag(tag: String) {
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        Unit
    }

    private fun waitClosed() {
        composeRule.waitUntil(10_000) { closed.get() }
        Unit
    }

    private fun waitForReopenClosed() {
        composeRule.waitUntil(10_000) { closed.get() }
        Unit
    }

    @Test
    fun freshLibraryStartsInAllAndCancelOrBackDiscardsDraft() = runBlocking {
        database.lexemeDao().insertLexeme(lexeme("en", "happy"))
        database.lexemeDao().insertLexeme(lexeme("en", "rain"))
        val repository = RoomLearningScopeRepository(database)
        renderScope(repository)

        waitForTag("scope_proposal_totals")
        composeRule.onNodeWithTag("scope_proposal_totals", useUnmergedTree = true)
            .assert(hasText("已保存 2 → 应用后 2"))
        composeRule.onNodeWithTag("scope_mode_all").assertIsSelected()
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().assertIsOff()

        // Edit a draft, then Cancel: nothing is persisted.
        composeRule.onNodeWithTag("scope_mode_selected").performClick()
        waitForText("已保存 2 → 应用后 0")
        composeRule.onNodeWithTag("scope_empty_warning")
            .performScrollTo()
            .assert(hasText("未选择分组，仅保留强制学习的词条", substring = true))
        composeRule.onNodeWithTag("scope_cancel").performClick()
        waitClosed()
        assertEquals(0, intValue("SELECT COUNT(*) FROM vocabulary_language_state"))
        assertEquals(0, intValue("SELECT COUNT(*) FROM vocabulary_groups WHERE selected = 1"))

        // Reopen starts from saved ALL again; Back also discards a draft.
        reopenScope()
        waitForText("已保存 2 → 应用后 2")
        composeRule.onNodeWithTag("scope_mode_selected").performClick()
        waitForText("已保存 2 → 应用后 0")
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        waitClosed()
        assertEquals(0, intValue("SELECT COUNT(*) FROM vocabulary_language_state"))
        assertEquals(0, intValue("SELECT COUNT(*) FROM vocabulary_groups WHERE selected = 1"))
        Unit
    }

    @Test
    fun previewApplyReopenAndLanguageSwitchDoesNotCommitPreviousDraft() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        renderScope(repository)

        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_group_encountered_ielts", useUnmergedTree = true)
            .assert(hasText("已遇到 4 词"))
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("scope_group_cet-4").performScrollTo().assertIsOff()

        // Japanese tab loads its saved settings; editing it and switching away
        // discards that draft and commits nothing.
        composeRule.onNodeWithTag("scope_language_ja").performClick()
        waitForText("已保存 3 → 应用后 3")
        composeRule.onNodeWithTag("scope_group_encountered_n5", useUnmergedTree = true)
            .assert(hasText("已遇到 2 词"))
        composeRule.onNodeWithTag("scope_group_encountered_n2", useUnmergedTree = true)
            .assert(hasText("已遇到 0 词"))
        composeRule.onNodeWithTag("scope_group_n5").performScrollTo().performClick()
        waitForText("已保存 3 → 应用后 1")
        composeRule.onNodeWithTag("scope_language_en").performClick()
        waitForText("已保存 4 → 应用后 4")
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='ja' AND groupKey='n5'"))
        assertEquals("SELECTED", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='ja'"))

        // Draft CET-4 addition previews 4 → 7, but switching language before
        // Apply drops it without writing.
        composeRule.onNodeWithTag("scope_group_cet-4").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 7")
        composeRule.onNodeWithTag("scope_language_ja").performClick()
        waitForText("已保存 3 → 应用后 3")
        composeRule.onNodeWithTag("scope_language_en").performClick()
        waitForText("已保存 4 → 应用后 4")
        assertEquals(0, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))

        // Preview again and apply: mode + selected flags commit together.
        composeRule.onNodeWithTag("scope_group_cet-4").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 7")
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitClosed()
        assertEquals("SELECTED", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='ielts'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))
        assertEquals(4, intValue("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(2, intValue("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language='ja'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='ja' AND groupKey='n5'"))
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='ja' AND groupKey='n4'"))

        // Reopen (fresh screen) shows the same choice and 7 total.
        reopenScope()
        waitForText("已保存 7 → 应用后 7")
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().assertIsOn()
        composeRule.onNodeWithTag("scope_group_cet-4").performScrollTo().assertIsOn()
        Unit
    }

    @Test
    fun explicitEmptySelectionWarnsAndOffersReturnToAll() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        renderScope(repository)
        waitForText("已保存 4 → 应用后 4")

        // Switching to SELECTED shows the saved IELTS selection; returning to
        // ALL keeps that group selected and previews all 8.
        composeRule.onNodeWithTag("scope_mode_selected").performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_return_to_all").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 8")
        composeRule.onNodeWithTag("scope_mode_all").assertIsSelected()
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().assertIsOn()

        // Explicitly empty selection warns with the real count of 0.
        composeRule.onNodeWithTag("scope_mode_selected").performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 0")
        composeRule.onNodeWithTag("scope_empty_warning")
            .performScrollTo()
            .assert(hasText("未选择分组，仅保留强制学习的词条", substring = true))
        composeRule.onNodeWithTag("scope_empty_warning")
            .assert(hasText("当前应用后 0 词", substring = true))
        composeRule.onNodeWithTag("scope_apply")
            .assertIsEnabled()
            .assert(hasText("应用范围 · 0 词"))
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitClosed()
        assertEquals("SELECTED", stringValue("SELECT scopeMode FROM vocabulary_language_state WHERE language='en'"))
        assertEquals(0, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='ielts'"))
        assertEquals(0, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))

        reopenScope()
        waitForText("已保存 0 → 应用后 0")
        composeRule.onNodeWithTag("scope_empty_warning")
            .performScrollTo()
            .assert(hasText("未选择分组，仅保留强制学习的词条", substring = true))
        Unit
    }

    @Test
    fun staleGroupSelectionIsRejectedThenRefreshesProposalAndApplies() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        renderScope(repository)
        waitForText("已保存 4 → 应用后 4")

        composeRule.onNodeWithTag("scope_group_cet-4").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 7")

        // Membership changes after the preview.
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM vocabulary_memberships WHERE language='en' AND groupKey='cet-4'",
        )
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitForTag("scope_stale_proposal")
        composeRule.onNodeWithTag("scope_stale_proposal")
            .performScrollTo()
            .assert(hasText("刷新预览", substring = true))
        // Proposal refreshed from live state; no writes happened.
        waitForText("已保存 4 → 应用后 4")
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='ielts'"))
        assertEquals(0, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))

        // Confirming the refreshed proposal applies cleanly.
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitForReopenClosed()
        assertEquals(1, intValue("SELECT selected FROM vocabulary_groups WHERE language='en' AND groupKey='cet-4'"))
        assertEquals(4, intValue("SELECT dictionaryRevision FROM vocabulary_language_state WHERE language='en'"))
        Unit
    }

    private fun lexeme(language: String, form: String) = LexemeEntity(
        externalUuid = "ui-${System.nanoTime()}-$language-$form",
        language = language,
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = null,
        ipa = null,
        reading = null,
        baseMeaning = null,
        meaningSource = LexemeProvenance.DICTIONARY.storageKey,
        createdAt = System.currentTimeMillis(),
    )

    private fun stringValue(sql: String): String? =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    private fun intValue(sql: String): Int =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else -1
        }
}
