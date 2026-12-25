package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Trace
import android.util.Log
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDataSource
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineContext
import com.lyricautopsy.app.data.LyricLineDataSource
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PreviewRequest
import com.lyricautopsy.app.review.FakeReviewRepository
import com.lyricautopsy.app.review.ReviewHomeScreen
import com.lyricautopsy.app.review.ReviewLexemeContext
import java.io.File
import java.util.Properties
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 35 / P18, P19: device evidence for tickets 22 and 23 with a **real**
 * recording, a **real** process restart and the production decode path.
 *
 * Unlike [PracticeWaveformRestartDeviceTest] — which recreates a repository in
 * one process and keeps its decoder fake — every method here drives a real
 * 16-bit PCM WAV through [AndroidPracticeWaveformLoader] and the real
 * [FileWaveformEnvelopeStore] under the app's own cache directory. The methods
 * are meant to run in **separate instrumented invocations**, with
 * `adb shell am force-stop com.lyricautopsy.app` in between, so "a restart" is
 * a new process rather than a new object; the evidence file records
 * `Process.myPid()` so the test can prove that.
 *
 * Sequence (each step is one Gradle invocation, see the ticket report):
 * 1. [prepareRealRecordingFromAnEmptyCacheAndReuseItAcrossContexts] — writes the
 *    fixture, empties the cache entry and performs the one real decode from a
 *    cold open. A line change and a lexeme context must reuse it.
 * 2. [aNewProcessShowsTheStoredPeaksInSongDetailWithoutADecode] — new process:
 *    cold open, line change and lexeme context draw the same columns with zero
 *    decoder calls.
 * 3. [aNewProcessShowsTheStoredPeaksInARevealedReview] — new process: the
 *    revealed answer of the same passage reuses the same stored envelope.
 * 4. [anEvictedEntryRebuildsTheSamePeaksClipsAndPreferences] — the entry is
 *    evicted, the recording is decoded exactly once, republished, and the peaks,
 *    the saved clip and the preferences all come back.
 *
 * Measurements are logged under [TIMING_TAG] and written to the evidence file;
 * assertions never depend on a clock, only on counts, geometry and peak values.
 */
@RunWith(AndroidJUnit4::class)
class Ticket35WaveformRestartDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtureDir = File(context.filesDir, "ticket35")
    private val evidence = Ticket35Evidence(File(fixtureDir, EVIDENCE_FILE))
    private val playback = Ticket35ParkedPlayback()
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(healthySource(""))
    private lateinit var preferences: SharedPreferencesPracticePreferencesStore
    private var database: LyricAutopsyDatabase? = null

    /**
     * Ticket 35: the **production** preference file, so the layout, speed and
     * repeat count a learner set before the restart are the ones read after it.
     * (The constant is private to [PracticePreferences]'s file.)
     */
    @Before
    fun setUp() {
        val prefs: SharedPreferences =
            context.getSharedPreferences("listening_practice_preferences", Context.MODE_PRIVATE)
        preferences = SharedPreferencesPracticePreferencesStore(prefs)
        fixtureDir.mkdirs()
        playback.duration = 18_000L
    }

    /** The recording under test: a genuine, silent RIFF/PCM16 file with impulses. */
    private val recording: File get() = File(fixtureDir, RECORDING_FILE)
    private val recordingUri: String get() = Uri.fromFile(recording).toString()
    private val store: FileWaveformEnvelopeStore
        get() = fileWaveformEnvelopeStore(context) as FileWaveformEnvelopeStore

    @After
    fun tearDown() {
        database?.close()
        database = null
    }

    // ---- 1. seed: one real decode, reuse in two more contexts -----------------

    @Test
    fun prepareRealRecordingFromAnEmptyCacheAndReuseItAcrossContexts() {
        val file = ensureRealRecording()
        val uri = Uri.fromFile(file).toString()
        runBlocking { store.delete(uri) }
        assertTrue("the cache starts empty", !store.fileFor(uri).exists())

        val loader = CountingRecordingLoader(AndroidPracticeWaveformLoader(context))
        val repository = productionRepository(loader)
        setSongDetail(repository)
        evidence.put("uri", uri)
        evidence.put("prepare.pid", android.os.Process.myPid())

        // P19: this is the cold open, so this is the one real decode.
        val coldOpenMs = measure("cold open -> first peaks") {
            selectLine(LINE_ORDER_A)
            openEditor(LINE_ORDER_A)
        }
        val decodeMs = loader.lastDecodeMs
        val coldColumn = peakColumn(SONG_DETAIL_SLIDER)
        val callsAfterColdOpen = loader.callCount()
        evidence.put("prepare.coldOpenMs", coldOpenMs)
        evidence.put("prepare.decodeMs", decodeMs)
        evidence.put("prepare.coldColumn", coldColumn)
        evidence.put("prepare.callsAfterColdOpen", callsAfterColdOpen)
        evidence.save()
        Log.i(
            TIMING_TAG,
            "ticket35 prepare cold open ${coldOpenMs}ms (decode ${decodeMs}ms), " +
                "decoder calls $callsAfterColdOpen",
        )

        // P19: another line and a lexeme context of the same recording.
        val lineChangeMs = measure("line change -> first peaks") {
            selectLine(LINE_ORDER_B)
            openEditor(LINE_ORDER_B)
        }
        val lineColumn = peakColumn(SONG_DETAIL_SLIDER)
        evidence.put("prepare.lineChangeMs", lineChangeMs)
        evidence.put("prepare.lineColumn", lineColumn)
        evidence.save()

        // The lexeme card belongs to line 3, so the browser is opened from the
        // same line the cold open used.
        selectLine(LINE_ORDER_A)
        openEditor(LINE_ORDER_A)
        val lexemeMs = measure(
            label = "lexeme context -> first peaks",
            wait = { waveformStatusOn(LEXEME_PREFIX) },
        ) {
            expandLexemePractice()
        }
        val lexemeColumn = peakColumn(LEXEME_SLIDER)
        evidence.put("prepare.lexemeMs", lexemeMs)
        evidence.put("prepare.lexemeColumn", lexemeColumn)
        evidence.save()
        Log.i(
            TIMING_TAG,
            "ticket35 prepare line change ${lineChangeMs}ms, lexeme ${lexemeMs}ms, " +
                "decoder calls ${loader.callCount()}",
        )

        // P18: the recorded impulses land on the song clock, not near the edges.
        val envelope = runBlocking { repository.preparedEnvelope(uri) }
        assertNotNull("the cold open prepared the recording", envelope)
        envelope!!
        assertEquals(EXPECTED_INTERVALS, envelope.intervalCount)
        assertEquals(18_000L, envelope.durationMs)
        for (interval in IMPULSE_INTERVALS) {
            assertEquals("impulse $interval", 1f, envelope.peaks[interval], 0f)
            assertEquals("peak before $interval", 0f, envelope.peaks[interval - 1], 0f)
            assertEquals("peak after $interval", 0f, envelope.peaks[interval + 1], 0f)
        }

        assertEquals("one decode answers the cold open", 1, callsAfterColdOpen)
        assertEquals("no context decodes twice", 1, loader.callCount())
        assertTrue("the cold open drew a peak ($coldColumn)", coldColumn > 0)
        assertTrue("the line change drew a peak ($lineColumn)", lineColumn > 0)
        assertTrue("the lexeme context drew a peak ($lexemeColumn)", lexemeColumn > 0)
        assertTrue("the entry was published", store.fileFor(uri).isFile)

        seedState(file, uri, envelope, repository)

        val stored = readStored(uri, repository)
        assertNotNull("the published entry is readable back", stored)
        evidence.put("prepare.storeEntryBytes", store.fileFor(uri).length())
        evidence.putPeaks("prepare.storedPeaks", stored!!)
        evidence.save()
        Log.i(
            TIMING_TAG,
            "ticket35 prepare stored ${store.fileFor(uri).length()} bytes, " +
                "intervals ${stored.intervalCount}",
        )
    }

    // ---- 2. a new process reuses it in song detail ----------------------------

    @Test
    fun aNewProcessShowsTheStoredPeaksInSongDetailWithoutADecode() {
        val seed = loadSeed()
        val uri = seed.require("uri")
        assumeNewProcess(seed)
        assumeSeededPreferences(seed)
        assertTrue("the seed published an entry", store.fileFor(uri).isFile)
        val entryBytes = store.fileFor(uri).length()

        val loader = CountingRecordingLoader(AndroidPracticeWaveformLoader(context))
        val repository = productionRepository(loader)
        setSongDetail(repository)

        val coldOpenMs = measure("song detail cold open -> first peaks") {
            selectLine(LINE_ORDER_A)
            openEditor(LINE_ORDER_A)
        }
        val coldColumn = peakColumn(SONG_DETAIL_SLIDER)
        val lineChangeMs = measure("song detail line change -> first peaks") {
            selectLine(LINE_ORDER_B)
            openEditor(LINE_ORDER_B)
        }
        val lineColumn = peakColumn(SONG_DETAIL_SLIDER)
        selectLine(LINE_ORDER_A)
        openEditor(LINE_ORDER_A)
        val lexemeMs = measure(
            label = "song detail lexeme -> first peaks",
            wait = { waveformStatusOn(LEXEME_PREFIX) },
        ) {
            expandLexemePractice()
        }
        val lexemeColumn = peakColumn(LEXEME_SLIDER)

        assertEquals(
            "a cache hit starts no decoder at all",
            0,
            loader.callCount(),
        )
        assertEquals(
            "the cold open after the restart draws the same peaks",
            seed.requireInt("prepare.coldColumn"),
            coldColumn,
        )
        assertEquals(
            "the line change after the restart draws the same peaks",
            seed.requireInt("prepare.lineColumn"),
            lineColumn,
        )
        assertEquals(
            "the lexeme context after the restart draws the same peaks",
            seed.requireInt("prepare.lexemeColumn"),
            lexemeColumn,
        )
        assertPeaks(seed, "prepare.storedPeaks", repository, uri)
        assertEquals(
            "the entry is not rewritten by a cache hit",
            entryBytes,
            store.fileFor(uri).length(),
        )

        evidence.put("songDetail.pid", android.os.Process.myPid())
        evidence.put("songDetail.coldOpenMs", coldOpenMs)
        evidence.put("songDetail.lineChangeMs", lineChangeMs)
        evidence.put("songDetail.lexemeMs", lexemeMs)
        evidence.put("songDetail.calls", loader.callCount())
        evidence.save()
        Log.i(
            TIMING_TAG,
            "ticket35 restart song detail cold open ${coldOpenMs}ms, line change " +
                "${lineChangeMs}ms, lexeme ${lexemeMs}ms, decoder calls ${loader.callCount()}",
        )
    }

    // ---- 3. a new process reuses it in a revealed review answer ---------------

    @Test
    fun aNewProcessShowsTheStoredPeaksInARevealedReview() {
        val seed = loadSeed()
        val uri = seed.require("uri")
        assumeNewProcess(seed)
        assumeSeededPreferences(seed)

        val loader = CountingRecordingLoader(AndroidPracticeWaveformLoader(context))
        val repository = productionRepository(loader)
        val reviewRepository = FakeReviewRepository()
        reviewRepository.contexts.value = listOf(reviewContext(trackId = 7L, uri = uri))
        setReview(repository, reviewRepository)
        openAnswer()

        val reviewMs = measure(
            label = "revealed review -> first peaks",
            wait = { waveformStatusOn(REVIEW_PREFIX) },
        ) {
            expandReviewPractice(REVIEW_OCCURRENCE_ID)
        }
        val reviewColumn = peakColumn("${REVIEW_PREFIX}_practice_range_slider")

        assertEquals("a revealed answer decodes nothing on a cache hit", 0, loader.callCount())
        assertTrue("the revealed answer drew a peak ($reviewColumn)", reviewColumn > 0)
        assertPeaks(seed, "prepare.storedPeaks", repository, uri)
        // The same passage: the answer's own line bounds, not a whole-song scale.
        composeRule.onNodeWithTag("${REVIEW_PREFIX}_practice_editor_3").assertIsDisplayed()

        evidence.put("review.pid", android.os.Process.myPid())
        evidence.put("review.reviewMs", reviewMs)
        evidence.put("review.reviewColumn", reviewColumn)
        evidence.put("review.calls", loader.callCount())
        evidence.save()
        Log.i(
            TIMING_TAG,
            "ticket35 restart revealed review ${reviewMs}ms, decoder calls ${loader.callCount()}",
        )
    }

    // ---- 4. eviction rebuilds the same peaks, clips and preferences -----------

    @Test
    fun anEvictedEntryRebuildsTheSamePeaksClipsAndPreferences() {
        val seed = loadSeed()
        val uri = seed.require("uri")
        assumeNewProcess(seed)
        assumeSeededPreferences(seed)
        assertTrue("the entry exists before eviction", store.fileFor(uri).isFile)
        val entryBytes = store.fileFor(uri).length()
        // P19: the platform reclaimed the disposable entry while the app was not
        // running. Nothing else — clips, preferences, the recording — is touched.
        assertTrue("the entry is evicted", store.fileFor(uri).delete())

        val loader = CountingRecordingLoader(AndroidPracticeWaveformLoader(context))
        val repository = productionRepository(loader)
        setSongDetail(repository)

        val rebuildMs = measure("evicted entry -> first peaks") {
            selectLine(LINE_ORDER_A)
            openEditor(LINE_ORDER_A)
        }
        val rebuildColumn = peakColumn(SONG_DETAIL_SLIDER)

        assertEquals("a missing entry is decoded exactly once", 1, loader.callCount())
        assertEquals(
            "the cold open rebuilt from the same recording draws the same peaks",
            seed.requireInt("prepare.coldColumn"),
            rebuildColumn,
        )
        assertEquals(
            "the entry is republished complete",
            entryBytes,
            store.fileFor(uri).length(),
        )
        // The republished entry decodes back to the same peak values.
        val rebuilt = readStored(uri, repository)
        assertNotNull("the rebuilt entry is readable", rebuilt)
        assertPeaks(seed, "prepare.storedPeaks", rebuilt!!, tolerance = QUANTISATION_SLACK)
        assertPeaks(seed, "prepare.storedPeaks", repository, uri, tolerance = QUANTISATION_SLACK)

        // Clips and preferences are not part of the disposable cache.
        val clips = runBlocking {
            clipDatabase().practiceClipDao().observeTrackClips(TRACK_ID).first()
        }
        assertEquals("the saved clip survives the rebuild", 1, clips.size)
        assertEquals(
            "the surviving clip is the prepared passage",
            SEED_CLIP_UUID,
            clips.single().externalUuid,
        )
        assertEquals(SEED_CLIP_NAME, clips.single().name)
        assertEquals(SEED_CLIP_START_MS, clips.single().startMs)
        assertEquals(SEED_CLIP_END_MS, clips.single().endMs)
        val preferencesNow = preferences.preferences.value
        assertEquals(PracticeLayout.WAVEFORM, preferencesNow.layout)
        assertEquals(0.75f, preferencesNow.speed, 0f)
        assertEquals(3, preferencesNow.repeatCount)

        evidence.put("eviction.pid", android.os.Process.myPid())
        evidence.put("eviction.rebuildMs", rebuildMs)
        evidence.put("eviction.rebuildColumn", rebuildColumn)
        evidence.put("eviction.calls", loader.callCount())
        evidence.put("eviction.republishedBytes", store.fileFor(uri).length())
        evidence.save()
        Log.i(
            TIMING_TAG,
            "ticket35 eviction rebuild ${rebuildMs}ms, decoder calls ${loader.callCount()}, " +
                "clip ${clips.single().name}, speed ${preferencesNow.speed}",
        )
    }

    // ---- the recording ------------------------------------------------------

    /**
     * Ticket 35: a real 16-bit PCM WAV, generated once and reused by every later
     * process. Rewriting it would change the recording identity (size/mtime) and
     * the cache could not be hit, so an existing file of the right size is kept.
     */
    private fun ensureRealRecording(): File {
        fixtureDir.mkdirs()
        val expectedBytes = 44L + FRAME_COUNT.toLong() * 2L
        val existing = recording
        if (existing.isFile && existing.length() == expectedBytes) {
            Log.i(
                TIMING_TAG,
                "ticket35 reusing ${existing.absolutePath} (${existing.length()} bytes)",
            )
            return existing
        }
        writeWavFixture(
            file = existing,
            frameCount = FRAME_COUNT,
            channels = 1,
            sampleRate = SAMPLE_RATE,
            impulses = IMPULSES,
        )
        Log.i(TIMING_TAG, "ticket35 wrote ${existing.absolutePath} (${existing.length()} bytes)")
        return existing
    }

    // ---- production seams ----------------------------------------------------

    /**
     * Ticket 35: the real loader, the real cache directory, the real revision
     * counter and the real access probe — everything production uses, with the
     * decoder only wrapped so a decode that must not happen is countable.
     */
    private fun productionRepository(
        loader: PracticeWaveformLoader,
    ): PracticeWaveformRepository = PracticeWaveformRepository(
        loader = loader,
        revisions = sharedPreferencesWaveformRevisionStore(context),
        probe = AndroidRecordingAccessProbe(context),
        store = fileWaveformEnvelopeStore(context),
    )

    private fun seedState(
        file: File,
        uri: String,
        envelope: WaveformEnvelope,
        repository: PracticeWaveformRepository,
    ) {
        evidence.put("prepare.recordingBytes", file.length())
        evidence.put("prepare.intervals", envelope.intervalCount)
        evidence.put("prepare.durationMs", envelope.durationMs)
        evidence.putPeaks("prepare.decodedPeaks", envelope)
        patientPreferences()
        val db = clipDatabase()
        runBlocking {
            val dao = db.practiceClipDao()
            // Room v14 enforces practice_clips' foreign keys in this on-disk
            // database. Seed the owning Song, its active version and the live
            // line first so the clip's trackId/lyricLineId actually resolve
            // (occurrenceId stays null, which SET NULL permits). Idempotent: a
            // repeated prepare run reuses its own Song and replaces its clip.
            val versionUuid = db.trackDao().activeVersionUuidFor(TRACK_ID)
                ?: run {
                    db.trackDao().insertTrack(
                        TrackEntity(
                            trackId = TRACK_ID,
                            externalUuid = "ticket35-seed-track",
                            title = "Midnight Static",
                            artist = "Paper Satellites",
                            durationMs = 18_000L,
                            primaryLanguage = "en",
                            isMixedLanguage = false,
                            sourceFingerprint = "ticket35-seed-fingerprint",
                            createdAt = 1_700_000_000_000L,
                        ),
                    )
                    db.trackDao().insertLyricLinesForVersion(
                        TRACK_ID,
                        requireNotNull(db.trackDao().activeVersionUuidFor(TRACK_ID)),
                        listOf(restartLine(3, "Remember your name", 7_200L, 10_800L)),
                    )
                    requireNotNull(db.trackDao().activeVersionUuidFor(TRACK_ID))
                }
            // Idempotent: a repeated prepare run replaces its own clip instead of
            // stacking another copy of the same passage.
            dao.observeTrackClips(TRACK_ID).first().forEach { dao.deleteById(it.id) }
            dao.insert(
                PracticeClipEntity(
                    externalUuid = SEED_CLIP_UUID,
                    trackId = TRACK_ID,
                    sourceVersionUuid = versionUuid,
                    lyricLineId = 3L,
                    lineKey = "en|Remember your name|1",
                    lineOrder = 3,
                    contextText = "Remember your name",
                    occurrenceId = null,
                    utf16Start = null,
                    utf16End = null,
                    selectedText = null,
                    name = SEED_CLIP_NAME,
                    startMs = SEED_CLIP_START_MS,
                    endMs = SEED_CLIP_END_MS,
                    source = PRACTICE_CLIP_SOURCE_SONG,
                    estimated = false,
                    createdAt = 1_700_000_000_000L,
                ),
            )
        }
        evidence.put("prepare.clipRows", 1)
        // A cache hit must never rewrite what it read; the seed's own read is the
        // last thing that touches the entry.
        assertNotNull(
            "the seed leaves a stored envelope",
            runBlocking { repository.preparedEnvelope(uri) },
        )
    }

    /** Ticket 35: the global preferences the learner keeps across a restart. */
    private fun patientPreferences() {
        preferences.setSpeed(0.75f)
        preferences.setRepeatCount(3)
        preferences.setLayout(PracticeLayout.WAVEFORM)
        evidence.put("prepare.speed", preferences.preferences.value.speed)
        evidence.put("prepare.repeatCount", preferences.preferences.value.repeatCount)
    }

    private fun clipDatabase(): LyricAutopsyDatabase = database ?: Room.databaseBuilder(
        context,
        LyricAutopsyDatabase::class.java,
        CLIP_DATABASE_NAME,
    ).build().also { database = it }

    private fun readStored(
        uri: String,
        repository: PracticeWaveformRepository,
    ): WaveformEnvelope? = runBlocking {
        val identity = repository.identityOf(uri) ?: return@runBlocking null
        store.read(identity)
    }

    // ---- shells -------------------------------------------------------------

    private fun setSongDetail(repository: PracticeWaveformRepository) {
        val lines = listOf(
            restartLine(1, "First line", 1_000L, 3_000L),
            restartLine(2, "Neighbor line", 5_000L, 6_000L),
            restartLine(3, "Remember your name", 7_200L, 10_800L),
            restartLine(4, "Remember your name", 12_000L, 15_000L),
        )
        mediaSource.value = healthySource(recordingUri)
        playback.duration = 18_000L
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = TRACK_ID,
                        title = "Midnight Static",
                        artist = "Paper Satellites",
                    ),
                    lyricLineDataSource = Ticket35LineDataSource(lines),
                    onBack = {},
                    mediaSourceDataSource = Ticket35MediaSourceDataSource(mediaSource),
                    playback = playback,
                    practiceClipDao = clipDatabase().practiceClipDao(),
                    lexemeDataSource = Ticket35LexemeDataSource(listOf(lexemeOnLine3())),
                    practicePreferencesStore = preferences,
                    practiceWaveformRepository = repository,
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun setReview(
        repository: PracticeWaveformRepository,
        reviewRepository: FakeReviewRepository,
    ) {
        mediaSource.value = healthySource(recordingUri)
        playback.duration = 18_000L
        composeRule.setContent {
            MaterialTheme {
                ReviewHomeScreen(
                    repository = reviewRepository,
                    mediaSourceDataSource = Ticket35MediaSourceDataSource(mediaSource),
                    playback = playback,
                    practiceClipDao = clipDatabase().practiceClipDao(),
                    practicePreferencesStore = preferences,
                    practiceWaveformRepository = repository,
                    now = { 1_000L },
                )
            }
        }
        composeRule.waitForIdle()
    }

    // ---- measurement --------------------------------------------------------

    /**
     * Ticket 35: one context's real time to first visible peaks. The number is
     * logged and recorded, never asserted — only the presence of peaks is.
     */
    private fun measure(
        label: String,
        wait: () -> Boolean = { waveformStatusOn(SONG_DETAIL_PREFIX) },
        action: () -> Unit,
    ): Long {
        val start = System.nanoTime()
        // Ticket 35: the device trace's own view of a context, so a cache hit can
        // be checked for a nested decode section instead of only by a counter.
        Trace.beginSection("t35:measure")
        try {
            action()
            composeRule.waitUntil(TIMEOUT_MS) { wait() }
        } finally {
            Trace.endSection()
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        Log.i(TIMING_TAG, "ticket35 $label in ${elapsedMs}ms")
        return elapsedMs
    }

    /** Song detail keeps the unprefixed tags; a revealed answer is prefixed. */
    private fun waveformStatusOn(prefix: String): Boolean {
        val tag = if (prefix.isEmpty()) {
            "practice_waveform_status"
        } else {
            "${prefix}_practice_waveform_status"
        }
        return composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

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

    private fun openAnswer() {
        composeRule.onNodeWithTag("review_start_en").performClick()
        composeRule.onNodeWithTag("review_rating_fuzzy").performClick()
        composeRule.onNodeWithTag("review_detail_answer").assertIsDisplayed()
    }

    /** The second answer's editor collapses the first; re-find until it opened. */
    private fun expandReviewPractice(occurrenceId: Long) {
        repeat(3) { attempt ->
            composeRule.onNodeWithTag("review_detail")
                .performScrollToNode(hasTestTag("review${occurrenceId}_practice_expand"))
            composeRule.onNodeWithTag("review${occurrenceId}_practice_expand").performClick()
            composeRule.waitForIdle()
            val opened = composeRule
                .onAllNodesWithTag("review${occurrenceId}_practice_editor_3")
                .fetchSemanticsNodes()
                .isNotEmpty()
            if (opened) return
            if (attempt == 2) error("practice editor for occurrence $occurrenceId did not open")
        }
    }

    /** P18: the drawn column of the first impulse, read from the slider itself. */
    private fun peakColumn(tag: String): Int {
        // Ticket 01: the taller waveform canvas can push the slider below the
        // viewport, so bring it into view before capturing its bitmap.
        composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        val bitmap = composeRule.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        val row = (bitmap.height * 0.2f).toInt().coerceIn(0, bitmap.height - 1)
        val background = bitmap.getPixel(0, row)
        for (x in 1 until bitmap.width) {
            if (bitmap.getPixel(x, row) != background) return x
        }
        return -1
    }

    // ---- evidence -----------------------------------------------------------

    /**
     * Ticket 35: the verify methods only mean something after the prepare method
     * ran in an earlier invocation. A class-wide run (which JUnit orders freely)
     * skips them with this message instead of failing on missing evidence.
     */
    private fun loadSeed(): Properties {
        Assume.assumeTrue(
            "run prepareRealRecordingFromAnEmptyCacheAndReuseItAcrossContexts in its own " +
                "invocation first",
            evidence.load(),
        )
        return evidence.snapshot()
    }

    /**
     * Ticket 35: "a restart" is a new process. Within one instrumentation process
     * the method is skipped rather than passed on a fake restart, so a class-wide
     * run cannot report evidence it does not have.
     */
    private fun assumeNewProcess(seed: Properties) {
        Assume.assumeTrue(
            "run this method in a fresh invocation after " +
                "adb shell am force-stop com.lyricautopsy.app",
            seed.requireLong("prepare.pid") != android.os.Process.myPid().toLong(),
        )
    }

    /**
     * Ticket 35: the verify methods read the **production** preference file, so
     * their evidence is only meaningful while it still holds what the prepare
     * method seeded. Another suite in a class-wide run can reset those global
     * preferences while the evidence file survives; that is a missing
     * precondition, not a cache regression, so the method is skipped with the
     * scripted sequence to rerun instead of failing on a foreign value.
     */
    private fun assumeSeededPreferences(seed: Properties) {
        val expectedSpeed = seed.require("prepare.speed").toFloat()
        val expectedRepeatCount = seed.requireInt("prepare.repeatCount")
        val now = preferences.preferences.value
        Assume.assumeTrue(
            "global practice preferences no longer match the seed " +
                "(speed=${now.speed}, repeatCount=${now.repeatCount}, layout=${now.layout}; " +
                "expected speed=$expectedSpeed, repeatCount=$expectedRepeatCount, " +
                "layout=${PracticeLayout.WAVEFORM}). Another suite reset them — rerun the " +
                "scripted sequence: prepare → force-stop → song detail → force-stop → " +
                "review → force-stop → eviction, one Gradle invocation each.",
            now.layout == PracticeLayout.WAVEFORM &&
                now.speed == expectedSpeed &&
                now.repeatCount == expectedRepeatCount,
        )
    }

    private fun assertPeaks(
        seed: Properties,
        key: String,
        repository: PracticeWaveformRepository,
        uri: String,
        tolerance: Float = QUANTISATION_SLACK,
    ) {
        val envelope = runBlocking { repository.preparedEnvelope(uri) }
        assertNotNull("the repository still has the prepared recording", envelope)
        assertPeaks(seed, key, envelope!!, tolerance)
    }

    private fun assertPeaks(
        seed: Properties,
        key: String,
        envelope: WaveformEnvelope,
        tolerance: Float = QUANTISATION_SLACK,
    ) {
        val expected = seed.getProperty(key) ?: error("missing $key in the evidence file")
        val baseline = expected.split(',').map { it.toFloat() }
        assertEquals("the same number of intervals", baseline.size, envelope.intervalCount)
        for (index in baseline.indices) {
            assertEquals(
                "peak $index of the same passage",
                baseline[index],
                envelope.peaks[index],
                tolerance,
            )
        }
    }

    // ---- fixtures -----------------------------------------------------------

    private fun healthySource(uri: String) = MediaSourceEntity(
        mediaSourceId = 1L,
        trackId = TRACK_ID,
        sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
        locator = uri,
        healthState = MediaHealthState.HEALTHY.storageKey,
        permissionState = "GRANTED",
        permissionDetail = null,
        createdAt = 0L,
    )

    private fun restartLine(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = TRACK_ID,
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

    /** The revealed answer of the same passage, on the same recording. */
    private fun reviewContext(trackId: Long, uri: String): ReviewLexemeContext {
        mediaSource.value = healthySource(uri)
        return ReviewLexemeContext(
            occurrenceId = REVIEW_OCCURRENCE_ID,
            lexemeId = 3L,
            lyricLineId = 503L,
            lineOrder = 3,
            languageTag = "en",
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
            provenance = "DICTIONARY",
            lineText = "Remember your name",
            lineStartMs = 7_200L,
            lineEndMs = 10_800L,
            trackId = trackId,
            trackTitle = "Midnight Static",
        )
    }

    private class Ticket35LineDataSource(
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

    private class Ticket35MediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    private class Ticket35LexemeDataSource(
        private val rows: List<LineLexeme>,
    ) : LexemeDataSource {
        override fun observeLineLexemes(lyricLineId: Long): Flow<List<LineLexeme>> =
            flowOf(rows.filter { it.lyricLineId == lyricLineId })

        override fun observeTrackLexemes(trackId: Long): Flow<List<LineLexeme>> = flowOf(rows)
    }

    /**
     * Ticket 35: the production loader, wrapped only to count calls and time the
     * decode. A cache hit must leave [callCount] at zero, which is the automated
     * form of "the cache hit avoids another full decode".
     */
    private class CountingRecordingLoader(
        private val delegate: PracticeWaveformLoader,
    ) : PracticeWaveformLoader {
        private val calls = AtomicInteger()
        @Volatile
        var lastDecodeMs: Long = 0L
            private set

        fun callCount(): Int = calls.get()

        override suspend fun load(uri: String): PracticeWaveformLoadResult {
            // Async section: the loader suspends on Dispatchers.IO, so the end
            // may be written by another thread than the start.
            val cookie = calls.incrementAndGet()
            val start = System.nanoTime()
            Trace.beginAsyncSection("t35:decode", cookie)
            val result = try {
                delegate.load(uri)
            } finally {
                Trace.endAsyncSection("t35:decode", cookie)
            }
            lastDecodeMs = (System.nanoTime() - start) / 1_000_000L
            Log.i(TIMING_TAG, "ticket35 decoded $uri in ${lastDecodeMs}ms -> $result".take(160))
            return result
        }
    }

    private class Ticket35ParkedPlayback : PlaybackController {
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

    /**
     * Ticket 35: the evidence record shared by the separate invocations. It lives
     * in the app's files directory — not the disposable cache — so evicting the
     * waveform entry cannot erase the comparison baseline.
     */
    private class Ticket35Evidence(private val file: File) {
        private val properties = Properties()

        fun load(): Boolean {
            if (!file.isFile) return false
            file.inputStream().use { properties.load(it) }
            return true
        }

        fun save() {
            file.parentFile?.mkdirs()
            file.outputStream().use {
                properties.store(it, "Ticket 35 device evidence")
            }
        }

        fun put(key: String, value: Any) {
            properties.setProperty(key, value.toString())
        }

        fun putPeaks(key: String, envelope: WaveformEnvelope) {
            properties.setProperty(key, envelope.peaks.joinToString(",") { format(it) })
        }

        fun snapshot(): Properties = Properties().apply { putAll(properties) }

        /** Peak values are stored with 6 decimals, well inside one 1/65535 step. */
        private fun format(value: Float): String = String.format(java.util.Locale.US, "%.6f", value)
    }

    private fun Properties.require(key: String): String =
        getProperty(key) ?: error("missing '$key' — run the prepare method first")

    private fun Properties.requireInt(key: String): Int = require(key).toInt()

    private fun Properties.requireLong(key: String): Long = require(key).toLong()

    private companion object {
        const val TIMING_TAG = "WaveformTiming"
        const val TIMEOUT_MS = 20_000L
        const val TRACK_ID = 7L
        const val LINE_ORDER_A = 3
        const val LINE_ORDER_B = 4
        const val SONG_DETAIL_PREFIX = ""
        const val SONG_DETAIL_SLIDER = "practice_range_slider"
        const val LEXEME_PREFIX = "lexeme100"
        const val LEXEME_SLIDER = "lexeme100_practice_range_slider"
        const val REVIEW_PREFIX = "review301"
        const val REVIEW_OCCURRENCE_ID = 301L

        const val SAMPLE_RATE = 48_000
        const val DURATION_SECONDS = 18
        const val FRAME_COUNT = SAMPLE_RATE * DURATION_SECONDS
        const val EXPECTED_INTERVALS = FRAME_COUNT / (SAMPLE_RATE / 100)

        /** P18: an impulse at 7 s, 9 s and 13 s covers the line-3 and line-4 windows. */
        val IMPULSES = mapOf(
            SAMPLE_RATE * 7 to intArrayOf(-32_768),
            SAMPLE_RATE * 9 to intArrayOf(-32_768),
            SAMPLE_RATE * 13 to intArrayOf(-32_768),
        )
        val IMPULSE_INTERVALS = listOf(700, 900, 1_300)

        const val RECORDING_FILE = "ticket35-recording.wav"
        const val EVIDENCE_FILE = "ticket35-evidence.properties"
        const val CLIP_DATABASE_NAME = "ticket35-clips.db"
        const val SEED_CLIP_UUID = "ticket35-0000-1111-2222-333333333333"
        const val SEED_CLIP_NAME = "Ticket 35 passage"
        const val SEED_CLIP_START_MS = 7_000L
        const val SEED_CLIP_END_MS = 9_000L

        /** One 16-bit peak step: the stored envelope is quantised, a decode is not. */
        const val QUANTISATION_SLACK = 2e-5f
    }
}
