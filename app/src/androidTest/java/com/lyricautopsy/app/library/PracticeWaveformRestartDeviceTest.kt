package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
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
import androidx.compose.ui.test.performScrollToNode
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
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 23 / P19, P20 through the song-detail shell: a second repository over
 * the same private cache directory — the shape of a process restart — opens the
 * cold editor, a line switch and a lexeme context with **no** additional loader
 * call, a reclaimed or truncated entry decodes again and is republished, audio
 * replaced at the same URI and duration is never read from the cache, and a
 * revoked grant hides a perfectly valid entry.
 *
 * The time to first visible peaks of each context is logged as `WaveformTiming`
 * for the ticket report; the assertions themselves never depend on a clock.
 */
@RunWith(AndroidJUnit4::class)
class PracticeWaveformRestartDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val playback = FakeRestartPlayback()
    private val clips = FakePracticeClipDao()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource())
    private val probe = MutableRecordingProbe()
    private val revisions = InMemoryWaveformRevisionStore()
    private val seedLoader = GatedWaveformLoader()
    private lateinit var prefsStore: SharedPreferencesPracticePreferencesStore
    private lateinit var cacheRoot: File
    private lateinit var uiRepository: PracticeWaveformRepository

    private val lines = listOf(
        restartLine(1, "First line", 1_000L, 3_000L),
        restartLine(2, "Neighbor line", 5_000L, 6_000L),
        restartLine(3, "Remember your name", 7_200L, 10_800L),
        restartLine(4, "Remember your name", 12_000L, 15_000L),
    )
    private val lexemeRows = listOf(lexemeOnLine3())

    @Before
    fun setUp() {
        playback.duration = 18_000L
        val prefs: SharedPreferences = context.getSharedPreferences(
            "waveform_restart_${System.nanoTime()}",
            Context.MODE_PRIVATE,
        )
        prefsStore = SharedPreferencesPracticePreferencesStore(prefs)
        cacheRoot = File(context.cacheDir, "waveform-restart-${System.nanoTime()}")
    }

    @Test
    fun aRestartedProcessShowsStoredPeaksOnColdOpenAndLineSwitch() {
        // The first process decodes once and publishes its envelope.
        val decoder = GatedWaveformLoader()
        val seeding = repository(decoder, FileWaveformEnvelopeStore(cacheRoot))
        runBlocking {
            val first = async { seeding.prepare(SHARED_URI) }
            decoder.awaitStart(0)
            decoder.release(0, storedEnvelope(7_000L, 9_000L, 13_000L))
            assertTrue(first.await() is PracticeWaveformLoadResult.Ready)
        }
        assertTrue(
            "the first process published its peaks",
            FileWaveformEnvelopeStore(cacheRoot).fileFor(SHARED_URI).exists(),
        )

        // A restart: a brand-new repository, a brand-new store and a loader that
        // would answer with different peaks — nothing may reach it.
        val restartLoader = GatedWaveformLoader()
        setContent(repository(restartLoader, FileWaveformEnvelopeStore(cacheRoot)))

        val coldOpenMs = measureFirstPeaks("cold open after restart -> first peaks") {
            selectLine(3)
            openEditor(3)
        }
        val coldOpenColumn = peakColumn("practice_range_slider")
        assertTrue("the stored impulse is drawn", coldOpenColumn > 0)
        val lineSwitchMs = measureFirstPeaks("line switch -> first peaks") {
            selectLine(4)
            openEditor(4)
        }
        val neighborColumn = peakColumn("practice_range_slider")
        measureFirstPeaks("line switch back -> first peaks") {
            selectLine(3)
            openEditor(3)
        }
        assertEquals(
            "the reopened passage matches the peaks from before the restart",
            coldOpenColumn,
            peakColumn("practice_range_slider"),
        )
        assertTrue("both windows draw a peak ($coldOpenColumn, $neighborColumn)", neighborColumn > 0)

        assertEquals(
            "a restart performs no decode on a cold open or a line switch",
            0,
            restartLoader.callCount(),
        )
        Log.i(
            TIMING_TAG,
            "ticket23 cold open after restart ${coldOpenMs}ms, line switch ${lineSwitchMs}ms, decodes 0",
        )
    }

    @Test
    fun aRestartedProcessReopensTheLexemeContextFromTheCache() {
        val decoder = GatedWaveformLoader()
        val seeding = repository(decoder, FileWaveformEnvelopeStore(cacheRoot))
        runBlocking {
            val first = async { seeding.prepare(SHARED_URI) }
            decoder.awaitStart(0)
            decoder.release(0, storedEnvelope(7_000L, 9_000L, 13_000L))
            first.await()
        }

        val restartLoader = GatedWaveformLoader()
        setContent(repository(restartLoader, FileWaveformEnvelopeStore(cacheRoot)))
        selectLine(3)
        openEditor(3)
        val lexemeMs = measureFirstPeaks("lexeme context -> first peaks", wait = {
            waveformStatusOn("lexeme100")
        }) { expandLexemePractice() }
        composeRule.onNodeWithTag("lexeme100_practice_waveform_status")
            .assertTextContains("振幅波形", substring = true)
        assertEquals(
            "a lexeme occurrence reuses the stored recording",
            0,
            restartLoader.callCount(),
        )
        Log.i(TIMING_TAG, "ticket23 lexeme context ${lexemeMs}ms, decodes 0")
    }

    @Test
    fun aReclaimedEntryIsDecodedAgainAndRepublished() {
        val decoder = GatedWaveformLoader()
        val seeding = repository(decoder, FileWaveformEnvelopeStore(cacheRoot))
        runBlocking {
            val first = async { seeding.prepare(SHARED_URI) }
            decoder.awaitStart(0)
            decoder.release(0, impulseEnvelope(atMs = 7_000L))
            first.await()
        }
        val store = FileWaveformEnvelopeStore(cacheRoot)
        val complete = store.fileFor(SHARED_URI).length()
        // The platform reclaims the cache while the app is not running.
        assertTrue(store.fileFor(SHARED_URI).delete())

        val nextLoader = GatedWaveformLoader()
        setContent(repository(nextLoader, FileWaveformEnvelopeStore(cacheRoot)))
        val missMs = measureFirstPeaks("cache loss -> decode requested", wait = {
            nextLoader.callCount() == 1
        }) {
            selectLine(3)
            openEditor(3)
        }
        composeRule.onNodeWithTag("practice_waveform_loading").assertIsDisplayed()
        nextLoader.release(0, impulseEnvelope(atMs = 7_000L))
        composeRule.waitUntil(5_000L) { waveformStatusOn("practice") }
        assertEquals("a missing entry is decoded exactly once", 1, nextLoader.callCount())
        assertEquals("the entry is republished complete", complete, store.fileFor(SHARED_URI).length())
        Log.i(TIMING_TAG, "ticket23 cache loss ${missMs}ms, decodes 1")
    }

    @Test
    fun aTruncatedEntryIsDecodedAgainAndRepublished() {
        val decoder = GatedWaveformLoader()
        val seeding = repository(decoder, FileWaveformEnvelopeStore(cacheRoot))
        runBlocking {
            val first = async { seeding.prepare(SHARED_URI) }
            decoder.awaitStart(0)
            decoder.release(0, storedEnvelope(7_000L, 9_000L, 13_000L))
            first.await()
        }
        val store = FileWaveformEnvelopeStore(cacheRoot)
        val complete = store.fileFor(SHARED_URI).length()
        // A half-written file from an earlier session: refused, never repaired.
        val bytes = store.fileFor(SHARED_URI).readBytes()
        store.fileFor(SHARED_URI).writeBytes(bytes.copyOf(bytes.size / 2))

        val nextLoader = GatedWaveformLoader()
        setContent(repository(nextLoader, FileWaveformEnvelopeStore(cacheRoot)))
        val rebuildMs = measureFirstPeaks("truncation -> decode requested", wait = {
            nextLoader.callCount() == 1
        }) {
            selectLine(3)
            openEditor(3)
        }
        nextLoader.release(0, storedEnvelope(7_000L, 9_000L, 13_000L))
        composeRule.waitUntil(5_000L) { waveformStatusOn("practice") }
        assertEquals("a truncated entry is rebuilt exactly once", 1, nextLoader.callCount())
        assertEquals("the entry is republished complete", complete, store.fileFor(SHARED_URI).length())
        assertTrue(peakColumn("practice_range_slider") > 0)
        Log.i(TIMING_TAG, "ticket23 truncation ${rebuildMs}ms, decodes 1")
    }

    @Test
    fun aReplacementAtTheSameUriIsNeverReadFromTheCache() {
        val decoder = GatedWaveformLoader()
        val seeding = repository(decoder, FileWaveformEnvelopeStore(cacheRoot))
        runBlocking {
            val first = async { seeding.prepare(SHARED_URI) }
            decoder.awaitStart(0)
            decoder.release(0, storedEnvelope(7_000L, 9_000L))
            first.await()
        }
        // The library relinked this song to different audio with the same URI
        // and the same duration: the revision moves, the stored pattern is stale.
        revisions.bump(SHARED_URI)

        val replacementLoader = GatedWaveformLoader()
        setContent(repository(replacementLoader, FileWaveformEnvelopeStore(cacheRoot)))
        val replacementMs = measureFirstPeaks("replacement -> decode requested", wait = {
            replacementLoader.callCount() == 1
        }) {
            selectLine(3)
            openEditor(3)
        }
        // The old peaks are not shown while the replacement decodes.
        composeRule.onNodeWithTag("practice_waveform_loading").assertIsDisplayed()
        composeRule.onNodeWithTag("practice_waveform_status").assertDoesNotExist()

        replacementLoader.release(0, storedEnvelope(10_000L))
        composeRule.waitUntil(5_000L) { waveformStatusOn("practice") }
        assertTrue(peakColumn("practice_range_slider") > 0)

        // Only the replacement is readable afterwards; the stale entry is gone.
        val store = FileWaveformEnvelopeStore(cacheRoot)
        val current = RecordingIdentity(
            uri = SHARED_URI,
            revision = revisions.revisionOf(SHARED_URI),
            sizeBytes = 4_000L,
            lastModifiedMs = 10L,
        )
        assertEquals(1, current.revision)
        runBlocking {
            assertNotNull("the replacement is published", store.read(current))
            assertNull(
                "the previous bytes' peaks are not readable",
                store.read(current.copy(revision = 0)),
            )
        }
        Log.i(TIMING_TAG, "ticket23 replacement ${replacementMs}ms, decodes 1")
    }

    @Test
    fun revokedAccessHidesAValidCacheEntry() {
        val decoder = GatedWaveformLoader()
        val seeding = repository(decoder, FileWaveformEnvelopeStore(cacheRoot))
        runBlocking {
            val first = async { seeding.prepare(SHARED_URI) }
            decoder.awaitStart(0)
            decoder.release(0, storedEnvelope(7_000L, 9_000L, 13_000L))
            first.await()
        }
        val counting = GatedWaveformLoader()
        setContent(repository(counting, FileWaveformEnvelopeStore(cacheRoot)))
        // P20: the SAF grant is revoked while a perfectly valid entry exists.
        probe.access.value = RecordingAccess.Unavailable

        selectLine(3)
        openEditor(3)
        composeRule.waitUntil(5_000L) {
            composeRule.onAllNodesWithTag("practice_waveform_fallback")
                .fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("practice_waveform_fallback")
            .assertIsDisplayed()
            .assertTextContains("读取权限", substring = true)
        composeRule.onNodeWithTag("practice_waveform_status").assertDoesNotExist()
        // Neither the cache nor the decoder may answer without access.
        assertEquals(0, counting.callCount())
        composeRule.onNodeWithTag("practice_start_time_input").assertTextContains("00:07.200")
    }

    // ---- fixtures and helpers -------------------------------------------------

    private fun repository(
        loader: PracticeWaveformLoader,
        store: WaveformEnvelopeStore,
    ): PracticeWaveformRepository = PracticeWaveformRepository(
        loader = loader,
        revisions = revisions,
        probe = probe,
        store = store,
    )

    private fun setContent(repository: PracticeWaveformRepository) {
        uiRepository = repository
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = 7L,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                    ),
                    lyricLineDataSource = RestartLineDataSource(lines),
                    onBack = {},
                    mediaSourceDataSource = RestartMediaSourceDataSource(mediaSource),
                    playback = playback,
                    practiceClipDao = clips,
                    lexemeDataSource = RestartLexemeDataSource(lexemeRows),
                    practicePreferencesStore = prefsStore,
                    practiceWaveformRepository = uiRepository,
                )
            }
        }
        composeRule.waitForIdle()
    }

    /**
     * Ticket 23 / P19: measures one context's time to first visible peaks. The
     * number is logged, never asserted — only the presence of peaks is.
     */
    private fun measureFirstPeaks(
        label: String,
        wait: () -> Boolean = { waveformStatusOn("practice") },
        action: () -> Unit,
    ): Long {
        val start = System.nanoTime()
        action()
        composeRule.waitUntil(TIMEOUT_MS) { wait() }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        Log.i(TIMING_TAG, "ticket23 $label in ${elapsedMs}ms")
        return elapsedMs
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

    /**
     * Ticket 23: an 18 s recording whose impulses sit inside the line-3 and
     * line-4 windows, so both contexts have something to draw.
     */
    private fun storedEnvelope(vararg atMs: Long, durationMs: Long = 18_000L): WaveformEnvelope {
        val count = (durationMs / WAVEFORM_INTERVAL_MS).toInt()
        val peaks = FloatArray(count)
        for (at in atMs) {
            peaks[(at / WAVEFORM_INTERVAL_MS).toInt().coerceIn(0, count - 1)] = 1f
        }
        return WaveformEnvelope(peaks, WAVEFORM_INTERVAL_MS, count.toLong() * WAVEFORM_INTERVAL_MS)
    }

    /** P18: the drawn column of a full-height impulse, read from the slider itself. */
    private fun peakColumn(tag: String): Int {
        val bitmap = composeRule.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        val row = (bitmap.height * 0.2f).toInt().coerceIn(0, bitmap.height - 1)
        val background = bitmap.getPixel(0, row)
        for (x in 1 until bitmap.width) {
            if (bitmap.getPixel(x, row) != background) return x
        }
        return -1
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

    private fun restartLine(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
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

    private class RestartLineDataSource(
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

    private class RestartMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class RestartLexemeDataSource(
        private val rows: List<LineLexeme>,
    ) : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(rows.filter { it.lyricLineId == lyricLineId })

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(rows)
    }

    /** Ticket 23: access is a value the test flips; metadata stays stable. */
    private class MutableRecordingProbe : RecordingAccessProbe {
        val access = MutableStateFlow<RecordingAccess>(
            RecordingAccess.Accessible(RecordingMetadata(sizeBytes = 4_000L, lastModifiedMs = 10L)),
        )

        override suspend fun access(uri: String): RecordingAccess = access.value
    }

    /** Ticket 23: one gate per decode, so a decode that must not happen is visible. */
    private class GatedWaveformLoader : PracticeWaveformLoader {
        private val gates = mutableListOf<CompletableDeferred<WaveformEnvelope>>()
        private val started = mutableListOf<CompletableDeferred<Unit>>()
        private val calls = mutableListOf<String>()
        val cancelled = mutableListOf<String>()

        fun callCount(): Int = synchronized(gates) { gates.size }

        fun release(index: Int, envelope: WaveformEnvelope) {
            gates[index].complete(envelope)
        }

        /** Waits until decode [index] exists and has begun. */
        suspend fun awaitStart(index: Int) {
            while (true) {
                val signal = synchronized(gates) { started.getOrNull(index) }
                if (signal != null) {
                    signal.await()
                    return
                }
                yield()
            }
        }

        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            val gate: CompletableDeferred<WaveformEnvelope>
            val start = CompletableDeferred<Unit>()
            synchronized(gates) {
                calls += uri
                gate = CompletableDeferred<WaveformEnvelope>().also { gates += it }
                started += start
            }
            start.complete(Unit)
            return try {
                PracticeWaveformLoadResult.Ready(gate.await())
            } catch (cancelledByCaller: CancellationException) {
                synchronized(gates) { cancelled += uri }
                throw cancelledByCaller
            }
        }
    }

    private class FakeRestartPlayback : PlaybackController {
        override val state = MutableStateFlow<PlaybackState>(PlaybackState.Idle)
        var duration = 18_000L

        override fun previewLine(request: PreviewRequest) {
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

    private companion object {
        const val SHARED_URI = "content://clip-test/original"
        const val TIMING_TAG = "WaveformTiming"
        const val TIMEOUT_MS = 15_000L
    }
}
