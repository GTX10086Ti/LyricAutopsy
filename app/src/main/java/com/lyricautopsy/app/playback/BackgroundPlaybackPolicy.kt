package com.lyricautopsy.app.playback

/** What leaving the foreground should do to the audio that is playing. */
enum class BackgroundPlaybackDecision {
    CONTINUE,
    STOP,
}

/**
 * Ticket 05: what is producing audio when the app leaves the foreground. The
 * full song has no preview purpose, so it is its own subject; a line carries
 * only the purpose that owns it.
 */
sealed interface BackgroundPlaybackSubject {
    data object FullSong : BackgroundPlaybackSubject

    data class Line(val purpose: PlaybackPurpose) : BackgroundPlaybackSubject
}

/**
 * Ticket 05: pure background decision keyed on playback purpose only.
 *
 * With the media notification available and the playback service running,
 * leaving the foreground keeps only the reader's current line
 * ([PlaybackPurpose.CURRENT_LINE], one-shot or single-line loop) and the full
 * song playing. Intensive-listening passes, their speaking gaps, boundary
 * auditions and ordinary lyric previews stop. Without the notification or the
 * service nothing continues in the background, exactly as before this ticket.
 */
object BackgroundPlaybackPolicy {
    fun decide(
        subject: BackgroundPlaybackSubject,
        backgroundAvailable: Boolean,
    ): BackgroundPlaybackDecision {
        if (!backgroundAvailable) return BackgroundPlaybackDecision.STOP
        return when (subject) {
            BackgroundPlaybackSubject.FullSong -> BackgroundPlaybackDecision.CONTINUE
            is BackgroundPlaybackSubject.Line -> when (subject.purpose) {
                PlaybackPurpose.CURRENT_LINE -> BackgroundPlaybackDecision.CONTINUE
                PlaybackPurpose.LYRIC_PREVIEW,
                PlaybackPurpose.PRACTICE,
                PlaybackPurpose.AUDITION,
                -> BackgroundPlaybackDecision.STOP
            }
        }
    }

    /** The audio subject currently held by the coordinator, if any. */
    fun subjectOf(state: PlaybackState): BackgroundPlaybackSubject? = when (state) {
        is PlaybackState.PlayingMain,
        is PlaybackState.MainPaused,
        -> BackgroundPlaybackSubject.FullSong
        is PlaybackState.Previewing -> BackgroundPlaybackSubject.Line(state.purpose)
        PlaybackState.Idle,
        is PlaybackState.MainPausedForPreview,
        is PlaybackState.Error,
        -> null
    }

    /**
     * Ticket 08: the same decision applied to a session command that arrives
     * after leaving the foreground. A full song that was paused by the
     * unavailable fallback is still subject to [BackgroundPlaybackDecision.STOP]
     * while off screen, so a late Play cannot restart uncontrollable audio.
     */
    fun decide(
        state: PlaybackState,
        backgroundAvailable: Boolean,
    ): BackgroundPlaybackDecision = subjectOf(state)
        ?.let { decide(it, backgroundAvailable) }
        ?: BackgroundPlaybackDecision.STOP

    /**
     * Ticket 08: whether the media session may offer or accept controls for
     * [state]. Off screen this is the background decision; in the foreground an
     * explicit resume stays available even when notifications are denied.
     * Returning true never starts audio by itself.
     */
    fun mayControlOffScreen(
        state: PlaybackState,
        offScreen: Boolean,
        backgroundAvailable: Boolean,
    ): Boolean = !offScreen || decide(state, backgroundAvailable) == BackgroundPlaybackDecision.CONTINUE
}
