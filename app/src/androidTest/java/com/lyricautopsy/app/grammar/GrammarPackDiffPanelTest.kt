package com.lyricautopsy.app.grammar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.library.GrammarPackDiffPanel
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The T14.12 panel is the only place a learner sees what a replacement will
 * change, so its tests pin the visible contract: each change category carries its
 * points (quotes included), both actions are reachable, an unchanged import says
 * so instead of showing three empty lists, and lines the pack does not mention
 * are reported as kept rather than as removals.
 *
 * The panel is pure presentation, so these tests pass a diff straight in — no
 * database, no session, no plan.
 */
@RunWith(AndroidJUnit4::class)
class GrammarPackDiffPanelTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun everyChangeCategoryAndBothActionsAreShown() {
        var confirmed = false
        var cancelled = false
        setPanel(
            diff = GrammarPackDiff(
                added = listOf(ref("en|Hello world again|1", "article", "again", order = 3)),
                removed = listOf(ref("en|Sing it one more time|1", "modal", "Sing it", order = 1)),
                replaced = listOf(
                    GrammarPointReplacement(
                        before = ref("en|Hello world again|1", "collocation", "world", order = 2, explanation = "old → "),
                        after = ref("en|Hello world again|1", "collocation", "world", order = 2, explanation = "new"),
                    ),
                ),
                unchangedCount = 1,
                untouchedLineCount = 0,
            ),
            onConfirm = { confirmed = true },
            onCancel = { cancelled = true },
        )

        composeRule.onNodeWithTag("grammar_diff_added")
            .assertIsDisplayed()
            .assertTextContains("again", substring = true)
            // The new hint's explanation, not just its quote and type.
            .assertTextContains("A point about again.", substring = true)
        composeRule.onNodeWithTag("grammar_diff_replaced")
            .assertIsDisplayed()
            .assertTextContains("world", substring = true)
            // Both sides of the change are readable: old wording → new wording.
            .assertTextContains("old → ", substring = true)
            .assertTextContains("new", substring = true)
        composeRule.onNodeWithTag("grammar_diff_removed")
            .assertIsDisplayed()
            .assertTextContains("Sing it", substring = true)
            // The hint being dropped is explained too, so the learner knows what
            // they would lose.
            .assertTextContains("A point about Sing it.", substring = true)
        composeRule.onNodeWithTag("grammar_diff_empty").assertDoesNotExist()

        composeRule.onNodeWithTag("grammar_diff_confirm").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("grammar_diff_cancel").assertIsDisplayed().performClick()
        assertTrue("确认替换 must reach the caller", confirmed)
        assertTrue("取消 must reach the caller", cancelled)
    }

    @Test
    fun anIdenticalImportSaysSoInsteadOfListingEmptyCategories() {
        setPanel(
            diff = GrammarPackDiff(
                added = emptyList(),
                removed = emptyList(),
                replaced = emptyList(),
                unchangedCount = 4,
                untouchedLineCount = 0,
            ),
        )

        composeRule.onNodeWithTag("grammar_diff_empty").assertIsDisplayed()
        composeRule.onNodeWithTag("grammar_diff_added").assertDoesNotExist()
        composeRule.onNodeWithTag("grammar_diff_replaced").assertDoesNotExist()
        composeRule.onNodeWithTag("grammar_diff_removed").assertDoesNotExist()
        composeRule.onNodeWithTag("grammar_diff_untouched").assertDoesNotExist()
        // Both actions stay reachable: an identical pack may still be re-imported.
        composeRule.onNodeWithTag("grammar_diff_confirm").assertIsDisplayed()
        composeRule.onNodeWithTag("grammar_diff_cancel").assertIsDisplayed()
    }

    @Test
    fun linesThePackDoesNotMentionAreReportedAsKept() {
        setPanel(
            diff = GrammarPackDiff(
                added = listOf(ref("en|Hello world again|1", "article", "again", order = 3)),
                removed = emptyList(),
                replaced = emptyList(),
                unchangedCount = 0,
                untouchedLineCount = 2,
            ),
        )

        composeRule.onNodeWithTag("grammar_diff_untouched")
            .assertIsDisplayed()
            .assertTextContains("2", substring = true)
        composeRule.onNodeWithTag("grammar_diff_removed").assertDoesNotExist()
    }

    private fun setPanel(
        diff: GrammarPackDiff,
        onConfirm: () -> Unit = {},
        onCancel: () -> Unit = {},
    ) {
        composeRule.setContent {
            MaterialTheme {
                GrammarPackDiffPanel(diff = diff, onConfirm = onConfirm, onCancel = onCancel)
            }
        }
    }

    private fun ref(
        lineKey: String,
        type: String,
        quote: String,
        order: Int,
        explanation: String = "A point about $quote.",
    ) = GrammarPointRef(
        lineKey = lineKey,
        pointKey = grammarPointKey(lineKey, type, quote, order),
        type = type,
        quote = quote,
        explanation = explanation,
        order = order,
    )
}
