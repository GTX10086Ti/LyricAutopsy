package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationPracticeClipExportDao
import javax.inject.Inject

/** Read-only seam for the v2 practice-clip backup section. */
interface MigrationPracticeClipExportSource {
    suspend fun snapshot(): MigrationPracticeClipExportSnapshot
}

/** Default for hand-built unit-test assemblers; production binds the Room source. */
object EmptyPracticeClipExportSource : MigrationPracticeClipExportSource {
    override suspend fun snapshot(): MigrationPracticeClipExportSnapshot =
        MigrationPracticeClipExportSnapshot(emptyList())
}

/** A clip layer that cannot be exported honestly (broken live pointer, duplicates). */
class MigrationPracticeClipExportRejection(reason: String) : Exception(reason)

/**
 * Aggregates one transactional Room snapshot into the exported clip entries.
 * Ordering is canonical (track UUID, creation time, clip UUID) so the same
 * library always writes the same bytes.
 */
class RoomMigrationPracticeClipExportSource @Inject constructor(
    private val dao: MigrationPracticeClipExportDao,
) : MigrationPracticeClipExportSource {
    override suspend fun snapshot(): MigrationPracticeClipExportSnapshot {
        val raw = dao.snapshot()
        if (raw.orphanRowCount > 0) {
            throw MigrationPracticeClipExportRejection(
                "有 ${raw.orphanRowCount} 条练习片段的引用找不到对应歌曲 / 歌词行 / 出现位置" +
                    "（或出现位置不属于片段的歌词行），" +
                    "为避免导出丢失或错置片段，本次导出被拒绝；请修复数据库后重试",
            )
        }
        val snapshot = MigrationPracticeClipExportSnapshot(
            clips = raw.clips
                .sortedWith(
                    compareBy(
                        { it.trackUuid },
                        { it.createdAt },
                        { it.externalUuid },
                    ),
                )
                .map { row ->
                    val attached = row.liveLineVersionUuid != null
                    ExportedPracticeClip(
                        externalUuid = row.externalUuid,
                        trackUuid = row.trackUuid,
                        sourceVersionUuid = row.sourceVersionUuid,
                        lineKey = row.lineKey,
                        lineOrder = row.lineOrder,
                        contextText = row.contextText,
                        utf16Start = row.utf16Start,
                        utf16End = row.utf16End,
                        selectedText = row.selectedText,
                        name = row.name,
                        source = row.source,
                        estimated = row.estimated,
                        startMs = row.startMs,
                        endMs = row.endMs,
                        createdAt = row.createdAt,
                        status = if (attached) {
                            MigrationPracticeClipExport.STATUS_ATTACHED
                        } else {
                            MigrationPracticeClipExport.STATUS_DETACHED
                        },
                        liveLineVersionUuid = row.liveLineVersionUuid,
                        liveLexemeUuid = row.liveLexemeUuid,
                        liveOccurrenceStart = row.liveOccurrenceStart,
                    )
                },
        )
        MigrationPracticeClipExport.rejectionReason(snapshot)
            ?.let { throw MigrationPracticeClipExportRejection(it) }
        return snapshot
    }
}
