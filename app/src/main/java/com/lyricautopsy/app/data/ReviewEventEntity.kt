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
 * **[occurredAt] is when the judgement was confirmed, not how long it took.**
 * T11.8 adds [responseTimeMs] (recall shown → first rating) and
 * [schedulerVersion] (which algorithm produced the Review State's `dueAt`) as
 * two more columns rather than deriving them: the first is a measurement the
 * screen takes once and cannot be reconstructed afterwards, the second must
 * survive an algorithm swap verbatim.
 *
 * [schedulerVersion] has no Kotlin default, so every insert site has to state
 * which algorithm scheduled the row. Only the column's SQL default fills it in
 * silently: `MIGRATION_9_10` backfills rows that predate the column, and a write
 * path that bypasses this entity (raw SQL, an import) gets the same
 * [LEGACY_SCHEDULER_VERSION] verdict instead of an empty string —
 * `ReviewEventMigrationTest` pins both.
 * [responseTimeMs] is nullable because a
 * judgement can be recorded without a measured response time (legacy rows, or a
 * session restored without a display instant), and "not measured" must not be
 * confused with "measured 0 ms".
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
    /** T11.8: recall-shown → first-rating, in milliseconds; null if not measured. */
    @ColumnInfo(name = "responseTimeMs")
    val responseTimeMs: Long? = null,
    /**
     * T11.8/T11.9: `ReviewScheduleDecision.version` of the algorithm that
     * scheduled this judgement. [LEGACY_SCHEDULER_VERSION] marks rows that predate
     * the column.
     */
    @ColumnInfo(name = "schedulerVersion", defaultValue = LEGACY_SCHEDULER_VERSION_SQL)
    val schedulerVersion: String,
)

/**
 * `schedulerVersion` stored by events that predate the column (T11.8).
 *
 * Frozen history: `MIGRATION_9_10` writes exactly this value into every existing
 * row and the column default is the same string, so it must never be renamed.
 * No scheduler may use it as its own decision version: it means
 * "scheduled by an algorithm that never recorded itself", not "the current one".
 */
const val LEGACY_SCHEDULER_VERSION = "legacy"

/** [LEGACY_SCHEDULER_VERSION] as Room needs it in a column default: quoted. */
private const val LEGACY_SCHEDULER_VERSION_SQL = "'$LEGACY_SCHEDULER_VERSION'"
