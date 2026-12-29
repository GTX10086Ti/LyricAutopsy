package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.PronunciationPackDao
import javax.inject.Inject

/** Read-only seam for v4 `pronunciationTargets` flag/note rows. */
interface MigrationPronunciationTargetExportSource {
    suspend fun annotatedTargets(): List<ExportedPronunciationTarget>
}

/** Neutral source for hand-built assemblers that do not supply pronunciation targets. */
object EmptyMigrationPronunciationTargetExportSource : MigrationPronunciationTargetExportSource {
    override suspend fun annotatedTargets(): List<ExportedPronunciationTarget> = emptyList()
}

/**
 * Exports only targets carrying annotation (`flagged` or non-null
 * `readingNote`) with portable owner identity (lexeme external UUID or
 * dictionary source + language + canonical normalized headword). Star/link-only
 * target rows are intentionally omitted so they never overwrite flags.
 */
class RoomMigrationPronunciationTargetExportSource @Inject constructor(
    private val dao: PronunciationPackDao,
) : MigrationPronunciationTargetExportSource {
    override suspend fun annotatedTargets(): List<ExportedPronunciationTarget> =
        dao.annotatedTargetsForExport().map { row ->
            if (row.lexemeId != null && row.lexemeExternalUuid.isNullOrBlank()) {
                throw IllegalStateException("发音目标关联的词条缺少 externalUuid，无法安全导出")
            }
            ExportedPronunciationTarget(
                lexemeExternalUuid = if (row.lexemeId != null) row.lexemeExternalUuid else null,
                dictionarySource = if (row.lexemeId != null) null else row.dictionarySource,
                language = row.language,
                normalizedForm = row.normalizedForm,
                displayForm = row.displayForm,
                flagged = row.flagged,
                readingNote = row.readingNote,
            )
        }.also { rows ->
            MigrationPronunciationTargets.rejectionReason(rows, allowedLexemeUuids = null)
                ?.let { reason -> throw IllegalStateException(reason) }
        }
}
