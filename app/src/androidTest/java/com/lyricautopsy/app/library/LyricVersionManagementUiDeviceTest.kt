package com.lyricautopsy.app.library

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.audioimport.assertMinTouchTarget
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Ticket 18 · S4.02–04 · Stories 30, 33–34, 46 · Database §§2, 5–6.
 *
 * 歌词管理 list framing (check, outline, 当前, separate row overflow), rename
 * dialog validation/save/focus restore, system Back closing only the dialog,
 * protected current/sole delete wording, and no placeholder controls for the
 * tickets that have not landed (switch, reparse, add version, deletion).
 */
@RunWith(AndroidJUnit4::class)
class LyricVersionManagementUiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class FakeManagementSource(
        initial: List<LyricVersionSummary>,
    ) : LyricVersionManagementSource {
        val versions = MutableStateFlow(initial)
        val renameCalls = mutableListOf<Triple<Long, String, String>>()
        val switchCalls = mutableListOf<Triple<Long, String, String>>()
        var handler: suspend (Long, String, String) -> LyricVersionRenameOutcome =
            { _, versionUuid, newName ->
                val trimmed = normalizeLyricVersionName(newName)
                if (trimmed == null) {
                    LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_BLANK_NAME_ERROR)
                } else {
                    versions.value = versions.value.map { version ->
                        if (version.versionUuid == versionUuid) version.copy(displayName = trimmed) else version
                    }
                    LyricVersionRenameOutcome.Renamed(trimmed)
                }
            }
        var switchHandler: suspend (Long, String, String) -> LyricVersionSwitchOutcome =
            { _, expected, target ->
                val current = versions.value.firstOrNull { it.isActive }?.versionUuid
                val targetSummary = versions.value.firstOrNull { it.versionUuid == target }
                when {
                    targetSummary == null ->
                        LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_MISSING_ERROR)
                    current != expected ->
                        LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR)
                    current == target ->
                        LyricVersionSwitchOutcome.Unchanged(target, targetSummary.displayName)
                    else -> {
                        versions.value = versions.value.map {
                            it.copy(isActive = it.versionUuid == target)
                        }
                        LyricVersionSwitchOutcome.Switched(target, targetSummary.displayName)
                    }
                }
            }
        val deleteCalls = mutableListOf<Triple<Long, String, String>>()

        override fun observeVersions(trackId: Long): Flow<List<LyricVersionSummary>> = versions

        override suspend fun renameVersion(
            trackId: Long,
            versionUuid: String,
            newName: String,
        ): LyricVersionRenameOutcome {
            renameCalls += Triple(trackId, versionUuid, newName)
            return handler(trackId, versionUuid, newName)
        }

        override suspend fun switchVersion(
            trackId: Long,
            expectedActiveVersionUuid: String,
            targetVersionUuid: String,
        ): LyricVersionSwitchOutcome {
            switchCalls += Triple(trackId, expectedActiveVersionUuid, targetVersionUuid)
            return switchHandler(trackId, expectedActiveVersionUuid, targetVersionUuid)
        }

        override suspend fun deleteVersion(trackId: Long, expectedActiveVersionUuid: String, targetVersionUuid: String): LyricVersionDeleteOutcome {
            deleteCalls += Triple(trackId, expectedActiveVersionUuid, targetVersionUuid)
            if (versions.value.none { it.versionUuid == targetVersionUuid && !it.isActive }) {
                return LyricVersionDeleteOutcome.Rejected(LYRIC_VERSION_DELETE_STALE_ERROR)
            }
            versions.value = versions.value.filterNot { it.versionUuid == targetVersionUuid }
            return LyricVersionDeleteOutcome.Deleted
        }
    }

    private fun version(
        versionUuid: String,
        displayName: String,
        isActive: Boolean,
        createdAt: Long,
        primaryLanguage: String? = "en",
        isMixedLanguage: Boolean = false,
        lineCount: Int = 6,
        translatedLineCount: Int = 1,
        wordTimedLineCount: Int = 0,
        fileName: String? = null,
    ) = LyricVersionSummary(
        versionUuid = versionUuid,
        displayName = displayName,
        fileName = fileName,
        primaryLanguage = primaryLanguage,
        isMixedLanguage = isMixedLanguage,
        createdAt = createdAt,
        lineCount = lineCount,
        translatedLineCount = translatedLineCount,
        wordTimedLineCount = wordTimedLineCount,
        isActive = isActive,
    )

    private fun threeVersions() = listOf(
        version(
            versionUuid = "v1",
            displayName = "晚风双语.lrc",
            isActive = true,
            createdAt = 1_766_000_000_000L,
            lineCount = 6,
            translatedLineCount = 1,
        ),
        version(
            versionUuid = "v2",
            displayName = "晚风 · 校订版",
            isActive = false,
            createdAt = 1_765_000_000_000L,
            lineCount = 8,
            translatedLineCount = 5,
            wordTimedLineCount = 3,
        ),
        version(
            versionUuid = "v3",
            displayName = "原有歌词",
            isActive = false,
            createdAt = 1_760_000_000_000L,
            primaryLanguage = "en",
            lineCount = 0,
            translatedLineCount = 0,
        ),
    )

    private fun render(
        source: LyricVersionManagementSource,
        trackId: Long = 7L,
        title: String? = "Riverbend",
        onBack: () -> Unit = {},
    ) {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    LyricVersionManagementScreen(
                        source = source,
                        trackId = trackId,
                        trackTitle = title,
                        onBack = onBack,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun awaitText(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun awaitTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun rowTagsInVisualOrder(): List<String> = composeRule
        .onAllNodes(
            SemanticsMatcher("lyric version rows") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)
                    ?.startsWith("lyric_version_row_") == true
            },
        )
        .fetchSemanticsNodes()
        .sortedBy { it.boundsInRoot.top }
        .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    @Test
    fun listsVersionsWithCheckOutlineCurrentMetadataAndSwitchesByRowTap() {
        val source = FakeManagementSource(threeVersions())
        render(source)

        awaitTag("lyric_version_row_v1")
        composeRule.onNodeWithTag("lyric_management_title").assertTextEquals("歌词管理")
        composeRule.onNodeWithTag("lyric_management_song_title").assertTextEquals("Riverbend")
        composeRule.onNodeWithTag("lyric_management_version_count").assertTextEquals("3 个版本")

        assertEquals(
            listOf("lyric_version_row_v1", "lyric_version_row_v2", "lyric_version_row_v3"),
            rowTagsInVisualOrder(),
        )

        // Active row: check, outlined/selected semantics and 当前 text.
        composeRule.onNodeWithTag("lyric_version_row_v1").assertIsSelected()
        composeRule.onNodeWithTag("lyric_version_mark_v1").assertExists()
        composeRule.onNodeWithTag("lyric_version_current_v1").assertTextEquals("当前")
        composeRule.onNodeWithTag("lyric_version_name_v1").assertTextEquals("晚风双语.lrc")
        composeRule.onNodeWithTag("lyric_version_meta_v1").assertTextEquals("英语 · 6 句 · 1 句有译文")
        composeRule.onNodeWithTag("lyric_version_date_v1")
            .assertTextEquals(lyricVersionImportDateLabel(1_766_000_000_000L))

        // Inactive rows: radio outline only, never 当前.
        composeRule.onNodeWithTag("lyric_version_row_v2").assertIsNotSelected()
        composeRule.onNodeWithTag("lyric_version_mark_v2").assertExists()
        composeRule.onNodeWithTag("lyric_version_current_v2").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric_version_name_v2").assertTextEquals("晚风 · 校订版")
        composeRule.onNodeWithTag("lyric_version_meta_v2")
            .assertTextEquals("英语 · 8 句 · 5 句有译文 · 逐词时间")
        composeRule.onNodeWithTag("lyric_version_date_v2")
            .assertTextEquals(lyricVersionImportDateLabel(1_765_000_000_000L))
        composeRule.onNodeWithTag("lyric_version_row_v3").assertIsNotSelected()
        composeRule.onNodeWithTag("lyric_version_current_v3").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric_version_name_v3").assertTextEquals("原有歌词")
        composeRule.onNodeWithTag("lyric_version_meta_v3").assertTextEquals("英语 · 0 句 · 0 句有译文")

        // Separate per-row overflow target with a spoken label (>= 48 dp).
        composeRule.onNodeWithTag("lyric_version_overflow_v1").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("晚风双语.lrc 的更多操作").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("晚风 · 校订版 的更多操作").assertIsDisplayed()
        composeRule.assertMinTouchTarget("lyric_management_back")
        composeRule.assertMinTouchTarget("lyric_version_overflow_v1")
        composeRule.assertMinTouchTarget("lyric_version_overflow_v2")
        composeRule.assertMinTouchTarget("lyric_version_overflow_v3")
        composeRule.onNodeWithTag("lyric_version_switch_hint")
            .assertTextEquals("整曲进度保留，旧版练习已停止")

        // Tapping the active row re-selects nothing: no write, no notice.
        composeRule.onNodeWithTag("lyric_version_row_v1").performClick()
        composeRule.waitForIdle()
        assertTrue(source.switchCalls.isEmpty())
        composeRule.onNodeWithTag("lyric_version_row_v1").assertIsSelected()

        // Tapping the inactive row body switches through the guarded source:
        // expected is the displayed active UUID, target is that row's UUID.
        composeRule.onNodeWithTag("lyric_version_row_v2").performClick()
        awaitText("已启用「晚风 · 校订版」")
        assertEquals(listOf(Triple(7L, "v1", "v2")), source.switchCalls)
        composeRule.onNodeWithTag("lyric_version_switch_notice")
            .assertTextEquals("已启用「晚风 · 校订版」")
        composeRule.onNodeWithTag("lyric_version_row_v2").assertIsSelected()
        composeRule.onNodeWithTag("lyric_version_current_v2").assertTextEquals("当前")
        composeRule.onNodeWithTag("lyric_version_row_v1").assertIsNotSelected()
        composeRule.onNodeWithTag("lyric_version_current_v1").assertDoesNotExist()
        assertTrue(source.renameCalls.isEmpty())

        // Ticket 20 add-version entry is present in the footer; this harness
        // supplies no LRC reader so it stays disabled. Later-ticket placeholders
        // (reparse, delete) remain absent.
        composeRule.onNodeWithTag("add_lyrics_version").assertIsDisplayed()
        composeRule.onAllNodesWithText("重新解析", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("删除版本", substring = true).assertCountEquals(0)
    }

    @Test
    fun rowTapIsLockedWhileASwitchIsInFlightAndPublishesOnlyCommittedNotice() {
        val source = FakeManagementSource(threeVersions())
        val gate = CompletableDeferred<LyricVersionSwitchOutcome>()
        source.switchHandler = { _, _, _ -> gate.await() }
        render(source)
        awaitTag("lyric_version_row_v2")

        composeRule.onNodeWithTag("lyric_version_row_v2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { source.switchCalls.size == 1 }
        assertEquals(listOf(Triple(7L, "v1", "v2")), source.switchCalls)
        // A second row tap while the first is still in flight starts nothing.
        composeRule.onNodeWithTag("lyric_version_row_v3").performTouchInput { click() }
        composeRule.waitForIdle()
        assertEquals(1, source.switchCalls.size)
        composeRule.onNodeWithTag("lyric_version_switch_notice").assertDoesNotExist()

        source.versions.value = source.versions.value.map {
            it.copy(isActive = it.versionUuid == "v2")
        }
        gate.complete(LyricVersionSwitchOutcome.Switched("v2", "晚风 · 校订版"))
        awaitText("已启用「晚风 · 校订版」")
        composeRule.onNodeWithTag("lyric_version_row_v2").assertIsSelected()
        composeRule.onNodeWithTag("lyric_version_current_v2").assertTextEquals("当前")
    }

    @Test
    fun staleRejectionAndStorageFailureKeepOldSelectionAndShowErrorThenRetrySucceeds() {
        val source = FakeManagementSource(threeVersions())
        source.switchHandler = { _, _, _ ->
            LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR)
        }
        render(source)
        awaitTag("lyric_version_row_v2")

        composeRule.onNodeWithTag("lyric_version_row_v2").performClick()
        awaitTag("lyric_version_switch_error")
        composeRule.onNodeWithTag("lyric_version_switch_error")
            .assertTextEquals(LYRIC_VERSION_SWITCH_STALE_ERROR)
        composeRule.onNodeWithTag("lyric_version_switch_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric_version_row_v1").assertIsSelected()
        composeRule.onNodeWithTag("lyric_version_row_v2").assertIsNotSelected()
        assertEquals(listOf(Triple(7L, "v1", "v2")), source.switchCalls)

        // A thrown storage error is reported, never treated as a switch.
        source.switchHandler = { _, _, _ -> throw IllegalStateException("disk full") }
        composeRule.onNodeWithTag("lyric_version_row_v2").performClick()
        awaitText("切换失败：disk full")
        composeRule.onNodeWithTag("lyric_version_switch_error")
            .assertTextEquals("切换失败：disk full")
        composeRule.onNodeWithTag("lyric_version_row_v1").assertIsSelected()
        assertEquals("v1", source.versions.value.single { it.isActive }.versionUuid)
        assertEquals(2, source.switchCalls.size)

        // Retrying with the same captured expected selection succeeds.
        source.switchHandler = { _, expected, target ->
            val targetSummary = source.versions.value.single { it.versionUuid == target }
            val current = source.versions.value.single { it.isActive }.versionUuid
            if (current != expected) {
                LyricVersionSwitchOutcome.Rejected(LYRIC_VERSION_SWITCH_STALE_ERROR)
            } else {
                source.versions.value = source.versions.value.map {
                    it.copy(isActive = it.versionUuid == target)
                }
                LyricVersionSwitchOutcome.Switched(target, targetSummary.displayName)
            }
        }
        composeRule.onNodeWithTag("lyric_version_row_v2").performClick()
        awaitText("已启用「晚风 · 校订版」")
        composeRule.onNodeWithTag("lyric_version_switch_error").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric_version_row_v2").assertIsSelected()
        assertEquals(Triple(7L, "v1", "v2"), source.switchCalls.last())
    }

    @Test
    fun rowOverflowOffersRenameReparseAndProtectsCurrentVersionDelete() {
        val source = FakeManagementSource(threeVersions())
        render(source)
        awaitTag("lyric_version_row_v1")

        composeRule.onNodeWithTag("lyric_version_overflow_v1").performClick()
        awaitTag("lyric_version_menu_rename_v1")
        composeRule.onNodeWithTag("lyric_version_menu_rename_v1")
            .assertTextContains("重命名")
            .assertIsEnabled()
        composeRule.assertMinTouchTarget("lyric_version_menu_rename_v1")
        composeRule.assertMinTouchTarget("lyric_version_overflow_v1")
        // Current version: reparse is available while delete remains protected.
        composeRule.onNodeWithTag("lyric_version_menu_reparse_v1")
            .assertTextContains("重新解析")
            .assertIsEnabled()
        composeRule.assertMinTouchTarget("lyric_version_menu_reparse_v1")
        composeRule.onNodeWithTag("lyric_version_menu_delete_protected_v1").assertIsNotEnabled()
        composeRule.onNodeWithText("删除版本").assertIsDisplayed()
        composeRule.onNodeWithText("当前版本受保护，请先切换").assertIsDisplayed()
        Espresso.pressBack()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_version_menu_rename_v1").assertDoesNotExist()

        // Inactive version can also be reparsed and deleted.
        composeRule.onNodeWithTag("lyric_version_overflow_v2").performClick()
        awaitTag("lyric_version_menu_rename_v2")
        composeRule.onNodeWithTag("lyric_version_menu_delete_v2").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_version_menu_delete_protected_v2").assertDoesNotExist()
        composeRule.onNodeWithTag("lyric_version_menu_reparse_v2").assertIsEnabled()
        Espresso.pressBack()
        composeRule.waitForIdle()
    }

    @Test
    fun inactiveDeleteExplainsLossAndCancelPreservesVersionThenConfirmDeletes() {
        val source = FakeManagementSource(threeVersions())
        render(source)
        awaitTag("lyric_version_row_v2")
        composeRule.onNodeWithTag("lyric_version_overflow_v2").performClick()
        awaitTag("lyric_version_menu_delete_v2")
        composeRule.onNodeWithTag("lyric_version_menu_delete_v2").performClick()
        awaitTag("lyric_version_delete_dialog")
        composeRule.onNodeWithTag("lyric_version_delete_dialog").captureToImage().asAndroidBitmap().let { bitmap ->
            val file = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "ticket22-delete-confirmation.png")
            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        composeRule.onNodeWithText("删除「晚风 · 校订版」的歌词和标注？保存的练习片段会保留。").assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()
        composeRule.waitForIdle()
        assert(source.versions.value.any { it.versionUuid == "v2" })
        composeRule.onNodeWithTag("lyric_version_overflow_v2").performClick()
        awaitTag("lyric_version_menu_delete_v2")
        composeRule.onNodeWithTag("lyric_version_menu_delete_v2").performClick()
        awaitTag("lyric_version_delete_confirm")
        composeRule.onNodeWithTag("lyric_version_delete_confirm").performClick()
        composeRule.waitForIdle()
        assert(source.versions.value.none { it.versionUuid == "v2" })
        assertEquals(Triple(7L, "v1", "v2"), source.deleteCalls.last())
    }

    @Test
    fun soleVersionIsProtectedInItsRowMenu() {
        val sole = version(
            versionUuid = "only",
            displayName = "唯一版本.lrc",
            isActive = true,
            createdAt = 1_700_000_000_000L,
            lineCount = 2,
            translatedLineCount = 0,
        )
        render(FakeManagementSource(listOf(sole)))
        awaitTag("lyric_version_row_only")

        composeRule.onNodeWithTag("lyric_management_version_count").assertTextEquals("1 个版本")
        composeRule.onNodeWithTag("lyric_version_overflow_only").performClick()
        awaitTag("lyric_version_menu_rename_only")
        composeRule.onNodeWithTag("lyric_version_menu_delete_protected_only").assertIsNotEnabled()
        composeRule.onNodeWithText("当前且唯一的歌词版本受保护，无法删除").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_version_menu_rename_only").assertIsEnabled()
    }

    @Test
    fun renameDialogPrefillsDisablesBlankTrimmedNameSavesTrimmedNameAndRestoresFocus() {
        val source = FakeManagementSource(threeVersions())
        render(source)
        awaitTag("lyric_version_row_v2")

        composeRule.onNodeWithTag("lyric_version_overflow_v2").performClick()
        awaitTag("lyric_version_menu_rename_v2")
        composeRule.onNodeWithTag("lyric_version_menu_rename_v2").performClick()
        awaitTag("lyric_version_rename_dialog")

        composeRule.onNodeWithText("重命名歌词版本").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_version_rename_input")
            .assertTextContains("晚风 · 校订版", substring = true)
        composeRule.onNodeWithTag("lyric_version_rename_confirm")
            .assertIsEnabled()
            .assertTextEquals("保存")
        composeRule.onNodeWithTag("lyric_version_rename_cancel").assertTextEquals("取消")
        composeRule.onNodeWithText("歌词版本名称").assertIsDisplayed()
        composeRule.assertMinTouchTarget("lyric_version_rename_cancel")
        composeRule.assertMinTouchTarget("lyric_version_rename_confirm")

        // Blank trimmed names cannot be saved.
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextClearance()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_version_rename_confirm").assertIsNotEnabled()
        composeRule.onNodeWithText("请输入版本名称").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextInput("   ")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_version_rename_confirm").assertIsNotEnabled()
        assertTrue(source.renameCalls.isEmpty())

        // A valid name is submitted raw; the source trims it and the list refreshes.
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextClearance()
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextInput("  新校订版  ")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_version_rename_confirm").assertIsEnabled().performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_rename_dialog"))
                .fetchSemanticsNodes().isEmpty() &&
                runCatching {
                    composeRule.onNodeWithTag("lyric_version_name_v2").assertTextEquals("新校订版")
                }.isSuccess
        }
        assertEquals(listOf(Triple(7L, "v2", "  新校订版  ")), source.renameCalls)
        // Active identity and order did not change when renaming an inactive version.
        composeRule.onNodeWithTag("lyric_version_row_v1").assertIsSelected()
        assertEquals(
            listOf("lyric_version_row_v1", "lyric_version_row_v2", "lyric_version_row_v3"),
            rowTagsInVisualOrder(),
        )
        // Focus returns to the renamed row's overflow target after dismissal.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_overflow_v2") and
                SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lyric_version_overflow_v2").assertIsFocused()
    }

    @Test
    fun cancelAndSystemBackCloseOnlyTheRenameDialogAndRestoreFocus() {
        val source = FakeManagementSource(threeVersions())
        var backCount = 0
        render(source, onBack = { backCount += 1 })
        awaitTag("lyric_version_row_v2")

        // Cancel keeps the stored name, writes nothing and returns focus.
        composeRule.onNodeWithTag("lyric_version_overflow_v2").performClick()
        awaitTag("lyric_version_menu_rename_v2")
        composeRule.onNodeWithTag("lyric_version_menu_rename_v2").performClick()
        awaitTag("lyric_version_rename_dialog")
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextClearance()
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextInput("放弃名称")
        composeRule.onNodeWithTag("lyric_version_rename_cancel").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_rename_dialog"))
                .fetchSemanticsNodes().isEmpty()
        }
        assertTrue(source.renameCalls.isEmpty())
        composeRule.onNodeWithTag("lyric_version_name_v2").assertTextEquals("晚风 · 校订版")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_overflow_v2") and
                SemanticsMatcher.expectValue(SemanticsProperties.Focused, true))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // System Back closes the dialog first and only restores the list.
        awaitTag("lyric_version_row_v2")
        composeRule.onNodeWithTag("lyric_version_overflow_v2").performClick()
        awaitTag("lyric_version_menu_rename_v2")
        composeRule.onNodeWithTag("lyric_version_menu_rename_v2").performClick()
        awaitTag("lyric_version_rename_dialog")
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextInput("返回前")
        Espresso.closeSoftKeyboard()
        composeRule.waitForIdle()
        Espresso.pressBack()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_rename_dialog"))
                .fetchSemanticsNodes().isEmpty()
        }
        assertEquals(0, backCount)
        composeRule.onNodeWithTag("lyric_management_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_version_name_v2").assertTextEquals("晚风 · 校订版")
        assertTrue(source.renameCalls.isEmpty())

        // The screen's own 返回 returns to the caller.
        composeRule.onNodeWithTag("lyric_management_back").performClick()
        assertEquals(1, backCount)
    }

    @Test
    fun rejectedAndThrowingRenameKeepDialogOpenWithErrorAndNeverSilentlySucceed() {
        val source = FakeManagementSource(threeVersions())
        source.handler = { _, _, _ ->
            LyricVersionRenameOutcome.Rejected(LYRIC_VERSION_RENAME_MISSING_ERROR)
        }
        render(source)
        awaitTag("lyric_version_row_v2")

        composeRule.onNodeWithTag("lyric_version_overflow_v2").performClick()
        awaitTag("lyric_version_menu_rename_v2")
        composeRule.onNodeWithTag("lyric_version_menu_rename_v2").performClick()
        awaitTag("lyric_version_rename_dialog")
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextClearance()
        composeRule.onNodeWithTag("lyric_version_rename_input").performTextInput("失败名称")
        composeRule.onNodeWithTag("lyric_version_rename_confirm").performClick()

        awaitTag("lyric_version_rename_error")
        composeRule.onNodeWithTag("lyric_version_rename_error")
            .assertTextEquals(LYRIC_VERSION_RENAME_MISSING_ERROR)
        composeRule.onNodeWithTag("lyric_version_rename_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_version_rename_input")
            .assertTextContains("失败名称", substring = true)
        composeRule.onNodeWithTag("lyric_version_rename_confirm").assertIsEnabled()
        composeRule.onNodeWithTag("lyric_version_name_v2").assertTextEquals("晚风 · 校订版")
        composeRule.onNodeWithTag("lyric_version_row_v1").assertIsSelected()
        assertEquals(1, source.renameCalls.size)

        // A thrown storage failure is reported, not swallowed.
        source.handler = { _, _, _ -> throw IllegalStateException("disk full") }
        composeRule.onNodeWithTag("lyric_version_rename_confirm").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("lyric_version_rename_error")
                    .assertTextEquals("保存失败：disk full")
            }.isSuccess
        }
        composeRule.onNodeWithTag("lyric_version_rename_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_version_name_v2").assertTextEquals("晚风 · 校订版")
        composeRule.onNodeWithTag("lyric_version_rename_confirm").assertIsEnabled()
        assertEquals(2, source.renameCalls.size)

        // Retrying after the failure succeeds and closes the dialog.
        source.handler = { _, versionUuid, newName ->
            val trimmed = newName.trim()
            source.versions.value = source.versions.value.map { version ->
                if (version.versionUuid == versionUuid) version.copy(displayName = trimmed) else version
            }
            LyricVersionRenameOutcome.Renamed(trimmed)
        }
        composeRule.onNodeWithTag("lyric_version_rename_confirm").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_version_rename_dialog"))
                .fetchSemanticsNodes().isEmpty() &&
                runCatching {
                    composeRule.onNodeWithTag("lyric_version_name_v2").assertTextEquals("失败名称")
                }.isSuccess
        }
        assertEquals(3, source.renameCalls.size)
    }

    @Test
    fun emptyListShowsExplicitEmptyState() {
        render(FakeManagementSource(emptyList()), trackId = 9L, title = null)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasTestTag("lyric_management_empty"))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lyric_management_empty").assertTextEquals("暂无歌词版本。")
        composeRule.onNodeWithTag("lyric_management_version_count").assertTextEquals("0 个版本")
        composeRule.onNodeWithTag("lyric_management_song_title").assertTextEquals("未命名歌曲")
        composeRule.onNodeWithTag("lyric_management_back").assertIsDisplayed()
    }
}
