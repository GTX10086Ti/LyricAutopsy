package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Tickets 04/06/12: pure media-session content and tap-destination mapping,
 * locked together without Android. The notification names the song and the
 * current line only for audible playback, and a tap carries that same song
 * and line. Both outputs come from one resolved identity.
 */
class PlaybackSessionPresentationTest {
    private val metadata = NowPlayingMetadata(
        trackId = TRACK,
        title = "夜曲",
        artist = "歌手",
        lines = mapOf(
            LINE_1 to "第一行歌词",
            LINE_2 to "   ",
            LINE_3 to "第三行歌词",
        ),
    )

    @Test
    fun playingSongShowsTheSongAndOpensThatSong() {
        assertSession(
            PlaybackState.PlayingMain(TRACK, 1_000L),
            metadata,
            PlaybackSessionPresentation(
                active = true,
                playing = true,
                title = "夜曲",
                artist = "歌手",
                lineText = null,
                mediaId = "track-$TRACK",
            ),
            PlaybackSessionEntryPoint(trackId = TRACK),
        )
    }

    @Test
    fun pausedSongStaysActiveWithoutPlayingAndStillOpensThatSong() {
        assertSession(
            PlaybackState.MainPaused(TRACK, 1_000L),
            metadata,
            PlaybackSessionPresentation(
                active = true,
                playing = false,
                title = "夜曲",
                artist = "歌手",
                lineText = null,
                mediaId = "track-$TRACK",
            ),
            PlaybackSessionEntryPoint(trackId = TRACK),
        )
    }

    @Test
    fun songTitleIsTakenOnlyForTheSameTrackAndOpensThePlayingSong() {
        assertSession(
            PlaybackState.PlayingMain(OTHER_TRACK, 0L),
            metadata,
            PlaybackSessionPresentation(
                active = true,
                playing = true,
                title = null,
                artist = null,
                lineText = null,
                mediaId = "track-$OTHER_TRACK",
            ),
            PlaybackSessionEntryPoint(trackId = OTHER_TRACK),
        )
    }

    @Test
    fun playingSongWithoutMetadataStillOpensThePlayingSong() {
        assertSession(
            PlaybackState.MainPaused(OTHER_TRACK, 2_000L),
            nowPlaying = null,
            PlaybackSessionPresentation(
                active = true,
                playing = false,
                title = null,
                artist = null,
                lineText = null,
                mediaId = "track-$OTHER_TRACK",
            ),
            PlaybackSessionEntryPoint(trackId = OTHER_TRACK),
        )
    }

    @Test
    fun playingLineShowsTheSongAndLineAndOpensThatLine() {
        assertSession(
            linePreview(LINE_1),
            metadata,
            PlaybackSessionPresentation(
                active = true,
                playing = true,
                title = "夜曲",
                artist = "歌手",
                lineText = "第一行歌词",
                mediaId = "line-$LINE_1",
            ),
            PlaybackSessionEntryPoint(trackId = TRACK, lineId = LINE_1),
        )
    }

    @Test
    fun pausedLineStaysActiveAndKeepsItsTextAndDestination() {
        assertSession(
            linePreview(LINE_1, loop = true, paused = true),
            metadata,
            PlaybackSessionPresentation(
                active = true,
                playing = false,
                title = "夜曲",
                artist = "歌手",
                lineText = "第一行歌词",
                mediaId = "line-$LINE_1",
            ),
            PlaybackSessionEntryPoint(trackId = TRACK, lineId = LINE_1),
        )
    }

    @Test
    fun waitingGapBelongsToThePlayingRequestAndItsDestination() {
        assertSession(
            linePreview(LINE_1, loop = true, waiting = true),
            metadata,
            PlaybackSessionPresentation(
                active = true,
                playing = true,
                title = "夜曲",
                artist = "歌手",
                lineText = "第一行歌词",
                mediaId = "line-$LINE_1",
            ),
            PlaybackSessionEntryPoint(trackId = TRACK, lineId = LINE_1),
        )
    }

    @Test
    fun blankLineTextIsNotShownButTheLineStaysTheDestination() {
        assertSession(
            linePreview(LINE_2),
            metadata,
            PlaybackSessionPresentation(
                active = true,
                playing = true,
                title = "夜曲",
                artist = "歌手",
                lineText = null,
                mediaId = "line-$LINE_2",
            ),
            PlaybackSessionEntryPoint(trackId = TRACK, lineId = LINE_2),
        )
    }

    @Test
    fun lineChangeUpdatesDisplayedTextAndTargetLineTogether() {
        val first = playbackSessionSnapshot(linePreview(LINE_1), metadata)
        val next = playbackSessionSnapshot(linePreview(LINE_3, loop = true), metadata)

        assertEquals("第一行歌词", first.presentation.lineText)
        assertEquals(PlaybackSessionEntryPoint(TRACK, LINE_1), first.entryPoint)
        assertEquals("第三行歌词", next.presentation.lineText)
        assertEquals(PlaybackSessionEntryPoint(TRACK, LINE_3), next.entryPoint)
        assertEquals("line-$LINE_3", next.presentation.mediaId)
    }

    @Test
    fun previewWithoutSubmittedMetadataStillFollowsTheLineButNamesNoSong() {
        assertSession(
            linePreview(LINE_1),
            nowPlaying = null,
            PlaybackSessionPresentation(
                active = true,
                playing = true,
                title = null,
                artist = null,
                lineText = null,
                mediaId = "line-$LINE_1",
            ),
            entryPoint = null,
        )
    }

    @Test
    fun previewWithoutAValidSongIdentityNamesNoDestination() {
        assertSession(
            linePreview(LINE_1),
            NowPlayingMetadata(trackId = 0L, title = "夜曲", lines = mapOf(LINE_1 to "第一行歌词")),
            PlaybackSessionPresentation(
                active = true,
                playing = true,
                title = null,
                artist = null,
                lineText = null,
                mediaId = "line-$LINE_1",
            ),
            entryPoint = null,
        )
    }

    @Test
    fun parkedIdleAndErrorStatesExposeNoItemOrDestination() {
        val states = listOf(
            PlaybackState.Idle,
            PlaybackState.MainPausedForPreview(TRACK, 1_000L, wasPlaying = true),
            PlaybackState.Error(PlaybackStage.MAIN, "failed"),
            PlaybackState.Error(PlaybackStage.PREVIEW, "failed"),
        )

        states.forEach { state ->
            assertSession(
                state,
                metadata,
                PlaybackSessionPresentation.INACTIVE,
                entryPoint = null,
            )
        }
    }

    private fun assertSession(
        state: PlaybackState,
        nowPlaying: NowPlayingMetadata?,
        presentation: PlaybackSessionPresentation,
        entryPoint: PlaybackSessionEntryPoint?,
    ) {
        val snapshot = playbackSessionSnapshot(state, nowPlaying)
        assertEquals(presentation, snapshot.presentation)
        assertEquals(entryPoint, snapshot.entryPoint)
        assertEquals(presentation, playbackSessionPresentation(state, nowPlaying))
        assertEquals(entryPoint, playbackSessionEntryPoint(state, nowPlaying))
    }

    private fun linePreview(
        lineId: Long,
        loop: Boolean = false,
        purpose: PlaybackPurpose = PlaybackPurpose.CURRENT_LINE,
        waiting: Boolean = false,
        paused: Boolean = false,
    ) = PlaybackState.Previewing(
        lineId = lineId,
        loop = loop,
        startMs = 1_000L,
        endMs = 3_000L,
        purpose = purpose,
        waiting = waiting,
        paused = paused,
    )

    private companion object {
        const val TRACK = 7L
        const val OTHER_TRACK = 8L
        const val LINE_1 = 101L
        const val LINE_2 = 102L
        const val LINE_3 = 103L
    }
}
