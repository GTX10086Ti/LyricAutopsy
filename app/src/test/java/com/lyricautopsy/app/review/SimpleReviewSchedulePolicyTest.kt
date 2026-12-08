package com.lyricautopsy.app.review

import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T11.7 scheduling boundary: the only place that turns a rating into a due time.
 *
 * The tests pin the placeholder intervals (7 / 3 / 1 days) so a "smart" change to
 * this class cannot slip in unnoticed before T11.9 replaces it, and they check
 * that the result is an absolute instant *after* the review — never a relative
 * interval that a caller could misinterpret.
 */
class SimpleReviewSchedulePolicyTest {
    private val policy = SimpleReviewSchedulePolicy()

    @Test
    fun `each rating gets its own interval from the review instant`() {
        val reviewedAt = 1_700_000_000_000L
        val oneDay = TimeUnit.DAYS.toMillis(1)

        assertEquals(reviewedAt + 7 * oneDay, policy.nextDueAt(ReviewRating.KNOW, reviewedAt))
        assertEquals(reviewedAt + 3 * oneDay, policy.nextDueAt(ReviewRating.FUZZY, reviewedAt))
        assertEquals(reviewedAt + 1 * oneDay, policy.nextDueAt(ReviewRating.FORGET, reviewedAt))
    }

    @Test
    fun `a harder judgement is always due sooner than an easier one`() {
        val reviewedAt = 500L
        val know = policy.nextDueAt(ReviewRating.KNOW, reviewedAt)
        val fuzzy = policy.nextDueAt(ReviewRating.FUZZY, reviewedAt)
        val forget = policy.nextDueAt(ReviewRating.FORGET, reviewedAt)

        assertTrue("forget must come back before fuzzy", forget < fuzzy)
        assertTrue("fuzzy must come back before know", fuzzy < know)
        // A state written now is therefore never already due at that same instant.
        ReviewRating.entries.forEach { rating ->
            assertTrue(
                "$rating must be scheduled into the future",
                policy.nextDueAt(rating, reviewedAt) > reviewedAt,
            )
        }
    }

    @Test
    fun `the due time is deterministic for the same input`() {
        assertEquals(
            policy.nextDueAt(ReviewRating.KNOW, 42L),
            SimpleReviewSchedulePolicy().nextDueAt(ReviewRating.KNOW, 42L),
        )
    }

    @Test
    fun `the placeholder publishes its own algorithm version`() {
        // AC3 (T11.8): the version is the policy's own identity, taken from the
        // class rather than typed again by the writer, so swapping the algorithm
        // cannot leave events claiming the old schedule wrote them.
        assertEquals("simple-fixed-v1", policy.version)
        assertEquals(PLACEHOLDER_SCHEDULER_VERSION, policy.version)
        // A new instance is the same algorithm, so the same version.
        assertEquals(policy.version, SimpleReviewSchedulePolicy().version)
        // And it must never collide with the backfilled "pre-version" marker,
        // which means "unknown algorithm", not "this one".
        assertEquals("legacy", com.lyricautopsy.app.data.LEGACY_SCHEDULER_VERSION)
        assertTrue(policy.version != com.lyricautopsy.app.data.LEGACY_SCHEDULER_VERSION)
    }
}
