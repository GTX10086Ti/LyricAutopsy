package com.lyricautopsy.app.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 37: controlled-clock coverage for the handoff between two practice
 * cards. Two cards share one coordinator; the clock is the `nowMs` argument so
 * no coroutine sleep is involved. A playback start on card B must invalidate
 * card A's queued audition before B's request reaches the player.
 */
class PracticeAuditionCoordinatorTest {
    private val scheduler = BoundaryAuditionScheduler()
    private val coordinator = PracticeAuditionCoordinator(scheduler)

    private val edit = BoundaryEdit(focusEnd = false, startMs = 1_000L, endMs = 4_000L)

    @Test
    fun aLinePlayOnCardBAt200MsStopsCardAsLateAuditionPast330Ms() {
        // Card A nudges at 0 ms: due at 330 ms.
        val aWait = coordinator.queueEdit(edit, nowMs = 0L)
        assertEquals(330L, aWait.dueAtMs)
        assertNull(scheduler.consume(aWait.token, 329L))

        // Card B starts 原句 at 200 ms on a collapsed card.
        coordinator.beginPlayback()

        // Advancing past 330 ms produces no late request from A.
        assertFalse(scheduler.hasPending())
        assertNull(scheduler.consume(aWait.token, 331L))
        assertNull(scheduler.consume(aWait.token, 10_000L))
    }

    @Test
    fun aLoopStartInvalidatesTheOtherCardAndStopKeepsBothSilent() {
        val aWait = coordinator.queueEdit(edit, nowMs = 0L)

        // B starts a finite full-line loop with a speaking gap at 200 ms.
        val loopClaim = coordinator.beginPlayback()
        assertTrue(coordinator.isCurrentPlayback(loopClaim))

        // No audition from A can slip into the gap, now or later.
        assertNull(scheduler.consume(aWait.token, 331L))
        // Stop during the gap releases the claim; advancing beyond it is quiet.
        coordinator.releasePlayback()
        assertFalse(coordinator.isCurrentPlayback(loopClaim))
        assertNull(scheduler.consume(aWait.token, 20_000L))
    }

    @Test
    fun aFreshEditAfterTheHandoffStillAuditionsOnceAfterItsOwn330Ms() {
        val stale = coordinator.queueEdit(edit, nowMs = 0L)
        coordinator.beginPlayback()

        // Returning to card A, a brand-new edit gets a new token and a new
        // debounce window, independent of the cancelled one.
        val fresh = coordinator.queueEdit(edit, nowMs = 400L)
        assertTrue(fresh.token != stale.token)
        assertEquals(730L, fresh.dueAtMs)
        assertNull(scheduler.consume(fresh.token, 729L))
        assertEquals(
            BoundaryAuditionRange(1_000L, 1_950L),
            scheduler.consume(fresh.token, 730L),
        )
        assertFalse(scheduler.hasPending())
    }

    @Test
    fun cleanupFromThePreviousCardCannotStopTheNewPlayback() {
        val claimA = coordinator.beginPlayback()
        // B starts while A is still around; A's cleanup runs afterwards.
        val claimB = coordinator.beginPlayback()
        assertTrue(claimB != claimA)
        assertTrue(coordinator.isCurrentPlayback(claimB))
        assertFalse(coordinator.isCurrentPlayback(claimA))
        assertFalse(coordinator.isCurrentPlayback(PracticeAuditionCoordinator.NO_CLAIM))
    }

    @Test
    fun cancellingAfterAStopKeepsEveryQueuedTokenStale() {
        val pending = coordinator.queueEdit(edit, nowMs = 0L)
        coordinator.invalidateAuditions()
        assertFalse(scheduler.hasPending())
        assertNull(scheduler.consume(pending.token, 10_000L))
    }
}
