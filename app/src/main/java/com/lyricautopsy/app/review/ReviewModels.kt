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
