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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.VocabularyManagementScreen
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.fileimport.ImportFileKind
import com.lyricautopsy.app.fileimport.InMemoryImportRoutePreferencesStore
import com.lyricautopsy.app.fileimport.PickerRouteHandler
import com.lyricautopsy.app.fileimport.PickerRouteResolver
import com.lyricautopsy.app.library.LexemeLookup
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.review.ReviewDetailScreen
import com.lyricautopsy.app.review.ReviewLexemeEntry
import com.lyricautopsy.app.review.ReviewQueueMode
import com.lyricautopsy.app.review.ReviewQueueState
import com.lyricautopsy.app.review.ReviewRating
import com.lyricautopsy.app.review.ReviewRecallScreen
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import com.lyricautopsy.app.usercontent.RoomImportedFieldsLookup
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

private const val DICT_READ_GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION
private const val DICT_TIMEOUT = 10_000L

/**
 * Ticket 06 through real app surfaces: dictionary-only preview confirmation,
 * applied summary, management count including unmatched heads, Song card and
 * revealed review answer imported fallback with provenance, clue-free recall,
 * cancel, stale refresh and failed-write rollback with retry.
 */
@RunWith(AndroidJUnit4::class)
class VocabularyDictionaryImportUiDeviceTest {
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

    private class DictRegistry : ActivityResultRegistry() {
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

    private class DictEnvironment(
        private val files: Map<String, Pair<String, String>>,
    ) : VocabularyImportEnvironment {
        override fun resolveDisplayName(uriString: String): String =
            files[uriString]?.first ?: "file.csv"

        override fun readBytes(uriString: String): ByteArray =
            files[uriString]?.second?.toByteArray(Charsets.UTF_8)
                ?: throw VocabularyReadException("无法读取所选词库文件")
    }

    private class DictRouteResolver : PickerRouteResolver {
        override fun otherAppHandler(kind: ImportFileKind): PickerRouteHandler? = null
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = DICT_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTagGone(tag: String, timeoutMillis: Long = DICT_TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForText(text: String, substring: Boolean = true) {
        composeRule.waitUntil(DICT_TIMEOUT) {
            composeRule.onAllNodes(hasText(text, substring = substring))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun mapColumn(columnKey: String, index: Int) {
        composeRule.onNodeWithTag("map_$columnKey").performScrollTo().performClick()
        waitForTag("map_${columnKey}_col_$index")
        composeRule.onNodeWithTag("map_${columnKey}_col_$index").performClick()
        composeRule.waitForIdle()
    }

    private fun chooseAndMapDictionaryFile(
        registry: DictRegistry,
        uri: String,
        includeIpa: Boolean = true,
    ) {
        registry.results.addLast(VocabularySelectionResult(uri, DICT_READ_GRANT))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        mapColumn("headword", 0)
        mapColumn("pos", 1)
        mapColumn("meaning", 2)
        if (includeIpa) mapColumn("ipa", 3)
        waitForTag("vocabulary_dictionary_plan")
    }

    private fun renderManagement(
        registry: DictRegistry,
        environment: DictEnvironment,
        repository: VocabularyDictionaryImportRepository,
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
                        dictionaryImportRepository = repository,
                        importRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
                        pickerRouteResolver = DictRouteResolver(),
                        vocabularyRegistryProvider = { registry },
                    )
                }
            }
        }
        waitForTag("open_vocabulary_import")
    }

    private fun renderImportScreen(
        registry: DictRegistry,
        environment: DictEnvironment,
        repository: VocabularyDictionaryImportRepository,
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
                            dictionaryImportRepository = repository,
                            importRoutePreferencesStore = InMemoryImportRoutePreferencesStore(),
                            pickerRouteResolver = DictRouteResolver(),
                            registryProvider = { registry },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private val commuteDictionaryCsv = "headword,pos,meaning,ipa\n" +
        "rain,noun,雨水,/reɪn/\n" +
        "happy,adjective,高兴,/ˈhæpi/\n" +
        ",missing,\n" +
        "happy,adjective,高兴,/ˈhæpi/\n"

    @Test
    fun cancelLeavesNothingThenConfirmShowsAppliedSummaryAndCountIncludesUnmatchedHead() { runBlocking {
        seedEntry("en", "rain", "rain", "noun", "雨", "/reɪn/")
        val registry = DictRegistry()
        val environment = DictEnvironment(
            mapOf("content://fixture/dict/commute" to ("commute.csv" to commuteDictionaryCsv)),
        )
        val repo = RoomVocabularyDictionaryImportRepository(database)
        renderManagement(registry, environment, repo)

        composeRule.onNodeWithTag("open_vocabulary_import").performClick()
        waitForTag("vocabulary_import_title")
        chooseAndMapDictionaryFile(registry, "content://fixture/dict/commute")

        // Inspection classifies additions, matches, changed and retained values.
        composeRule.onNodeWithTag("vocabulary_plan_summary_en")
            .performScrollTo()
            .assertTextContains("新增 1 · 匹配 1（更新 1，保留 0）", substring = true)
        composeRule.onNodeWithTag("vocabulary_plan_changes_en")
            .performScrollTo()
            .assertTextContains("雨 → 雨水", substring = true)
        composeRule.onNodeWithTag("vocabulary_plan_totals")
            .assertTextContains("新增词头 1 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_plan_additions_en")
            .performScrollTo()
            .assertTextContains("happy", substring = true)
        composeRule.onNodeWithTag("vocabulary_plan_inspect_en_rain")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("vocabulary_head_inspect_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_head_inspect_old")
            .assertTextContains("雨", substring = true)
        composeRule.onNodeWithTag("vocabulary_head_inspect_proposed")
            .assertTextContains("雨水", substring = true)
        composeRule.onNodeWithTag("vocabulary_head_inspect_source")
            .assertTextContains("导入词典", substring = true)
        composeRule.onNodeWithTag("vocabulary_head_inspect_close").performClick()
        composeRule.onNodeWithTag("vocabulary_preview_row_2")
            .performScrollTo()
            .performClick()
        composeRule.onNodeWithTag("vocabulary_preview_row_inspect_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_preview_row_inspect_old").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_preview_row_inspect_proposed").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_preview_row_inspect_source").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_preview_row_inspect_close").performClick()

        // Invalid row requires explicit acknowledgment before confirmation.
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsEnabled()

        // Cancel discards the preview and leaves the dictionary untouched.
        composeRule.onNodeWithTag("vocabulary_import_cancel").performScrollTo().performClick()
        waitForTag("open_vocabulary_import")
        waitForTagGone("vocabulary_import_title")
        assertEquals(1, dictionaryEntryCount("en"))
        assertTrue(database.vocabularyDictionaryDao().entry("en", "happy") == null)
        waitForText("词典词头：1")

        // Reopen, choose the same file, acknowledge and confirm.
        composeRule.onNodeWithTag("open_vocabulary_import").performClick()
        waitForTag("vocabulary_import_title")
        chooseAndMapDictionaryFile(registry, "content://fixture/dict/commute")
        composeRule.onNodeWithTag("vocabulary_acknowledge_errors").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_applied_summary")
        composeRule.onNodeWithTag("vocabulary_applied_totals")
            .performScrollTo()
            .assertTextContains("新增词头 1 个 · 匹配 1 个（更新 1，保留 0）", substring = true)
        composeRule.onNodeWithTag("vocabulary_applied_fields")
            .performScrollTo()
            .assertTextContains("新增释义 1 条 · 更新字段 1 个 · 保留字段值 2 个", substring = true)
        composeRule.onNodeWithTag("vocabulary_applied_skipped")
            .performScrollTo()
            .assertTextContains("已跳过错误行 1 行", substring = true)
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()

        assertEquals(2, dictionaryEntryCount("en"))
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))
        assertEquals("雨水", database.vocabularyDictionaryDao().senses("en", "rain").single().meaning)
        assertEquals("/ˈhæpi/", database.vocabularyDictionaryDao().senses("en", "happy").single().ipa)

        // The dictionary count includes the unmatched head happy.
        composeRule.onNodeWithTag("vocabulary_import_cancel").performScrollTo().performClick()
        waitForTag("open_vocabulary_import")
        waitForText("词典词头：2")
        composeRule.onNodeWithTag("open_vocabulary_import").assertIsDisplayed()
    } }

    @Test
    fun stalePlanRequiresRefreshThenFailureRollsBackAndRetryCommits() { runBlocking {
        seedEntry("en", "rain", "rain", "noun", "雨", "/reɪn/")
        var failNextApply = false
        val repo = RoomVocabularyDictionaryImportRepository(database) {
            if (failNextApply) {
                failNextApply = false
                throw IllegalStateException("注入写入失败")
            }
        }
        val registry = DictRegistry()
        val environment = DictEnvironment(
            mapOf(
                "content://fixture/dict/clean" to (
                    "clean.csv" to
                        "headword,pos,meaning,ipa\nrain,noun,雨水,/reɪn/\nhappy,adjective,高兴,/ˈhæpi/\n"
                    ),
            ),
        )
        renderImportScreen(registry, environment, repo)
        chooseAndMapDictionaryFile(registry, "content://fixture/dict/clean")
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsEnabled()

        // A relevant value changes after preview: the old plan is rejected with zero writes.
        database.vocabularyDictionaryDao().ensureLanguageState("en")
        database.vocabularyDictionaryDao().bumpDictionaryRevision("en")
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_stale_plan")
        composeRule.onNodeWithTag("vocabulary_stale_plan")
            .performScrollTo()
            .assertTextContains("刷新预览", substring = true)
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsNotEnabled()
        assertEquals(1, dictionaryEntryCount("en"))
        assertTrue(database.vocabularyDictionaryDao().entry("en", "happy") == null)
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))

        // Refreshing the preview produces a fresh plan that can be confirmed.
        composeRule.onNodeWithTag("vocabulary_refresh_preview").performScrollTo().performClick()
        waitForTag("vocabulary_dictionary_plan")
        composeRule.waitUntil(DICT_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").assertIsEnabled()
            }.isSuccess
        }

        // An injected write failure rolls back everything and offers retry.
        failNextApply = true
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_apply_error")
        composeRule.onNodeWithTag("vocabulary_apply_error")
            .performScrollTo()
            .assertTextContains("未写入任何更改", substring = true)
        assertEquals(1, dictionaryEntryCount("en"))
        assertEquals("雨", database.vocabularyDictionaryDao().senses("en", "rain").single().meaning)
        assertTrue(database.vocabularyDictionaryDao().entry("en", "happy") == null)
        assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("en"))

        // Retry commits the same accepted plan once and shows the summary.
        composeRule.onNodeWithTag("vocabulary_apply_retry").performScrollTo().performClick()
        waitForTag("vocabulary_applied_summary")
        composeRule.onNodeWithTag("vocabulary_applied_totals")
            .performScrollTo()
            .assertTextContains("新增词头 1 个 · 匹配 1 个（更新 1，保留 0）", substring = true)
        assertEquals(2, dictionaryEntryCount("en"))
        assertEquals(2L, database.lexemeDao().dictionaryRevisionFor("en"))
        assertEquals("雨水", database.vocabularyDictionaryDao().senses("en", "rain").single().meaning)
    } }

    @Test
    fun songLexemeCardShowsImportedFallbackWithProvenanceAndBuiltInWinsConflictingMeaning() {
        runBlocking {
            val line = seedSongWithLexeme()
            seedDictionaryViaRepository()
            renderSongForLingeringLexeme(line)
        }
        val lexemeId = runBlocking { database.lexemeDao().findByExternalUuid(DICT_UUID)!!.lexemeId }
        assertSongCardResolution(lexemeId)
    }

    private fun renderSongForLingeringLexeme(line: LyricLineEntity) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(trackId = line.trackId, title = "Midnight Static"),
                    lyricLineDataSource = database.trackDao(),
                    onBack = {},
                    lexemeDataSource = database.lexemeDao(),
                    lexemeExtraction = null,
                    userContentRepository = userContentRepository,
                    activeVersionUuid = line.versionUuid,
                    importedFieldsLookup = RoomImportedFieldsLookup(database.lexemeDao()),
                )
            }
        }
    }

    private fun assertSongCardResolution(lexemeId: Long) {
        waitForTag("track_detail_mode_switch")
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        waitForTag("lexeme_card_$lexemeId")
        composeRule.onNodeWithTag("lexeme_card_$lexemeId").performClick()

        // Built-in meaning beats the conflicting imported meaning; missing IPA
        // falls back to the imported value with visible provenance.
        waitForTag("lexeme_base_meaning")
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_base_meaning"))
        composeRule.onNodeWithTag("lexeme_base_meaning")
            .assertTextContains("基础释义：逗留", substring = true)
        composeRule.onNodeWithTag("lexeme_pronunciation")
            .assertTextContains("/ˈlɪŋɡə/ · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_meaning_source")
            .assertTextContains("释义来源：词典基义", substring = true)
        runBlocking {
            // Imported data never was copied into the built-in lexeme columns.
            assertEquals(null, database.lexemeDao().findByExternalUuid(DICT_UUID)!!.ipa)
            assertEquals("逗留", database.lexemeDao().findByExternalUuid(DICT_UUID)!!.baseMeaning)
        }
        assertEquals(2, dictionaryEntryCount("en"))

        // A learner correction wins its own field over built-in and imported.
        runBlocking {
            userContentRepository.setOverride(
                lexemeId,
                com.lyricautopsy.app.data.UserOverrideField.MEANING,
                "我的纠正",
            )
        }
        composeRule.waitUntil(DICT_TIMEOUT) {
            composeRule.onAllNodes(hasText("基础释义：我的纠正（我的纠正）", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_meaning_source")
            .assertTextContains("释义来源：我的纠正", substring = true)
        composeRule.onNodeWithTag("lexeme_pronunciation")
            .assertTextContains("/ˈlɪŋɡə/ · 导入词典", substring = true)
        // Note and schedule remain untouched by dictionary import and correction.
        runBlocking {
            assertEquals("保留笔记", userContentRepository.observeContent(lexemeId).first()!!.note)
            assertEquals(1_900_000_000_000L, database.reviewStateDao().stateFor(lexemeId)!!.dueAt)
        }
    }

    @Test
    fun revealedReviewAnswerShowsImportedFallbackProvenance() {
        val (entry, queue) = runBlocking {
            seedSongWithLexeme()
            seedDictionaryViaRepository()
            val lexemeId = database.lexemeDao().findByExternalUuid(DICT_UUID)!!.lexemeId
            ReviewLexemeEntry(lexemeId, "en", "linger") to ReviewQueueState(
                languageTag = "en",
                mode = ReviewQueueMode.SINGLE,
                orderedLexemeIds = listOf(lexemeId),
            )
        }
        val lexemeId = entry.lexemeId
        val contextsFlow = database.lexemeDao().observeLexemeContexts(lexemeId, "en")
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
                    userContentRepository = userContentRepository,
                    importedFieldsLookup = RoomImportedFieldsLookup(database.lexemeDao()),
                )
            }
        }
        // Revealed answer: built-in meaning wins, missing IPA falls back to imported.
        waitForTag("review_detail_base_meaning")
        composeRule.onNodeWithTag("review_detail_base_meaning")
            .assertTextContains("释义：逗留", substring = true)
        composeRule.onNodeWithTag("review_detail_pronunciation")
            .assertTextContains("IPA：/ˈlɪŋɡə/ · 导入词典", substring = true)
        composeRule.onNodeWithTag("review_detail_meaning_source")
            .assertTextContains("释义来源：词典基义", substring = true)
    }

    @Test
    fun recallStaysFreeOfImportedHintsBeforeReveal() {
        val (entry, queue) = runBlocking {
            seedSongWithLexeme()
            seedDictionaryViaRepository()
            val lexemeId = database.lexemeDao().findByExternalUuid(DICT_UUID)!!.lexemeId
            ReviewLexemeEntry(lexemeId, "en", "linger") to ReviewQueueState(
                languageTag = "en",
                mode = ReviewQueueMode.SINGLE,
                orderedLexemeIds = listOf(lexemeId),
            )
        }
        composeRule.setContent {
            MaterialTheme {
                ReviewRecallScreen(
                    queue = queue,
                    entries = listOf(entry),
                    onExit = {},
                    onSelectRating = { _, _ -> },
                )
            }
        }
        waitForTag("review_recall_lexeme")
        listOf("久久不散", "导入词典", "/ˈlɪŋɡə/", "IPA", "释义").forEach { token ->
            composeRule.onAllNodes(hasText(token, substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().let { nodes ->
                    assertTrue("recall leaked $token", nodes.isEmpty())
                }
        }
    }

    @Test
    fun uncertainJapaneseBindingIsShownAndLeavesUnresolvedHeadUnapplied() {
        val registry = DictRegistry()
        val environment = DictEnvironment(
            mapOf(
                "content://fixture/dict/folded" to (
                    "folded.csv" to
                        "headword,language,pos,meaning,kana\nふぃるむ,ja,名詞,胶卷,ふぃるむ\n"
                    ),
            ),
        )
        renderImportScreen(registry, environment, RoomVocabularyDictionaryImportRepository(database))
        chooseAndMapJapaneseFoldedFile(registry, "content://fixture/dict/folded")

        composeRule.onNodeWithTag("vocabulary_plan_summary_ja")
            .performScrollTo()
            .assertTextContains("待确认 1", substring = true)
        composeRule.onNodeWithTag("vocabulary_binding_ja_ふぃるむ")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_binding_candidates_ja_ふぃるむ")
            .assertTextContains("フィルム（内置词典）", substring = true)
        composeRule.onNodeWithTag("vocabulary_binding_state_ja_ふぃるむ")
            .assertTextContains("尚未选择", substring = true)
        composeRule.onNodeWithTag("vocabulary_plan_unresolved_ja")
            .performScrollTo()
            .assertTextContains("需确认绑定目标", substring = true)

        // No explicit choice: confirmation leaves the uncertain head unapplied.
        composeRule.waitUntil(DICT_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_applied_summary")
        composeRule.onNodeWithTag("vocabulary_applied_skipped")
            .performScrollTo()
            .assertTextContains("未应用待确认 1 条", substring = true)
        assertEquals(0, dictionaryEntryCount("ja"))
        assertEquals(0L, runBlocking { database.lexemeDao().dictionaryRevisionFor("ja") } ?: 0L)
    }

    @Test
    fun uncertainJapaneseBindingCanBeResolvedExplicitlyToCandidateOrOwnHead() {
        val registry = DictRegistry()
        val environment = DictEnvironment(
            mapOf(
                "content://fixture/dict/folded2" to (
                    "folded2.csv" to
                        "headword,language,pos,meaning,kana\nふぃるむ,ja,名詞,胶卷,ふぃるむ\n"
                    ),
            ),
        )
        renderImportScreen(registry, environment, RoomVocabularyDictionaryImportRepository(database))
        chooseAndMapJapaneseFoldedFile(registry, "content://fixture/dict/folded2")

        // Choosing "import separately" updates the plan to an addition of its own K.
        composeRule.onNodeWithTag("vocabulary_binding_separate_ja_ふぃるむ")
            .performScrollTo()
            .performClick()
        waitForText("已选择：作为独立词头导入")
        composeRule.waitUntil(DICT_TIMEOUT) {
            composeRule.onAllNodes(hasText("待确认 0", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vocabulary_binding_state_ja_ふぃるむ")
            .performScrollTo()
            .assertTextContains("已选择：作为独立词头导入", substring = true)

        // Then choose the canonical candidate binding (built-in フィルム).
        composeRule.onNodeWithTag("vocabulary_binding_candidate_ja_ふぃるむ_フィルム")
            .performScrollTo()
            .performClick()
        waitForText("已选择：绑定到 フィルム")
        composeRule.waitUntil(DICT_TIMEOUT) {
            composeRule.onAllNodes(hasText("新增词头 1 个", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vocabulary_binding_state_ja_ふぃるむ")
            .performScrollTo()
            .assertTextContains("已选择：绑定到 フィルム", substring = true)
        composeRule.waitUntil(DICT_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_applied_summary")
        assertEquals(1, dictionaryEntryCount("ja"))
        runBlocking {
            val dao = database.vocabularyDictionaryDao()
            assertTrue(dao.entry("ja", "ふぃるむ") == null)
            val stored = dao.senses("ja", "フィルム").single()
            assertEquals("名詞", stored.partOfSpeech)
            assertEquals("胶卷", stored.meaning)
            assertEquals("ふぃるむ", stored.reading)
            assertEquals(1L, database.lexemeDao().dictionaryRevisionFor("ja"))
        }
    }

    @Test
    fun ambiguousSenseReplacementShowsOldSensesAndPatchesOnlyChosenOne() {
        runBlocking {
            importDictionary(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "bank,en,noun,银行,/bæŋk/,\n" +
                    "bank,en,noun,河岸,/bæŋk/,\n",
            )
        }
        val registry = DictRegistry()
        val environment = DictEnvironment(
            mapOf(
                "content://fixture/dict/ambiguous" to (
                    "ambiguous.csv" to
                        "headword,pos,meaning,ipa\nbank,noun,储蓄,\n"
                    ),
            ),
        )
        renderImportScreen(registry, environment, RoomVocabularyDictionaryImportRepository(database))
        chooseAndMapDictionaryFile(registry, "content://fixture/dict/ambiguous")

        composeRule.onNodeWithTag("vocabulary_plan_unresolved_en")
            .performScrollTo()
            .assertTextContains("待确认", substring = true)
        composeRule.onNodeWithTag("vocabulary_ambiguous_old_en_bank")
            .performScrollTo()
            .assertTextContains("银行", substring = true)
        composeRule.onNodeWithTag("vocabulary_ambiguous_old_en_bank")
            .assertTextContains("河岸", substring = true)
        composeRule.onNodeWithTag("vocabulary_ambiguous_entry_en_bank_0")
            .assertTextContains("储蓄", substring = true)

        composeRule.onNodeWithTag("vocabulary_sense_patch_en_bank_0_1")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(DICT_TIMEOUT) {
            composeRule.onAllNodes(hasText("匹配 1 个（更新 1，保留 0）", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(DICT_TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().assertIsEnabled()
            }.isSuccess
        }
        composeRule.onNodeWithTag("vocabulary_import_confirm").performScrollTo().performClick()
        waitForTag("vocabulary_applied_summary")
        runBlocking {
            val dao = database.vocabularyDictionaryDao()
            val stored = dao.senses("en", "bank")
            assertEquals("银行", stored[0].meaning)
            assertEquals("储蓄", stored[1].meaning)
            assertEquals("/bæŋk/", stored[0].ipa)
            assertEquals("/bæŋk/", stored[1].ipa)
            assertEquals(2L, database.lexemeDao().dictionaryRevisionFor("en"))
        }
    }

    @Test
    fun lexemeDetailShowsOrderedImportedAlternativesWithSources() {
        runBlocking {
            seedBankSongWithLexeme()
            importDictionary(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "bank,en,noun,银行,/bæŋk/,\n" +
                    "bank,en,noun,河岸,/bæŋk/,\n" +
                    "bank,en,verb,存款,/bæŋk/,\n",
            )
        }
        val lexemeId = runBlocking { database.lexemeDao().findByExternalUuid(BANK_UUID)!!.lexemeId }
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(lexemeId, database.lexemeDao(), null, null, null, userContentRepository) {}
            }
        }
        waitForTag("lexeme_detail_meaning")
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assertTextContains("银行 · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assertTextContains("/bæŋk/ · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_part_of_speech")
            .assertTextContains("noun · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_alternatives")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_alternative_imported_0")
            .assertTextContains("导入词典 · 释义 1：noun · 银行 · IPA：/bæŋk/", substring = true)
        composeRule.onNodeWithTag("lexeme_alternative_imported_1")
            .assertTextContains("导入词典 · 释义 2：noun · 河岸 · IPA：/bæŋk/", substring = true)
        composeRule.onNodeWithTag("lexeme_alternative_imported_2")
            .assertTextContains("导入词典 · 释义 3：verb · 存款 · IPA：/bæŋk/", substring = true)
        composeRule.onNodeWithTag("lexeme_alternative_builtin").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_detail_edit").assertIsDisplayed()
        // The imported data stayed out of built-in columns.
        runBlocking {
            val stored = database.lexemeDao().findByExternalUuid(BANK_UUID)!!
            assertEquals(null, stored.baseMeaning)
            assertEquals(null, stored.ipa)
        }
    }

    @Test
    fun dictionaryOnlyDetailIsReadOnlyAndShowsJapaneseReadingAlternatives() {
        runBlocking {
            importDictionary(
                "headword,language,pos,meaning,ipa,kana\n" +
                    "明日,ja,名詞,明天,,あす\n" +
                    "明日,ja,副詞,将来,,あした\n",
            )
        }
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    language = "ja",
                    normalizedForm = "明日",
                    displayForm = "明日",
                    dao = database.lexemeDao(),
                    onBack = {},
                )
            }
        }
        waitForTag("lexeme_detail_meaning")
        composeRule.onNodeWithTag("lexeme_detail_dictionary_only")
            .assertTextContains("只读", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assertTextContains("明天 · 内置词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assertTextContains("あした · 内置词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_edit").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_detail_correct").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_alternative_imported_0")
            .performScrollTo()
            .assertTextContains("名詞 · 明天 · 读音（假名）：あす", substring = true)
        composeRule.onNodeWithTag("lexeme_alternative_imported_1")
            .assertTextContains("副詞 · 将来 · 读音（假名）：あした", substring = true)
    }

    // --- fixtures -----------------------------------------------------------

    private fun chooseAndMapJapaneseFoldedFile(
        registry: DictRegistry,
        uri: String,
    ) {
        registry.results.addLast(VocabularySelectionResult(uri, DICT_READ_GRANT))
        composeRule.onNodeWithTag("select_vocabulary_file").performScrollTo().performClick()
        waitForTag("vocabulary_file_name")
        mapColumn("headword", 0)
        mapColumn("language", 1)
        mapColumn("pos", 2)
        mapColumn("meaning", 3)
        mapColumn("kana", 4)
        waitForTag("vocabulary_dictionary_plan")
    }

    private suspend fun importDictionary(source: String) {
        val rows = previewVocabularyImport(
            source,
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
            ),
        ).validRows
        val repo = RoomVocabularyDictionaryImportRepository(database)
        val plan = repo.plan(rows)
        assertTrue(repo.apply(plan) is VocabularyDictionaryApplyOutcome.Applied)
    }

    private suspend fun seedBankSongWithLexeme() {
        val text = "I sat by the bank."
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "bank-track-uuid",
                title = "River Bank",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "bank-fingerprint",
                createdAt = DICT_NOW,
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
        val line = database.trackDao().observeLyricLines(trackId).first().single()
        database.lexemeDao().upsertLexemesForVersion(
            trackId,
            line.versionUuid,
            listOf(
                LexemeWrite(
                    lexeme = com.lyricautopsy.app.data.LexemeEntity(
                        externalUuid = BANK_UUID,
                        language = "en",
                        normalizedForm = "bank",
                        displayForm = "bank",
                        partOfSpeech = null,
                        ipa = null,
                        reading = null,
                        baseMeaning = null,
                        meaningSource = null,
                        createdAt = DICT_NOW,
                    ),
                    occurrences = listOf(
                        OccurrenceEntity(
                            lexemeId = 0L,
                            lyricLineId = line.lyricLineId,
                            language = "en",
                            surface = "bank",
                            utf16Start = 13,
                            utf16End = 17,
                            contextualMeaning = null,
                            provenance = null,
                            createdAt = DICT_NOW,
                        ),
                    ),
                ),
            ),
        )
    }



    private suspend fun seedDictionaryViaRepository() {
        val rows = previewVocabularyImport(
            "headword,language,pos,meaning,ipa,kana\n" +
                "linger,en,verb,久久不散,/ˈlɪŋɡə/,\n" +
                "happy,en,adjective,高兴,/ˈhæpi/,\n",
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
            ),
        ).validRows
        val repo = RoomVocabularyDictionaryImportRepository(database)
        val plan = repo.plan(rows)
        assertTrue(repo.apply(plan) is VocabularyDictionaryApplyOutcome.Applied)
    }

    private suspend fun seedSongWithLexeme(): LyricLineEntity {
        val text = "Every memory seems to linger in the dark."
        val trackId = database.trackDao().insertTrack(
            TrackEntity(
                externalUuid = "dict-track-uuid",
                title = "Midnight Static",
                artist = null,
                durationMs = null,
                primaryLanguage = "en",
                sourceFingerprint = "dict-fingerprint",
                createdAt = DICT_NOW,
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
        val line = database.trackDao().observeLyricLines(trackId).first().single()
        database.lexemeDao().upsertLexemesForVersion(
            trackId,
            line.versionUuid,
            listOf(
                LexemeWrite(
                    lexeme = com.lyricautopsy.app.data.LexemeEntity(
                        externalUuid = DICT_UUID,
                        language = "en",
                        normalizedForm = "linger",
                        displayForm = "linger",
                        partOfSpeech = "verb",
                        ipa = null,
                        reading = null,
                        baseMeaning = "逗留",
                        meaningSource = "DICTIONARY",
                        createdAt = DICT_NOW,
                    ),
                    occurrences = listOf(
                        OccurrenceEntity(
                            lexemeId = 0L,
                            lyricLineId = line.lyricLineId,
                            language = "en",
                            surface = "linger",
                            utf16Start = 22,
                            utf16End = 28,
                            contextualMeaning = null,
                            provenance = null,
                            createdAt = DICT_NOW,
                        ),
                    ),
                ),
            ),
        )
        val lexemeId = database.lexemeDao().findByExternalUuid(DICT_UUID)!!.lexemeId
        userContentRepository.setNote(lexemeId, "保留笔记")
        userContentRepository.setFamiliarity(lexemeId, Familiarity.LEARNING)
        database.reviewStateDao().upsertState(
            ReviewStateEntity(
                lexemeId = lexemeId,
                lastRating = "FUZZY",
                lastReviewedAt = DICT_NOW,
                dueAt = 1_900_000_000_000L,
                reviewCount = 3,
                updatedAt = DICT_NOW,
            ),
        )
        return line
    }

    private suspend fun seedEntry(
        language: String,
        normalized: String,
        display: String,
        pos: String?,
        meaning: String?,
        ipa: String?,
    ) {
        val dao = database.vocabularyDictionaryDao()
        dao.insertEntry(VocabularyEntryEntity(language, normalized, display, normalized))
        dao.insertSenses(
            listOf(VocabularySenseEntity(language, normalized, 0, pos, meaning, ipa, null)),
        )
    }

    private fun dictionaryEntryCount(language: String): Int =
        database.openHelper.readableDatabase
            .query("SELECT COUNT(*) FROM vocabulary_entries WHERE language = ?", arrayOf(language))
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getInt(0)
            }

    private companion object {
        const val DICT_NOW = 1_700_000_000_000L
        const val DICT_UUID = "55555555-aaaa-bbbb-cccc-444444444444"
        const val BANK_UUID = "55555555-bbbb-cccc-dddd-444444444444"
    }
}
