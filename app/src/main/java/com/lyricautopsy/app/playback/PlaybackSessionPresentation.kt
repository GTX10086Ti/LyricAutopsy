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
 * Ticket 06: song and line identity the notification's tap opens. [lineId] is
 * null for the full song, which has no current line to select.
 */
data class PlaybackSessionEntryPoint(
    val trackId: Long,
    val lineId: Long? = null,
)

/**
 * Ticket 12: the notification's visible content and its tap destination,
 * derived together from one resolved song or line identity.
 */
data class PlaybackSessionSnapshot(
    val presentation: PlaybackSessionPresentation,
    val entryPoint: PlaybackSessionEntryPoint?,
)

/**
 * Ticket 12: resolves the active song or line once and uses that identity for
 * both the visible metadata and the activity entry point.
 *
 * - Only an audible player is active: the full song while playing or paused,
 *   and a line preview while playing, held between passes or paused. A parked
 *   song after a preview, idle and error states expose neither item nor
 *   destination, so the system notification disappears once playback stops
 *   for good.
 * - A paused line stays active and not playing, which is the resumable pause
 *   from Ticket 02: the notification keeps its play action so the same pass can
 *   continue from where it stopped.
 * - A waiting gap between loop passes still belongs to the playing request, so
 *   the notification keeps its pause action during the wait.
 * - The song title and artist come only from metadata for the same track; the
 *   current line text is looked up by the preview's line identity. A preview
 *   has no song identity without submitted metadata, so it offers no tap
 *   destination rather than sending the line to a stale song.
 */
fun playbackSessionSnapshot(
    state: PlaybackState,
    nowPlaying: NowPlayingMetadata?,
): PlaybackSessionSnapshot = activePlayback(state, nowPlaying)?.let { active ->
    PlaybackSessionSnapshot(active.presentation, active.entryPoint)
} ?: PlaybackSessionSnapshot(PlaybackSessionPresentation.INACTIVE, null)

/** Ticket 04: visible notification content for the coordinator's state. */
fun playbackSessionPresentation(
    state: PlaybackState,
    nowPlaying: NowPlayingMetadata?,
): PlaybackSessionPresentation = playbackSessionSnapshot(state, nowPlaying).presentation

/** Ticket 06: activity entry point for the same state and metadata. */
fun playbackSessionEntryPoint(
    state: PlaybackState,
    nowPlaying: NowPlayingMetadata?,
): PlaybackSessionEntryPoint? = playbackSessionSnapshot(state, nowPlaying).entryPoint

/**
 * One active song or line identity shared by the visible content and the tap
 * destination. [trackId] is null only when a line preview has no usable song
 * metadata; [lineId] is null for the full song.
 */
private class ActivePlayback(
    private val trackId: Long?,
    val lineId: Long?,
    val playing: Boolean,
    val title: String?,
    val artist: String?,
    val lineText: String?,
) {
    val mediaId: String = when (lineId) {
        null -> "track-$trackId"
        else -> "line-$lineId"
    }

    val entryPoint: PlaybackSessionEntryPoint? =
        trackId?.takeIf { it > 0L }?.let { PlaybackSessionEntryPoint(it, lineId) }

    val presentation: PlaybackSessionPresentation = PlaybackSessionPresentation(
        active = true,
        playing = playing,
        title = title,
        artist = artist,
        lineText = lineText,
        mediaId = mediaId,
    )
}

private fun activePlayback(
    state: PlaybackState,
    nowPlaying: NowPlayingMetadata?,
): ActivePlayback? = when (state) {
    is PlaybackState.PlayingMain -> activeSong(state.trackId, playing = true, nowPlaying)
    is PlaybackState.MainPaused -> activeSong(state.trackId, playing = false, nowPlaying)
    is PlaybackState.Previewing -> {
        // A preview's line identity carries no song; submitted metadata is its
        // only source of song identity. Without a valid track there is no safe
        // tap destination and no song text to show.
        val song = nowPlaying?.takeIf { it.trackId > 0L }
        ActivePlayback(
            trackId = song?.trackId,
            lineId = state.lineId,
            playing = !state.paused,
            title = song?.title?.takeIf { it.isNotBlank() },
            artist = song?.artist?.takeIf { it.isNotBlank() },
            lineText = song?.lines?.get(state.lineId)?.takeIf { it.isNotBlank() },
        )
    }
    PlaybackState.Idle,
    is PlaybackState.MainPausedForPreview,
    is PlaybackState.Error,
    -> null
}

private fun activeSong(
    trackId: Long,
    playing: Boolean,
    nowPlaying: NowPlayingMetadata?,
): ActivePlayback {
    val song = nowPlaying?.takeIf { it.trackId == trackId }
    return ActivePlayback(
        trackId = trackId,
        lineId = null,
        playing = playing,
        title = song?.title?.takeIf { it.isNotBlank() },
        artist = song?.artist?.takeIf { it.isNotBlank() },
        lineText = null,
    )
}
