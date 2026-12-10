package com.lyricautopsy.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * One `review_states` row addressed by its lexeme's **stable** UUID.
 *
 * The table's primary key *is* the local `lexemeId`, so this projection is the
 * only way to export it without leaking a row id: the join resolves the stable
 * identity and the local key never leaves the query. `lastRating` is copied
 * verbatim as a `ReviewRating.storageKey`; re-encoding it here would risk
 * relabelling a judgement on a round trip.
 */
data class MigrationReviewStateExportRow(
    @ColumnInfo(name = "lexemeUuid") val lexemeUuid: String,
    @ColumnInfo(name = "lastRating") val lastRating: String,
    @ColumnInfo(name = "lastReviewedAt") val lastReviewedAt: Long,
    @ColumnInfo(name = "dueAt") val dueAt: Long,
    @ColumnInfo(name = "reviewCount") val reviewCount: Int,
    @ColumnInfo(name = "updatedAt") val updatedAt: Long,
)

/**
 * One `review_events` row addressed by its lexeme's stable UUID.
 *
 * The row's own [externalUuid] is the exported identity; the local `id` is used
 * only as the ordering tie-breaker inside [MigrationReviewExportDao.eventRows]
 * and is never projected, so a restore cannot attach a judgement to whatever row
 * happens to take that auto-increment value on another device.
 *
 * [responseTimeMs] is nullable on purpose: `null` means "not measured" and must
 * stay distinguishable from a measured `0`. [schedulerVersion] is copied
 * verbatim, including the frozen `legacy` value that marks pre-T11.8 rows.
 */
data class MigrationReviewEventExportRow(
    @ColumnInfo(name = "lexemeUuid") val lexemeUuid: String,
    @ColumnInfo(name = "externalUuid") val externalUuid: String,
    @ColumnInfo(name = "initialRating") val initialRating: String,
    @ColumnInfo(name = "finalRating") val finalRating: String,
    @ColumnInfo(name = "wasRerated") val wasRerated: Boolean,
    @ColumnInfo(name = "detailOpened") val detailOpened: Boolean,
    @ColumnInfo(name = "occurredAt") val occurredAt: Long,
    @ColumnInfo(name = "responseTimeMs") val responseTimeMs: Long?,
    @ColumnInfo(name = "schedulerVersion") val schedulerVersion: String,
)

/**
 * Raw, read-only snapshot of the whole review layer: the current state and the
 * full append-only history, each row already resolved to a stable lexeme UUID.
 *
 * [orphanRowCount] counts the rows of `review_states` and `review_events` whose
 * `lexemeId` matches no `lexemes` row. The foreign keys should make that
 * impossible, and every such row would be swallowed by the `JOIN lexemes` in
 * [MigrationReviewExportDao.stateRows] / [MigrationReviewExportDao.eventRows] —
 * so the aggregation refuses to export instead of shipping a backup that
 * silently lost a judgement. Zero is the only acceptable value.
 */
data class MigrationReviewRawSnapshot(
    val states: List<MigrationReviewStateExportRow>,
    val events: List<MigrationReviewEventExportRow>,
    val orphanRowCount: Int,
)

/**
 * T16.5's dedicated read-only seam over `review_states` and `review_events`,
 * following the T16.2–T16.4 pattern: a **new DAO** instead of a change to
 * [ReviewStateDao]/[ReviewEventDao]'s existing signatures. Those two only expose
 * `@VisibleForTesting` whole-table reads, which the production export must not
 * borrow, and a later test-facing change there must not be able to reshape a
 * backup.
 *
 * Every statement is `SELECT` only and never writes, so exporting physically
 * cannot reschedule a lexeme or rewrite history. Both reads and the orphan
 * count run inside one Room transaction ([snapshot]) so the exported state and
 * history describe a single point in time — a judgement recorded midway through
 * the export would otherwise land in one query and not the other.
 */
@Dao
interface MigrationReviewExportDao {
    @Query(
        "SELECT l.externalUuid AS lexemeUuid, s.lastRating AS lastRating, " +
            "s.lastReviewedAt AS lastReviewedAt, s.dueAt AS dueAt, " +
            "s.reviewCount AS reviewCount, s.updatedAt AS updatedAt " +
            "FROM review_states s JOIN lexemes l ON l.id = s.lexemeId " +
            "ORDER BY l.externalUuid ASC",
    )
    suspend fun stateRows(): List<MigrationReviewStateExportRow>

    /**
     * The whole history in the order it happened: `occurredAt` first, then the
     * local `id` as a stable tie-breaker so two judgements confirmed in the same
     * millisecond keep their sequence. `id` is used for ordering only and is not
     * projected, so no local row id reaches the package; the exported array order
     * itself carries the sequence.
     */
    @Query(
        "SELECT l.externalUuid AS lexemeUuid, e.externalUuid AS externalUuid, " +
            "e.initialRating AS initialRating, e.finalRating AS finalRating, " +
            "e.wasRerated AS wasRerated, e.detailOpened AS detailOpened, " +
            "e.occurredAt AS occurredAt, e.responseTimeMs AS responseTimeMs, " +
            "e.schedulerVersion AS schedulerVersion " +
            "FROM review_events e JOIN lexemes l ON l.id = e.lexemeId " +
            "ORDER BY e.occurredAt ASC, e.id ASC",
    )
    suspend fun eventRows(): List<MigrationReviewEventExportRow>

    /**
     * Review rows whose lexeme is gone: the sum of the two broken links the
     * `JOIN lexemes` above would otherwise drop. Each sub-count mirrors exactly
     * one of the read queries — same child table, same `lexemeId` join — and
     * `LEFT JOIN ... WHERE l.id IS NULL` is the precise inverse of that inner
     * join, so a lost state or event is counted instead of disappearing.
     */
    @Query(
        "SELECT " +
            "(SELECT COUNT(*) FROM review_states s " +
            "LEFT JOIN lexemes l ON l.id = s.lexemeId WHERE l.id IS NULL) + " +
            "(SELECT COUNT(*) FROM review_events e " +
            "LEFT JOIN lexemes l ON l.id = e.lexemeId WHERE l.id IS NULL)",
    )
    suspend fun orphanRowCount(): Int

    @Transaction
    suspend fun snapshot(): MigrationReviewRawSnapshot = MigrationReviewRawSnapshot(
        states = stateRows(),
        events = eventRows(),
        orphanRowCount = orphanRowCount(),
    )
}
