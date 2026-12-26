package com.lyricautopsy.app.playback

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.library.isPracticeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 03: pure background line queue and previous/next navigation, without
 * Android or a player. Locks queue contents, playable filtering, adjacency,
 * boundary behaviour, skipping and loop carry-over.
 */
class BackgroundLineQueueTest {
    @Test
    fun `queue holds song uri and line identity with start and end in line order`() {
        val queue = buildBackgroundLineQueue(
            trackId = TRACK,
            uri = URI,
            lines = listOf(
                line(11L, 1_000L, 3_000L),
                line(12L, 3_000L, 5_500L),
                line(13L, 5_500L, 8_000L),
            ),
            recordingDurationMs = 8_000L,
            versionUuid = "v1",
            recordingRevision = 2,
        )

        assertEquals(TRACK, queue.trackId)
        assertEquals(URI, queue.uri)
        assertEquals("v1", queue.versionUuid)
        assertEquals(2, queue.recordingRevision)
        assertEquals(
            listOf(
                BackgroundLine(11L, 1_000L, 3_000L),
                BackgroundLine(12L, 3_000L, 5_500L),
                BackgroundLine(13L, 5_500L, 8_000L),
            ),
            queue.lines,
        )
    }

    @Test
    fun `unplayable lines are skipped by the builder`() {
        val lines = listOf(
            line(1L, 0L, 1_000L),
            // Invalid timing.
            line(2L, 1_000L, 2_000L, valid = false),
            // Empty range.
            line(3L, 2_000L, 2_000L),
            // Reversed range.
            line(4L, 2_000L, 1_500L),
            // 40 ms is previewable by the reader, even though practice needs 50 ms.
            line(5L, 2_000L, 2_040L),
            // Exactly 50 ms is usable.
            line(6L, 4_000L, 4_050L),
            // Beyond the known 6 000 ms recording.
            line(7L, 4_500L, 6_001L),
            // Ends exactly at the known recording.
            line(8L, 4_500L, 6_000L),
        )

        val queue = buildBackgroundLineQueue(
            trackId = TRACK,
            uri = URI,
            lines = lines,
            recordingDurationMs = 6_000L,
        )

        assertEquals(
            listOf(
                BackgroundLine(1L, 0L, 1_000L),
                BackgroundLine(5L, 2_000L, 2_040L),
                BackgroundLine(6L, 4_000L, 4_050L),
                BackgroundLine(8L, 4_500L, 6_000L),
            ),
            queue.lines,
        )
    }

    @Test
    fun `unknown or non-positive duration does not invent a boundary`() {
        val line = line(7L, 4_500L, 12_000L)
        val shortLine = line(8L, 2_000L, 2_040L)

        assertTrue(isBackgroundPlayableLine(line, null))
        assertTrue(isBackgroundPlayableLine(line, 0L))
        assertTrue(isBackgroundPlayableLine(line, -1L))
        assertTrue(isBackgroundPlayableLine(shortLine, null))
        assertEquals(
            listOf(BackgroundLine(7L, 4_500L, 12_000L), BackgroundLine(8L, 2_000L, 2_040L)),
            buildBackgroundLineQueue(TRACK, URI, listOf(line, shortLine), null).lines,
        )
    }

    @Test
    fun `invalid timing, empty, reversed or out-of-recording range is never playable`() {
        assertFalse(isBackgroundPlayableLine(line(1L, 0L, 1_000L, valid = false), 10_000L))
        assertFalse(isBackgroundPlayableLine(line(2L, 1_000L, 1_000L), 10_000L))
        assertFalse(isBackgroundPlayableLine(line(3L, 1_000L, 999L), 10_000L))
        assertFalse(isBackgroundPlayableLine(line(4L, 1_000L, 10_001L), 10_000L))
        assertTrue(isBackgroundPlayableLine(line(5L, 1_000L, 1_001L), 10_000L))
        assertTrue(isBackgroundPlayableLine(line(6L, 1_000L, 1_040L), 10_000L))
        assertTrue(isBackgroundPlayableLine(line(7L, 1_000L, 1_050L), 10_000L))
    }

    @Test
    fun `a valid 40 ms line between playable neighbours is reachable from either side`() {
        val queue = buildBackgroundLineQueue(
            trackId = TRACK,
            uri = URI,
            lines = listOf(
                line(1L, 0L, 1_000L),
                line(2L, 1_000L, 1_040L),
                line(3L, 2_000L, 3_000L),
            ),
            recordingDurationMs = 3_000L,
        )
        assertEquals(
            listOf(
                BackgroundLine(1L, 0L, 1_000L),
                BackgroundLine(2L, 1_000L, 1_040L),
                BackgroundLine(3L, 2_000L, 3_000L),
            ),
            queue.lines,
        )
        val policy = BackgroundLineQueuePolicy().also { it.submit(queue) }

        assertRequest(policy.navigate(plan(1L), BackgroundLineDirection.NEXT), 2L, 1_000L, 1_040L)
        assertRequest(policy.navigate(plan(3L), BackgroundLineDirection.PREVIOUS), 2L, 1_000L, 1_040L)
        assertRequest(policy.navigate(plan(2L), BackgroundLineDirection.PREVIOUS), 1L, 0L, 1_000L)
        assertRequest(policy.navigate(plan(2L), BackgroundLineDirection.NEXT), 3L, 2_000L, 3_000L)
    }

    @Test
    fun `the practice 50 ms minimum stays confined to practice editing`() {
        val short = line(9L, 1_000L, 1_040L)

        assertTrue(isBackgroundPlayableLine(short, 6_000L))
        assertFalse("practice editing still requires 50 ms", isPracticeRange(short))
        assertTrue(isPracticeRange(line(10L, 1_000L, 1_050L)))
    }

    @Test
    fun `next and previous move to the adjacent playable line`() {
        val policy = policyWith(11L, 12L, 13L)

        assertRequest(policy.navigate(plan(11L), BackgroundLineDirection.NEXT), 12L, 3_000L, 5_000L)
        assertRequest(policy.navigate(plan(12L), BackgroundLineDirection.NEXT), 13L, 5_000L, 7_000L)
        assertRequest(policy.navigate(plan(12L), BackgroundLineDirection.PREVIOUS), 11L, 1_000L, 3_000L)
        assertRequest(policy.navigate(plan(13L), BackgroundLineDirection.PREVIOUS), 12L, 3_000L, 5_000L)
    }

    @Test
    fun `unplayable lines are skipped by navigation`() {
        // Lines 2 and 3 cannot be played, so stepping from 1 reaches 4.
        val queue = buildBackgroundLineQueue(
            trackId = TRACK,
            uri = URI,
            lines = listOf(
                line(1L, 0L, 1_000L),
                line(2L, 1_000L, 2_000L, valid = false),
                line(3L, 2_000L, 7_001L),
                line(4L, 3_000L, 5_000L),
                line(5L, 5_000L, 7_000L),
            ),
            recordingDurationMs = 7_000L,
        )
        val policy = BackgroundLineQueuePolicy().also { it.submit(queue) }

        assertRequest(policy.navigate(plan(1L), BackgroundLineDirection.NEXT), 4L, 3_000L, 5_000L)
        assertRequest(policy.navigate(plan(5L), BackgroundLineDirection.PREVIOUS), 4L, 3_000L, 5_000L)
    }

    @Test
    fun `first and last playable lines keep the current line`() {
        val policy = policyWith(11L, 12L, 13L)

        assertNull(policy.navigate(plan(11L), BackgroundLineDirection.PREVIOUS))
        assertNull(policy.navigate(plan(13L), BackgroundLineDirection.NEXT))
    }

    @Test
    fun `no queue or a playing line outside the queue does not move`() {
        val empty = BackgroundLineQueuePolicy()
        assertNull(empty.navigate(plan(11L), BackgroundLineDirection.NEXT))
        assertNull(empty.navigate(plan(11L), BackgroundLineDirection.PREVIOUS))

        val policy = policyWith(11L, 12L)
        assertNull(policy.navigate(plan(99L), BackgroundLineDirection.NEXT))
        assertNull(policy.navigate(plan(99L), BackgroundLineDirection.PREVIOUS))

        val single = BackgroundLineQueuePolicy().also { it.submit(queueOf(11L)) }
        assertNull(single.navigate(plan(11L), BackgroundLineDirection.NEXT))
        assertNull(single.navigate(plan(11L), BackgroundLineDirection.PREVIOUS))
    }

    @Test
    fun `loop flag and single-line plan carry over to the adjacent line`() {
        val policy = policyWith(11L, 12L)
        val looping = BackgroundPlaybackPlan(
            lineId = 11L,
            loop = true,
            speed = 0.75f,
            repeatCount = 3,
            gapMs = 1_000L,
        )

        val next = policy.navigate(looping, BackgroundLineDirection.NEXT)!!

        assertEquals(12L, next.lineId)
        assertTrue(next.loop)
        assertEquals(3, next.totalPasses)
        assertEquals(0.75f, next.speed)
        assertEquals(3, next.repeatCount)
        assertEquals(1_000L, next.gapMs)
        assertEquals(PlaybackPurpose.CURRENT_LINE, next.purpose)
    }

    @Test
    fun `a one-shot stays one-shot and an unlimited loop stays unlimited`() {
        val policy = policyWith(11L, 12L, 13L)

        val oneShot = policy.navigate(
            BackgroundPlaybackPlan(lineId = 11L, loop = false, repeatCount = 3),
            BackgroundLineDirection.NEXT,
        )!!
        assertFalse(oneShot.loop)
        assertEquals(1, oneShot.totalPasses)

        val unlimited = policy.navigate(
            BackgroundPlaybackPlan(lineId = 12L, loop = true, repeatCount = 0),
            BackgroundLineDirection.PREVIOUS,
        )!!
        assertTrue(unlimited.loop)
        assertEquals(0, unlimited.totalPasses)
    }

    @Test
    fun `a new submission replaces the previous queue wholesale`() {
        val policy = policyWith(11L, 12L)
        val replacement = BackgroundLineQueue(
            trackId = TRACK,
            uri = "content://media/replacement",
            lines = listOf(
                BackgroundLine(21L, 100L, 1_100L),
                BackgroundLine(22L, 1_100L, 2_100L),
            ),
            versionUuid = "v2",
            recordingRevision = 3,
        )

        policy.submit(replacement)

        assertEquals(replacement, policy.queue)
        val next = policy.navigate(plan(21L), BackgroundLineDirection.NEXT)!!
        assertEquals(22L, next.lineId)
        assertEquals("content://media/replacement", next.uri)
        // Nothing from the previous queue survives the replacement.
        assertNull(policy.navigate(plan(11L), BackgroundLineDirection.NEXT))
        assertNull(policy.navigate(plan(12L), BackgroundLineDirection.PREVIOUS))
    }

    @Test
    fun `submitting null or clearing drops the queue`() {
        val policy = policyWith(11L, 12L)

        policy.submit(null)
        assertNull(policy.queue)
        assertNull(policy.navigate(plan(11L), BackgroundLineDirection.NEXT))

        policy.submit(queueOf(11L, 12L))
        policy.clear()
        assertNull(policy.queue)
        assertNull(policy.navigate(plan(11L), BackgroundLineDirection.NEXT))
    }

    private fun policyWith(vararg ids: Long) =
        BackgroundLineQueuePolicy().also { it.submit(queueOf(*ids)) }

    private fun queueOf(vararg ids: Long) = BackgroundLineQueue(
        trackId = TRACK,
        uri = URI,
        lines = ids.mapIndexed { index, id ->
            val start = index * 2_000L + 1_000L
            BackgroundLine(lineId = id, startMs = start, endMs = start + 2_000L)
        },
        versionUuid = "v1",
    )

    private fun plan(lineId: Long) = BackgroundPlaybackPlan(lineId = lineId, loop = false)

    private fun assertRequest(request: PreviewRequest?, lineId: Long, startMs: Long, endMs: Long) {
        assertNotNull(request)
        assertEquals(lineId, request!!.lineId)
        assertEquals(startMs, request.startMs)
        assertEquals(endMs, request.endMs)
        assertEquals(TRACK, request.trackId)
        assertEquals(URI, request.uri)
        assertEquals(PlaybackPurpose.CURRENT_LINE, request.purpose)
    }

    private fun line(
        id: Long,
        start: Long,
        end: Long,
        valid: Boolean = true,
    ) = LyricLineEntity(
        lyricLineId = id,
        trackId = TRACK,
        versionUuid = "v1",
        lineOrder = id.toInt(),
        rawStartTimeMs = start,
        rawEndTimeMs = end,
        rawLineNumber = id.toInt(),
        rawText = "line $id",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = "DERIVED",
        normalizedText = "line $id",
        language = "en",
        inlineTimingMs = null,
        validityState = if (valid) {
            LyricLineValidityState.VALID.storageKey
        } else {
            LyricLineValidityState.INVALID_TIMING.storageKey
        },
    )

    private companion object {
        const val TRACK = 7L
        const val URI = "content://media/ticket03"
    }
}
