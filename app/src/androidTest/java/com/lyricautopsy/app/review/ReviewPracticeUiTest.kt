package com.lyricautopsy.app.review

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LibraryTrack
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_REVIEW
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.data.UserOverrideField
import com.lyricautopsy.app.library.PracticeLayout
import com.lyricautopsy.app.library.PracticePreferencesStore
import com.lyricautopsy.app.library.PracticeWordTiming
import com.lyricautopsy.app.library.PracticeWordTimingSource
import com.lyricautopsy.app.library.SharedPreferencesPracticePreferencesStore
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.testing.FakePracticeClipDao
import com.lyricautopsy.app.usercontent.LexemeUserContent
import com.lyricautopsy.app.usercontent.UserContentRepository
import com.lyricautopsy.app.usercontent.UserContentRestoreResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.lyricautopsy.app.playback.BoundaryAuditionScheduler
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 08: practice on a revealed review answer must never become a review
 * decision. The seams are the review shell, the requested playback and the
 * single final result callback.
 */
@RunWith(AndroidJUnit4::class)
class ReviewPracticeUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val repository = FakeReviewRepository()
    private val playback = FakePracticePlayback()

    private val results = mutableListOf<ReviewFinalResult>()
    private val userContent = CountingUserContentRepository()
    private lateinit var store: PracticePreferencesStore
    private var clock = 1_000L

    @Before
    fun seed() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs: SharedPreferences = context.getSharedPreferences(
            "review_practice_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        prefs.edit().clear().commit()
        store = SharedPreferencesPracticePreferencesStore(prefs)
        repository.contexts.value = listOf(
            context(
                occurrenceId = 301L,
                lexemeId = 3L,
                trackId = 10L,
                lyricLineId = 501L,
                title = "Earlier Song",
                lineText = "Let the last note linger.",
                startMs = 2_000L,
                endMs = 4_000L,
            ),
            context(
                occurrenceId = 302L,
                lexemeId = 3L,
                trackId = 20L,
                lyricLineId = 601L,
                title = "Chosen Song",
                lineText = "Here we linger in the rain.",
                startMs = 7_200L,
                endMs = 10_800L,
            ),
        )
    }

    @Test
    fun recallStaysClueFreeAndChosenContextDrivesTheEditor() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()

        // AC1: no practice affordance before the answer is revealed.
        composeRule.onNodeWithTag("review_recall_lexeme").assertIsDisplayed()
        composeRule.onNodeWithTag("review302_practice_expand").assertDoesNotExist()
        composeRule.onNodeWithText("Here we linger in the rain.").assertDoesNotExist()
        assertEquals(0, playback.requests.size)

        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_context_302").assertIsDisplayed()
        composeRule.onNodeWithTag("review302_practice_expand").performClick()

        // AC1: the editor belongs to the chosen occurrence's song and original
        // lyric line even though another song was opened earlier in this test.
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_editor_2"))
        composeRule.onNodeWithTag("review302_practice_editor_2").assertIsDisplayed()
        composeRule.onNodeWithTag("review302_practice_start_time_input")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("review302_practice_audition")
            .assertIsDisplayed().performClick()
        val practice = playback.requests.last()
        assertEquals(20L, practice.trackId)
        assertEquals(601L, practice.lineId)
        assertEquals(7_200L, practice.startMs)
        assertEquals(10_800L, practice.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, practice.purpose)
        assertEquals(0, results.size)
    }

    @Test
    fun reviewContextUsesTheSharedLayoutAndSwitchingKeepsTheExactDraft() {
        store.setLayout(PracticeLayout.COMPACT)
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review302_practice_expand").performClick()

        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_layout_selector"))
        composeRule.onNodeWithTag("review302_practice_layout_selector")
            .assertTextContains("紧凑滑杆", substring = true)
        composeRule.onNodeWithTag("review302_practice_end_time").performClick()
        composeRule.onNodeWithTag("review302_practice_plus").performClick()
        composeRule.onNodeWithTag("review302_practice_end_time_input")
            .assertTextContains("00:11.000")

        composeRule.onNodeWithTag("review302_practice_layout_selector").performClick()
        composeRule.onNodeWithTag("review302_practice_layout_option_waveform").performClick()
        composeRule.onNodeWithTag("review302_practice_editor_2").assertIsDisplayed()
        composeRule.onNodeWithTag("review302_practice_start_time_input")
            .assertTextContains("00:07.200")
        composeRule.onNodeWithTag("review302_practice_end_time_input")
            .assertTextContains("00:11.000")
        assertEquals(PracticeLayout.WAVEFORM, store.preferences.value.layout)
        assertEquals(0, results.size)
    }

    @Test
    fun savingFromRevealedAnswerPersistsSelectedTextWithoutSubmittingRating() {
        val clipDao = FakePracticeClipDao()
        setHome(clipDao = clipDao)
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review302_practice_expand").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_save"))
        composeRule.onNodeWithTag("review302_practice_save").performClick()
        composeRule.onNodeWithTag("review302_practice_save_dialog").assertIsDisplayed()
        // The occurrence's sung text is the editable suggestion.
        composeRule.onNodeWithTag("review302_practice_save_name").assertTextContains("linger")
        composeRule.onNodeWithTag("review302_practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("review302_practice_save_name").performTextInput("linger tail")
        composeRule.onNodeWithTag("review302_practice_save_confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(1, clipDao.all.size)
        val saved = clipDao.all.single()
        assertEquals(20L, saved.trackId)
        assertEquals(601L, saved.lyricLineId)
        assertEquals(302L, saved.occurrenceId)
        assertEquals("linger", saved.selectedText)
        assertEquals(7_200L, saved.startMs)
        assertEquals(10_800L, saved.endMs)
        assertEquals("linger tail", saved.name)
        assertEquals(PRACTICE_CLIP_SOURCE_REVIEW, saved.source)
        // Saving is practice, not a judgement: the pending rating is untouched.
        assertEquals(0, results.size)
        assertEquals(0, userContent.familiarityWrites)
        composeRule.onNodeWithTag("review_detail_provisional").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_pending_note").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun movingBetweenContextsStopsAudioAndOriginalLineUsesTheWholeNormalizedRange() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        composeRule.onNodeWithTag("review302_practice_expand").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_audition"))
        composeRule.onNodeWithTag("review302_practice_audition").performClick()
        val stopsBeforeSwitch = playback.stopCalls
        composeRule.onNodeWithTag("review301_practice_expand").performClick()
        assertTrue(playback.stopCalls > stopsBeforeSwitch)

        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review301_practice_editor_2"))
        composeRule.onNodeWithTag("review301_practice_editor_2").assertIsDisplayed()
        composeRule.onAllNodesWithTag("review_context_play")[0].performScrollTo().performClick()
        val original = playback.requests.last()
        assertEquals(10L, original.trackId)
        assertEquals(501L, original.lineId)
        assertEquals(2_000L, original.startMs)
        assertEquals(4_000L, original.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, original.purpose)
        assertEquals(1f, original.speed)
        assertEquals(1, original.repeatCount)
        composeRule.onAllNodesWithTag("review_context_line")[0]
            .assertTextEquals("Let the last note linger.")

        // AC2: the provisional judgement and the pending-note wording survive
        // practice and a context change.
        composeRule.onNodeWithTag("review_detail_provisional")
            .performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("review_detail_pending_note")
            .performScrollTo().assertIsDisplayed()
        assertEquals(0, results.size)
    }

    @Test
    fun settingsCancellationAndAdvanceRecordOneFinalRatingWithoutTouchingFamiliarity() {
        setHome()
        composeRule.onNodeWithTag("review_start_en").performClick()
        clock = 2_500L
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review302_practice_expand").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_audition"))
        composeRule.onNodeWithTag("review302_practice_audition").performClick()

        // Global controls act on the shared preference store only.
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_speed_0.5"))
        composeRule.onNodeWithTag("review302_practice_speed_0.5").performClick()
        assertEquals(0.5f, store.preferences.value.speed)
        composeRule.onNodeWithTag("review302_practice_settings_entry_editor")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_settings_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_settings_done").performClick()
        assertEquals(0, results.size)

        // Changing the judgement after practice still decides the final value.
        clock = 4_000L
        composeRule.onNodeWithTag("review_detail_rate_forget")
            .performScrollTo().performClick()
        val stopsBeforeAdvance = playback.stopCalls
        clock = 5_500L
        composeRule.onNodeWithTag("review_detail_next")
            .performScrollTo().performClick()

        assertEquals(1, results.size)
        assertEquals(ReviewRating.FUZZY, results.first().initialRating)
        assertEquals(ReviewRating.FORGET, results.first().finalRating)
        assertEquals(1_500L, results.first().responseTimeMs)
        assertTrue(playback.stopCalls > stopsBeforeAdvance)
        assertEquals(0, userContent.familiarityWrites)
        assertEquals(0, userContent.setCalls)
        // Exactly one advance: the queue now sits on the second English card.
        composeRule.onNodeWithTag("review_recall_lexeme").assertTextEquals("linger")
        composeRule.onNodeWithTag("review_recall_progress")
            .assertTextEquals("第 2 / 3 词条")
    }

    @Test
    fun practiceControlsReachTheEditorAt360DpAndOnePointThreeText() {
        setHome(narrowAndLargeText = true)
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_know").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_expand"))
        composeRule.onNodeWithTag("review302_practice_expand").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_audition"))
        composeRule.onNodeWithTag("review302_practice_audition")
            .performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_stop_practice_2"))
        composeRule.onNodeWithTag("review302_stop_practice_2").performClick()
        assertEquals(0, results.size)
    }

    @Test
    fun wordSelectionOnARevealedAnswerKeepsItsAuditionAndDraftAcrossLayouts() {
        store.setLayout(PracticeLayout.WORDS)
        setHome(
            wordTimings = listOf(
                PracticeWordTiming(8, 14, 7_945L, 8_625L, source = "增强 LRC"),
            ),
        )
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_expand"))
        composeRule.onNodeWithTag("review302_practice_expand").performClick()

        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_word_2"))
        composeRule.onNodeWithTag("review302_practice_word_2").performClick()
        composeRule.waitForIdle()
        val request = playback.requests.last()
        assertEquals(601L, request.lineId)
        assertEquals(7_945L, request.startMs)
        assertEquals(8_625L, request.endMs)
        assertEquals(PlaybackPurpose.PRACTICE, request.purpose)
        composeRule.onNodeWithTag("review302_practice_words_hint")
            .assertTextContains("再选一个词，或再次点选结束", substring = true)

        val requestsBeforeSwitch = playback.requests.size
        val stopsBeforeSwitch = playback.stopCalls
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_layout_selector"))
        composeRule.onNodeWithTag("review302_practice_layout_selector").performClick()
        composeRule.onNodeWithTag("review302_practice_layout_option_compact").performClick()
        composeRule.waitForIdle()
        assertTrue("layout switch stops the review audition", playback.stopCalls > stopsBeforeSwitch)
        assertEquals(requestsBeforeSwitch, playback.requests.size)
        composeRule.onNodeWithTag("review302_practice_start_time_input")
            .assertTextContains("00:07.945", substring = true)
        composeRule.onNodeWithTag("review302_practice_end_time_input")
            .assertTextContains("00:08.625", substring = true)

        composeRule.onNodeWithTag("review302_practice_layout_selector").performClick()
        composeRule.onNodeWithTag("review302_practice_layout_option_words").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review302_practice_words_hint")
            .assertTextContains("再选一个词，或再次点选结束", substring = true)
        assertEquals(0, results.size)
    }

    /**
     * Ticket 36: the revealed review card uses the chosen occurrence's own
     * recording duration. A word timed past it is explained, changes neither
     * A/B nor the pending rating and sends no playback request (P11, P20).
     */
    @Test
    fun revealedAnswerWordBeyondTheChosenRecordingIsBlocked() {
        store.setLayout(PracticeLayout.WORDS)
        setHome(
            library = flowOf(
                listOf(libraryTrack(10L, 8_000L), libraryTrack(20L, 8_000L)),
            ),
            wordTimings = listOf(
                PracticeWordTiming(8, 14, 12_000L, 13_000L, source = "外部标注"),
            ),
        )
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_expand"))
        composeRule.onNodeWithTag("review302_practice_expand").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_word_2"))
        playback.requests.clear()

        composeRule.onNodeWithTag("review302_practice_word_2").performClick()
        composeRule.waitForIdle()

        assertEquals(0, playback.requests.size)
        composeRule.onNodeWithTag("review302_practice_words_hint")
            .assertTextContains("超出当前录音时长", substring = true)
        assertEquals("practice never records a judgement", 0, results.size)
    }

    /** Ticket 31: the same explicit choice works on a revealed answer. */
    @Test
    fun revealedAnswerCanChooseACompetingTimingWithoutSubmittingARating() {
        store.setLayout(PracticeLayout.WORDS)
        setHome(
            wordTimings = listOf(
                PracticeWordTiming(8, 14, 7_945L, 8_625L, source = "增强 LRC", candidateId = "primary"),
                PracticeWordTiming(
                    8, 14, 7_900L, 8_700L, estimated = true,
                    source = "外部标注", candidateId = "alternative",
                ),
            ),
        )
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_expand"))
        composeRule.onNodeWithTag("review302_practice_expand").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_word_2"))
        composeRule.onNodeWithTag("review302_practice_word_2").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("review302_practice_word_candidate_detail_0")
            .performScrollTo()
            .assertTextContains("00:07.900", substring = true)
            .assertTextContains("外部标注", substring = true)
            .assertTextContains("估计", substring = true)
        playback.requests.clear()
        composeRule.onNodeWithTag("review302_practice_word_candidate_0").performClick()
        composeRule.waitForIdle()
        assertEquals(7_900L, playback.requests.last().startMs)
        assertEquals(PlaybackPurpose.AUDITION, playback.requests.last().purpose)
        composeRule.onNodeWithTag("review302_practice_start_time_input")
            .assertTextContains("00:07.945", substring = true)

        composeRule.onNodeWithTag("review302_practice_word_candidate_choose_0")
            .performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("review302_practice_start_time_input")
            .assertTextContains("00:07.900", substring = true)
        composeRule.onNodeWithTag("review302_practice_end_time_input")
            .assertTextContains("00:08.700", substring = true)
        playback.requests.clear()
        composeRule.onNodeWithTag("review302_practice_audition")
            .performScrollTo().performClick()
        assertEquals(7_900L, playback.requests.last().startMs)
        assertEquals(8_700L, playback.requests.last().endMs)
        assertEquals(0, results.size)
    }

    /**
     * Ticket 29: two revealed contexts share the same lyric text but carry
     * different original LRC timings. Each card must recover its own second
     * "go", use its own recording and leave the recall prompt and pending
     * judgement untouched (P09, P10).
     */
    @Test
    fun revealedAnswerKeepsEachSongsOwnSecondGoTimingAndItsPendingJudgement() {
        store.setLayout(com.lyricautopsy.app.library.PracticeLayout.WORDS)
        repository.contexts.value = listOf(
            goContext(
                occurrenceId = 401L, trackId = 10L, lyricLineId = 501L,
                title = "Song A", startMs = 12_500L, endMs = 14_500L,
                rawStartTimeMs = 12_500L, inlineTimingMs = "12500,12850,13300",
            ),
            goContext(
                occurrenceId = 402L, trackId = 20L, lyricLineId = 601L,
                title = "Song B", startMs = 22_500L, endMs = 24_500L,
                rawStartTimeMs = 22_500L, inlineTimingMs = "22500,22850,23300",
            ),
        )

        setHome(wordTimingSource = com.lyricautopsy.app.library.EnhancedLrcWordTimingSource)
        composeRule.onNodeWithTag("review_start_en").performClick()
        // The recall page shows no lyric and no practice affordance.
        composeRule.onNodeWithTag("review_recall_lexeme").assertIsDisplayed()
        composeRule.onNodeWithTag("review401_practice_expand").assertDoesNotExist()
        composeRule.onNodeWithText("go go home").assertDoesNotExist()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        fun tapSecondGoAndAssert(occurrenceId: Long, trackId: Long, lineId: Long, start: Long) {
            val expandTag = "review${occurrenceId}_practice_expand"
            composeRule.onNodeWithTag(expandTag).performScrollTo().performClick()
            composeRule.waitForIdle()
            val wordTag = "review${occurrenceId}_practice_word_1"
            composeRule.onNodeWithTag("review_detail").performScrollToNode(hasTestTag(wordTag))
            composeRule.onNodeWithTag(wordTag).assertTextContains("go", substring = true)
            composeRule.onNodeWithTag(wordTag).performClick()
            composeRule.waitForIdle()
            val request = playback.requests.last()
            assertEquals(trackId, request.trackId)
            assertEquals(lineId, request.lineId)
            assertEquals(start, request.startMs)
            assertEquals(start + 450L, request.endMs)
            assertEquals(PlaybackPurpose.PRACTICE, request.purpose)
        }

        tapSecondGoAndAssert(401L, 10L, 501L, 12_850L)
        tapSecondGoAndAssert(402L, 20L, 601L, 22_850L)

        assertEquals("practice never records a judgement", 0, results.size)
        assertEquals(0, userContent.familiarityWrites)
    }

    /**
     * Ticket 37 / P09, P10: a collapsed context card starting 原句 must cancel
     * another card's queued boundary audition, without touching the parked
     * song or the provisional judgement. A fresh edit on the first card still
     * auditions once after its own debounce.
     */
    @Test
    fun aCollapsedContextOriginalPlaybackCancelsAnotherCardsPendingAudition() {
        // Controlled clock: a 60 s debounce keeps card A's audition pending
        // until the handoff, so no real sleep is required.
        val audition = BoundaryAuditionScheduler(debounceMs = 60_000L)
        playback.mainPosition = 9_876L
        setHome(audition = audition)
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        // Card A (song 10) expanded: nudge the end to queue an audition.
        composeRule.onNodeWithTag("review301_practice_expand")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("review301_practice_end_time").performClick()
        composeRule.onNodeWithTag("review301_practice_plus").performClick()
        assertTrue(audition.hasPending())
        val staleToken = audition.pendingToken()!!
        playback.requests.clear()

        // Card B (song 20) stays collapsed and presses 原句. Contexts are
        // ordered by trackId, so index 1 is occurrence 302 / track 20.
        composeRule.onAllNodesWithTag("review_context_play")[1]
            .performScrollTo().performClick()
        composeRule.waitForIdle()

        // A's queued audition is invalidated before B's request goes out.
        assertFalse(audition.hasPending())
        assertNull(audition.consume(staleToken, Long.MAX_VALUE))
        assertEquals(1, playback.requests.size)
        val b = playback.requests.single()
        assertEquals(20L, b.trackId)
        assertEquals(601L, b.lineId)
        assertEquals(7_200L, b.startMs)
        assertEquals(10_800L, b.endMs)
        assertFalse(b.loop)
        assertEquals(PlaybackPurpose.PRACTICE, b.purpose)

        // Parked song stays paused at its original position; rating stays pending.
        assertEquals(9_876L, playback.mainPosition)
        assertEquals(0, results.size)
        assertEquals(0, userContent.familiarityWrites)
        composeRule.onNodeWithTag("review_detail_pending_note")
            .performScrollTo().assertIsDisplayed()

        // Return to A: a fresh edit queues a new, live audition token even
        // though the previous card's cleanup already ran.
        composeRule.onNodeWithTag("review301_practice_end_time")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("review301_practice_plus").performClick()
        val freshToken = audition.pendingToken()!!
        assertTrue(freshToken != staleToken)
        assertNotNull(audition.consume(freshToken, Long.MAX_VALUE))
        assertEquals(0, results.size)
    }

    /**
     * Ticket 37 / P08, P09: a collapsed context card starting 单句循环 with a
     * finite plan and a speaking gap cancels another card's pending audition.
     * Only the loop's planned passes play; stopping in the gap leaves both
     * cards quiet even after the clock advances past the old audition deadline.
     */
    @Test
    fun aCollapsedContextLoopCancelsPendingAuditionAndStopKeepsBothQuiet() {
        val audition = BoundaryAuditionScheduler(debounceMs = 60_000L)
        store.setSpeed(0.5f)
        store.setRepeatCount(3)
        store.setGapMs(-1L)
        setHome(audition = audition)
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()

        // Card A (context 301) expanded: nudge the end to queue an audition.
        composeRule.onNodeWithTag("review301_practice_expand")
            .performScrollTo().performClick()
        composeRule.onNodeWithTag("review301_practice_end_time").performClick()
        composeRule.onNodeWithTag("review301_practice_plus").performClick()
        assertTrue(audition.hasPending())
        val staleToken = audition.pendingToken()!!
        playback.requests.clear()

        // Card B (context 302) stays collapsed and starts 单句循环.
        composeRule.onNodeWithTag("review302_practice_loop_line")
            .performScrollTo().performClick()
        composeRule.waitForIdle()

        assertFalse(audition.hasPending())
        assertNull(audition.consume(staleToken, Long.MAX_VALUE))
        assertEquals(1, playback.requests.size)
        val loop = playback.requests.single()
        assertEquals(20L, loop.trackId)
        assertEquals(601L, loop.lineId)
        assertEquals(7_200L, loop.startMs)
        assertEquals(10_800L, loop.endMs)
        assertTrue(loop.loop)
        assertEquals(0.5f, loop.speed)
        assertEquals(3, loop.repeatCount)
        assertEquals(-1L, loop.gapMs)
        assertEquals(0, results.size)

        // Publish a speaking gap for B's line, then stop it there.
        composeRule.runOnIdle {
            playback.state.value = PlaybackState.Previewing(
                lineId = 601L,
                loop = true,
                startMs = 7_200L,
                endMs = 10_800L,
                purpose = PlaybackPurpose.PRACTICE,
                speed = 0.5f,
                repeatCount = 3,
                pass = 2,
                totalPasses = 3,
                waiting = true,
                gapWaitMs = 7_200L,
                gapMs = -1L,
            )
        }
        composeRule.waitForIdle()
        playback.requests.clear()
        val stopCallsBefore = playback.stopCalls
        composeRule.onAllNodesWithTag("review_context_play")[1]
            .performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(playback.stopCalls > stopCallsBefore)
        assertTrue("stopping never queues another pass", playback.requests.isEmpty())
        assertFalse(audition.hasPending())
        assertNull(audition.consume(staleToken, Long.MAX_VALUE))
        assertEquals(0, results.size)
    }

    /** Ticket 32 / P06, P07, P10, P11, P20. */
    @Test
    fun chosenRecordingBoundsTheContextEditorWithoutTouchingTheParkedSong() {
        val clipDao = FakePracticeClipDao()
        // This test drives playback.mainPosition/state by hand to verify that
        // marking and full-scale editing use the chosen song (20) rather than
        // the parked song (10). Boundary auto-auditions would asynchronously
        // replace PlayingMain with Previewing and hide the marker controls, so
        // keep them off; audition timing is not under test here.
        store.setAutoAudition(false)
        playback.mainPosition = 4_000L
        playback.mainDuration = 8_000L
        playback.state.value = PlaybackState.PlayingMain(10L, 4_000L)
        setHome(
            clipDao = clipDao,
            library = flowOf(
                listOf(
                    libraryTrack(10L, 8_000L),
                    libraryTrack(20L, 40_000L),
                ),
            ),
        )
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review302_practice_expand").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_full_range"))

        // The 8 s parked song must not cap the 40 s chosen recording.
        composeRule.onNodeWithTag("review302_practice_full_range")
            .assertTextEquals("全曲范围").performClick()
            .assertTextEquals("回到本句")
        fun setEnd(value: String) {
            val tag = "review302_practice_end_time_input"
            composeRule.onNodeWithTag("review_detail").performScrollToNode(hasTestTag(tag))
            composeRule.onNodeWithTag(tag).performClick()
            composeRule.onNodeWithTag(tag).performTextClearance()
            composeRule.onNodeWithTag(tag).performTextInput(value)
            composeRule.onNodeWithTag(tag).performImeAction()
            composeRule.waitForIdle()
        }
        setEnd("39.000")
        composeRule.onNodeWithTag("review302_practice_start_time_input")
            .assertTextContains("00:07.200")
        composeRule.onNodeWithTag("review302_practice_end_time_input")
            .assertTextContains("00:39.000")
        composeRule.onNodeWithTag("review302_practice_end_time").assertIsSelected()

        // Returning to the local scale keeps A/B, focus and the parked song.
        composeRule.onNodeWithTag("review302_practice_full_range")
            .performScrollTo().performClick().assertTextEquals("全曲范围")
        composeRule.onNodeWithTag("review302_practice_start_time_input")
            .assertTextContains("00:07.200")
        composeRule.onNodeWithTag("review302_practice_end_time_input")
            .assertTextContains("00:39.000")
        composeRule.onNodeWithTag("review302_practice_end_time").assertIsSelected()
        assertEquals(PlaybackState.PlayingMain(10L, 4_000L), playback.state.value)
        assertEquals(4_000L, playback.mainPositionMs())

        // An end beyond the chosen recording is rejected; minimum length holds.
        setEnd("41.000")
        composeRule.onNodeWithTag("review302_practice_time_error")
            .assertTextContains("时间不能超过音频时长", substring = true)
        assertEquals(39_000L, endpointMs("review302_practice_end_time"))

        // Marking uses the chosen song's clock, not the main player's duration.
        playback.mainPosition = 41_000L
        playback.state.value = PlaybackState.PlayingMain(20L, 41_000L)
        composeRule.onNodeWithTag("review302_practice_mark_b").performScrollTo().performClick()
        composeRule.onNodeWithTag("review302_practice_mark_error")
            .assertTextContains("标记超出音频时长", substring = true)
        playback.mainPosition = 7_230L
        playback.state.value = PlaybackState.PlayingMain(20L, 7_230L)
        composeRule.onNodeWithTag("review302_practice_mark_b").performClick()
        composeRule.onNodeWithTag("review302_practice_mark_error")
            .assertTextContains("终点需比起点至少晚", substring = true)
        playback.mainPosition = 12_345L
        playback.state.value = PlaybackState.PlayingMain(20L, 12_345L)
        composeRule.onNodeWithTag("review302_practice_mark_b").performClick()
        assertEquals(12_345L, endpointMs("review302_practice_end_time"))
        assertEquals(12_345L, playback.mainPositionMs())

        // Saving persists the exact marked range without changing review state.
        composeRule.onNodeWithTag("review302_practice_save").performScrollTo().performClick()
        composeRule.onNodeWithTag("review302_practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("review302_practice_save_name").performTextInput("full scale")
        composeRule.onNodeWithTag("review302_practice_save_confirm").performClick()
        composeRule.waitForIdle()
        val saved = clipDao.all.single()
        assertEquals(7_200L, saved.startMs)
        assertEquals(12_345L, saved.endMs)
        assertEquals(0, results.size)
    }

    /**
     * Ticket 34: the context card's 全曲范围 control keeps a 48 dp target at a
     * narrow window with enlarged text, exactly like the lyric row's sibling
     * control, and still toggles its own label without recording a judgement.
     */
    @Test
    fun contextCardFullRangeControlKeepsA48DpTargetAtNarrowLargeText() {
        playback.mainPosition = 4_000L
        playback.mainDuration = 8_000L
        playback.state.value = PlaybackState.PlayingMain(10L, 4_000L)
        setHome(
            narrowAndLargeText = true,
            library = flowOf(
                listOf(
                    libraryTrack(10L, 8_000L),
                    libraryTrack(20L, 40_000L),
                ),
            ),
        )
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review302_practice_expand"))
        composeRule.onNodeWithTag("review302_practice_expand").performClick()
        composeRule.waitForIdle()

        val tag = "review302_practice_full_range"
        composeRule.onNodeWithTag("review_detail").performScrollToNode(hasTestTag(tag))
        val node = composeRule.onNodeWithTag(tag).fetchSemanticsNode()
        assertTrue(
            "$tag is ${node.boundsInRoot.width}px x ${node.boundsInRoot.height}px, " +
                "expected at least 48dp x 48dp",
            node.boundsInRoot.width >= 48f - 0.5f && node.boundsInRoot.height >= 48f - 0.5f,
        )

        composeRule.onNodeWithTag(tag)
            .assertTextEquals("全曲范围").performClick()
            .assertTextEquals("回到本句")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(tag)
            .performClick()
            .assertTextEquals("全曲范围")
        composeRule.waitForIdle()
        assertEquals("practice never records a judgement", 0, results.size)
    }

    private fun endpointMs(tag: String): Long = composeRule.onNodeWithTag(tag)
        .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        .current.toLong()

    private fun setHome(
        narrowAndLargeText: Boolean = false,
        clipDao: com.lyricautopsy.app.data.PracticeClipDao? = null,
        wordTimings: List<PracticeWordTiming> = emptyList(),
        wordTimingSource: PracticeWordTimingSource? = null,
        library: Flow<List<LibraryTrack>>? = null,
        audition: BoundaryAuditionScheduler? = null,
    ) {
        val media = FakeMedia(repository.contexts.value)
        composeRule.setContent {
            val screen: @Composable () -> Unit = {
                MaterialTheme {
                    ReviewHomeScreen(
                        repository = repository,
                        userContentRepository = userContent,
                        mediaSourceDataSource = media,
                        playback = playback,
                        practicePreferencesStore = store,
                        practiceClipDao = clipDao,
                        practiceWordTimingSource = wordTimingSource
                            ?: PracticeWordTimingSource { wordTimings },
                        now = { clock },
                        onFinalResult = { results += it },
                        library = library,
                        boundaryAuditionScheduler = audition,
                    )
                }
            }
            if (narrowAndLargeText) {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1.3f)) {
                    Box(Modifier.width(360.dp).height(640.dp)) { screen() }
                }
            } else {
                screen()
            }
        }
        composeRule.waitForIdle()
    }
}

private fun libraryTrack(trackId: Long, durationMs: Long) = LibraryTrack(
    trackId = trackId,
    externalUuid = "uuid-$trackId",
    title = "Song $trackId",
    artist = "Artist",
    durationMs = durationMs,
    primaryLanguage = "en",
    isMixedLanguage = false,
    sourceFingerprint = "fingerprint-$trackId",
    mediaHealthState = MediaHealthState.HEALTHY.storageKey,
    audioLocator = null,
)

/** Ticket 29: the second "go" of the research fixture, per song. */
private fun goContext(
    occurrenceId: Long,
    trackId: Long,
    lyricLineId: Long,
    title: String,
    startMs: Long,
    endMs: Long,
    rawStartTimeMs: Long,
    inlineTimingMs: String,
): ReviewLexemeContext = ReviewLexemeContext(
    occurrenceId = occurrenceId,
    lexemeId = 3L,
    lyricLineId = lyricLineId,
    lineOrder = 3,
    languageTag = "en",
    surface = "go",
    utf16Start = 3,
    utf16End = 5,
    normalizedForm = "go",
    displayForm = "go",
    partOfSpeech = "verb",
    ipa = null,
    reading = null,
    baseMeaning = "去",
    meaningSource = "DICTIONARY",
    contextualMeaning = null,
    provenance = "DICTIONARY",
    lineText = "go go home",
    lineStartMs = startMs,
    lineEndMs = endMs,
    lineRawText = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home",
    lineRawStartMs = rawStartTimeMs,
    lineRawEndMs = null,
    lineInlineTimingMs = inlineTimingMs,
    lineTimingSource = com.lyricautopsy.app.data.LyricTimingSource.DERIVED.storageKey,
    trackId = trackId,
    trackTitle = title,
)

private fun context(
    occurrenceId: Long,
    lexemeId: Long,
    trackId: Long,
    lyricLineId: Long,
    title: String,
    lineText: String,
    startMs: Long,
    endMs: Long,
): ReviewLexemeContext = ReviewLexemeContext(
    occurrenceId = occurrenceId,
    lexemeId = lexemeId,
    lyricLineId = lyricLineId,
    lineOrder = 2,
    languageTag = "en",
    surface = "linger",
    utf16Start = lineText.indexOf("linger").coerceAtLeast(0),
    utf16End = lineText.indexOf("linger").coerceAtLeast(0) + "linger".length,
    normalizedForm = "linger",
    displayForm = "linger",
    partOfSpeech = "verb",
    ipa = "/ˈlɪŋɡəz/",
    reading = null,
    baseMeaning = "徘徊",
    meaningSource = "DICTIONARY",
    contextualMeaning = null,
    provenance = "DICTIONARY",
    lineText = lineText,
    lineStartMs = startMs,
    lineEndMs = endMs,
    trackId = trackId,
    trackTitle = title,
)

private class FakeMedia(
    contexts: List<ReviewLexemeContext>,
) : TrackMediaSourceDataSource {
    private val sources = contexts.associate { row ->
        row.trackId to MediaSourceEntity(
            trackId = row.trackId,
            sourceKind = "LOCAL_FILE",
            locator = "content://audio/${row.trackId}",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "GRANTED",
            permissionDetail = null,
            createdAt = 0L,
        )
    }

    override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
        flowOf(sources[trackId])
}

private class FakePracticePlayback : PlaybackController {
    override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
    val requests = mutableListOf<PreviewRequest>()
    var stopCalls = 0
    var mainPosition = 0L
    var mainDuration = 8_000L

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
    ) = previewLine(PreviewRequest(trackId, lineId, uri, startMs, endMs, loop))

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
    override fun mainPositionMs(): Long = mainPosition
    override fun mainDurationMs(): Long = mainDuration
    override fun previewPositionMs(): Long? = null
    override fun isMainPlaying(): Boolean = false
    override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
    override fun lastPreviewEndPositionMs(): Long? = null
    override fun setVolume(volume: Float) = Unit
}

/** Counts writes practice must never make as a side effect. */
private class CountingUserContentRepository : UserContentRepository {
    var familiarityWrites = 0
    var setCalls = 0

    override fun observeContent(lexemeId: Long): Flow<LexemeUserContent?> = flowOf(null)
    override fun observeTags(lexemeId: Long): Flow<List<String>> = flowOf(emptyList())
    override fun observeOverride(lexemeId: Long, field: UserOverrideField): Flow<String?> = flowOf(null)
    override fun observeHiddenLexemeIds(trackId: Long): Flow<Set<Long>> = flowOf(emptySet())
    override fun observeTrackUserContent(trackId: Long): Flow<Map<Long, LexemeUserContent>> =
        flowOf(emptyMap())
    override suspend fun setNote(lexemeId: Long, note: String?) {
        setCalls += 1
    }
    override suspend fun setFamiliarity(lexemeId: Long, familiarity: Familiarity) {
        familiarityWrites += 1
    }
    override suspend fun setHidden(lexemeId: Long, hidden: Boolean) = Unit
    override suspend fun addTag(lexemeId: Long, name: String) = Unit
    override suspend fun removeTag(lexemeId: Long, name: String) = Unit
    override suspend fun setOverride(lexemeId: Long, field: UserOverrideField, value: String?) = Unit
    override suspend fun clearOverride(lexemeId: Long, field: UserOverrideField) = Unit
    override suspend fun setGrammarPointHidden(
        trackExternalUuid: String,
        versionUuid: String,
        lineKey: String,
        pointKey: String,
        hidden: Boolean,
    ) = Unit
    override suspend fun clearHiddenGrammarPoints(trackExternalUuid: String, versionUuid: String) = Unit
    override suspend fun hiddenGrammarPoints() = emptyList<com.lyricautopsy.app.usercontent.ExportedHiddenGrammarPoint>()
    override suspend fun exportJson(exportedAt: Long): String = ""
    override suspend fun restoreJson(text: String): UserContentRestoreResult =
        UserContentRestoreResult.Rejected("unused")
}
