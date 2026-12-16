package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.GrammarLinePersistence
import com.lyricautopsy.app.data.GrammarPointPersistence
import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * T14.9 acceptance criteria for the orchestration layer.
 *
 * The fake writer records every attempted write and stages a batch in memory,
 * committing it only when all lines succeed. That is the in-memory equivalent
 * of Room's transaction, so these tests can prove both halves of the contract:
 * parse/validation never reach the writer, and a failed write leaves the old
 * points exactly as they were. Real Room rollback is covered by the device test.
 */
class GrammarPackImportCoordinatorTest {
    @Test
    fun `invalid json is rejected without any writer call`() = runBlocking {
        val writer = FakeAtomicWriter()
        val lines = listOf(lyricLine(1, 1, "Hello world"))

        val result = coordinator(writer, lines).import("{not json")

        val rejected = assertResult<GrammarPackAtomicImportResult.Rejected>(result)
        assertTrue(rejected.reason.isNotBlank())
        assertEquals(null, rejected.plan)
        assertEquals(0, writer.calls.size)
        assertTrue(writer.snapshot().isEmpty())
    }

    @Test
    fun `lyrics fingerprint mismatch is rejected without any writer call`() = runBlocking {
        val lines = listOf(lyricLine(1, 1, "Hello world"))
        val writer = FakeAtomicWriter(
            seed = mapOf(
                lines[0].lineKey to listOf(pointPersistence("other", "Hello", 1)),
            ),
        )
        val before = writer.snapshot()
        val pack = packFor(
            lines,
            expectationFor(lines).copy(lyricsFingerprint = OTHER_FINGERPRINT),
        )

        val result = coordinator(writer, lines).import(pack)

        val rejected = assertResult<GrammarPackAtomicImportResult.Rejected>(result)
        assertNotNull(rejected.plan)
        assertEquals(GrammarPackImportDecision.REJECTED, rejected.plan!!.decision)
        assertEquals(0, writer.calls.size)
        assertEquals(before, writer.snapshot())
    }

    @Test
    fun `needs confirmation writes nothing and a confirmed import writes once`() = runBlocking {
        val line = lyricLine(1, 1, "Hello world")
        val lines = listOf(line)
        val writer = FakeAtomicWriter()
        val expectation = expectationFor(lines)
        // A source-fingerprint difference is a warning, not a rejection.
        val pack = packFor(lines, expectation.copy(trackFingerprint = "a-different-source"))

        val unconfirmed = coordinator(writer, lines).import(pack, metadataWarningsConfirmed = false)
        val needsConfirmation =
            assertResult<GrammarPackAtomicImportResult.NeedsConfirmation>(unconfirmed)
        assertEquals(GrammarPackImportDecision.NEEDS_CONFIRMATION, needsConfirmation.plan.decision)
        assertEquals(0, writer.calls.size)

        val confirmed = assertResult<GrammarPackAtomicImportResult.Imported>(
            coordinator(writer, lines).import(pack, metadataWarningsConfirmed = true),
        )
        assertEquals(1, writer.calls.size)
        assertEquals(confirmed.preview.validPointCount, confirmed.writtenPointCount)
        assertEquals(listOf("Hello"), writer.snapshot()[line.lineKey].orEmpty().map { it.quote })
    }

    @Test
    fun `a write failure at the second line rolls back the whole batch`() = runBlocking {
        val first = lyricLine(1, 1, "Hello world")
        val second = lyricLine(2, 2, "Sing it again")
        val lines = listOf(first, second)
        val oldPoints = listOf(pointPersistence("other", "Hello", 1))
        val writer = FakeAtomicWriter(
            seed = mapOf(first.lineKey to oldPoints, second.lineKey to listOf(pointPersistence("modal", "Sing it", 1))),
        )
        val before = writer.snapshot()
        writer.failAtLineIndex = 1
        val pack = packFor(lines, expectationFor(lines))

        val result = coordinator(writer, lines).import(pack)

        val failed = assertResult<GrammarPackAtomicImportResult.Failed>(result)
        assertTrue(failed.cause.message!!.contains("injected"))
        assertEquals(1, writer.calls.size)
        // The first line was staged by the fake DAO, then discarded with the
        // whole transaction: neither provenance nor points are half-written.
        assertEquals(before, writer.snapshot())
        assertEquals(oldPoints, writer.snapshot()[first.lineKey])
    }

    @Test
    fun `a successful parsed import writes exactly the previewed valid points`() = runBlocking {
        val first = lyricLine(1, 1, "Hello world")
        val second = lyricLine(2, 2, "Sing it again")
        val lines = listOf(first, second)
        val writer = FakeAtomicWriter()
        val pack = packFor(
            lines,
            expectationFor(lines),
            listOf(
                packLine(first, listOf(grammarPoint("tense", "Hello", 1), grammarPoint("other", "Goodbye", 2))),
                packLine(second, listOf(grammarPoint("modal", "Sing it", 1))),
            ),
        )

        val result = coordinator(writer, lines).import(packJson(pack))

        val imported = assertResult<GrammarPackAtomicImportResult.Imported>(result)
        assertEquals(1, writer.calls.size)
        assertEquals(2, imported.preview.validPointCount)
        assertEquals(imported.preview.validPointCount, imported.writtenPointCount)
        assertEquals(2, imported.writtenLineCount)
        assertEquals(listOf(first.lineKey, second.lineKey), imported.writtenLineKeys)
        assertEquals(listOf("Hello"), writer.snapshot()[first.lineKey].orEmpty().map { it.quote })
        assertEquals(listOf("Sing it"), writer.snapshot()[second.lineKey].orEmpty().map { it.quote })
    }

    @Test
    fun `a failed attempt can be retried safely with the same coordinator`() = runBlocking {
        val line = lyricLine(1, 1, "Hello world")
        val lines = listOf(line)
        val writer = FakeAtomicWriter()
        val pack = packFor(lines, expectationFor(lines))
        val coordinator = coordinator(writer, lines)
        writer.failAtLineIndex = 0

        val failed = assertResult<GrammarPackAtomicImportResult.Failed>(coordinator.import(pack))
        assertTrue(writer.snapshot().isEmpty())

        writer.failAtLineIndex = null
        val imported = assertResult<GrammarPackAtomicImportResult.Imported>(coordinator.import(pack))

        assertEquals(2, writer.calls.size)
        assertEquals(imported.preview.validPointCount, imported.writtenPointCount)
        assertEquals(listOf("Hello"), writer.snapshot()[line.lineKey].orEmpty().map { it.quote })
        assertEquals(failed.plan.accepted, imported.plan.accepted)
    }

    @Test
    fun `cancellation is rethrown instead of becoming a write failure`() = runBlocking {
        val line = lyricLine(1, 1, "Hello world")
        val lines = listOf(line)
        val writer = FakeAtomicWriter(cancelBeforeWrite = true)
        val pack = packFor(lines, expectationFor(lines))

        var cancellation: CancellationException? = null
        try {
            coordinator(writer, lines).import(pack)
            fail("a cancelled write must surface as CancellationException, not a result")
        } catch (expected: CancellationException) {
            cancellation = expected
        }

        // Cancellation is neither a write failure nor a rejection: the attempt
        // records nothing and the old points are untouched.
        assertEquals("cancelled", cancellation?.message)
        assertEquals(0, writer.calls.size)
        assertTrue(writer.snapshot().isEmpty())
    }

    private fun coordinator(
        writer: FakeAtomicWriter,
        lines: List<LyricLineEntity>,
    ) = GrammarPackImportCoordinator(writer, TRACK_ID, expectationFor(lines), lines)

    private fun expectationFor(lines: List<LyricLineEntity>) = GrammarPackExpectation(
        trackExternalUuid = TRACK_UUID,
        versionUuid = VERSION,
        trackFingerprint = TRACK_FINGERPRINT,
        lyricsFingerprint = lyricsFingerprintOf(lines),
        primaryLanguage = "en",
        targetIsActive = true,
        matchingVersionUuids = setOf(VERSION),
    )

    private fun packFor(
        lines: List<LyricLineEntity>,
        expectation: GrammarPackExpectation,
        packLines: List<GrammarLine> = lines.map { line ->
            packLine(line, listOf(grammarPoint("tense", line.normalizedText.split(" ").first(), 1)))
        },
    ) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = GrammarPackManifest(
            trackExternalUuid = expectation.trackExternalUuid,
            trackFingerprint = expectation.trackFingerprint,
            lyricsFingerprint = expectation.lyricsFingerprint,
            versionUuid = expectation.versionUuid,
            primaryLanguage = expectation.primaryLanguage,
            promptVersion = "prompt-v1",
            model = "model-a",
            explanationLanguage = "zh",
            generatedAt = NOW,
            batchIndex = 1,
            batchTotal = 1,
        ),
        lines = packLines,
    )

    private fun packLine(line: LyricLineEntity, points: List<GrammarPoint>) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = line.language,
        points = points,
    )

    private fun grammarPoint(type: String, quote: String, order: Int) = GrammarPoint(
        type = type,
        quote = quote,
        explanation = "A point about $quote.",
        order = order,
    )

    private fun pointPersistence(type: String, quote: String, order: Int) = GrammarPointPersistence(
        type = type,
        quote = quote,
        explanation = "An older hint about $quote.",
        order = order,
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

    private fun lyricLine(id: Long, order: Int, text: String) = LyricLineEntity(
        lyricLineId = id,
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

    private inline fun <reified T : GrammarPackAtomicImportResult> assertResult(
        result: GrammarPackAtomicImportResult,
    ): T {
        assertTrue("expected ${T::class.simpleName}, got $result", result is T)
        return result as T
    }

    /** In-memory stand-in for one Room transaction, with a full write audit. */
    private class FakeAtomicWriter(
        seed: Map<String, List<GrammarPointPersistence>> = emptyMap(),
        /** Simulates the caller's coroutine being cancelled mid-flight. */
        private val cancelBeforeWrite: Boolean = false,
    ) : GrammarPackAtomicWriter {
        private val committed = LinkedHashMap(seed)
        val calls = ArrayList<List<GrammarLinePersistence>>()
        var failAtLineIndex: Int? = null

        override suspend fun write(
            trackId: Long,
            pack: GrammarPack,
            lines: List<GrammarLinePersistence>,
        ): Long {
            if (cancelBeforeWrite) throw CancellationException("cancelled")
            calls += lines.map { it.copy(points = it.points.toList()) }
            val staged = LinkedHashMap(committed)
            lines.forEachIndexed { index, line ->
                if (index == failAtLineIndex) {
                    throw IllegalStateException("injected write failure at line $index")
                }
                staged[line.lineKey] = line.points.toList()
            }
            committed.clear()
            committed.putAll(staged)
            return PACK_ID
        }

        fun snapshot(): Map<String, List<GrammarPointPersistence>> =
            committed.mapValues { (_, points) -> points.toList() }
    }

    private companion object {
        const val TRACK_ID = 7L
        const val TRACK_UUID = "33333333-1111-2222-3333-444444444444"
        const val VERSION = "aaaa0001-2222-3333-4444-555555555555"
        const val TRACK_FINGERPRINT = "fingerprint-of-coordinator-track"
        const val OTHER_FINGERPRINT =
            "0000000000000000000000000000000000000000000000000000000000000000"
        const val NOW = 1_700_000_000_000L
        const val PACK_ID = 99L
    }
}
