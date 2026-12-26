package com.lyricautopsy.app.playback

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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

    // ---- Ticket 02: the reader's current line and pause/resume ----------

    @Test
    fun currentLineOneShotParksMainWithoutAutoResume() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L

        coordinator.previewLine(currentLineOneShot())

        val previewing = coordinator.state.value as PlaybackState.Previewing
        assertEquals(PlaybackPurpose.CURRENT_LINE, previewing.purpose)
        assertEquals(1, previewing.totalPasses)
        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
        factory.preview?.end()

        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 20_000L, wasPlaying = false),
            coordinator.state.value,
        )
        assertTrue(factory.preview?.released == true)
    }

    @Test
    fun currentLineLoopIsPolicyCountedAndNotEngineLooped() {
        val scheduler = ManualGapScheduler()
        val recording = RecordingEngineFactory()
        val subject = DefaultPlaybackCoordinator(recording, gapScheduler = scheduler)
        subject.playTrack(TRACK, URI)
        subject.previewLine(currentLineLoop(gapMs = -1L))

        val preview = recording.preview!!
        assertEquals(0.5f, preview.appliedSpeed)
        assertFalse("current-line passes are counted, not engine-looped", preview.loop)
        assertEquals(ClipRange(1_000L, 2_200L), preview.clip)
        val firstState = subject.state.value as PlaybackState.Previewing
        assertEquals(PlaybackPurpose.CURRENT_LINE, firstState.purpose)
        assertEquals(1, firstState.pass)
        assertEquals(3, firstState.totalPasses)

        preview.end()
        assertEquals(2_400L, scheduler.waitMs)
        val waiting = subject.state.value as PlaybackState.Previewing
        assertEquals(PlaybackPurpose.CURRENT_LINE, waiting.purpose)
        assertTrue(waiting.waiting)
        assertEquals(1, waiting.pass)

        scheduler.elapse()
        assertEquals(2, (subject.state.value as PlaybackState.Previewing).pass)
        assertEquals(
            PlaybackPurpose.CURRENT_LINE,
            (subject.state.value as PlaybackState.Previewing).purpose,
        )
        assertTrue(preview.playing)

        preview.end()
        scheduler.elapse()
        assertEquals(3, (subject.state.value as PlaybackState.Previewing).pass)

        preview.end()
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 0L, wasPlaying = false),
            subject.state.value,
        )
        assertTrue(preview.released)
        assertFalse(subject.isMainPlaying())
    }

    @Test
    fun pausingAndResumingACurrentLineOneShotKeepsItsPassAndParkedSong() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(currentLineOneShot())
        val preview = factory.preview!!
        preview.position = 900L

        coordinator.pausePreview()

        assertFalse("a paused pass is not playing", preview.playing)
        val paused = coordinator.state.value as PlaybackState.Previewing
        assertTrue(paused.paused)
        assertEquals(1, paused.pass)
        assertEquals(1, paused.totalPasses)
        assertEquals(PlaybackPurpose.CURRENT_LINE, paused.purpose)
        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)

        coordinator.resumePreview()

        assertTrue(preview.playing)
        assertTrue(coordinator.isPreviewPlaying())
        val resumed = coordinator.state.value as PlaybackState.Previewing
        assertFalse(resumed.paused)
        assertEquals(1, resumed.pass)
        assertEquals(1, resumed.totalPasses)
        // Resuming continues the pass in place: no seek back to the start.
        assertEquals(900L, preview.position)
        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
    }

    @Test
    fun pausingAndResumingACurrentLineLoopKeepsItsPlanAndNeverAddsAPass() {
        val scheduler = ManualGapScheduler()
        val recording = RecordingEngineFactory()
        val subject = DefaultPlaybackCoordinator(recording, gapScheduler = scheduler)
        subject.playTrack(TRACK, URI)
        recording.main.position = 20_000L
        subject.previewLine(currentLineLoop(gapMs = 1_000L))
        val preview = recording.preview!!

        preview.end()
        scheduler.elapse() // pass 2 starts
        preview.position = 1_150L
        val running = subject.state.value as PlaybackState.Previewing
        assertEquals(2, running.pass)
        assertEquals(3, running.totalPasses)

        subject.pausePreview()

        val paused = subject.state.value as PlaybackState.Previewing
        assertEquals(running.copy(paused = true), paused)
        assertFalse(preview.playing)
        assertEquals(2, paused.pass)
        assertEquals(3, paused.totalPasses)
        assertEquals(0.5f, paused.speed)
        assertEquals(1_000L, paused.gapMs)
        assertFalse(subject.isMainPlaying())
        assertEquals(20_000L, recording.main.position)

        // A late completion from the paused pass changes nothing and resumes nothing.
        preview.end()
        assertEquals(paused, subject.state.value)
        assertFalse(subject.isMainPlaying())
        assertEquals(20_000L, recording.main.position)

        subject.resumePreview()

        assertEquals(running, subject.state.value)
        val resumed = subject.state.value as PlaybackState.Previewing
        assertEquals(2, resumed.pass)
        assertEquals(3, resumed.totalPasses)
        assertEquals(1_150L, preview.position)
        assertTrue(subject.isPreviewPlaying())
        assertFalse(subject.isMainPlaying())
        assertEquals(1, scheduler.scheduleCount)

        // The remaining plan still runs exactly one pass at a time.
        preview.end()
        assertEquals(1_000L, scheduler.waitMs)
        scheduler.elapse()
        assertEquals(3, (subject.state.value as PlaybackState.Previewing).pass)
        preview.end()
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 20_000L, wasPlaying = false),
            subject.state.value,
        )
        assertTrue(preview.released)
    }

    @Test
    fun pausingDuringAGapCancelsTheQueuedPassAndResumeRequeuesTheWait() {
        val scheduler = ManualGapScheduler()
        val recording = RecordingEngineFactory()
        val subject = DefaultPlaybackCoordinator(recording, gapScheduler = scheduler)
        subject.playTrack(TRACK, URI)
        subject.previewLine(currentLineLoop(gapMs = 1_000L))
        val preview = recording.preview!!
        preview.end()
        val staleTimer = scheduler.callback!!
        assertEquals(1_000L, scheduler.waitMs)

        subject.pausePreview()

        val paused = subject.state.value as PlaybackState.Previewing
        assertTrue(paused.paused)
        assertTrue(paused.waiting)
        assertEquals(1, paused.pass)
        assertNull(scheduler.waitMs)
        assertFalse(preview.playing)

        // The cancelled timer cannot start pass 2 while paused.
        staleTimer()
        assertEquals(paused, subject.state.value)
        assertEquals(1, scheduler.scheduleCount)

        subject.resumePreview()

        val resumed = subject.state.value as PlaybackState.Previewing
        assertFalse(resumed.paused)
        assertTrue(resumed.waiting)
        assertEquals(1, resumed.pass)
        assertEquals(1_000L, scheduler.waitMs)
        assertEquals(2, scheduler.scheduleCount)
        assertFalse(preview.playing)

        // The old timer stays inert; the requeued wait releases exactly pass 2.
        staleTimer()
        assertEquals(1, (subject.state.value as PlaybackState.Previewing).pass)
        scheduler.elapse()
        val secondPass = subject.state.value as PlaybackState.Previewing
        assertEquals(2, secondPass.pass)
        assertEquals(PlaybackPurpose.CURRENT_LINE, secondPass.purpose)
        assertTrue(preview.playing)
    }

    @Test
    fun pauseThenStopBehavesLikeStopAndReleasesThePausedPreview() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(currentLineOneShot())
        val preview = factory.preview!!
        coordinator.pausePreview()

        coordinator.stopPreview()

        assertTrue(preview.released)
        assertFalse(coordinator.isPreviewPlaying())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 20_000L, wasPlaying = false),
            coordinator.state.value,
        )
        // Stopping an already stopped preview stays a no-op.
        coordinator.stopPreview()
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 20_000L, wasPlaying = false),
            coordinator.state.value,
        )
    }

    @Test
    fun pauseThenReplacementReplacesThePreviewAndThePausedEngineCannotTouchIt() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(currentLineOneShot())
        val pausedEngine = factory.preview!!
        coordinator.pausePreview()

        coordinator.previewLine(currentLineOneShot(lineId = LINE_2, startMs = 3_000L, endMs = 5_000L))
        val newerEngine = factory.preview!!
        assertTrue(pausedEngine.released)

        // A late completion or stale failure from the paused pass is inert.
        pausedEngine.end()
        pausedEngine.fail("late error")

        assertEquals(
            PlaybackState.Previewing(
                lineId = LINE_2,
                loop = false,
                startMs = 3_000L,
                endMs = 5_000L,
                purpose = PlaybackPurpose.CURRENT_LINE,
            ),
            coordinator.state.value,
        )
        assertTrue(coordinator.isPreviewPlaying())
        assertTrue(newerEngine.playing)
        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
    }

    @Test
    fun pauseThenPreviewFailureFollowsTodaysErrorPath() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 15_000L
        coordinator.previewLine(currentLineOneShot())
        val preview = factory.preview!!
        coordinator.pausePreview()

        preview.fail("解码失败")

        assertTrue(preview.released)
        assertNull(coordinator.previewPositionMs())
        assertEquals(
            PlaybackState.Error(PlaybackStage.PREVIEW, "解码失败"),
            coordinator.state.value,
        )
        // The parked song position survives the failure for an explicit play.
        coordinator.playTrack(TRACK, URI)
        assertTrue(coordinator.isMainPlaying())
        assertEquals(15_000L, factory.main.position)
    }

    @Test
    fun pauseAndResumeLeaveAnOrdinaryPreviewAutoResumeUnchanged() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        val preview = factory.preview!!

        coordinator.pausePreview()
        coordinator.resumePreview()
        preview.end()

        assertTrue(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 20_000L), coordinator.state.value)
    }

    // ---- Ticket 03: background line queue navigation --------------------

    @Test
    fun backgroundQueueNextAndPreviousStepThroughPlayableLinesAsCurrentLine() {
        coordinator.previewLine(currentLineLoop(gapMs = 1_000L))
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 2_200L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
                BackgroundLine(LINE_3, 5_500L, 8_000L),
            ),
        )

        coordinator.playNextLine()

        val second = factory.preview!!
        assertEquals(ClipRange(3_000L, 5_000L), second.clip)
        assertEquals(URI, second.preparedUri)
        assertEquals(0.5f, second.appliedSpeed)
        assertFalse("current-line passes stay policy counted", second.loop)
        assertTrue(second.playing)
        val secondState = coordinator.state.value as PlaybackState.Previewing
        assertEquals(LINE_2, secondState.lineId)
        assertTrue(secondState.loop)
        assertEquals(PlaybackPurpose.CURRENT_LINE, secondState.purpose)
        assertEquals(0.5f, secondState.speed)
        assertEquals(3, secondState.repeatCount)
        assertEquals(1_000L, secondState.gapMs)
        assertEquals(3, secondState.totalPasses)
        assertEquals(1, secondState.pass)

        coordinator.playNextLine()
        assertEquals(ClipRange(5_500L, 8_000L), factory.preview!!.clip)
        assertEquals(LINE_3, (coordinator.state.value as PlaybackState.Previewing).lineId)

        coordinator.playPreviousLine()
        assertEquals(ClipRange(3_000L, 5_000L), factory.preview!!.clip)
        assertEquals(LINE_2, (coordinator.state.value as PlaybackState.Previewing).lineId)

        coordinator.playPreviousLine()
        assertEquals(ClipRange(1_000L, 2_200L), factory.preview!!.clip)
        val firstState = coordinator.state.value as PlaybackState.Previewing
        assertEquals(LINE_1, firstState.lineId)
        assertEquals(PlaybackPurpose.CURRENT_LINE, firstState.purpose)
        assertTrue(firstState.loop)
        assertEquals(3, firstState.totalPasses)
    }

    @Test
    fun backgroundQueueNavigationKeepsAOneShotOneShot() {
        coordinator.previewLine(currentLineOneShot())
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 3_000L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )

        coordinator.playNextLine()

        val state = coordinator.state.value as PlaybackState.Previewing
        assertEquals(LINE_2, state.lineId)
        assertFalse(state.loop)
        assertEquals(1, state.totalPasses)
        assertEquals(PlaybackPurpose.CURRENT_LINE, state.purpose)
        assertFalse(factory.preview!!.loop)
        assertEquals(ClipRange(3_000L, 5_000L), factory.preview!!.clip)
    }

    @Test
    fun backgroundNavigationNeverReplacesPracticeOrAuditionRequests() {
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 3_000L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )
        val practice = PreviewRequest(
            trackId = TRACK,
            lineId = LINE_1,
            uri = URI,
            startMs = 1_000L,
            endMs = 3_000L,
            loop = true,
            purpose = PlaybackPurpose.PRACTICE,
            repeatCount = 3,
        )
        coordinator.previewLine(practice)
        val practiceEngine = factory.preview!!
        val practiceState = coordinator.state.value

        coordinator.playNextLine()
        coordinator.playPreviousLine()

        assertSame(practiceEngine, factory.preview)
        assertFalse(practiceEngine.released)
        assertEquals(1, practiceEngine.prepareCount)
        assertEquals(practiceState, coordinator.state.value)
        assertEquals(
            PlaybackPurpose.PRACTICE,
            (coordinator.state.value as PlaybackState.Previewing).purpose,
        )

        // An audition keeps its purpose too; only the reader's current line is
        // stepped through the background queue.
        coordinator.previewLine(
            practice.copy(purpose = PlaybackPurpose.AUDITION, loop = false, repeatCount = 0),
        )
        val auditionEngine = factory.preview!!
        val auditionState = coordinator.state.value

        coordinator.playNextLine()

        assertSame(auditionEngine, factory.preview)
        assertEquals(auditionState, coordinator.state.value)
        assertEquals(
            PlaybackPurpose.AUDITION,
            (coordinator.state.value as PlaybackState.Previewing).purpose,
        )
    }

    @Test
    fun boundaryNavigationLeavesPlaybackAndEnginesUntouched() {
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 3_000L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )
        coordinator.previewLine(currentLineOneShot())
        val firstEngine = factory.preview!!
        val firstState = coordinator.state.value
        val firstPrepareCount = firstEngine.prepareCount

        coordinator.playPreviousLine()

        assertSame(firstEngine, factory.preview)
        assertFalse(firstEngine.released)
        assertEquals(firstPrepareCount, firstEngine.prepareCount)
        assertEquals(firstState, coordinator.state.value)
        assertTrue(firstEngine.playing)

        coordinator.playNextLine()
        val lastEngine = factory.preview!!
        val lastState = coordinator.state.value
        val lastPrepareCount = lastEngine.prepareCount
        assertEquals(LINE_2, (lastState as PlaybackState.Previewing).lineId)

        coordinator.playNextLine()

        assertSame(lastEngine, factory.preview)
        assertFalse(lastEngine.released)
        assertEquals(lastPrepareCount, lastEngine.prepareCount)
        assertEquals(lastState, coordinator.state.value)
        assertTrue(lastEngine.playing)
    }

    @Test
    fun navigationWithoutALivePreviewLeavesPlaybackUntouched() {
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 3_000L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )
        coordinator.playTrack(TRACK, URI)
        val main = factory.main
        val state = coordinator.state.value

        coordinator.playNextLine()
        coordinator.playPreviousLine()

        assertNull(factory.preview)
        assertEquals(state, coordinator.state.value)
        assertTrue(main.playing)
        assertNull(coordinator.previewPositionMs())
    }

    @Test
    fun aPlayingLineOutsideTheQueueDoesNotMove() {
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 3_000L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )
        coordinator.previewLine(currentLineOneShot(lineId = 999L))
        val engine = factory.preview!!
        val state = coordinator.state.value

        coordinator.playNextLine()
        coordinator.playPreviousLine()

        assertSame(engine, factory.preview)
        assertFalse(engine.released)
        assertEquals(state, coordinator.state.value)
    }

    @Test
    fun aNewSubmissionReplacesThePreviousQueue() {
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 3_000L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )
        coordinator.previewLine(currentLineOneShot())

        coordinator.submitBackgroundQueue(
            BackgroundLineQueue(
                trackId = TRACK,
                uri = OTHER_URI,
                lines = listOf(
                    BackgroundLine(LINE_1, 1_000L, 3_000L),
                    BackgroundLine(LINE_3, 5_500L, 8_000L),
                ),
                versionUuid = "v2",
            ),
        )

        coordinator.playNextLine()

        assertEquals(LINE_3, (coordinator.state.value as PlaybackState.Previewing).lineId)
        assertEquals(OTHER_URI, factory.preview!!.preparedUri)
        assertEquals(ClipRange(5_500L, 8_000L), factory.preview!!.clip)

        // The old line 2 is gone: previous returns to line 1 and next skips
        // straight to line 3 again instead of merging the previous queue.
        coordinator.playPreviousLine()
        assertEquals(LINE_1, (coordinator.state.value as PlaybackState.Previewing).lineId)
        coordinator.playNextLine()
        assertEquals(LINE_3, (coordinator.state.value as PlaybackState.Previewing).lineId)
        assertEquals(ClipRange(5_500L, 8_000L), factory.preview!!.clip)

        // Dropping the queue leaves navigation inert.
        coordinator.submitBackgroundQueue(null)
        val engine = factory.preview!!
        coordinator.playPreviousLine()
        assertSame(engine, factory.preview)
        assertEquals(LINE_3, (coordinator.state.value as PlaybackState.Previewing).lineId)
    }

    @Test
    fun releaseDropsTheBackgroundQueue() {
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 3_000L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )
        coordinator.previewLine(currentLineOneShot())
        coordinator.release()

        coordinator.previewLine(currentLineOneShot())
        val engine = factory.preview!!
        val state = coordinator.state.value

        coordinator.playNextLine()

        assertSame(engine, factory.preview)
        assertFalse(engine.released)
        assertEquals(state, coordinator.state.value)
        assertEquals(LINE_1, (coordinator.state.value as PlaybackState.Previewing).lineId)
        assertTrue(engine.playing)
    }

    @Test
    fun navigatingFromAPausedLineStartsTheAdjacentLinePlaying() {
        coordinator.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 3_000L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )
        coordinator.previewLine(currentLineLoop(gapMs = 1_000L).copy(endMs = 3_000L))
        coordinator.pausePreview()
        assertTrue((coordinator.state.value as PlaybackState.Previewing).paused)
        val pausedEngine = factory.preview!!

        coordinator.playNextLine()

        val next = coordinator.state.value as PlaybackState.Previewing
        assertEquals(LINE_2, next.lineId)
        assertFalse(next.paused)
        assertEquals(1, next.pass)
        assertEquals(3, next.totalPasses)
        assertEquals(1_000L, next.gapMs)
        assertTrue(pausedEngine.released)
        assertTrue(factory.preview!!.playing)
        assertFalse(coordinator.isMainPlaying())
    }

    @Test
    fun a40MsCurrentLineIsReachableFromEitherSideAndStepsBothWays() {
        val shortLineId = 104L
        coordinator.submitBackgroundQueue(
            buildBackgroundLineQueue(
                trackId = TRACK,
                uri = URI,
                lines = listOf(
                    readerLine(LINE_1, 1_000L, 2_000L),
                    readerLine(shortLineId, 2_000L, 2_040L),
                    readerLine(LINE_2, 3_000L, 5_000L),
                ),
                recordingDurationMs = 5_000L,
            ),
        )
        // 原句 on the 40 ms line: both Previous and Next are available.
        coordinator.previewLine(
            currentLineOneShot(lineId = shortLineId, startMs = 2_000L, endMs = 2_040L),
        )
        assertEquals(ClipRange(2_000L, 2_040L), factory.preview!!.clip)
        assertEquals(shortLineId, (coordinator.state.value as PlaybackState.Previewing).lineId)

        coordinator.playPreviousLine()
        assertEquals(LINE_1, (coordinator.state.value as PlaybackState.Previewing).lineId)
        assertEquals(ClipRange(1_000L, 2_000L), factory.preview!!.clip)

        coordinator.playNextLine()
        assertEquals(shortLineId, (coordinator.state.value as PlaybackState.Previewing).lineId)
        assertEquals(ClipRange(2_000L, 2_040L), factory.preview!!.clip)

        coordinator.playNextLine()
        assertEquals(LINE_2, (coordinator.state.value as PlaybackState.Previewing).lineId)
        assertEquals(ClipRange(3_000L, 5_000L), factory.preview!!.clip)

        // Reaching the 40 ms line from the next playable neighbour.
        coordinator.playPreviousLine()
        assertEquals(shortLineId, (coordinator.state.value as PlaybackState.Previewing).lineId)
        assertEquals(ClipRange(2_000L, 2_040L), factory.preview!!.clip)
        assertEquals(PlaybackPurpose.CURRENT_LINE, (coordinator.state.value as PlaybackState.Previewing).purpose)
    }

    // ---- Ticket 04: media session ownership seam -------------------------

    @Test
    fun activeEngineFollowsOwnershipBetweenMainAndPreview() {
        assertNull(coordinator.activePlaybackEngine())

        coordinator.playTrack(TRACK, URI)
        assertSame(factory.main, coordinator.activePlaybackEngine())

        factory.main.position = 20_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        assertSame(factory.preview, coordinator.activePlaybackEngine())

        coordinator.pausePreview()
        assertSame(factory.preview, coordinator.activePlaybackEngine())

        // A parked song after a preview is not audible: no session item.
        coordinator.stopPreview()
        assertNull(coordinator.activePlaybackEngine())

        // A natural preview end hands the audio back to the main engine.
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        factory.preview?.end()
        assertEquals(PlaybackState.PlayingMain(TRACK, 20_000L), coordinator.state.value)
        assertSame(factory.main, coordinator.activePlaybackEngine())

        coordinator.release()
        assertNull(coordinator.activePlaybackEngine())
    }

    @Test
    fun activeEngineListenerIsNotifiedOnOwnershipChangeAndSameStateReplacement() {
        var notifications = 0
        val listener = { notifications += 1 }
        coordinator.addActiveEngineListener(listener)

        coordinator.playTrack(TRACK, URI)
        assertTrue(notifications >= 1)

        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        val firstEngine = factory.preview
        val beforeReplacement = notifications
        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)

        // The state value is identical, yet the coordinator replaced the
        // preview engine; the session must still follow the new one.
        assertEquals(
            PlaybackState.Previewing(LINE_1, loop = false, startMs = 1_000L, endMs = 3_000L),
            coordinator.state.value,
        )
        assertNotSame(firstEngine, factory.preview)
        assertSame(factory.preview, coordinator.activePlaybackEngine())
        assertTrue(notifications > beforeReplacement)

        coordinator.removeActiveEngineListener(listener)
        val afterRemoval = notifications
        coordinator.stopPreview()
        assertEquals(afterRemoval, notifications)
    }

    @Test
    fun resumeMainResumesThePausedSongWithItsRememberedRecording() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 12_500L
        coordinator.pauseMain()
        assertEquals(PlaybackState.MainPaused(TRACK, 12_500L), coordinator.state.value)

        coordinator.resumeMain()

        assertTrue(factory.main.playing)
        assertEquals(URI, factory.main.preparedUri)
        assertEquals(12_500L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 12_500L), coordinator.state.value)

        // The remembered recording is the last full-song request.
        coordinator.playTrack(OTHER_TRACK, OTHER_URI)
        factory.main.position = 3_000L
        coordinator.pauseMain()
        coordinator.resumeMain()
        assertEquals(OTHER_URI, factory.main.preparedUri)
        assertEquals(PlaybackState.PlayingMain(OTHER_TRACK, 3_000L), coordinator.state.value)
    }

    @Test
    fun resumeMainIsInertUnlessTheFullSongIsPaused() {
        coordinator.resumeMain()
        assertNull(factory.mainOrNull())

        coordinator.previewLine(TRACK, URI, LINE_1, 1_000L, 3_000L, loop = false)
        val state = coordinator.state.value
        coordinator.resumeMain()

        assertEquals(state, coordinator.state.value)
        assertFalse(coordinator.isMainPlaying())
        assertNull(factory.mainOrNull())
    }

    @Test
    fun nowPlayingMetadataIsHeldUntilReplacedOrReleased() {
        val metadata = NowPlayingMetadata(
            trackId = TRACK,
            title = "Song",
            artist = "Artist",
            lines = mapOf(LINE_1 to "Current line"),
        )
        assertEquals(PlaybackState.Idle, coordinator.state.value)

        coordinator.submitNowPlaying(metadata)
        assertSame(metadata, coordinator.nowPlaying())
        assertEquals(PlaybackState.Idle, coordinator.state.value)

        coordinator.playTrack(TRACK, URI)
        coordinator.release()
        assertNull(coordinator.nowPlaying())

        coordinator.submitNowPlaying(metadata)
        coordinator.submitNowPlaying(null)
        assertNull(coordinator.nowPlaying())
    }

    /**
     * Ticket 05: the background decision keeps the reader's current line
     * playing (the screen issues no stop or pause), and the parked full-song
     * position still survives for an explicit resume afterwards.
     */
    @Test
    fun parkedFullSongPositionSurvivesBackgroundCurrentLinePlayback() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 20_000L
        coordinator.previewLine(currentLineLoop(gapMs = 1_000L))
        val preview = factory.preview!!

        assertEquals(
            BackgroundPlaybackDecision.CONTINUE,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.Line(PlaybackPurpose.CURRENT_LINE),
                backgroundAvailable = true,
            ),
        )
        assertTrue(preview.playing)
        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)

        // The line ends in the background; the song stays parked at 20 s and
        // only an explicit play brings it back to that position.
        coordinator.stopPreview()
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 20_000L, wasPlaying = false),
            coordinator.state.value,
        )
        coordinator.playTrack(TRACK, URI)
        assertTrue(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 20_000L), coordinator.state.value)
    }

    // ---- Ticket 07: permanent audio-focus loss ---------------------------

    @Test
    fun permanentFocusLossOnMainEngineReflectsPauseAndResumesAtTheHeldPosition() {
        coordinator.playTrack(TRACK, URI)
        factory.main.position = 12_500L

        factory.main.losePermanentAudioFocus()

        assertFalse(factory.main.playing)
        assertEquals(PlaybackState.MainPaused(TRACK, 12_500L), coordinator.state.value)
        assertFalse(coordinator.isMainPlaying())

        coordinator.resumeMain()

        assertTrue(factory.main.playing)
        assertEquals(12_500L, factory.main.position)
        assertEquals(PlaybackState.PlayingMain(TRACK, 12_500L), coordinator.state.value)
    }

    @Test
    fun permanentFocusLossOnCurrentLineKeepsPassPlanAndParkedSongForFirstResume() {
        val scheduler = ManualGapScheduler()
        val recording = RecordingEngineFactory()
        val subject = DefaultPlaybackCoordinator(recording, gapScheduler = scheduler)
        subject.playTrack(TRACK, URI)
        recording.main.position = 20_000L
        subject.previewLine(currentLineLoop(gapMs = 1_000L))
        val preview = recording.preview!!
        preview.end()
        scheduler.elapse() // pass 2
        preview.position = 1_150L

        preview.losePermanentAudioFocus()

        assertFalse(preview.playing)
        val paused = subject.state.value as PlaybackState.Previewing
        assertTrue(paused.paused)
        assertEquals(PlaybackPurpose.CURRENT_LINE, paused.purpose)
        assertEquals(2, paused.pass)
        assertEquals(3, paused.totalPasses)
        assertEquals(0.5f, paused.speed)
        assertEquals(1_000L, paused.gapMs)
        assertFalse(subject.isMainPlaying())
        assertEquals(20_000L, recording.main.position)

        subject.resumePreview()

        assertTrue(preview.playing)
        assertEquals(1_150L, preview.position)
        val resumed = subject.state.value as PlaybackState.Previewing
        assertFalse(resumed.paused)
        assertEquals(2, resumed.pass)
        assertEquals(3, resumed.totalPasses)
        assertEquals(PlaybackPurpose.CURRENT_LINE, resumed.purpose)
        assertFalse(subject.isMainPlaying())
        assertEquals(20_000L, recording.main.position)
        assertEquals(1, scheduler.scheduleCount)
    }

    @Test
    fun permanentFocusLossDuringAGapCancelsTheWaitAndResumeRequeuesTheSamePass() {
        val scheduler = ManualGapScheduler()
        val recording = RecordingEngineFactory()
        val subject = DefaultPlaybackCoordinator(recording, gapScheduler = scheduler)
        subject.previewLine(currentLineLoop(gapMs = 1_000L))
        val preview = recording.preview!!
        preview.end()
        val staleTimer = scheduler.callback!!
        assertEquals(1_000L, scheduler.waitMs)

        preview.losePermanentAudioFocus()

        val paused = subject.state.value as PlaybackState.Previewing
        assertTrue(paused.paused)
        assertTrue(paused.waiting)
        assertEquals(1, paused.pass)
        assertNull(scheduler.waitMs)
        staleTimer()
        assertEquals(paused, subject.state.value)

        subject.resumePreview()

        assertEquals(1_000L, scheduler.waitMs)
        val resumed = subject.state.value as PlaybackState.Previewing
        assertFalse(resumed.paused)
        assertTrue(resumed.waiting)
        assertEquals(1, resumed.pass)
        scheduler.elapse()
        assertEquals(2, (subject.state.value as PlaybackState.Previewing).pass)
        assertTrue(preview.playing)
    }

    @Test
    fun focusLossFromAReplacedEngineCannotPauseItsSuccessorOrBreakItsGap() {
        val scheduler = ManualGapScheduler()
        val recording = RecordingEngineFactory()
        val subject = DefaultPlaybackCoordinator(recording, gapScheduler = scheduler)
        subject.submitBackgroundQueue(
            queueOf(
                BackgroundLine(LINE_1, 1_000L, 2_200L),
                BackgroundLine(LINE_2, 3_000L, 5_000L),
            ),
        )
        subject.previewLine(currentLineLoop(gapMs = 1_000L))
        val oldPreview = recording.preview!!
        val oldListener = oldPreview.listener
        oldPreview.end()
        scheduler.elapse() // pass 2 on the outgoing engine

        subject.playNextLine()
        val currentPreview = recording.preview!!
        val currentState = subject.state.value
        assertEquals(1, (currentState as PlaybackState.Previewing).pass)
        assertEquals(3, currentState.totalPasses)

        // Both a detached callback and one already in flight from the old
        // engine must leave the successor playing.
        oldPreview.losePermanentAudioFocus()
        oldListener?.onPermanentAudioFocusLoss(oldPreview)

        assertSame(currentPreview, recording.preview)
        assertEquals(currentState, subject.state.value)
        assertTrue(currentPreview.playing)

        // The successor's scheduled gap still follows the existing pass rules.
        currentPreview.end()
        assertEquals(1_000L, scheduler.waitMs)
        scheduler.elapse()
        assertEquals(2, (subject.state.value as PlaybackState.Previewing).pass)
        assertTrue(currentPreview.playing)

        // A focus loss on the successor still pauses and resumes in place.
        currentPreview.losePermanentAudioFocus()
        assertTrue((subject.state.value as PlaybackState.Previewing).paused)
        subject.resumePreview()
        assertFalse((subject.state.value as PlaybackState.Previewing).paused)
        assertTrue(currentPreview.playing)
    }

    @Test
    fun staleMainEngineFocusLossCannotPauseALivePreview() {
        coordinator.playTrack(TRACK, URI)
        val mainListener = factory.main.listener
        factory.main.position = 20_000L
        coordinator.previewLine(currentLineOneShot())
        val preview = factory.preview!!
        val previewState = coordinator.state.value

        mainListener?.onPermanentAudioFocusLoss(factory.main)

        assertEquals(previewState, coordinator.state.value)
        assertTrue(preview.playing)
        assertFalse(coordinator.isMainPlaying())
        assertEquals(20_000L, factory.main.position)
    }

    @Test
    fun focusLossWhileAlreadyUserPausedLeavesThePausedPassUntouched() {
        val scheduler = ManualGapScheduler()
        val recording = RecordingEngineFactory()
        val subject = DefaultPlaybackCoordinator(recording, gapScheduler = scheduler)
        subject.previewLine(currentLineLoop(gapMs = 1_000L))
        val preview = recording.preview!!
        preview.end()
        scheduler.elapse()
        subject.pausePreview()
        val paused = subject.state.value as PlaybackState.Previewing

        preview.losePermanentAudioFocus()

        assertEquals(paused, subject.state.value)
        assertFalse(preview.playing)
        assertEquals(1, scheduler.scheduleCount)
    }

    // ---- Ticket 08: foreground/background reporting for session controls ----

    @Test
    fun offScreenTransitionRefreshesSessionWithoutStartingOrStoppingAudio() {
        val subject = DefaultPlaybackCoordinator(factory)
        var notifications = 0
        subject.addActiveEngineListener { notifications += 1 }
        subject.playTrack(TRACK, URI)
        factory.main.position = 3_000L
        subject.pauseMain()
        val parked = PlaybackState.MainPaused(TRACK, 3_000L)
        assertEquals(parked, subject.state.value)
        val before = notifications

        subject.setReaderOffScreen(true)

        assertTrue(subject.isReaderOffScreen())
        assertEquals(before + 1, notifications)
        assertEquals(parked, subject.state.value)
        assertEquals(3_000L, factory.main.position)
        assertFalse(subject.isMainPlaying())

        subject.setReaderOffScreen(false)
        assertFalse(subject.isReaderOffScreen())
        assertEquals(before + 2, notifications)
        assertEquals(parked, subject.state.value)
        assertFalse("returning to the foreground starts no audio", subject.isMainPlaying())

        subject.setReaderOffScreen(true)
        subject.release()
        assertFalse("release clears the stale off-screen flag", subject.isReaderOffScreen())
    }

    // ---- Ticket 11: the engine never repeats a policy-managed loop ------

    @Test
    fun engineRepeatsOnlyLoopsThePolicyDoesNotCount() {
        PlaybackPurpose.entries.forEach { purpose ->
            val request = PreviewRequest(
                trackId = TRACK,
                lineId = LINE_1,
                uri = URI,
                startMs = 1_000L,
                endMs = 3_000L,
                loop = true,
                purpose = purpose,
                repeatCount = 3,
                gapMs = 1_000L,
            )
            val engineFactory = RecordingEngineFactory()
            DefaultPlaybackCoordinator(engineFactory).previewLine(request)
            assertEquals(
                "engine loop flag for $purpose",
                !purpose.usesManagedPasses(),
                engineFactory.preview?.loop,
            )

            val oneShotFactory = RecordingEngineFactory()
            DefaultPlaybackCoordinator(oneShotFactory).previewLine(request.copy(loop = false))
            assertFalse("one-shot $purpose never repeats itself", oneShotFactory.preview?.loop ?: true)
        }
    }

    @Test
    fun managedPassesReachTheFakeEngineAsReplaysAndGapsNeverAsEngineLoops() {
        setOf(PlaybackPurpose.PRACTICE, PlaybackPurpose.CURRENT_LINE).forEach { purpose ->
            val gapScheduler = ManualGapScheduler()
            val engineFactory = RecordingEngineFactory()
            val subject = DefaultPlaybackCoordinator(engineFactory, gapScheduler = gapScheduler)
            val request = PreviewRequest(
                trackId = TRACK,
                lineId = LINE_1,
                uri = URI,
                startMs = 1_000L,
                endMs = 3_000L,
                loop = true,
                purpose = purpose,
                repeatCount = 3,
                gapMs = 1_000L,
            )
            subject.previewLine(request)
            assertFalse("engine must not repeat $purpose", engineFactory.preview?.loop ?: true)

            engineFactory.preview!!.end()
            assertEquals(1_000L, gapScheduler.waitMs)
            assertFalse(engineFactory.preview!!.playing)
            gapScheduler.elapse()
            assertTrue(engineFactory.preview!!.playing)
            assertEquals(2, (subject.state.value as PlaybackState.Previewing).pass)

            val unlimitedFactory = RecordingEngineFactory()
            val unlimited = DefaultPlaybackCoordinator(unlimitedFactory)
            unlimited.previewLine(request.copy(repeatCount = 0, gapMs = 0L))
            assertFalse("unlimited engine must not repeat $purpose", unlimitedFactory.preview?.loop ?: true)
            repeat(3) { unlimitedFactory.preview!!.end() }
            assertEquals(4, (unlimited.state.value as PlaybackState.Previewing).pass)
            assertFalse(unlimitedFactory.preview!!.released)
        }
    }

    private fun readerLine(id: Long, start: Long, end: Long) = LyricLineEntity(
        lyricLineId = id,
        trackId = TRACK,
        versionUuid = "v1",
        lineOrder = id.toInt(),
        rawStartTimeMs = start,
        rawEndTimeMs = end,
        rawLineNumber = id.toInt(),
        rawText = "line $id",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = "DERIVED",
        normalizedText = "line $id",
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun queueOf(vararg lines: BackgroundLine) = BackgroundLineQueue(
        trackId = TRACK,
        uri = URI,
        lines = lines.toList(),
    )

    private fun currentLineOneShot(
        lineId: Long = LINE_1,
        startMs: Long = 1_000L,
        endMs: Long = 3_000L,
    ) = PreviewRequest(
        trackId = TRACK,
        lineId = lineId,
        uri = URI,
        startMs = startMs,
        endMs = endMs,
        loop = false,
        purpose = PlaybackPurpose.CURRENT_LINE,
    )

    /** Ticket 02: a 1.2 s current-line loop at 0.5× with the chosen gap. */
    private fun currentLineLoop(gapMs: Long) = PreviewRequest(
        trackId = TRACK,
        lineId = LINE_1,
        uri = URI,
        startMs = 1_000L,
        endMs = 2_200L,
        loop = true,
        purpose = PlaybackPurpose.CURRENT_LINE,
        speed = 0.5f,
        repeatCount = 3,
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
        var appliedSpeed = 1f
        var released = false
        var prepareCount = 0
        var endWhenStopped = false

        override fun setSpeed(speed: Float) {
            appliedSpeed = speed
        }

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

        /** Emulates ExoPlayer pausing itself on AUDIOFOCUS_LOSS before notifying. */
        fun losePermanentAudioFocus() {
            playing = false
            listener?.onPermanentAudioFocusLoss(this)
        }
    }

    private companion object {
        const val TRACK = 7L
        const val LINE_1 = 101L
        const val LINE_2 = 102L
        const val LINE_3 = 103L
        const val URI = "content://audio/track"
        const val OTHER_TRACK = 8L
        const val OTHER_URI = "content://audio/other-track"
    }
}
