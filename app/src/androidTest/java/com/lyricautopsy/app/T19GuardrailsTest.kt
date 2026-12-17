package com.lyricautopsy.app

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.grammar.GrammarPackState
import com.lyricautopsy.app.grammar.GrammarPackStateSource
import com.lyricautopsy.app.library.TrackLibrarySection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * T19 guardrails that the existing per-feature tests do not cover: the library
 * list must not re-observe per-track state on every recomposition, and every
 * per-track grammar/media state must be readable as text and actionable, not
 * only as a colour.
 */
@RunWith(AndroidJUnit4::class)
class T19GuardrailsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun recomposingTheLibraryDoesNotReobserveEachTracksGrammarState() {
        val source = CountingStateSource(GrammarPackState.READY)
        val items = (1L..3L).map { track(it, MediaHealthState.HEALTHY) }
        composeRule.setContent {
            // A library recomposes for reasons unrelated to the data (scrolling,
            // a sibling state change); each badge must reuse its remembered flow.
            var tick by remember { mutableIntStateOf(0) }
            MaterialTheme {
                Column {
                    Button(
                        onClick = { tick += 1 },
                        modifier = Modifier.testTag("force_recompose"),
                    ) {
                        Text("recompose")
                    }
                    // Reading the tick in this scope is what recomposes the
                    // library below, not only the button's own content.
                    Text("tick $tick", modifier = Modifier.testTag("recompose_marker"))
                    TrackLibrarySection(items = items, grammarStateSource = source)
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(3, source.observeCalls)

        repeat(3) {
            composeRule.onNodeWithTag("force_recompose").performClick()
            composeRule.waitForIdle()
        }

        assertEquals(3, source.observeCalls)
    }

    @Test
    fun grammarAndMediaStatesAreTextualAndActionable() {
        val source = object : GrammarPackStateSource {
            override fun observeState(trackId: Long): Flow<GrammarPackState> =
                flowOf(
                    when (trackId) {
                        1L -> GrammarPackState.READY
                        else -> GrammarPackState.STALE
                    },
                )
        }
        composeRule.setContent {
            MaterialTheme {
                TrackLibrarySection(
                    items = listOf(
                        track(1L, MediaHealthState.HEALTHY),
                        track(2L, MediaHealthState.STALE_PERMISSION),
                    ),
                    grammarStateSource = source,
                )
            }
        }

        // Wording, not colour: both grammar states are readable as text.
        composeRule.onNodeWithText("语法提示已就绪").assertIsDisplayed()
        composeRule.onNodeWithText("语法提示已过期（歌词已变化）").assertIsDisplayed()
        // A missing/unreadable audio source states its recovery step.
        composeRule.onNodeWithTag("library_media_unavailable_2")
            .assertTextEquals("音频不可用")
        composeRule.onNodeWithTag("relink_audio_2")
            .assertIsDisplayed()
            .assert(hasClickAction())
        // State changes are announced, so a screen reader does not miss them.
        composeRule.onNodeWithTag("grammar_state_badge_1").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        )
    }

    private class CountingStateSource(
        private val state: GrammarPackState,
    ) : GrammarPackStateSource {
        var observeCalls = 0
            private set

        override fun observeState(trackId: Long): Flow<GrammarPackState> {
            observeCalls += 1
            return flowOf(state)
        }
    }

    private fun track(trackId: Long, health: MediaHealthState) = LibraryTrack(
        trackId = trackId,
        externalUuid = "uuid-$trackId",
        title = "Song $trackId",
        artist = "Paper Satellites",
        durationMs = 200_000L,
        primaryLanguage = "en",
        sourceFingerprint = "fingerprint-$trackId",
        mediaHealthState = health.storageKey,
    )
}
