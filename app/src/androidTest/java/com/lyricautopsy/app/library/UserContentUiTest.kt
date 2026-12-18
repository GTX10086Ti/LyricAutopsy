package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performImeAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.usercontent.ExportedHiddenGrammarPoint
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRestoreResult
import com.lyricautopsy.app.usercontent.normalizeTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T09 UI contract on the detail screen: hidden lexemes leave the list and come
 * back through an explicit switch, a correction is rendered as a correction, and
 * a caller without a user-content layer keeps the read-only T08 card.
 */
@RunWith(AndroidJUnit4::class)
class UserContentCardUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aHiddenLexemeLeavesTheListUntilHiddenOnesAreShown() {
        setDetailContent(
            repository = FakeUserContentRepository(
                initial = mapOf(100L to LexemeUserContent(lexemeId = 100L, hidden = true)),
            ),
        )
        composeRule.onNodeWithTag("mode_lexemes").performClick()

        // Filtered out by default, and the count is what makes it reversible: the
        // summary states visible and total so a hidden card is not "deleted".
        composeRule.onNodeWithTag("lexeme_browser_summary")
            .assert(hasText("可见 2 / 共 3 个词条", substring = true))
        composeRule.onNodeWithTag("lexeme_card_100").assertDoesNotExist()
        composeRule.onNodeWithTag("hidden_lexeme_count")
            .assert(hasText("显示已隐藏（1）"))

        composeRule.onNodeWithTag("show_hidden_lexemes").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lexeme_browser_summary")
            .assert(hasText("可见 3 / 共 3 个词条", substring = true))
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_100"))
        composeRule.onNodeWithTag("lexeme_card_100").assertExists()
        // The state is written, not only implied by the list.
        composeRule.onNodeWithTag("lexeme_hidden_marker", useUnmergedTree = true).assertExists()
    }

    @Test
    fun whenEveryLexemeIsHiddenTheStateIsStatedNotSilent() {
        setDetailContent(
            repository = FakeUserContentRepository(
                initial = LEXEMES.associate { it.lexemeId to LexemeUserContent(it.lexemeId, hidden = true) },
            ),
        )
        composeRule.onNodeWithTag("mode_lexemes").performClick()

        composeRule.onNodeWithTag("lexemes_all_hidden")
            .assertIsDisplayed()
            .assert(hasText("全部词条已隐藏", substring = true))
    }

    @Test
    fun aMeaningCorrectionIsShownAsACorrection() {
        setDetailContent(
            repository = FakeUserContentRepository(
                initial = mapOf(
                    100L to LexemeUserContent(lexemeId = 100L, meaningOverride = "（此处）久久不散"),
                ),
            ),
        )
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_base_meaning")
            .assert(hasText("基础释义：（此处）久久不散（我的纠正）", substring = true))
        composeRule.onNodeWithTag("lexeme_meaning_source")
            .assert(hasText("释义来源：我的纠正", substring = true))
    }

    @Test
    fun savingANoteThroughTheCardReachesTheRepository() {
        val repository = FakeUserContentRepository()
        setDetailContent(repository)
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_user_content").assertExists()
        composeRule.onNodeWithTag("lexeme_note_field").performTextInput("副歌反复出现")
        // The save button sits below the fold of a card taller than the screen;
        // invoking the click semantics action keeps the assertion about the
        // wiring instead of about touch coordinates.
        composeRule.onNodeWithTag("lexeme_note_save")
            .performSemanticsAction(SemanticsActions.OnClick)
        // The write goes through a coroutine on the screen's scope, so wait for it.
        composeRule.waitUntil(timeoutMillis = 5_000) {
            repository.state.value[100L]?.note == "副歌反复出现"
        }

        assertEquals("副歌反复出现", repository.state.value.getValue(100L).note)
    }

    @Test
    fun tagFieldDoneActionAddsTheTagAndClearsTheDraft() {
        val repository = FakeUserContentRepository()
        setDetailContent(repository)
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_tag_input").performTextInput("chorus")
        composeRule.onNodeWithTag("lexeme_tag_input").performImeAction()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            repository.state.value[100L]?.tags?.contains("chorus") == true
        }

        assertEquals(listOf("chorus"), repository.state.value.getValue(100L).tags)
        composeRule.onNodeWithTag("lexeme_tag_input").assert(hasText(""))
    }

    @Test
    fun exportAndRestoreEntriesAreAvailableWithAUserContentLayer() {
        setDetailContent(FakeUserContentRepository())
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_transfer_user_content").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("user_content_transfer_song")
            .assertIsDisplayed().assert(hasText("Midnight Static", substring = true))
        composeRule.onNodeWithTag("user_content_transfer_counts")
            .assertIsDisplayed().assert(hasText("笔记 1 · 标签 2 · 释义修正 3"))
        composeRule.onAllNodesWithTag("user_content_transfer_counts").assertCountEquals(1)
        composeRule.onNodeWithTag("user_content_transfer_close").performClick()
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_transfer_user_content").assertIsDisplayed()
        composeRule.onNodeWithTag("menu_transfer_user_content").performClick()
        composeRule.onNodeWithTag("user_content_transfer_song").assertIsDisplayed()
    }

    @Test
    fun cancellingAFilePreviewLeavesBothSongsUntouched() {
        val repository = FakeUserContentRepository()
        setDetailContent(repository, importSource = {
            """{"format":"lyricautopsy-user-content","version":1,"exportedAt":1,"lexemes":[{"externalUuid":"selected","note":"incoming"}]}"""
        })
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_transfer_user_content").performClick()
        composeRule.onNodeWithTag("restore_user_content").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("user_content_import_counts").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("user_content_import_cancel").performClick()

        composeRule.onNodeWithTag("user_content_transfer_status")
            .assert(hasText("已取消移转，未修改歌曲。"))
        assertEquals(0, repository.trackRestoreCalls)
    }

    @Test
    fun cancellingTheDocumentPickerReportsNoSongWasChanged() {
        val repository = FakeUserContentRepository()
        setDetailContent(repository, importSource = { null })
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_transfer_user_content").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("restore_user_content").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("restore_user_content").performClick()

        composeRule.onNodeWithTag("user_content_transfer_status")
            .assert(hasText("已取消选择，歌曲未修改。"))
        assertEquals(0, repository.trackRestoreCalls)
    }

    @Test
    fun failedInitialReadShowsAnErrorInsteadOfLoadingForever() {
        val repository = FakeUserContentRepository().apply { failTrackPreview = true }
        setDetailContent(repository)
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_transfer_user_content").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("user_content_transfer_status")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("user_content_transfer_status")
            .assert(hasText("读取本曲内容失败，请关闭后重试。"))
        composeRule.onNodeWithTag("user_content_transfer_loading").assertDoesNotExist()
    }

    @Test
    fun incompatibleFileUsesTheSharedPreviewAndDoesNotOfferConfirmation() {
        val repository = FakeUserContentRepository()
        setDetailContent(repository, importSource = {
            """{"format":"lyricautopsy-user-content","version":99,"exportedAt":1,"lexemes":[]}"""
        })
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_transfer_user_content").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("restore_user_content").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("restore_user_content").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("user_content_transfer_status").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("user_content_transfer_status")
            .assert(hasText("文件与本机数据不兼容，未修改歌曲。"))
        composeRule.onNodeWithTag("user_content_import_confirm").assertDoesNotExist()
        assertEquals(0, repository.trackRestoreCalls)
    }

    @Test
    fun successfulTransferRemainsSuccessfulWhenRefreshingPreviewFails() {
        val repository = FakeUserContentRepository().apply { failTrackPreviewAfterRestore = true }
        setDetailContent(repository, importSource = {
            """{"format":"lyricautopsy-user-content","version":1,"exportedAt":1,"lexemes":[{"externalUuid":"selected","note":"incoming"}]}"""
        })
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_transfer_user_content").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("restore_user_content").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("restore_user_content").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("user_content_import_confirm").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("user_content_import_confirm").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            repository.trackRestoreCalls == 1 &&
                composeRule.onAllNodesWithTag("user_content_transfer_status").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("user_content_transfer_status")
            .assert(hasText("已为「Midnight Static」移转 1 个词条的内容。"))
    }

    /**
     * A song with no lexemes still keeps transfer actions reachable at the end
     * of the single vocabulary scroll.
     */
    @Test
    fun exportAndRestoreStayReachableWithoutAnyLexeme() {
        setDetailContent(FakeUserContentRepository(), lexemes = emptyList())
        composeRule.onNodeWithTag("mode_lexemes").performClick()

        composeRule.onNodeWithTag("lexemes_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_transfer_user_content").assertIsDisplayed()
    }

    /**
     * The hidden switch is a *hidden data* affordance: with a repository but no
     * hidden lexeme there is nothing to toggle, so it must not appear. This is the
     * counterpart of the read-only case below, where the absence of a repository
     * is proven by the hint text instead.
     */
    @Test
    fun theHiddenSwitchOnlyAppearsWhenSomethingIsHidden() {
        setDetailContent(FakeUserContentRepository())
        composeRule.onNodeWithTag("mode_lexemes").performClick()

        composeRule.onNodeWithTag("show_hidden_lexemes").assertDoesNotExist()
        composeRule.onNodeWithTag("hidden_lexeme_count").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_browser_readonly_hint")
            .assert(hasText("笔记、标签与纠正只保存在本机", substring = true))
    }

    /** Regression: without a user-content layer the T08 card stays read-only. */
    @Test
    fun withoutARepositoryTheCardHasNoUserContentControls() {
        setDetailContent(repository = null)
        expandCard(100L)

        composeRule.onNodeWithTag("lexeme_user_content").assertDoesNotExist()
        composeRule.onNodeWithTag("export_user_content").assertDoesNotExist()
        composeRule.onNodeWithTag("restore_user_content").assertDoesNotExist()
        // Asserting the hidden switch is absent would prove nothing here (with no
        // hidden data it never renders anyway). The hint is the real evidence that
        // this screen runs without a user-content layer: it switches to the
        // read-only wording only when the repository is null.
        composeRule.onNodeWithTag("lexeme_browser_readonly_hint")
            .assert(hasText("单曲浏览只读", substring = true))
    }

    private fun expandCard(lexemeId: Long) {
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_$lexemeId"))
        composeRule.onNodeWithTag("lexeme_card_$lexemeId").performClick()
        composeRule.waitForIdle()
    }

    private fun setDetailContent(
        repository: UserContentRepository?,
        lexemes: List<LineLexeme> = LEXEMES,
        importSource: (() -> String?)? = null,
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(trackId = 7L, title = "Midnight Static"),
                    lyricLineDataSource = FakeLyricLineDataSource(LINE),
                    onBack = {},
                    lexemeDataSource = FakeLexemeDataSource(lexemes),
                    userContentRepository = repository,
                    userContentTransferImportSource = importSource,
                    sessionShuffleSeed = 1L,
                )
            }
        }
    }

    private class FakeLyricLineDataSource(private val rows: List<LyricLineEntity>) :
        LyricLineDataSource {
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(rows)

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flowOf(rows).map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }

    private class FakeLexemeDataSource(private val rows: List<LineLexeme>) : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(rows.filter { it.lyricLineId == lyricLineId })

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(rows)
    }

    /**
     * In-memory stand-in for the real repository: it exposes the same reads and
     * writes and keeps the same normalization rules, so the UI test checks the
     * wiring without a database.
     */
    private class FakeUserContentRepository(
        initial: Map<Long, LexemeUserContent> = emptyMap(),
    ) : UserContentRepository {
        val state = MutableStateFlow(initial)
        var trackRestoreCalls = 0
        var failTrackPreview = false
        var failTrackPreviewAfterRestore = false
        var trackRestoreResult: UserContentRestoreResult = UserContentRestoreResult.Restored(1)

        override fun observeContent(lexemeId: Long): Flow<LexemeUserContent?> =
            state.map { it[lexemeId] }

        override fun observeTags(lexemeId: Long): Flow<List<String>> =
            state.map { it[lexemeId]?.tags.orEmpty() }

        override fun observeOverride(
            lexemeId: Long,
            field: UserOverrideField,
        ): Flow<String?> = state.map { content ->
            val row = content[lexemeId] ?: return@map null
            when (field) {
                UserOverrideField.MEANING -> row.meaningOverride
                UserOverrideField.IPA -> row.ipaOverride
                UserOverrideField.READING -> row.readingOverride
            }
        }

        override fun observeHiddenLexemeIds(trackId: Long): Flow<Set<Long>> =
            state.map { content -> content.filterValues { it.hidden }.keys }

        override fun observeTrackUserContent(trackId: Long): Flow<Map<Long, LexemeUserContent>> =
            state

        override suspend fun setNote(lexemeId: Long, note: String?) = update(lexemeId) {
            it.copy(note = note?.trim()?.takeIf { value -> value.isNotEmpty() })
        }

        override suspend fun setFamiliarity(lexemeId: Long, familiarity: Familiarity) =
            update(lexemeId) { it.copy(familiarity = familiarity) }

        override suspend fun setHidden(lexemeId: Long, hidden: Boolean) =
            update(lexemeId) { it.copy(hidden = hidden) }

        override suspend fun addTag(lexemeId: Long, name: String) {
            val normalized = normalizeTag(name) ?: return
            update(lexemeId) { it.copy(tags = (it.tags + normalized).distinct().sorted()) }
        }

        override suspend fun removeTag(lexemeId: Long, name: String) {
            val normalized = normalizeTag(name) ?: return
            update(lexemeId) { it.copy(tags = it.tags - normalized) }
        }

        override suspend fun setOverride(
            lexemeId: Long,
            field: UserOverrideField,
            value: String?,
        ) = update(lexemeId) { row ->
            val normalized = value?.trim()?.takeIf { text -> text.isNotEmpty() }
            when (field) {
                UserOverrideField.MEANING -> row.copy(meaningOverride = normalized)
                UserOverrideField.IPA -> row.copy(ipaOverride = normalized)
                UserOverrideField.READING -> row.copy(readingOverride = normalized)
            }
        }

        override suspend fun clearOverride(lexemeId: Long, field: UserOverrideField) =
            setOverride(lexemeId, field, null)

        override suspend fun setGrammarPointHidden(
            trackExternalUuid: String,
            versionUuid: String,
            lineKey: String,
            pointKey: String,
            hidden: Boolean,
        ) = Unit

        override suspend fun clearHiddenGrammarPoints(trackExternalUuid: String, versionUuid: String) = Unit

        override suspend fun hiddenGrammarPoints(): List<ExportedHiddenGrammarPoint> = emptyList()

        override suspend fun exportJson(exportedAt: Long): String = ""

        override suspend fun restoreJson(text: String): UserContentRestoreResult =
            UserContentRestoreResult.Rejected("UI 测试不覆盖导出/恢复")

        override suspend fun previewTrackTransfer(trackId: Long): com.lyricautopsy.app.usercontent.UserContentTransferPreview {
            if (failTrackPreview) error("initial preview failed")
            if (failTrackPreviewAfterRestore && trackRestoreCalls > 0) error("preview refresh failed")
            return com.lyricautopsy.app.usercontent.UserContentTransferPreview(3, 1, 2, 3, 1)
        }

        override suspend fun exportTrackJson(trackId: Long, exportedAt: Long): String = ""

        override suspend fun previewTrackRestore(trackId: Long, text: String) =
            com.lyricautopsy.app.usercontent.UserContentTransferFilePreview(
                compatible = !text.contains("\"version\":99"),
                reason = "内部拒绝原因不得展示",
            )

        override suspend fun restoreTrackJson(trackId: Long, text: String): UserContentRestoreResult {
            trackRestoreCalls++
            return trackRestoreResult
        }

        private fun update(
            lexemeId: Long,
            transform: (LexemeUserContent) -> LexemeUserContent,
        ) {
            val current = state.value[lexemeId] ?: LexemeUserContent(lexemeId)
            state.value = state.value + (lexemeId to transform(current))
        }
    }

    private companion object {
        val LINE = listOf(
            LyricLineEntity(
                lyricLineId = 1L,
                trackId = 7L,
                lineOrder = 1,
                rawStartTimeMs = 1_000L,
                rawEndTimeMs = null,
                rawLineNumber = 1,
                rawText = "Every memory seems to linger in the dark.",
                startTimeMs = 1_000L,
                endTimeMs = 3_000L,
                timingSource = LyricTimingSource.DERIVED.storageKey,
                normalizedText = "Every memory seems to linger in the dark.",
                language = "en",
                inlineTimingMs = null,
                validityState = LyricLineValidityState.VALID.storageKey,
            ),
        )

        val LEXEMES = listOf(
            row(lexemeId = 100L, form = "linger", start = 22),
            row(lexemeId = 101L, form = "memory", start = 6),
            row(lexemeId = 102L, form = "dark", start = 36),
        )

        fun row(lexemeId: Long, form: String, start: Int) = LineLexeme(
            occurrenceId = lexemeId,
            lexemeId = lexemeId,
            lyricLineId = 1L,
            lineOrder = 1,
            language = "en",
            surface = form,
            utf16Start = start,
            utf16End = start + form.length,
            normalizedForm = form,
            displayForm = form,
            partOfSpeech = "verb",
            ipa = "/ˈlɪŋɡər/",
            reading = null,
            baseMeaning = "逗留；萦绕不去",
            meaningSource = "DICTIONARY",
            contextualMeaning = null,
            provenance = null,
            lineText = "Every memory seems to linger in the dark.",
            lineStartMs = 1_000L,
            lineEndMs = 3_000L,
        )
    }
}

/**
 * The card's user-content block is form-like and taller than one screenful, so it
 * is driven directly here: note, tags, familiarity, hidden toggle and the
 * correction (save + clear). Every callback lands on the injected repository
 * actions, never on a database.
 */
@RunWith(AndroidJUnit4::class)
class UserContentEditorUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aNoteIsSavedThroughTheRepositoryAction() {
        val calls = mutableListOf<String>()
        setEditor(calls = calls)

        composeRule.onNodeWithTag("lexeme_note_field").performTextInput("副歌里出现")
        composeRule.onNodeWithTag("lexeme_note_save").performClick()

        assertEquals(listOf("note:副歌里出现"), calls)
    }

    @Test
    fun aTagIsAddedAndThenRemoved() {
        val calls = mutableListOf<String>()
        var content by mutableStateOf<LexemeUserContent?>(null)
        setEditor(calls = calls, contentProvider = { content }, onContent = { content = it })

        composeRule.onNodeWithTag("lexeme_tag_input").performTextInput("Chorus")
        composeRule.onNodeWithTag("lexeme_tag_add").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("addTag:chorus"), calls)
        // The stored tag is rendered as a removable chip.
        composeRule.onNodeWithTag("lexeme_tag_remove_chorus").assertExists()
        composeRule.onNodeWithTag("lexeme_tag_remove_chorus").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("addTag:chorus", "removeTag:chorus"), calls)
    }

    @Test
    fun familiarityIsChosenFromThreeStates() {
        val calls = mutableListOf<String>()
        var content by mutableStateOf<LexemeUserContent?>(null)
        setEditor(calls = calls, contentProvider = { content }, onContent = { content = it })

        composeRule.onNodeWithTag("lexeme_familiarity_learning").performClick()
        composeRule.onNodeWithTag("lexeme_familiarity_known").performClick()
        composeRule.onNodeWithTag("lexeme_familiarity_unknown").performClick()

        assertEquals(
            listOf("familiarity:LEARNING", "familiarity:KNOWN", "familiarity:UNKNOWN"),
            calls,
        )
    }

    @Test
    fun theHiddenToggleWritesTheHiddenFlag() {
        val calls = mutableListOf<String>()
        var content by mutableStateOf<LexemeUserContent?>(null)
        setEditor(calls = calls, contentProvider = { content }, onContent = { content = it })

        composeRule.onNodeWithTag("lexeme_hidden_toggle").performClick()

        assertEquals(listOf("hidden:true"), calls)
    }

    @Test
    fun aCorrectionIsSavedAndClearedWithoutTouchingTheBaseMeaning() {
        val calls = mutableListOf<String>()
        var content by mutableStateOf<LexemeUserContent?>(null)
        setEditor(calls = calls, contentProvider = { content }, onContent = { content = it })

        composeRule.onNodeWithTag("lexeme_meaning_override_field")
            .performTextInput("（此处）久久不散")
        composeRule.onNodeWithTag("lexeme_meaning_override_save").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_meaning_override_clear").performClick()

        assertEquals(
            listOf("override:（此处）久久不散", "override:null"),
            calls,
        )
    }

    @Test
    fun existingTagsAndNoteAreShownForEditing() {
        setEditor(
            calls = mutableListOf(),
            contentProvider = {
                LexemeUserContent(
                    lexemeId = 100L,
                    note = "已保存的笔记",
                    tags = listOf("chorus", "连读"),
                    familiarity = Familiarity.KNOWN,
                    hidden = true,
                    meaningOverride = "已保存的纠正",
                )
            },
            onContent = {},
        )

        composeRule.onNodeWithTag("lexeme_note_field")
            .assert(hasText("已保存的笔记", substring = true))
        composeRule.onNodeWithTag("lexeme_tag_remove_chorus").assertExists()
        composeRule.onNodeWithTag("lexeme_tag_remove_连读").assertExists()
        composeRule.onNodeWithTag("lexeme_meaning_override_field")
            .assert(hasText("已保存的纠正", substring = true))
        composeRule.onNodeWithTag("lexeme_familiarity_known").assertExists()
    }

    private fun setEditor(
        calls: MutableList<String>,
        contentProvider: () -> LexemeUserContent? = { null },
        onContent: (LexemeUserContent?) -> Unit = {},
    ) {
        composeRule.setContent {
            val content = contentProvider()
            val actions = remember {
                LexemeCardActions(
                    setNote = { _, note ->
                        calls += "note:$note"
                        val base = contentProvider() ?: LexemeUserContent(100L)
                        onContent(base.copy(note = note?.trim()?.takeIf { it.isNotEmpty() }))
                    },
                    setFamiliarity = { _, familiarity ->
                        calls += "familiarity:${familiarity.storageKey}"
                        val base = contentProvider() ?: LexemeUserContent(100L)
                        onContent(base.copy(familiarity = familiarity))
                    },
                    setHidden = { _, hidden ->
                        calls += "hidden:$hidden"
                        val base = contentProvider() ?: LexemeUserContent(100L)
                        onContent(base.copy(hidden = hidden))
                    },
                    addTag = { _, name ->
                        // The same normalization the repository applies, so the
                        // expectation below cannot drift from what is stored.
                        val normalized = normalizeTag(name)
                        if (normalized != null) {
                            calls += "addTag:$normalized"
                            val base = contentProvider() ?: LexemeUserContent(100L)
                            onContent(base.copy(tags = (base.tags + normalized).distinct()))
                        }
                    },
                    removeTag = { _, name ->
                        calls += "removeTag:$name"
                        val base = contentProvider() ?: LexemeUserContent(100L)
                        onContent(base.copy(tags = base.tags - name))
                    },
                    setMeaningOverride = { _, value ->
                        calls += "override:$value"
                        val base = contentProvider() ?: LexemeUserContent(100L)
                        onContent(base.copy(meaningOverride = value))
                    },
                )
            }
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    LexemeUserContentEditor(
                        lexemeId = 100L,
                        content = content,
                        actions = actions,
                    )
                }
            }
        }
    }
}
