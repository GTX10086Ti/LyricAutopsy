package com.lyricautopsy.app.review

/**
 * Pure input to a scheduling algorithm (T11.9).
 *
 * This is deliberately a plain Kotlin value: it carries everything the writer
 * knows at confirmation time but names no Android, Compose or UI type. The
 * placeholder policy ignores [responseTimeMs], [initialRating] and [wasRerated],
 * but a future algorithm can use them without changing this boundary or asking a
 * screen for scheduling parameters.
 *
 * [rating] is the confirmed (final) judgement; [reviewedAt] is the absolute
 * epoch-millisecond confirmation instant the decision is anchored to.
 */
data class ReviewScheduleRequest(
    val rating: ReviewRating,
    val reviewedAt: Long,
    val responseTimeMs: Long?,
    val initialRating: ReviewRating,
    val wasRerated: Boolean,
)

/**
 * Pure output of a scheduling algorithm (T11.9).
 *
 * [dueAt] is an absolute epoch-millisecond instant, never a relative interval a
 * caller could reinterpret. [version] is the algorithm identity of *this*
 * decision: the writer persists it as `ReviewEventEntity.schedulerVersion`, so
 * an event always names the arithmetic that actually produced its state's due
 * time even after the injected policy is replaced.
 */
data class ReviewScheduleDecision(
    val dueAt: Long,
    val version: String,
)
