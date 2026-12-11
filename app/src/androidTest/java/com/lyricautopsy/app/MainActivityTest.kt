package com.lyricautopsy.app

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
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
        composeRule.onNodeWithTag("migration_export_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_import_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("open_search").performClick()

        composeRule.onNodeWithTag("search_title").assertIsDisplayed()
        composeRule.onNodeWithTag("search_title").assert(isHeading())
        composeRule.onAllNodes(isHeading()).assertCountEquals(1)
        composeRule.onNodeWithTag("search_back").assertIsDisplayed()
        composeRule.onNodeWithTag("search_back").assert(hasText("返回"))
        composeRule.onNodeWithTag("destination_SongLearning").assertDoesNotExist()
        composeRule.onNodeWithTag("migration_export_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("migration_import_toggle").assertDoesNotExist()

        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        composeRule.onNodeWithTag("destination_SongLearning").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_export_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("migration_import_toggle").assertIsDisplayed()
    }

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
}
