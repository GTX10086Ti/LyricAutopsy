package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 05: the practice context card shared by lexeme contexts and revealed
 * review answers stops its short auditions when the app leaves the foreground,
 * even while collapsed, and never stops the reader's current line.
 */
@RunWith(AndroidJUnit4::class)
class PracticeContextCardBackgroundDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val playback = FakePlayback()
    private lateinit var store: PracticePreferencesStore

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs: SharedPreferences = context.getSharedPreferences(
            "card_background_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        prefs.edit().clear().commit()
        store = SharedPreferencesPracticePreferencesStore(prefs)
    }

    @Test
    fun leavingForegroundStopsACollapsedCardsShortAudition() {
        val cardOwner = CardLifecycleOwner()
        val owner = setCardContent(cardOwner)
        composeRule.onNodeWithTag("card_practice_original").performClick()
        composeRule.waitForIdle()
        assertEquals(1, playback.requests.size)
        assertEquals(PlaybackPurpose.PRACTICE, playback.requests.last().purpose)

        composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()

        assertTrue("a short audition must not sound off screen", playback.stopCalls >= 1)
        assertEquals(PlaybackState.Idle, playback.state.value)
    }

    @Test
    fun leavingForegroundNeverStopsTheReadersCurrentLine() {
        val owner = setCardContent(CardLifecycleOwner(), initialActiveKey = "card")
        composeRule.onNodeWithTag("card_practice_original").performClick()
        composeRule.waitForIdle()
        // Model the reader's background-capable line taking over the preview.
        playback.state.value = PlaybackState.Previewing(
            lineId = 501L,
            loop = true,
            startMs = 1_000L,
            endMs = 3_000L,
            purpose = PlaybackPurpose.CURRENT_LINE,
        )
        composeRule.waitForIdle()

        composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.CREATED }
        composeRule.waitForIdle()

        assertEquals(0, playback.stopCalls)
        assertTrue(playback.state.value is PlaybackState.Previewing)
    }

    private class CardLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private fun setCardContent(
        owner: CardLifecycleOwner,
        initialActiveKey: String? = null,
    ): CardLifecycleOwner {
        composeRule.runOnUiThread { owner.registry.currentState = Lifecycle.State.RESUMED }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                MaterialTheme {
                    Box(Modifier.width(360.dp)) {
                        var activeKey by remember { mutableStateOf(initialActiveKey) }
                        PracticeContextCard(
                            line = cardLine(),
                            contextKey = "card",
                            uri = "content://media/t05-track",
                            audioAvailable = true,
                            playback = playback,
                            preferenceStore = store,
                            activePracticeKey = activeKey,
                            onRequestPracticeOwnership = { activeKey = it },
                            tagPrefix = "card",
                            trackDurationMs = 8_000L,
                        )
                    }
                }
            }
        }
        return owner
    }

    private fun cardLine() = LyricLineEntity(
        lyricLineId = 501L,
        trackId = 7L,
        lineOrder = 2,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = 2,
        rawText = "[00:01.00]Second line",
        startTimeMs = 1_000L,
        endTimeMs = 3_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = "Second line",
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private class FakePlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val requests = mutableListOf<PreviewRequest>()
        var stopCalls = 0
            private set

        override fun previewLine(request: PreviewRequest) {
            requests += request
            state.value = PlaybackState.Previewing(
                lineId = request.lineId,
                loop = request.loop,
                startMs = request.startMs,
                endMs = request.endMs,
                purpose = request.purpose,
                speed = request.speed,
                repeatCount = request.repeatCount,
                totalPasses = request.totalPasses,
                gapMs = request.gapMs,
            )
        }

        override fun previewLine(
            trackId: Long,
            uri: String,
            lineId: Long,
            startMs: Long,
            endMs: Long,
            loop: Boolean,
        ) {
            previewLine(
                PreviewRequest(
                    trackId = trackId,
                    lineId = lineId,
                    uri = uri,
                    startMs = startMs,
                    endMs = endMs,
                    loop = loop,
                ),
            )
        }

        override fun stopPreview() {
            stopCalls += 1
            state.value = PlaybackState.Idle
        }

        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = false
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}
