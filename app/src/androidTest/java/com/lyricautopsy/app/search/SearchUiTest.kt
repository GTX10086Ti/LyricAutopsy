package com.lyricautopsy.app.search

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.search.SearchResultKind.LEXEME
import com.lyricautopsy.app.search.SearchResultKind.LYRIC_LINE
import com.lyricautopsy.app.search.SearchResultKind.NOTE
import com.lyricautopsy.app.search.SearchResultKind.TAG
import com.lyricautopsy.app.search.SearchResultKind.TRACK
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Compose contract for hint/empty/loading states, typed badges and open callback. */
@RunWith(AndroidJUnit4::class)
class SearchUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun emptyQueryExplainsTheScopeAndListsOnlyRealSearchableTypes() {
        setContent(FakeSearchRepository())

        composeRule.onNodeWithTag("search_title").assert(hasText("搜索"))
        composeRule.onNodeWithTag("search_subtitle").assert(
            hasText("歌曲 · 歌词 · 词条 · 笔记 · 标签"),
        )
        composeRule.onNodeWithTag("search_hint")
            .assert(hasText("输入关键词开始搜索。搜索范围包含用户笔记和标签。"))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("search_results").assertDoesNotExist()
    }

    @Test
    fun everyResultShowsItsChineseTypeAndAnOpenEntry() {
        val repository = FakeSearchRepository(results())
        var opened: SearchResult? = null
        setContent(repository) { opened = it }

        composeRule.onNodeWithTag("search_query").performTextInput("linger")
        composeRule.waitUntil { composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty() }

        assertEquals("linger", repository.lastQuery)
        listOf(
            "track_1" to "歌曲",
            "lyric_line_2" to "歌词",
            "lexeme_3" to "词条",
            "note_4" to "笔记",
            "tag_5" to "标签",
        ).forEach { (suffix, label) ->
            composeRule.onNodeWithTag("search_result_$suffix")
                .assert(hasText(label, substring = true))
                .assertIsDisplayed()
            composeRule.onNodeWithTag("search_open_$suffix")
                .assert(hasText("打开"))
                .assertIsDisplayed()
        }
        // Subtitle never promises Grammar Pack results before T13/T14.
        composeRule.onNodeWithTag("search_subtitle")
            .assertTextEquals("歌曲 · 歌词 · 词条 · 笔记 · 标签")

        composeRule.onNodeWithTag("search_open_lexeme_3").performClick()
        assertEquals(results()[2], opened)
    }

    @Test
    fun twoTagsOnOneLexemeGetDistinctTestTagsAndOpenTheClickedOne() {
        val first = SearchResult(TAG, "副歌", "linger · 标签", 1L, 2L, 5L, tagId = 6L)
        val second = SearchResult(TAG, "副歌练习", "linger · 标签", 1L, 2L, 5L, tagId = 7L)
        var opened: SearchResult? = null
        setContent(FakeSearchRepository(listOf(first, second))) { opened = it }

        composeRule.onNodeWithTag("search_query").performTextInput("副歌")
        composeRule.waitUntil { composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty() }

        composeRule.onNodeWithTag("search_result_tag_6").assertIsDisplayed()
        composeRule.onNodeWithTag("search_result_tag_7").assertIsDisplayed()
        composeRule.onNodeWithTag("search_result_title_6", useUnmergedTree = true)
            .assertTextEquals("副歌")
        composeRule.onNodeWithTag("search_result_title_7", useUnmergedTree = true)
            .assertTextEquals("副歌练习")

        composeRule.onNodeWithTag("search_open_tag_7").performClick()
        assertEquals(second, opened)
    }

    @Test
    fun queryWithoutHitsShowsTheExplicitEmptyState() {
        setContent(FakeSearchRepository())

        composeRule.onNodeWithTag("search_query").performTextInput("not-in-library")

        composeRule.onNodeWithTag("search_empty")
            .assert(hasText("没有匹配结果。试试更短的关键词，或搜索歌词中的原词。"))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("search_results").assertDoesNotExist()
    }

    @Test
    fun clearActionEmptiesQueryAndImeSearchSubmitsCurrentQuery() {
        val repository = FakeSearchRepository(results())
        setContent(repository)

        composeRule.onNodeWithTag("search_query").performTextInput("linger")
        composeRule.onNodeWithTag("search_query").performImeAction()
        composeRule.waitUntil {
            composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("linger", repository.lastQuery)

        composeRule.onNodeWithContentDescription("清空搜索").assertIsDisplayed().performClick()

        composeRule.onNodeWithTag("search_query").assertIsDisplayed()
        composeRule.onNodeWithTag("search_hint").assertIsDisplayed()
    }

    @Test
    fun noticeForGlobalHitWithoutActiveContextIsVisible() {
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(
                    repository = FakeSearchRepository(results()),
                    onOpenResult = {},
                    notice = SEARCH_NO_CURRENT_CONTEXT_MESSAGE,
                )
            }
        }

        composeRule.onNodeWithTag("search_notice")
            .assertIsDisplayed()
            .assertTextEquals(SEARCH_NO_CURRENT_CONTEXT_MESSAGE)
        composeRule.onNodeWithTag("search_hint").assertIsDisplayed()
    }

    @Test
    fun editingOrClearingTheQueryDismissesTheNotice() {
        var notice by mutableStateOf<String?>(SEARCH_NO_CURRENT_CONTEXT_MESSAGE)
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(
                    repository = FakeSearchRepository(results()),
                    onOpenResult = {},
                    notice = notice,
                    onQueryChanged = { notice = null },
                )
            }
        }

        composeRule.onNodeWithTag("search_notice")
            .assertIsDisplayed()
            .assertTextEquals(SEARCH_NO_CURRENT_CONTEXT_MESSAGE)

        composeRule.onNodeWithTag("search_query").performTextInput("linger")
        composeRule.waitUntil {
            composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_notice").assertDoesNotExist()

        composeRule.runOnIdle { notice = SEARCH_NO_CURRENT_CONTEXT_MESSAGE }
        composeRule.onNodeWithTag("search_notice").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("清空搜索").performClick()
        composeRule.onNodeWithTag("search_notice").assertDoesNotExist()
        composeRule.onNodeWithTag("search_hint").assertIsDisplayed()
    }

    @Test
    fun firstFrameBeforeAnyEmissionShowsLoadingInsteadOfEmpty() {
        setContent(FakeSearchRepository(mode = FakeSearchRepository.Mode.NEVER_EMITS))

        composeRule.onNodeWithTag("search_query").performTextInput("linger")

        composeRule.onNodeWithTag("search_loading")
            .assert(hasText("正在搜索…"))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("search_empty").assertDoesNotExist()
    }

    @Test
    fun searchFailureShowsARetryActionAndRetryRecovers() {
        val repository = FakeSearchRepository(results(), FakeSearchRepository.Mode.FAIL_ONCE)
        setContent(repository)

        composeRule.onNodeWithTag("search_query").performTextInput("linger")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("search_failure").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("search_failure", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Polite,
                ),
            )
        // A failure must never be reported as "no matches".
        composeRule.onNodeWithTag("search_empty").assertDoesNotExist()

        composeRule.onNodeWithTag("search_retry").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("search_results").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("search_results").assertIsDisplayed()
        assertEquals("linger", repository.lastQuery)
    }

    private fun setContent(
        repository: SearchRepository,
        onOpen: (SearchResult) -> Unit = {},
    ) {
        composeRule.setContent {
            MaterialTheme {
                SearchScreen(repository = repository, onOpenResult = onOpen)
            }
        }
    }

    private fun results() = listOf(
        SearchResult(TRACK, "Linger", "Band", 1L),
        SearchResult(LYRIC_LINE, "lingered here", "Song · 歌词", 1L, 2L),
        SearchResult(LEXEME, "linger（のこる）", "lingered · 逗留", 1L, 2L, 3L),
        SearchResult(NOTE, "副歌里出现", "linger · 笔记", 1L, 2L, 4L),
        SearchResult(TAG, "副歌", "linger · 标签", 1L, 2L, 5L),
    )

    private class FakeSearchRepository(
        private val results: List<SearchResult> = emptyList(),
        private val mode: Mode = Mode.RESULTS,
    ) : SearchRepository {
        enum class Mode { RESULTS, NEVER_EMITS, FAIL_ONCE }

        var lastQuery: String? = null
            private set
        // One-shot failure per query: the retry must succeed on the same query.
        private val failedQueries = mutableSetOf<String>()

        override fun search(query: String): Flow<List<SearchResult>> {
            lastQuery = query
            return when {
                query.isBlank() -> flowOf(emptyList())
                mode == Mode.NEVER_EMITS -> flow { kotlinx.coroutines.awaitCancellation() }
                mode == Mode.FAIL_ONCE && query == "linger" && failedQueries.add(query) ->
                    flow { throw IllegalStateException("本机搜索不可用") }
                else -> flowOf(results)
            }
        }
    }
}
