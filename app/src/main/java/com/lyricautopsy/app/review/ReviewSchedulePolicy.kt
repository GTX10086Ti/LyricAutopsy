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
 * Deliberately **absent** here: response time, ease factor, interval history and
 * the algorithm version. T11.8 adds the version (and response time) to the
 * event; T11.9 adds the real algorithm. An event/state written by this
 * placeholder policy stays readable because it stores absolute times, not
 * "interval 7 days from some other ticket's clock".
 */
interface ReviewSchedulePolicy {
    /** Absolute epoch-millisecond time at which [rating] becomes due again. */
    fun nextDueAt(rating: ReviewRating, reviewedAt: Long): Long
}

/**
 * Placeholder scheduler: a fixed interval per rating.
 *
 * 认识 → 7 days, 模糊 → 3 days, 忘记 → 1 day. The intervals are constants of
 * this class and of nothing else, so no screen or DAO carries a day count that
 * could drift from the actual schedule. The whole class is expected to be
 * **replaced** by T11.9's real algorithm (and to record its version per event
 * then); it exists now so T11.7 can store a real, non-zero due time.
 */
@Singleton
class SimpleReviewSchedulePolicy @Inject constructor() : ReviewSchedulePolicy {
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
