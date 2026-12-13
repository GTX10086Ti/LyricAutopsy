package com.lyricautopsy.app.playback

/**
 * Side effects the policy asks a coordinator to run. The policy owns decisions
 * only; it never touches a player, so it is unit-testable without Android.
 */
sealed interface PlaybackCommand {
    data class PauseMain(val positionMs: Long) : PlaybackCommand

    data class PlayMain(val resumePositionMs: Long) : PlaybackCommand

    data class StartPreview(val request: PreviewRequest) : PlaybackCommand

    /**
     * Start the next pass of a user-managed practice loop by seeking the live
     * preview engine back to the clip start. The engine is reused, so a stale
     * completion from an earlier pass cannot affect the new one.
     */
    data object ReplayPreview : PlaybackCommand

    data object FinishPreview : PlaybackCommand

    data object ReleasePlayers : PlaybackCommand
}
