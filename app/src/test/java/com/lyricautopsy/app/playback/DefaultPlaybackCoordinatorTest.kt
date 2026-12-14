package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Coordinator tests against fake engines: no Android, no ExoPlayer. They prove
 * that clipping, looping, snapshot restore and error handling reach the players
 * as the policy decided.
 */
class DefaultPlaybackCoordinatorTest {
    private val factory = RecordingEngineFactory()
    private val coordinator = DefaultPlaybackCoordinator(factory)

    @Test
    fun playTrackPreparesMainPlayerWithoutClip() {
        coordinator.playTrack(TRACK, URI)

        val main = factory.main
        assertEquals(URI, main.preparedUri)
        assertNull(main.clip)
        assertFalse(main.loop)
        assertTrue(coordinator.isMainPlaying())
        assertEquals(PlaybackState.PlayingMain(TRACK, 0L), coordinator.state.value)
        assertNull(factory.preview)
    }

    @Test
    fun pausingAndPlayingTheSameTrackResumesFromThePausedPosition() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 12_500L
        coordinator.pauseMain()

        coordinator.playTrack(TRACK, URI)

        assertTrue(coordinator.isMainPlaying())
        assertEquals(12_500L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 12_500L), coordinator.state.value)
    }

    @Test
    fun seekingWhilePausedChangesThePositionUsedWhenPlaybackResumes() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 5_000L
        coordinator.pauseMain()

        coordinator.seekMain(7_000L)
        assertEquals(7_000L, factory.main.position)
        assertEquals(PlaybackState.MainPaused(TRACK, 7_000L), coordinator.state.value)

        coordinator.playTrack(TRACK, URI)

        assertTrue(coordinator.isMainPlaying())
        assertEquals(7_000L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 7_000L), coordinator.state.value)
    }

    @Test
    fun startingAnotherTrackDoesNotReuseThePreviousTracksPausedPosition() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 12_500L
        coordinator.pauseMain()

        coordinator.playTrack(OTHER_TRACK, OTHER_URI)

        assertEquals(OTHER_URI, factory.main.preparedUri)
        assertEquals(0L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(OTHER_TRACK, 0L), coordinator.state.value)
    }

    @Test
    fun seekingBeforeMainPlaybackHasBeenPreparedIsIgnored() {
        coordinator.seekMain(7_000L)

        assertEquals(PlaybackState.Idle, coordinator.state.value)
        assertEquals(0L, coordinator.mainPositionMs())
        assertNull(factory.mainOrNull())
    }

    @Test
    fun previewUsesLineClipAndPausesMainAtItsPosition() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 12_500L

        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        assertFalse(coordinator.isMainPlaying())
        assertEquals(12_500L, factory.main.position)
        val preview = factory.preview
        assertNotNull(preview)
        assertEquals(URI, preview?.preparedUri)
        assertEquals(ClipRange(1_000L, 3_000L), preview?.clip)
        assertFalse(preview?.loop ?: true)
        assertTrue(preview?.playing == true)
        assertEquals(
            PlaybackState.Previewing(LINE_1, loop = false, startMs = 1_000L, endMs = 3_000L),
            coordinator.state.value,
        )
    }

    @Test
    fun loopFlagSetsRepeatOnThePreviewEngine() {
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = true)

        assertTrue(factory.preview?.loop == true)
        assertTrue(
            (coordinator.state.value as PlaybackState.Previewing).loop,
        )
    }

    @Test
    fun consecutivePreviewsReplaceThePreviewPlayerAndDoNotResumeMain() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        val firstPreview = factory.preview

        coordinator.previewLine(TRACK, URI, LINE_2, 3_000L, 5_000L, loop = false)

        assertTrue(firstPreview?.released == true)
        assertEquals(ClipRange(3_000L, 5_000L), factory.preview?.clip)
        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
    }

    @Test
    fun replacedPreviewCompletionCannotFinishTheNewPreview() {
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        val oldPreview = factory.preview!!
        oldPreview.endWhenStopped = true

        coordinator.previewLine(TRACK, URI, LINE_2, 3_000L, 5_000L, loop = false)

        assertEquals(ClipRange(3_000L, 5_000L), factory.preview?.clip)
        assertEquals(
            PlaybackState.Previewing(LINE_2, loop = false, startMs = 3_000L, endMs = 5_000L),
            coordinator.state.value,
        )
        assertTrue(coordinator.isPreviewPlaying())
    }

    @Test
    fun stalePreviewErrorCannotReplaceResumedMainPlayback() {
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        val finishedPreview = factory.preview!!

        finishedPreview.end()
        assertEquals(PlaybackState.PlayingMain(TRACK, 0L), coordinator.state.value)
        finishedPreview.fail("late preview error")

        assertEquals(PlaybackState.PlayingMain(TRACK, 0L), coordinator.state.value)
        assertTrue(coordinator.isMainPlaying())
    }

    @Test
    fun naturalPreviewEndResumesMainFromTheSnapshot() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        factory.preview?.position = 2_000L

        factory.preview?.end()

        assertTrue(coordinator.isMainPlaying())
        // The resume seek is what puts the main player back at the snapshot.
        assertEquals(20_000L, factory.main.position)
        assertEquals(2_000L, coordinator.lastPreviewEndPositionMs())
        assertFalse(coordinator.isPreviewPlaying())
        assertNull(coordinator.previewPositionMs())
        assertEquals(PlaybackState.PlayingMain(TRACK, 20_000L), coordinator.state.value)
        assertTrue(factory.preview?.released == true)
    }

    @Test
    fun practiceRequestSurvivesCoordinatorAndNaturalEndKeepsMainParked() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        val request = PreviewRequest(
            trackId = TRACK,
            lineId = LINE_1,
            uri = URI,
            startMs = 1_000L,
            endMs = 3_000L,
            loop = false,
            purpose = PlaybackPurpose.PRACTICE,
        )

        coordinator.previewLine(request)
        assertEquals(PlaybackPurpose.PRACTICE, (coordinator.state.value as PlaybackState.Previewing).purpose)
        factory.preview?.end()

        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
        // Ticket 24: practice owns the audio, so the parked snapshot keeps the
        // position but never the permission to resume the song by itself.
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 20_000L, wasPlaying = false),
            coordinator.state.value,
        )
    }

    @Test
    fun practiceAuditionThenALaterOriginalPreviewEndStaysPausedUntilExplicitPlay() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 9_876L
        val practice = PreviewRequest(
            trackId = TRACK,
            lineId = LINE_1,
            uri = URI,
            startMs = 1_000L,
            endMs = 3_000L,
            loop = false,
            purpose = PlaybackPurpose.PRACTICE,
        )

        coordinator.previewLine(practice)
        factory.preview?.end()
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 9_876L, wasPlaying = false),
            coordinator.state.value,
        )

        // 原句 after closing 精听: same song, same parked position, and no
        // inherited resume permission.
        coordinator.previewLine(TRACK, URI, LINE_2, 3_000L, 5_000L, loop = false)
        factory.preview?.end()

        assertFalse(coordinator.isMainPlaying())
        assertEquals(9_876L, factory.main.position)
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 9_876L, wasPlaying = false),
            coordinator.state.value,
        )

        // Explicit play is the only resume and returns to the parked position.
        coordinator.playTrack(TRACK, URI)

        assertTrue(coordinator.isMainPlaying())
        assertEquals(9_876L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 9_876L), coordinator.state.value)
    }

    @Test
    fun naturalPreviewEndKeepsMainParkedWhenItWasPausedBefore() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 9_000L
        coordinator.pauseMain()
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        factory.preview?.end()

        assertFalse(coordinator.isMainPlaying())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 9_000L, wasPlaying = false),
            coordinator.state.value,
        )
    }

    @Test
    fun stoppedPreviewStillParksMainWithoutAutoResume() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        coordinator.stopPreview()

        assertFalse(coordinator.isMainPlaying())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 20_000L, wasPlaying = true),
            coordinator.state.value,
        )
    }

    @Test
    fun restorePlaysMainFromTheSnapshottedPosition() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        coordinator.stopPreview()

        coordinator.restoreMainIfAppropriate()

        assertTrue(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 20_000L), coordinator.state.value)
    }

    @Test
    fun restoreAfterUserPausedMainDoesNothing() {
        coordinator.playTrack(TRACK, URI)
        coordinator.pauseMain()
        factory.main.position = 9_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        coordinator.stopPreview()

        coordinator.restoreMainIfAppropriate()

        assertFalse(coordinator.isMainPlaying())
    }

    @Test
    fun playTrackAfterPreviewResumesAtParkedPosition() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 18_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        coordinator.stopPreview()

        coordinator.playTrack(TRACK, URI)

        assertTrue(coordinator.isMainPlaying())
        assertEquals(18_000L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 18_000L), coordinator.state.value)
    }

    @Test
    fun previewErrorReleasesPreviewAndKeepsResumeSnapshot() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 15_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        factory.preview?.fail("解码失败")

        assertTrue(factory.preview?.released == true)
        assertNull(coordinator.previewPositionMs())
        assertEquals(
            PlaybackState.Error(PlaybackStage.PREVIEW, "解码失败"),
            coordinator.state.value,
        )
        coordinator.restoreMainIfAppropriate()
        assertTrue(coordinator.isMainPlaying())
        assertEquals(15_000L, factory.main.position)
    }

    @Test
    fun mainErrorKeepsLearningStateAndSnapshot() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 15_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        coordinator.stopPreview()

        factory.main.fail("文件已丢失")

        assertEquals(
            PlaybackState.Error(PlaybackStage.MAIN, "文件已丢失"),
            coordinator.state.value,
        )
        coordinator.restoreMainIfAppropriate()
        assertEquals(15_000L, factory.main.position)
    }

    @Test
    fun retryMainPreparesThePlayerAgainAfterAMainError() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 15_000L
        factory.main.fail("文件已丢失")
        // A failed ExoPlayer is idle; emulate that so seek+play alone stays mute.
        factory.main.playing = false
        factory.main.preparedUri = null
        factory.main.prepareCount = 0

        coordinator.retryMain(URI)

        assertEquals(1, factory.main.prepareCount)
        assertEquals(URI, factory.main.preparedUri)
        assertNull(factory.main.clip)
        assertTrue(factory.main.playing)
        assertEquals(15_000L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 15_000L), coordinator.state.value)
    }

    @Test
    fun mainErrorDuringPreviewDoesNotReplaceThePreviewState() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 15_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        factory.main.fail("文件已丢失")

        assertTrue(coordinator.state.value is PlaybackState.Previewing)
        assertTrue(coordinator.isPreviewPlaying())
        coordinator.stopPreview()
        assertFalse(coordinator.isPreviewPlaying())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 15_000L, wasPlaying = true),
            coordinator.state.value,
        )
    }

    @Test
    fun releaseTwiceIsSafe() {
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        coordinator.release()
        coordinator.release()

        assertEquals(PlaybackState.Idle, coordinator.state.value)
        assertNull(coordinator.previewPositionMs())
        assertFalse(coordinator.isMainPlaying())
    }

    @Test
    fun playTrackAfterReleaseCreatesAFreshMainPlayer() {
        coordinator.playTrack(TRACK, URI)
        coordinator.release()

        coordinator.playTrack(TRACK, URI)

        assertFalse(factory.main.released)
        assertTrue(coordinator.isMainPlaying())
        assertEquals(PlaybackState.PlayingMain(TRACK, 0L), coordinator.state.value)
    }

    @Test
    fun emptyClipRangeBecomesPreviewErrorInsteadOfCrashing() {
        coordinator.previewLine(TRACK, URI, LINE_1, 3_000L, 3_000L, loop = false)

        val state = coordinator.state.value
        assertTrue(state is PlaybackState.Error && state.stage == PlaybackStage.PREVIEW)
        assertNull(factory.preview)
    }

    @Test
    fun releaseStopsAndFreesBothPlayers() {
        coordinator.playTrack(TRACK, URI)
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        coordinator.release()

        assertTrue(factory.main.released)
        assertTrue(factory.lastPreview?.released == true)
        assertNull(coordinator.previewPositionMs())
        assertEquals(PlaybackState.Idle, coordinator.state.value)
        assertFalse(coordinator.isPreviewPlaying())
    }

    @Test
    fun volumeIsAppliedToPlayersCreatedLater() {
        coordinator.setVolume(0f)
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        assertEquals(0f, factory.preview?.appliedVolume)
    }

    @Test
    fun previewFromAnotherSongLabelsTheMainPlayerWithItsRealTrack() {
        val policy = PreviewPolicy()
        val subject = DefaultPlaybackCoordinator(factory, policy)

        subject.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        subject.previewLine(OTHER_TRACK, OTHER_URI, LINE_1, 1_000L, 3_000L, loop = false)

        // The preview request is for another song, but the parked main player
        // still holds TRACK and was playing when the preview began.
        assertEquals(MainSnapshot(TRACK, 20_000L, wasPlaying = true), policy.snapshot)

        subject.stopPreview()
        subject.restoreMainIfAppropriate()

        assertTrue(subject.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 20_000L), subject.state.value)
    }

    @Test
    fun previewingAnotherSongThenTheMainSongKeepsThePlayingSnapshotForRestore() {
        val policy = PreviewPolicy()
        val subject = DefaultPlaybackCoordinator(factory, policy)

        subject.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        // A review answer first practises a context from a different song.
        subject.previewLine(OTHER_TRACK, OTHER_URI, LINE_1, 1_000L, 3_000L, loop = false)
        // Then the learner practises a context from the song actually loaded
        // in the main player; keepPrevious must still hold for TRACK.
        subject.previewLine(TRACK, URI, LINE_2, 3_000L, 5_000L, loop = false)

        assertEquals(MainSnapshot(TRACK, 20_000L, wasPlaying = true), policy.snapshot)
        subject.stopPreview()
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 20_000L, wasPlaying = true),
            subject.state.value,
        )

        subject.restoreMainIfAppropriate()

        assertTrue(subject.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 20_000L), subject.state.value)
    }

    @Test
    fun previewFromAnotherSongKeepsAPausedMainParkedWithoutResume() {
        val policy = PreviewPolicy()
        val subject = DefaultPlaybackCoordinator(factory, policy)

        subject.playTrack(TRACK, URI)
        factory.main.position = 9_000L
        subject.pauseMain()
        subject.previewLine(OTHER_TRACK, OTHER_URI, LINE_1, 1_000L, 3_000L, loop = false)

        assertEquals(MainSnapshot(TRACK, 9_000L, wasPlaying = false), policy.snapshot)
        subject.stopPreview()
        subject.restoreMainIfAppropriate()

        assertFalse(subject.isMainPlaying())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 9_000L, wasPlaying = false),
            subject.state.value,
        )
    }

    private class RecordingEngineFactory : PlaybackEngineFactory {
        lateinit var main: FakeEngine
        var preview: FakeEngine? = null
        var lastPreview: FakeEngine? = null

        fun mainOrNull(): FakeEngine? = if (::main.isInitialized) main else null

        override fun create(isPreview: Boolean): PlaybackEngine {
            val engine = FakeEngine(isPreview)
            if (isPreview) {
                preview = engine
                lastPreview = engine
            } else {
                main = engine
            }
            return engine
        }
    }

    private class FakeEngine(override val isPreview: Boolean) : PlaybackEngine {
        override var listener: PlaybackEngineListener? = null
        var preparedUri: String? = null
        var clip: ClipRange? = null
        var loop = false
        var playing = false
        var position = 0L
        var appliedVolume = 1f
        var released = false
        var prepareCount = 0
        var endWhenStopped = false

        override fun prepare(uri: String, clip: ClipRange?, loop: Boolean) {
            preparedUri = uri
            this.clip = clip
            this.loop = loop
            position = 0L
            prepareCount += 1
        }

        override fun play() {
            playing = true
        }

        override fun pause() {
            playing = false
        }

        override fun stop() {
            playing = false
            if (endWhenStopped) listener?.onEnded(this)
        }

        override fun seekTo(positionMs: Long) {
            position = positionMs
        }

        override fun positionMs(): Long = position

        override fun isPlaying(): Boolean = playing

        override fun setVolume(volume: Float) {
            appliedVolume = volume
        }

        override fun release() {
            released = true
            playing = false
        }

        fun end() {
            playing = false
            listener?.onEnded(this)
        }

        fun fail(message: String) {
            listener?.onError(this, message)
        }
    }

    private companion object {
        const val TRACK = 7L
        const val LINE_1 = 101L
        const val LINE_2 = 102L
        const val URI = "content://audio/track"
        const val OTHER_TRACK = 8L
        const val OTHER_URI = "content://audio/other-track"
    }
}
