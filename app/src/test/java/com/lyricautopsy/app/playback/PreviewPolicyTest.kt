package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // ---- Ticket 02: the reader's current line and pause/resume ----------

    @Test
    fun currentLineOneShotParksTheSongWithoutResumePermission() {
        val currentLine = request(purpose = PlaybackPurpose.CURRENT_LINE)
        val commands = policy.startPreview(currentLine, MainPlaybackInfo(TRACK, 42_000L, true))

        assertEquals(listOf(PlaybackCommand.PauseMain(42_000L)), commands.dropLast(1))
        assertEquals(PlaybackCommand.StartPreview(currentLine), commands.last())
        assertEquals(MainSnapshot(TRACK, 42_000L, wasPlaying = false), policy.snapshot)
        assertEquals(
            PlaybackState.Previewing(
                LINE_1,
                loop = false,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = PlaybackPurpose.CURRENT_LINE,
            ),
            policy.state,
        )

        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            policy.state,
        )
        assertTrue(policy.restoreMain().isEmpty())
        assertEquals(42_000L, policy.snapshot?.positionMs)
    }

    @Test
    fun currentLineLoopIsCountedPassByPassAndEndsQuietlyLikePractice() {
        policy.startPreview(currentLineLoop(), MainPlaybackInfo(TRACK, 42_000L, true))

        val first = policy.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
        assertEquals(1_000L, first.waitMs)
        var running = policy.state as PlaybackState.Previewing
        assertEquals(PlaybackPurpose.CURRENT_LINE, running.purpose)
        assertEquals(1, running.pass)
        assertEquals(3, running.totalPasses)

        assertEquals(listOf(PlaybackCommand.ReplayPreview), policy.gapElapsed(first.token))
        running = policy.state as PlaybackState.Previewing
        assertEquals(2, running.pass)
        assertEquals(0.5f, running.speed)
        assertEquals(1_000L, running.gapMs)

        val second = policy.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
        assertEquals(listOf(PlaybackCommand.ReplayPreview), policy.gapElapsed(second.token))
        assertEquals(3, (policy.state as PlaybackState.Previewing).pass)

        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.previewEnded())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            policy.state,
        )
        assertTrue(policy.restoreMain().isEmpty())
    }

    @Test
    fun singleLineLoopAndPracticeLoopAreDistinguishableByPurposeAlone() {
        val currentLinePolicy = PreviewPolicy()
        val practicePolicy = PreviewPolicy()
        val base = currentLineLoop(gapMs = 0L)

        currentLinePolicy.startPreview(base, main = null)
        practicePolicy.startPreview(base.copy(purpose = PlaybackPurpose.PRACTICE), main = null)

        val currentLine = currentLinePolicy.state as PlaybackState.Previewing
        val practice = practicePolicy.state as PlaybackState.Previewing
        assertEquals(PlaybackPurpose.CURRENT_LINE, currentLine.purpose)
        assertEquals(PlaybackPurpose.PRACTICE, practice.purpose)
        // Every other field is identical: the difference is purpose alone.
        assertEquals(practice.copy(purpose = PlaybackPurpose.CURRENT_LINE), currentLine)
        assertEquals(currentLinePolicy.previewEnded(), practicePolicy.previewEnded())
    }

    @Test
    fun pausingAOneShotCurrentLineKeepsItsPlanAndLateEventsAreInert() {
        policy.startPreview(
            request(purpose = PlaybackPurpose.CURRENT_LINE),
            MainPlaybackInfo(TRACK, 42_000L, true),
        )

        assertEquals(listOf(PlaybackCommand.PausePreview), policy.pausePreview())

        val paused = policy.state as PlaybackState.Previewing
        assertTrue(paused.paused)
        assertEquals(1, paused.pass)
        assertEquals(1, paused.totalPasses)
        assertEquals(1f, paused.speed)
        assertEquals(0L, paused.gapMs)
        assertEquals(MainSnapshot(TRACK, 42_000L, wasPlaying = false), policy.snapshot)

        // A late end or timer while paused cannot finish the pass or resume.
        assertTrue(policy.previewEnded().isEmpty())
        assertTrue(policy.gapElapsed(0L).isEmpty())
        assertEquals(paused, policy.state)

        assertEquals(listOf(PlaybackCommand.ResumePreview), policy.resumePreview())
        assertEquals(paused.copy(paused = false), policy.state)
        assertEquals(1, (policy.state as PlaybackState.Previewing).pass)
        assertFalse(policy.state is PlaybackState.PlayingMain)
        assertEquals(MainSnapshot(TRACK, 42_000L, wasPlaying = false), policy.snapshot)
    }

    @Test
    fun pausingALoopKeepsItsPassPlanSpeedAndGapAndResumeNeverAddsAPass() {
        policy.startPreview(currentLineLoop(), MainPlaybackInfo(TRACK, 42_000L, true))
        val wait = policy.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
        policy.gapElapsed(wait.token) // pass 2 is running
        val running = policy.state as PlaybackState.Previewing
        assertEquals(2, running.pass)

        assertEquals(listOf(PlaybackCommand.PausePreview), policy.pausePreview())
        val paused = policy.state as PlaybackState.Previewing
        assertEquals(running.copy(paused = true), paused)
        assertEquals(2, paused.pass)
        assertEquals(3, paused.totalPasses)
        assertEquals(0.5f, paused.speed)
        assertEquals(1_000L, paused.gapMs)
        assertEquals(42_000L, policy.snapshot?.positionMs)

        // The paused pass cannot finish or advance while held.
        assertTrue(policy.previewEnded().isEmpty())
        assertTrue(policy.gapElapsed(wait.token).isEmpty())
        assertEquals(paused, policy.state)

        assertEquals(listOf(PlaybackCommand.ResumePreview), policy.resumePreview())
        assertEquals(running, policy.state)
        assertEquals(2, (policy.state as PlaybackState.Previewing).pass)

        // The next natural end still belongs to pass 2 and only queues its gap.
        val nextWait = policy.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
        assertEquals(1_000L, nextWait.waitMs)
        assertEquals(2, (policy.state as PlaybackState.Previewing).pass)
        assertEquals(
            PlaybackState.Previewing(
                lineId = LINE_1,
                loop = true,
                startMs = 1_000L,
                endMs = 2_200L,
                purpose = PlaybackPurpose.CURRENT_LINE,
                speed = 0.5f,
                repeatCount = 3,
                pass = 2,
                totalPasses = 3,
                waiting = true,
                gapWaitMs = 1_000L,
                gapToken = nextWait.token,
                gapMs = 1_000L,
            ),
            policy.state,
        )
    }

    @Test
    fun pausingDuringAGapCancelsTheTimerAndResumeRequeuesTheSameWait() {
        policy.startPreview(
            currentLineLoop(gapMs = -1L),
            MainPlaybackInfo(TRACK, 42_000L, true),
        )
        val wait = policy.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
        assertEquals(2_400L, wait.waitMs)

        assertEquals(
            listOf(PlaybackCommand.CancelPracticeGap, PlaybackCommand.PausePreview),
            policy.pausePreview(),
        )
        val paused = policy.state as PlaybackState.Previewing
        assertTrue(paused.paused)
        assertTrue(paused.waiting)
        assertEquals(1, paused.pass)
        // The cancelled timer and any gap callback while paused are inert.
        assertTrue(policy.gapElapsed(wait.token).isEmpty())
        assertTrue(policy.gapElapsed(0L).isEmpty())
        assertEquals(paused, policy.state)

        val resumed = policy.resumePreview().single() as PlaybackCommand.SchedulePracticeGap
        assertEquals(2_400L, resumed.waitMs)
        assertTrue(resumed.token != wait.token)
        val resumedState = policy.state as PlaybackState.Previewing
        assertFalse(resumedState.paused)
        assertTrue(resumedState.waiting)
        assertEquals(1, resumedState.pass)

        // The old timer stays inert; the new one adds exactly one planned pass.
        assertTrue(policy.gapElapsed(wait.token).isEmpty())
        assertEquals(listOf(PlaybackCommand.ReplayPreview), policy.gapElapsed(resumed.token))
        assertEquals(2, (policy.state as PlaybackState.Previewing).pass)
        assertFalse((policy.state as PlaybackState.Previewing).waiting)
    }

    @Test
    fun pauseAndResumeIgnoreAnythingButALivePreview() {
        assertTrue(policy.pausePreview().isEmpty())
        assertTrue(policy.resumePreview().isEmpty())

        policy.startPreview(currentLineLoop(), main = null)
        assertTrue(policy.resumePreview().isEmpty())
        assertEquals(listOf(PlaybackCommand.PausePreview), policy.pausePreview())
        assertTrue(policy.pausePreview().isEmpty())
        assertEquals(listOf(PlaybackCommand.ResumePreview), policy.resumePreview())
        assertTrue(policy.resumePreview().isEmpty())
    }

    @Test
    fun pauseThenStopParksTheSongAndDropsTheQueuedGap() {
        policy.startPreview(currentLineLoop(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.pausePreview()

        assertEquals(listOf(PlaybackCommand.FinishPreview), policy.stopPreview())
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            policy.state,
        )
        assertTrue(policy.previewEnded().isEmpty())
        assertTrue(policy.resumePreview().isEmpty())
        assertTrue(policy.restoreMain().isEmpty())
        assertEquals(42_000L, policy.snapshot?.positionMs)
    }

    @Test
    fun pauseDuringGapThenStopCancelsTheGapAndParksTheSong() {
        policy.startPreview(currentLineLoop(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.previewEnded()
        policy.pausePreview()

        assertEquals(
            listOf(PlaybackCommand.CancelPracticeGap, PlaybackCommand.FinishPreview),
            policy.stopPreview(),
        )
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = false),
            policy.state,
        )
    }

    @Test
    fun pauseThenReplacementStartsAFreshRequestAndKeepsTheParkedSnapshot() {
        policy.startPreview(currentLineLoop(), MainPlaybackInfo(TRACK, 42_000L, true))
        val wait = policy.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
        policy.gapElapsed(wait.token)
        policy.pausePreview()

        val replacement = request(lineId = LINE_2, purpose = PlaybackPurpose.CURRENT_LINE)
        assertEquals(
            listOf(PlaybackCommand.StartPreview(replacement)),
            policy.startPreview(replacement, MainPlaybackInfo(TRACK, 42_000L, false)),
        )
        val fresh = policy.state as PlaybackState.Previewing
        assertEquals(LINE_2, fresh.lineId)
        assertEquals(1, fresh.pass)
        assertFalse(fresh.paused)
        assertFalse(fresh.waiting)
        assertEquals(MainSnapshot(TRACK, 42_000L, wasPlaying = false), policy.snapshot)
    }

    @Test
    fun pauseThenPreviewErrorFollowsTodaysErrorPath() {
        policy.startPreview(currentLineLoop(), MainPlaybackInfo(TRACK, 42_000L, true))
        policy.pausePreview()

        assertEquals(
            listOf(PlaybackCommand.FinishPreview),
            policy.onError(PlaybackStage.PREVIEW, "解码失败"),
        )
        assertEquals(PlaybackState.Error(PlaybackStage.PREVIEW, "解码失败"), policy.state)
        assertEquals(42_000L, policy.snapshot?.positionMs)
        assertTrue(policy.resumePreview().isEmpty())
    }

    // ---- Ticket 11: one shared rule for policy-counted loop passes -------

    @Test
    fun onlyPracticeAndCurrentLineUseManagedPasses() {
        assertEquals(
            setOf(PlaybackPurpose.PRACTICE, PlaybackPurpose.CURRENT_LINE),
            PlaybackPurpose.entries.filter { it.usesManagedPasses() }.toSet(),
        )
        // Background continuation is a separate decision: PRACTICE uses
        // managed passes but still stops on foreground loss, while CURRENT_LINE
        // uses the same pass plan and continues.
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.Line(PlaybackPurpose.PRACTICE),
                backgroundAvailable = true,
            ),
        )
        assertEquals(
            BackgroundPlaybackDecision.CONTINUE,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.Line(PlaybackPurpose.CURRENT_LINE),
                backgroundAvailable = true,
            ),
        )
    }

    @Test
    fun managedPassesCountFiniteAndUnlimitedLoopsGapsAndOneShots() {
        setOf(PlaybackPurpose.PRACTICE, PlaybackPurpose.CURRENT_LINE).forEach { purpose ->
            val finite = PreviewPolicy()
            finite.startPreview(loopRequest(purpose, repeatCount = 3, gapMs = 1_000L), main = null)
            val firstWait = finite.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
            assertEquals(1_000L, firstWait.waitMs)
            assertEquals(listOf(PlaybackCommand.ReplayPreview), finite.gapElapsed(firstWait.token))
            assertEquals(2, (finite.state as PlaybackState.Previewing).pass)
            val secondWait = finite.previewEnded().single() as PlaybackCommand.SchedulePracticeGap
            assertEquals(listOf(PlaybackCommand.ReplayPreview), finite.gapElapsed(secondWait.token))
            assertEquals(3, (finite.state as PlaybackState.Previewing).pass)
            assertEquals(listOf(PlaybackCommand.FinishPreview), finite.previewEnded())
            assertEquals(PlaybackState.Idle, finite.state)

            val unlimited = PreviewPolicy()
            unlimited.startPreview(loopRequest(purpose, repeatCount = 0, gapMs = 0L), main = null)
            repeat(4) {
                assertEquals(listOf(PlaybackCommand.ReplayPreview), unlimited.previewEnded())
            }
            val running = unlimited.state as PlaybackState.Previewing
            assertEquals(0, running.totalPasses)
            assertEquals(5, running.pass)

            val oneShot = PreviewPolicy()
            oneShot.startPreview(
                loopRequest(purpose, loop = false, repeatCount = 3, gapMs = 1_000L),
                main = null,
            )
            assertEquals(1, (oneShot.state as PlaybackState.Previewing).totalPasses)
            assertEquals(listOf(PlaybackCommand.FinishPreview), oneShot.previewEnded())
        }
    }

    @Test
    fun unmanagedPurposesNeverCountPassesOrQueueGaps() {
        setOf(PlaybackPurpose.LYRIC_PREVIEW, PlaybackPurpose.AUDITION).forEach { purpose ->
            val looping = PreviewPolicy()
            looping.startPreview(loopRequest(purpose, repeatCount = 3, gapMs = 1_000L), main = null)
            assertEquals(listOf(PlaybackCommand.FinishPreview), looping.previewEnded())

            val oneShot = PreviewPolicy()
            oneShot.startPreview(
                loopRequest(purpose, loop = false, repeatCount = 3, gapMs = 1_000L),
                main = null,
            )
            assertEquals(1, (oneShot.state as PlaybackState.Previewing).totalPasses)
            assertEquals(listOf(PlaybackCommand.FinishPreview), oneShot.previewEnded())
        }
    }

    /** Ticket 11: a loop request varying only purpose, loop, passes and gap. */
    private fun loopRequest(
        purpose: PlaybackPurpose,
        loop: Boolean = true,
        repeatCount: Int = 3,
        gapMs: Long = 0L,
    ) = PreviewRequest(
        trackId = TRACK,
        lineId = LINE_1,
        uri = "content://audio/track",
        startMs = 1_000L,
        endMs = 3_000L,
        loop = loop,
        purpose = purpose,
        repeatCount = repeatCount,
        gapMs = gapMs,
    )

    /** Ticket 02: a 1.2 s current-line loop at 0.5× with a one-second gap. */
    private fun currentLineLoop(gapMs: Long = 1_000L) = PreviewRequest(
        trackId = TRACK,
        lineId = LINE_1,
        uri = "content://audio/track",
        startMs = 1_000L,
        endMs = 2_200L,
        loop = true,
        purpose = PlaybackPurpose.CURRENT_LINE,
        speed = 0.5f,
        repeatCount = 3,
        gapMs = gapMs,
    )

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
