package com.lyricautopsy.app.study

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.library.SharedPreferencesStudyMarkerPreferenceStore
import com.lyricautopsy.app.library.StudyMarkedTextsKey
import com.lyricautopsy.app.library.StudyMarkerPreferenceStore
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.usercontent.RoomImportedFieldsLookup
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRepositoryImpl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 15 · Storyboard A · Stories 19, 20, 21, 24, 27, 29, 34.
 *
 * Drives the real Room projection, scope/preference/user-content repositories
 * and the real reader surface with the Storyboard acceptance fixture.
 */
@RunWith(AndroidJUnit4::class)
class StudyReaderMarkersDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var userContentRepository: UserContentRepository
    private lateinit var preferenceRepository: StudyPreferenceRepository
    private lateinit var scopeRepository: LearningScopeRepository
    private lateinit var eligibilityRepository: StudyEligibilityRepository
    private lateinit var playback: RecordingPlayback

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        stateDao = database.trackLyricStateDao()
        userContentRepository = UserContentRepositoryImpl(database.userContentDao(), lexemeDao)
        preferenceRepository = RoomStudyPreferenceRepository(database)
        scopeRepository = RoomLearningScopeRepository(database)
        eligibilityRepository = RoomStudyEligibilityRepository(database)
        playback = RecordingPlayback()
    }

    @After
    fun tearDown() {
        database.close()
        Unit
    }

    @Test
    fun storyboardFixtureMarksOnlyEligibleOccurrencesAndToggleKeepsState() {
        val ids = runBlocking {
            val fixture = database.seedAfterTheRainFixture()
            val song = database.seedReaderSong(fixture)
            fixture to song
        }
        val (lexemeIds, song) = ids
        var opened: com.lyricautopsy.app.library.LexemeLookupTarget? = null
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences(
            "study_marker_test_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        var nonce by mutableIntStateOf(0)
        composeRule.setContent {
            MaterialTheme {
                key(nonce) {
                    val store = remember(nonce) { SharedPreferencesStudyMarkerPreferenceStore(prefs) }
                    TrackDetailScreen(
                        track = TrackDetailIdentity(
                            trackId = song.trackId,
                            title = "After the Rain",
                            trackDurationMs = 30_000L,
                            primaryLanguage = "en",
                        ),
                        lyricLineDataSource = trackDao,
                        onBack = {},
                        playback = playback,
                        lexemeDataSource = lexemeDao,
                        userContentRepository = userContentRepository,
                        onLookup = { opened = it },
                        importedFieldsLookup = RoomImportedFieldsLookup(lexemeDao),
                        scopeRepository = scopeRepository,
                        studyEligibilityRepository = eligibilityRepository,
                        studyMarkerPreferencesStore = store,
                        activeVersionUuid = song.versionA,
                        now = { SCOPE_FIXED_NOW },
                    )
                }
            }
        }

        // Reader controls: 词条 · 8 and the fixture summary 8 / 4 / 3.
        awaitTextInTag("mode_lexemes", "词条 · 8")
        awaitTextInTag("study_scope_summary", "本曲 8 词")
        awaitTextInTag("study_scope_summary", "范围内 4 · 可标记 3")
        scrollTo("study_marker_toggle")
        composeRule.onNodeWithTag("study_marker_toggle").assertIsOn()

        // Opening line: only Happy is eligible (quiet is mastered, rain out of scope).
        scrollTo("current_lyric_text")
        awaitMarked("current_lyric_text", listOf("Happy"))
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Happy in the quiet rain")
        // Full list line 1 shows the same single marker; translation has none.
        scrollTo("lyric_line_text_1")
        awaitMarked("lyric_line_text_1", listOf("Happy"))
        scrollTo("lyric_line_translation_1")
        composeRule.onNodeWithTag("lyric_line_translation_1").assertTextEquals("雨中静享欢乐")
        composeRule.onAllNodesWithTag("lyric_line_translation_1", useUnmergedTree = true)
            .fetchSemanticsNodes().forEach { node ->
                assertTrue(node.config.getOrNull(StudyMarkedTextsKey).isNullOrEmpty())
            }

        // Repeated occurrences on one line are each marked; out-of-scope light is not.
        scrollTo("lyric_line_text_2")
        awaitMarked("lyric_line_text_2", listOf("Harbor", "fade", "harbor"))

        // Tap a full-list row to select it; the current card follows with repeats marked.
        scrollTo("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()
        scrollTo("current_lyric_text")
        awaitMarked("current_lyric_text", listOf("Harbor", "fade", "harbor"))
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Harbor fade harbor light")

        // Go back to line 1 and tap Happy inside the current card: lookup opens,
        // and neither lookup nor selection starts audio.
        scrollTo("lyric_line_1")
        composeRule.onNodeWithTag("lyric_line_1").performClick()
        composeRule.waitForIdle()
        scrollTo("current_lyric_text")
        awaitMarked("current_lyric_text", listOf("Happy"))
        playback.reset()
        composeRule.onNodeWithTag("current_lyric_text").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(10f, centerY))
        }
        composeRule.runOnIdle {
            assertEquals(lexemeIds.happy, opened?.lexemeId)
        }
        assertEquals(0, playback.audioStarts)

        // Turning 学习标记 off only stops drawing underlines.
        scrollTo("study_marker_toggle")
        composeRule.onNodeWithTag("study_marker_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("study_marker_toggle").assertIsOff()
        scrollTo("current_lyric_text")
        awaitMarked("current_lyric_text", emptyList())
        scrollTo("lyric_line_text_1")
        awaitMarked("lyric_line_text_1", emptyList())
        scrollTo("lyric_line_text_2")
        awaitMarked("lyric_line_text_2", emptyList())
        // Selection, translation, counts and playback are unchanged.
        scrollTo("lyric_line_1")
        composeRule.onNodeWithTag("lyric_line_1").assertIsSelected()
        scrollTo("lyric_line_translation_1")
        composeRule.onNodeWithTag("lyric_line_translation_1").assertTextEquals("雨中静享欢乐")
        scrollTo("study_scope_summary")
        awaitTextInTag("study_scope_summary", "本曲 8 词 · 范围内 4 · 可标记 3")
        awaitTextInTag("mode_lexemes", "词条 · 8")
        assertEquals(0, playback.audioStarts)
        // Lookup still works with markers off.
        scrollTo("current_lyric_text")
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Happy in the quiet rain")
        composeRule.onNodeWithTag("current_lyric_text").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(10f, centerY))
        }
        composeRule.runOnIdle {
            assertEquals(lexemeIds.happy, opened?.lexemeId)
        }

        // Recreate the screen with a fresh store over the same preferences:
        // the off choice survives a restart.
        nonce += 1
        composeRule.waitForIdle()
        scrollTo("study_marker_toggle")
        composeRule.onNodeWithTag("study_marker_toggle").assertIsOff()
        scrollTo("current_lyric_text")
        awaitMarked("current_lyric_text", emptyList())
        awaitTextInTag("study_scope_summary", "范围内 4 · 可标记 3")
    }

    @Test
    fun lexemeTabShowsDeduplicatedMeaningStatusAndLiveExceptions() {
        val fixture = runBlocking {
            val ids = database.seedAfterTheRainFixture()
            // Built-in meaning for happy and an imported fallback for fade.
            database.openHelper.writableDatabase.execSQL(
                "UPDATE lexemes SET baseMeaning = ? WHERE id = ?",
                arrayOf("快乐", ids.happy),
            )
            database.vocabularyDictionaryDao().insertEntry(
                VocabularyEntryEntity("en", "fade", "fade", "fade"),
            )
            database.vocabularyDictionaryDao().insertSenses(
                listOf(VocabularySenseEntity("en", "fade", 0, null, "褪色", null, null)),
            )
            runBlocking { userContentRepository.setOverride(ids.happy, UserOverrideField.MEANING, "高兴的") }
            ids to database.seedReaderSong(ids)
        }
        val (ids, song) = fixture
        renderReader(song)

        awaitTextInTag("study_scope_summary", "本曲 8 词 · 范围内 4 · 可标记 3")
        scrollTo("mode_lexemes")
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitForIdle()
        awaitTag("lexeme_browser")
        composeRule.onNodeWithTag("lexeme_browser_summary")
            .assert(hasText("可见 7 / 共 8 个词条", substring = true))

        // Eight distinct lexemes deduplicated; hidden rain keeps the separate rule.
        scrollToCard(ids.happy)
        composeRule.onNodeWithTag("lexeme_card_meaning_${ids.happy}", useUnmergedTree = true)
            .assertTextEquals("释义：高兴的（我的纠正）")
        composeRule.onNodeWithTag("lexeme_study_status_${ids.happy}", useUnmergedTree = true)
            .assertTextEquals("学习状态：范围内")
        scrollToCard(ids.fade)
        composeRule.onNodeWithTag("lexeme_card_meaning_${ids.fade}", useUnmergedTree = true)
            .assertTextEquals("释义：褪色（导入词典）")
        composeRule.onNodeWithTag("lexeme_study_status_${ids.fade}", useUnmergedTree = true)
            .assertTextEquals("学习状态：范围内")
        scrollToCard(ids.quiet)
        composeRule.onNodeWithTag("lexeme_study_status_${ids.quiet}", useUnmergedTree = true)
            .assertTextEquals("学习状态：已掌握")
        scrollToCard(ids.harbor)
        composeRule.onNodeWithTag("lexeme_study_status_${ids.harbor}", useUnmergedTree = true)
            .assertTextEquals("学习状态：范围内")
        scrollToCard(ids.silver)
        composeRule.onNodeWithTag("lexeme_study_status_${ids.silver}", useUnmergedTree = true)
            .assertTextEquals("学习状态：范围外")
        composeRule.onNodeWithTag("lexeme_card_${ids.rain}").assertDoesNotExist()

        // Clear the meaning correction: effective meaning falls back immediately.
        runBlocking { userContentRepository.setOverride(ids.happy, UserOverrideField.MEANING, null) }
        composeRule.waitUntil(TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("lexeme_card_meaning_${ids.happy}", useUnmergedTree = true)
                    .assertTextEquals("释义：快乐")
            }.isSuccess
        }

        // Force hidden rain: status updates, the summary updates, and it stays
        // hidden in the Lexeme list until 显示已隐藏 (the separate hidden rule).
        runBlocking { preferenceRepository.setPreference(ids.rain, StudyPreference.FORCE) }
        awaitTextInTag("study_scope_summary", "范围内 5 · 可标记 4")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("hidden_lexeme_count")
            .assert(hasText("显示已隐藏（1）", substring = true))
        composeRule.onNodeWithTag("lexeme_card_${ids.rain}").assertDoesNotExist()
        composeRule.onNodeWithTag("show_hidden_lexemes").performClick()
        composeRule.waitForIdle()
        scrollToCard(ids.rain)
        composeRule.onNodeWithTag("lexeme_study_status_${ids.rain}", useUnmergedTree = true)
            .assertTextEquals("学习状态：强制学习")
        composeRule.onNodeWithTag("lexeme_hidden_marker", useUnmergedTree = true).assertExists()

        // Markers update immediately in the lyrics: hidden rain is still marked;
        // ignoring happy removes its marker and updates the card status.
        composeRule.onNodeWithTag("mode_lyrics").performClick()
        composeRule.waitForIdle()
        scrollTo("lyric_line_text_1")
        awaitMarked("lyric_line_text_1", listOf("Happy", "rain"))

        runBlocking { preferenceRepository.setPreference(ids.happy, StudyPreference.IGNORE) }
        awaitMarked("lyric_line_text_1", listOf("rain"))
        scrollTo("mode_lexemes")
        awaitTextInTag("mode_lexemes", "词条 · 8")
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitForIdle()
        scrollToCard(ids.happy)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_study_status_${ids.happy}", useUnmergedTree = true)
            .assertTextEquals("学习状态：忽略")

        // Marking fade mastered removes its marker and updates its card status.
        runBlocking { userContentRepository.setFamiliarity(ids.fade, Familiarity.KNOWN) }
        scrollToCard(ids.fade)
        composeRule.waitUntil(TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("lexeme_study_status_${ids.fade}", useUnmergedTree = true)
                    .assertTextEquals("学习状态：已掌握")
            }.isSuccess
        }
        composeRule.onNodeWithTag("mode_lyrics").performClick()
        composeRule.waitForIdle()
        scrollTo("lyric_line_text_2")
        awaitMarked("lyric_line_text_2", listOf("Harbor", "harbor"))
        scrollTo("study_scope_summary")
        awaitTextInTag("study_scope_summary", "范围内 4 · 可标记 2")
    }

    @Test
    fun zeroScopeExplainsReasonOpensScopeAndMultipleGroupsUpdateImmediately() {
        val fixture = runBlocking {
            val ids = database.seedAfterTheRainFixture()
            ids to database.seedReaderSong(ids)
        }
        val (ids, song) = fixture
        renderReader(song)
        awaitTextInTag("study_scope_summary", "本曲 8 词 · 范围内 4 · 可标记 3")

        // Persist an explicitly empty English selection.
        runBlocking {
            val proposal = scopeRepository.preview("en", ScopeMode.SELECTED, emptySet())
            assertEquals(0, proposal.proposedTotal)
            assertTrue(scopeRepository.apply(proposal) is ScopeApplyOutcome.Applied)
        }
        awaitTextInTag("study_scope_summary", "范围内 0 · 可标记 0")
        scrollTo("study_scope_zero_reason")
        composeRule.onNodeWithTag("study_scope_zero_reason")
            .assert(hasText("未选择分组或已忽略", substring = true))
            .assertIsDisplayed()
        // Lyrics, selection and lookup are still present (never hidden by zero).
        scrollTo("current_lyric_text")
        composeRule.onNodeWithTag("current_lyric_text").assertTextEquals("Happy in the quiet rain")
        awaitMarked("current_lyric_text", emptyList())
        scrollTo("lyric_line_2")
        composeRule.onNodeWithTag("lyric_line_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_2").assertIsSelected()

        // Adjustment action and summary both open the existing scope editor.
        scrollTo("study_scope_adjust")
        composeRule.onNodeWithTag("study_scope_adjust").performClick()
        awaitTag("scope_title")
        composeRule.onNodeWithTag("scope_cancel").performClick()
        waitForNoTag("scope_title")
        scrollTo("study_scope_summary")
        composeRule.onNodeWithTag("study_scope_summary").performClick()
        awaitTag("scope_title")
        composeRule.onNodeWithTag("scope_cancel").performClick()
        waitForNoTag("scope_title")

        // Select IELTS + CET-4 (multiple groups): 7 in scope, 6 marked.
        runBlocking {
            val proposal = scopeRepository.preview("en", ScopeMode.SELECTED, setOf("ielts", "cet-4"))
            assertEquals(7, proposal.proposedTotal)
            assertTrue(scopeRepository.apply(proposal) is ScopeApplyOutcome.Applied)
        }
        awaitTextInTag("study_scope_summary", "本曲 8 词 · 范围内 7 · 可标记 6")
        scrollTo("lyric_line_1")
        composeRule.onNodeWithTag("lyric_line_1").performClick()
        composeRule.waitForIdle()
        scrollTo("current_lyric_text")
        // rain is hidden from the default Lexeme list but still marked in lyrics.
        awaitMarked("current_lyric_text", listOf("Happy", "rain"))
        scrollTo("lyric_line_text_2")
        awaitMarked("lyric_line_text_2", listOf("Harbor", "fade", "harbor", "light"))
    }

    @Test
    fun switchingActiveVersionUpdatesMarkersAndCountsImmediately() {
        val fixture = runBlocking {
            val ids = database.seedAfterTheRainFixture()
            val song = database.seedReaderSong(ids, withSecondVersion = true)
            ids to song
        }
        val (ids, song) = fixture
        renderReader(song)
        awaitTextInTag("study_scope_summary", "本曲 8 词 · 范围内 4 · 可标记 3")
        scrollTo("current_lyric_text")
        awaitMarked("current_lyric_text", listOf("Happy"))

        // Version B has only Harbor, fade and light.
        composeRule.runOnIdle {
            runBlocking {
                assertEquals(
                    1,
                    stateDao.activate(
                        song.trackId,
                        song.versionA,
                        requireNotNull(song.versionB),
                    ),
                )
            }
        }
        composeRule.waitUntil(TIMEOUT) {
            runCatching {
                composeRule.onNodeWithTag("current_lyric_text", useUnmergedTree = true)
                    .assertTextEquals("Harbor fade light")
            }.isSuccess
        }
        awaitMarked("current_lyric_text", listOf("Harbor", "fade"))
        awaitTextInTag("study_scope_summary", "本曲 3 词 · 范围内 2 · 可标记 2")
        awaitTextInTag("mode_lexemes", "词条 · 3")
    }

    @Test
    fun mixedLanguageSongCountsByLanguageAndHeadwordAcrossLines() {
        val fixture = runBlocking {
            val ids = database.seedAfterTheRainFixture()
            val jaHappy = lexemeDao.insertLexeme(
                LexemeEntity(
                    externalUuid = "fixture-ja-happy-${System.nanoTime()}",
                    language = "ja",
                    normalizedForm = "happy",
                    displayForm = "happy",
                    partOfSpeech = null,
                    ipa = null,
                    reading = null,
                    baseMeaning = null,
                    meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = SCOPE_FIXED_NOW,
                ),
            )
            val song = database.seedReaderSong(
                ids = ids,
                extraLines = listOf(
                    LineSpec(
                        text = "夜の空に心が残る",
                        language = "ja",
                        translation = "夜空中残留着心",
                        occurrences = listOf(
                            ids.yoru to "夜",
                            ids.sora to "空",
                            ids.kokoro to "心",
                        ),
                    ),
                    LineSpec(
                        text = "夜は happy な空",
                        language = "ja",
                        translation = "夜晚是快乐的天空",
                        occurrences = listOf(
                            ids.yoru to "夜",
                            jaHappy to "happy",
                            ids.sora to "空",
                        ),
                    ),
                ),
            )
            Triple(ids, song, jaHappy)
        }
        val (ids, song, jaHappy) = fixture
        renderReader(song, primaryLanguage = "ja")

        // 8 English + 3 Japanese learning records + 1 ja head sharing spelling with en happy.
        awaitTextInTag("study_scope_summary", "本曲 12 词 · 范围内 7 · 可标记 6")
        scrollTo("lyric_line_text_7")
        awaitMarked("lyric_line_text_7", listOf("夜", "空", "心"))
        scrollTo("lyric_line_text_8")
        // ja "happy" is out of scope, so only the N5 words on this line are marked.
        awaitMarked("lyric_line_text_8", listOf("夜", "空"))
        scrollTo("lyric_line_1")
        composeRule.onNodeWithTag("lyric_line_1").performClick()
        composeRule.waitForIdle()
        scrollTo("current_lyric_text")
        awaitMarked("current_lyric_text", listOf("Happy"))

        scrollTo("mode_lexemes")
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitForIdle()
        awaitTag("lexeme_browser")
        // Same Headword spelling in two languages stays two separate cards.
        scrollToCard(ids.happy)
        composeRule.onNodeWithTag("lexeme_study_status_${ids.happy}", useUnmergedTree = true)
            .assertTextEquals("学习状态：范围内")
        scrollToCard(jaHappy)
        composeRule.onNodeWithTag("lexeme_study_status_$jaHappy", useUnmergedTree = true)
            .assertTextEquals("学习状态：范围外")
        scrollToCard(ids.yoru)
        composeRule.onNodeWithTag("lexeme_study_status_${ids.yoru}", useUnmergedTree = true)
            .assertTextEquals("学习状态：范围内")
    }

    private fun renderReader(
        song: ReaderSong,
        primaryLanguage: String = "en",
    ) {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = song.trackId,
                        title = "After the Rain",
                        trackDurationMs = 30_000L,
                        primaryLanguage = primaryLanguage,
                    ),
                    lyricLineDataSource = trackDao,
                    onBack = {},
                    playback = playback,
                    lexemeDataSource = lexemeDao,
                    userContentRepository = userContentRepository,
                    onLookup = {},
                    importedFieldsLookup = RoomImportedFieldsLookup(lexemeDao),
                    scopeRepository = scopeRepository,
                    studyEligibilityRepository = eligibilityRepository,
                    studyMarkerPreferencesStore = memoryMarkerStore,
                    activeVersionUuid = song.versionA,
                    now = { SCOPE_FIXED_NOW },
                )
            }
        }
    }

    private val memoryMarkerStore: StudyMarkerPreferenceStore =
        SharedPreferencesStudyMarkerPreferenceStore(
            InstrumentationRegistry.getInstrumentation().targetContext
                .getSharedPreferences("study_marker_mem_${System.nanoTime()}", Context.MODE_PRIVATE),
        )

    private fun scrollTo(tag: String) {
        if (tag == "current_lyric_text" || tag == "current_lyric_line") {
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
            return
        }
        if (composeRule.onAllNodesWithTag("lyric_study_body").fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("lyric_study_body").performScrollToNode(hasTestTag(tag))
        }
        composeRule.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun scrollToCard(lexemeId: Long) {
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_$lexemeId"))
    }

    private fun awaitTag(tag: String, timeoutMillis: Long = TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForNoTag(tag: String, timeoutMillis: Long = TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        }
    }

    private fun awaitTextInTag(tag: String, text: String, timeoutMillis: Long = TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().any { node ->
                node.config.getOrNull(SemanticsProperties.Text)
                    ?.any { it.text.contains(text) } == true
            }
        }
    }

    private fun awaitMarked(tag: String, expected: List<String>, timeoutMillis: Long = TIMEOUT) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(StudyMarkedTextsKey) == expected
                }
        }
    }

    private data class LineSpec(
        val text: String,
        val language: String = "en",
        val translation: String? = null,
        val occurrences: List<Pair<Long, String>>,
    )

    private data class ReaderSong(
        val trackId: Long,
        val versionA: String,
        val versionB: String? = null,
        val versionBLineId: Long? = null,
    )

    private suspend fun LyricAutopsyDatabase.seedReaderSong(
        ids: AfterTheRainIds,
        withSecondVersion: Boolean = false,
        extraLines: List<LineSpec> = emptyList(),
    ): ReaderSong {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "reader-song-$stamp",
                title = "After the Rain",
                artist = "Fixture",
                durationMs = 30_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "reader-song-fp-$stamp",
                createdAt = SCOPE_FIXED_NOW,
            ),
        )
        val versionA = requireNotNull(trackDao.activeVersionUuidFor(trackId))
        val baseSpecs = listOf(
            LineSpec(
                text = "Happy in the quiet rain",
                translation = "雨中静享欢乐",
                occurrences = listOf(
                    ids.happy to "Happy",
                    ids.quiet to "quiet",
                    ids.rain to "rain",
                ),
            ),
            LineSpec(
                text = "Harbor fade harbor light",
                translation = "停泊与淡去",
                occurrences = listOf(
                    ids.harbor to "Harbor",
                    ids.fade to "fade",
                    ids.harbor to "harbor",
                    ids.light to "light",
                ),
            ),
            LineSpec(
                text = "Happy dream of silver",
                occurrences = listOf(
                    ids.happy to "Happy",
                    ids.dream to "dream",
                    ids.silver to "silver",
                ),
            ),
            LineSpec(
                text = "Dream a light rain",
                occurrences = listOf(
                    ids.dream to "Dream",
                    ids.light to "light",
                    ids.rain to "rain",
                ),
            ),
            LineSpec(
                text = "Quiet harbor at night",
                occurrences = listOf(
                    ids.quiet to "Quiet",
                    ids.harbor to "harbor",
                ),
            ),
            LineSpec(
                text = "Rain and fade away",
                occurrences = listOf(
                    ids.rain to "Rain",
                    ids.fade to "fade",
                ),
            ),
        )
        insertSpecLines(trackId, versionA, baseSpecs + extraLines)
        var versionB: String? = null
        var versionBLineId: Long? = null
        if (withSecondVersion) {
            val created = lyricVersionDao().createVersion(
                trackId = trackId,
                displayName = "Version B",
                fileName = "b.lrc",
                primaryLanguage = "en",
                isMixedLanguage = false,
                createdAt = 2_000L,
            ).versionUuid
            versionB = created
            insertSpecLines(
                trackId,
                created,
                listOf(
                    LineSpec(
                        text = "Harbor fade light",
                        occurrences = listOf(
                            ids.harbor to "Harbor",
                            ids.fade to "fade",
                            ids.light to "light",
                        ),
                    ),
                ),
            )
            versionBLineId = lexemeDao.lyricLinesForVersion(trackId, created).single().lyricLineId
        }
        return ReaderSong(
            trackId = trackId,
            versionA = versionA,
            versionB = versionB,
            versionBLineId = versionBLineId,
        )
    }

    private suspend fun insertSpecLines(
        trackId: Long,
        versionUuid: String,
        specs: List<LineSpec>,
    ) {
        val lines = specs.mapIndexed { index, spec ->
            val order = index + 1
            val start = (order - 1) * 3_000L
            LyricLineEntity(
                trackId = trackId,
                versionUuid = versionUuid,
                lineOrder = order,
                rawStartTimeMs = start,
                rawEndTimeMs = null,
                rawLineNumber = order,
                rawText = "[00:${"%02d".format((order - 1) * 3)}.00]${spec.text}",
                startTimeMs = start,
                endTimeMs = start + 2_500L,
                timingSource = LyricTimingSource.DERIVED.storageKey,
                normalizedText = spec.text,
                language = spec.language,
                inlineTimingMs = null,
                validityState = LyricLineValidityState.VALID.storageKey,
                translationText = spec.translation,
                translationRow = null,
            )
        }
        trackDao.insertLyricLinesForVersion(trackId, versionUuid, lines)
        val stored = lexemeDao.lyricLinesForVersion(trackId, versionUuid).associateBy { it.lineOrder }
        val occurrences = mutableListOf<OccurrenceEntity>()
        specs.forEachIndexed { index, spec ->
            val line = requireNotNull(stored[index + 1])
            var cursor = 0
            for ((lexemeId, surface) in spec.occurrences) {
                val start = spec.text.indexOf(surface, cursor)
                check(start >= 0) { "Surface $surface not found in ${spec.text} from $cursor" }
                occurrences += OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = line.lyricLineId,
                    language = spec.language,
                    surface = surface,
                    utf16Start = start,
                    utf16End = start + surface.length,
                    contextualMeaning = null,
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                    createdAt = SCOPE_FIXED_NOW,
                )
                cursor = start + surface.length
            }
        }
        lexemeDao.insertOccurrences(occurrences)
    }

    private class RecordingPlayback : PlaybackController {
        override val state: StateFlow<PlaybackState> = MutableStateFlow(PlaybackState.Idle)
        var audioStarts = 0
            private set

        fun reset() {
            audioStarts = 0
        }

        override fun playTrack(trackId: Long, uri: String) {
            audioStarts += 1
        }

        override fun pauseMain() = Unit

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            audioStarts += 1
        }

        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun stopPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }

    private companion object {
        const val TIMEOUT = 30_000L
    }
}
