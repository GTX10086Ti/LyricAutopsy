package com.lyricautopsy.app.playback

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.sin
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Media3 playback against a generated 3 s WAV. Assertions are tolerance
 * based (codec/mixer latency and emulator jitter make exact clip timing
 * unreliable); no audio is required because the coordinator is muted.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackCoordinatorInstrumentedTest {
    private lateinit var wavFile: File
    private lateinit var coordinator: DefaultPlaybackCoordinator

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        wavFile = File(context.cacheDir, "t05-preview-tone.wav")
        writeToneWav(wavFile, durationMs = 3_000)
        coordinator = DefaultPlaybackCoordinator(
            Media3PlaybackEngineFactory(context),
        )
        onMain {
            coordinator.setVolume(0f)
        }
    }

    @After
    fun tearDown() {
        onMain { coordinator.release() }
        wavFile.delete()
    }

    @Test
    fun previewClipUsesBothTheLineStartAndTheLineEnd() {
        val clipStart = 1_500L
        val clipEnd = 2_500L
        val startedAt = System.currentTimeMillis()
        onMain {
            coordinator.previewLine(TRACK, uri(), LINE_1, clipStart, clipEnd, loop = false)
        }
        assertTrue(coordinator.state.value is PlaybackState.Previewing)

        awaitState("preview ends") { coordinator.state.value !is PlaybackState.Previewing }
        val elapsed = System.currentTimeMillis() - startedAt

        // 1 s of audio between 1.5 s and 2.5 s. Ignoring the start would play
        // 2.5 s, so the wall-clock length is what proves the start boundary.
        assertTrue(
            "clip of ${clipEnd - clipStart}ms played for ${elapsed}ms; the start boundary was not applied",
            elapsed in 600L..2_000L,
        )
        // The end position is either clip-relative (≈1 s) or file-relative
        // (≈2.5 s); both stay well inside the file and near the line end.
        val endPosition = onMain { coordinator.lastPreviewEndPositionMs() }
        assertNotNull(endPosition)
        assertTrue(
            "clip ended at ${endPosition}ms, expected near ${clipEnd - clipStart}ms",
            endPosition!! in clipEnd - clipStart - 400L..clipEnd + 400L,
        )
        assertFalse(onMain { coordinator.isPreviewPlaying() })
        assertNull(onMain { coordinator.previewPositionMs() })
    }

    @Test
    fun slowedClippedPracticePlaysAtTheSelectedRateWithoutShiftingTheClip() {
        val clipStart = 1_500L
        val clipEnd = 2_500L // 1 s of source; at 0.5x it should take ~2 s
        val request = PreviewRequest(
            trackId = TRACK,
            lineId = LINE_1,
            uri = uri(),
            startMs = clipStart,
            endMs = clipEnd,
            loop = false,
            purpose = PlaybackPurpose.PRACTICE,
            speed = 0.5f,
            repeatCount = 1,
        )
        val startedAt = System.currentTimeMillis()
        onMain { coordinator.previewLine(request) }
        val previewing = coordinator.state.value as PlaybackState.Previewing
        assertEquals(0.5f, previewing.speed)
        assertEquals(1, previewing.totalPasses)

        awaitState("slowed clipped practice ends") {
            coordinator.state.value !is PlaybackState.Previewing
        }
        val elapsed = System.currentTimeMillis() - startedAt
        assertTrue(
            "1 s clip at 0.5x played for ${elapsed}ms; speed was not applied",
            elapsed in 1_400L..3_400L,
        )
        // The reported end stays in source time, not stretched by the rate.
        val endPosition = onMain { coordinator.lastPreviewEndPositionMs() }
        assertNotNull(endPosition)
        assertTrue(
            "clip ended at ${endPosition}ms; source range was shifted",
            endPosition!! in clipEnd - clipStart - 400L..clipEnd + 400L,
        )
        assertFalse(onMain { coordinator.isMainPlaying() })
    }

    @Test
    fun finitePracticeLoopReplaysTheClipForEveryPassThenStops() {
        val request = PreviewRequest(
            trackId = TRACK,
            lineId = LINE_1,
            uri = uri(),
            startMs = 0L,
            endMs = 600L,
            loop = true,
            purpose = PlaybackPurpose.PRACTICE,
            speed = 1f,
            repeatCount = 2,
        )
        onMain { coordinator.playTrack(TRACK, uri()) }
        awaitUntil("main player starts") { onMain { coordinator.mainPositionMs() } > 0L }
        onMain { coordinator.previewLine(request) }
        assertEquals(1, (coordinator.state.value as PlaybackState.Previewing).pass)

        awaitUntil("second pass starts") {
            (coordinator.state.value as? PlaybackState.Previewing)?.pass == 2
        }
        awaitState("finite practice loop ends") {
            coordinator.state.value !is PlaybackState.Previewing
        }
        assertFalse(onMain { coordinator.isPreviewPlaying() })
        assertFalse(onMain { coordinator.isMainPlaying() })
        assertTrue(coordinator.state.value is PlaybackState.MainPausedForPreview)
    }

    @Test
    fun naturalPreviewEndResumesTheFullSongFromTheSnapshot() {
        onMain { coordinator.playTrack(TRACK, uri()) }
        awaitUntil("main player starts") {
            onMain { coordinator.mainPositionMs() } > 0L
        }
        onMain { coordinator.previewLine(TRACK, uri(), LINE_1, 0L, 700L, loop = false) }
        val snapshotPosition = onMain { coordinator.mainPositionMs() }
        assertFalse(onMain { coordinator.isMainPlaying() })

        awaitUntil("preview ends and the full song resumes") {
            coordinator.state.value is PlaybackState.PlayingMain
        }

        assertTrue(onMain { coordinator.isMainPlaying() })
        val resumedAt = onMain { coordinator.mainPositionMs() }
        assertTrue(
            "resumed at ${resumedAt}ms instead of ${snapshotPosition}ms",
            resumedAt + 1_000L >= snapshotPosition,
        )
    }

    @Test
    fun loopedPreviewKeepsReturningToTheClipStart() {
        val clipStart = 2_400L
        val clipEnd = 2_900L
        onMain {
            coordinator.previewLine(TRACK, uri(), LINE_1, clipStart, clipEnd, loop = true)
        }
        assertTrue((coordinator.state.value as PlaybackState.Previewing).loop)

        var restarts = 0
        var lastPosition = -1L
        val deadline = System.currentTimeMillis() + 3_500L
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(120L)
            val position = onMain { coordinator.previewPositionMs() } ?: break
            if (lastPosition >= 0L && position + 100L < lastPosition) restarts += 1
            lastPosition = position
            assertTrue(
                "a looped preview must not end by itself",
                coordinator.state.value is PlaybackState.Previewing,
            )
        }

        assertTrue("expected at least one loop wrap, saw $restarts", restarts >= 1)
        assertTrue(onMain { coordinator.isPreviewPlaying() })
    }

    @Test
    fun consecutivePreviewsNeverResumeMainAndRestoreFirstPosition() {
        onMain {
            coordinator.playTrack(TRACK, uri())
        }
        awaitUntil("main player starts") {
            onMain { coordinator.mainPositionMs() } > 0L
        }

        onMain {
            coordinator.previewLine(TRACK, uri(), LINE_1, 0L, 600L, loop = false)
        }
        // The main player is paused, so its position is the recorded snapshot.
        val firstSnapshotPosition = onMain { coordinator.mainPositionMs() }
        assertTrue(coordinator.state.value is PlaybackState.Previewing)
        assertFalse(onMain { coordinator.isMainPlaying() })

        onMain {
            // Long enough that it cannot end on its own while the assertions
            // below sample the main player.
            coordinator.previewLine(TRACK, uri(), LINE_2, 600L, 2_400L, loop = false)
        }
        repeat(4) {
            Thread.sleep(100L)
            assertFalse(
                "the main player must stay paused across consecutive previews",
                onMain { coordinator.isMainPlaying() },
            )
        }

        onMain { coordinator.stopPreview() }
        val parked = coordinator.state.value as PlaybackState.MainPausedForPreview
        assertTrue(parked.wasPlaying)
        assertEquals(firstSnapshotPosition, parked.resumePositionMs)

        onMain { coordinator.restoreMainIfAppropriate() }
        awaitUntil("main resumes") { onMain { coordinator.isMainPlaying() } }
        val resumedAt = onMain { coordinator.mainPositionMs() }
        assertTrue(
            "resumed at ${resumedAt}ms instead of ${parked.resumePositionMs}ms",
            resumedAt + 1_000L >= parked.resumePositionMs,
        )
    }

    @Test
    fun releaseStopsThePreviewAndLeavesNoPlayingPlayer() {
        onMain {
            coordinator.previewLine(TRACK, uri(), LINE_1, 0L, 1_500L, loop = true)
        }
        assertTrue(coordinator.state.value is PlaybackState.Previewing)

        onMain { coordinator.release() }

        assertEquals(PlaybackState.Idle, coordinator.state.value)
        assertFalse(onMain { coordinator.isPreviewPlaying() })
        assertNull(onMain { coordinator.previewPositionMs() })
    }

    @Test
    fun releaseTwiceIsSafeAndPlayTrackStillWorksAfterwards() {
        onMain {
            coordinator.previewLine(TRACK, uri(), LINE_1, 0L, 1_500L, loop = true)
        }
        assertTrue(coordinator.state.value is PlaybackState.Previewing)

        onMain { coordinator.release() }
        onMain { coordinator.release() }

        assertEquals(PlaybackState.Idle, coordinator.state.value)
        assertFalse(onMain { coordinator.isPreviewPlaying() })

        // A released coordinator must be reusable, not permanently dead.
        onMain { coordinator.playTrack(TRACK, uri()) }
        awaitUntil("main player starts after release") {
            onMain { coordinator.isMainPlaying() }
        }
        assertTrue(coordinator.state.value is PlaybackState.PlayingMain)
    }

    @Test
    fun missingFileBecomesAnErrorStateWithoutThrowing() {
        onMain {
            coordinator.playTrack(TRACK, "file:///nonexistent/t05-missing.flac")
        }
        awaitState("main error") { coordinator.state.value is PlaybackState.Error }

        val error = coordinator.state.value as PlaybackState.Error
        assertEquals(PlaybackStage.MAIN, error.stage)
        assertTrue(error.message.isNotBlank())
    }

    private fun uri(): String = "file://${wavFile.absolutePath}"

    /** ExoPlayer may only be touched on its own thread (the main thread). */
    private fun <T> onMain(block: () -> T): T {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun awaitUntil(label: String, timeoutMs: Long = 8_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50L)
        }
        throw AssertionError("timed out waiting for $label; state=${coordinator.state.value}")
    }

    private fun awaitState(label: String, condition: () -> Boolean) = awaitUntil(label, condition = condition)

    private fun writeToneWav(file: File, durationMs: Int) {
        val sampleRate = 44_100
        val frameCount = sampleRate * durationMs / 1_000
        val bytesPerSample = 2
        val dataSize = frameCount * bytesPerSample
        DataOutputStream(BufferedOutputStream(FileOutputStream(file))).use { out ->
            out.writeBytes("RIFF")
            out.writeIntLe(36 + dataSize)
            out.writeBytes("WAVE")
            out.writeBytes("fmt ")
            out.writeIntLe(16)
            out.writeShortLe(1) // PCM
            out.writeShortLe(1) // mono
            out.writeIntLe(sampleRate)
            out.writeIntLe(sampleRate * bytesPerSample)
            out.writeShortLe(bytesPerSample)
            out.writeShortLe(16)
            out.writeBytes("data")
            out.writeIntLe(dataSize)
            val amplitude = 8_000.0
            for (frame in 0 until frameCount) {
                val sample = (sin(2 * PI * 220.0 * frame / sampleRate) * amplitude).toInt()
                out.writeShortLe(sample)
            }
        }
    }

    private fun DataOutputStream.writeIntLe(value: Int) {
        writeByte(value and 0xFF)
        writeByte((value shr 8) and 0xFF)
        writeByte((value shr 16) and 0xFF)
        writeByte((value shr 24) and 0xFF)
    }

    private fun DataOutputStream.writeShortLe(value: Int) {
        writeByte(value and 0xFF)
        writeByte((value shr 8) and 0xFF)
    }

    private companion object {
        const val TRACK = 7L
        const val LINE_1 = 101L
        const val LINE_2 = 102L
    }
}
