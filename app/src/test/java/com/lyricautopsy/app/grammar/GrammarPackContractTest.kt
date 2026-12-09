package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.HEX_A
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.HEX_B
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.OTHER_TRACK_UUID
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.TRACK_ID
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.document
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.expectation
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.lyricLine
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.pack
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.packEntity
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.packLine
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.plan
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.planForPoints
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.point
import com.lyricautopsy.app.grammar.GrammarPackContractFixtures.threeLines
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.13 — the Grammar Pack contract, stated once across every layer.
 *
 * The single-module tests in this package each pin one rule; this suite pins the
 * **whole chain** an acceptance criterion names, from a returned JSON document
 * down to the sink/writer and back up to the derived state. Each test is named
 * after the contract it proves so a failure points at the rule, not at a class.
 *
 * **This is an end-to-end contract matrix, not a replacement for the module
 * tests.** `GrammarPackParserTest`, `GrammarPointValidatorTest`,
 * `GrammarPackImportPlanTest` and their siblings remain the first place
 * fine-grained behaviour is stated; this suite deliberately overlaps them where
 * the spec asks for a cross-module guarantee, so a change in one module cannot
 * silently satisfy its own unit test while breaking the chain the learner relies
 * on. Overlap is intentional and must not be "cleaned up" by deleting either
 * side.
 *
 * AC1: every error class the implementation defines is triggered and asserted as
 * an enum value / result type — never merely "an error".
 * AC2: a partial import keeps only valid lines, and cancel (not confirming)
 * writes nothing.
 * AC3: re-import and batch merge never double a point.
 * AC4: a failed write leaves the previous data untouched.
 */
class GrammarPackContractTest {
    private val lines = threeLines()

    // ---------------------------------------------------------------------
    // AC1 — parser error classes (document level)
    // ---------------------------------------------------------------------

    // Each parser class below asserts the *field and value* its reason names, so
    // a wrong error class (the same rejection for the wrong cause) cannot pass:
    // "malformed JSON" and "not an object" are told apart by their tokens, and
    // every one of them differs from the format/schema/manifest classes.

    @Test
    fun `error class01 malformed JSON is a rejection not an exception`() {
        // The syntax failure is reported as "无法解析", never as a thrown exception.
        assertParseRejected(
            GrammarPackParser.parse("{ this is not json"),
            "无法解析",
            "Grammar Pack",
        )
    }

    @Test
    fun `error class02 a JSON array at the top level is rejected`() {
        // A valid document of the wrong JSON type reaches the "must be an object"
        // rejection, not the "cannot parse" one.
        assertParseRejected(GrammarPackParser.parse("[]"), "对象", "数组")
        assertParseRejected(GrammarPackParser.parse("\"a pack\""), "对象", "\"a pack\"")
    }

    @Test
    fun `error class03 a missing format field is rejected`() {
        assertParseRejected(GrammarPackParser.parse(document(format = null)), "format", "缺失")
    }

    @Test
    fun `error class04 a wrong format value is rejected`() {
        assertParseRejected(
            GrammarPackParser.parse(document(format = "lyricautopsy-something-else")),
            "format",
            "lyricautopsy-something-else",
        )
    }

    @Test
    fun `error class05 an unsupported schemaVersion is rejected`() {
        // The received value is named, so "unsupported" is distinguishable from
        // "missing" and neither can pass as a format rejection.
        assertParseRejected(GrammarPackParser.parse(document(schemaVersion = 2)), "schemaVersion", "2")
        assertParseRejected(GrammarPackParser.parse(document(schemaVersion = null)), "schemaVersion", "缺失")
    }

    @Test
    fun `error class06 a manifest without a required field is rejected`() {
        // Missing, not merely blank: both are as unusable as each other, and the
        // reason names the exact manifest field that is absent.
        assertParseRejected(
            GrammarPackParser.parse(document(trackExternalUuid = null)),
            "trackExternalUuid",
        )
        assertParseRejected(
            GrammarPackParser.parse(document(lyricsFingerprint = "")),
            "lyricsFingerprint",
        )
        assertParseRejected(
            GrammarPackParser.parse(
                document(lines = lines, packLines = listOf(packLine(lines.first()))).replace(
                    "\"lyricsFingerprint\"",
                    "\"lyricsFingerprintAbsent\"",
                ),
            ),
            "lyricsFingerprint",
        )
    }

    // ---------------------------------------------------------------------
    // AC1 — package-level match classes
    // ---------------------------------------------------------------------

    @Test
    fun `error class07 a lyrics fingerprint mismatch rejects the whole package`() {
        val stalePack = pack(listOf(packLine(lines[0])), lines, lyricsFingerprint = HEX_B)
        val expected = expectation(lines)
        assertEquals(HEX_A.length, lyricsFingerprintOf(lines).length)

        val match = matchManifest(stalePack.manifest, expected)
        val rejected = match as? GrammarPackManifestMatch.Rejected
        assertNotNull("expected a rejection, got $match", rejected)
        assertEquals(GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH, rejected!!.cause)

        val plan = planGrammarPackImport(stalePack, expected, lines, metadataWarningsConfirmed = true)
        assertEquals(GrammarPackImportDecision.REJECTED, plan.decision)
        assertEquals(GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH, plan.rejection?.cause)
        assertTrue("no line may be judged on a rejected pack", plan.accepted.isEmpty())
        assertFalse(plan.isPartial)
    }

    @Test
    fun `error class08 a track UUID mismatch rejects the whole package`() {
        val foreignPack = pack(
            packLines = listOf(packLine(lines[0])),
            lines = lines,
            trackExternalUuid = OTHER_TRACK_UUID,
        )

        val match = matchManifest(foreignPack.manifest, expectation(lines))
        val rejected = match as? GrammarPackManifestMatch.Rejected
        assertNotNull("expected a rejection, got $match", rejected)
        assertEquals(GrammarPackRejection.TRACK_UUID_MISMATCH, rejected!!.cause)
    }

    @Test
    fun `error class09 a non 64 hex fingerprint is malformed not stale`() {
        val malformedPack = pack(listOf(packLine(lines[0])), lines, lyricsFingerprint = "abc123")

        val match = matchManifest(malformedPack.manifest, expectation(lines))
        val rejected = match as? GrammarPackManifestMatch.Rejected
        assertNotNull("expected a rejection, got $match", rejected)
        assertEquals(GrammarPackRejection.MALFORMED_FINGERPRINT, rejected!!.cause)

        // The expectation side is validated by the same rule.
        val badExpectation = expectation(lines, lyricsFingerprint = "not-a-fingerprint")
        val fromExpectation = matchManifest(
            pack(listOf(packLine(lines[0])), lines).manifest,
            badExpectation,
        ) as? GrammarPackManifestMatch.Rejected
        assertEquals(GrammarPackRejection.MALFORMED_FINGERPRINT, fromExpectation?.cause)
    }

    // ---------------------------------------------------------------------
    // AC1 — point-level error classes, asserted on the plan they reach
    // ---------------------------------------------------------------------

    @Test
    fun `error class10 an empty field is rejected as EMPTY_FIELD`() {
        assertSinglePointIssue(
            point(explanation = "   "),
            GrammarPointIssue.EMPTY_FIELD,
        )
    }

    @Test
    fun `error class11 a quote outside the line is rejected as QUOTE_NOT_IN_LINE`() {
        assertSinglePointIssue(
            point(quote = "Goodbye"),
            GrammarPointIssue.QUOTE_NOT_IN_LINE,
        )
    }

    @Test
    fun `error class12 an unknown type is rejected as UNSUPPORTED_TYPE`() {
        assertSinglePointIssue(
            point(type = "adverb-of-manner"),
            GrammarPointIssue.UNSUPPORTED_TYPE,
        )
    }

    @Test
    fun `error class13 a zero order is rejected as INVALID_ORDER`() {
        assertSinglePointIssue(
            point(order = 0),
            GrammarPointIssue.INVALID_ORDER,
        )
    }

    @Test
    fun `error class14 a repeated type and quote is rejected as DUPLICATE_POINT`() {
        val line = lyricLine(1, "Hello world")
        val plan = planForPoints(
            line,
            listOf(point(order = 1), point(order = 2, explanation = "Reworded.")),
        )

        assertEquals(
            listOf(GrammarPointIssue.DUPLICATE_POINT),
            plan.skippedLines.flatMap { it.invalidPoints }.map { it.issue },
        )
        assertEquals(
            listOf(1),
            plan.accepted.single().points.map { it.point.order },
        )
    }

    @Test
    fun `error class15 an overlong explanation is rejected as EXPLANATION_TOO_LONG`() {
        assertSinglePointIssue(
            point(explanation = "x".repeat(GRAMMAR_EXPLANATION_MAX_LENGTH + 1)),
            GrammarPointIssue.EXPLANATION_TOO_LONG,
        )
        // Exactly at the limit still passes, so the boundary is not off by one.
        assertTrue(
            planForPoints(
                lyricLine(1, "Hello world"),
                listOf(point(explanation = "x".repeat(GRAMMAR_EXPLANATION_MAX_LENGTH))),
            ).skippedLines.isEmpty(),
        )
    }

    @Test
    fun `error class16 unsafe markup is rejected as UNSAFE_CONTENT`() {
        assertSinglePointIssue(
            point(explanation = "Click <b>this</b>."),
            GrammarPointIssue.UNSAFE_CONTENT,
        )
    }

    @Test
    fun `error class17 a fourth point is rejected as TOO_MANY_POINTS`() {
        val line = lyricLine(1, "Hello world sing it again")
        val points = listOf(
            point(type = "article", quote = "Hello", order = 1),
            point(type = "tense", quote = "world", order = 2),
            point(type = "modal", quote = "sing", order = 3),
            point(type = "preposition", quote = "again", order = 4),
        )

        val plan = planForPoints(line, points)

        assertEquals(
            listOf(GrammarPointIssue.TOO_MANY_POINTS),
            plan.skippedLines.flatMap { it.invalidPoints }.map { it.issue },
        )
        assertEquals(GRAMMAR_PACK_MAX_POINTS_PER_LINE, plan.accepted.single().points.size)
    }

    // ---------------------------------------------------------------------
    // AC1 — line-level match classes (spec: validate line keys, text hashes
    // and language), asserted on the enum the preview and the learner see
    // ---------------------------------------------------------------------

    @Test
    fun `error class18 an unknown line key is skipped as LINE_KEY_INVALID`() {
        // A key this song never had: the pack was produced for other lyrics.
        val foreign = packLine(lines[0]).copy(lineKey = "en|A line this song never had|1")
        val plan = plan(listOf(foreign, packLine(lines[1])), lines)

        val skipped = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.LINE_KEY_INVALID, skipped.reason)
        assertEquals(foreign.lineKey, skipped.lineKey)
        assertNull("an unknown key has no current row to point at", skipped.lineOrder)
        assertTrue("a line that never matched has no point verdicts", skipped.invalidPoints.isEmpty())
        assertEquals("the legal line still imports", listOf(lines[1].lineKey), plan.accepted.map { it.lineKey })
        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        assertTrue(plan.isPartial)
    }

    @Test
    fun `error class19 a wrong text hash is skipped as TEXT_MISMATCH`() {
        // Right key, wrong hash: the line was edited after the pack was produced.
        val stale = packLine(lines[0]).copy(textHash = HEX_A)
        val plan = plan(listOf(stale), lines)

        val skipped = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.TEXT_MISMATCH, skipped.reason)
        assertEquals("the key did resolve to a row", lines[0].lineOrder, skipped.lineOrder)
        assertTrue("a mismatched line is not accepted", plan.accepted.isEmpty())
        assertEquals(0, plan.skippedPointCount)
    }

    @Test
    fun `error class20 a wrong language is skipped as LANGUAGE_MISMATCH`() {
        // Key and hash are correct; only the language echo disagrees.
        val retagged = packLine(lines[0]).copy(language = "ja")
        val plan = plan(listOf(retagged), lines)

        val skipped = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.LANGUAGE_MISMATCH, skipped.reason)
        assertEquals(lines[0].lineOrder, skipped.lineOrder)
        assertTrue(plan.accepted.isEmpty())
    }

    @Test
    fun `error class21 a repeated line key in the pack is DUPLICATE_LINE_KEY`() {
        val first = packLine(lines[0])
        val repeat = first.copy(points = listOf(point(type = "article", quote = "Hello")))
        val plan = plan(listOf(first, repeat), lines)

        val skipped = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.DUPLICATE_LINE_KEY, skipped.reason)
        assertEquals(first.lineKey, skipped.lineKey)
        // The first occurrence owns the key: the repeat neither displaces it nor
        // adds its points.
        assertEquals(listOf(first.lineKey), plan.accepted.map { it.lineKey })
        assertEquals(1, plan.accepted.single().points.size)
    }

    // ---------------------------------------------------------------------
    // AC1 — metadata-only warning (spec: allow after an explicit warning)
    // ---------------------------------------------------------------------

    @Test
    fun `error class22 a metadata-only warning needs confirmation before it writes`() {
        // Same song, same lyrics; only the source fingerprint moved on (e.g. a
        // re-timed LRC file), which is a warning, never a rejection.
        val repackaged = pack(
            listOf(packLine(lines[0])),
            lines,
            trackFingerprint = "a-different-source-fingerprint",
        )

        val unconfirmed = planGrammarPackImport(repackaged, expectation(lines), lines, false)
        assertEquals(GrammarPackImportDecision.NEEDS_CONFIRMATION, unconfirmed.decision)
        assertEquals(
            listOf(GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS),
            unconfirmed.warnings,
        )
        assertTrue(unconfirmed.warningDetail.isNotBlank())
        // The line-level outcome is still reported so the preview can show it.
        assertEquals(listOf(lines[0].lineKey), unconfirmed.accepted.map { it.lineKey })

        val confirmed = planGrammarPackImport(repackaged, expectation(lines), lines, true)
        assertEquals(GrammarPackImportDecision.READY, confirmed.decision)
        assertTrue("a confirmed warning is not repeated", confirmed.warnings.isEmpty())
        assertEquals("", confirmed.warningDetail)
        assertEquals(listOf(lines[0].lineKey), confirmed.accepted.map { it.lineKey })
    }

    // ---------------------------------------------------------------------
    // AC2 — partial import and cancel
    // ---------------------------------------------------------------------

    @Test
    fun `ac2 a bad quote on one line makes the plan partial and keeps only the valid line`() {
        val good = lyricLine(1, "Hello world")
        val bad = lyricLine(2, "Sing it again")
        val plan = plan(
            listOf(
                packLine(good, listOf(point(quote = "Hello"))),
                packLine(bad, listOf(point(quote = "Goodbye"))),
            ),
            listOf(good, bad),
        )
        val preview = buildGrammarPackPreview(plan, listOf(good, bad))

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        assertTrue("AC2: an import that drops a line is partial", plan.isPartial)
        assertEquals(listOf(good.lineKey), plan.accepted.map { it.lineKey })
        assertEquals(1, plan.skippedPointCount)
        val skipped = plan.skippedLines.single()
        assertEquals(bad.lineKey, skipped.lineKey)
        assertEquals(GrammarPackLineErrorReason.POINT_INVALID, skipped.reason)
        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, skipped.invalidPoints.single().issue)

        assertEquals(1, preview.coveredLineCount)
        assertEquals(1, preview.validPointCount)
        assertEquals(1, preview.invalidPointCount)
        assertEquals(2, preview.totalLyricLineCount)
    }

    // The two tests below are deliberately a pair. "Not confirming writes
    // nothing" alone is self-evident only if the session is incapable of writing,
    // so `confirming writes through the sink` proves the write path is real and
    // reachable first; together they show the write happens *only* at confirm.

    @Test
    fun `ac2 confirming writes through the sink`() = runBlocking {
        val line = lyricLine(1, "Hello world")
        val sink = RecordingSink()
        val plan = plan(listOf(packLine(line, listOf(point(quote = "Hello")))), listOf(line))
        val session = GrammarPackImportSession(plan, buildGrammarPackPreview(plan, listOf(line)), TRACK_ID)
        assertTrue("a READY plan is confirmable", session.canImport)

        val result = session.confirm(sink)

        assertEquals(listOf(line.lineKey), result.writtenLineKeys)
        assertEquals(1, result.writtenLineCount)
        assertEquals(1, result.writtenPointCount)
        assertEquals("exactly one whole-line replacement", 1, sink.replacements.size)
        val written = sink.pointsFor(TRACK_ID)[line.lineKey].orEmpty()
        assertEquals(1, written.size)
        assertEquals("Hello", written.single().quote)
    }

    @Test
    fun `ac2 not confirming leaves the sink empty`() = runBlocking {
        val line = lyricLine(1, "Hello world")
        val oldHint = StoredGrammarPoint(line.lineKey, "modal", "Hello", "An older hint.", 1)
        val sink = RecordingSink(mapOf(line.lineKey to listOf(oldHint)))
        val plan = plan(listOf(packLine(line, listOf(point(quote = "Hello")))), listOf(line))
        val session = GrammarPackImportSession(plan, buildGrammarPackPreview(plan, listOf(line)), TRACK_ID)

        // Cancel is "do not confirm"; the test above proves confirm does write.
        assertTrue(session.canImport)
        assertTrue("cancel must not replace any line", sink.replacements.isEmpty())
        assertEquals(mapOf(line.lineKey to listOf(oldHint)), sink.snapshot())
    }

    // ---------------------------------------------------------------------
    // AC3 — re-import and batch merge
    // ---------------------------------------------------------------------

    @Test
    fun `ac3 merging the same pack twice does not double its points`() {
        val single = pack(listOf(packLine(lines[0]), packLine(lines[1])), lines)
        val once = mergeGrammarPacks(listOf(single)) as GrammarPackMergeResult.Merged
        val twice = mergeGrammarPacks(listOf(single, single)) as GrammarPackMergeResult.Merged

        assertEquals(
            once.pack.lines.flatMap { line -> line.points.map { line.lineKey to it.quote } },
            twice.pack.lines.flatMap { line -> line.points.map { line.lineKey to it.quote } },
        )
        assertEquals(1, twice.duplicateBatches)
        assertEquals(0, twice.conflictingBatches)
    }

    @Test
    fun `ac3 merging two batches of different lines yields the union of their lines`() {
        val first = pack(listOf(packLine(lines[0])), lines, batchIndex = 1, batchTotal = 2)
        val second = pack(listOf(packLine(lines[1])), lines, batchIndex = 2, batchTotal = 2)

        val merged = mergeGrammarPacks(listOf(first, second)) as GrammarPackMergeResult.Merged

        assertEquals(
            listOf(lines[0].lineKey, lines[1].lineKey),
            merged.pack.lines.map { it.lineKey },
        )
        assertEquals(2, merged.pack.manifest.batchTotal)
        assertEquals(null, merged.pack.manifest.batchIndex)
        assertEquals(0, merged.duplicateBatches)
    }

    @Test
    fun `ac3 a repeated batch document writes the same point count as a single import`() = runBlocking {
        val singleWriter = FakeAtomicWriter()
        val doc = document(lines = lines, packLines = listOf(packLine(lines[0]), packLine(lines[1])))
        coordinator(singleWriter).import(listOf(doc)) as GrammarPackBatchImportResult.Imported
        val singlePoints = singleWriter.pointCount()

        val repeatedWriter = FakeAtomicWriter()
        val repeated = coordinator(repeatedWriter).import(listOf(doc, doc)) as GrammarPackBatchImportResult.Imported

        assertEquals(singlePoints, repeatedWriter.pointCount())
        assertEquals(1, repeatedWriter.calls.size)
        assertEquals(1, repeated.merged.duplicateBatches)
    }

    // ---------------------------------------------------------------------
    // AC4 — a failed import preserves old data
    // ---------------------------------------------------------------------

    @Test
    fun `ac4 a write failure on the second line reports Failed and keeps the old snapshot`() = runBlocking {
        val writer = FakeAtomicWriter()
        val importCoordinator = GrammarPackImportCoordinator(
            writer = writer,
            trackId = TRACK_ID,
            expectation = expectation(lines),
            currentLines = lines,
        )
        val seeded = importCoordinator.import(pack(listOf(packLine(lines[0]))))
        assertTrue("seeding failed: $seeded", seeded is GrammarPackAtomicImportResult.Imported)
        val before = writer.snapshot()
        assertTrue(before.isNotEmpty())

        // The new pack names two lines and fails while writing the second.
        writer.failAtLineIndex = 1
        val result = importCoordinator.import(pack(listOf(packLine(lines[0]), packLine(lines[1]))))

        val failed = result as? GrammarPackAtomicImportResult.Failed
        assertNotNull("expected a failed write, got $result", failed)
        assertTrue(failed!!.cause.message.orEmpty().contains("injected"))
        assertEquals("AC4: the transaction's discard leaves the old data intact", before, writer.snapshot())
        assertEquals(2, writer.calls.last().size)
        assertEquals(1, before.values.sumOf { it.size })
    }

    // ---------------------------------------------------------------------
    // Derived state contract
    // ---------------------------------------------------------------------

    @Test
    fun `state NONE when no pack has been imported`() {
        val state = deriveGrammarPackState(
            GrammarPackStateInput(
                pack = null,
                currentLyricsFingerprint = lyricsFingerprintOf(lines),
                currentLineKeys = lines.map { it.lineKey }.toSet(),
                coveredLineKeys = emptySet(),
            ),
        )

        assertEquals(GrammarPackState.NONE, state)
    }

    @Test
    fun `state READY when the pack matches and covers every line`() {
        val state = deriveGrammarPackState(
            GrammarPackStateInput(
                pack = packEntity(lyricsFingerprint = lyricsFingerprintOf(lines)),
                currentLyricsFingerprint = lyricsFingerprintOf(lines),
                currentLineKeys = lines.map { it.lineKey }.toSet(),
                coveredLineKeys = lines.map { it.lineKey }.toSet(),
            ),
        )

        assertEquals(GrammarPackState.READY, state)
    }

    @Test
    fun `state PARTIAL when the pack covers some but not all lines`() {
        val state = deriveGrammarPackState(
            GrammarPackStateInput(
                pack = packEntity(lyricsFingerprint = lyricsFingerprintOf(lines)),
                currentLyricsFingerprint = lyricsFingerprintOf(lines),
                currentLineKeys = lines.map { it.lineKey }.toSet(),
                coveredLineKeys = setOf(lines[0].lineKey),
            ),
        )

        assertEquals(GrammarPackState.PARTIAL, state)
    }

    @Test
    fun `state STALE when the lyric text changed after import`() {
        val edited = lines.map { it.copy(normalizedText = it.normalizedText + " (edited)") }
        val state = deriveGrammarPackState(
            GrammarPackStateInput(
                pack = packEntity(lyricsFingerprint = lyricsFingerprintOf(lines)),
                currentLyricsFingerprint = lyricsFingerprintOf(edited),
                currentLineKeys = edited.map { it.lineKey }.toSet(),
                coveredLineKeys = edited.map { it.lineKey }.toSet(),
            ),
        )

        assertEquals(GrammarPackState.STALE, state)
    }

    @Test
    fun `state REJECTED when an import was rejected and no pack exists`() {
        val input = GrammarPackStateInput(
            pack = null,
            currentLyricsFingerprint = lyricsFingerprintOf(lines),
            currentLineKeys = lines.map { it.lineKey }.toSet(),
            coveredLineKeys = emptySet(),
        )

        // A rejection writes nothing, so with no stored pack the attempt itself is
        // the only information there is.
        assertEquals(
            GrammarPackState.REJECTED,
            stateAfterRejectedImport(existingPack = null, input = input),
        )
        // A stored pack outranks the attempt: its own derived state is shown (here
        // NONE, because it covers no line), so a rejected re-import can never
        // flip a working pack to REJECTED.
        assertEquals(
            GrammarPackState.NONE,
            stateAfterRejectedImport(existingPack = packEntity(), input = input),
        )
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    /**
     * Asserts the parse was rejected and that its reason names every one of
     * [expectedFragments]. A non-blank reason alone would let a wrong error class
     * pass; naming the field and the received value is what makes the class
     * distinguishable.
     */
    private fun assertParseRejected(
        result: GrammarPackParse,
        vararg expectedFragments: String,
    ) {
        val rejected = result as? GrammarPackParse.Rejected
        assertNotNull("expected a parse rejection, got $result", rejected)
        val reason = rejected!!.reason
        assertTrue("reason should not be blank", reason.isNotBlank())
        expectedFragments.forEach { fragment ->
            assertTrue("reason <$reason> should name <$fragment>", reason.contains(fragment))
        }
    }

    /** Plans one point and asserts it is the single refused point, with [issue]. */
    private fun assertSinglePointIssue(point: GrammarPoint, issue: GrammarPointIssue) {
        val line = lyricLine(1, "Hello world")
        val plan = planForPoints(line, listOf(point))

        assertEquals(
            "point ${point.type}/${point.quote}/order ${point.order}",
            listOf(issue),
            plan.skippedLines.flatMap { it.invalidPoints }.map { it.issue },
        )
        assertTrue("a line whose only point is invalid is not accepted", plan.accepted.isEmpty())
        assertEquals(1, plan.skippedPointCount)
        assertTrue(plan.isPartial)
    }

    private fun coordinator(writer: GrammarPackAtomicWriter) = GrammarPackBatchImportCoordinator(
        writer = writer,
        trackId = TRACK_ID,
        expectation = expectation(lines),
        currentLines = lines,
    )
}
