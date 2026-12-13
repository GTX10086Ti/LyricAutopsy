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
    fun automaticAuditionEndsQuietlyAndLeavesTheSongParked() {
        policy.startPreview(
            request(purpose = PlaybackPurpose.AUDITION),
            MainPlaybackInfo(TRACK, 42_000L, true),
        )

        assertEquals(
            listOf(PlaybackCommand.FinishPreview),
            policy.previewEnded(),
        )
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = true),
            policy.state,
        )
        assertEquals(listOf(PlaybackCommand.PlayMain(42_000L)), policy.restoreMain())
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
    fun practicePreviewEndsQuietlyAndExplicitResumeReturnsToTheParkedSongPosition() {
        val practice = request(purpose = PlaybackPurpose.PRACTICE)
        policy.startPreview(practice, MainPlaybackInfo(TRACK, 42_000L, true))

        assertEquals(
            listOf(PlaybackCommand.FinishPreview),
            policy.previewEnded(),
        )
        assertEquals(
            PlaybackState.MainPausedForPreview(TRACK, 42_000L, wasPlaying = true),
            policy.state,
        )
        assertEquals(listOf(PlaybackCommand.PlayMain(42_000L)), policy.restoreMain())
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
    ) = PreviewRequest(
        trackId = TRACK,
        lineId = lineId,
        uri = "content://audio/track",
        startMs = 1_000L,
        endMs = 3_000L,
        loop = false,
        purpose = purpose,
    )

    private companion object {
        const val TRACK = 7L
        const val LINE_1 = 101L
        const val LINE_2 = 102L
    }
}
