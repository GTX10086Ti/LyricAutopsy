package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.MigrationUserContentExportDao
import javax.inject.Inject

/**
 * Read-only seam for T16.4's export. A UI can request the snapshot without
 * putting a database query in a composable, and no implementation may write.
 */
interface MigrationUserContentExportSource {
    suspend fun snapshot(): MigrationUserContentExportSnapshot
}

/**
 * A user layer that cannot be exported honestly: two lexemes claiming the same
 * stable identity, a user-content row whose lexeme no longer exists, or a row
 * set that fails [MigrationUserContentExport.rejectionReason] (e.g. a
 * familiarity key the app cannot resolve, which would silently become `UNKNOWN`
 * on restore).
 *
 * The reason is learner-facing Chinese, in the same spirit as
 * [MigrationPackageEncode.Rejected]: refusing with an explanation is better than
 * writing a backup that silently relabels or drops the learner's own work.
 */
class MigrationUserContentExportRejection(reason: String) : Exception(reason)

/**
 * Aggregates one transactional Room snapshot into the exported rows.
 *
 * The aggregation walks the **union** of the three user tables, not the content
 * table alone: a lexeme the learner only tagged, or only corrected, has no
 * `user_lexeme_content` row yet must still appear, otherwise its tag or override
 * would be dropped from the backup. A lexeme with no user content contributes no
 * row at all — no empty row is fabricated.
 *
 * No local id survives the mapping: every row is keyed by `externalUuid`, and the
 * local `lexemeId` exists only inside the query that resolves it. The mapping
 * reads nothing but the three user tables, so no source field can leak into the
 * section or be modified by exporting.
 *
 * Ordering is canonical (UUIDs ascending, tags ascending and de-duplicated,
 * overrides by field) so the same library always yields the same bytes and the
 * same checksum.
 */
class RoomMigrationUserContentExportSource @Inject constructor(
    private val dao: MigrationUserContentExportDao,
) : MigrationUserContentExportSource {
    override suspend fun snapshot(): MigrationUserContentExportSnapshot {
        val raw = dao.snapshot()

        // A user row whose lexeme is missing would be dropped by the export's
        // `JOIN lexemes` without a trace, so a partial backup is refused instead
        // of being written: a note, a tag or a correction the learner typed is
        // not something a backup may quietly lose.
        if (raw.orphanRowCount > 0) {
            throw MigrationUserContentExportRejection(
                "有 ${raw.orphanRowCount} 条用户内容 / 标签 / 覆盖层找不到对应词条" +
                    "（外键本应保证不会发生），" +
                    "为避免导出丢失学习者的数据，本次导出被拒绝；请修复数据库后重试",
            )
        }

        val contentsByUuid = raw.contents.associateBy { it.externalUuid }
        if (contentsByUuid.size != raw.contents.size) {
            throw MigrationUserContentExportRejection(
                "有多个词条共用同一 externalUuid 且各自带用户笔记，" +
                    "合并成一条会丢失其中一份；为避免导出丢数据，本次导出被拒绝",
            )
        }
        val tagsByUuid = raw.tags.groupBy({ it.externalUuid }, { it.name })
        val overridesByUuid = raw.overrides.groupBy { it.externalUuid }

        val uuids = (contentsByUuid.keys + tagsByUuid.keys + overridesByUuid.keys).sorted()
        val snapshot = MigrationUserContentExportSnapshot(
            entries = uuids.map { uuid ->
                val content = contentsByUuid[uuid]
                ExportedUserContent(
                    externalUuid = uuid,
                    note = content?.note,
                    familiarity = content?.familiarity ?: Familiarity.UNKNOWN.storageKey,
                    hidden = content?.hidden ?: false,
                    tags = tagsByUuid[uuid].orEmpty().distinct().sorted(),
                    overrides = overridesByUuid[uuid].orEmpty()
                        .sortedBy { it.field }
                        .map { override ->
                            ExportedUserOverride(
                                field = override.field,
                                value = override.value,
                                updatedAt = override.updatedAt,
                            )
                        },
                    updatedAt = content?.updatedAt,
                )
            },
        )
        MigrationUserContentExport.rejectionReason(snapshot)
            ?.let { throw MigrationUserContentExportRejection(it) }
        return snapshot
    }
}
