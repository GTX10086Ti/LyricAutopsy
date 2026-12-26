package com.lyricautopsy.app.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LexemeWrite
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricVersionDao
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackLyricStateDao
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularyGroupEntity
import com.lyricautopsy.app.data.VocabularyMembershipEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.library.LexemeLookup
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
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

/** Cold-start on the full-suite device run can exceed 5s before first content. */
private const val COMPOSE_COLD_START_TIMEOUT_MS = 30_000L

/**
 * Ticket 12 through real Room, the real search repository and the existing
 * Compose surfaces: imported dictionary prefixes merge by K with encountered
 * Lexemes, active lyric context ranks first with distinct Song counts, version
 * switches refresh without losing the learning record, and dictionary-only
 * detail is read-only and creates nothing.
 */
@RunWith(AndroidJUnit4::class)
class SearchVocabularyContextTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase
    private lateinit var searchDao: SearchDao
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var stateDao: TrackLyricStateDao
    private lateinit var versionDao: LyricVersionDao

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        searchDao = database.searchDao()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        stateDao = database.trackLyricStateDao()
        versionDao = database.lyricVersionDao()
    }

    @After
    fun closeDatabase() {
        database.close()
    }

    @Test
    fun fixtureSearchRanksContextualVocabularyFirstAndCombinesByHeadword() = runBlocking {
        val song = seedTwoVersionSong(
            prefix = "fixture",
            linesA = listOf("Happy days and harbor lights", "A quiet fade"),
            linesB = listOf("Nothing here"),
        )
        val lines = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA)
        val happyId = encounter(
            trackId = song.trackId,
            versionUuid = song.versionA,
            form = "happy",
            meaning = "快乐",
            lineId = lines[0].lyricLineId,
            surface = "Happy",
            start = 0,
        )
        val harborId = encounter(
            trackId = song.trackId,
            versionUuid = song.versionA,
            form = "harbor",
            meaning = "港湾",
            lineId = lines[0].lyricLineId,
            surface = "harbor",
            start = 16,
        )
        seedWord("en", "happy", meaning = "快乐的")
        seedWord("en", "harbor", meaning = "海港")
        seedWord("en", "half", meaning = "一半")
        seedWord("en", "habit", meaning = "习惯")
        seedWord("en", "haven", meaning = "避风港")

        val results = SearchRepositoryImpl(searchDao).search("ha").first()
        val vocabulary = results.filter { it.kind == SearchResultKind.LEXEME }

        assertEquals(
            listOf("happy", "harbor", "half", "habit", "haven"),
            vocabulary.map { it.normalizedForm },
        )
        assertEquals(1, vocabulary.count { it.normalizedForm == "happy" })
        val happy = vocabulary.single { it.normalizedForm == "happy" }
        assertEquals(happyId, happy.lexemeId)
        assertEquals(song.trackId, happy.trackId)
        assertEquals(1, happy.songCount)
        val harbor = vocabulary.single { it.normalizedForm == "harbor" }
        assertEquals(harborId, harbor.lexemeId)
        assertEquals(1, harbor.songCount)
        listOf("half", "habit", "haven").forEach { form ->
            val hit = vocabulary.single { it.normalizedForm == form }
            assertNull("$form must stay dictionary-only", hit.lexemeId)
            assertEquals(0L, hit.trackId)
            assertEquals(0, hit.songCount)
            assertTrue(hit.isDictionaryOnly)
        }
        // The merged happy result keeps the effective built-in meaning.
        assertEquals("Happy · 快乐", happy.detail)
    }

    @Test
    fun distinctSongCountAndActiveVersionSwitchRefreshTheSameHead() = runBlocking {
        val first = seedTwoVersionSong("count-a", listOf("Every habit"), listOf("No habit"))
        val second = seedTwoVersionSong("count-b", listOf("A habit here"), listOf("Nothing"))
        val firstLine = lexemeDao.lyricLinesForVersion(first.trackId, first.versionA).first()
        val secondLine = lexemeDao.lyricLinesForVersion(second.trackId, second.versionA).first()
        val habitId = encounter(
            first.trackId, first.versionA, "habit", "习惯",
            firstLine.lyricLineId, "habit", 6,
        )
        encounter(
            second.trackId, second.versionA, "habit", "习惯",
            secondLine.lyricLineId, "habit", 2,
        )
        // A repeated occurrence in the same Song never increases the Song count.
        lexemeDao.insertOccurrences(
            listOf(occurrence(habitId, firstLine.lyricLineId, "habit", 6)),
        )
        seedWord("en", "habit", meaning = "习惯")

        val repository = SearchRepositoryImpl(searchDao)
        val both = repository.search("habit").first().single { it.kind == SearchResultKind.LEXEME }
        assertEquals(2, both.songCount)
        assertEquals(2, both.activeSongCount)

        stateDao.activate(second.trackId, second.versionA, second.versionB)
        val oneLeft = repository.search("habit").first().single { it.kind == SearchResultKind.LEXEME }
        assertEquals(1, oneLeft.songCount)

        stateDao.activate(first.trackId, first.versionA, first.versionB)
        val noneLeft = repository.search("habit").first().single { it.kind == SearchResultKind.LEXEME }
        assertEquals(0, noneLeft.songCount)
        assertEquals(0L, noneLeft.trackId)
        assertEquals(habitId, noneLeft.lexemeId)
        assertTrue(!noneLeft.isDictionaryOnly)
        assertTrue(lexemeDao.findLexeme("en", "habit") != null)
    }

    @Test
    fun encounteringAWordAddsContextAndSwitchingBackWithoutItKeepsTheRecord() = runBlocking {
        seedWord("en", "habit", meaning = "习惯")
        val repository = SearchRepositoryImpl(searchDao)
        val before = repository.search("ha").first()
            .single { it.normalizedForm == "habit" }
        assertNull(before.lexemeId)
        assertTrue(before.isDictionaryOnly)
        assertEquals(0, before.songCount)

        val song = seedTwoVersionSong("habit", listOf("A daily habit"), listOf("No such word"))
        val line = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA).first()
        val habitId = encounter(
            song.trackId, song.versionA, "habit", "习惯",
            line.lyricLineId, "habit", 8,
        )
        val contextual = repository.search("ha").first()
            .single { it.normalizedForm == "habit" }
        assertEquals(habitId, contextual.lexemeId)
        assertEquals(1, contextual.songCount)
        assertEquals(song.trackId, contextual.trackId)
        assertTrue(!contextual.isDictionaryOnly)

        stateDao.activate(song.trackId, song.versionA, song.versionB)
        val quiet = repository.search("ha").first()
            .single { it.normalizedForm == "habit" }
        assertEquals(habitId, quiet.lexemeId)
        assertEquals(0, quiet.songCount)
        assertEquals(0L, quiet.trackId)
        assertTrue(!quiet.isDictionaryOnly)
        // The learning record remains; the result is not read-only.
        assertEquals("habit", lexemeDao.findLexeme("en", "habit")?.normalizedForm)
    }

    @Test
    fun largePrefixMatchKeepsALaterContextualHitAheadOfDictionaryOnlyRows() = runBlocking {
        val song = seedTwoVersionSong("large", listOf("Hazel eyes"), listOf("Nothing"))
        val line = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA).first()
        encounter(song.trackId, song.versionA, "hazel", "淡褐色", line.lyricLineId, "Hazel", 0)
        database.withTransaction {
            for (index in 0 until 120) {
                val form = "ha%03d".format(index)
                val dao = database.vocabularyDictionaryDao()
                dao.insertEntry(
                    VocabularyEntryEntity(
                        language = "en",
                        normalizedForm = form,
                        displayForm = form,
                        searchKey = vocabularySearchKey("en", form),
                    ),
                )
                dao.insertSenses(
                    listOf(
                        VocabularySenseEntity(
                            language = "en",
                            normalizedForm = form,
                            senseOrder = 0,
                            partOfSpeech = "noun",
                            meaning = "词义 $index",
                            ipa = null,
                            reading = null,
                        ),
                    ),
                )
            }
        }

        val vocabulary = SearchRepositoryImpl(searchDao).search("ha").first()
            .filter { it.kind == SearchResultKind.LEXEME }
        assertEquals("hazel", vocabulary.first().normalizedForm)
        assertEquals(1, vocabulary.first().songCount)
        assertEquals(121, vocabulary.size)
        assertEquals(120, vocabulary.count { it.isDictionaryOnly })
        val firstDictionaryOnly = vocabulary.indexOfFirst { it.isDictionaryOnly }
        val lastContextual = vocabulary.indexOfLast { it.hasActiveLyricContext }
        assertTrue(lastContextual in 0 until firstDictionaryOnly)
        assertTrue(
            vocabulary.filter { it.isDictionaryOnly }.all { it.songCount == 0 && it.lexemeId == null },
        )
    }

    @Test
    fun japanesePrefixReadingAndKatakanaFoldFindImportedHeadsAndKeepLanguagesSeparate() = runBlocking {
        seedWord("ja", "明日", display = "明日", pos = "名詞", meaning = "明天", reading = "あす")
        seedWord("en", "bank", meaning = "银行")
        seedWord("ja", "bank", meaning = "別言語")
        val repository = SearchRepositoryImpl(searchDao)

        listOf("明", "あ", "ア").forEach { query ->
            val hit = repository.search(query).first()
                .single { it.kind == SearchResultKind.LEXEME && it.language == "ja" }
            assertEquals("明日", hit.normalizedForm)
            assertEquals("明天", hit.detail)
            assertTrue(hit.isDictionaryOnly)
        }
        val banks = repository.search("ba").first()
            .filter { it.kind == SearchResultKind.LEXEME }
        assertEquals(setOf("en", "ja"), banks.map { it.language }.toSet())
        assertEquals(2, banks.map { it.cardId }.toSet().size)
    }

    @Test
    fun dictionaryOnlyDetailShowsFieldsGroupsAndNoStudyControlsOrWrites() = runBlocking {
        seedWord(
            "en",
            "habit",
            display = "habit",
            pos = "noun",
            meaning = "习惯",
            ipa = "/ˈhæbɪt/",
        )
        database.vocabularyDao().insertGroup(
            VocabularyGroupEntity("en", "ielts", "IELTS", selected = false),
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
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_detail_meaning").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_detail_headword").assertTextEquals("habit")
        composeRule.onNodeWithTag("lexeme_detail_groups").assertTextContains("IELTS", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_song_count").assertTextEquals("无歌曲")
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assertTextContains("习惯 · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_pronunciation")
            .assertTextContains("/ˈhæbɪt/ · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_dictionary_only")
            .assertTextContains("只读", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_edit").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_detail_correct").assertDoesNotExist()
        composeRule.onAllNodesWithText("学习偏好").assertCountEquals(0)
        composeRule.onAllNodesWithText("熟悉度").assertCountEquals(0)
        composeRule.onAllNodesWithText("纠正释义与读音").assertCountEquals(0)
        assertNull(lexemeDao.findLexeme("en", "habit"))
    }

    @Test
    fun dictionaryOnlyDetailWithMissingFieldsShowsExplicitLabels() = runBlocking {
        seedWord("en", "haven", meaning = null)
        composeRule.setContent {
            MaterialTheme {
                LexemeLookup(
                    language = "en",
                    normalizedForm = "haven",
                    displayForm = "haven",
                    dao = lexemeDao,
                    onBack = {},
                )
            }
        }
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_detail_meaning").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_detail_groups").assertTextContains("暂无分组", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_pronunciation").assertTextEquals("暂无读音")
        composeRule.onNodeWithTag("lexeme_detail_meaning").assertTextEquals("暂无释义")
        composeRule.onNodeWithTag("lexeme_detail_song_count").assertTextEquals("无歌曲")
        composeRule.onNodeWithText("当前没有任何歌曲的当前歌词版本包含该词条，暂无歌词语境。")
            .assertIsDisplayed()
        assertNull(lexemeDao.findLexeme("en", "haven"))
    }

    @Test
    fun searchScreenShowsDistinctSongLabelsAndRefreshesOnVersionSwitch() = runBlocking {
        val song = seedTwoVersionSong(
            "refresh",
            listOf("A daily habit"),
            listOf("Nothing here"),
        )
        val line = lexemeDao.lyricLinesForVersion(song.trackId, song.versionA).first()
        val habitId = encounter(
            song.trackId, song.versionA, "habit", "习惯",
            line.lyricLineId, "habit", 8,
        )
        seedWord("en", "habit", meaning = "习惯")
        seedWord("en", "half", meaning = "一半")

        var opened: SearchResult? = null
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(
                    repository = SearchRepositoryImpl(searchDao),
                    onOpenResult = { opened = it },
                )
            }
        }
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("search_query").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_query").performTextInput("ha")
        val countTag = "search_result_song_count_$habitId"
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag(countTag, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(countTag, useUnmergedTree = true)
            .assertTextEquals("1 首歌曲")
        composeRule.onNodeWithTag("search_result_song_count_dict_en_half", useUnmergedTree = true)
            .assertTextEquals("无歌曲")

        stateDao.activate(song.trackId, song.versionA, song.versionB)
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            runCatching {
                composeRule.onNodeWithTag(countTag, useUnmergedTree = true)
                    .assertTextEquals("无歌曲")
            }.isSuccess
        }
        composeRule.onNodeWithTag("search_open_lexeme_$habitId").performClick()
        assertEquals(habitId, opened?.lexemeId)
        assertEquals(0, opened?.songCount)
        assertEquals(SearchOpenTarget.NoCurrentContext, searchOpenTarget(requireNotNull(opened)))
        assertTrue(lexemeDao.findLexeme("en", "habit") != null)
    }

    @Test
    fun searchScreenRefreshesWhenADictionaryHeadIsImported(): Unit = runBlocking {
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(
                    repository = SearchRepositoryImpl(searchDao),
                    onOpenResult = {},
                )
            }
        }
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("search_query").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_query").performTextInput("ha")
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("search_empty").fetchSemanticsNodes().isNotEmpty()
        }

        seedWord("en", "habit", meaning = "习惯")
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("search_result_song_count_dict_en_habit", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_result_song_count_dict_en_habit", useUnmergedTree = true)
            .assertTextEquals("无歌曲")
        composeRule.onNodeWithTag("search_result_title_dict_en_habit", useUnmergedTree = true)
            .assertTextEquals("habit")
    }

    // --- fixtures & helpers -------------------------------------------------

    private data class SongFixture(
        val trackId: Long,
        val versionA: String,
        val versionB: String,
    )

    private suspend fun seedTwoVersionSong(
        prefix: String,
        linesA: List<String>,
        linesB: List<String>,
    ): SongFixture {
        val stamp = System.nanoTime()
        val trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "$prefix-song-$stamp",
                title = "Song $prefix",
                artist = null,
                durationMs = 20_000L,
                primaryLanguage = "en",
                isMixedLanguage = false,
                sourceFingerprint = "$prefix-fingerprint-$stamp",
                createdAt = NOW,
            ),
        )
        val versionA = requireNotNull(stateDao.activeVersionUuid(trackId))
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionA,
            linesA.mapIndexed { index, text ->
                line(trackId, "key-a-${index + 1}", index + 1, text)
            },
        )
        val versionB = versionDao.createVersion(
            trackId = trackId,
            displayName = "Inactive $prefix",
            fileName = "b.lrc",
            primaryLanguage = "en",
            isMixedLanguage = false,
            createdAt = 2_000L,
        ).versionUuid
        trackDao.insertLyricLinesForVersion(
            trackId,
            versionB,
            linesB.mapIndexed { index, text ->
                line(trackId, "key-b-${index + 1}", index + 1, text)
            },
        )
        return SongFixture(trackId, versionA, versionB)
    }

    private fun line(
        trackId: Long,
        key: String,
        order: Int,
        normalized: String,
    ) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = normalized,
        startTimeMs = order * 1_000L,
        endTimeMs = order * 1_000L + 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = normalized,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = key,
    )

    private suspend fun encounter(
        trackId: Long,
        versionUuid: String,
        form: String,
        meaning: String?,
        lineId: Long,
        surface: String,
        start: Int,
    ): Long {
        val lexeme = LexemeEntity(
            externalUuid = "uuid-$form-${System.nanoTime()}",
            language = "en",
            normalizedForm = form,
            displayForm = form,
            partOfSpeech = "noun",
            ipa = null,
            reading = null,
            baseMeaning = meaning,
            meaningSource = if (meaning != null) LexemeProvenance.DICTIONARY.storageKey else null,
            createdAt = NOW,
        )
        val write = LexemeWrite(
            lexeme = lexeme,
            occurrences = listOf(occurrence(0L, lineId, surface, start)),
        )
        lexemeDao.upsertLexemesForVersion(trackId, versionUuid, listOf(write))
        return requireNotNull(lexemeDao.findLexeme("en", form)).lexemeId
    }

    private fun occurrence(
        lexemeId: Long,
        lineId: Long,
        surface: String,
        start: Int,
    ) = OccurrenceEntity(
        lexemeId = lexemeId,
        lyricLineId = lineId,
        language = "en",
        surface = surface,
        utf16Start = start,
        utf16End = start + surface.length,
        contextualMeaning = null,
        provenance = null,
        createdAt = NOW,
    )

    private suspend fun seedWord(
        language: String,
        normalized: String,
        display: String = normalized,
        pos: String? = "noun",
        meaning: String? = null,
        ipa: String? = null,
        reading: String? = null,
    ) {
        val dao = database.vocabularyDictionaryDao()
        dao.insertEntry(
            VocabularyEntryEntity(
                language = language,
                normalizedForm = normalized,
                displayForm = display,
                searchKey = vocabularySearchKey(language, display),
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
                    reading = reading,
                ),
            ),
        )
    }

    private companion object {
        const val NOW = 1_700_000_000_000L
    }
}
