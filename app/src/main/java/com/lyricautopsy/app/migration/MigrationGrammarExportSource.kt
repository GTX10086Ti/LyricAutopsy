package com.lyricautopsy.app.migration

import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.MigrationGrammarExportDao
import com.lyricautopsy.app.data.MigrationGrammarLyricLineExportRow
import com.lyricautopsy.app.grammar.GrammarRequestLine
import com.lyricautopsy.app.grammar.lyricsFingerprint
import com.lyricautopsy.app.grammar.textHash
import javax.inject.Inject

/**
 * Read-only seam for T16.6's export. A UI can request the snapshot without
 * putting a database query in a composable, and no implementation may write.
 */
interface MigrationGrammarExportSource {
    suspend fun snapshot(): MigrationGrammarExportSnapshot
}

/**
 * A grammar layer that cannot be exported honestly: a stored pack whose line or
 * point lost its parent, a hidden marker whose track is gone, or a pack set that
 * fails [MigrationGrammarExport.rejectionReason] (e.g. a point key that does not
 * match its own fields).
 *
 * The reason is learner-facing Chinese, in the same spirit as
 * [MigrationPackageEncode.Rejected]: refusing with an explanation is better than
 * writing a backup that silently drops a hint or a hidden marker.
 */
class MigrationGrammarExportRejection(reason: String) : Exception(reason)

/**
 * Aggregates one transactional Room snapshot into the exported packs.
 *
 * One entry per stored pack — a song with no pack contributes nothing, and no
 * pack is fabricated for it. Lines, points and markers are nested under their
 * pack so a restore takes a pack as a unit and can never attach a hint to another
 * song's lyrics.
 *
 * **Ordering** is fixed and independent of the read order: packs by track UUID,
 * lines by `lineOrder` then `lineKey`, points by `order` then `pointKey`, hidden
 * markers by `lineKey` then `pointKey`. The same library therefore always writes
 * the same bytes, which is what makes the section checksum meaningful. The
 * mapping sorts again even though the DAO already orders, so a change to the DAO
 * cannot silently reshape a backup.
 *
 * **State.** Each pack carries `stateAtExport`, the *observation* of the runtime
 * derivation against the lyrics of that song at this instant. It is computed with
 * [MigrationGrammarExport.deriveState], the same function a reader uses on a
 * decoded package, and it is never used to restore anything: the state after a
 * restore is re-derived by the importing side against its own lyrics.
 *
 * **Read-only.** Only `SELECT`s run, so exporting cannot rewrite a pack, re-point
 * a marker or edit a lyric line. Nothing here recomputes a `pointKey` or a
 * fingerprint that belongs to the pack: both are copied from the rows, and the
 * lyric fingerprint is computed with the shared [lyricsFingerprint] mapping (the
 * same one the import verifies against).
 *
 * A hidden marker whose track exists but which owns no pack is **not** exported
 * and does not block the export: it hides a hint that does not exist, so there is
 * nothing to preserve and nothing is lost — the row stays in the database
 * untouched. A marker whose *track* is gone is counted as an orphan by the DAO
 * and refuses the export, because that row can no longer be attached to anything.
 */
class RoomMigrationGrammarExportSource @Inject constructor(
    private val dao: MigrationGrammarExportDao,
) : MigrationGrammarExportSource {
    override suspend fun snapshot(): MigrationGrammarExportSnapshot {
        val raw = dao.snapshot()

        // A stored line without its pack, or a point without its line, would be
        // dropped by the export's inner joins without a trace, and a marker
        // without its track could never be restored. A partial grammar backup is
        // refused instead of written.
        if (raw.orphanRowCount > 0) {
            throw MigrationGrammarExportRejection(
                "有 ${raw.orphanRowCount} 条 Grammar Pack 数据找不到归属" +
                    "（语法行找不到所属 pack、语法点找不到所属行、或隐藏标记找不到所属歌曲，外键本应避免），" +
                    "为避免导出丢失语法提示与隐藏覆盖，本次导出被拒绝；请修复数据库后重试",
            )
        }

        val linesByTrack = raw.lines.groupBy { it.trackExternalUuid }
        val pointsByLine = raw.points.groupBy { it.trackExternalUuid to it.lineKey }
        val hiddenByTrack = raw.hiddenPoints.groupBy { it.trackExternalUuid }
        val lyricsByTrack = raw.lyricLines.groupBy { it.trackExternalUuid }

        val packs = raw.packs
            .sortedBy { it.trackExternalUuid }
            .map { row ->
                val lines = linesByTrack[row.trackExternalUuid].orEmpty()
                    .sortedWith(compareBy({ it.lineOrder }, { it.lineKey }))
                    .map { line ->
                        ExportedGrammarLine(
                            lineKey = line.lineKey,
                            lineOrder = line.lineOrder,
                            text = line.text,
                            textHash = line.textHash,
                            language = line.language,
                            points = pointsByLine[row.trackExternalUuid to line.lineKey].orEmpty()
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
                val lyrics = lyricsByTrack[row.trackExternalUuid].orEmpty()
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
                    ),
                    lines = lines,
                    hiddenPointKeys = hiddenByTrack[row.trackExternalUuid].orEmpty()
                        .map { hidden ->
                            ExportedHiddenGrammarPoint(
                                lineKey = hidden.lineKey,
                                pointKey = hidden.pointKey,
                            )
                        }
                        .sortedWith(compareBy({ it.lineKey }, { it.pointKey })),
                    // Filled in below: the derivation reads the pack it
                    // describes, so the aggregated pack is the input as well as
                    // the carrier of the observation.
                    stateAtExport = "",
                )
                pack.copy(
                    stateAtExport = MigrationGrammarExport.deriveState(
                        pack = pack,
                        currentLyricsFingerprint = lyrics.fingerprint(),
                        // Only readable lines count as coverage, exactly as the
                        // detail screen does: an invalid-timing line is never
                        // rendered, so it can neither be covered nor be missed.
                        currentLineKeys = lyrics
                            .filter {
                                it.validityState != LyricLineValidityState.INVALID_TIMING.storageKey
                            }
                            .map { it.lineKey }
                            .toSet(),
                    ).name,
                )
            }

        val snapshot = MigrationGrammarExportSnapshot(packs)
        MigrationGrammarExport.rejectionReason(snapshot)
            ?.let { throw MigrationGrammarExportRejection(it) }
        return snapshot
    }

    /**
     * The current lyrics' fingerprint, mapped exactly as `toRequestLines` does:
     * `lineOrder` order, the normalized text as `text`, its SHA-256 and the raw
     * line language (empty when the line carries none).
     *
     * The mapping is repeated here because the DAO projects only the four columns
     * a fingerprint needs rather than whole `LyricLineEntity` rows (whose other
     * columns, such as raw text and timing, play no part in the fingerprint). It
     * must stay identical to the import's mapping, or a pack whose lyrics did not
     * change would be observed as STALE.
     */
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
