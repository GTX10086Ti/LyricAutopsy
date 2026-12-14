package com.lyricautopsy.app.review

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.library.PracticeWaveformLoadResult
import com.lyricautopsy.app.library.PracticeWaveformLoader
import com.lyricautopsy.app.library.PracticeWaveformRepository
import com.lyricautopsy.app.library.RecordingAccess
import com.lyricautopsy.app.library.RecordingAccessProbe
import com.lyricautopsy.app.library.RecordingMetadata
import com.lyricautopsy.app.library.SharedPreferencesPracticePreferencesStore
import com.lyricautopsy.app.library.WaveformEnvelope
import com.lyricautopsy.app.library.WaveformFailure
import com.lyricautopsy.app.library.impulseEnvelope
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 22 through the review shell (P09, P10, P19): a revealed answer
 * reopens the recording that was already prepared — no second full decode — and
 * choosing another song's occurrence decodes its own peaks while the main player
 * stays parked where the learner left it.
 */
@RunWith(AndroidJUnit4::class)
class WaveformReviewSharingDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val reviewRepository = FakeReviewRepository()
    private val playback = FakeParkedPlayback()
    private val loader = CountingWaveformLoader(
        mapOf(
            EARLIER_URI to impulseEnvelope(atMs = 3_000L),
            CHOSEN_URI to impulseEnvelope(atMs = 8_000L),
        ),
    )
    private lateinit var preferencesStore: SharedPreferencesPracticePreferencesStore
    private lateinit var waveformRepository: PracticeWaveformRepository
    private val probe = RecordingAccessProbe {
        RecordingAccess.Accessible(RecordingMetadata(sizeBytes = 1_000L, lastModifiedMs = 5L))
    }

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs: SharedPreferences = context.getSharedPreferences(
            "waveform_review_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        preferencesStore = SharedPreferencesPracticePreferencesStore(prefs)
        waveformRepository = PracticeWaveformRepository(loader = loader, probe = probe)
        playback.state.value = PlaybackState.MainPaused(trackId = 99L, positionMs = 5_000L)
    }

    /**
     * Ticket 23 / P19: a revealed answer is one more context for the same
     * recording. After a restart — a fresh repository over the same private
     * cache — it reopens the stored peaks without decoding the recording again.
     */
    @Test
    fun aRevealedAnswerReopensTheStoredPeaksAfterARestart() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cacheRoot = java.io.File(context.cacheDir, "waveform-review-${System.nanoTime()}")
        val seeding = PracticeWaveformRepository(
            loader = CountingWaveformLoader(mapOf(EARLIER_URI to impulseEnvelope(atMs = 3_000L))),
            probe = probe,
            store = com.lyricautopsy.app.library.FileWaveformEnvelopeStore(cacheRoot),
        )
        runBlocking {
            assertTrue(
                seeding.prepare(EARLIER_URI) is PracticeWaveformLoadResult.Ready,
            )
        }

        val restartedLoader = CountingWaveformLoader(emptyMap())
        val restarted = PracticeWaveformRepository(
            loader = restartedLoader,
            probe = probe,
            store = com.lyricautopsy.app.library.FileWaveformEnvelopeStore(cacheRoot),
        )
        reviewRepository.contexts.value = listOf(
            reviewContext(occurrenceId = 301L, trackId = 10L, title = "Earlier Song"),
        )
        setHome(restarted)
        openAnswer()
        expandPractice(301L)
        awaitStatus("review301")

        assertTrue(
            "a revealed answer reopens the stored peaks without a decode",
            restartedLoader.calls.isEmpty(),
        )
        composeRule.onNodeWithTag("review301_practice_waveform_status").assertIsDisplayed()
    }

    @Test
    fun theSameRecordingIsReopenedInReviewWithoutASecondDecode() {
        // 学歌 prepared this song's recording before review was opened.
        runBlocking { waveformRepository.prepare(EARLIER_URI) }
        assertEquals(listOf(EARLIER_URI), loader.calls.toList())

        reviewRepository.contexts.value = listOf(
            reviewContext(occurrenceId = 301L, trackId = 10L, title = "Earlier Song"),
            reviewContext(occurrenceId = 302L, trackId = 10L, title = "Earlier Song"),
        )
        setHome()
        openAnswer()
        expandPractice(301L)
        awaitStatus("review301")
        // Collapse first: the shrink would otherwise move the next card under
        // the finger. The prepared recording stays in the repository.
        collapsePractice(301L)
        // The second occurrence of the same recording joins the prepared one.
        expandPractice(302L)
        awaitStatus("review302")

        assertEquals(
            "review must reuse the recording song detail prepared",
            listOf(EARLIER_URI),
            loader.calls.toList(),
        )
        // P09/P10: practice never starts or seeks the full song.
        assertTrue(playback.requests.all { it.purpose == PlaybackPurpose.PRACTICE })
        assertEquals(0, playback.mainPlayCalls)
        assertEquals(PlaybackState.MainPaused(trackId = 99L, positionMs = 5_000L), playback.state.value)
    }

    @Test
    fun anotherSongDecodesItsOwnPeaksWhileTheMainPlayerStaysParked() {
        runBlocking { waveformRepository.prepare(EARLIER_URI) }
        reviewRepository.contexts.value = listOf(
            reviewContext(occurrenceId = 301L, trackId = 10L, title = "Earlier Song"),
            reviewContext(occurrenceId = 302L, trackId = 20L, title = "Chosen Song"),
        )
        setHome()
        openAnswer()

        expandPractice(301L)
        awaitStatus("review301")
        collapsePractice(301L)
        // The chosen context belongs to another recording: it needs its own
        // decode, and it must not disturb the parked full-song player.
        expandPractice(302L)
        awaitStatus("review302")

        assertEquals(
            "each song is decoded from its own recording",
            listOf(EARLIER_URI, CHOSEN_URI),
            loader.calls.toList(),
        )
        assertEquals(0, playback.mainPlayCalls)
        assertEquals(0, playback.stopMainCalls)
        assertEquals(PlaybackState.MainPaused(trackId = 99L, positionMs = 5_000L), playback.state.value)
        assertTrue(!playback.isMainPlaying())
    }

    // ---- shell and fixtures ---------------------------------------------------

    private fun setHome(repository: PracticeWaveformRepository = waveformRepository) {
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = reviewRepository,
                    mediaSourceDataSource = FakeReviewMedia(),
                    playback = playback,
                    practicePreferencesStore = preferencesStore,
                    practiceWaveformRepository = repository,
                    now = { 1_000L },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun openAnswer() {
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()
    }

    /**
     * Opening a second answer's editor collapses the first one, which moves the
     * card under the finger; re-find and click until its editor is composed.
     */
    private fun expandPractice(occurrenceId: Long) {
        repeat(3) { attempt ->
            composeRule.onNodeWithTag("review_detail")
                .performScrollToNode(hasTestTag("review${occurrenceId}_practice_expand"))
            composeRule.onNodeWithTag("review${occurrenceId}_practice_expand").performClick()
            composeRule.waitForIdle()
            val opened = composeRule
                .onAllNodesWithTag("review${occurrenceId}_practice_editor_2")
                .fetchSemanticsNodes()
                .isNotEmpty()
            if (opened) return
            if (attempt == 2) error("practice editor for occurrence $occurrenceId did not open")
        }
    }

    private fun collapsePractice(occurrenceId: Long) {
        composeRule.onNodeWithTag("review_detail")
            .performScrollToNode(hasTestTag("review${occurrenceId}_practice_expand"))
        composeRule.onNodeWithTag("review${occurrenceId}_practice_expand").performClick()
        composeRule.waitForIdle()
    }

    private fun awaitStatus(prefix: String) {
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("${prefix}_practice_waveform_status")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun reviewContext(
        occurrenceId: Long,
        trackId: Long,
        title: String,
    ): ReviewLexemeContext = ReviewLexemeContext(
        occurrenceId = occurrenceId,
        lexemeId = 3L,
        lyricLineId = 500L + occurrenceId,
        lineOrder = 2,
        languageTag = "en",
        surface = "linger",
        utf16Start = 13,
        utf16End = 19,
        normalizedForm = "linger",
        displayForm = "linger",
        partOfSpeech = "verb",
        ipa = "/ˈlɪŋɡəz/",
        reading = null,
        baseMeaning = "徘徊",
        meaningSource = "DICTIONARY",
        contextualMeaning = null,
        provenance = "DICTIONARY",
        lineText = "Here we linger in the rain.",
        lineStartMs = 7_200L,
        lineEndMs = 10_800L,
        trackId = trackId,
        trackTitle = title,
    )

    private class FakeReviewMedia : TrackMediaSourceDataSource {
        private val sources = mapOf(
            10L to source(10L, EARLIER_URI),
            20L to source(20L, CHOSEN_URI),
        )

        private fun source(trackId: Long, uri: String) = MediaSourceEntity(
            trackId = trackId,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = uri,
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "GRANTED",
            permissionDetail = null,
            createdAt = 0L,
        )

        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> =
            flowOf(sources[trackId])
    }

    /** Ticket 22: every decode answers at once; the test counts the calls. */
    private class CountingWaveformLoader(
        private val answers: Map<String, WaveformEnvelope>,
    ) : PracticeWaveformLoader {
        val calls = mutableListOf<String>()

        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            calls += uri
            val envelope = answers[uri]
                ?: return PracticeWaveformLoadResult.Failed(WaveformFailure.NO_SOURCE)
            return PracticeWaveformLoadResult.Ready(envelope)
        }
    }

    /** A full-song player parked at a position; practice must leave it alone. */
    private class FakeParkedPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val requests = mutableListOf<PreviewRequest>()
        var mainPlayCalls = 0
        var stopMainCalls = 0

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

        // Ending a preview restores the parked song instead of dropping it.
        override fun stopPreview() {
            if (state.value is PlaybackState.Previewing) {
                state.value = PlaybackState.MainPaused(trackId = 99L, positionMs = 5_000L)
            }
        }

        override fun playTrack(trackId: Long, uri: String) {
            mainPlayCalls += 1
        }

        override fun pauseMain() {
            stopMainCalls += 1
        }

        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 5_000L
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }

    private companion object {
        const val EARLIER_URI = "content://audio/earlier"
        const val CHOSEN_URI = "content://audio/chosen"
    }
}
