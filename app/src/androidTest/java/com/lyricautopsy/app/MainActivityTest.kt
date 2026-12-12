package com.lyricautopsy.app

import android.os.ParcelFileDescriptor
import android.content.res.Configuration
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertEquals
import com.lyricautopsy.app.di.BaselineContentModule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
@UninstallModules(BaselineContentModule::class)
class MainActivityTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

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
    fun audioImportEntryStaysInsideSongLearningDestination() {
        composeRule.onNodeWithTag("audio_import_title").assert(isHeading())
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsNotEnabled()

        composeRule.onNodeWithTag("destination_GlobalReview").performClick()

        composeRule.onNodeWithTag("select_audio").assertIsNotDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsNotDisplayed()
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
                composeRule.onNodeWithTag("select_audio").performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag("next_import_step").performScrollTo().assertIsNotEnabled()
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
}
