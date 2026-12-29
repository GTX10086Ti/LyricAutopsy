package com.lyricautopsy.app.playback

/** One user request to hear a single lyric line. */
data class PreviewRequest(
    val trackId: Long,
    val lineId: Long,
    val uri: String,
    val startMs: Long,
    val endMs: Long,
    val loop: Boolean,
    val purpose: PlaybackPurpose = PlaybackPurpose.LYRIC_PREVIEW,
    /** Playback rate multiplier. Source clip times are always unscaled. */
    val speed: Float = 1f,
    /** Planned passes for a loop: 1/3/5, or 0 for unlimited. */
    val repeatCount: Int = 0,
    /** Gap preference: 0, 1000, 2000, or -1 for one wall-clock pass duration. */
    val gapMs: Long = 0L,
) {
    /** Number of passes the player will make; 0 means unlimited. */
    val totalPasses: Int get() = if (loop) repeatCount else 1
}


/** Why a clipped player owns audio; completion policy depends on this intent. */
enum class PlaybackPurpose {
    /** Existing one-shot lyric preview, which may resume an interrupted song. */
    LYRIC_PREVIEW,

    /** User-controlled practice, which always leaves the song parked on end. */
    PRACTICE,

    /**
     * Automatic audition of the boundary just edited. It is a practice request,
     * so a natural end parks the song instead of resuming an ordinary preview.
     */
    AUDITION,

    /**
     * Ticket 02: the reader's original line and single-line loop. It owns the
     * audio like practice and never resumes the song by itself, but it is
     * distinguishable from intensive-listening work by purpose alone.
     */
    CURRENT_LINE;

    /**
     * Tickets 02/11: loops whose passes the policy counts pass by pass instead
     * of letting the engine repeat the clip. Only practice and the reader's
     * current line use this plan; background continuation is a separate
     * decision owned by [BackgroundPlaybackPolicy].
     */
    fun usesManagedPasses(): Boolean =
        this == PRACTICE || this == CURRENT_LINE
}

/** Live main-player facts read by [PreviewPolicy] at decision time. */
data class MainPlaybackInfo(
    val trackId: Long,
    val positionMs: Long,
    val isPlaying: Boolean,
)

/**
 * What the main player was doing before the first preview of a session. It is
 * kept until the user explicitly resumes or plays the full song, so consecutive
 * previews never lose the original resume position.
 */
data class MainSnapshot(
    val trackId: Long,
    val positionMs: Long,
    val wasPlaying: Boolean,
)

/** Which player produced a failure; never implied by a generic "error". */
enum class PlaybackStage {
    MAIN,
    PREVIEW,
}

/**
 * Ticket 18: why the playback layer interrupted something else.
 *
 * [USER_PLAYBACK] means the learner started, resumed or changed the song or a
 * line through the app, the notification or the headphones; a foreground
 * headword recording must be silent before that audio starts.
 *
 * [PRONUNCIATION_HANDOFF] means a ready headword recording took the audio, so
 * screen-owned interruptions (a pending boundary audition) must be dropped.
 */
enum class PlaybackInterruption {
    USER_PLAYBACK,
    PRONUNCIATION_HANDOFF,
}

/**
 * Playback state exposed to the UI. It is a description of the player, never a
 * learning-data store: entering [Error] must not clear line selection,
 * language or any other learning state.
 */
sealed interface PlaybackState {
    data object Idle : PlaybackState

    data class PlayingMain(
        val trackId: Long,
        val positionMs: Long,
    ) : PlaybackState

    /** The user paused the full song themselves. */
    data class MainPaused(
        val trackId: Long,
        val positionMs: Long,
    ) : PlaybackState

    data class Previewing(
        val lineId: Long,
        val loop: Boolean,
        val startMs: Long,
        val endMs: Long,
        val purpose: PlaybackPurpose = PlaybackPurpose.LYRIC_PREVIEW,
        val speed: Float = 1f,
        val repeatCount: Int = 0,
        /** One-based index of the pass currently playing. */
        val pass: Int = 1,
        /** Total planned passes; 0 is shown as infinity. */
        val totalPasses: Int = 1,
        /** True while the learner has the floor between two passes. */
        val waiting: Boolean = false,
        /** Resolved wall-clock wait for the current gap, zero when playing. */
        val gapWaitMs: Long = 0L,
        /** Policy token used to reject a stale gap callback. */
        val gapToken: Long = 0L,
        /** The requested gap setting carried through a running loop. */
        val gapMs: Long = 0L,
        /** Ticket 02: the user paused the line; the pass is not over. */
        val paused: Boolean = false,
    ) : PlaybackState

    /**
     * A preview is over and the main player is parked at its snapshot position.
     * [wasPlaying] records whether the full song was playing before the first
     * preview, i.e. whether an explicit resume is meaningful.
     */
    data class MainPausedForPreview(
        val trackId: Long,
        val resumePositionMs: Long,
        val wasPlaying: Boolean,
    ) : PlaybackState

    data class Error(
        val stage: PlaybackStage,
        val message: String,
    ) : PlaybackState
}
