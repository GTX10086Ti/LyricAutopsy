package com.lyricautopsy.app.vocabulary

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.VocabularyManagementScreen
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.PickerRouteHandler
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val MEMBERSHIP_TIMEOUT = 10_000L
private const val MEMBERSHIP_READ_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION

/**
 * Ticket 08 through real app surfaces: membership-only preview, acknowledgment
 * gate, applied summary and management counts, cancel/back, explicit group
 * clearing with named confirmation, dismiss, injected failure rollback and
 * retry, stale plan refresh, and combined-use blocking.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyMembershipImportUiDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun openDatabase() {
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    private class MembershipRegistry : ActivityResultRegistry() {
        val results = ArrayDeque<VocabularySelectionResult?>()
        private var pending: ((VocabularySelectionResult?) -> Unit)? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            @Suppress("UNCHECKED_CAST")
            val deliver: (VocabularySelectionResult?) -> Unit = { value ->
                dispatchResult(requestCode, value as O)
            }
            when (contract) {
                is OpenVocabularyDocument, is GetContentVocabularyDocument -> Unit
                else -> error("Unexpected vocabulary picker contract: $contract")
            }
            if (results.isNotEmpty()) {
                deliver(results.removeFirst())
            } else {
                pending = deliver
            }
        }

        fun deliverPending(result: VocabularySelectionResult?) {
            val deliver = pending
            pending = null
            deliver?.invoke(result)
        }
    }

    private class RegistryOwner(
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ActivityResultRegistryOwner

    private class MembershipEnvironment(
        private val files: Map<String, Pair<String, String>>,
    ) : VocabularyImportEnvironment {
        override fun resolveDisplayName(uriString: String): String =
            files[uriString]?.first ?: "file.csv"

        override fun readBytes(uriString: String): ByteArray =
            files[uriString]?.second?.toByteArray(Charsets.UTF_8)
                ?: throw VocabularyReadException("无法读取所选词库文件")
    }

    private class MembershipRouteResolver : PickerRouteResolver {
        override fun otherAppHandler(kind: ImportFileKind): PickerRouteHandler? = null
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = MEMBERSHIP_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTagGone(tag: String, timeoutMillis: Long = MEMBERSHIP_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(text: String, timeoutMillis: Long = MEMBERSHIP_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun mapColumn(columnKey: String, index: Int) {
        composeRule.onNodeWithTag("map_$columnKey").performScrollTo().performClick()
        waitForTag("map_${columnKey}_col_$index")
        composeRule.onNodeWithTag("map_${columnKey}_col_$index").performClick()
        composeRule.waitForIdle()
    }

    private fun renderManagement(
        registry: MembershipRegistry,
        environment: MembershipEnvironment,
        membershipRepository: VocabularyMembershipRepository,
    ) {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    VocabularyManagementScreen(
                        dao = database.vocabularyDao(),
                        onBack = {},
                        vocabularyImportInteractor = VocabularyImportInteractor(environment),
                        dictionaryImportRepository = RoomVocabularyDictionaryImportRepository(database),
                        membershipRepository = membershipRepository,
                        importRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
                        pickerRouteResolver = MembershipRouteResolver(),
                        vocabularyRegistryProvider = { registry },
                    )
                }
            }
        }
        waitForTag("open_vocabulary_import")
    }

    private fun renderImportScreen(
        registry: MembershipRegistry,
        environment: MembershipEnvironment,
        membershipRepository: VocabularyMembershipRepository,
        combinedRepository: VocabularyCombinedImportRepository? = null,
    ) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides RegistryOwner(registry),
            ) {
                LyricAutopsyTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        VocabularyImportScreen(
                            interactor = VocabularyImportInteractor(environment),
                            initialLanguage = SupportedLanguage.ENGLISH,
                            onBack = {},
                            dictionaryImportRepository = RoomVocabularyDictionaryImportRepository(database),
                            membershipImportRepository = membershipRepository,
                            combinedImportRepository = combinedRepository,
                            importRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
                            pickerRouteResolver = MembershipRouteResolver(),
                            registryProvider = { registry },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun chooseHeadwordOnlyMembershipFile(
        registry: MembershipRegistry,
        uri: String,
        destinationPreset: String,
    ) {
        registry.results.addLast(VocabularySelectionResult(uri, MEMBERSHIP_READ_GRANT))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        composeRule.onNodeWithTag("use_dictionary").performScrollTo().performClick()
        composeRule.onNodeWithTag("use_membership").performScrollTo().performClick()
        mapColumn("headword", 0)
        composeRule.onNodeWithTag("destination_preset_$destinationPreset").performScrollTo().performClick()
        waitForTag("vocabulary_membership_plan")
    }

    @Test
    fun membershipPreviewRequiresAckCancelsAndAppliesWithSummaryAndManagementCounts() {
        runBlocking {
            database.vocabularyDao().insertGroup(
                VocabularyGroupEntity("en", "ielts", "IELTS", selected = true),
            )
            database.vocabularyMembershipDao().insertMemberships(
                listOf(VocabularyMembershipEntity("en", "ielts", "rain")),
            )
        }
        val registry = MembershipRegistry()
        val environment = MembershipEnvironment(
            mapOf(
                "content://fixture/membership/ielts" to (
                    "ielts.csv" to
                        "headword\nrain\nhappy\nhabit\n,missing\nhappy\n"
                    ),
            ),
        )
        renderManagement(registry, environment, RoomVocabularyMembershipRepository(database))

        composeRule.onNodeWithTag("open_vocabulary_import").performClick()
        waitForTag("vocabulary_import_title")
        chooseHeadwordOnlyMembershipFile(registry, "content://fixture/membership/ielts", "IELTS")

        // Matched/unmatched heads, actual membership additions, duplicate rows.
        composeRule.onNodeWithTag("vocabulary_membership_plan_totals")
            .performScrollTo()
            .assertTextContains("目标分组 1 个（新建 0，已有 1）", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_plan_totals")
            .assertTextContains("未匹配新增 2 个 · 已匹配 1 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_plan_totals")
            .assertTextContains("合并重复行 1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_target_title_en_ielts")
            .performScrollTo()
            .assertTextContains("IELTS（英语）· 已有分组", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_target_summary_en_ielts")
            .performScrollTo()
            .assertTextContains("未匹配新增 2 个 · 已匹配 1 个 · 合并重复行 1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_target_additions_en_ielts")
            .performScrollTo()
            .assertTextContains("happy", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_target_matches_en_ielts")
            .performScrollTo()
            .assertTextContains("rain", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_member_inspect_en_ielts_happy")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("vocabulary_membership_inspect_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_membership_inspect_old")
            .assertTextContains("（空）", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_inspect_proposed")
            .assertTextContains("新增成员", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_inspect_source")
            .assertTextContains("分组词表", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_inspect_close").performClick()
        composeRule.onNodeWithTag("vocabulary_membership_member_inspect_en_ielts_rain")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("vocabulary_membership_inspect_old")
            .assertTextContains("已是成员", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_inspect_close").performClick()

        // Skipped error row requires explicit acknowledgment.
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(MEMBERSHIP_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsEnabled()
            }.isSuccess
        }

        // Cancel leaves the library untouched.
        composeRule.onNodeWithTag("vocabulary_import_cancel").performScrollTo().performClick()
        waitForTag("open_vocabulary_import")
        waitForText("IELTS · 1 词")
        assertEquals(listOf("rain"), membershipForms("en", "ielts"))
        assertEquals(0, tableCount("vocabulary_entries"))
        assertEquals(0, tableCount("lexemes"))

        // Reopen, acknowledge and confirm.
        composeRule.onNodeWithTag("open_vocabulary_import").performClick()
        waitForTag("vocabulary_import_title")
        chooseHeadwordOnlyMembershipFile(registry, "content://fixture/membership/ielts", "IELTS")
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(MEMBERSHIP_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_membership_applied_summary")
        composeRule.onNodeWithTag("vocabulary_membership_applied_totals")
            .performScrollTo()
            .assertTextContains("新增成员 2 个 · 已匹配 1 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_applied_totals")
            .assertTextContains("合并重复行 1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_applied_skipped")
            .performScrollTo()
            .assertTextContains("已跳过错误行 1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_applied_target_en_ielts")
            .performScrollTo()
            .assertTextContains("IELTS（英语）：新增 2 个 · 已是成员 1 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()

        // Group-only import writes no dictionary data, lexemes or personal tags.
        assertEquals(listOf("habit", "happy", "rain"), membershipForms("en", "ielts"))
        assertEquals(0, tableCount("vocabulary_entries"))
        assertEquals(0, tableCount("vocabulary_senses"))
        assertEquals(0, tableCount("lexemes"))
        assertEquals(0, tableCount("occurrences"))
        assertEquals(0, tableCount("tags"))

        // Returning to management shows the updated membership count immediately.
        composeRule.onNodeWithTag("vocabulary_import_cancel").performScrollTo().performClick()
        waitForTag("open_vocabulary_import")
        waitForText("IELTS · 3 词")
        waitForText("词典为空")
        composeRule.onNodeWithTag("open_vocabulary_import").assertIsDisplayed()
    }

    @Test
    fun clearGroupNamedConfirmationDismissInjectedFailureAndConfirmUpdatesImmediately() {
        runBlocking {
            database.vocabularyDao().insertGroup(
                VocabularyGroupEntity("en", "ielts", "IELTS", selected = true),
            )
            database.vocabularyDao().insertGroup(
                VocabularyGroupEntity("en", "cet-4", "CET-4", selected = false),
            )
            database.vocabularyMembershipDao().insertMemberships(
                listOf(
                    VocabularyMembershipEntity("en", "ielts", "happy"),
                    VocabularyMembershipEntity("en", "ielts", "rain"),
                    VocabularyMembershipEntity("en", "cet-4", "rain"),
                ),
            )
            database.vocabularyDictionaryDao().insertEntry(
                VocabularyEntryEntity("en", "rain", "rain", "rain"),
            )
            database.vocabularyDictionaryDao().insertSenses(
                listOf(VocabularySenseEntity("en", "rain", 0, "noun", "雨", "/reɪn/", null)),
            )
        }
        database.openHelper.writableDatabase.execSQL(
            "INSERT INTO tags (name, createdAt) VALUES ('IELTS', 1)",
        )
        var failClear = false
        val repo = RoomVocabularyMembershipRepository(database) {
            if (failClear) {
                failClear = false
                throw IllegalStateException("注入清空失败")
            }
        }
        val registry = MembershipRegistry()
        val environment = MembershipEnvironment(emptyMap())
        renderManagement(registry, environment, repo)
        waitForText("IELTS · 2 词")
        waitForText("CET-4 · 1 词")
        waitForText("词典词头：1")

        // Cancel/dismiss leaves every member intact.
        composeRule.onNodeWithTag("clear_group_ielts").performScrollTo().performClick()
        waitForTag("clear_group_dialog")
        composeRule.onNodeWithTag("clear_group_dialog_name")
            .assertTextContains("IELTS", substring = true)
        composeRule.onNodeWithTag("clear_group_dialog_name")
            .assertTextContains("2 个成员", substring = true)
        composeRule.onNodeWithTag("clear_group_cancel").performClick()
        waitForTagGone("clear_group_dialog")
        assertEquals(3, tableCount("vocabulary_memberships"))
        composeRule.onNodeWithTag("clear_group_ielts").performScrollTo().assertIsDisplayed()

        // Injected failure keeps the dialog open with an explicit rollback message.
        failClear = true
        composeRule.onNodeWithTag("clear_group_ielts").performScrollTo().performClick()
        waitForTag("clear_group_dialog")
        composeRule.onNodeWithTag("clear_group_confirm").performClick()
        waitForTag("clear_group_error")
        composeRule.onNodeWithTag("clear_group_error")
            .assertTextContains("未修改任何成员", substring = true)
        composeRule.onNodeWithTag("clear_group_dialog").assertIsDisplayed()
        assertEquals(3, tableCount("vocabulary_memberships"))
        assertEquals(listOf("happy", "rain"), membershipForms("en", "ielts"))

        // Retry succeeds: only IELTS memberships clear; definition/other data survives.
        composeRule.onNodeWithTag("clear_group_confirm").performClick()
        waitForTagGone("clear_group_dialog")
        waitForText("IELTS · 0 词")
        waitForTag("vocabulary_clear_notice")
        composeRule.onNodeWithTag("vocabulary_clear_notice")
            .assertTextContains("IELTS", substring = true)
        composeRule.onNodeWithTag("vocabulary_clear_notice")
            .assertTextContains("2 个成员", substring = true)
        waitForText("CET-4 · 1 词")
        waitForText("词典词头：1")
        assertEquals(0, membershipForms("en", "ielts").size)
        assertEquals(listOf("rain"), membershipForms("en", "cet-4"))
        val group = runBlocking {
            database.vocabularyMembershipDao().group("en", "ielts")
        }
        assertNotNull(group)
        assertEquals("IELTS", group!!.displayName)
        assertTrue(group.selected)
        assertEquals(1, tableCount("tags"))
        assertEquals("IELTS", querySingleString("SELECT name FROM tags"))
        assertEquals(1, tableCount("vocabulary_entries"))

        // Reloading the management language tab shows the committed state.
        composeRule.onNodeWithTag("vocabulary_japanese").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vocabulary_english").performClick()
        waitForText("IELTS · 0 词")
        waitForText("CET-4 · 1 词")
        assertFalse(membershipForms("en", "ielts").isNotEmpty())
    }

    @Test
    fun stalePlanRefreshAndFailedImportRollbackThenRetryCommitsOnce() {
        runBlocking {
            database.vocabularyDao().insertGroup(
                VocabularyGroupEntity("en", "ielts", "IELTS", selected = false),
            )
            database.vocabularyMembershipDao().insertMemberships(
                listOf(VocabularyMembershipEntity("en", "ielts", "rain")),
            )
        }
        var failApply = false
        val repo = RoomVocabularyMembershipRepository(database) {
            if (failApply) {
                failApply = false
                throw IllegalStateException("注入保存失败")
            }
        }
        val registry = MembershipRegistry()
        val environment = MembershipEnvironment(
            mapOf(
                "content://fixture/membership/two" to ("two.csv" to "headword\nrain\nhappy\n"),
            ),
        )
        renderImportScreen(registry, environment, repo)
        chooseHeadwordOnlyMembershipFile(registry, "content://fixture/membership/two", "IELTS")
        composeRule.onNodeWithTag("vocabulary_membership_plan_totals")
            .performScrollTo()
            .assertTextContains("未匹配新增 1 个 · 已匹配 1 个", substring = true)
        composeRule.waitUntil(MEMBERSHIP_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsEnabled()
            }.isSuccess
        }

        // Group cleared after preview: the old plan must write nothing and stale.
        runBlocking {
            database.vocabularyMembershipDao().deleteMembershipsForGroup("en", "ielts")
        }
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_stale_plan")
        composeRule.onNodeWithTag("vocabulary_stale_plan")
            .performScrollTo()
            .assertTextContains("刷新预览", substring = true)
        assertEquals(0, tableCount("vocabulary_memberships"))

        // Refresh builds a plan with both heads as additions.
        composeRule.onNodeWithTag("vocabulary_refresh_preview").performScrollTo().performClick()
        waitForTag("vocabulary_membership_plan")
        composeRule.waitUntil(MEMBERSHIP_TIMEOUT) {
            composeRule.onAllNodes(hasText("未匹配新增 2 个 · 已匹配 0 个", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(MEMBERSHIP_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsEnabled()
            }.isSuccess
        }

        // Injected failure rolls back and offers retry.
        failApply = true
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_apply_error")
        composeRule.onNodeWithTag("vocabulary_apply_error")
            .performScrollTo()
            .assertTextContains("未写入任何更改", substring = true)
        assertEquals(0, tableCount("vocabulary_memberships"))
        assertEquals(1, tableCount("vocabulary_groups"))

        composeRule.onNodeWithTag("vocabulary_apply_retry").performScrollTo().performClick()
        waitForTag("vocabulary_membership_applied_summary")
        composeRule.onNodeWithTag("vocabulary_membership_applied_totals")
            .performScrollTo()
            .assertTextContains("新增成员 2 个 · 已匹配 0 个", substring = true)
        assertEquals(listOf("happy", "rain"), membershipForms("en", "ielts"))
        assertEquals(1, tableCount("vocabulary_groups"))
        assertEquals(0, tableCount("vocabulary_entries"))
        assertEquals(0, tableCount("lexemes"))
    }

    @Test
    fun combinedDictionaryAndMembershipUsesConfirmTogetherAsOneChange() {
        val registry = MembershipRegistry()
        val environment = MembershipEnvironment(
            mapOf(
                "content://fixture/membership/combined" to (
                    "combined.csv" to "headword,group\nhappy,IELTS\nrain,CET-4\n"
                    ),
            ),
        )
        renderImportScreen(
            registry = registry,
            environment = environment,
            membershipRepository = RoomVocabularyMembershipRepository(database),
            combinedRepository = RoomVocabularyCombinedImportRepository(database),
        )
        registry.results.addLast(VocabularySelectionResult("content://fixture/membership/combined", MEMBERSHIP_READ_GRANT))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        mapColumn("headword", 0)
        mapColumn("group", 1)
        // Both uses selected: dictionary is on by default, enabling membership
        // produces the combined plan with both sections visible.
        composeRule.onNodeWithTag("use_membership").performScrollTo().performClick()
        waitForTag("vocabulary_combined_plan")
        waitForTag("vocabulary_dictionary_plan")
        waitForTag("vocabulary_membership_plan")
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .performScrollTo()
            .assertTextContains("有效输入行 2 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .assertTextContains("新增 2 个，匹配 0 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .assertTextContains("目标 2 个，新增成员 2 个", substring = true)
        composeRule.waitUntil(MEMBERSHIP_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_combined_applied_summary")
        waitForTag("vocabulary_applied_summary")
        waitForTag("vocabulary_membership_applied_summary")
        composeRule.onNodeWithTag("vocabulary_combined_applied_totals")
            .performScrollTo()
            .assertTextContains("已确认有效输入行 2 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_applied_skipped")
            .performScrollTo()
            .assertTextContains("已跳过错误行 0 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()

        assertEquals(listOf("happy", "rain"), dictionaryForms("en"))
        assertEquals(listOf("happy"), membershipForms("en", "ielts"))
        assertEquals(listOf("rain"), membershipForms("en", "cet-4"))
        assertEquals(2, tableCount("vocabulary_groups"))
        assertEquals(2, tableCount("vocabulary_memberships"))
        assertEquals(1L, runBlocking { database.lexemeDao().dictionaryRevisionFor("en") })
        assertEquals(0, tableCount("lexemes"))
        assertEquals(0, tableCount("review_states"))
        assertEquals(0, tableCount("tags"))
    }

    private fun dictionaryForms(language: String): List<String> =
        database.openHelper.readableDatabase.query(
            "SELECT normalizedForm FROM vocabulary_entries WHERE language = ? ORDER BY normalizedForm",
            arrayOf(language),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    private fun tableCount(table: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    private fun membershipForms(language: String, groupKey: String): List<String> =
        database.openHelper.readableDatabase.query(
            "SELECT normalizedForm FROM vocabulary_memberships " +
                "WHERE language = ? AND groupKey = ? ORDER BY normalizedForm",
            arrayOf(language, groupKey),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    private fun querySingleString(sql: String): String? =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
}
