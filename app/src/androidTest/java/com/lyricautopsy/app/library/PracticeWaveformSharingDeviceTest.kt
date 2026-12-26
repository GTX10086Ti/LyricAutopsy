package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.testing.FakePracticeClipDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 22 through the song-detail shell (P17, P19, P20): the current
 * recording is prepared once and reused by lyric lines and a lexeme context,
 * a relink to different bytes at the same URI is decoded again, and a revoked
 * grant hides the prepared peaks without touching the saved clip.
 *
 * The seams are the app shell's `TrackDetailScreen` plus the app-wide
 * `PracticeWaveformRepository` instance the shell injects — the same object a
 * revealed review answer receives.
 */
@RunWith(AndroidJUnit4::class)
class PracticeWaveformSharingDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val playback = FakeSharingPlayback()
    private val clips = FakePracticeClipDao()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource())
    private val probe = MutableRecordingAccessProbe()
    private val revisions = InMemoryWaveformRevisionStore()
    private val loader = GatedWaveformLoader()
    private lateinit var prefsStore: SharedPreferencesPracticePreferencesStore
    private lateinit var repository: PracticeWaveformRepository

    private val lines = listOf(
        sharingLine(1, "First line", 1_000L, 3_000L),
        sharingLine(2, "Neighbor line", 5_000L, 6_000L),
        sharingLine(3, "Remember your name", 7_200L, 10_800L),
        sharingLine(4, "Remember your name", 12_000L, 15_000L),
    )
    private val lexemeRows = listOf(lexemeOnLine3())

    @Before
    fun setUp() {
        playback.duration = 18_000L
        val prefs: SharedPreferences = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("waveform_sharing_${System.nanoTime()}", Context.MODE_PRIVATE)
        prefsStore = SharedPreferencesPracticePreferencesStore(prefs)
        repository = PracticeWaveformRepository(
            loader = loader,
            revisions = revisions,
            probe = probe,
        )
    }

    private fun healthySource() = MediaSourceEntity(
        mediaSourceId = 1L,
        trackId = 7L,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = SHARED_URI,
        healthState = MediaHealthState.HEALTHY.storageKey,
        permissionState = "GRANTED",
        permissionDetail = null,
        createdAt = 0L,
    )

    @Test
    fun waveformPreferredPreparesFirstAndOneDecodeIsReusedAcrossLinesAndLexemes() {
        setContent()
        // P17/P19: Waveform is preferred and the song has a playable source, so
        // preparation starts before the editor is opened.
        composeRule.waitUntil(5_000L) { loader.callCount() == 1 }
        assertEquals(listOf(SHARED_URI), loader.callUris())

        selectLine(3)
        openEditor(3)
        composeRule.onNodeWithTag("practice_waveform_loading").assertIsDisplayed()

        // AC1: switching to another lyric line while decoding keeps the work.
        selectLine(4)
        openEditor(4)
        composeRule.waitForIdle()
        assertEquals("switching lines must not restart the decode", 1, loader.callCount())
        assertTrue("switching lines must not cancel the decode", loader.cancelled.isEmpty())

        val peaks = impulseEnvelope(atMs = 7_000L)
        loader.release(0, peaks)
        composeRule.waitUntil(5_000L) { waveformStatusOn("practice") }

        // Reopening the first line shows the prepared peaks without a decode.
        selectLine(3)
        openEditor(3)
        composeRule.onNodeWithTag("practice_waveform_status").assertIsDisplayed()
        assertEquals(1, loader.callCount())

        // AC2: the same recording in a lexeme context reuses that envelope.
        expandLexemePractice()
        composeRule.waitUntil(5_000L) { waveformStatusOn("lexeme100") }
        composeRule.onNodeWithTag("lexeme100_practice_waveform_status")
            .assertTextContains("振幅波形", substring = true)
        assertEquals("a lexeme context must reuse the prepared recording", 1, loader.callCount())
        assertTrue(loader.cancelled.isEmpty())
    }

    @Test
    fun anotherPreferredLayoutWaitsForExplicitDemand() {
        prefsStore.setLayout(PracticeLayout.COMPACT)
        setContent()
        composeRule.waitForIdle()
        assertEquals("a compact learner pays for no decode", 0, loader.callCount())

        selectLine(3)
        openEditor(3)
        composeRule.waitForIdle()
        assertEquals(0, loader.callCount())

        composeRule.onNodeWithTag("practice_layout_selector").performScrollTo().performClick()
        composeRule.onNodeWithTag("practice_layout_option_waveform").performClick()
        composeRule.waitUntil(5_000L) { loader.callCount() == 1 }
        loader.release(0, impulseEnvelope(atMs = 7_000L))
        composeRule.waitUntil(5_000L) { waveformStatusOn("practice") }
    }

    @Test
    fun relinkingTheSameUriDecodesTheNewBytesAndNeverShowsTheOldPeaks() {
        setContent()
        selectLine(3)
        openEditor(3)
        composeRule.waitUntil(5_000L) { loader.callCount() == 1 }
        loader.release(0, impulseEnvelope(atMs = 7_000L))
        composeRule.waitUntil(5_000L) { waveformStatusOn("practice") }
        val before = peakColumn("practice_range_slider")

        // The library relinked this song to different bytes at the same URI and
        // duration: the revision moves and the shell drops the prepared peaks.
        runBlocking {
            assertTrue(repository.identityOf(SHARED_URI) != null)
            repository.onRecordingRelinked(SHARED_URI)
        }

        composeRule.waitUntil(5_000L) { loader.callCount() == 2 }
        // The previous envelope is gone: the editor waits instead of showing it.
        composeRule.onNodeWithTag("practice_waveform_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_waveform_status").assertDoesNotExist()
        // The draft range survives the relink untouched.
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200")

        loader.release(1, impulseEnvelope(atMs = 11_000L))
        composeRule.waitUntil(5_000L) { waveformStatusOn("practice") }
        assertEquals(2, loader.callCount())
        val after = peakColumn("practice_range_slider")
        assertTrue(
            "the replacement recording draws its own impulse position ($before -> $after)",
            after > before,
        )
    }

    @Test
    fun revokedAccessHidesPreparedPeaksAndKeepsTheSavedClip() {
        setContent()
        selectLine(3)
        openEditor(3)
        composeRule.waitUntil(5_000L) { loader.callCount() == 1 }
        loader.release(0, impulseEnvelope(atMs = 7_000L))
        composeRule.waitUntil(5_000L) { waveformStatusOn("practice") }
        saveNamedClip("line three take")

        // The SAF grant is revoked outside the app; nothing is announced, so
        // the next reuse rechecks access before showing the prepared peaks.
        probe.access.value = RecordingAccess.Unavailable
        composeRule.onNodeWithTag("practice_expand_3").performClick()
        openEditor(3)
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("practice_waveform_fallback")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("practice_waveform_fallback")
            .assertIsDisplayed()
            .assertTextContains("读取权限", substring = true)
        composeRule.onNodeWithTag("practice_waveform_status").assertDoesNotExist()
        // The prepared envelope was hidden, not decoded again.
        assertEquals(1, loader.callCount())
        // Manual editing is untouched by the missing peaks.
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200")

        // P11: the saved clip keeps its name, association and range.
        openClipList()
        composeRule.onNodeWithTag("practice_clips_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_clip_name")
            .assertTextContains("line three take", substring = true)
        assertEquals(3L, clips.all.single().lyricLineId)
        assertEquals(7_200L, clips.all.single().startMs)
        assertEquals(10_800L, clips.all.single().endMs)
    }

    // ---- fixtures and helpers -------------------------------------------------

    private fun setContent() {
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = 7L,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                    ),
                    lyricLineDataSource = SharingLineDataSource(lines),
                    onBack = {},
                    mediaSourceDataSource = SharingMediaSourceDataSource(mediaSource),
                    playback = playback,
                    practiceClipDao = clips,
                    lexemeDataSource = SharingLexemeDataSource(lexemeRows),
                    practicePreferencesStore = prefsStore,
                    practiceWaveformRepository = repository,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun waveformStatusOn(prefix: String): Boolean = composeRule
        .onAllNodesWithTag(if (prefix == "practice") {
            "practice_waveform_status"
        } else {
            "${prefix}_practice_waveform_status"
        })
        .fetchSemanticsNodes()
        .isNotEmpty()

    private fun selectLine(order: Int) {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("lyric_line_$order"))
        composeRule.onNodeWithTag("lyric_line_$order").performClick()
        composeRule.waitForIdle()
    }

    private fun openEditor(order: Int) {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_expand_$order"))
        composeRule.onNodeWithTag("practice_expand_$order").performClick()
        composeRule.waitForIdle()
    }

    private fun expandLexemePractice() {
        // Ticket 01: the taller waveform canvas can scroll the header tab out of
        // the viewport after the editor opens, so bring it back before tapping.
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("mode_lexemes"))
        composeRule.onNodeWithTag("mode_lexemes").assertIsDisplayed()
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_100"))
        composeRule.onNodeWithTag("lexeme_card_100").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme100_practice_expand"))
        composeRule.onNodeWithTag("lexeme100_practice_expand").performClick()
        composeRule.waitForIdle()
    }

    private fun saveNamedClip(name: String) {
        composeRule.onNodeWithTag("lyric_study_body")
            .performScrollToNode(hasTestTag("practice_save"))
        composeRule.onNodeWithTag("practice_save").performClick()
        composeRule.onNodeWithTag("practice_save_name").performTextClearance()
        composeRule.onNodeWithTag("practice_save_name").performTextInput(name)
        composeRule.onNodeWithTag("practice_save_confirm").performClick()
        composeRule.waitForIdle()
        assertEquals(1, clips.all.size)
        assertEquals(name, clips.all.single().name)
    }

    private fun openClipList() {
        composeRule.onNodeWithTag("track_detail_overflow").performClick()
        composeRule.onNodeWithTag("menu_practice_clips").performClick()
        composeRule.waitForIdle()
    }

    /**
     * P18/P20: the drawn column of a full-height impulse, read from the slider
     * itself. Only a peak above ~0.6 reaches this row, so handles, the track
     * line and the selection band stay out of the way.
     */
    private fun peakColumn(tag: String): Int {
        val bitmap = composeRule.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        val row = (bitmap.height * 0.2f).toInt().coerceIn(0, bitmap.height - 1)
        val background = bitmap.getPixel(0, row)
        for (x in 1 until bitmap.width) {
            if (bitmap.getPixel(x, row) != background) return x
        }
        return -1
    }

    private companion object {
        const val SHARED_URI = "content://clip-test/original"
    }

    private fun sharingLine(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|1",
    )

    private fun lexemeOnLine3(): LineLexeme = LineLexeme(
        occurrenceId = 900L,
        lexemeId = 100L,
        lyricLineId = 3L,
        lineOrder = 3,
        language = "en",
        surface = "name",
        utf16Start = 9,
        utf16End = 13,
        normalizedForm = "name",
        displayForm = "name",
        partOfSpeech = "noun",
        ipa = null,
        reading = null,
        baseMeaning = "名字",
        meaningSource = "DICTIONARY",
        contextualMeaning = null,
        provenance = LexemeProvenance.DICTIONARY.storageKey,
        lineText = "Remember your name",
        lineStartMs = 7_200L,
        lineEndMs = 10_800L,
    )

    private class SharingLineDataSource(
        private val rows: List<LyricLineEntity>,
    ) : LyricLineDataSource {
        private val flow = MutableStateFlow(rows)
        override fun observeLyricLines(trackId: Long): Flow<List<LyricLineEntity>> = flow
        override fun observeLyricLineContexts(trackId: Long): Flow<List<LyricLineContext>> =
            flow.map { all ->
                all.mapIndexed { index, line ->
                    LyricLineContext(
                        current = line,
                        previous = all.getOrNull(index - 1),
                        next = all.getOrNull(index + 1),
                    )
                }
            }
    }

    private class SharingMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class SharingLexemeDataSource(
        private val rows: List<LineLexeme>,
    ) : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(rows.filter { it.lyricLineId == lyricLineId })

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(rows)
    }

    /** Ticket 22: access is a value the test flips; metadata stays available. */
    private class MutableRecordingAccessProbe : RecordingAccessProbe {
        val access = MutableStateFlow<RecordingAccess>(
            RecordingAccess.Accessible(RecordingMetadata(sizeBytes = 4_000L, lastModifiedMs = 10L)),
        )

        override suspend fun access(uri: String): RecordingAccess = access.value
    }

    /**
     * Ticket 22: one gate per decode, so the test decides when a recording's
     * peaks exist. A cancelled decode is recorded: that is the codec release.
     */
    private class GatedWaveformLoader : PracticeWaveformLoader {
        private val gates = mutableListOf<CompletableDeferred<WaveformEnvelope>>()
        private val calls = mutableListOf<String>()
        val cancelled = mutableListOf<String>()

        fun callCount(): Int = synchronized(gates) { gates.size }

        fun callUris(): List<String> = synchronized(gates) { calls.toList() }

        fun release(index: Int, envelope: WaveformEnvelope) {
            gates[index].complete(envelope)
        }

        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            val gate = synchronized(gates) {
                calls += uri
                CompletableDeferred<WaveformEnvelope>().also { gates += it }
            }
            return try {
                PracticeWaveformLoadResult.Ready(gate.await())
            } catch (cancelledByCaller: CancellationException) {
                synchronized(gates) { cancelled += uri }
                throw cancelledByCaller
            }
        }
    }

    private class FakeSharingPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        val requests = mutableListOf<PreviewRequest>()
        var duration = 18_000L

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
            state.value = PlaybackState.Idle
        }

        override fun playTrack(trackId: Long, uri: String) = Unit
        override fun pauseMain() = Unit
        override fun retryMain(uri: String) = Unit
        override fun retryPreview() = Unit
        override fun restoreMainIfAppropriate() = Unit
        override fun release() = Unit
        override fun mainPositionMs(): Long = 0L
        override fun mainDurationMs(): Long = duration
        override fun previewPositionMs(): Long? = null
        override fun isMainPlaying(): Boolean = false
        override fun isPreviewPlaying(): Boolean = state.value is PlaybackState.Previewing
        override fun lastPreviewEndPositionMs(): Long? = null
        override fun setVolume(volume: Float) = Unit
    }
}

/**
 * Ticket 22 / P18: a whole-recording envelope whose only loud interval is at
 * [atMs], so "the replacement recording draws its own peaks" is a pixel fact.
 */
internal fun impulseEnvelope(atMs: Long, durationMs: Long = 18_000L): WaveformEnvelope {
    val intervalCount = (durationMs / WAVEFORM_INTERVAL_MS).toInt()
    val peaks = FloatArray(intervalCount)
    peaks[(atMs / WAVEFORM_INTERVAL_MS).toInt().coerceIn(0, intervalCount - 1)] = 1f
    return WaveformEnvelope(
        peaks = peaks,
        intervalMs = WAVEFORM_INTERVAL_MS,
        durationMs = intervalCount.toLong() * WAVEFORM_INTERVAL_MS,
    )
}
