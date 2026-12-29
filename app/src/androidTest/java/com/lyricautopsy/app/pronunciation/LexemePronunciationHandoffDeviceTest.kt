package com.lyricautopsy.app.pronunciation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lyricautopsy.app.data.LexemeDao
import com.lyricautopsy.app.data.LexemeEntity
import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LyricAutopsyDatabase
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.MediaHealthState
import com.lyricautopsy.app.data.MediaSourceEntity
import com.lyricautopsy.app.data.MediaSourceKind
import com.lyricautopsy.app.data.OccurrenceEntity
import com.lyricautopsy.app.data.PronunciationPackEntity
import com.lyricautopsy.app.data.PronunciationRecordingEntity
import com.lyricautopsy.app.data.TrackDao
import com.lyricautopsy.app.data.TrackEntity
import com.lyricautopsy.app.data.TrackMediaSourceDataSource
import com.lyricautopsy.app.library.TrackDetailIdentity
import com.lyricautopsy.app.library.TrackDetailScreen
import com.lyricautopsy.app.playback.DefaultPlaybackCoordinator
import com.lyricautopsy.app.playback.Media3PlaybackEngineFactory
import com.lyricautopsy.app.playback.PlaybackController
import com.lyricautopsy.app.playback.PlaybackSessionPlayer
import com.lyricautopsy.app.playback.PlaybackState
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Ticket 18 on a real decoder, a real ExoPlayer and the real reader.
 *
 * Readiness is held by [HoldingPlayer] when a test needs the "prepared but not
 * handed over" boundary, so focus loss, route loss and a deliberate playback
 * are ordered by the test while decoding, focus and the output are the platform
 * ones. The song is muted; the 250 ms word fixture is not.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class LexemePronunciationHandoffDeviceTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: LyricAutopsyDatabase
    private lateinit var trackDao: TrackDao
    private lateinit var lexemeDao: LexemeDao
    private lateinit var coordinator: DefaultPlaybackCoordinator
    private lateinit var rootDir: File
    private lateinit var workRoot: File
    private lateinit var environment: AndroidPronunciationPackEnvironment
    private lateinit var songFile: File
    private lateinit var wordFile: File
    private var trackId: Long = 0L
    private var lexemeId: Long = 0L
    private val mediaSource = MutableStateFlow<MediaSourceEntity?>(null)
    private val audioManager: AudioManager = context.getSystemService(AudioManager::class.java)
    private val focusRequests = mutableListOf<AudioFocusRequest>()

    /** The managed recording the production source resolves for the speaker. */
    private val recordingFile: File
        get() = File(rootDir, "packs/ja/$GENERATION/残る_のこる.wav")

    @Before
    fun seed() {
        val token = System.nanoTime().toString()
        rootDir = File(context.filesDir, "ticket18-$token").apply { mkdirs() }
        workRoot = File(context.cacheDir, "ticket18-work-$token").apply { mkdirs() }
        songFile = File(context.filesDir, "ticket18-song-$token.wav")
        songFile.writeBytes(PronunciationPackFixtures.wavBytes(durationMs = 60_000))
        wordFile = File(context.filesDir, "ticket18-word-$token.wav")
        // Long enough that the "sounding" phase is observable on a slow emulator.
        wordFile.writeBytes(PronunciationPackFixtures.wavBytes(durationMs = 1_200))
        mediaSource.value = MediaSourceEntity(
            mediaSourceId = 1L,
            trackId = 0L,
            sourceKind = MediaSourceKind.LOCAL_FILE.storageKey,
            locator = "file://${songFile.absolutePath}",
            healthState = MediaHealthState.HEALTHY.storageKey,
            permissionState = "GRANTED",
            permissionDetail = null,
            createdAt = 0L,
        )
        environment = AndroidPronunciationPackEnvironment(context, rootDir, workRoot)
        database = Room.inMemoryDatabaseBuilder(context, LyricAutopsyDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        trackDao = database.trackDao()
        lexemeDao = database.lexemeDao()
        runBlocking { seedLibrary() }
        coordinator = DefaultPlaybackCoordinator(Media3PlaybackEngineFactory(context))
        onMain { coordinator.setVolume(0f) }
    }

    @After
    fun tearDown() {
        focusRequests.forEach { audioManager.abandonAudioFocusRequest(it) }
        focusRequests.clear()
        onMain { coordinator.release() }
        if (::database.isInitialized) runCatching { database.close() }
        rootDir.deleteRecursively()
        workRoot.deleteRecursively()
        songFile.delete()
        wordFile.delete()
    }

    @Test
    fun aReadyRecordingParksThePlayingSongOnceAndTheSongStaysPausedUntilResume() {
        setScreen(pronunciationWith(MediaPlayerLexemePronunciationPlayer(context)))
        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }
        awaitUntil("the song advances") { onMain { coordinator.mainPositionMs() } > 0L }
        val preparedAt = onMain { coordinator.mainPositionMs() }

        clickSpeaker()
        awaitSpeech("the recording starts")

        // The song is parked at the position the learner heard, and the visible
        // speaker says the recording owns the audio.
        val parked = coordinator.state.value
        assertTrue("expected a paused song, was $parked", parked is PlaybackState.MainPaused)
        assertNotEquals(0L, (parked as PlaybackState.MainPaused).positionMs)
        assertTrue((parked.positionMs - preparedAt).let { it >= -1_500L && it <= 4_000L })
        assertFalse(onMain { coordinator.isMainPlaying() })
        assertEquals(
            LexemePronunciationState.Speaking(nokoruOwner(), "rec-nokoru", "标准音"),
            speechState(),
        )

        // The end of the recording leaves the song paused: no automatic restart.
        awaitUntil("the recording ends") { speechState() !is LexemePronunciationState.Speaking }
        assertEquals(LexemePronunciationState.Idle, speechState())
        assertTrue(coordinator.state.value is PlaybackState.MainPaused)
        assertFalse(onMain { coordinator.isMainPlaying() })

        // Only the explicit reader control resumes it, from the parked position.
        composeRule.onNodeWithTag("main_play_pause").performClick()
        awaitUntil("the song resumes") { coordinator.state.value is PlaybackState.PlayingMain }
        val resumedAt = onMain { coordinator.mainPositionMs() }
        assertTrue("resumed at $resumedAt instead of $preparedAt", resumedAt + 1_500L >= preparedAt)
        assertEquals(LexemePronunciationState.Idle, speechState())
    }

    @Test
    fun aMediaSessionPlayDuringPreparationCancelsThePendingRecording() {
        val gate = ManualSourceGate()
        val spy = SpyPlayer(MediaPlayerLexemePronunciationPlayer(context))
        setScreen(pronunciationWith(spy, source = gatedSource(gate)))
        startSong()
        onMain { coordinator.pauseMain() }
        awaitUntil("the song is paused") { coordinator.state.value is PlaybackState.MainPaused }

        clickSpeaker()
        awaitPreparing()

        // The notification and the headphone key both reach this session play.
        val session = onMain { PlaybackSessionPlayer(coordinator) }
        try {
            onMain { session.play() }
            awaitUntil("the song resumes from the session") {
                coordinator.state.value is PlaybackState.PlayingMain
            }
            gate.open()
            composeRule.waitForIdle()
            assertEquals(LexemePronunciationState.Idle, speechState())
            assertEquals(0, spy.starts)
            assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
        } finally {
            onMain { session.release() }
        }
    }

    @Test
    fun aMediaSessionPlayDuringSpeechLeavesOnlyTheSongPlaying() {
        val spy = SpyPlayer(MediaPlayerLexemePronunciationPlayer(context))
        setScreen(pronunciationWith(spy))
        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }

        clickSpeaker()
        awaitSpeech("the recording starts")

        val session = onMain { PlaybackSessionPlayer(coordinator) }
        try {
            onMain { session.play() }
            awaitUntil("the song resumes from the session") {
                coordinator.state.value is PlaybackState.PlayingMain
            }
            assertEquals(LexemePronunciationState.Idle, speechState())
            assertNotEquals(0, spy.stops)
        } finally {
            onMain { session.release() }
        }
    }

    @Test
    fun backgroundingTheReaderCancelsSpeechAndReturningNeverRestartsIt() {
        setScreen(pronunciationWith(MediaPlayerLexemePronunciationPlayer(context)))
        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }

        clickSpeaker()
        awaitSpeech("the recording starts")

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        awaitUntil("backgrounding ends the recording") {
            speechState() !is LexemePronunciationState.Speaking
        }
        val parked = coordinator.state.value
        assertEquals(LexemePronunciationState.Idle, speechState())

        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitForIdle()
        // Returning is silent: no restart and the parked song keeps its position.
        assertEquals(LexemePronunciationState.Idle, speechState())
        assertEquals(parked, coordinator.state.value)
        assertFalse(onMain { coordinator.isMainPlaying() })
    }

    @Test
    fun anUndecodableRecordingFailsBeforeTheSongIsParked() {
        recordingFile.writeBytes("this is not an audio file".toByteArray())
        setScreen(pronunciationWith(MediaPlayerLexemePronunciationPlayer(context)))
        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }

        clickSpeaker()

        awaitUntil("the failure is stated on the card") {
            cardStatusNodes().isNotEmpty()
        }
        assertEquals(LexemePronunciationState.Idle, speechState())
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
        assertTrue(onMain { coordinator.isMainPlaying() })
    }

    @Test
    fun aRefusedAudioFocusDuringPreparationFailsBeforeTheSongIsParked() {
        val holding = HoldingPlayer(MediaPlayerLexemePronunciationPlayer(context, ManualGate(refuseFocus = true)))
        setScreen(pronunciationWith(holding))
        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }

        clickSpeaker()
        awaitUntil("the decoder prepared the recording") { holding.prepared }
        onMain { holding.deliverReady() }

        awaitUntil("the refused handoff is stated on the card") { cardStatusNodes().isNotEmpty() }
        assertEquals(0, holding.starts)
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
        assertTrue(onMain { coordinator.isMainPlaying() })
    }

    /** The status line lives inside the card's merged column, so read the raw tree. */
    private fun cardStatusNodes() = composeRule
        .onAllNodesWithTag("lexeme_speaker_status_$lexemeId", useUnmergedTree = true)
        .fetchSemanticsNodes()

    @Test
    fun losingAudioFocusDuringSpeechEndsItAndNeverRestartsTheSong() {
        setScreen(pronunciationWith(MediaPlayerLexemePronunciationPlayer(context)))
        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }

        clickSpeaker()
        awaitSpeech("the recording starts")

        requestCompetingFocus()

        awaitUntil("focus loss ends the recording") {
            speechState() is LexemePronunciationState.Idle
        }
        assertTrue(coordinator.state.value is PlaybackState.MainPaused)
        assertFalse(onMain { coordinator.isMainPlaying() })

        // Focus regain is not a reason to restart anything.
        focusRequests.forEach { audioManager.abandonAudioFocusRequest(it) }
        focusRequests.clear()
        Thread.sleep(300L)
        assertEquals(LexemePronunciationState.Idle, speechState())
        assertFalse(onMain { coordinator.isMainPlaying() })
    }

    @Test
    fun losingTheOutputRouteDuringPreparationCancelsWithoutParkingTheSong() {
        val gate = ManualGate()
        val holding = HoldingPlayer(MediaPlayerLexemePronunciationPlayer(context, gate))
        setScreen(pronunciationWith(holding))
        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }

        clickSpeaker()
        awaitUntil("the decoder prepared the recording") { holding.prepared }

        // The wired or Bluetooth output disappeared, even for a moment.
        gate.lose()
        awaitUntil("route loss cancels the prepared recording") {
            speechState() is LexemePronunciationState.Idle
        }
        assertEquals(0, holding.starts)
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)

        // Reconnection is silent too: nothing starts again.
        gate.reconnect()
        Thread.sleep(300L)
        assertEquals(LexemePronunciationState.Idle, speechState())
        assertEquals(0, holding.starts)
    }

    @Test
    fun losingTheOutputRouteDuringSpeechNeverReachesTheSpeaker() {
        val gate = ManualGate()
        val spy = SpyPlayer(MediaPlayerLexemePronunciationPlayer(context, gate))
        setScreen(pronunciationWith(spy))
        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }

        clickSpeaker()
        awaitSpeech("the recording starts")

        gate.lose()

        awaitUntil("route loss ends the recording") {
            speechState() is LexemePronunciationState.Idle
        }
        assertNotEquals(0, spy.stops)
        assertTrue(coordinator.state.value is PlaybackState.MainPaused)
        assertFalse(onMain { coordinator.isMainPlaying() })

        gate.reconnect()
        Thread.sleep(300L)
        assertEquals(LexemePronunciationState.Idle, speechState())
        assertFalse(onMain { coordinator.isMainPlaying() })
    }

    @Test
    fun thePracticeDraftAndParkedPositionSurviveTheHandoff() {
        setScreen(pronunciationWith(MediaPlayerLexemePronunciationPlayer(context)))

        // A draft inside the same card that owns the speaker: the takeover must
        // leave the written boundaries exactly as typed.
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag("lexeme_card_$lexemeId"))
        composeRule.onNodeWithTag("lexeme_card_$lexemeId").performClick()
        composeRule.waitForIdle()
        val expander = "lexeme${lexemeId}_practice_expand"
        composeRule.onNodeWithTag("lexeme_browser").performScrollToNode(hasTestTag(expander))
        composeRule.onNodeWithTag(expander).performClick()
        composeRule.waitForIdle()
        val startInput = "lexeme${lexemeId}_practice_start_time_input"
        val endInput = "lexeme${lexemeId}_practice_end_time_input"
        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag(startInput))
        setEndpoint(startInput, "6.500")
        setEndpoint(endInput, "9.500")

        startSong()
        awaitUntil("song plays") { coordinator.state.value is PlaybackState.PlayingMain }
        awaitUntil("the song advances") { onMain { coordinator.mainPositionMs() } > 0L }
        val preparedAt = onMain { coordinator.mainPositionMs() }

        clickSpeaker()
        awaitSpeech("the recording starts")
        val parked = coordinator.state.value as PlaybackState.MainPaused
        assertTrue((parked.positionMs - preparedAt).let { it >= -1_500L && it <= 4_000L })

        composeRule.onNodeWithTag("lexeme_browser")
            .performScrollToNode(hasTestTag(startInput))
        composeRule.onNodeWithTag(startInput).assertTextContains("6.500", substring = true)
        composeRule.onNodeWithTag(endInput).assertTextContains("9.500", substring = true)
        assertEquals(parked, coordinator.state.value)
        assertFalse(onMain { coordinator.isMainPlaying() })
    }

    private fun setEndpoint(tag: String, value: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.onNodeWithTag(tag).performTextClearance()
        composeRule.onNodeWithTag(tag).performTextInput(value)
        composeRule.waitForIdle()
    }

    private fun nokoruOwner() = LexemePronunciationOwner(lexemeId, "ja", "残る", "のこる")

    private fun setScreen(pronunciation: LexemePronunciation, lexemeMode: Boolean = true) {
        lastPronunciation = pronunciation
        composeRule.setContent {
            MaterialTheme {
                TrackDetailScreen(
                    track = TrackDetailIdentity(
                        trackId = trackId,
                        title = "残る歌",
                        artist = "青葉 航",
                        primaryLanguage = "ja",
                    ),
                    lyricLineDataSource = trackDao,
                    onBack = {},
                    mediaSourceDataSource = FakeMediaSourceDataSource(mediaSource),
                    playback = coordinator,
                    lexemeDataSource = lexemeDao,
                    lexemePronunciation = pronunciation,
                )
            }
        }
        composeRule.onNodeWithTag("lyric_study_body").assertIsDisplayed()
        if (lexemeMode) openLexemeMode()
    }

    private fun openLexemeMode() {
        composeRule.onNodeWithTag("mode_lexemes").performClick()
        composeRule.waitUntil(TIMEOUT_MS) {
            composeRule.onAllNodes(hasTestTag("lexeme_speaker_$lexemeId") and hasText("朗读"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun startSong() {
        composeRule.onNodeWithTag("main_play_pause").performClick()
    }

    private fun clickSpeaker() {
        composeRule.onNodeWithTag("lexeme_speaker_$lexemeId").performClick()
    }

    private fun pronunciationWith(
        player: LexemePronunciationPlayer,
        source: LexemePronunciationSource = RoomLexemePronunciationSource(
            database.pronunciationPackDao(),
            environment,
        ),
        playback: PlaybackController? = coordinator,
    ) = DefaultLexemePronunciation(source, player, playback)

    private fun gatedSource(gate: ManualSourceGate): LexemePronunciationSource =
        object : LexemePronunciationSource {
            private val room = RoomLexemePronunciationSource(
                database.pronunciationPackDao(),
                environment,
            )

            override suspend fun candidates(
                owner: LexemePronunciationOwner,
            ): List<LexemePronunciationCandidate> {
                gate.await()
                return room.candidates(owner)
            }
        }

    private fun speechState(): LexemePronunciationState =
        lastPronunciation?.state?.value ?: LexemePronunciationState.Idle

    private var lastPronunciation: LexemePronunciation? = null

    private fun awaitSpeech(label: String) {
        awaitUntil(label) { speechState() is LexemePronunciationState.Speaking }
    }

    private fun awaitPreparing() {
        awaitUntil("the recording is being prepared") {
            speechState() is LexemePronunciationState.Preparing
        }
    }

    private fun requestCompetingFocus() {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .build()
        onMain { audioManager.requestAudioFocus(request) }
        focusRequests += request
    }

    private fun awaitUntil(label: String, timeoutMs: Long = TIMEOUT_MS, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(40L)
        }
        throw AssertionError("timed out waiting for $label; speech=${speechState()} state=${coordinator.state.value}")
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private suspend fun seedLibrary() {
        trackId = trackDao.insertTrack(
            TrackEntity(
                externalUuid = "uuid-t18-song",
                title = "残る歌",
                artist = "青葉 航",
                durationMs = 20_000L,
                primaryLanguage = "ja",
                sourceFingerprint = "fingerprint-t18",
                createdAt = 1_700_000_000_000L,
            ),
        )
        mediaSource.value = mediaSource.value?.copy(trackId = trackId)
        trackDao.insertLyricLines(
            listOf(
                line(order = 1, text = "君の声がまだ心に残っている。"),
                line(order = 2, text = "残る声"),
            ),
        )
        val lines = trackDao.observeLyricLines(trackId).first()
        lexemeId = lexemeDao.insertLexeme(
            LexemeEntity(
                externalUuid = "uuid-t18-nokoru",
                language = "ja",
                normalizedForm = "残る",
                displayForm = "残る",
                partOfSpeech = "动词",
                ipa = null,
                reading = "のこる",
                baseMeaning = "留下；残留",
                meaningSource = LexemeProvenance.DICTIONARY.storageKey,
                createdAt = 1_700_000_000_000L,
                recognitionDefault = 1,
            ),
        )
        lexemeDao.insertOccurrences(
            listOf(
                OccurrenceEntity(
                    lexemeId = lexemeId,
                    lyricLineId = lines.single { it.lineOrder == 1 }.lyricLineId,
                    language = "ja",
                    surface = "残って",
                    utf16Start = 8,
                    utf16End = 11,
                    contextualMeaning = null,
                    provenance = null,
                    createdAt = 1_700_000_000_000L,
                ),
            ),
        )
        seedRecording()
    }

    private suspend fun seedRecording() {
        val dao = database.pronunciationPackDao()
        recordingFile.parentFile?.mkdirs()
        recordingFile.writeBytes(wordFile.readBytes())
        dao.insertPack(
            PronunciationPackEntity(
                packUuid = PACK_UUID,
                language = "ja",
                packageId = "ja-core",
                version = "1.0.0",
                displayName = "日语基础发音",
                enabled = true,
                priority = 0,
                generation = GENERATION,
            ),
        )
        dao.insertRecordings(
            listOf(
                PronunciationRecordingEntity(
                    recordingUuid = "rec-nokoru",
                    packUuid = PACK_UUID,
                    sourceId = "rec-nokoru",
                    normalizedForm = "残る",
                    readingKey = "のこる",
                    label = "标准音",
                    sourceOrder = 0,
                    contentSha256 = "sha-nokoru",
                    byteSize = wordFile.length(),
                    durationMs = 250L,
                    relativePath = "packs/ja/$GENERATION/残る_のこる.wav",
                ),
            ),
        )
    }

    private fun line(order: Int, text: String) = LyricLineEntity(
        trackId = trackId,
        lineOrder = order,
        rawStartTimeMs = order * 6_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = order * 6_000L,
        endTimeMs = order * 6_000L + 5_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "ja",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private class FakeMediaSourceDataSource(
        private val source: MutableStateFlow<MediaSourceEntity?>,
    ) : TrackMediaSourceDataSource {
        override fun observeMediaSource(trackId: Long): Flow<MediaSourceEntity?> = source
    }

    /** Records the decoder seam's calls so "never started" is observable. */
    private class SpyPlayer(
        private val real: MediaPlayerLexemePronunciationPlayer,
    ) : LexemePronunciationPlayer {
        var starts = 0
        var stops = 0

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) =
            real.prepare(file, listener)

        override fun arm(): Boolean = real.arm()

        override fun start(): Boolean {
            val started = real.start()
            if (started) starts += 1
            return started
        }

        override fun stop() {
            stops += 1
            real.stop()
        }
    }

    /**
     * The real decoder prepares the file, but readiness is not handed over until
     * the test says so: that is exactly the "prepared, song still running" state.
     */
    private class HoldingPlayer(
        private val real: MediaPlayerLexemePronunciationPlayer,
    ) : LexemePronunciationPlayer {
        private var heldListener: LexemePronunciationPlayerListener? = null
        @Volatile
        var prepared = false
        var starts = 0

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            heldListener = listener
            real.prepare(
                file,
                object : LexemePronunciationPlayerListener {
                    override fun onReady() {
                        prepared = true
                    }

                    override fun onFailed(reason: String) = listener.onFailed(reason)

                    override fun onInterrupted(reason: String) = listener.onInterrupted(reason)

                    override fun onCompleted() = listener.onCompleted()
                },
            )
        }

        /** The test decides when the prepared recording becomes ready. */
        fun deliverReady() {
            heldListener?.onReady()
        }

        override fun arm(): Boolean = real.arm()

        override fun start(): Boolean {
            val started = real.start()
            if (started) starts += 1
            return started
        }

        override fun stop() = real.stop()
    }

    /** A controllable route and focus: loss, refusal and reconnection are events. */
    private class ManualGate(
        private val refuseFocus: Boolean = false,
    ) : PronunciationAudioGate {
        private var listener: PronunciationAudioGate.Listener? = null
        var focusHeld = false
            private set
        var focusRequests = 0
            private set

        override fun startWatching(listener: PronunciationAudioGate.Listener) {
            this.listener = listener
        }

        override fun acquireFocus(): Boolean {
            focusRequests += 1
            if (refuseFocus) return false
            focusHeld = true
            return true
        }

        override fun release() {
            focusHeld = false
            listener = null
        }

        override fun preferredOutputDevice(): AudioDeviceInfo? = null

        fun lose() {
            listener?.onLost()
        }

        fun reconnect() = Unit
    }

    /** Holds the database lookup so the request stays in "preparing". */
    private class ManualSourceGate {
        private val gate = CompletableDeferred<Unit>()

        suspend fun await() = gate.await()

        fun open() {
            gate.complete(Unit)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 15_000L
        const val PACK_UUID = "pack-t18-ja"
        const val GENERATION = "gen-t18"
    }
}
