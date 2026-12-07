package com.lyricautopsy.app.review

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.StatusNotice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T11.6 review-write failure notice: the shared [StatusNotice] must render the
 * one-line message under [REVIEW_EVENT_WRITE_ERROR_TEST_TAG] and render nothing
 * for a null message (success / cleared). This test is the consumer that keeps
 * that tag from being a dead hook.
 */
@RunWith(AndroidJUnit4::class)
class ReviewEventWriteErrorBannerTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun aWriteFailureMessageIsVisibleWithTheEventTag() {
        composeRule.setContent {
            MaterialTheme {
                StatusNotice(
                    REVIEW_EVENT_WRITE_ERROR_MESSAGE,
                    REVIEW_EVENT_WRITE_ERROR_TEST_TAG,
                )
            }
        }

        composeRule.onNodeWithTag(REVIEW_EVENT_WRITE_ERROR_TEST_TAG).assertIsDisplayed()
        composeRule.onNodeWithText(REVIEW_EVENT_WRITE_ERROR_MESSAGE).assertIsDisplayed()
    }

    @Test
    fun aNullMessageRendersNoNotice() {
        composeRule.setContent {
            MaterialTheme {
                StatusNotice(null, REVIEW_EVENT_WRITE_ERROR_TEST_TAG)
            }
        }

        composeRule.onNodeWithTag(REVIEW_EVENT_WRITE_ERROR_TEST_TAG).assertDoesNotExist()
        composeRule.onNodeWithText(REVIEW_EVENT_WRITE_ERROR_MESSAGE).assertDoesNotExist()
    }
}
