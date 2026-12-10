package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationReviewExportDao
import javax.inject.Inject

/**
 * Read-only seam for T16.5's export. A UI can request the snapshot without
 * putting a database query in a composable, and no implementation may write.
 */
interface MigrationReviewExportSource {
    suspend fun snapshot(): MigrationReviewExportSnapshot
}

/**
 * A review layer that cannot be exported honestly: a state or event whose lexeme
 * no longer exists, two current states claiming the same stable identity, or a
 * row set that fails [MigrationReviewExport.rejectionReason] (e.g. a rating key
 * the app cannot resolve).
 *
 * The reason is learner-facing Chinese, in the same spirit as
 * [MigrationPackageEncode.Rejected]: refusing with an explanation is better than
 * writing a backup that silently drops or relabels a judgement.
 */
class MigrationReviewExportRejection(reason: String) : Exception(reason)

/**
 * Aggregates one transactional Room snapshot into the exported rows.
 *
 * Both tables are exported as they are: one row per existing Review State (a
 * lexeme the learner never reviewed contributes nothing, no state is fabricated)
 * and every event of the append-only history. The two are keyed by the lexeme's
 * `externalUuid`; a lexeme with events but no state is exported rather than
 * dropped, because its history is still the learner's record.
 *
 * Event order is the database's own: the DAO reads `occurredAt` then the local
 * row order, and the mapping keeps that (the mapping re-sorts on the same key as
 * a defensive copy, which guarantees the order even if the DAO's own ordering
 * changes). The sequence therefore
 * survives export as the array order, with no local id written to carry it.
 *
 * No local id survives the mapping: `lexemeId`/`eventId` exist only inside the
 * query that resolves or orders them. Nothing here recomputes `dueAt`,
 * `reviewCount` or a scheduler version.
 */
class RoomMigrationReviewExportSource @Inject constructor(
    private val dao: MigrationReviewExportDao,
) : MigrationReviewExportSource {
    override suspend fun snapshot(): MigrationReviewExportSnapshot {
        val raw = dao.snapshot()

        // A review row whose lexeme is missing would be dropped by the export's
        // `JOIN lexemes` without a trace, so a partial backup is refused instead
        // of being written: a learner's judgement and its scheduling state are
        // not something a backup may quietly lose.
        if (raw.orphanRowCount > 0) {
            throw MigrationReviewExportRejection(
                "有 ${raw.orphanRowCount} 条复习状态 / 复习事件找不到对应词条" +
                    "（外键本应保证不会发生），" +
                    "为避免导出丢失复习记录，本次导出被拒绝；请修复数据库后重试",
            )
        }

        val snapshot = MigrationReviewExportSnapshot(
            states = raw.states.map { row ->
                ExportedReviewState(
                    lexemeUuid = row.lexemeUuid,
                    lastRating = row.lastRating,
                    lastReviewedAt = row.lastReviewedAt,
                    dueAt = row.dueAt,
                    reviewCount = row.reviewCount,
                    updatedAt = row.updatedAt,
                )
            },
            events = raw.events
                .map { row ->
                    ExportedReviewEvent(
                        lexemeUuid = row.lexemeUuid,
                        externalUuid = row.externalUuid,
                        initialRating = row.initialRating,
                        finalRating = row.finalRating,
                        wasRerated = row.wasRerated,
                        detailOpened = row.detailOpened,
                        occurredAt = row.occurredAt,
                        responseTimeMs = row.responseTimeMs,
                        schedulerVersion = row.schedulerVersion,
                    )
                }
                // The DAO already orders by `occurredAt`, id; sorting again on
                // the same key is a defensive copy, so a change to the DAO's
                // ordering cannot silently disturb the event sequence.
                .sortedBy { it.occurredAt },
        )
        MigrationReviewExport.rejectionReason(snapshot)
            ?.let { throw MigrationReviewExportRejection(it) }
        return snapshot
    }
}
