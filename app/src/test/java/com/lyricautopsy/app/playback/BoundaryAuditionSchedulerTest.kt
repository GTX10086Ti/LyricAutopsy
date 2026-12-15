package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Controlled-clock tests for automatic boundary audition. No coroutine sleeps:
 * every assertion drives the scheduler's debounce with an explicit `nowMs`.
 */
class BoundaryAuditionSchedulerTest {
    private val scheduler = BoundaryAuditionScheduler()

    @Test
    fun startEditAuditionsTheFirst950MsOnlyAfter330MsOfQuiet() {
        val pending = scheduler.onEdit(
            BoundaryEdit(focusEnd = false, startMs = 12_450L, endMs = 16_000L),
            nowMs = 10_000L,
        )

        assertEquals(10_330L, pending.dueAtMs)
        assertNull(scheduler.consume(pending.token, 10_329L))
        assertEquals(
            BoundaryAuditionRange(12_450L, 13_400L),
            scheduler.consume(pending.token, 10_330L),
        )
        assertFalse(scheduler.hasPending())
        assertNull(scheduler.consume(pending.token, 10_400L))
    }

    @Test
    fun endEditAuditionsTheLast950MsOnlyAfterTheDebounce() {
        val pending = scheduler.onEdit(
            BoundaryEdit(focusEnd = true, startMs = 1_000L, endMs = 8_625L),
            nowMs = 5_000L,
        )

        assertNull(scheduler.consume(pending.token, 5_329L))
        assertEquals(
            BoundaryAuditionRange(7_675L, 8_625L),
            scheduler.consume(pending.token, 5_330L),
        )
    }

    @Test
    fun aShortSelectionStaysInsideBothEndpoints() {
        val start = scheduler.onEdit(
            BoundaryEdit(focusEnd = false, startMs = 1_000L, endMs = 1_400L),
            nowMs = 0L,
        )
        assertEquals(BoundaryAuditionRange(1_000L, 1_400L), scheduler.consume(start.token, 330L))

        val end = scheduler.onEdit(
            BoundaryEdit(focusEnd = true, startMs = 1_000L, endMs = 1_400L),
            nowMs = 1_000L,
        )
        assertEquals(BoundaryAuditionRange(1_000L, 1_400L), scheduler.consume(end.token, 1_330L))
    }

    @Test
    fun rapidEditsLeaveOnlyTheLastEligibleAudition() {
        val first = scheduler.onEdit(
            BoundaryEdit(focusEnd = false, startMs = 1_000L, endMs = 9_000L),
            nowMs = 0L,
        )
        val last = scheduler.onEdit(
            BoundaryEdit(focusEnd = true, startMs = 1_000L, endMs = 5_000L),
            nowMs = 200L,
        )

        assertTrue(scheduler.hasPending())
        assertNull(scheduler.consume(first.token, 1_000L))
        assertNull(scheduler.consume(last.token, 520L))
        assertEquals(
            BoundaryAuditionRange(4_050L, 5_000L),
            scheduler.consume(last.token, 530L),
        )
    }

    @Test
    fun cancellationRemovesAnPendingSoundEvenWhenTheWaitElapsed() {
        val pending = scheduler.onEdit(
            BoundaryEdit(focusEnd = false, startMs = 2_000L, endMs = 6_000L),
            nowMs = 0L,
        )
        assertTrue(scheduler.hasPending())

        scheduler.cancel()

        assertFalse(scheduler.hasPending())
        assertNull(scheduler.consume(pending.token, 10_000L))
    }

    @Test
    fun aFreshEditAfterCancellationUsesANewToken() {
        val cancelled = scheduler.onEdit(
            BoundaryEdit(focusEnd = false, startMs = 0L, endMs = 5_000L),
            nowMs = 0L,
        )
        scheduler.cancel()
        val replacement = scheduler.onEdit(
            BoundaryEdit(focusEnd = true, startMs = 0L, endMs = 900L),
            nowMs = 100L,
        )

        assertNull(scheduler.consume(cancelled.token, 10_000L))
        assertEquals(BoundaryAuditionRange(0L, 900L), scheduler.consume(replacement.token, 430L))
    }

    @Test
    fun focusAloneHasNothingToConsume() {
        assertFalse(scheduler.hasPending())
        assertNull(scheduler.pendingToken())
    }
}
