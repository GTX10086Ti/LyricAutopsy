package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.MigrationGrammarExportDao
import com.lyricautopsy.app.data.MigrationGrammarLyricLineExportRow
import com.lyricautopsy.app.grammar.GrammarRequestLine
import com.lyricautopsy.app.grammar.lyricsFingerprint
import com.lyricautopsy.app.grammar.textHash
import javax.inject.Inject

/** Read-only seam for the grammar export. */
interface MigrationGrammarExportSource {
    suspend fun snapshot(): MigrationGrammarExportSnapshot
}

/** A grammar layer that cannot be exported honestly (orphan rows, invalid keys). */
class MigrationGrammarExportRejection(reason: String) : Exception(reason)

/**
 * Aggregates one transactional Room snapshot into the exported packs and
 * unbound hidden markers.
 *
 * Packs are grouped by the exact `(trackExternalUuid, versionUuid)` owner
 * pair; lines/points/hidden markers and the lyrics used for state derivation
 * follow the same pair, so two versions of one Song with identical line keys
 * never mix. Hidden markers whose pair owns no pack are exported exactly once
 * in [MigrationGrammarExportSnapshot.unboundMarkers] with their own timestamp,
 * never attached to an unrelated pack and never dropped.
 */
class RoomMigrationGrammarExportSource @Inject constructor(
    private val dao: MigrationGrammarExportDao,
) : MigrationGrammarExportSource {
    override suspend fun snapshot(): MigrationGrammarExportSnapshot {
        val raw = dao.snapshot()

        if (raw.orphanRowCount > 0) {
            throw MigrationGrammarExportRejection(
                "有 ${raw.orphanRowCount} 条 Grammar Pack 数据找不到归属" +
                    "（语法行找不到所属 pack、语法点找不到所属行、或隐藏标记找不到所属歌曲/歌词版本），" +
                    "为避免导出丢失语法提示与隐藏覆盖，本次导出被拒绝；请修复数据库后重试",
            )
        }

        val pairOf = { track: String, version: String -> track to version }
        val linesByScope = raw.lines.groupBy { pairOf(it.trackExternalUuid, it.versionUuid) }
        val pointsByScopeAndLine = raw.points.groupBy {
            Triple(it.trackExternalUuid, it.versionUuid, it.lineKey)
        }
        val hiddenByScope = raw.hiddenPoints.groupBy {
            pairOf(it.trackExternalUuid, it.versionUuid)
        }
        val lyricsByScope = raw.lyricLines.groupBy {
            pairOf(it.trackExternalUuid, it.versionUuid)
        }

        val packs = raw.packs
            .sortedWith(compareBy({ it.trackExternalUuid }, { it.versionUuid }))
            .map { row ->
                val lines = linesByScope[pairOf(row.trackExternalUuid, row.versionUuid)].orEmpty()
                    .sortedWith(compareBy({ it.lineOrder }, { it.lineKey }))
                    .map { line ->
                        ExportedGrammarLine(
                            lineKey = line.lineKey,
                            lineOrder = line.lineOrder,
                            text = line.text,
                            textHash = line.textHash,
                            language = line.language,
                            points = pointsByScopeAndLine[
                                Triple(row.trackExternalUuid, row.versionUuid, line.lineKey)
                            ].orEmpty()
                                .sortedWith(compareBy({ it.order }, { it.pointKey }))
                                .map { point ->
                                    ExportedGrammarPoint(
                                        type = point.type,
                                        quote = point.quote,
                                        explanation = point.explanation,
                                        order = point.order,
                                        pointKey = point.pointKey,
                                    )
                                },
                        )
                    }
                val lyrics = lyricsByScope[pairOf(row.trackExternalUuid, row.versionUuid)].orEmpty()
                val pack = ExportedGrammarPack(
                    metadata = ExportedGrammarPackMetadata(
                        trackExternalUuid = row.trackExternalUuid,
                        schemaVersion = row.schemaVersion,
                        source = row.source,
                        model = row.model,
                        promptVersion = row.promptVersion,
                        explanationLanguage = row.explanationLanguage,
                        lyricsFingerprint = row.lyricsFingerprint,
                        trackFingerprint = row.trackFingerprint,
                        primaryLanguage = row.primaryLanguage,
                        batchIndex = row.batchIndex,
                        batchTotal = row.batchTotal,
                        packGeneratedAt = row.packGeneratedAt,
                        importedAt = row.importedAt,
                        versionUuid = row.versionUuid,
                    ),
                    lines = lines,
                    hiddenPointKeys = hiddenByScope[pairOf(row.trackExternalUuid, row.versionUuid)]
                        .orEmpty()
                        .map { hidden ->
                            ExportedHiddenGrammarPoint(
                                lineKey = hidden.lineKey,
                                pointKey = hidden.pointKey,
                                createdAt = hidden.createdAt,
                            )
                        }
                        .sortedWith(compareBy({ it.lineKey }, { it.pointKey })),
                    stateAtExport = "",
                )
                pack.copy(
                    stateAtExport = MigrationGrammarExport.deriveState(
                        pack = pack,
                        currentLyricsFingerprint = lyrics.fingerprint(),
                        currentLineKeys = lyrics
                            .filter {
                                it.validityState != LyricLineValidityState.INVALID_TIMING.storageKey
                            }
                            .map { it.lineKey }
                            .toSet(),
                    ).name,
                )
            }

        val packScopes = raw.packs.map {
            pairOf(it.trackExternalUuid, it.versionUuid)
        }.toSet()
        val unboundMarkers = raw.hiddenPoints
            .filter { pairOf(it.trackExternalUuid, it.versionUuid) !in packScopes }
            .sortedWith(
                compareBy(
                    { it.trackExternalUuid },
                    { it.versionUuid },
                    { it.lineKey },
                    { it.pointKey },
                ),
            )
            .map { hidden ->
                ExportedUnboundGrammarMarker(
                    trackExternalUuid = hidden.trackExternalUuid,
                    versionUuid = hidden.versionUuid,
                    lineKey = hidden.lineKey,
                    pointKey = hidden.pointKey,
                    createdAt = hidden.createdAt,
                )
            }

        val snapshot = MigrationGrammarExportSnapshot(packs, unboundMarkers)
        MigrationGrammarExport.rejectionReason(snapshot)
            ?.let { throw MigrationGrammarExportRejection(it) }
        return snapshot
    }

    private fun List<MigrationGrammarLyricLineExportRow>.fingerprint(): String =
        lyricsFingerprint(
            sortedBy { it.lineOrder }.map { line ->
                GrammarRequestLine(
                    lineKey = line.lineKey,
                    text = line.normalizedText,
                    textHash = textHash(line.normalizedText),
                    language = line.language ?: "",
                )
            },
        )
}
