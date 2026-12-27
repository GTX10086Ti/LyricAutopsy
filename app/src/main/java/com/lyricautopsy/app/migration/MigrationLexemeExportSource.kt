package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.MigrationLexemeExportDao
import javax.inject.Inject

/**
 * Read-only seam for T16.3's export. A UI can request the snapshot without
 * putting a database query in a composable, and no implementation may write.
 */
interface MigrationLexemeExportSource {
    suspend fun snapshot(): MigrationLexemeExportSnapshot
}

/**
 * A library that cannot be exported honestly: a reference that would not resolve
 * after a merge, a duplicated identity, or a hit that lost its lyric line.
 *
 * The reason is learner-facing Chinese, in the same spirit as
 * [MigrationPackageEncode.Rejected]: refusing with an explanation is better than
 * writing a backup that silently misplaces a word's review history.
 */
class MigrationLexemeExportRejection(reason: String) : Exception(reason)

/**
 * Aggregates one transactional Room snapshot into the exported models.
 *
 * No local id survives the mapping: occurrences carry their lexeme's
 * `externalUuid` and their line's `trackUuid`/`lineKey` instead. The local ids in
 * the raw snapshot exist only to reach those stable keys.
 *
 * Two things are refused rather than papered over:
 * an occurrence whose reference chain (lexeme / lyric line / track) could not
 * be joined — the join would otherwise drop it silently — and any row set that
 * fails [MigrationLexemeExport.rejectionReason].
 */
class RoomMigrationLexemeExportSource @Inject constructor(
    private val dao: MigrationLexemeExportDao,
) : MigrationLexemeExportSource {
    override suspend fun snapshot(): MigrationLexemeExportSnapshot {
        val raw = dao.snapshot()
        if (raw.orphanOccurrenceCount > 0) {
            throw MigrationLexemeExportRejection(
                "有 ${raw.orphanOccurrenceCount} 条出现位置找不到对应的词条 / 歌词行 / 歌曲" +
                    "（外键本应保证不会发生），" +
                    "为避免导出丢失数据，本次导出被拒绝；请修复数据库后重试",
            )
        }
        val snapshot = MigrationLexemeExportSnapshot(
            lexemes = raw.lexemes.map { lexeme ->
                ExportedLexeme(
                    externalUuid = lexeme.externalUuid,
                    language = lexeme.language,
                    normalizedForm = lexeme.normalizedForm,
                    displayForm = lexeme.displayForm,
                    partOfSpeech = lexeme.partOfSpeech,
                    ipa = lexeme.ipa,
                    reading = lexeme.reading,
                    baseMeaning = lexeme.baseMeaning,
                    meaningSource = lexeme.meaningSource,
                    createdAt = lexeme.createdAt,
                    learnerCreated = lexeme.learnerCreated,
                    recallCue = lexeme.recallCue,
                    recognitionDefault = lexeme.recognitionDefault,
                )
            },
            occurrences = raw.occurrences.map { occurrence ->
                ExportedOccurrence(
                    lexemeUuid = occurrence.lexemeUuid,
                    trackUuid = occurrence.trackUuid,
                    lineKey = occurrence.lineKey,
                    versionUuid = occurrence.versionUuid,
                    language = occurrence.language,
                    surface = occurrence.surface,
                    utf16Start = occurrence.utf16Start,
                    utf16End = occurrence.utf16End,
                    contextualMeaning = occurrence.contextualMeaning,
                    provenance = occurrence.provenance,
                    createdAt = occurrence.createdAt,
                    manuallyAssigned = occurrence.manuallyAssigned,
                )
            },
            languagePacks = raw.languagePacks.map { pack ->
                ExportedLanguagePack(
                    language = pack.language,
                    version = pack.version,
                    sizeBytes = pack.sizeBytes,
                    license = pack.license,
                    installationState = pack.installationState,
                    updatedAt = pack.updatedAt,
                )
            },
        )
        MigrationLexemeExport.rejectionReason(snapshot)
            ?.let { throw MigrationLexemeExportRejection(it) }
        return snapshot
    }
}
