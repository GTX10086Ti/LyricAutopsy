package com.lyricautopsy.app.review

import com.lyricautopsy.app.data.ReviewEventEntity
import com.lyricautopsy.app.data.ReviewRecordingDao
import com.lyricautopsy.app.data.ReviewStateEntity
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * Persistence seam for "下一词": one confirmed [ReviewFinalResult] becomes one
 * append-only Review Event **and** the lexeme's single Review State row (T11.7).
 *
 * Both rows are written by [ReviewRecordingDao.record] in one transaction, so the
 * durable history and the current scheduling value can never disagree. The writer
 * still never rewrites history: completing the same lexeme again appends a second
 * event and updates the same state row (its `reviewCount` grows).
 *
 * It does not catch exceptions: a failed write surfaces to the caller, which is
 * what lets the app show "this judgement was not recorded" instead of silently
 * dropping the judgement — and, because the two rows share a transaction, the
 * lexeme is not left half-recorded either.
 *
 * [detailOpened] is required so every caller states the fact explicitly:
 * today's only path confirms from the detail page and passes `true`, while a
 * future flow that confirms without opening it passes `false` and the column
 * records that independently of the ratings.
 *
 * Two values come from outside the result on purpose (T11.8/T11.9):
 * [ReviewFinalResult.responseTimeMs] travels *with* the result (the session
 * measured it once), while `schedulerVersion` is read from the
 * [ReviewScheduleDecision] returned by the injected [ReviewSchedulePolicy].
 * Taking the version from the decision that also computes `dueAt` is what makes
 * the column describe the arithmetic that actually ran — a constant in this
 * class, or a UI string, could disagree with the schedule a swapped-in algorithm
 * produced.
 */
interface ReviewEventWriter {
    suspend fun record(
        result: ReviewFinalResult,
        detailOpened: Boolean,
        occurredAt: Long = System.currentTimeMillis(),
    ): Long
}

@Singleton
class ReviewEventWriterImpl @Inject constructor(
    private val dao: ReviewRecordingDao,
    private val schedulePolicy: ReviewSchedulePolicy,
    // Clock seam for `updatedAt`; the app injects the wall clock through
    // `ReviewModule`, keyed by `@ReviewWallClock` so no other `() -> Long` can be
    // injected here by accident. Direct construction in tests keeps the default.
    @ReviewWallClock
    private val now: () -> Long = System::currentTimeMillis,
) : ReviewEventWriter {
    override suspend fun record(
        result: ReviewFinalResult,
        detailOpened: Boolean,
        occurredAt: Long,
    ): Long {
        // T11.9: the whole confirmed context crosses the boundary. The writer
        // does not choose an algorithm, an interval or a version; it only maps
        // the result into the pure request and persists the returned decision.
        val decision = schedulePolicy.schedule(
            ReviewScheduleRequest(
                rating = result.finalRating,
                reviewedAt = occurredAt,
                responseTimeMs = result.responseTimeMs,
                initialRating = result.initialRating,
                wasRerated = result.wasRerated,
            ),
        )
        val event = ReviewEventEntity(
            // Fresh per event: the local row id is not an export identity.
            externalUuid = UUID.randomUUID().toString(),
            lexemeId = result.lexemeId,
            initialRating = result.initialRating.storageKey,
            finalRating = result.finalRating.storageKey,
            wasRerated = result.wasRerated,
            detailOpened = detailOpened,
            occurredAt = occurredAt,
            // T11.8: the measurement the session made, not re-derived from a
            // clock that has already moved past the rating.
            responseTimeMs = result.responseTimeMs,
            // Taken from the same decision that computes `dueAt` below, so the
            // row's version names the algorithm that actually scheduled it.
            schedulerVersion = decision.version,
        )
        // The final rating, not the provisional one, decides when the lexeme is
        // due again. `reviewCount` is a placeholder: the transaction derives it
        // from the stored row, so two confirmations in a row cannot both write 1.
        val state = ReviewStateEntity(
            lexemeId = result.lexemeId,
            lastRating = result.finalRating.storageKey,
            lastReviewedAt = occurredAt,
            dueAt = decision.dueAt,
            reviewCount = 0,
            updatedAt = now(),
        )
        return dao.record(event, state)
    }
}

/** Shown when a confirmed judgement could not be written to the history. */
const val REVIEW_EVENT_WRITE_ERROR_MESSAGE = "本次判断未写入复习记录：复习记录保存失败。"

/** Test tag of the app-level failure notice. */
const val REVIEW_EVENT_WRITE_ERROR_TEST_TAG = "review_event_write_error"

/**
 * App-level wrapper around [ReviewEventWriter.record]: never throws a write
 * failure, and returns the message to show (null on success).
 *
 * Persisting a confirmation must not break the review round, so an ordinary
 * failure is converted into a visible one-line notice; a later success returns
 * null again and clears it. A [CancellationException] is deliberately rethrown,
 * not shown: cancellation means the work was abandoned, not that the write
 * failed. Kept out of the Composable so the guard is unit-testable.
 */
suspend fun recordReviewEventOrNull(
    writer: ReviewEventWriter,
    result: ReviewFinalResult,
): String? = try {
    writer.record(result, detailOpened = true)
    null
} catch (c: CancellationException) {
    // A cancelled write is not a failed write: rethrow so the caller's scope
    // (and structured concurrency) sees the cancellation instead of a banner.
    throw c
} catch (e: Exception) {
    REVIEW_EVENT_WRITE_ERROR_MESSAGE
}
