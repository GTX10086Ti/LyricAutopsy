package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 05: leaving the foreground keeps only the reader's current line and
 * the full song, and only while the notification and session service exist.
 * The policy reads playback purpose and availability and nothing else.
 */
class BackgroundPlaybackPolicyTest {
    @Test
    fun fullSongContinuesWhenBackgroundIsAvailable() {
        assertEquals(
            BackgroundPlaybackDecision.CONTINUE,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.FullSong,
                backgroundAvailable = true,
            ),
        )
    }

    @Test
    fun currentLineContinuesWhenBackgroundIsAvailable() {
        assertEquals(
            BackgroundPlaybackDecision.CONTINUE,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.Line(PlaybackPurpose.CURRENT_LINE),
                backgroundAvailable = true,
            ),
        )
    }

    @Test
    fun practiceStopsWhenBackgroundIsAvailable() {
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.Line(PlaybackPurpose.PRACTICE),
                backgroundAvailable = true,
            ),
        )
    }

    @Test
    fun auditionStopsWhenBackgroundIsAvailable() {
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.Line(PlaybackPurpose.AUDITION),
                backgroundAvailable = true,
            ),
        )
    }

    @Test
    fun ordinaryLyricPreviewStopsWhenBackgroundIsAvailable() {
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.Line(PlaybackPurpose.LYRIC_PREVIEW),
                backgroundAvailable = true,
            ),
        )
    }

    @Test
    fun nothingContinuesWhenBackgroundIsUnavailable() {
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.FullSong,
                backgroundAvailable = false,
            ),
        )
        PlaybackPurpose.entries.forEach { purpose ->
            assertEquals(
                "purpose $purpose must stop without background support",
                BackgroundPlaybackDecision.STOP,
                BackgroundPlaybackPolicy.decide(
                    BackgroundPlaybackSubject.Line(purpose),
                    backgroundAvailable = false,
                ),
            )
        }
    }

    @Test
    fun backgroundAvailabilityRequiresBothTheNotificationAndTheService() {
        assertTrue(
            BackgroundPlaybackAvailability.canContinue(
                notificationsEnabled = true,
                serviceRunning = true,
            ),
        )
        assertFalse(
            BackgroundPlaybackAvailability.canContinue(
                notificationsEnabled = false,
                serviceRunning = true,
            ),
        )
        assertFalse(
            BackgroundPlaybackAvailability.canContinue(
                notificationsEnabled = true,
                serviceRunning = false,
            ),
        )
        assertFalse(
            BackgroundPlaybackAvailability.canContinue(
                notificationsEnabled = false,
                serviceRunning = false,
            ),
        )
    }
}
