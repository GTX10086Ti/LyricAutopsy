package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Decision-layer tests: no Android, no player. Each test asserts the commands
 * the coordinator would execute, which is the contract the acceptance criteria
 * describe.
 */
class PreviewPolicyTest {
    private val policy = PreviewPolicy()

    @Test
    fun firstPreviewPausesMainAndRecordsPositionAndPlayState() {
        val commands = policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))

        assertEquals(listOf(PlaybackCommand.PauseMain(42_000L)), commands.dropLast(1))
        assertTrue(commands.last() is PlaybackCommand.StartPreview)
        assertEquals(MainSnapshot(TRACK, 42_000L, wasPlaying = true), policy.snapshot)
        assertEquals(
            PlaybackState.Previewing(LINE_1, loop = false, startMs = 1_000L, endMs = 3_000L),
            policy.state,
        )
    }

    @Test
    fun consecutivePreviewsKeepTheFirstSnapshotAndNeverResumeMain() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))
        // The main player is now paused; a second line is previewed.
        val commands = policy.startPreview(request(lineId = LINE_2), MainPlaybackInfo(TRACK, 42_000L, false))

        assertEquals(listOf(PlaybackCommand.StartPreview(request(lineId = LINE_2))), commands)
        assertEquals(MainSnapshot(TRACK, 42_000L, wasPlaying = true), policy.snapshot)
    }

    @Test
    fun parkedPositionSurvivesManyPreviewsEvenWhenPositionDriftsToZero() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))
        repeat(3) { policy.startPreview(request(lineId = LINE_2), MainPlaybackInfo(TRACK, 0L, false)) }

        assertEquals(42_000L, policy.snapshot?.positionMs)
        assertEquals(listOf(PlaybackCommand.PlayMain(42_000L)), policy.restoreMain())
    }

    @Test
    fun pausedMainRecordsWasPlayingFalseSoResumeDoesNothing() {
        val commands = policy.startPreview(request(), MainPlaybackInfo(TRACK, 12_000L, false))

        assertEquals(listOf(PlaybackCommand.StartPreview(request())), commands)
        assertEquals(MainSnapshot(TRACK, 12_000L, wasPlaying = false), policy.snapshot)
    }

    @Test
    fun wasPlayingFalseMeansRestoreEmitsNoPlayCommand() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 12_000L, false))
        policy.previewFinished()

        assertTrue(policy.restoreMain().isEmpty())
    }

    @Test
    fun noMainPlayerRecordsNoSnapshot() {
        policy.startPreview(request(), main = null)

        assertNull(policy.snapshot)
        policy.previewFinished()
        assertEquals(PlaybackState.Idle, policy.state)
    }

    @Test
    fun automaticAuditionEndsQuietlyAndLeavesTheSongParkedWithoutResumePermission() {
        policy.startPreview(
            request(purpose = PlaybackPurpose.AUDITION),
            MainPlaybackInfo(TRACK, 42_000L, true),
        )

        assertEquals(
            listOf(PlaybackCommand.FinishPreview),
            policy.previewEnded(),
        )
        // Ticket 24: an audition is a practice request, so the snapshot keeps
        // the track and position but loses the permission to resume by itself.
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            policy.state,
        )
        assertTrue(policy.restoreMain().isEmpty())
        assertEquals(42_000L, policy.snapshot?.positionMs)
    }

    @Test
    fun previewFinishedParksMainWithoutAutoResume() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))

        val commands = policy.previewFinished()

        assertEquals(listOf(PlaybackCommand.FinishPreview), commands)
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = true),
            policy.state,
        )
    }

    @Test
    fun previewEndedResumesMainWhenItWasPlaying() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))

        val commands = policy.previewEnded()

        assertEquals(
            listOf(PlaybackCommand.FinishPreview, PlaybackCommand.PlayMain(42_000L)),
            commands,
        )
        assertEquals(PlaybackState.PlayingMain(TRACK, 42_000L), policy.state)
        assertNull(policy.snapshot)
    }

    @Test
    fun practicePreviewEndsQuietlyAndKeepsTheParkedPositionForAnExplicitPlay() {
        val practice = request(purpose = PlaybackPurpose.PRACTICE)
        policy.startPreview(practice, MainPlaybackInfo(TRACK, 42_000L, true))

        assertEquals(
            listOf(PlaybackCommand.FinishPreview),
            policy.previewEnded(),
        )
        // Ticket 24: practice owns the audio, so ending it parks the song
        // without handing it back; only an explicit play resumes it.
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            policy.state,
        )
        assertTrue(policy.restoreMain().isEmpty())
        assertEquals(42_000L, policy.snapshot?.positionMs)
    }

    @Test
    fun practiceAuditionThenALaterOriginalPreviewEndNeverResumesTheSong() {
        policy.startPreview(
            request(purpose = PlaybackPurpose.PRACTICE),
            MainPlaybackInfo(TRACK, 9_876L, true),
        )
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())

        // 原句 after closing 精听: the same song is parked at the same position,
        // but this ordinary preview must not inherit a resume permission the
        // practice request already dropped.
        policy.startPreview(request(lineId = LINE_2), MainPlaybackInfo(TRACK, 9_876L, false))
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())

        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 9_876L, wasPlaying = false),
            policy.state,
        )
        assertTrue(policy.restoreMain().isEmpty())
        // The parked identity and position survive for an explicit play.
        assertEquals(MainSnapshot(TRACK, 9_876L, wasPlaying = false), policy.snapshot)
    }

    @Test
    fun stoppingAPracticeLoopDuringAGapThenALaterOriginalPreviewEndStaysParked() {
        policy.startPreview(practiceLoop(), MainPlaybackInfo(TRACK, 9_876L, true))
        val wait = policy.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
        policy.stopPreview()

        policy.startPreview(request(), MainPlaybackInfo(TRACK, 9_876L, false))
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())

        // The late timer of the stopped loop must not add a pass or resume.
        assertTrue(policy.gapElapsed(wait.token).isEmpty())
        assertTrue(policy.restoreMain().isEmpty())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 9_876L, wasPlaying = false),
            policy.state,
        )
        assertEquals(9_876L, policy.snapshot?.positionMs)
    }

    @Test
    fun crossSongPracticeKeepsTheMainSongsPositionWithoutResumePermission() {
        policy.startPreview(
            request(purpose = PlaybackPurpose.PRACTICE, trackId = OTHER_TRACK),
            MainPlaybackInfo(TRACK, 9_876L, true),
        )
        assertEquals(MainSnapshot(TRACK, 9_876L, wasPlaying = false), policy.snapshot)
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 9_876L, wasPlaying = false),
            policy.state,
        )

        // The main song's own 原句 later still must not resume it or move it.
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 9_876L, false))
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())
        assertTrue(policy.restoreMain().isEmpty())
        assertEquals(MainSnapshot(TRACK, 9_876L, wasPlaying = false), policy.snapshot)
    }

    @Test
    fun consecutiveOrdinaryPreviewsStillResumeTheSongOnceOnNaturalEnd() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.startPreview(request(lineId = LINE_2), MainPlaybackInfo(TRACK, 42_000L, false))

        assertEquals(
            listOf(PlaybackCommand.FinishPreview, PlaybackCommand.PlayMain(42_000L)),
            policy.previewEnded(),
        )
        assertEquals(PlaybackState.PlayingMain(TRACK, 42_000L), policy.state)
    }

    @Test
    fun previewEndedStaysParkedWhenMainWasPaused() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 12_000L, false))

        val commands = policy.previewEnded()

        assertEquals(listOf(PlaybackCommand.FinishPreview), commands)
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 12_000L, wasPlaying = false),
            policy.state,
        )
        assertTrue(policy.restoreMain().isEmpty())
    }

    @Test
    fun previewEndedWithoutAnyMainPlayerGoesIdle() {
        policy.startPreview(request(), main = null)

        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())
        assertEquals(PlaybackState.Idle, policy.state)
    }

    @Test
    fun mainEndedDuringPreviewKeepsThePreviewState() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))

        assertTrue(policy.onMainEnded().isEmpty())
        assertEquals(
            PlaybackState.Previewing(LINE_1, loop = false, startMs = 1_000L, endMs = 3_000L),
            policy.state,
        )
        // The still-running preview stays stoppable.
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.stopPreview())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = true),
            policy.state,
        )
    }

    @Test
    fun mainErrorDuringPreviewKeepsThePreviewState() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))

        assertTrue(policy.onError(PlaybackStage.MAIN, "文件已丢失").isEmpty())
        assertTrue(policy.state is PlaybackState.Previewing)
        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.stopPreview())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = true),
            policy.state,
        )
    }

    @Test
    fun stopPreviewFromAPreviewErrorParksTheMainPlayer() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.onError(PlaybackStage.PREVIEW, "解码失败")

        val commands = policy.stopPreview()

        assertEquals(listOf(PlaybackCommand.FinishPreview), commands)
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = true),
            policy.state,
        )
    }

    @Test
    fun stoppingAnIdlePolicyIsANoOp() {
        assertTrue(policy.stopPreview().isEmpty())
        assertEquals(PlaybackState.Idle, policy.state)
    }

    @Test
    fun explicitRestorePlaysFromSnapshotPosition() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.previewFinished()

        val commands = policy.restoreMain()

        assertEquals(listOf(PlaybackCommand.PlayMain(42_000L)), commands)
        assertEquals(PlaybackState.PlayingMain(TRACK, 42_000L), policy.state)
    }

    @Test
    fun releaseStopsPreviewAndDropsTheSnapshot() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))

        val commands = policy.release()

        assertEquals(
            listOf(PlaybackCommand.FinishPreview, PlaybackCommand.ReleasePlayers),
            commands,
        )
        assertNull(policy.snapshot)
        assertEquals(PlaybackState.Idle, policy.state)
    }

    @Test
    fun previewErrorKeepsSnapshotAndLearningRelevantState() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))

        val commands = policy.onError(PlaybackStage.PREVIEW, "解码失败")

        assertEquals(listOf(PlaybackCommand.FinishPreview), commands)
        assertEquals(PlaybackState.Error(PlaybackStage.PREVIEW, "解码失败"), policy.state)
        // The resume intent survives the error, so no learning state is lost.
        assertNotNull(policy.snapshot)
        assertEquals(listOf(PlaybackCommand.PlayMain(42_000L)), policy.restoreMain())
    }

    @Test
    fun mainErrorKeepsSnapshotForRetry() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.previewFinished()

        policy.onError(PlaybackStage.MAIN, "文件已丢失")

        assertEquals(PlaybackState.Error(PlaybackStage.MAIN, "文件已丢失"), policy.state)
        assertEquals(42_000L, policy.snapshot?.positionMs)
    }

    @Test
    fun userPausingMainCancelsAnyRestoreIntent() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.previewFinished()

        policy.onMainPaused(TRACK, 30_000L)

        assertNull(policy.snapshot)
        assertTrue(policy.restoreMain().isEmpty())
        assertEquals(PlaybackState.MainPaused(TRACK, 30_000L), policy.state)
    }

    @Test
    fun startingMainClearsSnapshotSoALaterPreviewResnapshots() {
        policy.startPreview(request(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.previewFinished()
        policy.onMainPlayed(TRACK, 42_000L)

        assertNull(policy.snapshot)
        assertEquals(PlaybackState.PlayingMain(TRACK, 42_000L), policy.state)
    }

    private fun request(
        lineId: Long = LINE_1,
        purpose: PlaybackPurpose = PlaybackPurpose.LYRIC_PREVIEW,
        trackId: Long = TRACK,
    ) = PreviewRequest(
        trackId = trackId,
        lineId = lineId,
        uri = "content://audio/track",
        startMs = 1_000L,
        endMs = 3_000L,
        loop = false,
        purpose = purpose,
    )

    /** A 1.2 s practice loop at 0.5× with a one-second speaking gap. */
    private fun practiceLoop() = PreviewRequest(
        trackId = TRACK,
        lineId = LINE_1,
        uri = "content://audio/track",
        startMs = 1_000L,
        endMs = 2_200L,
        loop = true,
        purpose = PlaybackPurpose.PRACTICE,
        speed = 0.5f,
        repeatCount = 3,
        gapMs = 1_000L,
    )

    private companion object {
        const val TRACK = 7L
        const val OTHER_TRACK = 8L
        const val LINE_1 = 101L
        const val LINE_2 = 102L
    }
}
