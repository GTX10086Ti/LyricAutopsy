package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.PronunciationPackDao
import javax.inject.Inject

/** Read-only seam for v4 `pendingPronunciations` export. */
interface MigrationPendingPronunciationExportSource {
    suspend fun pendingRequests(): List<PortablePendingPronunciation>
}

object EmptyMigrationPendingPronunciationExportSource : MigrationPendingPronunciationExportSource {
    override suspend fun pendingRequests(): List<PortablePendingPronunciation> = emptyList()
}

class RoomMigrationPendingPronunciationExportSource @Inject constructor(
    private val dao: PronunciationPackDao,
) : MigrationPendingPronunciationExportSource {
    override suspend fun pendingRequests(): List<PortablePendingPronunciation> =
        dao.pendingExportRows().map { row ->
            if (row.lexemeId != null && row.lexemeExternalUuid.isNullOrBlank()) {
                throw IllegalStateException("待补充发音关联的建议词条缺少 externalUuid，无法安全导出")
            }
            PortablePendingPronunciation(
                requestUuid = row.requestUuid,
                language = row.language,
                selectedText = row.selectedText,
                lexemeExternalUuid = if (row.lexemeId != null) row.lexemeExternalUuid else null,
                trackExternalUuid = row.trackExternalUuid,
                versionUuid = row.versionUuid,
                lineKey = row.lineKey,
                contextText = row.contextText,
                createdAt = row.createdAt,
            )
        }.also { rows ->
            MigrationPendingPronunciations.rejectionReason(rows)
                ?.let { reason -> throw IllegalStateException(reason) }
        }
}
