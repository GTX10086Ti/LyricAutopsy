package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.grammarPointKey
import com.lyricautopsy.app.library.LineKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.12's diff is the only thing that tells a learner what a re-import will
 * change, so it is tested as a pure rule: no database, no file, no network.
 *
 * The four per-point verdicts are pinned apart — added, unchanged, replaced,
 * removed — and one rule is pinned that is easy to get wrong and expensive to get
 * wrong: a line the incoming pack never mentions is **not** a removal
 * ([aLineThePackDoesNotMentionIsUntouchedNotRemoved]). The write path keeps those
 * lines (T14.8), so a diff that called them removed would show a deletion that
 * never happens.
 *
 * Plans are built through [planGrammarPackImport] rather than hand-assembled, so
 * "accepted points only" is the real T14.5 contract and an invalid point is
 * proven to influence nothing.
 */
class GrammarPackReplacementDiffTest {
    @Test
    fun `a line with no stored points is entirely added`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world again")
        val lines = listOf(first)
        val plan = planFor(
            lines,
            listOf(
                packLine(
                    first,
                    points = listOf(
                        point(quote = "Hello", order = 1),
                        point(quote = "again", order = 2, type = "article"),
                    ),
                ),
            ),
        )

        val diff = diffGrammarPack(existing = emptyMap(), plan = plan)

        assertEquals(listOf("Hello", "again"), diff.added.map { it.quote })
        assertTrue(diff.removed.isEmpty())
        assertTrue(diff.replaced.isEmpty())
        assertEquals(0, diff.unchangedCount)
        assertEquals(0, diff.untouchedLineCount)
        assertFalse(diff.isEmpty)
    }

    @Test
    fun `the same points with the same wording are unchanged`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(first)
        val plan = planFor(
            lines,
            listOf(packLine(first, points = listOf(point(quote = "Hello", order = 1)))),
        )
        val existing = mapOf(
            first.lineKey to listOf(ref(first.lineKey, "Hello", order = 1, explanation = EXPLANATION_HELLO)),
        )

        val diff = diffGrammarPack(existing, plan)

        assertEquals(1, diff.unchangedCount)
        assertTrue(diff.added.isEmpty())
        assertTrue(diff.removed.isEmpty())
        assertTrue(diff.replaced.isEmpty())
        // Nothing the learner can see changes, so the panel says exactly that.
        assertTrue(diff.isEmpty)
    }

    @Test
    fun `the same identity with new wording is a replacement`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(first)
        val plan = planFor(
            lines,
            listOf(
                packLine(
                    first,
                    points = listOf(point(quote = "Hello", order = 1, explanation = "new wording")),
                ),
            ),
        )
        val existing = mapOf(
            first.lineKey to listOf(ref(first.lineKey, "Hello", order = 1, explanation = "old wording")),
        )

        val diff = diffGrammarPack(existing, plan)

        assertEquals(1, diff.replaced.size)
        val replacement = diff.replaced.single()
        assertEquals("old wording", replacement.before.explanation)
        assertEquals("new wording", replacement.after.explanation)
        // The identity survived, so it is neither an add nor a remove.
        assertEquals(replacement.before.pointKey, replacement.after.pointKey)
        assertTrue(diff.added.isEmpty())
        assertTrue(diff.removed.isEmpty())
        assertEquals(0, diff.unchangedCount)
        assertFalse(diff.isEmpty)
    }

    @Test
    fun `a point the incoming line no longer carries is removed`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val lines = listOf(first)
        // The pack still names this line, but only with the point that survives.
        val plan = planFor(
            lines,
            listOf(packLine(first, points = listOf(point(quote = "Hello", order = 1)))),
        )
        val existing = mapOf(
            first.lineKey to listOf(
                ref(first.lineKey, "Hello", order = 1),
                ref(first.lineKey, "world", order = 2, type = "collocation"),
            ),
        )

        val diff = diffGrammarPack(existing, plan)

        assertEquals(listOf("world"), diff.removed.map { it.quote })
        assertEquals(1, diff.unchangedCount)
        assertTrue(diff.added.isEmpty())
        assertTrue(diff.replaced.isEmpty())
        // The line was named, so it is not "untouched".
        assertEquals(0, diff.untouchedLineCount)
        assertFalse(diff.isEmpty)
    }

    @Test
    fun `a line the pack does not mention is untouched not removed`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")
        val lines = listOf(first, second)
        // The incoming pack says nothing about the second line at all; T14.8
        // leaves its stored hints in place, so it must not be reported as lost.
        val plan = planFor(
            lines,
            listOf(packLine(first, points = listOf(point(quote = "Hello", order = 1)))),
        )
        val existing = mapOf(
            first.lineKey to listOf(ref(first.lineKey, "Hello", order = 1)),
            second.lineKey to listOf(
                ref(second.lineKey, "Sing it", order = 1, type = "modal"),
                ref(second.lineKey, "again", order = 2),
            ),
        )

        val diff = diffGrammarPack(existing, plan)

        assertTrue("a silent line must not become a removal: ${diff.removed}", diff.removed.isEmpty())
        assertEquals(1, diff.unchangedCount)
        assertEquals(1, diff.untouchedLineCount)
        assertTrue(diff.isEmpty)
    }

    @Test
    fun `a mixed re-import counts every verdict separately`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world again")
        val second = lyricLine(id = 2, order = 2, text = "Sing it one more time")
        val third = lyricLine(id = 3, order = 3, text = "Nothing here")
        val lines = listOf(first, second, third)
        val plan = planFor(
            lines,
            listOf(
                packLine(
                    first,
                    points = listOf(
                        point(quote = "Hello", order = 1, explanation = EXPLANATION_HELLO),
                        point(quote = "world", order = 2, type = "collocation", explanation = "reworded world"),
                        point(quote = "again", order = 3, type = "article"),
                    ),
                ),
                packLine(second, points = listOf(point(quote = "one more", order = 1, type = "preposition"))),
            ),
        )
        val existing = mapOf(
            first.lineKey to listOf(
                ref(first.lineKey, "Hello", order = 1, explanation = EXPLANATION_HELLO),
                ref(first.lineKey, "world", order = 2, type = "collocation", explanation = "old world"),
            ),
            second.lineKey to listOf(ref(second.lineKey, "Sing it", order = 1, type = "modal")),
            third.lineKey to listOf(ref(third.lineKey, "Nothing", order = 1, type = "article")),
        )

        val diff = diffGrammarPack(existing, plan)

        assertEquals(listOf("again", "one more"), diff.added.map { it.quote })
        assertEquals(listOf("Sing it"), diff.removed.map { it.quote })
        assertEquals(listOf("world"), diff.replaced.map { it.after.quote })
        assertEquals("old world", diff.replaced.single().before.explanation)
        assertEquals("reworded world", diff.replaced.single().after.explanation)
        assertEquals(1, diff.unchangedCount)
        // The third line is named by no pack line: kept, counted, not removed.
        assertEquals(1, diff.untouchedLineCount)
        assertFalse(diff.isEmpty)
    }

    @Test
    fun `the diff order does not depend on input order`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world again")
        val second = lyricLine(id = 2, order = 2, text = "Sing it one more time")
        val lines = listOf(first, second)
        val forwards = planFor(
            lines,
            listOf(
                packLine(
                    first,
                    points = listOf(
                        point(quote = "world", order = 2, type = "collocation"),
                        point(quote = "Hello", order = 1),
                    ),
                ),
                packLine(second, points = listOf(point(quote = "time", order = 1, type = "preposition"))),
            ),
        )
        // Same material, every list reversed: lines, and the points of line 1.
        val backwards = planFor(
            lines,
            listOf(
                packLine(second, points = listOf(point(quote = "time", order = 1, type = "preposition"))),
                packLine(
                    first,
                    points = listOf(
                        point(quote = "Hello", order = 1),
                        point(quote = "world", order = 2, type = "collocation"),
                    ),
                ),
            ),
        )
        val existingForwards = linkedMapOf(
            first.lineKey to listOf(ref(first.lineKey, "again", order = 3, type = "article")),
            second.lineKey to listOf(ref(second.lineKey, "Sing it", order = 2, type = "modal")),
        )
        val existingBackwards = linkedMapOf(
            second.lineKey to existingForwards.getValue(second.lineKey),
            first.lineKey to existingForwards.getValue(first.lineKey),
        )

        val a = diffGrammarPack(existingForwards, forwards)
        val b = diffGrammarPack(existingBackwards, backwards)

        assertEquals(a.added, b.added)
        assertEquals(a.removed, b.removed)
        assertEquals(a.replaced, b.replaced)
        // Sorted by line key, then author order: the same list every time.
        assertEquals(a.added, a.added.sortedWith(compareBy({ it.lineKey }, { it.order }, { it.pointKey })))
        assertEquals(a.removed, a.removed.sortedWith(compareBy({ it.lineKey }, { it.order }, { it.pointKey })))
        assertEquals(listOf("Hello", "world", "time"), a.added.map { it.quote })
        assertEquals(listOf("again", "Sing it"), a.removed.map { it.quote })
    }

    private fun planFor(lines: List<LyricLineEntity>, packLines: List<GrammarLine>) =
        planGrammarPackImport(
            pack = packFor(packLines, expectationFor(lines)),
            expectation = expectationFor(lines),
            currentLines = lines,
            metadataWarningsConfirmed = false,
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

    /** A pack echoing [expectation] the way an export would. */
    private fun packFor(lines: List<GrammarLine>, expectation: GrammarPackExpectation) = GrammarPack(
        schemaVersion = GRAMMAR_PACK_SCHEMA_VERSION,
        manifest = GrammarPackManifest(
            trackExternalUuid = expectation.trackExternalUuid,
            trackFingerprint = expectation.trackFingerprint,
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
        lines = lines,
    )

    private fun packLine(line: LyricLineEntity, points: List<GrammarPoint>) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = line.language,
        points = points,
    )

    private fun point(
        quote: String,
        order: Int = 1,
        type: String = "tense",
        explanation: String = "A point about $quote.",
    ) = GrammarPoint(type = type, quote = quote, explanation = explanation, order = order)

    /** A stored-side ref, keyed exactly the way the diff keys the incoming side. */
    private fun ref(
        lineKey: String,
        quote: String,
        order: Int,
        type: String = "tense",
        explanation: String = "A point about $quote.",
    ) = GrammarPointRef(
        lineKey = lineKey,
        pointKey = grammarPointKey(lineKey, type, quote, order),
        type = type,
        quote = quote,
        explanation = explanation,
        order = order,
    )

    private fun lyricLine(id: Long, order: Int, text: String, language: String? = "en") = LyricLineEntity(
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
        const val TRACK_UUID = "55555555-1111-2222-3333-444444444444"
        const val VERSION = "abab0001-2222-3333-4444-555555555555"
        const val TRACK_FINGERPRINT = "fingerprint-of-replacement-track"

        /** The wording one line keeps between the old and the new pack. */
        const val EXPLANATION_HELLO = "A point about Hello."
    }
}
