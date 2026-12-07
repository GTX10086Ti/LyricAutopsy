package com.lyricautopsy.app.review

import androidx.room.ColumnInfo

/**
 * A lexeme head as a review candidate.
 *
 * [lexemeId] is a local DB id used by the session queue. `(language,
 * normalizedForm)` only decides that queue's ordering in the current session;
 * it is not a durable identity. Ids are not guaranteed to stay stable after a
 * database rebuild, so saved queue state from an older DB is best-effort.
 */
data class ReviewLexemeEntry(
    @ColumnInfo(name = "lexemeId")
    val lexemeId: Long,
    @ColumnInfo(name = "language")
    val languageTag: String,
    @ColumnInfo(name = "normalizedForm")
    val normalizedForm: String,
)

/** Room projection for `GROUP BY language`; only supported tags reach the UI. */
data class LexemeCountByLanguage(
    @ColumnInfo(name = "language")
    val languageTag: String,
    @ColumnInfo(name = "count")
    val count: Int,
)

/**
 * One language card on the review home.
 *
 * Both numbers are computed from the local database (T11.7): [due] counts
 * lexemes whose single Review State exists and is due now, [newCount] counts
 * lexemes that have no Review State row at all. A lexeme that was just reviewed
 * is therefore neither due nor new until its next due time passes — the home
 * never fabricates a placeholder number, and a plain "how many words exist"
 * count is not shown because it would not mean "learning work left today".
 */
data class ReviewLanguageSummary(
    val tag: String,
    val due: Int = 0,
    val newCount: Int,
)

enum class ReviewQueueMode {
    SINGLE,
    MIXED,
    ;
}

/**
 * The three judgement options offered by the recall stage.
 *
 * [label] is the button text; [description] is the spoken/additional meaning so
 * the option reads as "认识：能回忆起词义" to a screen reader instead of a bare
 * two-character button. [slug] is the stable ASCII name both stages build their
 * test tags from, so the two screens cannot drift apart. The judgement picked
 * here is *provisional*: see [ReviewSessionState.provisionalRating].
 *
 * [slug] is the UI/test-tag name; [storageKey] is the durable database value
 * (T11.6 writes it into `review_events`) and derives from the enum name, so the
 * three ratings cannot drift from the strings already stored. [fromStorageKey]
 * is its inverse, so a stored event can be read back as the rating the user
 * actually picked.
 */
enum class ReviewRating(
    val label: String,
    val description: String,
    val slug: String,
) {
    KNOW("认识", "能回忆起词义", "know"),
    FUZZY("模糊", "见过但记不牢", "fuzzy"),
    FORGET("忘记", "想不起词义", "forget"),
    ;

    /** Durable database value; derived from the enum name (e.g. `"KNOW"`). */
    val storageKey: String
        get() = name

    companion object {
        /** Null only for a value no [ReviewRating] was ever written under. */
        fun fromStorageKey(value: String?): ReviewRating? =
            entries.firstOrNull { it.storageKey == value?.trim() }
    }
}

/**
 * Where the session sits in the spec's `recall → detail` machine.
 *
 * Implemented so far: `recall → detail` (T11.3), `detail → detail` (re-rating,
 * T11.4) and `detail → recall` / `detail → review home` on "next" (T11.5).
 */
enum class ReviewStage {
    RECALL,
    DETAIL,
    ;
}

/**
 * Session state of the global review: the queue plus the judging stage.
 *
 * [initialRating] is the judgement the user picked on the recall page; it is
 * frozen from that moment on and only re-rating (T11.4) moves
 * [provisionalRating] away from it. Keeping both lets "next" (T11.5) report the
 * initial rating, the final rating and whether the judgement changed, per the
 * spec's "record response time, initial rating, final rating, ... whether the
 * rating changed".
 *
 * [provisionalRating] is deliberately *provisional*: per the spec ("The initial
 * rating is provisional. The final rating is recorded only on next.") the
 * judgement made on the recall page is kept in memory and only becomes a final
 * result when [advance] turns it into a [ReviewFinalResult]. This state machine
 * writes nothing itself; [ReviewEventWriter] is the seam that persists the
 * result (Review Event + Review State, T11.6/T11.7), and the caller hands it over.
 *
 * [currentLexemeId] pins *which* lexeme the provisional judgement belongs to.
 * The queue answer ("first not-yet-completed id") can change while the detail
 * stage is open — entries re-emitted or a lexeme deleted — so the detail must
 * never be re-derived from the queue alone. [advance] records exactly this id,
 * per the spec's "recorded only on next".
 */
data class ReviewSessionState(
    val queue: ReviewQueueState,
    val stage: ReviewStage = ReviewStage.RECALL,
    val provisionalRating: ReviewRating? = null,
    val currentLexemeId: Long? = null,
    val initialRating: ReviewRating? = null,
) {
    /**
     * A detail stage is only renderable when it knows the *initial* judgement,
     * the current one and the lexeme they belong to. Anything less falls back
     * to recall instead of showing a wrong word to the user — or confirming a
     * judgement that was never made.
     */
    val showsDetail: Boolean
        get() = stage == ReviewStage.DETAIL &&
            initialRating != null &&
            provisionalRating != null &&
            currentLexemeId != null

    /**
     * Applies a judgement made on the recall page to [lexemeId].
     *
     * Recall is the only stage that may enter detail, and the queue is carried
     * over untouched: selecting a rating neither completes the current lexeme
     * nor advances the session. [lexemeId] is the card the user actually read,
     * so later queue/entry emissions cannot rebind the judgement to another
     * word. The value is stored twice on purpose: as [initialRating] (frozen)
     * and as [provisionalRating] (the value a re-rating may still change).
     * Called from detail (a re-rating) this is a no-op: re-rating is a separate
     * seam ([rerate]) that must not also re-bind the lexeme or reset the
     * initial judgement.
     */
    fun selectRating(rating: ReviewRating, lexemeId: Long): ReviewSessionState =
        if (stage == ReviewStage.RECALL) {
            copy(
                stage = ReviewStage.DETAIL,
                initialRating = rating,
                provisionalRating = rating,
                currentLexemeId = lexemeId,
            )
        } else {
            this
        }

    /**
     * Changes the judgement made before the detail was read (`detail → detail`).
     *
     * Only the *provisional* value changes; [stage], [currentLexemeId],
     * [initialRating] and [queue] are carried over as-is, so a re-rating neither
     * completes the current lexeme nor advances the queue and produces no
     * second review event. [initialRating] staying put is what makes the
     * "was the rating changed?" half of the result knowable on "next": [advance]
     * compares it with the provisional value.
     *
     * Outside a renderable detail this is a no-op: recall has no judgement to
     * change, and a half-restored detail (missing initial rating, current
     * rating or lexeme) must not gain one through this seam either.
     */
    fun rerate(rating: ReviewRating): ReviewSessionState =
        if (showsDetail) {
            copy(provisionalRating = rating)
        } else {
            this
        }

    /**
     * Confirms the current judgement and moves on (`detail → recall` or
     * `detail → review home`), the only seam that produces a final result.
     *
     * The spec's "final rating is recorded only on next" lives here: opening the
     * detail, re-rating or exiting never yields a result, so a lexeme is judged
     * exactly once — with the last provisional value the user saw. The result
     * carries [ReviewFinalResult.initialRating] (what the recall page recorded),
     * [ReviewFinalResult.finalRating] (what "next" confirms) and
     * [ReviewFinalResult.wasRerated] — the input [ReviewEventWriter] appends as
     * one event. Response time and the scheduler version are later tickets'
     * additions; "detail opened" is supplied by the writer rather than by this
     * payload, and nothing here is persisted.
     *
     * The current lexeme is marked completed on the queue, so it can never
     * reappear in this session. When something is left, the returned session is
     * a bare recall state for the next lexeme (no stage leftovers, no stale
     * rating, no stale lexeme id); when nothing is left the caller gets
     * [ReviewAdvance.Completed] and should return to the review home. Outside a
     * renderable detail this returns `null` and changes nothing.
     *
     * **This does not write the database.** [ReviewEventWriter] is the seam that
     * persists the returned [ReviewFinalResult] as one Review Event plus the
     * lexeme's Review State; this state machine stays pure so the ordering and
     * the judgement can be tested without a database.
     */
    fun advance(): ReviewAdvance? {
        if (!showsDetail) return null
        val initial = initialRating ?: return null
        val final = provisionalRating ?: return null
        val lexemeId = currentLexemeId ?: return null

        val result = ReviewFinalResult(
            lexemeId = lexemeId,
            initialRating = initial,
            finalRating = final,
        )
        val newQueue = queue.markCompleted(lexemeId)
        return if (newQueue.remaining.isEmpty()) {
            ReviewAdvance.Completed(result)
        } else {
            // A fresh recall state: the stage resets, so both judgement values
            // and the bound lexeme id must reset with it, otherwise a stale
            // rating could be re-confirmed on the next lexeme.
            ReviewAdvance.Next(
                session = ReviewSessionState(queue = newQueue),
                result = result,
            )
        }
    }
}

/**
 * One confirmed judgement: the payload of a single review event.
 *
 * [initialRating] is what the recall page recorded, [finalRating] what "next"
 * confirmed (the same value unless the user re-rated in detail), and
 * [wasRerated] derives that difference once, so no consumer has to compare two
 * enums. [lexemeId] is the lexeme the judgement was made on, not "the queue's
 * next id".
 *
 * Produced in memory by [ReviewSessionState.advance]; [ReviewEventWriter] appends
 * it to the review-event history and updates the lexeme's Review State.
 */
data class ReviewFinalResult(
    val lexemeId: Long,
    val initialRating: ReviewRating,
    val finalRating: ReviewRating,
) {
    /**
     * Whether the judgement changed after the detail was read.
     *
     * Derived, not stored: the two ratings are the only truth, so this value
     * cannot contradict them or be passed in wrong, and the payload keeps
     * exactly the three values an event needs to carry.
     */
    val wasRerated: Boolean
        get() = initialRating != finalRating
}

/**
 * Outcome of [ReviewSessionState.advance].
 *
 * [Next] carries both the confirmed result and the recall state for the next
 * lexeme; [Completed] only carries the result because there is no session left
 * to show — the caller returns to the review home, per the spec's
 * `detail → review home when the queue is complete`.
 */
sealed interface ReviewAdvance {
    data class Next(
        val session: ReviewSessionState,
        val result: ReviewFinalResult,
    ) : ReviewAdvance

    data class Completed(val result: ReviewFinalResult) : ReviewAdvance
}

/**
 * Session-local review queue.
 *
 * [orderedLexemeIds] and [completedIds] are local DB ids valid for this
 * session; the head form `(language, normalizedForm)` only decides this
 * session's ordering, not a durable identity. Saved state restored after a
 * database rebuild is not guaranteed to refer to the same lexemes.
 * [completedIds] is the T11.1 equivalent of the prototype's `state.reviewDone`,
 * so a completed word never reappears in [remaining] or in a queue regenerated
 * during the same session.
 */
data class ReviewQueueState(
    val languageTag: String?,
    val mode: ReviewQueueMode,
    val orderedLexemeIds: List<Long>,
    val completedIds: Set<Long> = emptySet(),
) {
    val remaining: List<Long>
        get() = orderedLexemeIds.filterNot(completedIds::contains)

    val next: Long?
        get() = remaining.firstOrNull()

    fun markCompleted(lexemeId: Long): ReviewQueueState =
        if (lexemeId in completedIds) {
            this
        } else {
            copy(completedIds = completedIds + lexemeId)
        }

    companion object {
        /**
         * Builds a queue from current local DB ids, ordered by head form.
         *
         * SINGLE needs an explicit tag; MIXED is the only way to cross languages
         * and must be requested by the separate mixed-review action. The ids are
         * session-local and not stable across a database rebuild.
         */
        fun fromEntries(
            entries: List<ReviewLexemeEntry>,
            mode: ReviewQueueMode,
            languageTag: String? = null,
            completedIds: Set<Long> = emptySet(),
        ): ReviewQueueState {
            require(mode != ReviewQueueMode.SINGLE || !languageTag.isNullOrBlank()) {
                "SINGLE review queue requires an explicit language tag."
            }
            val selected = if (mode == ReviewQueueMode.SINGLE) {
                entries.filter { it.languageTag == languageTag }
            } else {
                entries
            }
            val ordered = selected
                .filterNot { it.lexemeId in completedIds }
                .sortedWith(
                    compareBy<ReviewLexemeEntry> { it.languageTag }
                        .thenBy { it.normalizedForm }
                        .thenBy { it.lexemeId },
                )
                .map { it.lexemeId }
            return ReviewQueueState(
                languageTag = if (mode == ReviewQueueMode.SINGLE) languageTag else null,
                mode = mode,
                orderedLexemeIds = ordered,
                completedIds = completedIds,
            )
        }
    }
}
