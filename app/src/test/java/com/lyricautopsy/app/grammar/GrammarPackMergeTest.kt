package com.lyricautopsy.app.grammar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.11 merge rules, proven on the pure function only: no DAO, no writer.
 *
 * The batches here share the identity fields the merge checks (UUID, lyrics
 * fingerprint, schema version) unless a test deliberately changes one, so each
 * test isolates exactly the rule it names.
 */
class GrammarPackMergeTest {
    @Test
    fun `two different batches merge into one song with the union of lines and points`() {
        val first = pack(
            batchIndex = 1,
            batchTotal = 2,
            lines = listOf(line(LINE_A, point("tense", "Hello", 1))),
        )
        val second = pack(
            batchIndex = 2,
            batchTotal = 2,
            lines = listOf(line(LINE_B, point("modal", "Sing", 1))),
        )

        val merged = assertMerged(mergeGrammarPacks(listOf(first, second)))

        assertEquals(listOf(LINE_A, LINE_B), merged.pack.lines.map { it.lineKey })
        assertEquals(2, merged.pointCount())
        assertEquals(0, merged.duplicateBatches)
        assertEquals(0, merged.conflictingBatches)
        // One merged pack is no longer one batch, but it knows how many there were.
        assertEquals(null, merged.pack.manifest.batchIndex)
        assertEquals(2, merged.pack.manifest.batchTotal)
    }

    @Test
    fun `the same batch imported twice does not duplicate points`() {
        val batch = pack(
            batchIndex = 1,
            lines = listOf(
                line(LINE_A, point("tense", "Hello", 1), point("article", "world", 2)),
                line(LINE_B, point("modal", "Sing", 1)),
            ),
        )

        val merged = assertMerged(mergeGrammarPacks(listOf(batch, batch)))

        assertEquals(3, merged.pointCount())
        assertEquals(2, merged.pack.lines.size)
        assertEquals(1, merged.duplicateBatches)
        assertEquals(0, merged.conflictingBatches)
    }

    @Test
    fun `a line named by two batches keeps the points of both`() {
        val first = pack(
            batchIndex = 1,
            lines = listOf(line(LINE_A, point("tense", "Hello", 1))),
        )
        val second = pack(
            batchIndex = 2,
            lines = listOf(line(LINE_A, point("article", "world", 2))),
        )

        val merged = assertMerged(mergeGrammarPacks(listOf(first, second)))

        val mergedLine = merged.pack.lines.single()
        assertEquals(LINE_A, mergedLine.lineKey)
        assertEquals(listOf("Hello", "world"), mergedLine.points.map { it.quote })
        assertEquals(listOf(1, 2), mergedLine.points.map { it.order })
    }

    @Test
    fun `an identical point identity appears only once`() {
        val shared = point("tense", "Hello", 1, explanation = "Same explanation.")
        val first = pack(batchIndex = 1, lines = listOf(line(LINE_A, shared)))
        val second = pack(batchIndex = 2, lines = listOf(line(LINE_A, shared)))

        val merged = assertMerged(mergeGrammarPacks(listOf(first, second)))

        assertEquals(1, merged.pointCount())
        assertEquals(1, merged.duplicateBatches)
    }

    @Test
    fun `a conflicting explanation keeps the first and counts the conflict`() {
        val first = pack(
            batchIndex = 1,
            lines = listOf(line(LINE_A, point("tense", "Hello", 1, explanation = "First wording."))),
        )
        val second = pack(
            batchIndex = 2,
            lines = listOf(line(LINE_A, point("tense", "Hello", 1, explanation = "Second wording."))),
        )

        val merged = assertMerged(mergeGrammarPacks(listOf(first, second)))

        assertEquals(1, merged.pointCount())
        assertEquals("First wording.", merged.pack.lines.single().points.single().explanation)
        assertEquals(1, merged.conflictingBatches)
        // A conflicting batch is not also a duplicate: the two counters never
        // describe the same file.
        assertEquals(0, merged.duplicateBatches)
    }

    @Test
    fun `a batch without an index is still counted in batchTotal`() {
        val first = pack(batchIndex = 1, lines = listOf(line(LINE_A, point("tense", "Hello", 1))))
        val second = pack(batchIndex = 2, lines = listOf(line(LINE_B, point("modal", "Sing", 1))))
        val third = pack(lines = listOf(line(LINE_C, point("article", "Third", 1))))

        val merged = assertMerged(mergeGrammarPacks(listOf(first, second, third)))

        // 1 and 2 declare no total, the third declares no index at all: all
        // three files are still counted instead of the null one being dropped.
        assertEquals(3, merged.pack.manifest.batchTotal)
        assertEquals(null, merged.pack.manifest.batchIndex)
    }

    @Test
    fun `packs with no batch fields keep a null batchTotal`() {
        val first = pack(lines = listOf(line(LINE_A, point("tense", "Hello", 1))))
        val second = pack(lines = listOf(line(LINE_B, point("modal", "Sing", 1))))

        val merged = assertMerged(mergeGrammarPacks(listOf(first, second)))

        // Nothing claims to know how many batches the song was split into.
        assertEquals(null, merged.pack.manifest.batchTotal)
    }

    @Test
    fun `a different trackExternalUuid rejects the merge`() {
        val first = pack(lines = listOf(line(LINE_A, point("tense", "Hello", 1))))
        val second = pack(uuid = OTHER_UUID, lines = listOf(line(LINE_B)))

        val rejected = assertRejected(mergeGrammarPacks(listOf(first, second)))

        assertTrue(rejected.reason.contains("trackExternalUuid"))
        assertTrue(rejected.reason.contains(UUID))
        assertTrue(rejected.reason.contains(OTHER_UUID))
    }

    @Test
    fun `a different lyricsFingerprint rejects the merge`() {
        val first = pack(lines = listOf(line(LINE_A)))
        val second = pack(lyricsFingerprint = OTHER_FINGERPRINT, lines = listOf(line(LINE_B)))

        val rejected = assertRejected(mergeGrammarPacks(listOf(first, second)))

        assertTrue(rejected.reason.contains("lyricsFingerprint"))
    }

    @Test
    fun `a different schemaVersion rejects the merge`() {
        val first = pack(lines = listOf(line(LINE_A)))
        val second = pack(schemaVersion = 3, lines = listOf(line(LINE_B)))

        val rejected = assertRejected(mergeGrammarPacks(listOf(first, second)))

        assertTrue(rejected.reason.contains("schemaVersion"))
    }

    @Test
    fun `a different trackFingerprint still merges because it is metadata`() {
        val first = pack(trackFingerprint = "source-a", lines = listOf(line(LINE_A, point("tense", "Hello", 1))))
        val second = pack(trackFingerprint = "source-b", lines = listOf(line(LINE_B, point("modal", "Sing", 1))))

        val merged = assertMerged(mergeGrammarPacks(listOf(first, second)))

        assertEquals(2, merged.pointCount())
        assertEquals("source-a", merged.pack.manifest.trackFingerprint)
    }

    @Test
    fun `an empty list is rejected`() {
        val rejected = assertRejected(mergeGrammarPacks(emptyList()))

        assertTrue(rejected.reason.isNotBlank())
    }

    @Test
    fun `a single batch keeps its content unchanged`() {
        val batch = pack(
            batchIndex = 1,
            lines = listOf(
                line(LINE_A, point("tense", "Hello", 1)),
                line(LINE_B, point("modal", "Sing", 1), point("article", "it", 2)),
            ),
        )

        val merged = assertMerged(mergeGrammarPacks(listOf(batch)))

        assertEquals(batch.lines, merged.pack.lines)
        assertEquals(0, merged.duplicateBatches)
        assertEquals(0, merged.conflictingBatches)
    }

    private fun GrammarPackMergeResult.Merged.pointCount(): Int =
        pack.lines.sumOf { it.points.size }

    private fun assertMerged(result: GrammarPackMergeResult): GrammarPackMergeResult.Merged {
        assertTrue("expected a merged pack, got $result", result is GrammarPackMergeResult.Merged)
        return result as GrammarPackMergeResult.Merged
    }

    private fun assertRejected(result: GrammarPackMergeResult): GrammarPackMergeResult.Rejected {
        assertTrue("expected a rejection, got $result", result is GrammarPackMergeResult.Rejected)
        return result as GrammarPackMergeResult.Rejected
    }

    private fun pack(
        batchIndex: Int? = null,
        batchTotal: Int? = null,
        uuid: String = UUID,
        lyricsFingerprint: String = LYRICS_FINGERPRINT,
        trackFingerprint: String = TRACK_FINGERPRINT,
        schemaVersion: Int = GRAMMAR_PACK_SCHEMA_VERSION,
        versionUuid: String? = VERSION,
        model: String? = "model-a",
        primaryLanguage: String? = "en",
        lines: List<GrammarLine>,
    ) = GrammarPack(
        schemaVersion = schemaVersion,
        manifest = GrammarPackManifest(
            trackExternalUuid = uuid,
            trackFingerprint = trackFingerprint,
            lyricsFingerprint = lyricsFingerprint,
            versionUuid = versionUuid,
            primaryLanguage = primaryLanguage,
            promptVersion = "prompt-v1",
            model = model,
            explanationLanguage = "zh",
            generatedAt = NOW,
            batchIndex = batchIndex,
            batchTotal = batchTotal,
        ),
        lines = lines,
    )

    private fun line(lineKey: String, vararg points: GrammarPoint) = GrammarLine(
        lineKey = lineKey,
        text = lineKey.trimStart('|').substringBefore('|'),
        textHash = textHash(lineKey),
        language = "en",
        points = points.toList(),
    )

    private fun point(
        type: String,
        quote: String,
        order: Int,
        explanation: String = "A point about $quote.",
    ) = GrammarPoint(type = type, quote = quote, explanation = explanation, order = order)

    private companion object {
        const val NOW = 1_700_000_000_000L
        const val UUID = "66666666-1111-2222-3333-444444444444"
        const val VERSION = "eeee0001-2222-3333-4444-555555555555"
        const val OTHER_UUID = "77777777-1111-2222-3333-444444444444"
        const val TRACK_FINGERPRINT = "fingerprint-of-merge-track"
        const val LYRICS_FINGERPRINT =
            "1111111111111111111111111111111111111111111111111111111111111111"
        const val OTHER_FINGERPRINT =
            "2222222222222222222222222222222222222222222222222222222222222222"
        const val LINE_A = "en|Hello world|1"
        const val LINE_B = "en|Sing it again|1"
        const val LINE_C = "en|Third line|1"
    }
}
