package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.5 is the one place where the package-level and the line-level verdicts are
 * combined, so it is tested as a pure rule: no database, no file, no network.
 *
 * The tests pin the three decisions apart, because getting the order wrong is
 * the failure that matters: a lyrics mismatch must not become importable by
 * confirming a metadata warning ([aChangedLyricsFingerprintRejectsThePackEvenAfterConfirmation]),
 * a metadata warning must not be skipped ([aMetadataWarningAsksForConfirmationFirst]),
 * and a line-level failure must skip only that line rather than the pack
 * ([anUnknownPackLineKeyIsSkippedWithoutALineOrder]).
 *
 * The payload is checked too, not just the decision: the preview T14.6 renders
 * is exactly `accepted` / `skippedLines` / `uncoveredCurrentLineCount` /
 * `isPartial`, and a skipped line must carry its own `invalidPoints` so the
 * reason can be shown without parsing `detail`. A decision that is right while
 * the payload is wrong would still show the learner the wrong thing.
 */
class GrammarPackImportPlanTest {
    @Test
    fun `a consistent pack with valid points is ready`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")
        val lines = listOf(first, second)
        val pack = packFor(
            lines = listOf(
                packLine(first, points = listOf(point(quote = "Hello", order = 1))),
                packLine(
                    second,
                    points = listOf(
                        point(quote = "Sing it", order = 1),
                        point(quote = "again", order = 2),
                    ),
                ),
            ),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        assertNull(plan.rejection)
        assertTrue(plan.warnings.isEmpty())
        assertEquals("", plan.warningDetail)
        assertEquals(listOf(first.lineKey, second.lineKey), plan.accepted.map { it.lineKey })
        assertEquals(
            listOf(listOf("Hello"), listOf("Sing it", "again")),
            plan.accepted.map { line -> line.points.map { it.point.quote } },
        )
        assertTrue(plan.accepted.all { line -> line.points.all { it.issue == null } })
        assertTrue(plan.skippedLines.isEmpty())
        assertEquals(0, plan.skippedPointCount)
        assertEquals(0, plan.uncoveredCurrentLineCount)
        // Nothing was skipped, so this is the spec's "full" state, not "partial".
        assertFalse(plan.isPartial)
    }

    @Test
    fun `a changed lyrics fingerprint rejects the pack even after confirmation`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(packLine(line, points = listOf(point(quote = "Hello")))),
            expectation = expectationFor(lines),
        )
        // Same song, another revision of the lyrics: the whole pack is refused.
        val staleExpectation = expectationFor(lines).copy(lyricsFingerprint = OTHER_FINGERPRINT)

        val plan = planGrammarPackImport(
            pack = pack,
            expectation = staleExpectation,
            currentLines = lines,
            metadataWarningsConfirmed = true,
        )

        assertEquals(GrammarPackImportDecision.REJECTED, plan.decision)
        assertEquals(
            GrammarPackRejection.LYRICS_FINGERPRINT_MISMATCH,
            plan.rejection?.cause,
        )
        // Nothing was judged, so the payload is empty rather than "mostly fine".
        assertTrue(plan.accepted.isEmpty())
        assertTrue(plan.skippedLines.isEmpty())
        assertEquals(0, plan.skippedPointCount)
        assertEquals(0, plan.uncoveredCurrentLineCount)
        assertTrue(plan.warnings.isEmpty())
        assertEquals("", plan.warningDetail)
    }

    @Test
    fun `a metadata warning asks for confirmation first`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val expectation = expectationFor(lines)
        // Same lyrics, but the pack claims to come from another audio source.
        val pack = packFor(
            lines = listOf(packLine(line, points = listOf(point(quote = "Hello")))),
            expectation = expectation,
            manifestTrackFingerprint = "another-source",
        )

        val plan = planGrammarPackImport(pack, expectation, lines, metadataWarningsConfirmed = false)

        assertEquals(GrammarPackImportDecision.NEEDS_CONFIRMATION, plan.decision)
        assertEquals(
            listOf(GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS),
            plan.warnings,
        )
        assertTrue(plan.warningDetail.isNotEmpty())
        // The line-level outcome is still computed, so the prompt can show the
        // real coverage next to the question.
        assertEquals(listOf(line.lineKey), plan.accepted.map { it.lineKey })
        assertTrue(plan.skippedLines.isEmpty())
        assertNull(plan.rejection)
        // A question is not an outcome yet, so it is never "partial".
        assertFalse(plan.isPartial)
    }

    @Test
    fun `a confirmed metadata warning becomes ready`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val expectation = expectationFor(lines)
        val pack = packFor(
            lines = listOf(packLine(line, points = listOf(point(quote = "Hello")))),
            expectation = expectation,
            manifestTrackFingerprint = "another-source",
        )

        val plan = planGrammarPackImport(pack, expectation, lines, metadataWarningsConfirmed = true)

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        // A warning shown as a question and again as a result is how a learner
        // learns to click through it, so a READY plan drops it.
        assertTrue(plan.warnings.isEmpty())
        assertEquals("", plan.warningDetail)
        assertEquals(listOf(line.lineKey), plan.accepted.map { it.lineKey })
        assertNull(plan.rejection)
    }

    @Test
    fun `an unknown pack line key is skipped without a line order`() {
        val known = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(known)
        val unknown = GrammarLine(
            lineKey = "en|A line this song never had|1",
            text = null,
            textHash = null,
            language = null,
            points = listOf(point(quote = "Hello")),
        )
        val pack = packFor(
            lines = listOf(packLine(known, points = listOf(point(quote = "Hello"))), unknown),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        val skipped = plan.skippedLines.single()
        assertEquals(unknown.lineKey, skipped.lineKey)
        assertEquals(GrammarPackLineErrorReason.LINE_KEY_INVALID, skipped.reason)
        assertNull(skipped.lineOrder)
        // The rest of the pack still imports.
        assertEquals(listOf(known.lineKey), plan.accepted.map { it.lineKey })
        assertEquals(0, plan.skippedPointCount)
    }

    @Test
    fun `a text or language mismatch skips that line and names its order`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")
        val lines = listOf(first, second)
        val pack = packFor(
            lines = listOf(
                packLine(first, hash = textHash("Hello world, edited")),
                packLine(second, language = "ja"),
            ),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(
            listOf(
                GrammarPackLineErrorReason.TEXT_MISMATCH to 1,
                GrammarPackLineErrorReason.LANGUAGE_MISMATCH to 2,
            ),
            plan.skippedLines.map { it.reason to it.lineOrder },
        )
        assertEquals(0, plan.skippedPointCount)
        // Neither line was attached, so no point of them is accepted, and both
        // current lines are uncovered (T14.3 counts a skipped line as uncovered).
        assertTrue(plan.accepted.isEmpty())
        assertEquals(2, plan.uncoveredCurrentLineCount)
    }

    @Test
    fun `a bad quote point is skipped while the valid point is accepted`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(
                packLine(
                    line,
                    points = listOf(
                        point(quote = "Hello", order = 1),
                        point(quote = "Goodbye", order = 2, explanation = "Not in the line."),
                    ),
                ),
            ),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        val acceptedLine = plan.accepted.single()
        assertEquals(line.lineKey, acceptedLine.lineKey)
        assertEquals(listOf("Hello"), acceptedLine.points.map { it.point.quote })
        assertEquals(1, plan.skippedPointCount)
        val pointError = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.POINT_INVALID, pointError.reason)
        assertEquals(line.lineKey, pointError.lineKey)
        assertEquals(1, pointError.lineOrder)
        // The reason is identifiable in the payload, not only in the count.
        assertEquals("跳过 1 个非法语法点（首个问题：QUOTE_NOT_IN_LINE）。", pointError.detail)
        // …and the skipped point itself is carried, so a preview can list every
        // rejected point with its own issue instead of parsing the sentence.
        val skippedPoint = pointError.invalidPoints.single()
        assertEquals("Goodbye", skippedPoint.point.quote)
        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, skippedPoint.issue)
        assertTrue(plan.isPartial)
    }

    @Test
    fun `an uncovered line only counts in the coverage`() {
        val covered = lyricLine(id = 1, order = 1, text = "Hello world")
        val uncovered = lyricLine(id = 2, order = 2, text = "Sing it again")
        val lines = listOf(covered, uncovered)
        val pack = packFor(
            lines = listOf(packLine(covered, points = listOf(point(quote = "Hello")))),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        // A line the pack says nothing about is not an error: the hints are
        // optional data, so it is reported as coverage only.
        assertEquals(1, plan.uncoveredCurrentLineCount)
        assertTrue(plan.skippedLines.isEmpty())
        assertEquals(listOf(covered.lineKey), plan.accepted.map { it.lineKey })
    }

    @Test
    fun `a duplicated pack line key keeps only the first occurrence`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(
                packLine(line, points = listOf(point(quote = "Hello"))),
                packLine(line, points = listOf(point(quote = "world"))),
            ),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        val duplicate = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.DUPLICATE_LINE_KEY, duplicate.reason)
        assertEquals(line.lineKey, duplicate.lineKey)
        // The key does resolve to a row, so the preview can point at it.
        assertEquals(1, duplicate.lineOrder)
        assertEquals(listOf("Hello"), plan.accepted.single().points.map { it.point.quote })
        assertEquals(0, plan.skippedPointCount)
        // A duplicate key never matched, so it has no point verdicts to report.
        assertTrue(duplicate.invalidPoints.isEmpty())
    }

    @Test
    fun `a pack with no valid point is still ready`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(packLine(line, points = listOf(point(quote = "Goodbye")))),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        // T14.5 refuses nothing on its own: zero valid points is T14.6's
        // preview's business, and the learner can cancel there.
        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        assertTrue(plan.accepted.isEmpty())
        assertEquals(1, plan.skippedPointCount)
        val skipped = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.POINT_INVALID, skipped.reason)
        assertEquals(listOf("Goodbye"), skipped.invalidPoints.map { it.point.quote })
        assertNull(plan.rejection)
        assertTrue(plan.isPartial)
    }

    @Test
    fun `a blank pack line key is skipped without a line order`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val blank = GrammarLine(
            lineKey = "",
            text = null,
            textHash = null,
            language = null,
            points = listOf(point(quote = "Hello")),
        )
        val pack = packFor(lines = listOf(blank), expectation = expectationFor(lines))

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        val skipped = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.LINE_KEY_INVALID, skipped.reason)
        // No row can be pointed at, because no current line has a blank key.
        assertNull(skipped.lineOrder)
        assertTrue(skipped.detail.contains("没有行键"))
        assertTrue(skipped.invalidPoints.isEmpty())
        assertTrue(plan.accepted.isEmpty())
        assertEquals(1, plan.uncoveredCurrentLineCount)
    }

    @Test
    fun `a plan asking for confirmation still reports the skipped lines`() {
        val known = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(known)
        val unknown = GrammarLine(
            lineKey = "en|A line this song never had|1",
            text = null,
            textHash = null,
            language = null,
            points = listOf(point(quote = "Hello")),
        )
        val expectation = expectationFor(lines)
        val pack = packFor(
            lines = listOf(packLine(known, points = listOf(point(quote = "Hello"))), unknown),
            expectation = expectation,
            manifestTrackFingerprint = "another-source",
        )

        val plan = planGrammarPackImport(pack, expectation, lines, metadataWarningsConfirmed = false)

        assertEquals(GrammarPackImportDecision.NEEDS_CONFIRMATION, plan.decision)
        // The line-level work runs before the decision, so the confirmation
        // prompt is shown next to the real coverage, not an empty preview.
        assertEquals(listOf(known.lineKey), plan.accepted.map { it.lineKey })
        assertEquals(
            listOf(GrammarPackLineErrorReason.LINE_KEY_INVALID),
            plan.skippedLines.map { it.reason },
        )
    }

    @Test
    fun `a point error and a duplicate of the same key are both kept in pack order`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(
                packLine(
                    line,
                    points = listOf(
                        point(quote = "Hello", order = 1),
                        point(quote = "Goodbye", order = 2, explanation = "Not in the line."),
                    ),
                ),
                // The repeat can never displace the first verdict, so both
                // entries must survive, naming the same key and the same order.
                packLine(line, points = listOf(point(quote = "world"))),
            ),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(
            listOf(
                GrammarPackLineErrorReason.POINT_INVALID to 1,
                GrammarPackLineErrorReason.DUPLICATE_LINE_KEY to 1,
            ),
            plan.skippedLines.map { it.reason to it.lineOrder },
        )
        assertEquals(listOf("Goodbye"), plan.skippedLines.first().invalidPoints.map { it.point.quote })
        assertTrue(plan.skippedLines.last().invalidPoints.isEmpty())
        assertEquals(listOf("Hello"), plan.accepted.single().points.map { it.point.quote })
        assertEquals(1, plan.skippedPointCount)
    }

    @Test
    fun `a matched line without points is reported as skipped, not dropped`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(packLine(line, points = emptyList())),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(GrammarPackImportDecision.READY, plan.decision)
        // The line matched, so it must show up somewhere: no point survived, so
        // it shows up as a skipped line rather than disappearing.
        assertTrue(plan.accepted.isEmpty())
        val skipped = plan.skippedLines.single()
        assertEquals(GrammarPackLineErrorReason.POINT_INVALID, skipped.reason)
        assertEquals(line.lineKey, skipped.lineKey)
        assertEquals(1, skipped.lineOrder)
        assertTrue(skipped.detail.contains("没有可导入"))
        assertTrue(skipped.invalidPoints.isEmpty())
        assertEquals(0, plan.skippedPointCount)
        // The pack line did attach, so the current line is still covered.
        assertEquals(0, plan.uncoveredCurrentLineCount)
        assertTrue(plan.isPartial)
    }

    @Test
    fun `skipped lines follow the pack order, not the current line order`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")
        val third = lyricLine(id = 3, order = 3, text = "One more time")
        // Current rows deliberately out of order: the plan must not adopt it.
        val lines = listOf(second, third, first)
        val pack = packFor(
            lines = listOf(
                packLine(third, hash = textHash("One more time, edited")),
                packLine(first, points = listOf(point(quote = "Hello"))),
                packLine(second, hash = textHash("Sing it again, edited")),
            ),
            expectation = expectationFor(lines),
        )

        val plan = planGrammarPackImport(pack, expectationFor(lines), lines, metadataWarningsConfirmed = false)

        assertEquals(listOf(third.lineKey, second.lineKey), plan.skippedLines.map { it.lineKey })
        // Reported order is the stored row order, read per key — so 3 then 2.
        assertEquals(listOf(3, 2), plan.skippedLines.map { it.lineOrder })
        assertEquals(listOf(first.lineKey), plan.accepted.map { it.lineKey })
    }

    @Test
    fun `a pack for another track is rejected even after confirmation`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(packLine(line, points = listOf(point(quote = "Hello")))),
            expectation = expectationFor(lines),
        )
        val otherSongPack = pack.copy(manifest = pack.manifest.copy(trackExternalUuid = OTHER_TRACK_UUID))

        val plan = planGrammarPackImport(
            pack = otherSongPack,
            expectation = expectationFor(lines),
            currentLines = lines,
            metadataWarningsConfirmed = true,
        )

        assertEquals(GrammarPackImportDecision.REJECTED, plan.decision)
        assertEquals(GrammarPackRejection.TRACK_UUID_MISMATCH, plan.rejection?.cause)
        assertTrue(plan.accepted.isEmpty())
        assertTrue(plan.skippedLines.isEmpty())
        assertTrue(plan.warnings.isEmpty())
        assertFalse(plan.isPartial)
    }

    @Test
    fun `a malformed lyrics fingerprint is rejected as malformed, not as stale`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(packLine(line, points = listOf(point(quote = "Hello")))),
            expectation = expectationFor(lines),
        )
        val malformedPack = pack.copy(manifest = pack.manifest.copy(lyricsFingerprint = "not-a-fingerprint"))

        val plan = planGrammarPackImport(
            pack = malformedPack,
            expectation = expectationFor(lines),
            currentLines = lines,
            metadataWarningsConfirmed = true,
        )

        assertEquals(GrammarPackImportDecision.REJECTED, plan.decision)
        // A rewritten hex is a broken document, never "the lyrics changed":
        // reporting it as stale would send the learner to re-export needlessly.
        assertEquals(GrammarPackRejection.MALFORMED_FINGERPRINT, plan.rejection?.cause)
        assertTrue(plan.accepted.isEmpty())
        assertTrue(plan.skippedLines.isEmpty())
        assertFalse(plan.isPartial)
    }

    @Test
    fun `isPartial is set exactly for a ready plan that skipped something`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val expectation = expectationFor(lines)
        fun planFor(points: List<GrammarPoint>, confirmed: Boolean, trackFingerprint: String = TRACK_FINGERPRINT) =
            planGrammarPackImport(
                pack = packFor(
                    lines = listOf(packLine(line, points = points)),
                    expectation = expectation,
                    manifestTrackFingerprint = trackFingerprint,
                ),
                expectation = expectation,
                currentLines = lines,
                metadataWarningsConfirmed = confirmed,
            )

        assertFalse(planFor(listOf(point(quote = "Hello")), confirmed = false).isPartial)
        assertTrue(planFor(listOf(point(quote = "Goodbye")), confirmed = false).isPartial)
        assertFalse(
            planFor(listOf(point(quote = "Hello")), confirmed = false, trackFingerprint = "another-source").isPartial,
        )
    }

    /** The song identity every pack and expectation here agrees on. */
    private fun expectationFor(
        lines: List<LyricLineEntity>,
        primaryLanguage: String? = "en",
        trackFingerprint: String = TRACK_FINGERPRINT,
    ) = GrammarPackExpectation(
        trackExternalUuid = TRACK_UUID,
        versionUuid = VERSION,
        trackFingerprint = trackFingerprint,
        lyricsFingerprint = lyricsFingerprintOf(lines),
        primaryLanguage = primaryLanguage,
        targetIsActive = true,
        matchingVersionUuids = setOf(VERSION),
    )

    /**
     * A pack echoing [expectation] the way an export would, with the two
     * manifest fields a test may want to differ overridable.
     */
    private fun packFor(
        lines: List<GrammarLine>,
        expectation: GrammarPackExpectation,
        manifestTrackFingerprint: String = expectation.trackFingerprint,
        manifestPrimaryLanguage: String? = expectation.primaryLanguage,
    ) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = GrammarPackManifest(
            trackExternalUuid = expectation.trackExternalUuid,
            trackFingerprint = manifestTrackFingerprint,
            lyricsFingerprint = expectation.lyricsFingerprint,
            versionUuid = expectation.versionUuid,
            primaryLanguage = manifestPrimaryLanguage,
            promptVersion = null,
            model = null,
            explanationLanguage = null,
            generatedAt = null,
            batchIndex = null,
            batchTotal = null,
        ),
        lines = lines,
    )

    /** A pack line echoing [line] verbatim, with each echo overridable. */
    private fun packLine(
        line: LyricLineEntity,
        points: List<GrammarPoint> = emptyList(),
        hash: String? = textHash(line.normalizedText),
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
        order: Int = 1,
        type: String = "tense",
        explanation: String = "A point about $quote.",
    ) = GrammarPoint(type = type, quote = quote, explanation = explanation, order = order)

    private fun lyricLine(
        id: Long,
        order: Int,
        text: String,
        language: String? = "en",
    ) = LyricLineEntity(
        lyricLineId = id,
        trackId = 7L,
        lineOrder = order,
        rawStartTimeMs = order * 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = order,
        rawText = "[raw]$text",
        startTimeMs = order * 1_000L,
        endTimeMs = (order + 1) * 1_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of(language, text, 1),
    )

    private companion object {
        const val TRACK_UUID = "11111111-1111-1111-1111-111111111111"
        const val VERSION = "bbbb0001-2222-3333-4444-555555555555"

        /** Another song's identifier, for the wrong-pack case. */
        const val OTHER_TRACK_UUID = "22222222-2222-2222-2222-222222222222"

        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"

        /** A well-formed fingerprint of another lyrics revision. */
        const val OTHER_FINGERPRINT =
            "0000000000000000000000000000000000000000000000000000000000000000"
    }
}
