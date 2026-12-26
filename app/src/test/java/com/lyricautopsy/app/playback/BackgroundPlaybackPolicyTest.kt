package com.lyricautopsy.app.playback

import android.app.NotificationManager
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

    // ---- Ticket 08: the same decision for commands arriving off screen ----

    private val activeStates = listOf(
        PlaybackState.PlayingMain(7L, 2_000L),
        PlaybackState.MainPaused(7L, 2_000L),
        PlaybackState.Previewing(101L, true, 1_000L, 3_000L, purpose = PlaybackPurpose.CURRENT_LINE),
        PlaybackState.Previewing(101L, true, 1_000L, 3_000L, purpose = PlaybackPurpose.CURRENT_LINE, paused = true),
    )

    @Test
    fun parkedStateAfterUnavailableFallbackIsStoppedForLaterCommands() {
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(PlaybackState.MainPaused(7L, 2_000L), backgroundAvailable = false),
        )
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(
                PlaybackState.Previewing(101L, true, 1_000L, 3_000L, purpose = PlaybackPurpose.CURRENT_LINE),
                backgroundAvailable = false,
            ),
        )
        assertEquals(
            BackgroundPlaybackDecision.CONTINUE,
            BackgroundPlaybackPolicy.decide(PlaybackState.MainPaused(7L, 2_000L), backgroundAvailable = true),
        )
        assertEquals(
            BackgroundPlaybackDecision.CONTINUE,
            BackgroundPlaybackPolicy.decide(
                PlaybackState.Previewing(101L, true, 1_000L, 3_000L, purpose = PlaybackPurpose.CURRENT_LINE),
                backgroundAvailable = true,
            ),
        )
    }

    @Test
    fun offScreenControlsAreWithdrawnWhenBackgroundIsUnavailable() {
        activeStates.forEach { state ->
            assertFalse(
                "$state must not offer off-screen controls when unavailable",
                BackgroundPlaybackPolicy.mayControlOffScreen(
                    state = state,
                    offScreen = true,
                    backgroundAvailable = false,
                ),
            )
            assertTrue(
                "$state may be resumed explicitly after returning to the foreground",
                BackgroundPlaybackPolicy.mayControlOffScreen(
                    state = state,
                    offScreen = false,
                    backgroundAvailable = false,
                ),
            )
        }
    }

    @Test
    fun offScreenControlsFollowPurposeAndAvailabilityWhenBackgroundIsAvailable() {
        activeStates.forEach { state ->
            assertTrue(
                "$state must keep its off-screen controls when available",
                BackgroundPlaybackPolicy.mayControlOffScreen(
                    state = state,
                    offScreen = true,
                    backgroundAvailable = true,
                ),
            )
        }
        listOf(PlaybackPurpose.LYRIC_PREVIEW, PlaybackPurpose.PRACTICE, PlaybackPurpose.AUDITION)
            .forEach { purpose ->
                assertFalse(
                    "on-screen-only $purpose must not offer off-screen controls",
                    BackgroundPlaybackPolicy.mayControlOffScreen(
                        state = PlaybackState.Previewing(101L, false, 1_000L, 3_000L, purpose = purpose),
                        offScreen = true,
                        backgroundAvailable = true,
                    ),
                )
            }
        listOf(
            PlaybackState.Idle,
            PlaybackState.MainPausedForPreview(7L, 2_000L, wasPlaying = false),
            PlaybackState.Error(PlaybackStage.MAIN, "failed"),
        ).forEach { state ->
            assertFalse(
                "$state must offer no off-screen controls",
                BackgroundPlaybackPolicy.mayControlOffScreen(
                    state = state,
                    offScreen = true,
                    backgroundAvailable = true,
                ),
            )
        }
    }

    // ---- Ticket 09: the playback notification channel ---------------------

    @Test
    fun playbackChannelIdMatchesTheMedia3NotificationProvider() {
        assertEquals("default_channel_id", BackgroundPlaybackAvailability.PLAYBACK_CHANNEL_ID)
    }

    @Test
    fun blockedPlaybackChannelStopsSongAndCurrentLineIncludingLaterResume() {
        val channelState = BackgroundPlaybackAvailability.playbackChannelStateOf(
            mapOf(BackgroundPlaybackAvailability.PLAYBACK_CHANNEL_ID to NotificationManager.IMPORTANCE_NONE),
        )
        assertEquals(PlaybackNotificationChannelState.BLOCKED, channelState)
        assertFalse(
            BackgroundPlaybackAvailability.canContinue(
                notificationsEnabled = true,
                serviceRunning = true,
                channelState = channelState,
            ),
        )
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.FullSong,
                backgroundAvailable = false,
            ),
        )
        assertEquals(
            BackgroundPlaybackDecision.STOP,
            BackgroundPlaybackPolicy.decide(
                BackgroundPlaybackSubject.Line(PlaybackPurpose.CURRENT_LINE),
                backgroundAvailable = false,
            ),
        )
        activeStates.forEach { state ->
            assertFalse(
                "no off-screen control for $state with a blocked playback channel",
                BackgroundPlaybackPolicy.mayControlOffScreen(
                    state = state,
                    offScreen = true,
                    backgroundAvailable = false,
                ),
            )
        }
    }

    @Test
    fun uncreatedPlaybackChannelIsDistinctFromDisabledAndDoesNotBlockBackground() {
        assertEquals(
            PlaybackNotificationChannelState.NOT_YET_CREATED,
            BackgroundPlaybackAvailability.playbackChannelStateOf(emptyMap()),
        )
        assertTrue(
            "a channel awaiting first creation can still be created by Media3",
            BackgroundPlaybackAvailability.canContinue(
                notificationsEnabled = true,
                serviceRunning = true,
                channelState = PlaybackNotificationChannelState.NOT_YET_CREATED,
            ),
        )
    }

    @Test
    fun enabledPlaybackChannelKeepsBackgroundAvailable() {
        listOf(NotificationManager.IMPORTANCE_DEFAULT, NotificationManager.IMPORTANCE_LOW).forEach { importance ->
            val channelState = BackgroundPlaybackAvailability.playbackChannelStateOf(
                mapOf(BackgroundPlaybackAvailability.PLAYBACK_CHANNEL_ID to importance),
            )
            assertEquals(PlaybackNotificationChannelState.ENABLED, channelState)
            assertTrue(
                BackgroundPlaybackAvailability.canContinue(
                    notificationsEnabled = true,
                    serviceRunning = true,
                    channelState = channelState,
                ),
            )
        }
    }

    @Test
    fun blockedUnrelatedChannelHasNoEffect() {
        val enabledPlayback = BackgroundPlaybackAvailability.playbackChannelStateOf(
            mapOf(
                "other_channel" to NotificationManager.IMPORTANCE_NONE,
                BackgroundPlaybackAvailability.PLAYBACK_CHANNEL_ID to NotificationManager.IMPORTANCE_LOW,
            ),
        )
        assertEquals(PlaybackNotificationChannelState.ENABLED, enabledPlayback)
        assertTrue(
            BackgroundPlaybackAvailability.canContinue(
                notificationsEnabled = true,
                serviceRunning = true,
                channelState = enabledPlayback,
            ),
        )
        val uncreatedPlayback = BackgroundPlaybackAvailability.playbackChannelStateOf(
            mapOf("other_channel" to NotificationManager.IMPORTANCE_NONE),
        )
        assertEquals(PlaybackNotificationChannelState.NOT_YET_CREATED, uncreatedPlayback)
        assertTrue(
            BackgroundPlaybackAvailability.canContinue(
                notificationsEnabled = true,
                serviceRunning = true,
                channelState = uncreatedPlayback,
            ),
        )
    }

    @Test
    fun channelCheckKeepsAppWideAndServiceChecks() {
        listOf(
            PlaybackNotificationChannelState.ENABLED,
            PlaybackNotificationChannelState.NOT_YET_CREATED,
            PlaybackNotificationChannelState.BLOCKED,
        ).forEach { channelState ->
            assertFalse(
                "$channelState still requires app notifications",
                BackgroundPlaybackAvailability.canContinue(
                    notificationsEnabled = false,
                    serviceRunning = true,
                    channelState = channelState,
                ),
            )
            assertFalse(
                "$channelState still requires the running service",
                BackgroundPlaybackAvailability.canContinue(
                    notificationsEnabled = true,
                    serviceRunning = false,
                    channelState = channelState,
                ),
            )
        }
    }
}
