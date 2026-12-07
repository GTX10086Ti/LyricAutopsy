package com.lyricautopsy.app

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.lyricautopsy.app.di.BaselineContentModule
import com.lyricautopsy.app.testing.FakeBaselineContentProvider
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
            .assert(hasText("学歌"))
            .assertIsDisplayed()
        composeRule.onNodeWithTag("destination_GlobalReview")
            .assert(hasText("背词"))
            .assertIsDisplayed()
    }

    @Test
    fun switchingDestinationUsesInjectedFakeContent() {
        composeRule.onNodeWithTag("destination_GlobalReview").performClick()
        composeRule.onNodeWithText(FakeBaselineContentProvider.REVIEW_SUMMARY)
            .assertIsDisplayed()
    }

    @Test
    fun searchIsReachableFromBothPrimaryDestinations() {
        composeRule.onNodeWithTag("open_search").assertIsDisplayed()

        composeRule.onNodeWithTag("destination_GlobalReview").performClick()
        composeRule.onNodeWithTag("open_search").assertIsDisplayed()
        composeRule.onNodeWithTag("open_search").performClick()

        composeRule.onNodeWithTag("search_query").assertIsDisplayed()
        composeRule.onNodeWithTag("search_hint").assertIsDisplayed()
        // Search hides the destination content while it is open.
        composeRule.onNodeWithText(FakeBaselineContentProvider.REVIEW_SUMMARY)
            .assertIsNotDisplayed()

        composeRule.activity.onBackPressedDispatcher.onBackPressed()
        composeRule.onNodeWithTag("search_query").assertIsNotDisplayed()
    }

    @Test
    fun audioImportEntryStaysInsideSongLearningDestination() {
        composeRule.onNodeWithTag("select_audio").assertIsDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsNotEnabled()

        composeRule.onNodeWithTag("destination_GlobalReview").performClick()

        composeRule.onNodeWithTag("select_audio").assertIsNotDisplayed()
        composeRule.onNodeWithTag("next_import_step").assertIsNotDisplayed()
    }
}
