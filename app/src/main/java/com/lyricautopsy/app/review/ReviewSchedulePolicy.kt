package com.lyricautopsy.app.review

import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Strategy boundary for "when is this lexeme due again?" (T11.7).
 *
 * Today the only caller is [ReviewEventWriterImpl], at the moment a confirmed
 * judgement is recorded; nothing else asks the policy. The review home does not
 * call it either — it reads the `dueAt` the writer already stored — and the
 * session state machine stays pure, so T11.9 can replace the algorithm without
 * touching a composable, a DAO or the event schema. Only the interval arithmetic
 * lives behind this interface: the caller passes the confirmed rating and the
 * confirmation instant, and gets back an absolute epoch-millisecond due time.
 *
 * [version] is the algorithm's own identity (T11.8) and the only place a
 * scheduler version comes from: [ReviewEventWriterImpl] stamps every event it
 * writes with it, so the value describes the arithmetic that actually produced
 * that row's `dueAt` rather than a constant copied into the writer or a UI
 * string. Replacing the algorithm must therefore mean a new [version], which is
 * what keeps an old event interpretable after the swap.
 *
 * Deliberately **absent** here: response time and interval history. T11.8 adds
 * response time to the event; T11.9 adds the real algorithm. An event/state
 * written by this placeholder policy stays readable because it stores absolute
 * times, not "interval 7 days from some other ticket's clock".
 */
interface ReviewSchedulePolicy {
    /** Stable identity of *this* algorithm; frozen into every event it schedules. */
    val version: String

    /** Absolute epoch-millisecond time at which [rating] becomes due again. */
    fun nextDueAt(rating: ReviewRating, reviewedAt: Long): Long
}

/**
 * Placeholder scheduler: a fixed interval per rating.
 *
 * 认识 → 7 days, 模糊 → 3 days, 忘记 → 1 day. The intervals are constants of
 * this class and of nothing else, so no screen or DAO carries a day count that
 * could drift from the actual schedule. The whole class is expected to be
 * **replaced** by T11.9's real algorithm, which then gets its own [version]; the
 * literal below therefore names this placeholder exactly and must not be reused
 * by a different algorithm, or events would claim the wrong schedule wrote them.
 */
@Singleton
class SimpleReviewSchedulePolicy @Inject constructor() : ReviewSchedulePolicy {
    override val version: String = PLACEHOLDER_SCHEDULER_VERSION

    override fun nextDueAt(rating: ReviewRating, reviewedAt: Long): Long =
        reviewedAt + when (rating) {
            ReviewRating.KNOW -> SEVEN_DAYS_MS
            ReviewRating.FUZZY -> THREE_DAYS_MS
            ReviewRating.FORGET -> ONE_DAY_MS
        }

    private companion object {
        val ONE_DAY_MS: Long = TimeUnit.DAYS.toMillis(1)
        val THREE_DAYS_MS: Long = TimeUnit.DAYS.toMillis(3)
        val SEVEN_DAYS_MS: Long = TimeUnit.DAYS.toMillis(7)
    }
}

/**
 * [SimpleReviewSchedulePolicy]'s algorithm identity (T11.8).
 *
 * A single literal, so the writer's stamp and the tests' expectation cannot
 * disagree. It describes "fixed 7/3/1-day intervals", which is what makes rows
 * carrying it explainable after T11.9 swaps in a different algorithm.
 */
const val PLACEHOLDER_SCHEDULER_VERSION = "simple-fixed-v1"
