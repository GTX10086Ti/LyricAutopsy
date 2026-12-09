package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity

/**
 * Every terminal outcome of importing several returned batch documents for one
 * song (T14.11).
 *
 * [Imported] carries the merged pack (so a caller can show how many batches were
 * duplicates or conflicts), the plan and preview it was written from, and the
 * persisted pack id. [NeedsConfirmation] is the metadata-only warning T14.5/T14.9
 * already define: nothing is written until the learner acknowledges it.
 * [Rejected] covers parse, manifest and merge failures — all of which happen
 * before the writer. [Failed] is a write exception after Room has rolled the
 * transaction back; the old pack is still usable (AC4).
 */
sealed interface GrammarPackBatchImportResult {
    /**
     * A successful import. [skippedReasons] lists the files that were **left
     * out but did not fail the import** — a document that could not be parsed,
     * or one [matchManifest] excluded as another song's/revision's. These are
     * "略过的文件" hints for the caller's UI; they are deliberately not mixed
     * into [Rejected], which means nothing was written at all. Empty when every
     * document was used.
     */
    data class Imported(
        val merged: GrammarPackMergeResult.Merged,
        val plan: GrammarPackImportPlan,
        val preview: GrammarPackPreview,
        val packId: Long,
        val writtenLineKeys: List<String>,
        val skippedReasons: List<String> = emptyList(),
    ) : GrammarPackBatchImportResult

    data class NeedsConfirmation(
        val pack: GrammarPack,
        val plan: GrammarPackImportPlan,
        val preview: GrammarPackPreview,
    ) : GrammarPackBatchImportResult

    data class Rejected(val reason: String) : GrammarPackBatchImportResult

    data class Failed(
        val reason: String,
        val cause: Throwable,
        val pack: GrammarPack,
        val plan: GrammarPackImportPlan,
        val preview: GrammarPackPreview,
    ) : GrammarPackBatchImportResult
}

/**
 * Imports the several documents a long song is answered in, as **one** song-level
 * pack and one atomic write (T14.11).
 *
 * The order is parse → per-pack manifest match → merge → T14.9's
 * plan/preview/write path. Each step only narrows the material:
 *
 * 1. **Parse**: each document is read by [GrammarPackParser]. A document that
 *    cannot be read is skipped and its reason recorded; it must not throw away
 *    the batches that did parse, which would force the learner to reimport files
 *    one at a time. If **every** document fails to parse the result is
 *    [GrammarPackBatchImportResult.Rejected] with all reasons joined.
 * 2. **Manifest match**: every parsed pack is checked with [matchManifest]. A
 *    pack that names another song, another lyrics revision or carries an
 *    unusable fingerprint is **excluded** from the merge; the remaining packs are
 *    still attempted, because one wrong file among several is exactly the case
 *    a multi-file import must survive. If nothing remains, the result is
 *    [GrammarPackBatchImportResult.Rejected]. A metadata-only difference
 *    (source fingerprint, primary language) is not an exclusion: the merged pack
 *    goes on to T14.5, which turns it into [NeedsConfirmation] when the learner
 *    has not acknowledged it. Only the first batch's provenance is carried into
 *    the merged manifest ([mergeGrammarPacks] takes the first non-null value),
 *    so a metadata difference declared only by a later batch is not re-surfaced
 *    as a warning; it still never excludes that batch.
 * 3. **Merge**: [mergeGrammarPacks] combines the remaining packs by line key; a
 *    merge rejection is reported as [GrammarPackBatchImportResult.Rejected].
 * 4. **Import once**: the merged pack, re-ordered by the current lyrics, is handed
 *    to the T14.9
 *    [GrammarPackImportCoordinator], so planning, previewing, the
 *    NEEDS_CONFIRMATION stop and the single atomic write are exactly the same
 *    code path a single-pack import uses. A write failure becomes
 *    [GrammarPackBatchImportResult.Failed] and is deliberately **not** retried
 *    or compensated here: Room's transaction already left the previous valid
 *    pack intact, and a second attempt would only risk a double write.
 *
 * The merged pack is song-level: its lines are re-ordered by the **current lyrics
 * order** after the merge, so the preview and the stored pack read the song top
 * to bottom even though the batches were answered separately and regardless of
 * the order the learner handed them in (AC2). This matters because T14.9 stores
 * the pack's document position as `grammar_pack_lines.lineOrder`, so the merge's
 * own first-appearance order would persist a wrong row order whenever a later
 * batch arrived first. A line key that no current row carries sorts last
 * (`Int.MAX_VALUE`) and then by key, so unknown material never lands at line 1.
 * Lines that no returned batch covers stay absent from the pack, which surfaces
 * as `uncoveredCurrentLineCount` in the plan/preview (and as
 * [GrammarPackState.PARTIAL] once stored) rather than as fake hints (AC3).
 */
class GrammarPackBatchImportCoordinator(
    private val writer: GrammarPackAtomicWriter,
    private val trackId: Long,
    private val expectation: GrammarPackExpectation,
    private val currentLines: List<LyricLineEntity>,
) {
    /** Parses each document, merges the accepted ones, then imports once atomically. */
    suspend fun import(
        documents: List<String>,
        metadataWarningsConfirmed: Boolean = false,
    ): GrammarPackBatchImportResult {
        val reasons = ArrayList<String>()
        val parsed = documents.mapNotNull { document ->
            when (val result = GrammarPackParser.parse(document)) {
                is GrammarPackParse.Parsed -> result.pack
                is GrammarPackParse.Rejected -> {
                    reasons += result.reason
                    null
                }
            }
        }
        if (parsed.isEmpty()) {
            return GrammarPackBatchImportResult.Rejected(
                reasons.ifEmpty { listOf("没有可导入的 Grammar Pack") }.joinToString("\n"),
            )
        }

        val matched = parsed.filter { pack ->
            val match = matchManifest(pack.manifest, expectation)
            if (match is GrammarPackManifestMatch.Rejected) {
                reasons += "已排除一份批次：${match.detail}"
                false
            } else {
                true
            }
        }
        if (matched.isEmpty()) {
            return GrammarPackBatchImportResult.Rejected(
                reasons.joinToString("\n").ifEmpty { "没有与本机歌曲匹配的批次" },
            )
        }

        val merged = when (val result = mergeGrammarPacks(matched)) {
            is GrammarPackMergeResult.Merged -> result
            is GrammarPackMergeResult.Rejected ->
                return GrammarPackBatchImportResult.Rejected(
                    (reasons + result.reason).joinToString("\n"),
                )
        }

        // A merged pack is song-level: display and storage order must follow the
        // current lyrics, not the order the learner happened to hand the batches in
        // (T14.9 persists the document position as grammar_pack_lines.lineOrder).
        val lyricOrder = currentLines.mapIndexed { index, line -> line.lineKey to (index + 1) }.toMap()
        val orderedPack = merged.pack.copy(
            lines = merged.pack.lines.sortedWith(
                compareBy({ lyricOrder[it.lineKey] ?: Int.MAX_VALUE }, { it.lineKey }),
            ),
        )

        val single = GrammarPackImportCoordinator(writer, trackId, expectation, currentLines)
        return when (val result = single.import(orderedPack, metadataWarningsConfirmed)) {
            is GrammarPackAtomicImportResult.Imported -> GrammarPackBatchImportResult.Imported(
                merged = merged.copy(pack = orderedPack),
                plan = result.plan,
                preview = result.preview,
                packId = result.packId,
                writtenLineKeys = result.writtenLineKeys,
                // Parse failures and matchManifest exclusions travel with the
                // success so the caller can still say which files were skipped.
                skippedReasons = reasons.toList(),
            )
            is GrammarPackAtomicImportResult.NeedsConfirmation ->
                GrammarPackBatchImportResult.NeedsConfirmation(
                    pack = orderedPack,
                    plan = result.plan,
                    preview = result.preview,
                )
            is GrammarPackAtomicImportResult.Rejected ->
                GrammarPackBatchImportResult.Rejected(result.reason)
            is GrammarPackAtomicImportResult.Failed -> GrammarPackBatchImportResult.Failed(
                reason = result.reason,
                cause = result.cause,
                pack = orderedPack,
                plan = result.plan,
                preview = result.preview,
            )
        }
    }
}
