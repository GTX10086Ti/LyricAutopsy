package com.lyricautopsy.app.playback

/**
 * Ticket 04: song, artist and current line text shown by the media
 * notification. Song detail submits it (it owns the displayed texts); the
 * playback layer only holds it and never persists it.
 */
data class NowPlayingMetadata(
    val trackId: Long,
    val title: String?,
    val artist: String? = null,
    /** Line identity to its displayed text, for the current-line notification. */
    val lines: Map<Long, String> = emptyMap(),
)

/**
 * Ticket 04: what the thin media session shell shows for the coordinator's
 * current state. Pure data so the mapping is unit testable without Android.
 */
data class PlaybackSessionPresentation(
    val active: Boolean,
    val playing: Boolean,
    val title: String?,
    val artist: String?,
    val lineText: String?,
    val mediaId: String,
) {
    companion object {
        /** Nothing audible: no media item, so Media3 shows no notification. */
        val INACTIVE = PlaybackSessionPresentation(
            active = false,
            playing = false,
            title = null,
            artist = null,
            lineText = null,
            mediaId = "",
        )
    }
}

/**
 * Ticket 04: maps the coordinator state and the submitted song metadata to the
 * session's visible content.
 *
 * - Only an audible player is active: the full song while playing or paused,
 *   and a line preview while playing, held between passes or paused. A parked
 *   song after a preview, idle and error states expose no item, so the system
 *   notification disappears once playback stops for good.
 * - A paused line stays active and not playing, which is the resumable pause
 *   from Ticket 02: the notification keeps its play action so the same pass can
 *   continue from where it stopped.
 * - A waiting gap between loop passes still belongs to the playing request, so
 *   the notification keeps its pause action during the wait.
 * - The song title and artist come only from metadata for the same track; the
 *   current line text is looked up by the preview's line identity.
 */
fun playbackSessionPresentation(
    state: PlaybackState,
    nowPlaying: NowPlayingMetadata?,
): PlaybackSessionPresentation = when (state) {
    is PlaybackState.PlayingMain ->
        mainPresentation(state.trackId, playing = true, nowPlaying = nowPlaying)
    is PlaybackState.MainPaused ->
        mainPresentation(state.trackId, playing = false, nowPlaying = nowPlaying)
    is PlaybackState.Previewing -> PlaybackSessionPresentation(
        active = true,
        playing = !state.paused,
        title = nowPlaying?.title?.takeIf { it.isNotBlank() },
        artist = nowPlaying?.artist?.takeIf { it.isNotBlank() },
        lineText = nowPlaying?.lines?.get(state.lineId)?.takeIf { it.isNotBlank() },
        mediaId = "line-${state.lineId}",
    )
    PlaybackState.Idle,
    is PlaybackState.MainPausedForPreview,
    is PlaybackState.Error,
    -> PlaybackSessionPresentation.INACTIVE
}

private fun mainPresentation(
    trackId: Long,
    playing: Boolean,
    nowPlaying: NowPlayingMetadata?,
): PlaybackSessionPresentation {
    val song = nowPlaying?.takeIf { it.trackId == trackId }
    return PlaybackSessionPresentation(
        active = true,
        playing = playing,
        title = song?.title?.takeIf { it.isNotBlank() },
        artist = song?.artist?.takeIf { it.isNotBlank() },
        lineText = null,
        mediaId = "track-$trackId",
    )
}
