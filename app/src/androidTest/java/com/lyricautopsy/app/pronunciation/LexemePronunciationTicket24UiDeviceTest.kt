package com.lyricautopsy.app.pronunciation

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.library.LexemeLookup
import com.lyricautopsy.app.library.LexemeSpeakerControls
import com.lyricautopsy.app.library.lexemePronunciationOwner
import com.lyricautopsy.app.search.SearchRepositoryImpl
import com.lyricautopsy.app.search.SearchScreen
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import java.io.File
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

/** Ticket 24: Compose user journeys for 发音存疑 editor, chooser and search filter. */
@RunWith(AndroidJUnit4::class)
class LexemePronunciationTicket24UiDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var environment: AndroidPronunciationPackEnvironment

    @Before
    fun setUp() {
        val token = System.nanoTime().toString()
        rootDir = File(context.filesDir, "ticket24ui-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket24ui-work-$token").apply { mkdirs() }
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        runCatching { database.close() }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
    }

    private fun flags() = RoomPronunciationFlagRepository(
        database = database,
        pronunciationDao = database.pronunciationPackDao(),
        lexemeDao = database.lexemeDao(),
    )

    private fun prefs() = RoomLexemePronunciationPreferences(
        database = database,
        pronunciationDao = database.pronunciationPackDao(),
        lexemeDao = database.lexemeDao(),
    )

    private fun source() = RoomLexemePronunciationSource(
        database.pronunciationPackDao(),
        environment,
        database.lexemeDao(),
    )

    private suspend fun insertLexeme(
        uuid: String,
        form: String,
        reading: String?,
        meaning: String,
        defaultFlag: Int?,
    ): Long = database.lexemeDao().insertLexeme(
        LexemeEntity(
            externalUuid = uuid,
            language = "ja",
            normalizedForm = form,
            displayForm = form,
            partOfSpeech = "名词",
            ipa = null,
            reading = reading,
            baseMeaning = meaning,
            meaningSource = LexemeProvenance.DICTIONARY.storageKey,
            createdAt = 1_700_000_000_000L,
            recognitionDefault = defaultFlag,
        ),
    )

    private suspend fun seedTwoPackVoices(form: String, reading: String) {
        database.pronunciationPackDao().insertPack(
            PronunciationPackEntity(
                packUuid = "pack-t24",
                language = "ja",
                packageId = "pkg-t24",
                version = "1.0.0",
                displayName = "日语基础包",
                enabled = true,
                priority = 0,
                generation = "gen-t24",
            ),
        )
        val list = listOf("voice-1" to "标准女声", "voice-2" to "慢速男声").mapIndexed { i, (uuid, label) ->
            val relativePath = "packs/ja/gen-t24/$uuid.wav"
            val file = File(rootDir, relativePath).apply { parentFile?.mkdirs() }
            file.writeBytes(PronunciationPackFixtures.wavBytes(durationMs = 700))
            PronunciationRecordingEntity(
                recordingUuid = uuid,
                packUuid = "pack-t24",
                sourceId = uuid,
                normalizedForm = form,
                readingKey = pronunciationReadingKey(reading),
                label = label,
                sourceOrder = i,
                contentSha256 = "sha-$uuid",
                byteSize = file.length(),
                durationMs = 700L,
                relativePath = relativePath,
            )
        }
        database.pronunciationPackDao().insertRecordings(list)
    }

    @Test
    fun detailRowEditorSavesAndCancelsAndUnflagKeepsNoteWithoutTouchingPeer() = runBlocking {
        val aId = insertLexeme("ui-24-a", "生", "なま", "生的", defaultFlag = 1)
        val bId = insertLexeme("ui-24-b", "生", "せい", "学生", defaultFlag = null)
        seedTwoPackVoices("生", "なま")
        seedTwoPackVoicesForSecondVoiceReading()
        val flagRepo = flags()
        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        val pronunciation = DefaultLexemePronunciation(source(), NoOpPlayer())

        composeRule.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.3f),
                ) {
                    LexemeLookup(
                        id = aId,
                        dao = database.lexemeDao(),
                        lyrics = null,
                        media = null,
                        playback = null,
                        userContentRepository = userContent,
                        lexemePronunciation = pronunciation,
                        lexemePronunciationPreferences = prefs(),
                        pronunciationFlagRepository = flagRepo,
                        close = {},
                    )
                }
            }
        }
        fun scrollFlagRowIntoView() {
            composeRule.onNodeWithTag("lexeme_detail_list")
                .performScrollToNode(hasTestTag("lexeme_detail_pronunciation_flag"))
            composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").performScrollTo()
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_detail_pronunciation_flag").fetchSemanticsNodes().isNotEmpty()
        }
        scrollFlagRowIntoView()
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").assert(hasText("发音存疑"))
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").assert(hasText("添加读音备注"))

        // Open from detail row: save flag + romaji note.
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").performClick()
                composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("pronunciation_flag_checkbox").assertIsOff()
            }.isSuccess
        }
        composeRule.onNodeWithTag("pronunciation_flag_subtitle").assertTextEquals("生 · なま")
        composeRule.onNodeWithTag("pronunciation_flag_checkbox").performClick()
        composeRule.onNodeWithTag("pronunciation_flag_checkbox").assertIsOn()
        composeRule.onNodeWithTag("pronunciation_flag_note").performTextInput("nama")
        composeRule.onNodeWithTag("pronunciation_flag_save").performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("pronunciation_flag_dialog").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitUntil(10_000) {
            runBlocking {
                flagRepo.observeFlag(LexemePronunciationOwner(aId, "ja", "生", "なま")).first().flagged
            }
        }
        scrollFlagRowIntoView()
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").assert(hasText("已标记存疑"))
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").assert(hasText("nama"))

        // Cancel after unchecking writes nothing (stored flag stays true).
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").performClick()
        composeRule.waitUntil(10_000) {
            runCatching { composeRule.onNodeWithTag("pronunciation_flag_checkbox").assertIsOn() }.isSuccess
        }
        composeRule.onNodeWithTag("pronunciation_flag_checkbox").performClick()
        composeRule.onNodeWithTag("pronunciation_flag_cancel").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(
            PronunciationFlagState(true, "nama"),
            flagRepo.observeFlag(LexemePronunciationOwner(aId, "ja", "生", "なま")).first(),
        )

        // Uncheck and save clears flag while keeping note visible in detail row.
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").performClick()
        composeRule.waitUntil(10_000) {
            runCatching { composeRule.onNodeWithTag("pronunciation_flag_checkbox").assertIsOn() }.isSuccess
        }
        composeRule.onNodeWithTag("pronunciation_flag_checkbox").performClick()
        composeRule.onNodeWithTag("pronunciation_flag_save").performScrollTo().performClick()
        composeRule.waitForIdle()
        scrollFlagRowIntoView()
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").assert(hasText("发音存疑"))
            }.isSuccess
        }
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").assert(hasText("nama"))

        // Chooser from detail: enabled flag button opens editor for owner A.
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$aId").performScrollTo().performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_flag")
            .assertIsDisplayed().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("pronunciation_flag_dialog").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(10_000) {
            runCatching { assertFlagNoteText("nama") }.isSuccess
        }
        // Save from chooser editor re-flags owner A; reopen chooser shows 查看存疑备注.
        composeRule.onNodeWithTag("pronunciation_flag_checkbox").performClick()
        composeRule.onNodeWithTag("pronunciation_flag_save").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.waitUntil(10_000) {
            runBlocking {
                flagRepo.observeFlag(LexemePronunciationOwner(aId, "ja", "生", "なま")).first().flagged
            }
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$aId").performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("lexeme_pronunciation_choice_flag")
                    .assertTextEquals("查看存疑备注")
            }.isSuccess
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_close").performClick()

        // Peer B is completely untouched: no target row, default state.
        assertNull(database.pronunciationPackDao().targetIdForLexeme(bId))
        assertEquals(
            PronunciationFlagState(false, null),
            flagRepo.observeFlag(LexemePronunciationOwner(bId, "ja", "生", "せい")).first(),
        )
        assertEquals("なま", database.lexemeDao().lexemeById(aId)?.reading)
        assertEquals("せい", database.lexemeDao().lexemeById(bId)?.reading)
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())
    }

    private suspend fun seedTwoPackVoicesForSecondVoiceReading() {
        // Already seeded two voices for 生/なま above; helper kept explicit for clarity.
    }

    @Test
    fun chooserFlagCancelCreatesNoTargetAndStandaloneSpeakerWiresRepository() = runBlocking {
        val aId = insertLexeme("ui-24-choose-a", "残る", "のこる", "留下", defaultFlag = 1)
        seedTwoPackVoices("残る", "のこる")
        val flagRepo = flags()
        val owner = LexemePronunciationOwner(aId, "ja", "残る", "のこる")
        val pronunciation = DefaultLexemePronunciation(source(), NoOpPlayer())
        composeRule.setContent {
            MaterialTheme {
                LexemeSpeakerControls(
                    headword = "残る",
                    owner = owner,
                    tagSuffix = aId,
                    pronunciation = pronunciation,
                    pronunciationPreferences = prefs(),
                    pronunciationFlagRepository = flagRepo,
                )
            }
        }
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("lexeme_pronunciation_choose_$aId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$aId").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_flag")
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_flag").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_flag").performClick()
        composeRule.onNodeWithTag("pronunciation_flag_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("pronunciation_flag_note").performTextInput("draft note")
        composeRule.onNodeWithTag("pronunciation_flag_cancel").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertNull(database.pronunciationPackDao().targetIdForLexeme(aId))
        assertEquals(PronunciationFlagState(), flagRepo.observeFlag(owner).first())

        // Re-open chooser, set flag via checkbox already checked or note-only save.
        composeRule.onNodeWithTag("lexeme_pronunciation_choose_$aId").performClick()
        composeRule.onNodeWithTag("lexeme_pronunciation_choice_flag").performClick()
        composeRule.waitUntil(10_000) {
            runCatching { assertFlagNoteText("") }.isSuccess
        }
        composeRule.onNodeWithTag("pronunciation_flag_checkbox").performClick()
        composeRule.onNodeWithTag("pronunciation_flag_note").performTextInput("nokoru romaji")
        composeRule.onNodeWithTag("pronunciation_flag_save").performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            runBlocking {
                flagRepo.observeFlag(owner).first() == PronunciationFlagState(true, "nokoru romaji")
            }
        }
    }

    @Test
    fun searchFlagFilterEmptyQueryNarrowsClearsAndOpensExactOwnersWithoutEnrollingDict() = runBlocking {
        val aId = insertLexeme("ui-24-s-a", "生", "なま", "生的", defaultFlag = 1)
        val bId = insertLexeme("ui-24-s-b", "生", "せい", "学生", defaultFlag = null)
        // Dictionary-only head with imported vocabulary gloss and no lexeme row.
        database.migrationImportDao().insertVocabularyEntries(
            listOf(VocabularyEntryEntity("ja", "残る", "残る", "残る")),
        )
        database.migrationImportDao().insertVocabularySenses(
            listOf(VocabularySenseEntity("ja", "残る", 0, "动词", "留下，残留", null, "のこる")),
        )
        val flagRepo = flags()
        val ownerA = LexemePronunciationOwner(aId, "ja", "生", "なま")
        val dictOwner = LexemePronunciationOwner(0L, "ja", "残る", "のこる")
        flagRepo.saveFlagAndNote(ownerA, "生", true, "nama 声")
        flagRepo.saveFlagAndNote(dictOwner, "残る", true, "nokoru 音")

        val userContent = UserContentRepositoryImpl(database.userContentDao(), database.lexemeDao())
        composeRule.setContent {
            MaterialTheme {
                var openedLexemeId by remember { mutableStateOf<Long?>(null) }
                var openedDict by remember { mutableStateOf<Triple<String, String, String>?>(null) }
                Box {
                    SearchScreen(
                        repository = SearchRepositoryImpl(database.searchDao()),
                        onOpenResult = { result ->
                            if (result.lexemeId != null) {
                                openedLexemeId = result.lexemeId
                            } else if (result.isDictionaryOnly) {
                                openedDict = Triple(
                                    result.language.orEmpty(),
                                    result.normalizedForm.orEmpty(),
                                    result.displayForm ?: result.title,
                                )
                            }
                        },
                        showHeader = false,
                        pronunciationFlagRepository = flagRepo,
                    )
                    openedLexemeId?.let { id ->
                        LexemeLookup(
                            id = id,
                            dao = database.lexemeDao(),
                            lyrics = null,
                            media = null,
                            playback = null,
                            userContentRepository = userContent,
                            pronunciationFlagRepository = flagRepo,
                            close = { openedLexemeId = null },
                        )
                    }
                    openedDict?.let { (lang, form, display) ->
                        LexemeLookup(
                            language = lang,
                            normalizedForm = form,
                            displayForm = display,
                            dao = database.lexemeDao(),
                            pronunciationFlagRepository = flagRepo,
                            onBack = { openedDict = null },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("search_filter_flagged").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("search_filter_flagged").assertIsSelected()
        val aCardTag = "search_result_lexeme_$aId"
        val bCardTag = "search_result_lexeme_$bId"
        val dictCardTag = "search_result_lexeme_dict_ja_残る"
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(aCardTag).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag(dictCardTag).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(composeRule.onAllNodesWithTag(bCardTag).fetchSemanticsNodes().isEmpty())

        // Narrow by romaji note text; then by meaning; then no-match empty state.
        composeRule.onNodeWithTag("search_query").performTextInput("nama")
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(dictCardTag).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(composeRule.onAllNodesWithTag(aCardTag).fetchSemanticsNodes().isNotEmpty())

        composeRule.onNodeWithTag("search_query").performTextClearance()
        composeRule.onNodeWithTag("search_query").performTextInput("nokoru")
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(aCardTag).fetchSemanticsNodes().isEmpty() &&
                composeRule.onAllNodesWithTag(dictCardTag).fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("search_query").performTextClearance()
        composeRule.onNodeWithTag("search_query").performTextInput("完全不匹配xyz")
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("search_flagged_empty").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_flagged_empty").assertTextEquals("没有匹配的词条")

        // Open dictionary-only row: read-only detail with flag row, no new lexeme row.
        composeRule.onNodeWithTag("search_query").performTextClearance()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(dictCardTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_results")
            .performScrollToNode(hasTestTag("search_open_lexeme_dict_ja_残る"))
        composeRule.onNodeWithTag("search_open_lexeme_dict_ja_残る").performClick()
        composeRule.onNodeWithTag("lexeme_detail_dictionary_only").assertIsDisplayed()
        val lexemesBeforeDetailFlag = database.lexemeDao().lexemes().size
        composeRule.onNodeWithTag("lexeme_detail_list")
            .performScrollToNode(hasTestTag("lexeme_detail_pronunciation_flag"))
        composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").assertIsDisplayed()
        composeRule.onNodeWithTag("lexeme_detail_back").performClick()
        composeRule.waitForIdle()
        assertEquals(lexemesBeforeDetailFlag, database.lexemeDao().lexemes().size)

        // Clear one flag from filtered card editor -> immediate removal, note retained.
        composeRule.onNodeWithTag("search_results")
            .performScrollToNode(hasTestTag("search_result_flag_edit_$aId"))
        composeRule.onNodeWithTag("search_result_flag_edit_$aId").performClick()
        composeRule.waitUntil(10_000) {
            runCatching { assertFlagNoteText("nama 声") }.isSuccess
        }
        composeRule.onNodeWithTag("pronunciation_flag_checkbox").performClick()
        composeRule.onNodeWithTag("pronunciation_flag_save").performScrollTo().performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag(aCardTag).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(composeRule.onAllNodesWithTag(dictCardTag).fetchSemanticsNodes().isNotEmpty())
        assertEquals(PronunciationFlagState(false, "nama 声"), flagRepo.observeFlag(ownerA).first())

        // Note remains available when opening that peer's detail (via 全部词条 + query).
        composeRule.onNodeWithTag("search_filter_all").performClick()
        composeRule.onNodeWithTag("search_query").performTextInput("生")
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("search_open_lexeme_$aId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_results")
            .performScrollToNode(hasTestTag("search_open_lexeme_$aId"))
        composeRule.onNodeWithTag("search_open_lexeme_$aId").performClick()
        composeRule.onNodeWithTag("lexeme_detail_list")
            .performScrollToNode(hasTestTag("lexeme_detail_pronunciation_flag"))
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("lexeme_detail_pronunciation_flag").assert(hasText("nama 声"))
            }.isSuccess
        }
        composeRule.onNodeWithTag("lexeme_detail_back").performClick()

        // Zero flagged entries overall -> 暂时没有存疑词条.
        flagRepo.saveFlagAndNote(dictOwner, "残る", false, "nokoru 音")
        composeRule.onNodeWithTag("search_filter_flagged").performClick()
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onNodeWithTag("search_flagged_empty").assertTextEquals("暂时没有存疑词条")
            }.isSuccess
        }
        assertEquals(2, database.lexemeDao().lexemes().size)
        assertTrue(database.migrationImportDao().recognitionDefaultViolations().isEmpty())
        assertTrue(database.reviewStateDao().states().isEmpty())
    }

    private fun assertFlagNoteText(expected: String) {
        val config = composeRule.onNodeWithTag("pronunciation_flag_note").fetchSemanticsNode().config
        assertEquals(expected, config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty())
    }

    private class NoOpPlayer : LexemePronunciationPlayer {
        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) = Unit
        override fun arm(): Boolean = false
        override fun start(): Boolean = false
        override fun stop() = Unit
    }
}
