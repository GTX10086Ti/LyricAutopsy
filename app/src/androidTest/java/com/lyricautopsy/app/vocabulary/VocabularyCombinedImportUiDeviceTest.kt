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
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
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
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.PickerRouteHandler
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.library.LexemeLookup
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val COMBINED_TIMEOUT = 10_000L
private const val COMBINED_READ_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION
private const val COMMUTE_GROUP = "通勤词汇"

/**
 * Ticket 09 through real app surfaces: the commute combined import with both
 * uses, acknowledged rejected row excluded from both, applied summaries and
 * management counts, invalidation on purpose/mapping/file changes, stale plan
 * refresh and injected failure rollback with retry, plus lookup of an imported
 * combined head.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyCombinedImportUiDeviceTest {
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

    private class CombinedRegistry : ActivityResultRegistry() {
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
    }

    private class RegistryOwner(
        override val activityResultRegistry: ActivityResultRegistry,
    ) : ActivityResultRegistryOwner

    private class CombinedEnvironment(
        private val files: Map<String, Pair<String, String>>,
    ) : VocabularyImportEnvironment {
        override fun resolveDisplayName(uriString: String): String =
            files[uriString]?.first ?: "file.csv"

        override fun readBytes(uriString: String): ByteArray =
            files[uriString]?.second?.toByteArray(Charsets.UTF_8)
                ?: throw VocabularyReadException("无法读取所选词库文件")
    }

    private class CombinedRouteResolver : PickerRouteResolver {
        override fun otherAppHandler(kind: ImportFileKind): PickerRouteHandler? = null
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = COMBINED_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTagGone(tag: String, timeoutMillis: Long = COMBINED_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(text: String, timeoutMillis: Long = COMBINED_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(
                androidx.compose.ui.test.hasText(text, substring = true),
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun mapColumn(columnKey: String, index: Int) {
        composeRule.onNodeWithTag("map_$columnKey").performScrollTo().performClick()
        waitForTag("map_${columnKey}_col_$index")
        composeRule.onNodeWithTag("map_${columnKey}_col_$index").performClick()
        composeRule.waitForIdle()
    }

    private fun clearColumn(columnKey: String) {
        composeRule.onNodeWithTag("map_$columnKey").performScrollTo().performClick()
        waitForTag("map_${columnKey}_none")
        composeRule.onNodeWithTag("map_${columnKey}_none").performClick()
        composeRule.waitForIdle()
    }

    private fun waitForConfirmEnabled() {
        composeRule.waitUntil(COMBINED_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm")
                    .performScrollTo().assertIsEnabled()
            }.isSuccess
        }
    }

    private fun renderManagement(
        registry: CombinedRegistry,
        environment: CombinedEnvironment,
        combinedRepository: VocabularyCombinedImportRepository,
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
                        membershipRepository = RoomVocabularyMembershipRepository(database),
                        combinedImportRepository = combinedRepository,
                        importRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
                        pickerRouteResolver = CombinedRouteResolver(),
                        vocabularyRegistryProvider = { registry },
                    )
                }
            }
        }
        waitForTag("open_vocabulary_import")
    }

    private fun renderImportScreen(
        registry: CombinedRegistry,
        environment: CombinedEnvironment,
        combinedRepository: VocabularyCombinedImportRepository,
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
                            membershipImportRepository = RoomVocabularyMembershipRepository(database),
                            combinedImportRepository = combinedRepository,
                            importRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
                            pickerRouteResolver = CombinedRouteResolver(),
                            registryProvider = { registry },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private val commuteCsv = "headword,language,pos,meaning,ipa\n" +
        "harmony,en,adjective,和谐,/ˈhɑːməni/\n" +
        "happy,en,adjective,快乐,\n" +
        "habit,en,noun,旧习,\n" +
        "rain,en,noun,雨,\n" +
        ",en,noun,缺少,\n"

    private fun chooseCommuteFileAndMap(registry: CombinedRegistry, uri: String) {
        registry.results.addLast(VocabularySelectionResult(uri, COMBINED_READ_GRANT))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        mapColumn("headword", 0)
        mapColumn("language", 1)
        mapColumn("pos", 2)
        mapColumn("meaning", 3)
        mapColumn("ipa", 4)
    }

    private fun selectCombinedWithDestination(groupName: String) {
        composeRule.onNodeWithTag("use_membership").performScrollTo().performClick()
        waitForTag("destination_group_input")
        composeRule.onNodeWithTag("destination_group_input").performScrollTo()
            .performTextReplacement(groupName)
        composeRule.waitForIdle()
        waitForTag("vocabulary_combined_plan")
        waitForTag("vocabulary_dictionary_plan")
        waitForTag("vocabulary_membership_plan")
    }

    @Test
    fun commuteCombinedImportReportsBothUsesAppliesAndUpdatesManagement() {
        runBlocking {
            seedEntry("en", "happy", "adjective", "高兴", "/ˈhæpi/")
            seedEntry("en", "habit", "noun", "习惯", "/ˈhæbɪt/")
            seedEntry("en", "rain", "noun", "雨", "/reɪn/")
            database.vocabularyDao().insertGroup(
                VocabularyGroupEntity("en", COMMUTE_GROUP, COMMUTE_GROUP, selected = true),
            )
        }
        val registry = CombinedRegistry()
        val environment = CombinedEnvironment(
            mapOf(
                "content://fixture/combined/commute" to ("commute.csv" to commuteCsv),
            ),
        )
        renderManagement(registry, environment, RoomVocabularyCombinedImportRepository(database))

        composeRule.onNodeWithTag("open_vocabulary_import").performClick()
        waitForTag("vocabulary_import_title")
        chooseCommuteFileAndMap(registry, "content://fixture/combined/commute")
        waitForText("有效：4 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count")
            .assertTextContains("错误：1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_preview_reason_6").performScrollTo()
            .assertTextContains("缺少词头", substring = true)

        selectCombinedWithDestination(COMMUTE_GROUP)
        waitForText("有效：4 行")
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .performScrollTo()
            .assertTextContains("有效输入行 4 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .assertTextContains("新增 1 个，匹配 3 个（更新 2，保留 1）", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .assertTextContains("字段冲突 2 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .assertTextContains("目标 1 个，新增成员 4 个，已匹配 0 个", substring = true)

        // Dictionary section shows old → proposed changes and additions.
        composeRule.onNodeWithTag("vocabulary_plan_totals")
            .performScrollTo()
            .assertTextContains("新增词头 1 个 · 匹配 3 个（更新 2，保留 1）", substring = true)
        composeRule.onNodeWithTag("vocabulary_plan_additions_en")
            .performScrollTo()
            .assertTextContains("harmony", substring = true)
        composeRule.onNodeWithTag("vocabulary_plan_changes_en")
            .performScrollTo()
            .assertTextContains("高兴 → 快乐", substring = true)
        composeRule.onNodeWithTag("vocabulary_plan_changes_en")
            .assertTextContains("习惯 → 旧习", substring = true)
        // Membership section shows the destination group and additions.
        composeRule.onNodeWithTag("vocabulary_membership_plan_totals")
            .performScrollTo()
            .assertTextContains("目标分组 1 个（新建 0，已有 1）", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_plan_totals")
            .assertTextContains("未匹配新增 4 个 · 已匹配 0 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_target_additions_en_$COMMUTE_GROUP")
            .performScrollTo()
            .assertTextContains("harmony", substring = true)

        // Confirmation is blocked until the rejected row is acknowledged.
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo()
            .assertIsOff().performClick()
        waitForConfirmEnabled()
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_combined_applied_summary")
        waitForTag("vocabulary_applied_summary")
        waitForTag("vocabulary_membership_applied_summary")
        composeRule.onNodeWithTag("vocabulary_combined_applied_totals")
            .performScrollTo()
            .assertTextContains("已确认有效输入行 4 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_applied_totals")
            .assertTextContains("新增 1 个，匹配 3 个（更新 2，保留 1）", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_applied_totals")
            .assertTextContains("新增成员 4 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_applied_skipped")
            .performScrollTo()
            .assertTextContains("已跳过错误行 1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_applied_totals")
            .performScrollTo()
            .assertTextContains("新增词头 1 个 · 匹配 3 个（更新 2，保留 1）", substring = true)
        composeRule.onNodeWithTag("vocabulary_membership_applied_totals")
            .performScrollTo()
            .assertTextContains("新增成员 4 个 · 已匹配 0 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()

        // Both uses committed; the rejected row contributed to neither.
        assertEquals(listOf("habit", "happy", "harmony", "rain"), dictionaryForms("en"))
        val dao = database.vocabularyDictionaryDao()
        runBlocking {
            assertEquals("快乐", dao.senses("en", "happy").single().meaning)
            assertEquals("/ˈhæpi/", dao.senses("en", "happy").single().ipa)
            assertEquals("旧习", dao.senses("en", "habit").single().meaning)
            assertEquals("/ˈhæbɪt/", dao.senses("en", "habit").single().ipa)
            assertEquals("雨", dao.senses("en", "rain").single().meaning)
            assertEquals("和谐", dao.senses("en", "harmony").single().meaning)
            assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))
        }
        assertEquals(listOf("habit", "happy", "harmony", "rain"), membershipForms("en", COMMUTE_GROUP))
        assertEquals(1, tableCount("vocabulary_groups"))
        assertEquals(4, tableCount("vocabulary_memberships"))
        assertEquals(0, tableCount("lexemes"))
        assertEquals(0, tableCount("user_lexeme_content"))
        assertEquals(0, tableCount("review_states"))
        assertEquals(0, tableCount("review_events"))
        assertEquals(0, tableCount("tags"))
        assertTrue(runBlocking { database.vocabularyMembershipDao().group("en", COMMUTE_GROUP)!!.selected })

        // Returning to management shows the updated dictionary and group counts.
        composeRule.onNodeWithTag("vocabulary_import_cancel").performScrollTo().performClick()
        waitForTag("open_vocabulary_import")
        waitForText("词典词头：4")
        waitForText("$COMMUTE_GROUP · 4 词")
    }

    @Test
    fun changingPurposeMappingOrFileInvalidatesCombinedPlanAndAcknowledgment() {
        val registry = CombinedRegistry()
        val environment = CombinedEnvironment(
            mapOf(
                "content://fixture/combined/first" to (
                    "first.csv" to
                        "headword,language,meaning\n" +
                        "happy,en,高兴\n" +
                        ",en,缺少\n"
                    ),
                "content://fixture/combined/second" to (
                    "second.csv" to
                        "headword,language,meaning\n" +
                        "harmony,en,和谐\n"
                    ),
            ),
        )
        renderImportScreen(registry, environment, RoomVocabularyCombinedImportRepository(database))
        registry.results.addLast(VocabularySelectionResult("content://fixture/combined/first", COMBINED_READ_GRANT))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        mapColumn("headword", 0)
        mapColumn("language", 1)
        mapColumn("meaning", 2)
        composeRule.onNodeWithTag("use_membership").performScrollTo().performClick()
        waitForTag("destination_group_input")
        composeRule.onNodeWithTag("destination_group_input").performScrollTo()
            .performTextReplacement(COMMUTE_GROUP)
        composeRule.waitForIdle()
        waitForTag("vocabulary_combined_plan")
        waitForText("有效：1 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count")
            .assertTextContains("错误：1 行", substring = true)

        // Acknowledging enables save.
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo()
            .assertIsOff().performClick()
        waitForConfirmEnabled()

        // Purpose change rebuilds the plan and resets the acknowledgment.
        composeRule.onNodeWithTag("use_dictionary").performScrollTo().performClick()
        waitForTagGone("vocabulary_combined_plan")
        waitForTag("vocabulary_membership_plan")
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("use_dictionary").performScrollTo().performClick()
        waitForTag("vocabulary_combined_plan")
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()

        // Mapping change rebuilds both plan sections and resets acknowledgment.
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().performClick()
        waitForConfirmEnabled()
        clearColumn("language")
        waitForTag("vocabulary_combined_plan")
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
        mapColumn("language", 1)
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().assertIsOff()

        // Changing the file discards the old plan and its acknowledgment; the
        // new file has no error and confirms only its own row.
        registry.results.addLast(VocabularySelectionResult("content://fixture/combined/second", COMBINED_READ_GRANT))
        composeRule.onNodeWithTag("change_vocabulary_file").performScrollTo().performClick()
        waitForText("second.csv")
        waitForTagGone("vocabulary_acknowledge_errors")
        waitForText("有效：1 行")
        composeRule.onNodeWithTag("vocabulary_rejected_count")
            .assertTextContains("错误：0 行", substring = true)
        waitForTag("vocabulary_combined_plan")
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .performScrollTo()
            .assertTextContains("有效输入行 1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_combined_plan_totals")
            .assertTextContains("新增 1 个，匹配 0 个", substring = true)
        waitForConfirmEnabled()
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_combined_applied_summary")
        composeRule.onNodeWithTag("vocabulary_combined_applied_skipped")
            .performScrollTo()
            .assertTextContains("已跳过错误行 0 行", substring = true)
        assertEquals(listOf("harmony"), dictionaryForms("en"))
        assertEquals(listOf("harmony"), membershipForms("en", COMMUTE_GROUP))
        assertEquals(1, tableCount("vocabulary_entries"))
        assertEquals(1, tableCount("vocabulary_memberships"))
    }

    @Test
    fun staleCombinedPlanRefreshAndInjectedFailureRollBackBothUsesThenRetry() {
        var failNextApply = false
        val repo = RoomVocabularyCombinedImportRepository(database) {
            if (failNextApply) {
                failNextApply = false
                throw IllegalStateException("注入保存失败")
            }
        }
        val registry = CombinedRegistry()
        val environment = CombinedEnvironment(
            mapOf(
                "content://fixture/combined/stale" to (
                    "stale.csv" to
                        "headword,language,meaning\n" +
                        "happy,en,高兴\n" +
                        "rain,en,雨\n"
                    ),
            ),
        )
        renderImportScreen(registry, environment, repo)
        registry.results.addLast(
            VocabularySelectionResult("content://fixture/combined/stale", COMBINED_READ_GRANT),
        )
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        mapColumn("headword", 0)
        mapColumn("language", 1)
        mapColumn("meaning", 2)
        composeRule.onNodeWithTag("use_membership").performScrollTo().performClick()
        waitForTag("destination_group_input")
        composeRule.onNodeWithTag("destination_group_input").performScrollTo()
            .performTextReplacement(COMMUTE_GROUP)
        composeRule.waitForIdle()
        waitForTag("vocabulary_combined_plan")
        waitForConfirmEnabled()

        // Destination dictionary revision moves after preview: zero writes.
        runBlocking {
            database.vocabularyDictionaryDao().ensureLanguageState("en")
            database.vocabularyDictionaryDao().bumpDictionaryRevision("en")
        }
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_stale_plan")
        composeRule.onNodeWithTag("vocabulary_stale_plan")
            .performScrollTo()
            .assertTextContains("刷新预览", substring = true)
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
        assertEquals(0, tableCount("vocabulary_entries"))
        assertEquals(0, tableCount("vocabulary_groups"))
        assertEquals(0, tableCount("vocabulary_memberships"))
        assertEquals(1L, runBlocking { database.lexemeDao().dictionaryRevisionFor("en") })

        // Refresh rebuilds both plans from the live snapshot.
        composeRule.onNodeWithTag("vocabulary_refresh_preview").performScrollTo().performClick()
        waitForTag("vocabulary_combined_plan")
        waitForTag("vocabulary_dictionary_plan")
        waitForTag("vocabulary_membership_plan")
        waitForConfirmEnabled()

        // Failure injected between dictionary and membership writes rolls back both.
        failNextApply = true
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_apply_error")
        composeRule.onNodeWithTag("vocabulary_apply_error")
            .performScrollTo()
            .assertTextContains("未写入任何更改", substring = true)
        assertEquals(0, tableCount("vocabulary_entries"))
        assertEquals(0, tableCount("vocabulary_senses"))
        assertEquals(0, tableCount("vocabulary_groups"))
        assertEquals(0, tableCount("vocabulary_memberships"))
        assertEquals(1L, runBlocking { database.lexemeDao().dictionaryRevisionFor("en") })

        // Retry commits both uses once.
        composeRule.onNodeWithTag("vocabulary_apply_retry").performScrollTo().performClick()
        waitForTag("vocabulary_combined_applied_summary")
        composeRule.onNodeWithTag("vocabulary_combined_applied_totals")
            .performScrollTo()
            .assertTextContains("新增成员 2 个", substring = true)
        assertEquals(listOf("happy", "rain"), dictionaryForms("en"))
        assertEquals(listOf("happy", "rain"), membershipForms("en", COMMUTE_GROUP))
        assertEquals(1, tableCount("vocabulary_groups"))
        assertEquals(2, tableCount("vocabulary_memberships"))
        assertEquals(2L, runBlocking { database.lexemeDao().dictionaryRevisionFor("en") })
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun importedCombinedHeadIsVisibleThroughLookupAsReadOnlyImportedDetail() {
        runBlocking {
            val preview = previewVocabularyImport(
                "headword,language,pos,meaning,ipa\nharmony,en,adjective,和谐,/ˈhɑːməni/\n",
                VocabularyImportConfiguration(
                    delimiter = VocabularyImportDelimiter.CSV,
                    hasHeaders = true,
                    uses = VocabularyImportUses(dictionary = true, membership = true),
                    mapping = VocabularyColumnMapping(
                        headword = 0,
                        language = 1,
                        partOfSpeech = 2,
                        meaning = 3,
                        ipa = 4,
                    ),
                    defaultLanguage = SupportedLanguage.ENGLISH,
                    destinationGroup = COMMUTE_GROUP,
                ),
            )
            val repo = RoomVocabularyCombinedImportRepository(database)
            val plan = repo.plan(preview.validRows)
            assertTrue(repo.apply(plan) is VocabularyCombinedApplyOutcome.Applied)
        }
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    language = "en",
                    normalizedForm = "harmony",
                    displayForm = "harmony",
                    dao = database.lexemeDao(),
                    onBack = {},
                )
            }
        }
        waitForTag("lexeme_detail_meaning")
        composeRule.onNodeWithTag("lexeme_detail_dictionary_only")
            .assertTextContains("只读", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assertTextContains("和谐 · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assertTextContains("/ˈhɑːməni/ · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_edit").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_detail_correct").assertDoesNotExist()
    }

    // --- fixtures & helpers -------------------------------------------------

    private suspend fun seedEntry(
        language: String,
        normalized: String,
        pos: String?,
        meaning: String?,
        ipa: String?,
    ) {
        val dao = database.vocabularyDictionaryDao()
        dao.insertEntry(
            VocabularyEntryEntity(
                language = language,
                normalizedForm = normalized,
                displayForm = normalized,
                searchKey = vocabularySearchKey(language, normalized),
            ),
        )
        dao.insertSenses(
            listOf(
                VocabularySenseEntity(
                    language = language,
                    normalizedForm = normalized,
                    senseOrder = 0,
                    partOfSpeech = pos,
                    meaning = meaning,
                    ipa = ipa,
                    reading = null,
                ),
            ),
        )
    }

    private fun tableCount(table: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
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
}
