package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One confirmed judgement, appended when the learner presses "下一词".
 *
 * The table is **append-only**: the only write path is
 * [ReviewRecordingDao.record] (T11.7, which also updates the lexeme's Review
 * State in the same transaction) and [ReviewEventDao] reads only, so an ordinary
 * update elsewhere in the app cannot rewrite history and a later re-judgement of
 * the same lexeme adds another row instead of replacing the old one. Statistics
 * and future scheduling changes can therefore be reconstructed from the full
 * sequence.
 *
 * [initialRating]/[finalRating] store `ReviewRating.storageKey`; both values and
 * [wasRerated] are kept (the flag is redundant but is what the spec records, and
 * it stays readable even if the rating encoding ever changes). [detailOpened] is
 * independent of the rating pair: the current flow only writes events after the
 * detail page, so it is true today, but a later path that confirms without
 * opening the detail can store false without touching this table.
 *
 * **[occurredAt] is the only timing column that exists.** Response time and the
 * scheduler algorithm version are deliberately absent; T11.8 adds them as new
 * columns rather than this ticket pre-creating empty ones.
 *
 * [externalUuid] is the stable export identity (local `id` is only a row key).
 *
 * The foreign key cascades on lexeme deletion. There is no production lexeme
 * delete path today, but a future lexeme-deletion or migration ticket must
 * decide between `RESTRICT` and a tombstone instead of silently erasing history;
 * this is recorded as a follow-up rather than settled here.
 */
@Entity(
    tableName = "review_events",
    foreignKeys = [
        ForeignKey(
            entity = LexemeEntity::class,
            parentColumns = ["id"],
            childColumns = ["lexemeId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["externalUuid"],
            name = "index_review_events_external_uuid",
            unique = true,
        ),
        Index(value = ["lexemeId"], name = "index_review_events_lexemeId"),
        Index(value = ["occurredAt"], name = "index_review_events_occurredAt"),
    ],
)
data class ReviewEventEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val eventId: Long = 0L,
    @ColumnInfo(name = "externalUuid")
    val externalUuid: String,
    @ColumnInfo(name = "lexemeId")
    val lexemeId: Long,
    /** `ReviewRating.storageKey` picked on the recall page. */
    @ColumnInfo(name = "initialRating")
    val initialRating: String,
    /** `ReviewRating.storageKey` confirmed by "下一词". */
    @ColumnInfo(name = "finalRating")
    val finalRating: String,
    @ColumnInfo(name = "wasRerated")
    val wasRerated: Boolean,
    @ColumnInfo(name = "detailOpened")
    val detailOpened: Boolean,
    /** Wall-clock confirmation time in epoch milliseconds. */
    @ColumnInfo(name = "occurredAt")
    val occurredAt: Long,
)
