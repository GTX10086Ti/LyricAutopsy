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
 * [newCount] is the number of stored lexemes for the tag: until Review State and
 * Review Event tables arrive in T11.7 there is no honest way to know which of
 * them are due. [due] is therefore always 0 and the UI says why; no placeholder
 * scheduling data is fabricated.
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
 * two-character button. The judgement picked here is *provisional*: see
 * [ReviewSessionState.provisionalRating].
 */
enum class ReviewRating(val label: String, val description: String) {
    KNOW("认识", "能回忆起词义"),
    FUZZY("模糊", "见过但记不牢"),
    FORGET("忘记", "想不起词义"),
    ;
}

/**
 * Where the session sits in the spec's `recall → detail` machine.
 *
 * T11.3 only implements `recall → detail`; `detail → detail` (re-rating) is
 * T11.4 and `detail → recall` (next lexeme) is T11.5.
 */
enum class ReviewStage {
    RECALL,
    DETAIL,
    ;
}

/**
 * Session state of the global review: the queue plus the judging stage.
 *
 * [provisionalRating] is deliberately *provisional*: per the spec ("The initial
 * rating is provisional. The final rating is recorded only on next.") the
 * judgement made on the recall page is kept in memory and only becomes a final
 * result when T11.5 records it on "next". T11.3 writes no Review Event and no
 * Review State row, so nothing here touches the database.
 *
 * [currentLexemeId] pins *which* lexeme the provisional judgement belongs to.
 * The queue answer ("first not-yet-completed id") can change while the detail
 * stage is open — entries re-emitted or a lexeme deleted — so the detail must
 * never be re-derived from the queue alone. T11.5 records exactly this id, per
 * the spec's "recorded only on next".
 */
data class ReviewSessionState(
    val queue: ReviewQueueState,
    val stage: ReviewStage = ReviewStage.RECALL,
    val provisionalRating: ReviewRating? = null,
    val currentLexemeId: Long? = null,
) {
    /**
     * A detail stage is only renderable when it knows *both* the judgement and
     * the lexeme it belongs to. Anything less falls back to recall instead of
     * showing a wrong word to the user.
     */
    val showsDetail: Boolean
        get() = stage == ReviewStage.DETAIL &&
            provisionalRating != null &&
            currentLexemeId != null

    /**
     * Applies a judgement made on the recall page to [lexemeId].
     *
     * Recall is the only stage that may enter detail, and the queue is carried
     * over untouched: selecting a rating neither completes the current lexeme
     * nor advances the session. [lexemeId] is the card the user actually read,
     * so later queue/entry emissions cannot rebind the judgement to another
     * word. Called from detail (a re-rating) this is a no-op, because changing
     * the rating after reading the detail belongs to T11.4 and must not be
     * faked here.
     */
    fun selectRating(rating: ReviewRating, lexemeId: Long): ReviewSessionState =
        if (stage == ReviewStage.RECALL) {
            copy(
                stage = ReviewStage.DETAIL,
                provisionalRating = rating,
                currentLexemeId = lexemeId,
            )
        } else {
            this
        }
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
