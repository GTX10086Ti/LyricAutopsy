package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPointPersistence
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.11 orchestration rules, using the same in-memory transaction stand-in as
 * T14.9's coordinator test. The writer records every write, so "merged once and
 * written once" and "a failed write calls nothing twice" are directly observable.
 */
class GrammarPackBatchImportCoordinatorTest {
    @Test
    fun `two batch documents merge into one pack and are written once`() = runBlocking {
        val first = lyricLine(1, "Hello world")
        val second = lyricLine(2, "Sing it again")
        val lines = listOf(first, second)
        val writer = FakeAtomicWriter()

        val result = coordinator(writer, lines).import(
            listOf(
                documentFor(lines, batchIndex = 1, batchTotal = 2, packLines = listOf(packLine(first))),
                documentFor(lines, batchIndex = 2, batchTotal = 2, packLines = listOf(packLine(second))),
            ),
        )

        val imported = assertResult<GrammarPackBatchImportResult.Imported>(result)
        assertEquals(1, writer.calls.size)
        assertEquals(2, imported.plan.accepted.size)
        assertEquals(2, imported.preview.validPointCount)
        assertEquals(listOf(first.lineKey, second.lineKey), imported.writtenLineKeys)
        assertEquals(2, imported.merged.pack.manifest.batchTotal)
        assertEquals(2, writer.pointCount())
    }

    @Test
    fun `the same document repeated does not duplicate the written points`() = runBlocking {
        val line = lyricLine(1, "Hello world")
        val lines = listOf(line)
        val document = documentFor(lines, batchIndex = 1, batchTotal = 1, packLines = listOf(packLine(line)))

        val singleWriter = FakeAtomicWriter()
        val single = assertResult<GrammarPackBatchImportResult.Imported>(
            coordinator(singleWriter, lines).import(listOf(document)),
        )

        val repeatedWriter = FakeAtomicWriter()
        val repeated = assertResult<GrammarPackBatchImportResult.Imported>(
            coordinator(repeatedWriter, lines).import(listOf(document, document)),
        )

        assertEquals(1, repeated.merged.duplicateBatches)
        assertEquals(singleWriter.pointCount(), repeatedWriter.pointCount())
        assertEquals(
            single.plan.accepted.sumOf { it.points.size },
            repeated.plan.accepted.sumOf { it.points.size },
        )
    }

    @Test
    fun `one invalid document is skipped while the valid one is imported`() = runBlocking {
        val line = lyricLine(1, "Hello world")
        val lines = listOf(line)
        val writer = FakeAtomicWriter()

        val result = coordinator(writer, lines).import(
            listOf("{not json", documentFor(lines, batchIndex = 1, batchTotal = 2, packLines = listOf(packLine(line)))),
        )

        val imported = assertResult<GrammarPackBatchImportResult.Imported>(result)
        assertEquals(1, writer.calls.size)
        assertEquals(listOf(line.lineKey), imported.writtenLineKeys)
        // The skipped file is explained on the success, not swallowed.
        assertEquals(1, imported.skippedReasons.size)
        assertTrue(imported.skippedReasons.single().isNotBlank())
    }

    @Test
    fun `all documents invalid is rejected without any writer call`() = runBlocking {
        val line = lyricLine(1, "Hello world")
        val writer = FakeAtomicWriter()

        val result = coordinator(writer, listOf(line)).import(listOf("{not json", "[]"))

        assertResult<GrammarPackBatchImportResult.Rejected>(result)
        assertEquals(0, writer.calls.size)
        assertTrue(writer.snapshot().isEmpty())
    }

    @Test
    fun `a write failure is reported once and never retried`() = runBlocking {
        val line = lyricLine(1, "Hello world")
        val lines = listOf(line)
        val writer = FakeAtomicWriter()
        writer.alwaysFail = true

        val result = coordinator(writer, lines).import(
            listOf(documentFor(lines, batchIndex = 1, batchTotal = 1, packLines = listOf(packLine(line)))),
        )

        val failed = assertResult<GrammarPackBatchImportResult.Failed>(result)
        assertTrue(failed.cause.message.orEmpty().contains("injected"))
        assertEquals(1, writer.calls.size)
        assertTrue(writer.snapshot().isEmpty())
    }

    @Test
    fun `a batch for another song is excluded while the matching batches still import`() = runBlocking {
        val mine = lyricLine(1, "Hello world")
        val other = lyricLine(2, "Sing it again")
        val lines = listOf(mine, other)
        val writer = FakeAtomicWriter()

        val result = coordinator(writer, lines).import(
            listOf(
                documentFor(
                    lines,
                    batchIndex = 1,
                    batchTotal = 2,
                    packLines = listOf(packLine(other)),
                    trackExternalUuid = OTHER_TRACK_UUID,
                ),
                documentFor(lines, batchIndex = 2, batchTotal = 2, packLines = listOf(packLine(mine))),
            ),
        )

        val imported = assertResult<GrammarPackBatchImportResult.Imported>(result)
        assertEquals(1, writer.calls.size)
        // Only the matching document's line reached storage.
        assertEquals(listOf(mine.lineKey), writer.snapshot().keys.toList())
        assertEquals(listOf(mine.lineKey), imported.writtenLineKeys)
        assertEquals(1, imported.skippedReasons.size)
        assertTrue(imported.skippedReasons.single().contains("已排除"))
        assertTrue(imported.skippedReasons.single().contains("另一首歌"))
    }

    @Test
    fun `all batches for another song are rejected without a write`() = runBlocking {
        val first = lyricLine(1, "Hello world")
        val second = lyricLine(2, "Sing it again")
        val lines = listOf(first, second)
        val writer = FakeAtomicWriter()

        val result = coordinator(writer, lines).import(
            listOf(
                documentFor(
                    lines,
                    batchIndex = 1,
                    batchTotal = 2,
                    packLines = listOf(packLine(first)),
                    trackExternalUuid = OTHER_TRACK_UUID,
                ),
                documentFor(
                    lines,
                    batchIndex = 2,
                    batchTotal = 2,
                    packLines = listOf(packLine(second)),
                    trackExternalUuid = OTHER_TRACK_UUID,
                ),
            ),
        )

        val rejected = assertResult<GrammarPackBatchImportResult.Rejected>(result)
        assertTrue(rejected.reason.contains("另一首歌"))
        assertEquals(0, writer.calls.size)
        assertTrue(writer.snapshot().isEmpty())
    }

    @Test
    fun `merged lines are written in lyric order even when the batches arrive reversed`() = runBlocking {
        val first = lyricLine(1, "Hello world")
        val second = lyricLine(2, "Sing it again")
        val lines = listOf(first, second)
        val writer = FakeAtomicWriter()

        // Batch 2 is handed in first: merge order would be "second, first".
        val result = coordinator(writer, lines).import(
            listOf(
                documentFor(lines, batchIndex = 2, batchTotal = 2, packLines = listOf(packLine(second))),
                documentFor(lines, batchIndex = 1, batchTotal = 2, packLines = listOf(packLine(first))),
            ),
        )

        val imported = assertResult<GrammarPackBatchImportResult.Imported>(result)
        assertEquals(1, writer.calls.size)
        // Storage order is the current lyric order, not the arrival order.
        assertEquals(listOf(1, 2), writer.calls.single().map { it.lineOrder })
        assertEquals(listOf(first.lineKey, second.lineKey), writer.calls.single().map { it.lineKey })
        assertEquals(listOf(first.lineKey, second.lineKey), imported.merged.pack.lines.map { it.lineKey })
    }

    private fun coordinator(writer: FakeAtomicWriter, lines: List<LyricLineEntity>) =
        GrammarPackBatchImportCoordinator(
            writer = writer,
            trackId = TRACK_ID,
            expectation = GrammarPackExpectation(
                trackExternalUuid = TRACK_UUID,
                versionUuid = VERSION,
                trackFingerprint = TRACK_FINGERPRINT,
                lyricsFingerprint = lyricsFingerprintOf(lines),
                primaryLanguage = "en",
                targetIsActive = true,
                matchingVersionUuids = setOf(VERSION),
            ),
            currentLines = lines,
        )

    private fun documentFor(
        lines: List<LyricLineEntity>,
        batchIndex: Int,
        batchTotal: Int,
        packLines: List<GrammarLine>,
        trackExternalUuid: String = TRACK_UUID,
    ): String = packJson(
        GrammarPack(
            schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
            manifest = GrammarPackManifest(
                trackExternalUuid = trackExternalUuid,
                trackFingerprint = TRACK_FINGERPRINT,
                lyricsFingerprint = lyricsFingerprintOf(lines),
                versionUuid = VERSION,
                primaryLanguage = "en",
                promptVersion = "prompt-v1",
                model = "model-a",
                explanationLanguage = "zh",
                generatedAt = NOW,
                batchIndex = batchIndex,
                batchTotal = batchTotal,
            ),
            lines = packLines,
        ),
    )

    private fun packLine(line: LyricLineEntity) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = line.language,
        points = listOf(
            GrammarPoint(
                type = "tense",
                quote = line.normalizedText.substringBefore(' '),
                explanation = "A point about ${line.normalizedText}.",
                order = 1,
            ),
        ),
    )

    private fun packJson(pack: GrammarPack): String {
        val manifest = pack.manifest
        val lines = pack.lines.joinToString(",\n") { line ->
            """
            |    {
            |      "lineKey": "${line.lineKey}",
            |      "text": "${line.text.orEmpty()}",
            |      "textHash": "${line.textHash.orEmpty()}",
            |      "language": "${line.language.orEmpty()}",
            |      "points": [${line.points.joinToString(", ") { point ->
                """{"type":"${point.type}","quote":"${point.quote}","explanation":"${point.explanation}","order":${point.order}}"""
            }}]
            |    }
            """.trimMargin()
        }
        return """
        {
          "format": "$GRAMMAR_PACK_FORMAT",
          "schemaVersion": ${pack.schemaVersion},
          "manifest": {
            "trackExternalUuid": "${manifest.trackExternalUuid}",
            "versionUuid": "${manifest.versionUuid.orEmpty()}",
            "trackFingerprint": "${manifest.trackFingerprint}",
            "lyricsFingerprint": "${manifest.lyricsFingerprint}",
            "primaryLanguage": "${manifest.primaryLanguage.orEmpty()}",
            "promptVersion": "${manifest.promptVersion.orEmpty()}",
            "model": "${manifest.model.orEmpty()}",
            "explanationLanguage": "${manifest.explanationLanguage.orEmpty()}",
            "generatedAt": ${manifest.generatedAt ?: "null"},
            "batchIndex": ${manifest.batchIndex ?: "null"},
            "batchTotal": ${manifest.batchTotal ?: "null"}
          },
          "lines": [
        $lines
          ]
        }
        """.trimIndent()
    }

    private fun lyricLine(order: Int, text: String) = LyricLineEntity(
        lyricLineId = order.toLong(),
        trackId = TRACK_ID,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of("en", text, 1),
    )

    private inline fun <reified T : GrammarPackBatchImportResult> assertResult(
        result: GrammarPackBatchImportResult,
    ): T {
        assertTrue("expected ${T::class.simpleName}, got $result", result is T)
        return result as T
    }

    /** In-memory stand-in for one Room transaction, with a full write audit. */
    private class FakeAtomicWriter : GrammarPackAtomicWriter {
        private val committed = LinkedHashMap<String, List<GrammarPointPersistence>>()
        val calls = ArrayList<List<GrammarLinePersistence>>()
        var alwaysFail = false

        override suspend fun write(
            trackId: Long,
            pack: GrammarPack,
            lines: List<GrammarLinePersistence>,
        ): Long {
            calls += lines.map { it.copy(points = it.points.toList()) }
            if (alwaysFail) throw IllegalStateException("injected write failure")
            lines.forEach { line -> committed[line.lineKey] = line.points.toList() }
            return PACK_ID
        }

        fun pointCount(): Int = committed.values.sumOf { it.size }

        fun snapshot(): Map<String, List<GrammarPointPersistence>> =
            committed.mapValues { (_, points) -> points.toList() }
    }

    private companion object {
        const val TRACK_ID = 7L
        const val VERSION = "88888888-2222-3333-4444-444444444444"
        const val TRACK_UUID = "88888888-1111-2222-3333-444444444444"
        const val OTHER_TRACK_UUID = "99999999-aaaa-bbbb-cccc-dddddddddddd"
        const val TRACK_FINGERPRINT = "fingerprint-of-batch-track"
        const val NOW = 1_700_000_000_000L
        const val PACK_ID = 99L
    }
}
