package com.lyricautopsy.app.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.LyricAutopsyApp
import com.lyricautopsy.app.PrimaryDestination
import com.lyricautopsy.app.audioimport.AudioImportDraft
import com.lyricautopsy.app.audioimport.AudioImportDraftFactory
import com.lyricautopsy.app.audioimport.AudioImportEnvironment
import com.lyricautopsy.app.baseline.BaselineContentProvider
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackPersistOutcome
import com.lyricautopsy.app.data.VocabularyEntryEntity
import com.lyricautopsy.app.data.VocabularySenseEntity
import com.lyricautopsy.app.library.MediaHealthSnapshot
import com.lyricautopsy.app.library.TrackImportRepository
import com.lyricautopsy.app.library.TrackImportResult
import com.lyricautopsy.app.library.TrackRelinkResult
import com.lyricautopsy.app.lyricimport.LrcImportEnvironment
import com.lyricautopsy.app.lyricimport.LrcImportInteractor
import com.lyricautopsy.app.lyricimport.LrcParseResult
import com.lyricautopsy.app.trackbundle.TrackBundle
import com.lyricautopsy.app.trackbundle.TrackImporter
import com.lyricautopsy.app.vocabulary.vocabularySearchKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Cold-start on the full-suite device run can exceed 5s before first content. */
private const val COMPOSE_COLD_START_TIMEOUT_MS = 30_000L

/**
 * Ticket 12 through the app shell: a dictionary-only vocabulary hit opens
 * read-only 词条详情 over the still-composed search screen; returning restores
 * the query and scroll position and writes no learning record.
 */
@RunWith(AndroidJUnit4::class)
class SearchVocabularyShellTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun openDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        if (::database.isInitialized) runCatching { database.close() }
    }

    @Test
    fun dictionaryOnlyResultOpensReadOnlyDetailAndBackRestoresQueryAndScroll() {
        runBlocking {
            database.withTransaction {
                val dao = database.vocabularyDictionaryDao()
                for (index in 0 until 30) {
                    val form = "ha%03d".format(index)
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
                dao.insertEntry(
                    VocabularyEntryEntity(
                        language = "en",
                        normalizedForm = "habit",
                        displayForm = "habit",
                        searchKey = vocabularySearchKey("en", "habit"),
                    ),
                )
                dao.insertSenses(
                    listOf(
                        VocabularySenseEntity(
                            language = "en",
                            normalizedForm = "habit",
                            senseOrder = 0,
                            partOfSpeech = "noun",
                            meaning = "习惯",
                            ipa = "/ˈhæbɪt/",
                            reading = null,
                        ),
                    ),
                )
            }
        }

        composeRule.setContent {
            MaterialTheme {
                LyricAutopsyApp(
                    contentProvider = object : BaselineContentProvider {
                        override fun summary(destination: PrimaryDestination) = "本地歌曲"
                    },
                    audioImportDraftFactory = AudioImportDraftFactory(EmptyAudioEnvironment),
                    lrcImportInteractor = LrcImportInteractor(EmptyLrcEnvironment),
                    trackImporter = object : TrackImporter {
                        override fun createBundle(
                            audioDraft: AudioImportDraft,
                            lrcFileName: String?,
                            lrcResult: LrcParseResult,
                        ): TrackBundle = error("Not used by this navigation test")
                    },
                    trackImportRepository = EmptyTrackImportRepository,
                    lyricLineDataSource = EmptyLyricLines,
                    lexemeDataSource = database.lexemeDao(),
                    searchRepository = SearchRepositoryImpl(database.searchDao()),
                    database = database,
                )
            }
        }

        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("open_search").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("open_search").performClick()
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("search_query").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_query").performTextInput("ha")
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_results")
            .performScrollToNode(hasText("habit", substring = true))
        composeRule.onNodeWithTag("search_open_lexeme_dict_en_habit")
            .assertIsDisplayed()
            .performClick()

        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_detail_headword").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("lexeme_detail_headword").assertTextEquals("habit")
        composeRule.onNodeWithTag("lexeme_detail_groups")
            .assertTextContains("暂无分组", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_song_count").assertTextEquals("无歌曲")
        composeRule.onNodeWithTag("lexeme_detail_meaning")
            .assertTextContains("习惯 · 导入词典", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_dictionary_only")
            .assertTextContains("只读", substring = true)
        composeRule.onNodeWithTag("lexeme_detail_edit").assertDoesNotExist()
        composeRule.onNodeWithTag("lexeme_detail_correct").assertDoesNotExist()

        composeRule.onNodeWithTag("lexeme_detail_back").performClick()
        composeRule.waitUntil(COMPOSE_COLD_START_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag("lexeme_detail_headword").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("search_query").assertTextContains("ha", substring = true)
        composeRule.onNodeWithTag("search_open_lexeme_dict_en_habit").assertIsDisplayed()
        assertNull(runBlocking { database.lexemeDao().findLexeme("en", "habit") })
    }

    private object EmptyLyricLines : LyricLineDataSource {
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(emptyList())
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            observeLyricLines(trackId).map { emptyList() }
    }

    private object EmptyTrackImportRepository : TrackImportRepository {
        override val library: Flow<List<LibraryTrack>> = flowOf(emptyList())
        override suspend fun persist(
            bundle: TrackBundle,
            externalUuid: String?,
            primaryLanguage: String?,
            isMixedLanguage: Boolean,
            lineLanguages: List<String?>?,
        ): TrackImportResult = error("Not used by this navigation test")
        override fun observeMediaHealth(trackId: Long): Flow<MediaHealthSnapshot?> = flowOf(null)
        override suspend fun refreshMediaHealth(trackId: Long): MediaHealthSnapshot? = null
        override suspend fun refreshLibraryMediaHealth(): List<MediaHealthSnapshot> = emptyList()
        override suspend fun relinkMedia(trackId: Long, draft: AudioImportDraft): TrackRelinkResult =
            error("Not used by this navigation test")
    }

    private object EmptyAudioEnvironment : AudioImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused"
        override fun persistReadPermission(uriString: String) = Unit
        override fun hasPersistedReadPermission(uriString: String) = true
    }

    private object EmptyLrcEnvironment : LrcImportEnvironment {
        override fun resolveDisplayName(uriString: String) = "unused"
        override fun readText(uriString: String) = ""
    }
}
