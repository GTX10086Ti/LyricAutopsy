package com.lyricautopsy.app

import android.os.ParcelFileDescriptor
import android.content.res.Configuration
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertEquals
import com.lyricautopsy.app.di.BaselineContentModule
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.ReviewEventDao
import com.lyricautopsy.app.data.ReviewStateDao
import com.lyricautopsy.app.data.ReviewStateEntity
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackDao
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import org.junit.Rule
import org.junit.Test
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import java.util.UUID
import javax.inject.Inject

@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
class MainActivityTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Inject
    lateinit var lexemeDao: LexemeDao

    @Inject
    lateinit var reviewStateDao: ReviewStateDao

    @Inject
    lateinit var reviewEventDao: ReviewEventDao

    @Inject
    lateinit var database: LyricAutopsyDatabase

    @Inject
    lateinit var trackDao: TrackDao

    @Test
    fun appLaunchesWithTwoPrimaryDestinations() {
        composeRule.onNodeWithTag("destination_SongLearning")
            .assertTextEquals("学歌")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("main_screen_title").assert(isHeading())
        composeRule.onNodeWithTag("destination_SongLearning").assertIsSelected()
        composeRule.onNodeWithTag("destination_GlobalReview")
            .assertTextEquals("背词")
            .assertIsDisplayed()
        composeRule.onAllNodes(isSelected()).assertCountEquals(1)
    }

    @Test
    fun systemNightModeChangesTheActivitySystemBarContrastAndRestoresIt() {
        val originalNightMode = shell("cmd uimode night")
            .lineSequence()
            .map(String::trim)
            .firstOrNull { it.startsWith("Night mode:", ignoreCase = true) }
            ?.substringAfter(':')
            ?.trim()
            ?.lowercase()
            ?.takeIf { it.matches(Regex("[a-z-]+")) }
            ?: "auto"
        var wasDark = false
        composeRule.activityRule.scenario.onActivity { activity ->
            wasDark = (activity.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        fun currentActivityMatches(expectedDark: Boolean): Boolean {
            var matches = false
            composeRule.activityRule.scenario.onActivity { activity ->
                val isDark = (activity.resources.configuration.uiMode and
                    Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
                matches = isDark == expectedDark &&
                    controller.isAppearanceLightStatusBars == !isDark &&
                    controller.isAppearanceLightNavigationBars == !isDark
            }
            return matches
        }
        try {
            shell("cmd uimode night ${if (wasDark) "no" else "yes"}")
            composeRule.waitUntil(timeoutMillis = 10_000) {
                currentActivityMatches(!wasDark)
            }
            composeRule.onNodeWithTag("main_screen_title").assertIsDisplayed()
            shell("cmd uimode night ${if (wasDark) "yes" else "no"}")
            composeRule.waitUntil(timeoutMillis = 10_000) {
                currentActivityMatches(wasDark)
            }
        } finally {
            shell("cmd uimode night $originalNightMode")
        }
    }

    @Test
    fun switchingDestinationOpensTheReviewHome() {
        composeRule.onNodeWithTag("destination_GlobalReview").performClick()
        composeRule.onNodeWithTag("review_home_title").assertIsDisplayed()
        composeRule.onNodeWithTag("review_home_title").assert(isHeading())
        composeRule.onAllNodes(isHeading()).assertCountEquals(1)
        composeRule.onNodeWithTag("destination_GlobalReview").assertIsSelected()
        composeRule.onAllNodes(isSelected()).assertCountEquals(1)
        // The cards live in a scrollable home; a startup backfill banner can push
        // the second card below the viewport in a shared-process suite. Presence
        // is the integration contract here; visibility/counts are covered by
        // ReviewHomeUiTest with a deterministic fake repository.
        composeRule.onNodeWithTag("review_card_en").assertExists()
        composeRule.onNodeWithTag("review_card_ja").assertExists()
    }

    @Test
    fun vocabularyManagementOpensFromBothDestinationsAndCreatesLanguageScopedGroup() {
        composeRule.onNodeWithTag("open_data_and_backup").performClick()
        composeRule.onNodeWithTag("open_vocabulary_management").performClick()
        composeRule.onNodeWithTag("vocabulary_english").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_japanese").performClick()
        composeRule.onNodeWithText("N5 · 0 词").assertIsDisplayed()
        composeRule.onNodeWithTag("create_vocabulary_group").performClick()
        composeRule.onNodeWithTag("vocabulary_group_name").performTextInput("  My   Set  ")
        composeRule.onNodeWithText("创建").performClick()
        composeRule.onNodeWithText("My Set · 0 词").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_back").performClick()
        composeRule.onNodeWithTag("destination_GlobalReview").performClick()
        composeRule.onNodeWithTag("open_data_and_backup").performClick()
        composeRule.onNodeWithTag("open_vocabulary_management").performClick()
        composeRule.onNodeWithText("词库管理").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_back").performClick()
    }

    @Test
    fun vocabularyImportPreviewOpensFromManagementAndReturnsUnchanged() {
        composeRule.onNodeWithTag("open_data_and_backup").performClick()
        composeRule.onNodeWithTag("open_vocabulary_management").performClick()
        composeRule.onNodeWithTag("vocabulary_english").assertIsDisplayed()
        composeRule.onNodeWithTag("open_vocabulary_import").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("vocabulary_import_title").assertTextEquals("导入预览")
        composeRule.onNodeWithTag("select_vocabulary_file").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_import_confirm").assertDoesNotExist()
        composeRule.onNodeWithTag("vocabulary_import_back").performClick()
        composeRule.onNodeWithText("词库管理").assertIsDisplayed()
        composeRule.onNodeWithTag("open_vocabulary_import").assertIsDisplayed()
        composeRule.onNodeWithTag("vocabulary_back").performClick()
        composeRule.onNodeWithTag("destination_SongLearning").assertIsDisplayed()
    }

    @Test
    fun focusedSearchHidesPrimaryNavigationAndDataToolsAndBackRestoresShell() {
        composeRule.onNodeWithTag("open_data_and_backup").assertIsDisplayed()
        composeRule.onNodeWithTag("open_search").performClick()

        composeRule.onNodeWithTag("search_title").assertIsDisplayed()
        composeRule.onNodeWithTag("search_title").assert(isHeading())
        composeRule.onAllNodes(isHeading()).assertCountEquals(1)
        composeRule.onNodeWithTag("search_back").assertIsDisplayed()
        composeRule.onNodeWithTag("search_back").assert(hasText("返回"))
        composeRule.onNodeWithTag("destination_SongLearning").assertDoesNotExist()
        composeRule.onNodeWithTag("open_data_and_backup").assertDoesNotExist()

        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        composeRule.onNodeWithTag("destination_SongLearning").assertIsDisplayed()
        composeRule.onNodeWithTag("open_data_and_backup").assertIsDisplayed()
    }

    @Test
    fun dataAndBackupSheetOverlaysTheCurrentPageAndCanBeDismissed() {
        val previousFontScale = shell("settings get system font_scale").trim()
        val previousWindow = shell("wm size").trim()
        val previousWindowOverride = Regex("(?m)^Override size:\\s*(\\d+x\\d+)\\s*$")
            .find(previousWindow)?.groupValues?.get(1)
        try {
            shell("wm size 720x1280")
            listOf("1.0", "1.3").forEach { scale ->
                shell("settings put system font_scale $scale")
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    kotlin.math.abs(
                        composeRule.activity.resources.configuration.fontScale - scale.toFloat(),
                    ) < 0.01f
                }
                composeRule.waitForIdle()
                val bodyAnchor = composeRule.onNodeWithTag("audio_import_title").performScrollTo()
                val initialBodyAnchor = bodyAnchor
                    .fetchSemanticsNode().boundsInRoot
                composeRule.onNodeWithContentDescription("更多：数据与备份").assertIsDisplayed()
                composeRule.onNodeWithTag("song_learning_scroll_container")
                    .performSemanticsAction(SemanticsActions.ScrollBy) { action ->
                        action(0f, 60f)
                    }
                val bodyAnchorAfterScroll = composeRule.onNodeWithTag("audio_import_title")
                    .fetchSemanticsNode().boundsInRoot
                assertNotEquals(initialBodyAnchor, bodyAnchorAfterScroll)
                composeRule.onNodeWithTag("destination_SongLearning").assertIsSelected()

                composeRule.onNodeWithTag("open_data_and_backup").performClick()
                composeRule.onNodeWithTag("open_data_and_backup_menu_item").performClick()
                composeRule.onNodeWithText("数据与备份").assertIsDisplayed()
                composeRule.onNodeWithTag("migration_export_toggle").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("migration_import_toggle").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("data_diagnostics_toggle").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("data_diagnostics_details").assertDoesNotExist()
                assertEquals(
                    bodyAnchorAfterScroll,
                    composeRule.onNodeWithTag("audio_import_title").fetchSemanticsNode().boundsInRoot,
                )
                composeRule.onNodeWithTag("data_diagnostics_toggle").performClick()
                composeRule.onNodeWithTag("data_diagnostics_details").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("data_diagnostics_toggle").performClick()

                composeRule.onNodeWithTag("data_sheet_close").performScrollTo().performClick()
                composeRule.onNodeWithText("数据与备份").assertDoesNotExist()
                assertEquals(
                    bodyAnchorAfterScroll,
                    composeRule.onNodeWithTag("audio_import_title").fetchSemanticsNode().boundsInRoot,
                )
                composeRule.onNodeWithTag("destination_SongLearning").assertIsSelected()
                composeRule.onNodeWithTag("open_data_and_backup").performClick()
                composeRule.onNodeWithTag("open_data_and_backup_menu_item").performClick()
                composeRule.onNodeWithTag("data_diagnostics_details").assertDoesNotExist()
                composeRule.onNodeWithTag("data_sheet_close").performScrollTo().performClick()
            }
        } finally {
            if (previousFontScale.isBlank() || previousFontScale == "null") {
                shell("settings delete system font_scale")
            } else {
                shell("settings put system font_scale $previousFontScale")
            }
            previousWindowOverride?.let { shell("wm size $it") } ?: shell("wm size reset")
            composeRule.waitForIdle()
        }
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command),
        ).bufferedReader().use { it.readText() }

    @Test
    fun searchIsReachableFromBothPrimaryDestinations() {
        composeRule.onNodeWithTag("open_search").assertIsDisplayed()

        composeRule.onNodeWithTag("destination_GlobalReview").performClick()
        composeRule.onNodeWithTag("open_search").assertIsDisplayed()
        composeRule.onNodeWithTag("open_search").performClick()

        composeRule.onNodeWithTag("search_query").assertIsDisplayed()
        composeRule.onNodeWithTag("search_hint").assertIsDisplayed()
        // Search hides the destination content while it is open (not just scrolls it away).
        composeRule.onNodeWithTag("review_card_en").assertDoesNotExist()

        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        composeRule.onNodeWithTag("search_query").assertIsNotDisplayed()
    }

    @Test
    fun searchControlsAndEmptyStateStayReachableAtNormalAndLargeFontScale() {
        hiltRule.inject()
        val previousFontScale = shell("settings get system font_scale").trim()
        val previousWindow = shell("wm size").trim()
        val previousWindowOverride = Regex("(?m)^Override size:\\s*(\\d+x\\d+)\\s*$")
            .find(previousWindow)?.groupValues?.get(1)
        val suffix = UUID.randomUUID().toString()
        val trackId = runBlocking {
            database.trackDao().insertTrack(
                TrackEntity(
                    externalUuid = "search-ticket12-$suffix",
                    title = "Ticket12 Search Hit",
                    artist = "Test artist",
                    durationMs = null,
                    primaryLanguage = "en",
                    sourceFingerprint = "search-ticket12-$suffix",
                    createdAt = System.currentTimeMillis(),
                ),
            )
        }
        try {
            shell("wm size 360x640")
            listOf("1.0", "1.3").forEach { scale ->
                shell("settings put system font_scale $scale")
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    kotlin.math.abs(
                        composeRule.activity.resources.configuration.fontScale - scale.toFloat(),
                    ) < 0.01f
                }
                composeRule.onNodeWithTag("song_learning_scroll_container")
                    .performSemanticsAction(SemanticsActions.ScrollBy) { action -> action(0f, 60f) }
                val pagePosition = composeRule.onNodeWithTag("audio_import_title")
                    .fetchSemanticsNode().boundsInRoot
                composeRule.onNodeWithTag("open_search").performClick()
                composeRule.onNodeWithTag("search_query").assertIsDisplayed()
                    .performTextInput("no-search-result-${scale}")
                composeRule.onNodeWithTag("search_empty").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("search_back").performClick()
                composeRule.onNodeWithTag("audio_import_title").assertIsDisplayed()
                assertEquals(
                    pagePosition,
                    composeRule.onNodeWithTag("audio_import_title").fetchSemanticsNode().boundsInRoot,
                )

                composeRule.onNodeWithTag("open_search").performClick()
                composeRule.onNodeWithTag("search_query").assertIsDisplayed()
                    .performTextInput("Ticket12")
                composeRule.onNodeWithTag("search_query").performImeAction()
                // Search results arrive through a Room flow: under a loaded
                // device (the full 500+ test suite) five seconds was not always
                // enough for the emission to reach composition.
                composeRule.waitUntil(timeoutMillis = 15_000) {
                    composeRule.onAllNodesWithTag("search_open_track_$trackId")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag("search_results")
                    .performScrollToNode(hasTestTag("search_open_track_$trackId"))
                composeRule.onNodeWithTag("search_open_track_$trackId")
                    .performScrollTo().assertIsDisplayed().performClick()
                composeRule.waitUntil(timeoutMillis = 5_000) {
                    composeRule.onAllNodesWithTag("track_detail_song_title")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag("track_detail_song_title").assertTextEquals("Ticket12 Search Hit")
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
                composeRule.onNodeWithTag("audio_import_title").assertIsDisplayed()
            }
        } finally {
            if (previousFontScale.isBlank() || previousFontScale == "null") {
                shell("settings delete system font_scale")
            } else {
                shell("settings put system font_scale $previousFontScale")
            }
            previousWindowOverride?.let { shell("wm size $it") } ?: shell("wm size reset")
            composeRule.waitForIdle()
        }
    }

    @Test
    fun importFlowHidesDestinationNavigationAndBackRestoresShell() {
        composeRule.onNodeWithTag("primary_navigation").assertIsDisplayed()
        composeRule.onNodeWithTag("open_import_song").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("import_toolbar_title").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("import_toolbar_title").assertIsDisplayed()
        composeRule.onNodeWithTag("primary_navigation").assertDoesNotExist()
        composeRule.onNodeWithTag("main_top_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("track_library_section").assertDoesNotExist()
        composeRule.onNodeWithTag("language_pack_section").assertDoesNotExist()

        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("open_import_song").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("primary_navigation").assertIsDisplayed()
        composeRule.onNodeWithTag("main_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("open_import_song").assertIsDisplayed()
    }

    @Test
    fun audioImportEntryStaysInsideSongLearningDestination() {
        composeRule.onNodeWithTag("audio_import_title").assert(isHeading())
        composeRule.onNodeWithTag("open_import_song").assertIsDisplayed()

        composeRule.onNodeWithTag("destination_GlobalReview").performClick()

        composeRule.onNodeWithTag("open_import_song").assertIsNotDisplayed()
    }

    @Test
    fun songImportActionsStayReachableAtNormalAndLargeFontScale() {
        val previousFontScale = shell("settings get system font_scale").trim()
        val previousWindow = shell("wm size").trim()
        val previousWindowOverride = Regex("(?m)^Override size:\\s*(\\d+x\\d+)\\s*$")
            .find(previousWindow)?.groupValues?.get(1)
        try {
            shell("wm size 360x640")
            listOf("1.0", "1.3").forEach { scale ->
                shell("settings put system font_scale $scale")
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    kotlin.math.abs(
                        composeRule.activity.resources.configuration.fontScale - scale.toFloat(),
                    ) < 0.01f
                }
                composeRule.waitForIdle()
                composeRule.onNodeWithTag("open_import_song").performScrollTo().assertIsDisplayed()
            }
        } finally {
            if (previousFontScale.isBlank() || previousFontScale == "null") {
                shell("settings delete system font_scale")
            } else {
                shell("settings put system font_scale $previousFontScale")
            }
            previousWindowOverride?.let { shell("wm size $it") } ?: shell("wm size reset")
            composeRule.waitForIdle()
        }
    }

    @Test
    fun reviewSessionUsesFocusedShellAtNormalAndLargeFontScale() {
        hiltRule.inject()
        val reviewForm = "0review-${UUID.randomUUID()}"
        val lexemeId = runBlocking {
            lexemeDao.insertLexeme(
                LexemeEntity(
                    externalUuid = "review-shell-${UUID.randomUUID()}",
                    language = "en",
                    normalizedForm = reviewForm,
                    displayForm = reviewForm,
                    partOfSpeech = null,
                    ipa = null,
                    reading = null,
                    baseMeaning = null,
                    meaningSource = null,
                    createdAt = System.currentTimeMillis(),
                ),
            )
        }
        val previousFontScale = shell("settings get system font_scale").trim()
        val previousWindow = shell("wm size").trim()
        val previousWindowOverride = Regex("(?m)^Override size:\\s*(\\d+x\\d+)\\s*$")
            .find(previousWindow)?.groupValues?.get(1)
        try {
            shell("wm size 360x640")
            listOf("1.0", "1.3").forEach { scale ->
                runBlocking {
                    reviewStateDao.upsertState(
                        ReviewStateEntity(
                            lexemeId = lexemeId,
                            lastRating = "KNOW",
                            lastReviewedAt = 1L,
                            dueAt = System.currentTimeMillis() - 60_000L,
                            reviewCount = 1,
                            updatedAt = 1L,
                        ),
                    )
                }
                shell("settings put system font_scale $scale")
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    kotlin.math.abs(
                        composeRule.activity.resources.configuration.fontScale - scale.toFloat(),
                    ) < 0.01f
                }
                composeRule.onNodeWithTag("destination_GlobalReview").performClick()
                composeRule.waitForIdle()
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    composeRule.onAllNodesWithTag("review_entries_loading")
                        .fetchSemanticsNodes().isEmpty()
                }
                composeRule.onNodeWithTag("review_count_en").assert(hasText("到期 1", substring = true))
                composeRule.onNodeWithTag("review_start_en").performScrollTo().assertIsEnabled().performClick()
                composeRule.onNodeWithTag("destination_SongLearning").assertDoesNotExist()
                composeRule.onNodeWithTag("destination_GlobalReview").assertDoesNotExist()
                composeRule.onNodeWithTag("open_data_and_backup").assertDoesNotExist()
                composeRule.onNodeWithTag("open_search").assertDoesNotExist()
                composeRule.onNodeWithTag("review_recall_progress").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("review_recall_lexeme").performScrollTo()
                composeRule.onNodeWithTag("review_rating_know").performScrollTo().performClick()
                composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals(reviewForm)
                composeRule.onNodeWithTag("review_detail_rerate_title").performScrollTo()
                composeRule.onNodeWithTag("review_detail_rate_forget").performScrollTo().performClick()
                composeRule.onNodeWithTag("review_detail_provisional")
                    .assertTextEquals("暂定判断：忘记")
                composeRule.onNodeWithTag("review_detail_pending_note").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("review_detail_contexts_empty")
                    .performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("review_detail_base_meaning")
                    .assertTextEquals("暂无释义")
                composeRule.onNodeWithTag("review_detail_meaning_source").assertDoesNotExist()
                composeRule.activity.onBackPressedDispatcher.onBackPressed()
                composeRule.onNodeWithTag("review_pending_exit_dialog").assertIsDisplayed()
                composeRule.onNodeWithTag("review_pending_exit_continue").performClick()
                composeRule.onNodeWithTag("review_detail_next").performScrollTo().performClick()
                composeRule.onNodeWithTag("review_detail").assertDoesNotExist()
                val expectedEventCount = if (scale == "1.0") 1 else 2
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    runBlocking { reviewEventDao.eventsForLexeme(lexemeId).size >= expectedEventCount }
                }
                val latestResult = runBlocking { reviewEventDao.eventsForLexeme(lexemeId).last() }
                assertEquals("KNOW", latestResult.initialRating)
                assertEquals("FORGET", latestResult.finalRating)
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    composeRule.onAllNodesWithTag("review_recall_progress")
                        .fetchSemanticsNodes().isNotEmpty() ||
                        composeRule.onAllNodesWithTag("destination_GlobalReview")
                            .fetchSemanticsNodes().isNotEmpty()
                }
                val hasNextCard = composeRule.onAllNodesWithTag("review_recall_progress")
                    .fetchSemanticsNodes().isNotEmpty()
                if (hasNextCard) {
                    composeRule.onNodeWithTag("review_recall_progress")
                        .assert(hasText("第 2 /", substring = true))
                    composeRule.onNodeWithTag("review_recall_exit")
                        .performScrollTo()
                        .assertIsDisplayed()
                        .performClick()
                }
                composeRule.waitUntil(timeoutMillis = 10_000) {
                    composeRule.onAllNodesWithTag("destination_GlobalReview")
                        .fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag("destination_GlobalReview").assertIsDisplayed()
            }
        } finally {
            if (previousFontScale.isBlank() || previousFontScale == "null") {
                shell("settings delete system font_scale")
            } else {
                shell("settings put system font_scale $previousFontScale")
            }
            previousWindowOverride?.let { shell("wm size $it") } ?: shell("wm size reset")
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM lexemes WHERE id = ?",
                arrayOf(lexemeId),
            )
            composeRule.waitForIdle()
        }
    }

    @Test
    fun openingLyricFromPendingReviewReturnsToSameJudgementAndCommitsOnce() {
        hiltRule.inject()
        val unique = UUID.randomUUID().toString()
        val lineText = "I remember the quiet ocean"
        val now = System.currentTimeMillis()
        val lexemeId = runBlocking {
            lexemeDao.insertLexeme(
                LexemeEntity(
                    externalUuid = "review-return-$unique",
                    language = "en",
                    normalizedForm = "remember",
                    displayForm = "remember",
                    partOfSpeech = null,
                    ipa = null,
                    baseMeaning = "recall",
                    meaningSource = "DICTIONARY",
                    createdAt = now,
                ),
            )
        }
        var trackId = 0L
        try {
            trackId = runBlocking {
                trackDao.insertTrackWithMediaSource(
                    TrackEntity(
                        externalUuid = unique,
                        title = "Review return fixture",
                        artist = "Test",
                        durationMs = 4_000L,
                        primaryLanguage = "en",
                        sourceFingerprint = "review-return-$unique",
                        createdAt = now,
                    ),
                    MediaSourceEntity(
                        trackId = 0L,
                        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
                        locator = "content://lyricautopsy.test/review-return",
                        healthState = MediaHealthState.HEALTHY.storageKey,
                        permissionState = "PERSISTED",
                        permissionDetail = null,
                        createdAt = now,
                    ),
                    listOf(
                        LyricLineEntity(
                            trackId = 0L,
                            lineOrder = 1,
                            rawStartTimeMs = 0L,
                            rawEndTimeMs = 4_000L,
                            rawLineNumber = 1,
                            rawText = lineText,
                            startTimeMs = 0L,
                            endTimeMs = 4_000L,
                            timingSource = LyricTimingSource.RAW.storageKey,
                            normalizedText = lineText,
                            language = "en",
                            inlineTimingMs = null,
                            validityState = LyricLineValidityState.VALID.storageKey,
                        ),
                    ),
                )
            }
            val lyricLineId = runBlocking {
                trackDao.observeLyricLines(trackId).first().single().lyricLineId
            }
            runBlocking {
                lexemeDao.insertOccurrences(
                    listOf(
                        OccurrenceEntity(
                            lexemeId = lexemeId,
                            lyricLineId = lyricLineId,
                            language = "en",
                            surface = "remember",
                            utf16Start = lineText.indexOf("remember"),
                            utf16End = lineText.indexOf("remember") + "remember".length,
                            contextualMeaning = "recall",
                            provenance = "DICTIONARY",
                            createdAt = now,
                        ),
                    ),
                )
                reviewStateDao.upsertState(
                    ReviewStateEntity(
                        lexemeId = lexemeId,
                        lastRating = "KNOW",
                        lastReviewedAt = 1L,
                        dueAt = now - 60_000L,
                        reviewCount = 1,
                        updatedAt = 1L,
                    ),
                )
            }
            composeRule.onNodeWithTag("destination_GlobalReview").performClick()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                composeRule.onAllNodesWithTag("review_entries_loading").fetchSemanticsNodes().isEmpty()
            }
            composeRule.onNodeWithTag("review_start_en").performScrollTo().performClick()
            composeRule.onNodeWithTag("review_rating_know").performScrollTo().performClick()
            composeRule.onNodeWithTag("review_detail_provisional").assertTextEquals("暂定判断：认识")
            // The answer's contexts load through a flow, so the practice card and
            // the back-to-lyrics action only exist after the first emission.
            composeRule.waitUntil(timeoutMillis = 15_000) {
                composeRule.onAllNodesWithTag("review_context_back_to_lyrics")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("review_context_back_to_lyrics").performScrollTo().performClick()
            composeRule.onNodeWithTag("current_lyric_text").assertTextEquals(lineText)
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
            composeRule.onNodeWithTag("review_detail_lexeme").assertTextEquals("remember")
            composeRule.onNodeWithTag("review_detail_provisional").assertTextEquals("暂定判断：认识")
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
            composeRule.onNodeWithTag("review_pending_exit_dialog").assertIsDisplayed()
            composeRule.onNodeWithTag("review_pending_exit_continue").performClick()
            composeRule.onNodeWithTag("review_detail_provisional").assertTextEquals("暂定判断：认识")
            composeRule.onNodeWithTag("review_detail_rate_forget").performScrollTo().performClick()
            composeRule.onNodeWithTag("review_detail_provisional").assertTextEquals("暂定判断：忘记")
            assertEquals(0, runBlocking { reviewEventDao.eventsForLexeme(lexemeId).size })
            composeRule.onNodeWithTag("review_detail_next").performScrollTo().performClick()
            composeRule.waitUntil(timeoutMillis = 10_000) {
                runBlocking { reviewEventDao.eventsForLexeme(lexemeId).size == 1 }
            }
            val result = runBlocking { reviewEventDao.eventsForLexeme(lexemeId).single() }
            assertEquals("KNOW", result.initialRating)
            assertEquals("FORGET", result.finalRating)
        } finally {
            if (trackId != 0L) {
                database.openHelper.writableDatabase.execSQL(
                    "DELETE FROM tracks WHERE id = ?",
                    arrayOf(trackId),
                )
            }
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM review_events WHERE lexemeId = ?",
                arrayOf(lexemeId),
            )
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM review_states WHERE lexemeId = ?",
                arrayOf(lexemeId),
            )
            database.openHelper.writableDatabase.execSQL(
                "DELETE FROM lexemes WHERE id = ?",
                arrayOf(lexemeId),
            )
        }
    }
}
