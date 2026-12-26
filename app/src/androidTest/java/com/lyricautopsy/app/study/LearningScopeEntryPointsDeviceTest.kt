package com.lyricautopsy.app.study

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.VocabularyManagementScreen
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.review.ReviewHomeScreen
import com.lyricautopsy.app.review.ReviewRepositoryImpl
import com.lyricautopsy.app.ui.LyricAutopsyTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 13 entry points through production surfaces: Song overflow, vocabulary
 * management and review language cards, plus review counts/empty-start behavior.
 */
@RunWith(AndroidJUnit4::class)
class LearningScopeEntryPointsDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: LyricAutopsyDatabase

    @Before
    fun createDatabase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun closeDatabase() {
        database.close()
        Unit
    }

    private fun waitForTag(tag: String, timeoutMillis: Long = 10_000) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        Unit
    }

    private fun waitForNoTag(tag: String, timeoutMillis: Long = 10_000) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty()
        }
        Unit
    }

    private fun waitForText(text: String, timeoutMillis: Long = 10_000) {
        composeRule.waitUntil(timeoutMillis) {
            composeRule.onAllNodes(hasText(text, substring = true), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        Unit
    }

    private fun waitForEnabled(tag: String, timeoutMillis: Long = 10_000) {
        composeRule.waitUntil(timeoutMillis) {
            runCatching {
                composeRule.onNodeWithTag(tag).assertIsEnabled()
            }.isSuccess
        }
        Unit
    }

    private fun lightTheme(content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.setContent {
            LyricAutopsyTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) { content() }
            }
        }
        Unit
    }

    @Test
    fun vocabularyManagementOpensScopeForCurrentTabAndReturns() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        lightTheme {
            VocabularyManagementScreen(
                dao = database.vocabularyDao(),
                onBack = {},
                scopeRepository = repository,
            )
        }
        waitForTag("open_learning_scope")
        composeRule.onNodeWithTag("open_learning_scope").performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_language_en").assertIsSelected()
        composeRule.onNodeWithTag("scope_cancel").performClick()
        waitForTag("open_learning_scope")

        // The Japanese management tab opens the editor in Japanese.
        composeRule.onNodeWithTag("vocabulary_japanese").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("open_learning_scope").performClick()
        waitForText("已保存 3 → 应用后 3")
        composeRule.onNodeWithTag("scope_language_ja").assertIsSelected()
        composeRule.onNodeWithTag("scope_cancel").performClick()
        waitForTag("open_learning_scope")
        Unit
    }

    @Test
    fun songOverflowOpensScopeForTheSongLanguageAndReturnsToReader() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        val line = lyricLine("Every memory seems to linger.", language = "en")
        lightTheme {
            TrackDetailScreen(
                track = TrackDetailIdentity(
                    trackId = 7L,
                    title = "After the Rain",
                    primaryLanguage = "en",
                ),
                lyricLineDataSource = FakeLyricLineDataSource(listOf(line)),
                onBack = {},
                lexemeDataSource = EmptyLexemeDataSource(),
                activeVersionUuid = "version-A",
                scopeRepository = repository,
            )
        }
        waitForTag("track_detail_overflow")
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        waitForTag("menu_learning_scope")
        composeRule.onNodeWithTag("menu_learning_scope").performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_language_en").assertIsSelected()
        composeRule.onNodeWithTag("scope_cancel").performClick()
        waitForNoTag("scope_title")
        composeRule.onNodeWithTag("track_detail_overflow").assertIsDisplayed()
        Unit
    }

    @Test
    fun songOverflowScopeFallsBackToFirstActiveJapaneseLine() = runBlocking {
        database.seedAfterTheRainFixture()
        val repository = RoomLearningScopeRepository(database)
        val line = lyricLine("夜空に心が残る", language = "ja")
        lightTheme {
            TrackDetailScreen(
                track = TrackDetailIdentity(trackId = 8L, title = "夜の空"),
                lyricLineDataSource = FakeLyricLineDataSource(listOf(line)),
                onBack = {},
                lexemeDataSource = EmptyLexemeDataSource(),
                activeVersionUuid = "version-A",
                scopeRepository = repository,
            )
        }
        waitForTag("track_detail_overflow")
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        waitForTag("menu_learning_scope")
        composeRule.onNodeWithTag("menu_learning_scope").performClick()
        waitForText("已保存 3 → 应用后 3")
        composeRule.onNodeWithTag("scope_language_ja").assertIsSelected()
        Unit
    }

    @Test
    fun reviewLanguageCardOpensScopeAndCountsFollowEligibilityIncludingEmptyStart() = runBlocking {
        // Seed against the wall clock: harbor due <= now, fade future for a day.
        val wallNow = System.currentTimeMillis()
        database.seedAfterTheRainFixture(now = wallNow, futureOffsetMs = 86_400_000L)
        val repository = RoomLearningScopeRepository(database)
        lightTheme {
            ReviewHomeScreen(
                repository = ReviewRepositoryImpl(database.lexemeDao()),
                scopeRepository = repository,
            )
        }

        waitForText("到期 1 · 新词 1 · 范围内 4")
        waitForText("到期 1 · 新词 2 · 范围内 3")
        waitForEnabled("review_start_en")
        composeRule.onNodeWithTag("review_count_en")
            .assert(hasText("到期 1 · 新词 1 · 范围内 4"))
        composeRule.onNodeWithTag("review_count_ja")
            .assert(hasText("到期 1 · 新词 2 · 范围内 3"))
        composeRule.onNodeWithTag("review_start_en")
            .assert(hasText("开始复习 · 2 词"))
        composeRule.onNodeWithTag("review_mixed_count")
            .performScrollTo()
            .assert(hasText("可复习 5 词"))
        composeRule.onNodeWithTag("review_start_mixed")
            .performScrollTo()
            .assert(hasText("开始混合复习 · 5 词"))

        // Open scope from the English language card; add CET-4 (4 → 7) and apply.
        composeRule.onNodeWithTag("review_scope_en").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 4")
        composeRule.onNodeWithTag("scope_group_cet-4").performScrollTo().performClick()
        waitForText("已保存 4 → 应用后 7")
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitForNoTag("scope_title", timeoutMillis = 15_000)
        waitForText("到期 1 · 新词 4 · 范围内 7", timeoutMillis = 15_000)
        composeRule.onNodeWithTag("review_count_ja")
            .assert(hasText("到期 1 · 新词 2 · 范围内 3"))
        composeRule.onNodeWithTag("review_start_en")
            .performScrollTo()
            .assert(hasText("开始复习 · 5 词"))
        composeRule.onNodeWithTag("review_mixed_count")
            .performScrollTo()
            .assert(hasText("可复习 8 词"))
        composeRule.onNodeWithTag("review_start_mixed")
            .performScrollTo()
            .assert(hasText("开始混合复习 · 8 词"))

        // Explicit empty English selection: English start disables, Japanese
        // keeps its three cards and the mixed action still has three.
        composeRule.onNodeWithTag("review_scope_en").performScrollTo().performClick()
        waitForText("已保存 7 → 应用后 7")
        composeRule.onNodeWithTag("scope_group_ielts").performScrollTo().performClick()
        composeRule.onNodeWithTag("scope_group_cet-4").performScrollTo().performClick()
        waitForText("已保存 7 → 应用后 0")
        composeRule.onNodeWithTag("scope_apply").performClick()
        waitForNoTag("scope_title", timeoutMillis = 15_000)
        waitForText("到期 0 · 新词 0 · 范围内 0", timeoutMillis = 15_000)
        composeRule.onNodeWithTag("review_start_en")
            .performScrollTo()
            .assertIsNotEnabled()
            .assert(hasText("暂无待复习词条"))
        composeRule.onNodeWithTag("review_count_ja")
            .assert(hasText("到期 1 · 新词 2 · 范围内 3"))
        composeRule.onNodeWithTag("review_start_ja")
            .performScrollTo()
            .assert(hasText("开始复习 · 3 词"))
        composeRule.onNodeWithTag("review_mixed_count")
            .performScrollTo()
            .assert(hasText("可复习 3 词"))
        composeRule.onNodeWithTag("review_start_mixed")
            .performScrollTo()
            .assert(hasText("开始混合复习 · 3 词"))
            .performClick()
        waitForTag("review_recall_progress")
        composeRule.onNodeWithTag("review_recall_progress").assert(hasText("第 1 / 3 词条"))
        Unit
    }

    private fun lyricLine(
        text: String,
        language: String,
    ) = LyricLineEntity(
        lyricLineId = 1L,
        trackId = 7L,
        versionUuid = "version-A",
        lineOrder = 1,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = 1,
        rawText = "[00:01.00]$text",
        startTimeMs = 1_000L,
        endTimeMs = 3_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private class FakeLyricLineDataSource(
        private val lines: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flowOf(lines)

        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flowOf(lines).map { current ->
                current.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = current.getOrNull(index - 1),
                        next = current.getOrNull(index + 1),
                    )
                }
            }
    }

    private class EmptyLexemeDataSource : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(emptyList())

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> =
            flowOf(emptyList())
    }
}
