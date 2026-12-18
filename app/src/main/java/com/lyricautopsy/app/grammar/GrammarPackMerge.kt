package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.grammarPointKey

/**
 * The result of merging several returned pack batches for one song (T14.11).
 *
 * [Merged] is the only success: one song-level pack, plus two counters that
 * describe how much of the returned material was redundant. [Rejected] means
 * the batches cannot be attributed to the same song at all — merging them would
 * mean attaching one song's hints to another's lyrics, so nothing is built.
 */
sealed interface GrammarPackMergeResult {
    /**
     * One pack that represents every accepted batch, in first-appearance order.
     *
     * [duplicateBatches] counts packs that added nothing new and raised **no**
     * conflict (a batch imported twice, or two answers covering the exact same
     * lines/points with the same wording). A batch that only repeats a point
     * with a different explanation is counted in [conflictingBatches] instead,
     * never in both. The hints are de-duplicated, so a repeated batch never
     * doubles a point (AC1); the count is only reported so a caller can say
     * "2 of these 3 files were duplicates".
     *
     * [conflictingBatches] is deliberately **not** a batch count despite its
     * name: it counts point **identities** that appeared again with a
     * **different explanation** (one batch rewording two points adds two), and
     * the name is kept for call-site stability — read it as "conflicting
     * points". The first explanation wins and the conflict does not block the
     * import: the two answers are equally valid hints for the same quote, and
     * dropping the whole song's work over a model rewording one sentence would
     * help nobody. A caller may surface the number as a warning.
     */
    data class Merged(
        val pack: GrammarPack,
        val duplicateBatches: Int,
        val conflictingBatches: Int,
    ) : GrammarPackMergeResult

    /** The batches cannot be merged; [reason] names every conflicting field. */
    data class Rejected(val reason: String) : GrammarPackMergeResult
}

/**
 * Merges returned batches into one pack for a single song (T14.11).
 *
 * The rules are applied in a fixed order, because each one can end the merge:
 *
 * 1. **No batches** → [GrammarPackMergeResult.Rejected]. There is nothing to
 *    build, and returning an empty pack would look like a real (empty) import.
 * 2. **Same song and version or nothing**: every pack must agree on
 *    `trackExternalUuid`, `versionUuid`, `lyricsFingerprint` and
 *    `schemaVersion`. Any disagreement rejects the whole merge and the reason
 *    names every conflicting field, so a learner can see whether the wrong
 *    song's, version's or re-exported file was added between batches. `trackFingerprint` deliberately does **not** participate:
 *    it is the source fingerprint (audio URI plus raw lines with timestamps), so
 *    re-importing the same text with new timestamps would otherwise split one
 *    song's batches. That difference is a metadata warning handled by
 *    [matchManifest] (T14.2), not a merge identity check.
 * 3. **Manifest**: the first pack's manifest is the base. `batchIndex` is
 *    cleared (a merged pack is no longer one batch). `batchTotal` is
 *    **max(the largest `batchTotal` declared by any pack, the number of packs
 *    merged)**: it counts every file handed in, so a batch that declares no
 *    `batchIndex`/`batchTotal` at all is still included instead of being
 *    silently dropped from the total. It is `null` only when **no** pack
 *    declares either field (nothing says how many batches exist).
 *    `primaryLanguage`, `promptVersion`,
 *    `model`, `explanationLanguage` and `generatedAt` take the **first non-null
 *    value** across the packs. If two packs declare different non-null values
 *    (for example two model names), the first is kept and the difference is
 *    ignored: these fields describe provenance, not the song or its hints, so
 *    they must never block a merge that matches on the fingerprints above.
 * 4. **Lines**: grouped by `lineKey`, keeping each key's **first appearance**
 *    order. `text`, `textHash` and `language` take the first non-null value of
 *    that key. A line that only one batch names is still a line of the merged
 *    pack even when it carries no point.
 * 5. **Points**: inside a line, de-duplicated by [grammarPointKey]
 *    (`lineKey` + `type` + `quote` + `order`, the same identity the Room
 *    storage uses). An identical point is kept once. The same identity with a
 *    different `explanation` keeps the **first** explanation and increments
 *    [GrammarPackMergeResult.Merged.conflictingBatches] by one (that counter is
 *    a point-identity count, not a batch count); it does not reject.
 * 6. **Duplicate batches**: a pack that adds no new line and no new point
 *    identity (its material was entirely covered by earlier packs) **and** had
 *    no conflicting point counts once in
 *    [GrammarPackMergeResult.Merged.duplicateBatches] — a batch is either a
 *    duplicate or a conflict, never both. Importing the same
 *    batch twice therefore merges into exactly the same points (AC1), and the
 *    counter explains the repetition.
 * 7. The merged pack keeps the (identical) [GrammarPack.schemaVersion] of the
 *    batches; it is never rewritten to a newer version.
 *
 * Line order is the **first appearance across the packs as passed in**: the merge
 * never re-sorts by `lineKey`, so a caller should pass the packs in ascending
 * `batchIndex` order to keep the merged song reading top to bottom.
 *
 * Pure function: no DAO, no Android, no I/O. A merge that throws cannot leave a
 * partially merged pack anywhere, because nothing is stored until T14.9's
 * atomic writer is given the result.
 */
fun mergeGrammarPacks(packs: List<GrammarPack>): GrammarPackMergeResult {
    if (packs.isEmpty()) {
        return GrammarPackMergeResult.Rejected("没有可合并的 Grammar Pack")
    }
    identityRejection(packs)?.let { return GrammarPackMergeResult.Rejected(it) }

    val lines = LinkedHashMap<String, MutableMergedLine>()
    var duplicateBatches = 0
    var conflictingBatches = 0
    for (pack in packs) {
        var addsNewMaterial = false
        var conflictsInThisPack = 0
        for (line in pack.lines) {
            val mergedLine = lines[line.lineKey] ?: MutableMergedLine(line.lineKey).also {
                lines[line.lineKey] = it
                addsNewMaterial = true
            }
            mergedLine.fillFrom(line)
            for (point in line.points) {
                val key = grammarPointKey(line.lineKey, point.type, point.quote, point.order)
                val existing = mergedLine.points[key]
                when {
                    existing == null -> {
                        mergedLine.points[key] = point
                        addsNewMaterial = true
                    }
                    existing.explanation != point.explanation -> {
                        conflictsInThisPack++
                        conflictingBatches++
                    }
                }
            }
        }
        // A batch is either redundant or conflicting, never both: the conflict
        // is the more precise signal, and double counting one file would make
        // the two counters describe the same batch twice.
        if (!addsNewMaterial && conflictsInThisPack == 0) duplicateBatches++
    }

    return GrammarPackMergeResult.Merged(
        pack = GrammarPack(
            schemaVersion = packs.first().schemaVersion,
            manifest = mergedManifest(packs),
            lines = lines.values.map { it.toLine() },
        ),
        duplicateBatches = duplicateBatches,
        conflictingBatches = conflictingBatches,
    )
}

/**
 * Names every field the batches disagree on, or `null` when they all describe
 * one song. All three fields are checked before returning, so the caller sees
 * *all* the conflicts at once instead of fixing them one re-import at a time.
 */
private fun identityRejection(packs: List<GrammarPack>): String? {
    val problems = buildList {
        val schemaVersions = packs.map { it.schemaVersion }.distinct()
        if (schemaVersions.size > 1) {
            add("schemaVersion 不一致（${schemaVersions.joinToString(" / ")}）")
        }
        val uuids = packs.map { it.manifest.trackExternalUuid }.distinct()
        if (uuids.size > 1) {
            add("trackExternalUuid 不一致（${uuids.joinToString(" / ")}）")
        }
        // Batch identity includes the lyric version: answers for version A and
        // version B of the same Song (identical originals included) must never
        // merge into one pack.
        val versions = packs.map { it.manifest.versionUuid }.distinct()
        if (versions.size > 1) {
            add("versionUuid 不一致（${versions.joinToString(" / ") { it ?: "旧版（无版本）" }}）")
        }
        val fingerprints = packs.map { it.manifest.lyricsFingerprint }.distinct()
        if (fingerprints.size > 1) {
            add("lyricsFingerprint 不一致（${fingerprints.joinToString(" / ")}）")
        }
    }
    if (problems.isEmpty()) return null
    return "批次不属于同一首歌，无法合并：${problems.joinToString("；")}"
}

/**
 * Builds the manifest of the merged pack. Every "first non-null" field is read
 * from the batch order, so the provenance of the merged pack is the provenance
 * of its first answer; a later batch never overwrites what an earlier one said.
 *
 * `batchTotal` is max(the largest declared total, the number of merged packs) —
 * see rule 3 above — so a batch that declares nothing is counted instead of
 * vanishing from the total, and it is `null` only when no pack declares
 * `batchIndex` or `batchTotal`.
 */
private fun mergedManifest(packs: List<GrammarPack>): GrammarPackManifest {
    val declaredTotal = packs.mapNotNull { it.manifest.batchTotal }.maxOrNull()
    val batchIndexes = packs.mapNotNull { it.manifest.batchIndex }.distinct()
    return packs.first().manifest.copy(
        primaryLanguage = packs.firstNotNullOfOrNull { it.manifest.primaryLanguage },
        promptVersion = packs.firstNotNullOfOrNull { it.manifest.promptVersion },
        model = packs.firstNotNullOfOrNull { it.manifest.model },
        explanationLanguage = packs.firstNotNullOfOrNull { it.manifest.explanationLanguage },
        generatedAt = packs.firstNotNullOfOrNull { it.manifest.generatedAt },
        batchIndex = null,
        batchTotal = when {
            declaredTotal != null -> maxOf(declaredTotal, packs.size)
            batchIndexes.isNotEmpty() -> packs.size
            else -> null
        },
    )
}

/** A line being accumulated; first appearance fixes its place, first value wins. */
private class MutableMergedLine(val lineKey: String) {
    var text: String? = null
    var textHash: String? = null
    var language: String? = null
    val points = LinkedHashMap<String, GrammarPoint>()

    fun fillFrom(line: GrammarLine) {
        if (text == null) text = line.text
        if (textHash == null) textHash = line.textHash
        if (language == null) language = line.language
    }

    fun toLine(): GrammarLine = GrammarLine(
        lineKey = lineKey,
        text = text,
        textHash = textHash,
        language = language,
        points = points.values.toList(),
    )
}
