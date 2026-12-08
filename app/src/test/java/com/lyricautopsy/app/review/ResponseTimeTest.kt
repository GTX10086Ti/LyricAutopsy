package com.lyricautopsy.app.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * T11.8 response time: "how long was the recall page up before the *first*
 * rating?"
 *
 * The session takes two explicit instants — when the card was shown and when
 * the first rating was pressed — and the tests use a controllable clock so the
 * stored duration is an exact number, not "something positive". Everything that
 * must *not* move the measurement (re-rating, the next card, a restored session,
 * entries still loading) is pinned here too, because a response time that
 * silently restarts is worse than a missing one.
 */
class ResponseTimeTest {
    @Test
    fun `response time is the exact distance from recall shown to the first rating`() {
        val shown = 1_700_000_000_000L
        val rated = shown + 2_750L

        val detail = ReviewSessionState(QUEUE, recallShownAt = shown)
            .selectRating(ReviewRating.FUZZY, 3L, ratedAt = rated)

        // AC1: the number is the measured difference, taken from the two
        // injected instants — no `System.currentTimeMillis()` anywhere.
        assertEquals(rated, detail.firstRatingAt)
        assertEquals(shown, detail.recallShownAt)
        assertEquals(2_750L, detail.responseTimeMs)
    }

    @Test
    fun `the response time reaches the final result on next`() {
        val shown = 4_000L
        val rated = 5_500L

        val advance = ReviewSessionState(QUEUE, recallShownAt = shown)
            .selectRating(ReviewRating.KNOW, 3L, ratedAt = rated)
            .advance(advanceAt = 9_000L) as ReviewAdvance.Next

        // AC1: the value is carried on the payload the writer appends, so it is
        // stored without the writer having to know when the card appeared.
        assertEquals(1_500L, advance.result.responseTimeMs)
        assertEquals(3L, advance.result.lexemeId)
        assertEquals(ReviewRating.KNOW, advance.result.finalRating)
    }

    @Test
    fun `a rerating keeps the first rating instant and the response time`() {
        val shown = 10_000L
        val rated = 10_120L

        val reRated = ReviewSessionState(QUEUE, recallShownAt = shown)
            .selectRating(ReviewRating.KNOW, 3L, ratedAt = rated)
            .rerate(ReviewRating.FORGET)
            .rerate(ReviewRating.FUZZY)

        // AC1: the measurement ends at the *first* rating, so changing the
        // judgement afterwards neither resets it nor restarts a timer.
        assertEquals(rated, reRated.firstRatingAt)
        assertEquals(120L, reRated.responseTimeMs)
        assertEquals(
            120L,
            reRated.advance(advanceAt = 99_999L)
                .let { (it as ReviewAdvance.Next).result.responseTimeMs },
        )
    }

    @Test
    fun `the next card starts measuring from the advance instant`() {
        val shown = 20_000L
        val rated = 20_300L
        val nextShown = 20_900L

        val next = ReviewSessionState(QUEUE, recallShownAt = shown)
            .selectRating(ReviewRating.KNOW, 3L, ratedAt = rated)
            .advance(advanceAt = nextShown) as ReviewAdvance.Next

        // AC1: each lexeme has its own response time — the finished card's
        // instants must not leak into the next card's measurement.
        assertEquals(300L, next.result.responseTimeMs)
        assertEquals(nextShown, next.session.recallShownAt)
        assertNull(next.session.firstRatingAt)
        assertNull(next.session.responseTimeMs)

        val second = next.session.selectRating(ReviewRating.FORGET, 2L, ratedAt = nextShown + 40L)
        assertEquals(40L, second.responseTimeMs)
    }

    /**
     * The home's "next" step while the entry list is still in flight.
     *
     * A recall page reached during loading has only its "正在加载词条…" placeholder
     * on screen, so starting the measurement at the advance instant would charge
     * the (arbitrarily long) database load to the learner. The session is handed
     * over unmeasured instead, and the screen stamps the instant when the card
     * actually appears.
     */
    @Test
    fun `advancing while the entries load leaves the next card unmeasured`() {
        val next = ReviewSessionState(QUEUE, recallShownAt = 1_000L)
            .selectRating(ReviewRating.KNOW, 3L, ratedAt = 1_400L)
            .advance(advanceAt = 1_500L) as ReviewAdvance.Next

        // With the entries in hand the next recall page really is up at the
        // advance instant, so that instant is the measurement's start.
        assertEquals(
            1_500L,
            (nextStepAfterAdvance(next, ENTRIES) as ReviewNextStep.Show)
                .session.recallShownAt,
        )

        val loading = nextStepAfterAdvance(next, loaded = null) as ReviewNextStep.Show
        assertNull(loading.session.recallShownAt)
        assertNull(loading.session.responseTimeMs)

        // Only the *start* is deferred: the confirmed card's own measurement and
        // the judgement it carries are untouched.
        assertEquals(1_500L, next.session.recallShownAt)
        assertEquals(400L, next.result.responseTimeMs)
        assertEquals(3L, next.result.lexemeId)
        assertEquals(setOf(3L), loading.session.queue.completedIds)
    }

    @Test
    fun `a session without a shown instant records no response time instead of zero`() {
        val detail = ReviewSessionState(QUEUE)
            .selectRating(ReviewRating.KNOW, 3L, ratedAt = 1_700_000_000_000L)

        // A restored session may know when it was rated but not when the card
        // appeared. Storing "0 ms" (or "epoch until now") would be a lie, so the
        // event simply carries no measurement.
        assertNull(detail.recallShownAt)
        assertEquals(1_700_000_000_000L, detail.firstRatingAt)
        assertNull(detail.responseTimeMs)
        assertNull(
            (detail.advance(advanceAt = 1_700_000_001_000L) as ReviewAdvance.Next)
                .result.responseTimeMs,
        )
    }

    @Test
    fun `a backwards clock records no response time instead of zero`() {
        val detail = ReviewSessionState(QUEUE, recallShownAt = 5_000L)
            .selectRating(ReviewRating.FORGET, 3L, ratedAt = 4_100L)

        // The two readings disagree (the clock stepped back), so the duration is
        // unknown rather than a clamp: "0 ms" would claim an instantaneous
        // judgement, which is the fabrication a nullable column exists to avoid.
        assertNull(detail.responseTimeMs)
        assertNull((detail.advance(advanceAt = 6_000L) as ReviewAdvance.Next)
            .result.responseTimeMs)
    }

    @Test
    fun `completing the queue still reports the measured response time`() {
        val single = ReviewQueueState.fromEntries(
            entries = listOf(ReviewLexemeEntry(3L, "en", "apple")),
            mode = ReviewQueueMode.SINGLE,
            languageTag = "en",
        )

        val completed = ReviewSessionState(single, recallShownAt = 700L)
            .selectRating(ReviewRating.KNOW, 3L, ratedAt = 900L)
            .advance(advanceAt = 1_500L) as ReviewAdvance.Completed

        // The last card of a round is measured like every other one.
        assertEquals(200L, completed.result.responseTimeMs)
    }

    private companion object {
        val ENTRIES = listOf(
            ReviewLexemeEntry(1L, "en", "memory"),
            ReviewLexemeEntry(2L, "en", "linger"),
            ReviewLexemeEntry(3L, "en", "apple"),
        )
        val QUEUE = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
    }
}
