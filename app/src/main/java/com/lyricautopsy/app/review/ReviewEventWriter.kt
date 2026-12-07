package com.lyricautopsy.app.review

import com.lyricautopsy.app.data.ReviewEventDao
import com.lyricautopsy.app.data.ReviewEventEntity
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * Persistence seam for "下一词": one confirmed [ReviewFinalResult] becomes one
 * append-only Review Event row.
 *
 * The writer never reads the review history first and never updates an existing
 * row, so completing the same lexeme again appends a second event. It also does
 * not catch exceptions: a failed insert surfaces to the caller, which is what
 * lets the app show "this judgement was not recorded" instead of silently
 * dropping the judgement.
 *
 * [detailOpened] is required so every caller states the fact explicitly:
 * today's only path confirms from the detail page and passes `true`, while a
 * future flow that confirms without opening it passes `false` and the column
 * records that independently of the ratings.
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
    private val dao: ReviewEventDao,
) : ReviewEventWriter {
    override suspend fun record(
        result: ReviewFinalResult,
        detailOpened: Boolean,
        occurredAt: Long,
    ): Long = dao.insert(
        ReviewEventEntity(
            // Fresh per event: the local row id is not an export identity.
            externalUuid = UUID.randomUUID().toString(),
            lexemeId = result.lexemeId,
            initialRating = result.initialRating.storageKey,
            finalRating = result.finalRating.storageKey,
            wasRerated = result.wasRerated,
            detailOpened = detailOpened,
            occurredAt = occurredAt,
        ),
    )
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
