package com.lyricautopsy.app.review

import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T11.7/T11.9 scheduling boundary: the only place that turns a review context
 * into a due time and an algorithm version.
 *
 * The tests pin the placeholder intervals (7 / 3 / 1 days) and its version so a
 * "smart" change cannot slip in unnoticed, and they check that the decision is
 * an absolute instant *after* the review — never a relative interval a caller
 * could misinterpret.
 */
class SimpleReviewSchedulePolicyTest {
    private val policy = SimpleReviewSchedulePolicy()

    @Test
    fun `each rating gets its own interval from the review instant`() {
        val reviewedAt = 1_700_000_000_000L
        val oneDay = TimeUnit.DAYS.toMillis(1)

        assertEquals(reviewedAt + 7 * oneDay, dueFor(ReviewRating.KNOW, reviewedAt))
        assertEquals(reviewedAt + 3 * oneDay, dueFor(ReviewRating.FUZZY, reviewedAt))
        assertEquals(reviewedAt + 1 * oneDay, dueFor(ReviewRating.FORGET, reviewedAt))
    }

    @Test
    fun `a harder judgement is always due sooner than an easier one`() {
        val reviewedAt = 500L
        val know = dueFor(ReviewRating.KNOW, reviewedAt)
        val fuzzy = dueFor(ReviewRating.FUZZY, reviewedAt)
        val forget = dueFor(ReviewRating.FORGET, reviewedAt)

        assertTrue("forget must come back before fuzzy", forget < fuzzy)
        assertTrue("fuzzy must come back before know", fuzzy < know)
        // A state written now is therefore never already due at that same instant.
        ReviewRating.entries.forEach { rating ->
            assertTrue(
                "$rating must be scheduled into the future",
                dueFor(rating, reviewedAt) > reviewedAt,
            )
        }
    }

    @Test
    fun `the due time is deterministic for the same input`() {
        assertEquals(
            dueFor(ReviewRating.KNOW, 42L),
            SimpleReviewSchedulePolicy().let { dueFor(ReviewRating.KNOW, 42L, it) },
        )
    }

    @Test
    fun `the placeholder publishes its own algorithm version in the decision`() {
        // AC3 (T11.8) / T11.9: the version travels with the scheduling result,
        // not from a literal typed by the writer or read from a screen.
        val decision = policy.schedule(request(ReviewRating.KNOW, 1_000L))
        assertEquals("simple-fixed-v1", decision.version)
        assertEquals(PLACEHOLDER_SCHEDULER_VERSION, decision.version)
        assertEquals(policy.version, decision.version)
        // A new instance is the same algorithm, so the same version.
        assertEquals(decision.version, SimpleReviewSchedulePolicy().version)
        // And it must never collide with the backfilled "pre-version" marker,
        // which means "unknown algorithm", not "this one".
        assertEquals("legacy", com.lyricautopsy.app.data.LEGACY_SCHEDULER_VERSION)
        assertTrue(decision.version != com.lyricautopsy.app.data.LEGACY_SCHEDULER_VERSION)
    }

    @Test
    fun `the richer review context does not change the placeholder intervals`() {
        // T11.9: the boundary accepts the future algorithm's inputs, but the
        // placeholder keeps today's user-visible 7/3/1-day behaviour exactly.
        val reviewedAt = 10_000L
        val decision = policy.schedule(
            ReviewScheduleRequest(
                rating = ReviewRating.KNOW,
                reviewedAt = reviewedAt,
                responseTimeMs = 12_345L,
                initialRating = ReviewRating.FORGET,
                wasRerated = true,
            ),
        )

        assertEquals(reviewedAt + TimeUnit.DAYS.toMillis(7), decision.dueAt)
        assertEquals(PLACEHOLDER_SCHEDULER_VERSION, decision.version)
    }

    private fun dueFor(
        rating: ReviewRating,
        reviewedAt: Long,
        source: ReviewSchedulePolicy = policy,
    ): Long = source.schedule(request(rating, reviewedAt)).dueAt

    private fun request(
        rating: ReviewRating,
        reviewedAt: Long,
    ): ReviewScheduleRequest = ReviewScheduleRequest(
        rating = rating,
        reviewedAt = reviewedAt,
        responseTimeMs = null,
        initialRating = rating,
        wasRerated = false,
    )
}
