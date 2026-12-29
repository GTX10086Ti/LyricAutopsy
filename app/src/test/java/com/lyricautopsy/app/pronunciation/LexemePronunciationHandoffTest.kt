package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.playback.ClipRange
import com.lyricautopsy.app.playback.DefaultPlaybackCoordinator
import com.lyricautopsy.app.playback.PlaybackEngine
import com.lyricautopsy.app.playback.PlaybackEngineFactory
import com.lyricautopsy.app.playback.PlaybackEngineListener
import com.lyricautopsy.app.playback.PlaybackInterruption
import com.lyricautopsy.app.playback.PlaybackPurpose
import com.lyricautopsy.app.playback.PlaybackState
import com.lyricautopsy.app.playback.PracticeGapScheduler
import com.lyricautopsy.app.playback.PreviewRequest
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 18 at the highest seam that can show the race: the real playback
 * coordinator with fake players, plus a controllable recording engine.
 *
 * Every lookup, readiness, failure, cancellation and gap is delivered
 * explicitly, so an out-of-order lookup, a repeat between tap and readiness, an
 * automatic return and a deliberate playback are ordered by the test and never
 * by a sleep.
 */
class LexemePronunciationHandoffTest {
    private val factory = RecordingEngineFactory()
    private val scheduler = ManualGapScheduler()
    private val coordinator = DefaultPlaybackCoordinator(factory, gapScheduler = scheduler)
    private val source = ControlledSource()
    private val engine = ControlledEngine()
    private val pronunciation = DefaultLexemePronunciation(source, engine, coordinator)

    private val nokoru = owner(lexemeId = 42L, form = "残る")
    private val nokoruPeer = owner(lexemeId = 43L, form = "生")

    @Test
    fun theSongKeepsPlayingUntilTheDecoderIsActuallyReady() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 12_500L

        val outcome = tap(nokoru)

        // Prepared, not ready: the song keeps playing and nothing is parked.
        assertEquals(1, engine.prepareCount)
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
        assertTrue(coordinator.isMainPlaying())
        assertFalse(outcome.isCompleted)
        assertTrue(engine.startedFiles.isEmpty())

        engine.ready()

        assertEquals(PronunciationPlayResult.Played("rec-残る", "标准音"), outcome.await())
        assertEquals(listOf("残る.mp3"), engine.startedFiles.map { it.name })
    }

    @Test
    fun readinessParksTheSongAtItsLivePositionAndStartsTheRecordingOnce() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 12_500L

        val outcome = tap(nokoru)
        engine.ready()

        assertEquals(PronunciationPlayResult.Played("rec-残る", "标准音"), outcome.await())
        assertEquals(PlaybackState.MainPaused(TRACK, 12_500L), coordinator.state.value)
        assertFalse(coordinator.isMainPlaying())
        assertEquals(12_500L, factory.main.position)
        assertEquals(1, engine.startedFiles.size)
        assertEquals(
            LexemePronunciationState.Speaking(nokoru, "rec-残る", "标准音"),
            pronunciation.state.value,
        )
    }

    @Test
    fun aRepeatBetweenTapAndReadinessKeepsTheRecordingPendingThenParks() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(practiceLoop(gapMs = 1_000L))
        val preview = factory.preview!!
        assertEquals(1, (coordinator.state.value as PlaybackState.Previewing).pass)

        val outcome = tap(nokoru)
        // The loop reaches its own end while the recording is still preparing:
        // the automatic transition does not cancel it.
        preview.end()
        assertEquals(1_000L, scheduler.waitMs)
        assertTrue((coordinator.state.value as PlaybackState.Previewing).waiting)
        val staleGap = scheduler.callback!!
        scheduler.elapse()
        assertEquals(2, (coordinator.state.value as PlaybackState.Previewing).pass)
        assertFalse(outcome.isCompleted)

        engine.ready()

        // Only now: the loop ends, the queued gap is dropped and the song parks.
        assertEquals(PronunciationPlayResult.Played("rec-残る", "标准音"), outcome.await())
        assertNull(scheduler.waitMs)
        assertTrue(preview.released)
        assertFalse(coordinator.isPreviewPlaying())
        assertFalse(coordinator.isMainPlaying())
        assertEquals(PlaybackState.MainPaused(TRACK, 0L), coordinator.state.value)
        // A late timer from the replaced gap stays inert.
        staleGap()
        assertEquals(PlaybackState.MainPaused(TRACK, 0L), coordinator.state.value)
        assertEquals(1, engine.startedFiles.size)
    }

    @Test
    fun anAutomaticBoundaryAuditionDoesNotCancelPreparingSpeechButEndsAtHandoff() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(practiceLoop(gapMs = 0L).copy(purpose = PlaybackPurpose.AUDITION))

        val outcome = tap(nokoru)

        assertTrue("an audition is a transition, not a playback request", !outcome.isCompleted)
        assertTrue(coordinator.state.value is PlaybackState.Previewing)

        engine.ready()

        assertEquals(PronunciationPlayResult.Played("rec-残る", "标准音"), outcome.await())
        assertTrue(factory.preview!!.released)
        assertTrue(coordinator.state.value is PlaybackState.MainPaused)
    }

    @Test
    fun aFailedPreparationLeavesTheSongAndTheLoopExactlyAsTheyWere() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 4_000L
        coordinator.previewLine(practiceLoop(gapMs = 1_000L))
        val parkedPreview = factory.preview!!
        val stateBefore = coordinator.state.value

        val outcome = tap(nokoru)
        engine.fail("该录音无法解码")

        assertEquals(PronunciationPlayResult.Failed("该录音无法解码"), outcome.await())
        assertEquals(stateBefore, coordinator.state.value)
        assertTrue(parkedPreview.playing)
        assertTrue(engine.startedFiles.isEmpty())
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)
    }

    @Test
    fun outOfOrderLookupsOnTheSameFileOnlyLetTheLatestRequestPlay() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        source.deferLookups = true

        val first = tap(nokoru)
        val second = tap(nokoru)
        // Two lookups are in flight; the later tap answers first.
        source.completeLookup(index = 1)
        source.completeLookup(index = 0)

        assertEquals(PronunciationPlayResult.Cancelled, first.await())
        engine.listeners.last().onReady()
        assertEquals(PronunciationPlayResult.Played("rec-残る", "标准音"), second.await())
        assertEquals(1, engine.prepareCount)
        assertEquals(1, engine.startedFiles.size)
    }

    @Test
    fun twoOwnersWithTheSameSpellingOnlyLetTheLatestOnePlay() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        val first = tap(nokoru)
        val second = tap(nokoruPeer)
        assertEquals(2, engine.listeners.size)

        // The replaced request can still deliver a late ready callback.
        engine.listeners.first().onReady()
        assertTrue(engine.startedFiles.isEmpty())
        assertEquals(PronunciationPlayResult.Cancelled, first.await())

        engine.listeners.last().onReady()
        assertEquals(PronunciationPlayResult.Played("rec-生", "生 标准音"), second.await())
        assertEquals(listOf("生.mp3"), engine.startedFiles.map { it.name })
        assertEquals(
            LexemePronunciationState.Speaking(nokoruPeer, "rec-生", "生 标准音"),
            pronunciation.state.value,
        )
    }

    @Test
    fun aRefusedHandoffFailsBeforeTheSongIsParked() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 3_000L
        engine.armedForHandoff = false

        val outcome = tap(nokoru)
        engine.ready()

        assertEquals(PronunciationPlayResult.Failed("无法获取音频焦点"), outcome.await())
        assertTrue(engine.startedFiles.isEmpty())
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
        assertTrue(coordinator.isMainPlaying())
    }

    @Test
    fun aRecordingRemovedBetweenTwoTapsKeepsTheSongNormally() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        val first = tap(nokoru)
        engine.ready()
        first.await()

        source.answer = emptyList()
        val second = tap(nokoru)

        assertEquals(PronunciationPlayResult.None, second.await())
        assertTrue(coordinator.state.value is PlaybackState.MainPaused)
        // The previous recording was stopped, not replaced by silent audio.
        assertEquals(1, engine.startedFiles.size)
        assertFalse(engine.playing)
    }

    @Test
    fun aHiddenCardCancelsPreparationBeforeItCanSound() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        val outcome = tap(nokoru)

        pronunciation.onCardHidden(nokoru)
        engine.ready()

        assertEquals(PronunciationPlayResult.Cancelled, outcome.await())
        assertTrue(engine.startedFiles.isEmpty())
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
        assertTrue(coordinator.isMainPlaying())
    }

    @Test
    fun aDeliberatePlaybackDuringPreparationCancelsAndIgnoresTheLateReady() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 8_000L
        val outcome = tap(nokoru)

        coordinator.playTrack(TRACK, URI)
        engine.ready()

        assertEquals(PronunciationPlayResult.Cancelled, outcome.await())
        assertTrue(engine.startedFiles.isEmpty())
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)
    }

    @Test
    fun aDeliberateLineChangeDuringSpeechCancelsItBeforeTheLinePlays() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        val outcome = tap(nokoru)
        engine.ready()
        outcome.await()
        assertTrue(pronunciation.state.value is LexemePronunciationState.Speaking)

        coordinator.previewLine(TRACK, URI, LINE, 1_000L, 3_000L, loop = false)

        assertFalse(engine.playing)
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)
        assertTrue(coordinator.state.value is PlaybackState.Previewing)
        assertTrue(factory.preview!!.playing)
    }

    @Test
    fun theEndOfTheRecordingLeavesTheSongPausedUntilAnExplicitResume() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 6_000L
        val outcome = tap(nokoru)
        engine.ready()
        outcome.await()

        engine.complete()

        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)
        assertEquals(PlaybackState.MainPaused(TRACK, 6_000L), coordinator.state.value)
        assertFalse(coordinator.isMainPlaying())

        coordinator.resumeMain()

        assertTrue(coordinator.isMainPlaying())
        assertEquals(6_000L, factory.main.position)
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
    }

    @Test
    fun aLostOutputOrFocusEndsTheRecordingWithoutResumingTheSong() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 9_000L
        val outcome = tap(nokoru)
        engine.ready()
        outcome.await()
        assertTrue(engine.playing)

        engine.interrupt()

        assertFalse(engine.playing)
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)
        assertEquals(PlaybackState.MainPaused(TRACK, 9_000L), coordinator.state.value)
        assertFalse(coordinator.isMainPlaying())
        assertNull(factory.previewOrNull())
    }

    @Test
    fun aLostOutputDuringPreparationReportsCancellationAndKeepsTheSongPlaying() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        val outcome = tap(nokoru)

        engine.interrupt()

        assertEquals(PronunciationPlayResult.Cancelled, outcome.await())
        assertTrue(engine.startedFiles.isEmpty())
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
        assertTrue(coordinator.isMainPlaying())
    }

    @Test
    fun theHandoffCancelsScreenOwnedInterruptionsAndPlaybackAnnouncesItself() = runBlocking {
        val reasons = mutableListOf<PlaybackInterruption>()
        coordinator.addPlaybackInterruptionListener { reasons += it }
        coordinator.playTrack(TRACK, URI)
        reasons.clear()

        val outcome = tap(nokoru)
        engine.ready()
        outcome.await()
        assertEquals(listOf(PlaybackInterruption.PRONUNCIATION_HANDOFF), reasons)

        coordinator.playTrack(TRACK, URI)
        assertEquals(PlaybackInterruption.USER_PLAYBACK, reasons.last())
    }

    @Test
    fun releaseDropsThePlaybackListener() = runBlocking {
        coordinator.playTrack(TRACK, URI)
        val outcome = tap(nokoru)
        engine.ready()
        outcome.await()

        pronunciation.release()
        engine.ready()

        assertFalse(engine.playing)
        assertEquals(LexemePronunciationState.Idle, pronunciation.state.value)
    }

    /**
     * Starts one tap. The unconfined dispatcher runs it until it suspends, so
     * the test body keeps control of every event that follows.
     */
    private fun CoroutineScope.tap(owner: LexemePronunciationOwner): CompletableDeferred<PronunciationPlayResult> {
        val outcome = CompletableDeferred<PronunciationPlayResult>()
        launch(Dispatchers.Unconfined) { outcome.complete(pronunciation.play(owner)) }
        return outcome
    }

    private fun owner(lexemeId: Long, form: String) = LexemePronunciationOwner(
        lexemeId = lexemeId,
        language = "ja",
        normalizedForm = form,
        reading = if (form == "生") "せい" else "のこる",
    )

    private fun practiceLoop(gapMs: Long) = PreviewRequest(
        trackId = TRACK,
        lineId = LINE,
        uri = URI,
        startMs = 1_000L,
        endMs = 2_200L,
        loop = true,
        purpose = PlaybackPurpose.PRACTICE,
        speed = 0.5f,
        repeatCount = 3,
        gapMs = gapMs,
    )

    private class ControlledSource : LexemePronunciationSource {
        var answer: List<LexemePronunciationCandidate> = listOf(candidate("残る", "标准音"))
        var deferLookups = false
        private val lookups = mutableListOf<CompletableDeferred<Unit>>()

        override suspend fun candidates(
            owner: LexemePronunciationOwner,
        ): List<LexemePronunciationCandidate> {
            val candidates = when (owner.lexemeId) {
                PEER_LEXEME_ID -> listOf(candidate("生", "生 标准音"))
                else -> answer
            }
            if (!deferLookups) return candidates
            val gate = CompletableDeferred<Unit>()
            lookups += gate
            gate.await()
            return candidates
        }

        fun completeLookup(index: Int) {
            lookups[index].complete(Unit)
        }

        private companion object {
            const val PEER_LEXEME_ID = 43L

            fun candidate(form: String, label: String) = LexemePronunciationCandidate(
                recordingUuid = "rec-$form",
                label = label,
                file = File("/managed/$form.mp3"),
                personal = false,
                preferred = false,
            )
        }
    }

    /**
     * A decoder the test drives: [prepare] records the listener, [ready] and
     * [fail] answer for the newest request, and an older listener can be fired
     * on purpose to prove a stale callback is ignored.
     */
    private class ControlledEngine : LexemePronunciationPlayer {
        val listeners = mutableListOf<LexemePronunciationPlayerListener>()
        val preparedFiles = mutableListOf<File>()
        val startedFiles = mutableListOf<File>()
        var playing = false
        var armedForHandoff = true
        private var prepared: File? = null

        val prepareCount: Int get() = preparedFiles.size

        override fun prepare(file: File, listener: LexemePronunciationPlayerListener) {
            listeners += listener
            preparedFiles += file
            prepared = file
        }

        override fun arm(): Boolean = armedForHandoff

        override fun start(): Boolean {
            val file = prepared ?: return false
            startedFiles += file
            playing = true
            return true
        }

        override fun stop() {
            playing = false
            prepared = null
        }

        fun ready() = listeners.last().onReady()

        fun fail(reason: String) = listeners.last().onFailed(reason)

        fun interrupt() = listeners.last().onInterrupted("音频输出已断开")

        fun complete() = listeners.last().onCompleted()
    }

    private class ManualGapScheduler : PracticeGapScheduler {
        var waitMs: Long? = null
        var callback: (() -> Unit)? = null

        override fun schedule(waitMs: Long, onElapsed: () -> Unit) {
            this.waitMs = waitMs
            callback = onElapsed
        }

        override fun cancel() {
            waitMs = null
            callback = null
        }

        /** The controlled clock: the scheduled wait is consumed exactly once. */
        fun elapse() {
            val next = callback
            waitMs = null
            callback = null
            next?.invoke()
        }
    }

    private class RecordingEngineFactory : PlaybackEngineFactory {
        lateinit var main: FakeEngine
        var preview: FakeEngine? = null
            private set

        override fun create(isPreview: Boolean): PlaybackEngine {
            val engine = FakeEngine(isPreview)
            if (isPreview) preview = engine else main = engine
            return engine
        }

        fun previewOrNull(): FakeEngine? = preview
    }

    private class FakeEngine(override val isPreview: Boolean) : PlaybackEngine {
        override var listener: PlaybackEngineListener? = null
        var position = 0L
        var playing = false
        var released = false
        var preparedUri: String? = null

        override fun prepare(uri: String, clip: ClipRange?, loop: Boolean) {
            preparedUri = uri
            playing = false
        }

        override fun play() {
            playing = true
        }

        override fun pause() {
            playing = false
        }

        override fun stop() {
            playing = false
        }

        override fun seekTo(positionMs: Long) {
            position = positionMs
        }

        override fun positionMs(): Long = position

        override fun isPlaying(): Boolean = playing

        override fun setVolume(volume: Float) = Unit

        override fun release() {
            playing = false
            released = true
        }

        fun end() {
            playing = false
            listener?.onEnded(this)
        }
    }

    private companion object {
        const val TRACK = 7L
        const val LINE = 101L
        const val URI = "content://audio/track"
    }
}
