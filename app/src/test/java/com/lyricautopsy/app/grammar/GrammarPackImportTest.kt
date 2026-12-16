package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.7 acceptance criteria against a real (in-memory) writable sink.
 *
 * The plan and preview here are not hand-built: they come from
 * [planGrammarPackImport] and [buildGrammarPackPreview] over real lyric rows, so
 * "result matches the preview" compares two independent products of the same
 * pack. [InMemoryGrammarPackSink] is a real sink — it stores points and records
 * every whole-line replacement — which is what lets these tests prove that a
 * skipped line is never touched, not merely absent from the result object.
 */
class GrammarPackImportTest {
    @Test
    fun `ready plan imports valid lines and reports them in preview order`() = runBlocking {
        val first = lyricLine(1, 1, "Hello world")
        val second = lyricLine(2, 2, "Sing it again")
        val lines = listOf(first, second)
        val pack = packFor(
            listOf(
                packLine(first, listOf(point("Hello", 1))),
                packLine(
                    second,
                    listOf(point("Sing it", 1), point("again", 2)),
                ),
            ),
            expectationFor(lines),
        )
        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, false)
        val preview = buildGrammarPackPreview(plan, lines)
        val sink = InMemoryGrammarPackSink()
        val session = GrammarPackImportSession(plan, preview, TRACK_ID)

        // AC2: a READY plan can be confirmed, and the session allows it.
        assertTrue(session.canImport)
        val result = session.confirm(sink)

        assertEquals(2, result.writtenLineCount)
        assertEquals(3, result.writtenPointCount)
        assertEquals(listOf(first.lineKey, second.lineKey), result.writtenLineKeys)
        assertEquals(
            listOf("Hello"),
            sink.pointsFor(TRACK_ID)[first.lineKey].orEmpty().map { it.quote },
        )
        assertEquals(
            listOf("Sing it", "again"),
            sink.pointsFor(TRACK_ID)[second.lineKey].orEmpty().map { it.quote },
        )
        assertEquals(
            listOf(first.lineKey, second.lineKey),
            sink.replacements.map { it.lineKey },
        )
    }

    @Test
    fun `invalid line keeps its old hints and never receives a replacement`() = runBlocking {
        val valid = lyricLine(1, 1, "Hello world")
        val stale = lyricLine(2, 2, "Sing it again")
        val lines = listOf(valid, stale)
        val pack = packFor(
            listOf(
                packLine(valid, listOf(point("Hello", 1))),
                // The pack thinks this line said something else: the whole line
                // is skipped even though its point itself looks well-formed.
                packLine(stale, listOf(point("Sing it", 1)), hash = textHash("Sing it again, edited")),
            ),
            expectationFor(lines),
        )
        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, false)
        val oldHints = listOf(
            StoredGrammarPoint(stale.lineKey, "modal", "Sing", "An older hint.", 1),
        )
        val sink = InMemoryGrammarPackSink(mapOf(stale.lineKey to oldHints))
        val before = sink.snapshot()

        val result = GrammarPackImportSession(plan, buildGrammarPackPreview(plan, lines), TRACK_ID)
            .confirm(sink)

        // AC1: the skipped line's existing hints are byte-for-byte unchanged.
        assertEquals(GrammarPackLineErrorReason.TEXT_MISMATCH, plan.skippedLines.single().reason)
        assertEquals(oldHints, sink.pointsFor(TRACK_ID)[stale.lineKey])
        assertEquals(before[TRACK_ID]!![stale.lineKey], sink.snapshot()[TRACK_ID]!![stale.lineKey])
        // …and the reason is that no write was attempted for that line at all.
        assertFalse(sink.replacements.any { it.lineKey == stale.lineKey })
        assertEquals(listOf(valid.lineKey), result.writtenLineKeys)
        assertEquals(listOf("Hello"), sink.pointsFor(TRACK_ID)[valid.lineKey].orEmpty().map { it.quote })
    }

    @Test
    fun `a mixed line writes only the valid point and matches the preview`() = runBlocking {
        val line = lyricLine(1, 1, "Hello world")
        val lines = listOf(line)
        val valid = point("Hello", 1, type = "Tense", explanation = "  Kept verbatim. ")
        val invalid = point("Goodbye", 2, explanation = "Not in the line.")
        val pack = packFor(listOf(packLine(line, listOf(valid, invalid))), expectationFor(lines))
        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, false)
        val preview = buildGrammarPackPreview(plan, lines)
        val sink = InMemoryGrammarPackSink()

        val result = GrammarPackImportSession(plan, preview, TRACK_ID).confirm(sink)

        val previewPoints = preview.lines.single().acceptedPoints
        val stored = sink.pointsFor(TRACK_ID)[line.lineKey].orEmpty()
        // AC3: every stored field comes from the accepted preview point, with
        // no trimming or case-folding of the author's original values.
        assertEquals(
            previewPoints.map { listOf(it.type, it.quote, it.explanation, it.order) },
            stored.map { listOf(it.type, it.quote, it.explanation, it.order) },
        )
        assertEquals(listOf(line.lineKey), stored.map { it.lineKey })
        assertEquals(1, result.writtenPointCount)
        assertFalse(stored.any { it.quote == invalid.quote })
        assertEquals(1, preview.invalidPointCount)
        assertEquals(listOf(line.lineKey), sink.replacements.map { it.lineKey })
    }

    @Test
    fun `result counts agree with the preview counts and covered lines`() = runBlocking {
        val first = lyricLine(1, 1, "Hello world")
        val second = lyricLine(2, 2, "Sing it again")
        val third = lyricLine(3, 3, "Fade to black")
        val lines = listOf(first, second, third)
        val pack = packFor(
            listOf(
                packLine(first, listOf(point("Hello", 1))),
                packLine(
                    second,
                    listOf(point("Sing it", 1), point("Goodbye", 2)),
                ),
                packLine(third, listOf(point("Fade", 1), point("black", 2))),
            ),
            expectationFor(lines),
        )
        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, false)
        val preview = buildGrammarPackPreview(plan, lines)
        val sink = InMemoryGrammarPackSink()

        val result = GrammarPackImportSession(plan, preview, TRACK_ID).confirm(sink)

        // AC3: the approved counts and the actual write are the same numbers.
        assertEquals(preview.validPointCount, result.writtenPointCount)
        assertEquals(preview.lines.count { it.acceptedPoints.isNotEmpty() }, result.writtenLineCount)
        assertEquals(
            preview.lines.filter { it.acceptedPoints.isNotEmpty() }.map { it.lineKey },
            result.writtenLineKeys,
        )
        assertEquals(4, preview.validPointCount)
        assertEquals(1, preview.invalidPointCount)
        assertEquals(3, sink.replacements.size)
    }

    @Test
    fun `result matches the preview when pack lines are out of order`() = runBlocking {
        val first = lyricLine(1, 1, "Hello world")
        val second = lyricLine(2, 2, "Sing it again")
        val third = lyricLine(3, 3, "Fade to black")
        val lines = listOf(first, second, third)
        // The pack addresses lines 3/1/2 while lineOrder is 1/2/3: writes stay
        // in pack order, but the report must read like the preview.
        val pack = packFor(
            listOf(
                packLine(third, listOf(point("Fade", 1), point("black", 2))),
                packLine(first, listOf(point("Hello", 1))),
                packLine(second, listOf(point("Sing it", 1), point("Goodbye", 2))),
            ),
            expectationFor(lines),
        )
        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, false)
        val preview = buildGrammarPackPreview(plan, lines)
        val sink = InMemoryGrammarPackSink()

        val result = GrammarPackImportSession(plan, preview, TRACK_ID).confirm(sink)

        assertEquals(
            listOf(third.lineKey, first.lineKey, second.lineKey),
            plan.accepted.map { it.lineKey },
        )
        assertEquals(
            preview.lines.filter { it.acceptedPoints.isNotEmpty() }.map { it.lineKey },
            result.writtenLineKeys,
        )
        assertEquals(listOf(first.lineKey, second.lineKey, third.lineKey), result.writtenLineKeys)
        assertEquals(3, result.writtenLineCount)
        assertEquals(preview.validPointCount, result.writtenPointCount)
        assertEquals(4, result.writtenPointCount)
        // Only the report is sorted: the sink still sees pack order.
        assertEquals(
            listOf(third.lineKey, first.lineKey, second.lineKey),
            sink.replacements.map { it.lineKey },
        )
    }

    @Test
    fun `needs confirmation is not importable and writes nothing`() = runBlocking {
        val line = lyricLine(1, 1, "Hello world")
        val lines = listOf(line)
        val expectation = expectationFor(lines)
        val pack = packFor(
            listOf(packLine(line, listOf(point("Hello", 1)))),
            expectation,
            manifestTrackFingerprint = "a-different-source",
        )
        val plan = planGrammarPackImport(pack, expectation, lines, false)
        val oldHints = listOf(StoredGrammarPoint(line.lineKey, "other", "Hello", "Old hint.", 1))
        val sink = InMemoryGrammarPackSink(mapOf(line.lineKey to oldHints))
        val before = sink.snapshot()
        val session = GrammarPackImportSession(plan, buildGrammarPackPreview(plan, lines), TRACK_ID)

        assertFalse(session.canImport)
        assertEquals(GrammarPackImportResult.EMPTY, session.confirm(sink))

        assertEquals(before, sink.snapshot())
        assertTrue(sink.replacements.isEmpty())
    }

    @Test
    fun `rejected plan leaves existing data untouched`() = runBlocking {
        val line = lyricLine(1, 1, "Hello world")
        val lines = listOf(line)
        val packExpectation = expectationFor(lines).copy(lyricsFingerprint = OTHER_FINGERPRINT)
        val pack = packFor(listOf(packLine(line, listOf(point("Hello", 1)))), packExpectation)
        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, true)
        val oldHints = listOf(StoredGrammarPoint(line.lineKey, "other", "Hello", "Old hint.", 1))
        val sink = InMemoryGrammarPackSink(mapOf(line.lineKey to oldHints))
        val before = sink.snapshot()
        val session = GrammarPackImportSession(plan, buildGrammarPackPreview(plan, lines), TRACK_ID)

        assertEquals(GrammarPackImportDecision.REJECTED, plan.decision)
        assertFalse(session.canImport)
        assertEquals(GrammarPackImportResult.EMPTY, session.confirm(sink))

        assertEquals(before, sink.snapshot())
        assertTrue(sink.replacements.isEmpty())
    }

    @Test
    fun `cancel is not calling confirm and changes nothing`() = runBlocking {
        val line = lyricLine(1, 1, "Hello world")
        val lines = listOf(line)
        val pack = packFor(listOf(packLine(line, listOf(point("Hello", 1)))), expectationFor(lines))
        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, false)
        val oldHints = listOf(StoredGrammarPoint(line.lineKey, "other", "Hello", "Old hint.", 1))
        val sink = InMemoryGrammarPackSink(mapOf(line.lineKey to oldHints))
        val before = sink.snapshot()

        // AC4: constructing (and then discarding) the session IS cancel. No
        // confirm call is made, so there is no sink call of any kind.
        GrammarPackImportSession(plan, buildGrammarPackPreview(plan, lines), TRACK_ID)

        assertEquals(before, sink.snapshot())
        assertTrue(sink.replacements.isEmpty())
    }

    @Test
    fun `confirming twice is idempotent because each line is replaced whole`() = runBlocking {
        val first = lyricLine(1, 1, "Hello world")
        val second = lyricLine(2, 2, "Sing it again")
        val lines = listOf(first, second)
        val pack = packFor(
            listOf(
                packLine(first, listOf(point("Hello", 1))),
                packLine(second, listOf(point("Sing it", 1), point("again", 2))),
            ),
            expectationFor(lines),
        )
        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, false)
        val session = GrammarPackImportSession(plan, buildGrammarPackPreview(plan, lines), TRACK_ID)
        val sink = InMemoryGrammarPackSink(
            // Pre-existing points on an accepted line must disappear: this is
            // replacement, not accumulation.
            mapOf(first.lineKey to listOf(StoredGrammarPoint(first.lineKey, "other", "old", "Old hint.", 1))),
        )

        val firstResult = session.confirm(sink)
        val firstSnapshot = sink.snapshot()
        val secondResult = session.confirm(sink)

        assertEquals(firstResult, secondResult)
        assertEquals(firstSnapshot, sink.snapshot())
        assertEquals(2, secondResult.writtenLineCount)
        assertEquals(3, secondResult.writtenPointCount)
        assertEquals(4, sink.replacements.size)
        assertEquals(
            listOf("Hello"),
            sink.pointsFor(TRACK_ID)[first.lineKey].orEmpty().map { it.quote },
        )
        // Re-entry is idempotent only in payload — transactions/rollback and
        // re-import deduplication remain T14.9's work.
        assertFalse(sink.replacements.any { it.points.isEmpty() })
    }

    @Test
    fun `a hand-built plan with a refused point cannot write it`() = runBlocking {
        val line = lyricLine(1, 1, "Hello world")
        val lines = listOf(line)
        val valid = point("Hello", 1)
        val refused = point("Goodbye", 2)
        val handBuiltPlan = GrammarPackImportPlan(
            decision = GrammarPackImportDecision.READY,
            rejection = null,
            warnings = emptyList(),
            warningDetail = "",
            // A plan from T14.5 never does this; the guard still keeps an
            // invalid point out of the sink if one is forced in.
            accepted = listOf(
                GrammarLinePointValidation(
                    lineKey = line.lineKey,
                    points = listOf(
                        GrammarPointValidation(line.lineKey, valid, null),
                        GrammarPointValidation(line.lineKey, refused, GrammarPointIssue.QUOTE_NOT_IN_LINE),
                    ),
                ),
            ),
            skippedLines = emptyList(),
            skippedPointCount = 1,
            uncoveredCurrentLineCount = 0,
        )
        val sink = InMemoryGrammarPackSink()

        val result = GrammarPackImportSession(
            handBuiltPlan,
            buildGrammarPackPreview(handBuiltPlan, lines),
            TRACK_ID,
        ).confirm(sink)

        assertEquals(listOf("Hello"), sink.pointsFor(TRACK_ID)[line.lineKey].orEmpty().map { it.quote })
        assertEquals(1, result.writtenPointCount)
        assertFalse(sink.replacements.any { it.points.any { stored -> stored.quote == "Goodbye" } })
    }

    /** In-memory stand-in for T14.8's Room sink, with a full write audit. */
    private class InMemoryGrammarPackSink(
        seed: Map<String, List<StoredGrammarPoint>> = emptyMap(),
    ) : GrammarPackSink {
        private val data = LinkedHashMap<Long, LinkedHashMap<String, List<StoredGrammarPoint>>>()
        val replacements = ArrayList<Replacement>()

        init {
            if (seed.isNotEmpty()) data[TRACK_ID] = LinkedHashMap(seed)
        }

        override suspend fun pointsFor(trackId: Long): Map<String, List<StoredGrammarPoint>> =
            data[trackId]?.toMap() ?: emptyMap()

        override suspend fun replaceLinePoints(
            trackId: Long,
            lineKey: String,
            points: List<StoredGrammarPoint>,
        ) {
            data.getOrPut(trackId) { LinkedHashMap() }[lineKey] = points.toList()
            replacements += Replacement(trackId, lineKey, points.toList())
        }

        fun snapshot(): Map<Long, Map<String, List<StoredGrammarPoint>>> =
            data.mapValues { (_, byKey) -> byKey.toMap() }
    }

    private data class Replacement(
        val trackId: Long,
        val lineKey: String,
        val points: List<StoredGrammarPoint>,
    )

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
        packLines: List<GrammarLine>,
        expectation: GrammarPackExpectation,
        manifestTrackFingerprint: String = expectation.trackFingerprint,
    ) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = GrammarPackManifest(
            trackExternalUuid = expectation.trackExternalUuid,
            trackFingerprint = manifestTrackFingerprint,
            lyricsFingerprint = expectation.lyricsFingerprint,
            versionUuid = expectation.versionUuid,
            primaryLanguage = expectation.primaryLanguage,
            promptVersion = null,
            model = null,
            explanationLanguage = null,
            generatedAt = null,
            batchIndex = null,
            batchTotal = null,
        ),
        lines = packLines,
    )

    private fun packLine(
        line: LyricLineEntity,
        points: List<GrammarPoint>,
        hash: String = textHash(line.normalizedText),
        language: String? = line.language,
    ) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = hash,
        language = language,
        points = points,
    )

    private fun point(
        quote: String,
        order: Int,
        type: String = "tense",
        explanation: String = "A point about $quote.",
    ) = GrammarPoint(type, quote, explanation, order)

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

    private companion object {
        const val TRACK_ID = 7L
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val VERSION = "cccc0001-2222-3333-4444-555555555555"
        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"
        const val OTHER_FINGERPRINT =
            "0000000000000000000000000000000000000000000000000000000000000000"
    }
}
