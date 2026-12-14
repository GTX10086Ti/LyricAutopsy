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

    private fun List<PlaybackCommand>.singleGap(): PlaybackCommand.SchedulePracticeGap =
        single() as PlaybackCommand.SchedulePracticeGap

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

        override fun schedule(waitMs: Long, onElapsed: () -> Unit) {
            this.waitMs = waitMs
            this.callback = onElapsed
        }

        override fun cancel() {
            waitMs = null
            callback = null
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
        var playing = false

        override fun prepare(uri: String, clip: ClipRange?, loop: Boolean) {
            this.clip = clip
            playing = false
        }

        override fun setSpeed(speed: Float) = Unit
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
