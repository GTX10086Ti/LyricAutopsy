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
}
