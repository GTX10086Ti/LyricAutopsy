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
 * T14.6 is the preview: the only place a learner sees what a pack would do before
 * anything is written. So it is tested as pure data — no database, no file — and
 * every acceptance criterion is pinned to a field, not to a rendered screen.
 *
 * The failure that matters is a preview that *disagrees with the plan*: a bad
 * quote that is counted but not quoted, a matched line that vanishes, an
 * uncovered line drawn as an error, or an invalid count that double-counts the
 * plan's own `skippedPointCount`. Each has a test below, because a preview that
 * lies is worse than no preview at all — the learner confirms against it.
 *
 * Wording is tested as a contract too: every enum value must have its own
 * non-blank sentence, since the preview lists the sentences side by side and a
 * shared one would name the wrong reason.
 */
class GrammarPackPreviewTest {
    @Test
    fun `a ready pack shows the line and point counts`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")
        val lines = listOf(first, second)
        val pack = packFor(
            lines = listOf(
                packLine(first, points = listOf(point(quote = "Hello"))),
                packLine(
                    second,
                    points = listOf(point(quote = "Sing it", order = 1), point(quote = "again", order = 2)),
                ),
            ),
            expectation = expectationFor(lines),
        )

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        assertEquals(GrammarPackImportDecision.READY, preview.decision)
        assertNull(preview.rejectionMessage)
        assertTrue(preview.warningMessages.isEmpty())
        // AC: the total line count is visible, so "3 of 5 lines" can be read.
        assertEquals(2, preview.totalLyricLineCount)
        assertEquals(2, preview.coveredLineCount)
        assertEquals(0, preview.uncoveredLineCount)
        assertEquals(3, preview.validPointCount)
        // AC: the invalid count is visible — here it is a visible zero.
        assertEquals(0, preview.invalidPointCount)
        assertEquals(0, preview.skippedLineCount)
        assertTrue(preview.invalidPoints.isEmpty())
        assertEquals(listOf(1, 2), preview.lines.map { it.lineOrder })
        assertEquals(
            listOf(listOf("Hello"), listOf("Sing it", "again")),
            preview.lines.map { line -> line.acceptedPoints.map { it.quote } },
        )
        assertTrue(preview.lines.all { it.invalidPoints.isEmpty() })
    }

    @Test
    fun `a bad quote is quoted with its reason next to the accepted point`() {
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

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        assertEquals(1, preview.validPointCount)
        assertEquals(1, preview.invalidPointCount)
        assertEquals(0, preview.emptyPointLineCount)
        assertTrue(preview.lineErrors.isEmpty())
        // AC: the invalid *quote* is visible, not just a count.
        val invalid = preview.invalidPoints.single()
        assertEquals(line.lineKey, invalid.lineKey)
        assertEquals(1, invalid.lineOrder)
        assertEquals("Goodbye", invalid.quote)
        assertEquals("tense", invalid.type)
        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, invalid.issue)
        // AC: the *reason* is visible, in learner wording rather than an enum name.
        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE.message(), invalid.reason)
        // One physical line is drawn once, with both verdicts on it.
        val previewLine = preview.lines.single()
        assertEquals("Hello", previewLine.acceptedPoints.single().quote)
        assertEquals(listOf("Goodbye"), previewLine.invalidPoints.map { it.quote })
    }

    @Test
    fun `a matched line without points is still visible and explained`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(lines = listOf(packLine(line, points = emptyList())), expectation = expectationFor(lines))

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        // AC: the line is not silently dropped from the preview.
        assertEquals(1, preview.totalLyricLineCount)
        val previewLine = preview.lines.single()
        assertEquals(line.lineKey, previewLine.lineKey)
        assertTrue(previewLine.acceptedPoints.isEmpty())
        assertTrue(previewLine.invalidPoints.isEmpty())
        // There is no point to quote, so the line itself is shown empty and the
        // count names it; padding it into invalidPoints would count a point that
        // never existed.
        assertTrue(preview.invalidPoints.isEmpty())
        assertEquals(0, preview.invalidPointCount)
        assertEquals(1, preview.emptyPointLineCount)
        assertTrue(preview.lineErrors.isEmpty())
        assertEquals(0, preview.validPointCount)
        // The plan accepts nothing for this line, so nothing is covered — but it
        // did attach, so the line is not uncovered either: it is the one skipped
        // line, which the preview shows rather than hiding.
        assertEquals(1, preview.skippedLineCount)
        assertEquals(0, preview.coveredLineCount)
        assertEquals(0, preview.uncoveredLineCount)
    }

    @Test
    fun `an unknown line key is a skipped line, not an invalid point`() {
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

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        assertEquals(1, preview.skippedLineCount)
        // A line that never matched has no point verdicts: quoting its points as
        // "invalid" would invent a reason T14.4 never gave.
        assertTrue(preview.invalidPoints.isEmpty())
        assertEquals(0, preview.invalidPointCount)
        assertEquals(0, preview.emptyPointLineCount)
        // AC: the skipped line itself is named, with a learner-readable reason.
        val error = preview.lineErrors.single()
        assertEquals(unknown.lineKey, error.lineKey)
        assertNull(error.lineOrder)
        assertEquals(GrammarPackLineErrorReason.LINE_KEY_INVALID, error.reason)
        assertEquals(GrammarPackLineErrorReason.LINE_KEY_INVALID.message(), error.message)
        assertTrue(error.message.isNotBlank())
        assertEquals(listOf(known.lineKey), preview.lines.map { it.lineKey })
        assertEquals(1, preview.validPointCount)
    }

    @Test
    fun `a text mismatch is a line error with the current row order`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(
                packLine(
                    line,
                    points = listOf(point(quote = "Hello")),
                    hash = "a-stale-text-hash",
                ),
            ),
            expectation = expectationFor(lines),
        )

        val plan = planFor(pack, lines)
        // The plan and the preview take the same wording from the enum.
        assertEquals(
            GrammarPackLineErrorReason.TEXT_MISMATCH.message(),
            plan.skippedLines.single().detail,
        )

        val preview = buildGrammarPackPreview(plan, lines)

        val error = preview.lineErrors.single()
        assertEquals(line.lineKey, error.lineKey)
        assertEquals(1, error.lineOrder)
        assertEquals(GrammarPackLineErrorReason.TEXT_MISMATCH, error.reason)
        assertEquals(GrammarPackLineErrorReason.TEXT_MISMATCH.message(), error.message)
        // A line error is never an invalid quote, and it draws no lyric row.
        assertTrue(preview.invalidPoints.isEmpty())
        assertEquals(0, preview.invalidPointCount)
        assertTrue(preview.lines.isEmpty())
        assertEquals(1, preview.skippedLineCount)
    }

    @Test
    fun `a language mismatch is a line error with the current row order`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(
                packLine(
                    line,
                    points = listOf(point(quote = "Hello")),
                    language = "ja",
                ),
            ),
            expectation = expectationFor(lines),
        )

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        val error = preview.lineErrors.single()
        assertEquals(line.lineKey, error.lineKey)
        assertEquals(1, error.lineOrder)
        assertEquals(GrammarPackLineErrorReason.LANGUAGE_MISMATCH, error.reason)
        assertEquals(GrammarPackLineErrorReason.LANGUAGE_MISMATCH.message(), error.message)
        assertTrue(preview.invalidPoints.isEmpty())
        assertEquals(0, preview.invalidPointCount)
    }

    @Test
    fun `a repeated key is a line error with the current row order`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(
                packLine(line, points = listOf(point(quote = "Hello"))),
                packLine(line, points = listOf(point(quote = "world"))),
            ),
            expectation = expectationFor(lines),
        )

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        val error = preview.lineErrors.single()
        assertEquals(line.lineKey, error.lineKey)
        assertEquals(1, error.lineOrder)
        assertEquals(GrammarPackLineErrorReason.DUPLICATE_LINE_KEY, error.reason)
        assertEquals(GrammarPackLineErrorReason.DUPLICATE_LINE_KEY.message(), error.message)
        assertTrue(preview.invalidPoints.isEmpty())
        assertEquals(1, preview.validPointCount)
        assertEquals(1, preview.skippedLineCount)
    }

    @Test
    fun `line errors sort unknown keys last by key`() {
        val known = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(known)
        val unknown = GrammarLine(
            lineKey = "en|A line this song never had|1",
            text = null,
            textHash = null,
            language = null,
            points = emptyList(),
        )
        val blank = GrammarLine(
            lineKey = "",
            text = null,
            textHash = null,
            language = null,
            points = emptyList(),
        )
        val pack = packFor(
            lines = listOf(blank, unknown, packLine(known, points = listOf(point(quote = "Hello")))),
            expectation = expectationFor(lines),
        )

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        assertEquals(2, preview.lineErrors.size)
        // Two unknown keys sort by key after every key that resolves to a row.
        assertEquals(listOf("", unknown.lineKey), preview.lineErrors.map { it.lineKey })
        assertTrue(preview.lineErrors.all { it.lineOrder == null })
        assertTrue(preview.lineErrors.all { it.reason == GrammarPackLineErrorReason.LINE_KEY_INVALID })
    }

    @Test
    fun `a rejected pack shows the rejection and no counts`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val pack = packFor(
            lines = listOf(packLine(line, points = listOf(point(quote = "Hello")))),
            expectation = expectationFor(lines),
        )
        val staleExpectation = expectationFor(lines).copy(lyricsFingerprint = OTHER_FINGERPRINT)
        val plan = planGrammarPackImport(pack, staleExpectation, lines, metadataWarningsConfirmed = true)

        val preview = buildGrammarPackPreview(plan, lines)

        assertEquals(GrammarPackImportDecision.REJECTED, preview.decision)
        assertEquals(plan.rejection?.message(), preview.rejectionMessage)
        assertFalse(preview.rejectionMessage.isNullOrBlank())
        assertEquals(0, preview.validPointCount)
        assertEquals(0, preview.invalidPointCount)
        assertEquals(0, preview.coveredLineCount)
        assertEquals(0, preview.skippedLineCount)
        assertTrue(preview.lines.isEmpty())
        assertTrue(preview.invalidPoints.isEmpty())
        // Nothing was judged, but the song still has one line to report.
        assertEquals(1, preview.totalLyricLineCount)
    }

    @Test
    fun `a metadata warning renders one message per reason`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(line)
        val expectation = expectationFor(lines)
        val pack = packFor(
            lines = listOf(packLine(line, points = listOf(point(quote = "Hello")))),
            expectation = expectation,
            manifestTrackFingerprint = "another-source",
            manifestPrimaryLanguage = null,
        )

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        assertEquals(GrammarPackImportDecision.NEEDS_CONFIRMATION, preview.decision)
        assertEquals(
            listOf(
                GrammarPackMetadataMismatch.TRACK_FINGERPRINT_DIFFERS,
                GrammarPackMetadataMismatch.PRIMARY_LANGUAGE_UNDECLARED,
            ),
            planFor(pack, lines).warnings,
        )
        assertEquals(
            planFor(pack, lines).warnings.map { it.message() },
            preview.warningMessages,
        )
        assertEquals(2, preview.warningMessages.size)
        assertTrue(preview.warningMessages.all { it.isNotBlank() })
        // The question is shown next to the real coverage, not instead of it.
        assertEquals(1, preview.validPointCount)
    }

    @Test
    fun `an uncovered line is counted but not drawn as an error`() {
        val covered = lyricLine(id = 1, order = 1, text = "Hello world")
        val uncovered = lyricLine(id = 2, order = 2, text = "Sing it again")
        val lines = listOf(covered, uncovered)
        val pack = packFor(
            lines = listOf(packLine(covered, points = listOf(point(quote = "Hello")))),
            expectation = expectationFor(lines),
        )

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        assertEquals(1, preview.uncoveredLineCount)
        assertEquals(2, preview.totalLyricLineCount)
        assertEquals(1, preview.coveredLineCount)
        // Coverage, not an error: no invalid point, no skipped line.
        assertEquals(0, preview.invalidPointCount)
        assertEquals(0, preview.skippedLineCount)
        assertEquals(listOf(covered.lineKey), preview.lines.map { it.lineKey })
    }

    @Test
    fun `lines and invalid points follow the stored order, not the input order`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")
        val third = lyricLine(id = 3, order = 3, text = "One more time")
        // Current rows and pack lines are both deliberately shuffled.
        val lines = listOf(second, third, first)
        val pack = packFor(
            lines = listOf(
                packLine(
                    third,
                    points = listOf(point(quote = "One")),
                ),
                packLine(
                    first,
                    points = listOf(point(quote = "Hello")),
                ),
                packLine(
                    second,
                    points = listOf(
                        point(quote = "Sing it", order = 1),
                        point(quote = "Nope", order = 2, explanation = "Not in the line."),
                    ),
                ),
            ),
            expectation = expectationFor(lines),
        )

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        // Sorted by the order a learner reads, never by the pack's layout.
        assertEquals(listOf(1, 2, 3), preview.lines.map { it.lineOrder })
        assertEquals(3, preview.validPointCount)
        assertEquals(1, preview.invalidPointCount)
        assertEquals(1, preview.skippedLineCount)
        assertEquals(2, preview.invalidPoints.single().lineOrder)
    }

    @Test
    fun `the invalid count lists entries and never double counts skipped points`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")
        val lines = listOf(first, second)
        val pack = packFor(
            lines = listOf(
                packLine(first, points = listOf(point(quote = "Hello"))),
                packLine(
                    second,
                    points = listOf(
                        point(quote = "Gone", order = 1, explanation = "Not in the line."),
                        point(quote = "Also gone", order = 2, explanation = "Not in the line either."),
                    ),
                ),
            ),
            expectation = expectationFor(lines),
        )
        val plan = planFor(pack, lines)
        // The plan counts the skipped points itself; the preview counts the
        // entries it lists. Adding the two would report 4 for these 2 points.
        assertEquals(2, plan.skippedPointCount)

        val preview = buildGrammarPackPreview(plan, lines)

        assertEquals(2, preview.invalidPointCount)
        assertEquals(2, preview.invalidPoints.size)
        assertEquals(listOf("Gone", "Also gone"), preview.invalidPoints.map { it.quote })
        // One physical line was skipped, although two of its points were.
        assertEquals(1, preview.skippedLineCount)
        assertEquals(1, preview.validPointCount)
        assertEquals(2, preview.lines.size)
    }

    @Test
    fun `a repeated key is one skipped line and does not add a point entry`() {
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
                packLine(line, points = listOf(point(quote = "world"))),
            ),
            expectation = expectationFor(lines),
        )

        val preview = buildGrammarPackPreview(planFor(pack, lines), lines)

        // Two entries name this key (one lost point, one duplicate), but a
        // learner reads it as one line, so the count is by key.
        assertEquals(1, preview.skippedLineCount)
        // The duplicate is a line-level refusal: it adds no quoted point, and the
        // line is drawn once, with the point verdicts it actually has.
        assertEquals(listOf("Goodbye"), preview.invalidPoints.map { it.quote })
        val previewLine = preview.lines.single()
        assertEquals(listOf("Hello"), previewLine.acceptedPoints.map { it.quote })
        assertEquals(listOf("Goodbye"), previewLine.invalidPoints.map { it.quote })
        assertEquals(1, preview.coveredLineCount)
    }

    @Test
    fun `every issue and error reason has its own learner sentence`() {
        val issueMessages = GrammarPointIssue.entries.map { it.message() }
        assertTrue(issueMessages.all { it.isNotBlank() })
        // Shown side by side, so a shared sentence would name the wrong reason.
        assertEquals(GrammarPointIssue.entries.size, issueMessages.distinct().size)

        val reasonMessages = GrammarPackLineErrorReason.entries.map { it.message() }
        assertTrue(reasonMessages.all { it.isNotBlank() })
        assertEquals(GrammarPackLineErrorReason.entries.size, reasonMessages.distinct().size)

        val warningMessages = GrammarPackMetadataMismatch.entries.map { it.message() }
        assertTrue(warningMessages.all { it.isNotBlank() })
        assertEquals(GrammarPackMetadataMismatch.entries.size, warningMessages.distinct().size)

        // Point issues and line reasons are listed next to each other, so no two
        // sentences across the two enums may coincide either.
        val allMessages = issueMessages + reasonMessages
        assertEquals(allMessages.size, allMessages.distinct().size)
    }

    /** The plan the preview must agree with, built from the same rows. */
    private fun planFor(pack: GrammarPack, lines: List<LyricLineEntity>) =
        planGrammarPackImport(
            pack = pack,
            expectation = expectationFor(lines),
            currentLines = lines,
            metadataWarningsConfirmed = false,
        )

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
        const val VERSION = "ffff0001-2222-3333-4444-555555555555"

        const val TRACK_FINGERPRINT = "fingerprint-of-source-audio"

        /** A well-formed fingerprint of another lyrics revision. */
        const val OTHER_FINGERPRINT =
            "0000000000000000000000000000000000000000000000000000000000000000"
    }
}
