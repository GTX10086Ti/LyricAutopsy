package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The current scheduling value of one Lexeme — exactly one row per lexeme (T11.7).
 *
 * The primary key **is** `lexemeId`, not a surrogate id: a lexeme reviewed twice,
 * from two songs or from two occurrences in the same song, can only ever update
 * this one row. That is what keeps "one Review State per Lexeme, not one per song
 * or occurrence" true structurally instead of by a convention somewhere in the
 * write path.
 *
 * This table holds the *current* value only; the whole judgement history lives in
 * the append-only `review_events` table. Both rows are written together by
 * [ReviewRecordingDao.record], inside one Room transaction, so the state can
 * never describe a judgement that has no event (or the other way round).
 *
 * [lastRating] stores `ReviewRating.storageKey` of the **final** rating — the one
 * confirmed by "下一词", not the provisional recall-page rating. [lastReviewedAt]
 * is that same confirmation instant, and [dueAt] is when the next review of this
 * lexeme becomes due; it is produced by the scheduler policy and only stored
 * here, never derived in the UI.
 *
 * [reviewCount] is owned by the recording transaction: the writer passes a
 * placeholder 0 and [ReviewRecordingDao.record] replaces it with "previous + 1"
 * after reading the stored row inside the same transaction, so a stale caller can
 * never lose a count. [updatedAt] is the wall clock of that write.
 *
 * How far in the future [dueAt] lies is deliberately **not** decided here: the
 * interval arithmetic lives behind `ReviewSchedulePolicy`'s pure
 * request/decision boundary, T11.8 records the scheduler's algorithm version
 * with each event, and T11.9 makes that boundary replaceable. The FSRS-style
 * ease/interval modelling is therefore absent from this entity.
 *
 * The foreign key cascades on lexeme deletion, exactly like `review_events`.
 */
@Entity(
    tableName = "review_states",
    foreignKeys = [
        ForeignKey(
            entity = LexemeEntity::class,
            parentColumns = ["id"],
            childColumns = ["lexemeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["dueAt"], name = "index_review_states_dueAt"),
    ],
)
data class ReviewStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "lexemeId")
    val lexemeId: Long,
    /** `ReviewRating.storageKey` of the final (confirmed) rating. */
    @ColumnInfo(name = "lastRating")
    val lastRating: String,
    /** Confirmation time of the last review, epoch milliseconds. */
    @ColumnInfo(name = "lastReviewedAt")
    val lastReviewedAt: Long,
    /** When the lexeme becomes due again, epoch milliseconds. */
    @ColumnInfo(name = "dueAt")
    val dueAt: Long,
    /** How many times this lexeme was confirmed; written only by `record`. */
    @ColumnInfo(name = "reviewCount")
    val reviewCount: Int,
    @ColumnInfo(name = "updatedAt")
    val updatedAt: Long,
)
