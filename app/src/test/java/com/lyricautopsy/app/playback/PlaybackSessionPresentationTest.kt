package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 04: pure media-session content mapping, locked without Android. The
 * notification names the song and the current line only for audible playback.
 */
class PlaybackSessionPresentationTest {
    private val metadata = NowPlayingMetadata(
        trackId = TRACK,
        title = "夜曲",
        artist = "歌手",
        lines = mapOf(LINE_1 to "第一行歌词", LINE_2 to "   "),
    )

    @Test
    fun playingSongShowsTheSongTitleAndArtist() {
        val presentation = playbackSessionPresentation(
            PlaybackState.PlayingMain(TRACK, 1_000L),
            metadata,
        )

        assertTrue(presentation.active)
        assertTrue(presentation.playing)
        assertEquals("夜曲", presentation.title)
        assertEquals("歌手", presentation.artist)
        assertNull(presentation.lineText)
    }

    @Test
    fun pausedSongStaysActiveWithoutPlaying() {
        val presentation = playbackSessionPresentation(
            PlaybackState.MainPaused(TRACK, 1_000L),
            metadata,
        )

        assertTrue(presentation.active)
        assertFalse(presentation.playing)
        assertEquals("夜曲", presentation.title)
    }

    @Test
    fun songTitleIsTakenOnlyForTheSameTrack() {
        val presentation = playbackSessionPresentation(
            PlaybackState.PlayingMain(OTHER_TRACK, 0L),
            metadata,
        )

        assertTrue(presentation.active)
        assertNull(presentation.title)
        assertNull(presentation.artist)
    }

    @Test
    fun playingLineShowsTheSongAndTheCurrentLine() {
        val presentation = playbackSessionPresentation(
            PlaybackState.Previewing(
                lineId = LINE_1,
                loop = false,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = PlaybackPurpose.CURRENT_LINE,
            ),
            metadata,
        )

        assertTrue(presentation.active)
        assertTrue(presentation.playing)
        assertEquals("夜曲", presentation.title)
        assertEquals("歌手", presentation.artist)
        assertEquals("第一行歌词", presentation.lineText)
        assertEquals("line-$LINE_1", presentation.mediaId)
    }

    @Test
    fun pausedLineStaysActiveAndKeepsItsLineText() {
        val presentation = playbackSessionPresentation(
            PlaybackState.Previewing(
                lineId = LINE_1,
                loop = true,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = PlaybackPurpose.CURRENT_LINE,
                paused = true,
            ),
            metadata,
        )

        assertTrue(presentation.active)
        assertFalse(presentation.playing)
        assertEquals("第一行歌词", presentation.lineText)
    }

    @Test
    fun waitingGapBelongsToThePlayingRequest() {
        val presentation = playbackSessionPresentation(
            PlaybackState.Previewing(
                lineId = LINE_1,
                loop = true,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = PlaybackPurpose.CURRENT_LINE,
                waiting = true,
            ),
            metadata,
        )

        assertTrue(presentation.active)
        assertTrue(presentation.playing)
    }

    @Test
    fun blankLineTextIsNotShown() {
        val presentation = playbackSessionPresentation(
            PlaybackState.Previewing(
                lineId = LINE_2,
                loop = false,
                startMs = 3_000L,
                endMs = 5_000L,
            ),
            metadata,
        )

        assertNull(presentation.lineText)
        assertEquals("line-$LINE_2", presentation.mediaId)
    }

    @Test
    fun previewWithoutSubmittedMetadataStillFollowsTheLine() {
        val presentation = playbackSessionPresentation(
            PlaybackState.Previewing(
                lineId = LINE_1,
                loop = false,
                startMs = 1_000L,
                endMs = 3_000L,
            ),
            nowPlaying = null,
        )

        assertTrue(presentation.active)
        assertTrue(presentation.playing)
        assertNull(presentation.title)
        assertNull(presentation.lineText)
        assertEquals("line-$LINE_1", presentation.mediaId)
    }

    @Test
    fun parkedIdleAndErrorStatesExposeNoItem() {
        val states = listOf(
            PlaybackState.Idle,
            PlaybackState.MainPausedForPreview(TRACK, 1_000L, wasPlaying = true),
            PlaybackState.Error(PlaybackStage.MAIN, "failed"),
            PlaybackState.Error(PlaybackStage.PREVIEW, "failed"),
        )

        states.forEach { state ->
            val presentation = playbackSessionPresentation(state, metadata)
            assertEquals("$state must stay inactive", PlaybackSessionPresentation.INACTIVE, presentation)
            assertFalse(presentation.active)
            assertFalse(presentation.playing)
        }
    }

    @Test
    fun playingSongEntryPointNamesTheSongWithoutALine() {
        val entryPoint = playbackSessionEntryPoint(
            PlaybackState.PlayingMain(TRACK, 1_000L),
            metadata,
        )

        assertEquals(PlaybackSessionEntryPoint(trackId = TRACK, lineId = null), entryPoint)
    }

    @Test
    fun pausedSongEntryPointStillNamesTheSong() {
        val entryPoint = playbackSessionEntryPoint(
            PlaybackState.MainPaused(TRACK, 1_000L),
            metadata,
        )

        assertEquals(PlaybackSessionEntryPoint(trackId = TRACK), entryPoint)
    }

    @Test
    fun playingLineEntryPointNamesTheSongAndTheCurrentLine() {
        val entryPoint = playbackSessionEntryPoint(
            PlaybackState.Previewing(
                lineId = LINE_1,
                loop = true,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = PlaybackPurpose.CURRENT_LINE,
            ),
            metadata,
        )

        assertEquals(PlaybackSessionEntryPoint(trackId = TRACK, lineId = LINE_1), entryPoint)
    }

    @Test
    fun pausedLineEntryPointStillNamesTheSongAndLine() {
        val entryPoint = playbackSessionEntryPoint(
            PlaybackState.Previewing(
                lineId = LINE_1,
                loop = false,
                startMs = 1_000L,
                endMs = 3_000L,
                purpose = PlaybackPurpose.CURRENT_LINE,
                paused = true,
            ),
            metadata,
        )

        assertEquals(PlaybackSessionEntryPoint(trackId = TRACK, lineId = LINE_1), entryPoint)
    }

    @Test
    fun lineEntryPointWithoutSongMetadataNamesNothing() {
        val entryPoint = playbackSessionEntryPoint(
            PlaybackState.Previewing(
                lineId = LINE_1,
                loop = false,
                startMs = 1_000L,
                endMs = 3_000L,
            ),
            nowPlaying = null,
        )

        assertNull(entryPoint)
    }

    @Test
    fun parkedIdleAndErrorStatesNameNoEntryPoint() {
        val states = listOf(
            PlaybackState.Idle,
            PlaybackState.MainPausedForPreview(TRACK, 1_000L, wasPlaying = true),
            PlaybackState.Error(PlaybackStage.MAIN, "failed"),
            PlaybackState.Error(PlaybackStage.PREVIEW, "failed"),
        )

        states.forEach { state ->
            assertNull("$state must name no entry point", playbackSessionEntryPoint(state, metadata))
        }
    }

    private companion object {
        const val TRACK = 7L
        const val OTHER_TRACK = 8L
        const val LINE_1 = 101L
        const val LINE_2 = 102L
    }
}
