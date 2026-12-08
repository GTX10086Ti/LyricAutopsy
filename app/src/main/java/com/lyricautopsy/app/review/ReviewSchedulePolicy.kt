package com.lyricautopsy.app.review

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Strategy boundary for "when is this lexeme due again?" (T11.7/T11.9).
 *
 * The only production caller is [ReviewEventWriterImpl], at the moment a
 * confirmed judgement is recorded. It hands the policy a pure
 * [ReviewScheduleRequest] — final rating, confirmation instant and the review
 * context — and receives a pure [ReviewScheduleDecision] carrying the absolute
 * due time and the algorithm version that produced it. No UI type, Android
 * context or screen-level parameter is part of this contract.
 *
 * [version] is the implementation's stable identity, but the version written to
 * an event is always [ReviewScheduleDecision.version] from that specific call.
 * A replacement policy can therefore emit a new identity without the writer, a
 * DAO, a schema or a composable changing; old events stay interpretable because
 * each row names the arithmetic that scheduled it.
 */
interface ReviewSchedulePolicy {
    /**
     * Stable identity of this implementation, for diagnostics and for the
     * placeholder to stamp its own [ReviewScheduleDecision]. Not read by the
     * writer: the persisted version always comes from [ReviewScheduleDecision.version]
     * of the specific call, so a replacement policy may emit a different value
     * here without touching any production code.
     */
    val version: String

    /** Schedules one confirmed review using all context the writer has. */
    fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision
}

/**
 * Placeholder scheduler: a fixed interval per rating.
 *
 * 认识 → 7 days, 模糊 → 3 days, 忘记 → 1 day. The intervals are constants of
 * this class and of nothing else, so no screen or DAO carries a day count that
 * could drift from the actual schedule. [ReviewScheduleRequest.responseTimeMs],
 * [ReviewScheduleRequest.initialRating] and [ReviewScheduleRequest.wasRerated]
 * are accepted but unused: a future algorithm may consume them without another
 * interface change. The class is expected to be replaced by a real algorithm
 * with its own version string, not edited in place.
 */
@Singleton
class SimpleReviewSchedulePolicy @Inject constructor() : ReviewSchedulePolicy {
    override val version: String = PLACEHOLDER_SCHEDULER_VERSION

    override fun schedule(request: ReviewScheduleRequest): ReviewScheduleDecision =
        ReviewScheduleDecision(
            dueAt = request.reviewedAt + when (request.rating) {
                ReviewRating.KNOW -> SEVEN_DAYS_MS
                ReviewRating.FUZZY -> THREE_DAYS_MS
                ReviewRating.FORGET -> ONE_DAY_MS
            },
            version = version,
        )

    private companion object {
        const val ONE_DAY_MS: Long = 86_400_000L
        const val THREE_DAYS_MS: Long = 259_200_000L
        const val SEVEN_DAYS_MS: Long = 604_800_000L
    }
}

/**
 * [SimpleReviewSchedulePolicy]'s algorithm identity (T11.8).
 *
 * A single literal, so the writer's stamp and the tests' expectation cannot
 * disagree. It describes "fixed 7/3/1-day intervals", which is what makes rows
 * carrying it explainable after the policy is swapped for a different algorithm.
 */
const val PLACEHOLDER_SCHEDULER_VERSION = "simple-fixed-v1"
