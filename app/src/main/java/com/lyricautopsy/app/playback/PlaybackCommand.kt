package com.lyricautopsy.app.playback

/**
 * Side effects the policy asks a coordinator to run. The policy owns decisions
 * only; it never touches a player, so it is unit-testable without Android.
 */
sealed interface PlaybackCommand {
    data class PauseMain(val positionMs: Long) : PlaybackCommand

    data class PlayMain(val resumePositionMs: Long) : PlaybackCommand

    data class StartPreview(val request: PreviewRequest) : PlaybackCommand

    data object FinishPreview : PlaybackCommand

    data object ReleasePlayers : PlaybackCommand
}
