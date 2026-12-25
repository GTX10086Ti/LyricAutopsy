package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 07: practice gaps are decided by the policy and delivered through a
 * controlled scheduler. Every pass and wait is driven explicitly, so no unit
 * test sleeps on a real clock.
 */
class PracticeGapPlaybackTest {

    @Test
    fun equalDurationGapAtHalfSpeedLeavesWallClockDurationBetweenThreePasses() {
        val policy = PreviewPolicy()
        policy.startPreview(practiceLoop(gapMs = -1L), main = null)

        val firstWait = policy.previewEnded().singleGap()
        assertEquals(2_400L, firstWait.waitMs)
        val waiting = policy.state as PlaybackState.Previewing
        assertTrue(waiting.waiting)
        assertEquals(2_400L, waiting.gapWaitMs)
        assertEquals(1, waiting.pass)

        assertEquals(listOf(PlaybackCommand.ReplayPreview), policy.gapElapsed(firstWait.token))
        assertEquals(2, (policy.state as PlaybackState.Previewing).pass)
        assertFalse((policy.state as PlaybackState.Previewing).waiting)

        val secondWait = policy.previewEnded().singleGap()
        assertEquals(2_400L, secondWait.waitMs)
        assertEquals(listOf(PlaybackCommand.ReplayPreview), policy.gapElapsed(secondWait.token))
        assertEquals(3, (policy.state as PlaybackState.Previewing).pass)

        // No gap follows the final pass; the selection stays ready and parked.
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())
        assertTrue(policy.state !is PlaybackState.Previewing)
    }

    @Test
    fun fixedGapsAndOnePlayPlanProduceNoUnnecessaryWait() {
        val onePlay = PreviewPolicy()
        onePlay.startPreview(practiceLoop(gapMs = 2_000L, repeatCount = 1), main = null)
        assertEquals(listOf(PlaybackCommand.FinishPreview), onePlay.previewEnded())

        val continuous = PreviewPolicy()
        continuous.startPreview(practiceLoop(gapMs = 0L), main = null)
        assertEquals(listOf(PlaybackCommand.ReplayPreview), continuous.previewEnded())

        val fixed = PreviewPolicy()
        fixed.startPreview(practiceLoop(gapMs = 1_000L), main = null)
        assertEquals(1_000L, fixed.previewEnded().singleGap().waitMs)

        val twoSeconds = PreviewPolicy()
        twoSeconds.startPreview(practiceLoop(gapMs = 2_000L), main = null)
        assertEquals(2_000L, twoSeconds.previewEnded().singleGap().waitMs)
    }

    @Test
    fun stopDuringGapCancelsTimerAndLateCallbackCannotReplay() {
        val scheduler = ManualGapScheduler()
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory, gapScheduler = scheduler)
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(practiceLoop(gapMs = 1_000L))
        val first = factory.preview!!
        first.end()

        assertEquals(1_000L, scheduler.waitMs)
        assertTrue((coordinator.state.value as PlaybackState.Previewing).waiting)
        val staleCallback = scheduler.callback!!
        coordinator.stopPreview()

        assertNull(scheduler.waitMs)
        val parked = coordinator.state.value
        staleCallback() // A late timer must not add a pass or restart the clip.
        assertEquals(parked, coordinator.state.value)
        assertTrue(factory.preview!!.released)
        assertFalse(coordinator.isPreviewPlaying())
        assertFalse(coordinator.isMainPlaying())
    }

    /**
     * Ticket 33: a reset while a compact loop waits in its equal-duration gap
     * stops practice audio. Advancing the controlled clock past the wait must
     * not release another pass or resume the parked song.
     */
    @Test
    fun resetDuringGapLeavesNoPassAfterTheControlledClockAdvances() {
        val scheduler = ManualGapScheduler()
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory, gapScheduler = scheduler)
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(practiceLoop(gapMs = -1L))
        factory.preview!!.end()
        assertEquals(2_400L, scheduler.waitMs)
        val staleTimer = scheduler.callback!!
        val parked = PlaybackState.MainPausedForPreview(TRACK, 0L, wasPlaying = false)

        // The production reset path stops practice when the layout returns to
        // Waveform; the draft and repeat choices are not part of this seam.
        coordinator.stopPreview()

        // The controlled clock moves beyond the 2.4 s wait and releases the
        // already-scheduled timer. Neither it nor a live wait may replay.
        staleTimer()
        scheduler.elapse()
        assertEquals(parked, coordinator.state.value)
        assertNull(scheduler.waitMs)
        assertEquals(1, scheduler.scheduleCount)
        assertFalse(coordinator.isPreviewPlaying())
        assertFalse(coordinator.isMainPlaying())
    }

    @Test
    fun stopDuringGapThenALaterOriginalPreviewEndNeverResumesTheSong() {
        val scheduler = ManualGapScheduler()
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory, gapScheduler = scheduler)
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(practiceLoop(gapMs = 1_000L))
        factory.preview!!.end()
        val staleCallback = scheduler.callback!!
        coordinator.stopPreview()
        staleCallback() // the stopped loop's late timer stays inert

        // Ticket 24: a later 原句 on the same song is an ordinary preview that
        // ends by itself, but the practice-parked song must not resume.
        coordinator.previewLine(
            PreviewRequest(TRACK, LINE, URI, 1_000L, 3_000L, loop = false),
        )
        factory.preview!!.end()

        assertFalse(coordinator.isMainPlaying())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 0L, wasPlaying = false),
            coordinator.state.value,
        )
        assertNull(scheduler.waitMs)
    }

    @Test
    fun lateCallbackAfterBoundaryEditCannotReplayTheOldSelection() {
        val scheduler = ManualGapScheduler()
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory, gapScheduler = scheduler)
        coordinator.previewLine(practiceLoop(gapMs = 1_000L))
        factory.preview!!.end()
        val staleCallback = scheduler.callback!!

        coordinator.previewLine(
            practiceLoop(gapMs = 1_000L).copy(startMs = 4_000L, endMs = 5_200L),
        )
        staleCallback()

        val state = coordinator.state.value as PlaybackState.Previewing
        assertEquals(1, state.pass)
        assertFalse(state.waiting)
        assertEquals(4_000L, state.startMs)
        assertEquals(5_200L, state.endMs)
        assertNull(scheduler.waitMs)
    }

    @Test
    fun interruptedUnlimitedLoopNeverReplaysAfterStop() {
        val policy = PreviewPolicy()
        policy.startPreview(practiceLoop(gapMs = 1_000L, repeatCount = 0), main = null)
        val wait = policy.previewEnded().singleGap()

        policy.stopPreview()

        assertTrue(policy.gapElapsed(wait.token).isEmpty())
        assertTrue(policy.state !is PlaybackState.Previewing)
        assertTrue(policy.previewEnded().isEmpty())
    }

    /**
     * Ticket 25: with 精听 collapsed, 单句循环 now sends the same planned
     * full-line practice request the open editor sends. One 1.2 s line at 0.5x
     * is a 2.4 s wall-clock pass, so three passes leave two equal 2.4 s waits,
     * the final pass has no wait and the interrupted song stays parked.
     */
    @Test
    fun collapsedFullLineLoopMakesThreePassesWithTwoEqualWaitsAndParksTheSong() {
        val scheduler = ManualGapScheduler()
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory, gapScheduler = scheduler)
        coordinator.playTrack(TRACK, URI)

        coordinator.previewLine(collapsedFullLineLoop())
        val preview = factory.preview!!
        assertEquals(0.5f, preview.appliedSpeed)
        assertFalse("practice passes are counted, not engine-looped", preview.loop)
        assertEquals(ClipRange(1_000L, 2_200L), preview.clip)
        assertEquals(1, (coordinator.state.value as PlaybackState.Previewing).pass)

        preview.end()
        assertEquals(2_400L, scheduler.waitMs)
        assertTrue((coordinator.state.value as PlaybackState.Previewing).waiting)
        scheduler.elapse()
        assertEquals(2, (coordinator.state.value as PlaybackState.Previewing).pass)
        assertTrue("the same engine replays the planned pass", preview.playing)

        preview.end()
        assertEquals(2_400L, scheduler.waitMs)
        scheduler.elapse()
        assertEquals(3, (coordinator.state.value as PlaybackState.Previewing).pass)

        preview.end()
        // The last pass finishes quietly: no gap is scheduled afterwards.
        assertEquals(2, scheduler.scheduleCount)
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 0L, wasPlaying = false),
            coordinator.state.value,
        )
        assertTrue(preview.released)
        assertFalse(coordinator.isPreviewPlaying())
        assertFalse(coordinator.isMainPlaying())
    }

    /**
     * Ticket 25: stopping the collapsed plan while the learner is speaking must
     * drop the queued pass, and the stopped loop's late timer stays inert.
     */
    @Test
    fun collapsedLoopStoppedDuringTheWaitNeverStartsAQueuedPass() {
        val scheduler = ManualGapScheduler()
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory, gapScheduler = scheduler)
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(collapsedFullLineLoop())
        val preview = factory.preview!!
        preview.end()
        val staleTimer = scheduler.callback!!

        coordinator.stopPreview()
        staleTimer()

        assertEquals(1, scheduler.scheduleCount)
        assertNull(scheduler.waitMs)
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 0L, wasPlaying = false),
            coordinator.state.value,
        )
        assertTrue(preview.released)
        assertFalse(preview.playing)
        assertFalse(coordinator.isPreviewPlaying())
    }

    /**
     * Ticket 05: the background policy stops a practice loop, so the screen
     * calls stopPreview; a late timer from the interrupted gap cannot start a
     * new pass or resume the parked song.
     */
    @Test
    fun backgroundStopDuringPracticeGapLeavesALateCallbackInert() {
        val decision = BackgroundPlaybackPolicy.decide(
            BackgroundPlaybackSubject.Line(PlaybackPurpose.PRACTICE),
            backgroundAvailable = true,
        )
        assertEquals(BackgroundPlaybackDecision.STOP, decision)
        val scheduler = ManualGapScheduler()
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory, gapScheduler = scheduler)
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(practiceLoop(gapMs = 1_000L))
        factory.preview!!.end()
        val staleCallback = scheduler.callback!!

        coordinator.stopPreview()
        staleCallback()
        scheduler.elapse()

        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 0L, wasPlaying = false),
            coordinator.state.value,
        )
        assertEquals(1, scheduler.scheduleCount)
        assertNull(scheduler.waitMs)
        assertFalse(coordinator.isPreviewPlaying())
        assertFalse(coordinator.isMainPlaying())
    }

    private fun List<PlaybackCommand>.singleGap(): PlaybackCommand.SchedulePracticeGap =
        single() as PlaybackCommand.SchedulePracticeGap

    private fun collapsedFullLineLoop() = practiceLoop(gapMs = -1L)

    private fun practiceLoop(
        gapMs: Long,
        repeatCount: Int = 3,
    ) = PreviewRequest(
        trackId = TRACK,
        lineId = LINE,
        uri = URI,
        startMs = 1_000L,
        endMs = 2_200L, // 1.2 s; at 0.5x the wall-clock pass is 2.4 s.
        loop = true,
        purpose = PlaybackPurpose.PRACTICE,
        speed = 0.5f,
        repeatCount = repeatCount,
        gapMs = gapMs,
    )

    private class ManualGapScheduler : PracticeGapScheduler {
        var waitMs: Long? = null
        var callback: (() -> Unit)? = null
        var scheduleCount: Int = 0
            private set

        override fun schedule(waitMs: Long, onElapsed: () -> Unit) {
            this.waitMs = waitMs
            this.callback = onElapsed
            scheduleCount += 1
        }

        override fun cancel() {
            waitMs = null
            callback = null
        }

        /** The controlled clock: only a test can make a speaking wait elapse. */
        fun elapse() {
            callback?.invoke()
        }
    }

    private class RecordingEngineFactory : PlaybackEngineFactory {
        lateinit var main: FakeEngine
        var preview: FakeEngine? = null

        override fun create(isPreview: Boolean): PlaybackEngine {
            val engine = FakeEngine()
            if (isPreview) preview = engine else main = engine
            return engine
        }
    }

    private class FakeEngine : PlaybackEngine {
        override var listener: PlaybackEngineListener? = null
        override val isPreview: Boolean get() = true
        var clip: ClipRange? = null
        var loop = false
        var playing = false
        var appliedSpeed = 1f

        override fun prepare(uri: String, clip: ClipRange?, loop: Boolean) {
            this.clip = clip
            this.loop = loop
            playing = false
        }

        override fun setSpeed(speed: Float) {
            appliedSpeed = speed
        }
        var released = false
        override fun play() { playing = true }
        override fun pause() { playing = false }
        override fun stop() { playing = false }
        override fun seekTo(positionMs: Long) = Unit
        override fun positionMs(): Long = 0L
        override fun isPlaying(): Boolean = playing
        override fun setVolume(volume: Float) = Unit
        override fun release() { playing = false; released = true }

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
