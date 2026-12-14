package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 06: pass counts and repeat plans are deterministic at the policy and
 * coordinator seams. One controlled [PreviewPolicy.previewEnded] is one pass;
 * no wall-clock wait is involved. A stale completion must never add a pass or
 * resume the song.
 */
class PracticeRepeatPlaybackTest {

    @Test
    fun firstPassIsCountedAndTotalComesFromTheRepeatPlan() {
        val policy = PreviewPolicy()
        policy.startPreview(practiceLoop(repeatCount = 3), main = null)

        val state = policy.state as PlaybackState.Previewing
        assertEquals(1, state.pass)
        assertEquals(3, state.totalPasses)
        assertEquals(0.5f, state.speed)
    }

    @Test
    fun finiteLoopReplaysUntilTheLastPassThenParksWithoutResumingMain() {
        val policy = PreviewPolicy()
        policy.startPreview(practiceLoop(repeatCount = 3), MainPlaybackInfo(TRACK, 42_000L, true))

        assertEquals(listOf(PlaybackCommand.ReplayPreview), policy.previewEnded())
        assertEquals(2, (policy.state as PlaybackState.Previewing).pass)
        assertEquals(listOf(PlaybackCommand.ReplayPreview), policy.previewEnded())
        assertEquals(3, (policy.state as PlaybackState.Previewing).pass)

        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())
        // Ticket 24: a practice loop parks the song at its position without
        // granting an automatic resume; only an explicit play returns there.
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            policy.state,
        )
        assertEquals(42_000L, policy.snapshot?.positionMs)
        assertTrue(policy.restoreMain().isEmpty())
    }

    @Test
    fun unlimitedLoopNeverFinishesAndShowsInfinityAsZeroTotal() {
        val policy = PreviewPolicy()
        policy.startPreview(practiceLoop(repeatCount = 0), main = null)

        repeat(5) {
            assertEquals(listOf(PlaybackCommand.ReplayPreview), policy.previewEnded())
        }
        val state = policy.state as PlaybackState.Previewing
        assertEquals(6, state.pass)
        assertEquals(0, state.totalPasses)
    }

    @Test
    fun oneShotPracticeCountsOnePassAndEndsQuietly() {
        val policy = PreviewPolicy()
        policy.startPreview(
            practiceLoop(loop = false, repeatCount = 3, speed = 1f),
            MainPlaybackInfo(TRACK, 42_000L, true),
        )

        val state = policy.state as PlaybackState.Previewing
        assertEquals(1, state.pass)
        assertEquals(1, state.totalPasses)
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            policy.state,
        )
    }

    @Test
    fun completionAfterStopCannotAddAPassOrResumeMain() {
        val policy = PreviewPolicy()
        policy.startPreview(practiceLoop(repeatCount = 3), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.previewEnded() // pass 2
        policy.stopPreview()

        assertTrue(policy.previewEnded().isEmpty())
        assertFalse(policy.state is PlaybackState.Previewing)
        // The song stays parked at its position; a stop never resumes it.
        assertTrue(policy.restoreMain().isEmpty())
        assertEquals(42_000L, policy.snapshot?.positionMs)
    }

    @Test
    fun ordinaryPreviewCompletionStillResumesMain() {
        val policy = PreviewPolicy()
        policy.startPreview(
            PreviewRequest(TRACK, LINE, URI, 1_000L, 3_000L, loop = false),
            MainPlaybackInfo(TRACK, 42_000L, true),
        )

        assertEquals(
            listOf(PlaybackCommand.FinishPreview, PlaybackCommand.PlayMain(42_000L)),
            policy.previewEnded(),
        )
    }

    @Test
    fun coordinatorAppliesSpeedToPreviewOnlyAndReplaysTheSameEngine() {
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory)
        coordinator.playTrack(TRACK, URI)

        coordinator.previewLine(practiceLoop(repeatCount = 3))

        val preview = factory.preview!!
        assertEquals(0.5f, preview.appliedSpeed)
        assertFalse("managed practice passes are counted, not engine-looped", preview.loop)
        assertEquals(ClipRange(1_000L, 3_000L), preview.clip)
        assertEquals(1f, factory.main.appliedSpeed)
        assertNull(factory.main.clip)

        preview.end()
        assertEquals(factory.preview, preview)
        assertFalse(preview.released)
        assertEquals(2, (coordinator.state.value as PlaybackState.Previewing).pass)
        assertTrue(preview.playing)

        preview.end()
        preview.end()
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 0L, wasPlaying = false),
            coordinator.state.value,
        )
        assertTrue(preview.released)
        assertFalse(coordinator.isMainPlaying())
    }

    @Test
    fun stalePreviewCompletionAfterStopCannotAdvanceTheParkedState() {
        val factory = RecordingEngineFactory()
        val coordinator = DefaultPlaybackCoordinator(factory)
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(practiceLoop(repeatCount = 3))
        val first = factory.preview!!
        first.end() // pass 2

        coordinator.stopPreview()
        val parked = coordinator.state.value
        first.end() // stale, belongs to the released engine

        assertEquals(parked, coordinator.state.value)
        assertFalse(coordinator.isMainPlaying())
    }

    /**
     * Ticket 25: with 精听 collapsed, 单句循环 sends the chosen plan too, so a
     * one-play preference is a single full-line pass that parks the song and an
     * unlimited preference never finishes by itself.
     */
    @Test
    fun collapsedFullLineLoopHonoursOnePlayAndUnlimitedPlans() {
        val onePlay = PreviewPolicy()
        onePlay.startPreview(
            practiceLoop(repeatCount = 1),
            MainPlaybackInfo(TRACK, 42_000L, true),
        )
        val planned = onePlay.state as PlaybackState.Previewing
        assertEquals(1, planned.pass)
        assertEquals(1, planned.totalPasses)
        assertEquals(listOf(PlaybackCommand.FinishPreview), onePlay.previewEnded())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            onePlay.state,
        )

        val unlimited = PreviewPolicy()
        unlimited.startPreview(practiceLoop(repeatCount = 0), main = null)
        repeat(4) {
            assertEquals(listOf(PlaybackCommand.ReplayPreview), unlimited.previewEnded())
        }
        val running = unlimited.state as PlaybackState.Previewing
        assertEquals(5, running.pass)
        assertEquals(0, running.totalPasses)
    }

    private fun practiceLoop(
        loop: Boolean = true,
        repeatCount: Int = 3,
        speed: Float = 0.5f,
    ) = PreviewRequest(
        trackId = TRACK,
        lineId = LINE,
        uri = URI,
        startMs = 1_000L,
        endMs = 3_000L,
        loop = loop,
        purpose = PlaybackPurpose.PRACTICE,
        speed = speed,
        repeatCount = repeatCount,
    )

    private class RecordingEngineFactory : PlaybackEngineFactory {
        lateinit var main: FakeEngine
        var preview: FakeEngine? = null

        override fun create(isPreview: Boolean): PlaybackEngine {
            val engine = FakeEngine(isPreview)
            if (isPreview) preview = engine else main = engine
            return engine
        }
    }

    private class FakeEngine(override val isPreview: Boolean) : PlaybackEngine {
        override var listener: PlaybackEngineListener? = null
        var clip: ClipRange? = null
        var loop = false
        var playing = false
        var position = 0L
        var appliedSpeed = 1f
        var released = false

        override fun prepare(uri: String, clip: ClipRange?, loop: Boolean) {
            this.clip = clip
            this.loop = loop
            position = 0L
        }

        override fun setSpeed(speed: Float) {
            appliedSpeed = speed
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
            released = true
            playing = false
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
