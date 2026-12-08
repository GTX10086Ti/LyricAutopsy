package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.4 grammar point validation is a pure rule over data, so it is tested as
 * data in and data out: no database, no file, no network.
 *
 * Every case drives the validator through a real [matchGrammarLines] run rather
 * than fabricating a MATCHED entry, so the tests also pin that validation only
 * sees lines the matcher actually attached.
 */
class GrammarPointValidatorTest {
    // 1
    @Test
    fun `a legal English point passes`() {
        val line = lyricLine("Every memory seems to linger")
        val verdict = validate(
            line,
            GrammarPoint("tense", "seems to", "Present-simple perception verb.", 1),
        )

        assertNull(verdict.points.single().issue)
        assertEquals("en|Every memory seems to linger|1", verdict.lineKey)
    }

    // 2
    @Test
    fun `a quote that is not an exact substring is rejected`() {
        val line = lyricLine("Every memory seems to linger")

        val wrongCase = validate(
            line,
            GrammarPoint("article", "Memory", "Case differs from the line.", 1),
        )
        val extraSpace = validate(
            line,
            GrammarPoint("article", "Every  memory", "The line has one space.", 1),
        )

        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, wrongCase.points.single().issue)
        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, extraSpace.points.single().issue)
    }

    // 3
    @Test
    fun `a Japanese particle is legal while an English-only type on an English line is not`() {
        val japanese = lyricLine("君の名前を呼ぶ", language = "ja")
        val english = lyricLine("Every memory seems to linger", language = "en")

        val particle = validate(
            japanese,
            GrammarPoint("particle", "を", "Marks the direct object.", 1),
        )
        val japaneseNameOnEnglish = validate(
            english,
            GrammarPoint("助詞", "memory", "Uses a Japanese type name on English.", 1),
        )

        assertNull(particle.points.single().issue)
        assertEquals(GrammarPointIssue.UNSUPPORTED_TYPE, japaneseNameOnEnglish.points.single().issue)
    }

    // 4
    @Test
    fun `an English-only type is unsupported on a Japanese line`() {
        val japanese = lyricLine("君の名前を呼ぶ", language = "ja")

        val verdict = validate(
            japanese,
            GrammarPoint("article", "名前", "English category, Japanese line.", 1),
        )

        assertEquals(GrammarPointIssue.UNSUPPORTED_TYPE, verdict.points.single().issue)
    }

    // 5
    @Test
    fun `order below one and a repeated order are both invalid`() {
        val line = lyricLine("Every memory seems to linger")

        val zero = validate(
            line,
            GrammarPoint("article", "memory", "Order must start at one.", 0),
        )
        val repeated = validate(
            line,
            GrammarPoint("article", "memory", "First point takes order two.", 2),
            GrammarPoint("tense", "seems", "Same order, later point.", 2),
        )

        assertEquals(GrammarPointIssue.INVALID_ORDER, zero.points.single().issue)
        assertNull(repeated.points[0].issue)
        assertEquals(GrammarPointIssue.INVALID_ORDER, repeated.points[1].issue)
    }

    // 6
    @Test
    fun `a repeated type and quote in one line is a duplicate`() {
        val line = lyricLine("Every memory seems to linger")

        val verdict = validate(
            line,
            GrammarPoint("article", "memory", "First explanation.", 1),
            // Same type and quote with a distinct order, so the duplicate rule —
            // not the order rule — is the one that fires.
            GrammarPoint("Article ", "memory", "Second explanation.", 2),
        )

        assertNull(verdict.points[0].issue)
        assertEquals(GrammarPointIssue.DUPLICATE_POINT, verdict.points[1].issue)
    }

    // 7
    @Test
    fun `an explanation of 280 passes and 281 is too long`() {
        val line = lyricLine("Every memory seems to linger")

        val atLimit = validate(
            line,
            GrammarPoint("article", "memory", "a".repeat(GRAMMAR_EXPLANATION_MAX_LENGTH), 1),
        )
        val overLimit = validate(
            line,
            GrammarPoint("article", "memory", "a".repeat(GRAMMAR_EXPLANATION_MAX_LENGTH + 1), 1),
        )

        assertNull(atLimit.points.single().issue)
        assertEquals(GrammarPointIssue.EXPLANATION_TOO_LONG, overLimit.points.single().issue)
    }

    // 8
    @Test
    fun `markup, event handlers and urls are unsafe`() {
        val line = lyricLine("Every memory seems to linger")

        val script = validate(
            line,
            GrammarPoint("article", "memory", "Use it like <script>alert(1)</script>.", 1),
        )
        val handler = validate(
            line,
            GrammarPoint("article", "memory", "See onerror=alert(1) for details.", 1),
        )
        val url = validate(
            line,
            GrammarPoint("article", "memory", "Reference https://example.com/grammar.", 1),
        )
        // The two handlers added alongside onerror/onclick: both are refused
        // for the same reason, so a renderer never sees an event attribute.
        val loaded = validate(
            line,
            GrammarPoint("article", "memory", "Fires onload=alert(1) here.", 1),
        )
        val hovered = validate(
            line,
            GrammarPoint("article", "memory", "Fires onmouseover=alert(1) here.", 1),
        )

        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, script.points.single().issue)
        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, handler.points.single().issue)
        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, url.points.single().issue)
        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, loaded.points.single().issue)
        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, hovered.points.single().issue)
    }

    // 9
    @Test
    fun `blank type, quote or explanation is an empty field`() {
        val line = lyricLine("Every memory seems to linger")

        val blankType = validate(line, GrammarPoint("  ", "memory", "Explanation.", 1))
        val blankQuote = validate(line, GrammarPoint("article", " ", "Explanation.", 1))
        val blankExplanation = validate(line, GrammarPoint("article", "memory", "\t", 1))

        assertEquals(GrammarPointIssue.EMPTY_FIELD, blankType.points.single().issue)
        assertEquals(GrammarPointIssue.EMPTY_FIELD, blankQuote.points.single().issue)
        assertEquals(GrammarPointIssue.EMPTY_FIELD, blankExplanation.points.single().issue)
    }

    // 10
    @Test
    fun `an unmatched pack line yields no validation entry`() {
        val line = lyricLine("Every memory seems to linger")
        val stale = packLine(line, GrammarPoint("article", "memory", "Fine point.", 1))
            .copy(lineKey = "en|A line that was removed|1")

        val result = validateGrammarPoints(
            matchGrammarLines(
                packLines = listOf(stale, packLine(line)),
                current = listOf(line),
            ),
        )

        // Only the matched line is validated, and its empty point list is still
        // reported as an entry so a preview can say "no hints here".
        assertEquals(listOf(line.lineKey), result.map { it.lineKey })
        assertTrue(result.single().points.isEmpty())
    }

    // 11
    @Test
    fun `a line with no language tag falls back to the English whitelist`() {
        val line = lyricLine("Every memory seems to linger", language = null)

        val verdict = validate(
            line,
            GrammarPoint("article", "memory", "English by default.", 1),
            // The pack carries no language either, so the documented English
            // fallback is what accepts this type.
        )

        assertNull(verdict.points.single().issue)
    }

    // 12
    @Test
    fun `a failing point never claims an order or a type quote pair`() {
        val line = lyricLine("Every memory seems to linger")

        val verdict = validate(
            line,
            // Fails on the quote, so it takes neither order 1 nor (article, memory).
            GrammarPoint("article", "memories", "Not in the line.", 1),
            GrammarPoint("article", "memory", "The legal point with the same order.", 1),
        )

        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, verdict.points[0].issue)
        assertNull(verdict.points[1].issue)
    }

    // 13
    @Test
    fun `an over-long explanation carrying markup is unsafe rather than too long`() {
        val line = lyricLine("Every memory seems to linger")
        val script = "<script>" + "a".repeat(GRAMMAR_EXPLANATION_MAX_LENGTH + 1 - "<script>".length)

        val verdict = validate(line, GrammarPoint("article", "memory", script, 1))

        // Exactly the boundary length, so only the rule *order* decides: safety
        // is judged before length, and a dangerous field is never reported as a
        // harmless wall of text.
        assertEquals(GRAMMAR_EXPLANATION_MAX_LENGTH + 1, script.length)
        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, verdict.points.single().issue)
    }

    // 14
    @Test
    fun `a repeated order never masks unsafe content`() {
        val line = lyricLine("Every memory seems to linger")

        val verdict = validate(
            line,
            // Fails on the quote, so it never claims order 2 — the pack still
            // carries two points with order 2.
            GrammarPoint("article", "memories", "Not in the line.", 2),
            GrammarPoint("tense", "seems", "See https://example.com for order two.", 2),
        )

        assertEquals(GrammarPointIssue.QUOTE_NOT_IN_LINE, verdict.points[0].issue)
        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, verdict.points[1].issue)
    }

    // 15
    @Test
    fun `a data uri is unsafe while an ordinary word containing data is not`() {
        val line = lyricLine("Every memory seems to linger")

        val ordinary = validate(
            line,
            GrammarPoint("article", "memory", "Check the metadata: it names the case.", 1),
        )
        val image = validate(
            line,
            GrammarPoint("article", "memory", "Shown as data:image/png;base64,AAAA.", 1),
        )
        val text = validate(
            line,
            GrammarPoint("article", "memory", "Shown as data:text/plain;base64,AAAA.", 1),
        )

        // `data:` alone would have rejected the innocent "metadata:" too; only
        // the two data-URI forms are refused.
        assertNull(ordinary.points.single().issue)
        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, image.points.single().issue)
        assertEquals(GrammarPointIssue.UNSAFE_CONTENT, text.points.single().issue)
    }

    // 16
    @Test
    fun `a fourth point on one line is too many`() {
        val line = lyricLine("Every memory seems to linger")

        val verdict = validate(
            line,
            GrammarPoint("article", "Every", "First.", 1),
            GrammarPoint("tense", "seems", "Second.", 2),
            GrammarPoint("modal", "to", "Third.", 3),
            GrammarPoint("collocation", "linger", "Fourth.", 4),
        )

        // The cap is three per line, so the first three stand and only the
        // surplus is flagged.
        assertNull(verdict.points[0].issue)
        assertNull(verdict.points[1].issue)
        assertNull(verdict.points[2].issue)
        assertEquals(GrammarPointIssue.TOO_MANY_POINTS, verdict.points[3].issue)
    }

    // 17
    @Test
    fun `a rejected point does not buy back a line slot`() {
        val line = lyricLine("Every memory seems to linger")

        val verdict = validate(
            line,
            GrammarPoint("article", "Every", "First.", 1),
            GrammarPoint("articles", "memory", "Unsupported type.", 2),
            GrammarPoint("tense", "seems", "Third, still within the cap.", 2),
            GrammarPoint("collocation", "linger", "Fourth in the line.", 3),
        )

        assertEquals(GrammarPointIssue.UNSUPPORTED_TYPE, verdict.points[1].issue)
        // The failed point reserved neither order 2 nor a slot: the third point
        // takes order 2, but it is still the third point of the line.
        assertNull(verdict.points[0].issue)
        assertNull(verdict.points[2].issue)
        assertEquals(GrammarPointIssue.TOO_MANY_POINTS, verdict.points[3].issue)
    }

    private fun validate(line: LyricLineEntity, vararg points: GrammarPoint): GrammarLinePointValidation =
        validateGrammarPoints(
            matchGrammarLines(packLines = listOf(packLine(line, *points)), current = listOf(line)),
        ).single()

    private fun packLine(line: LyricLineEntity, vararg points: GrammarPoint) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = textHash(line.normalizedText),
        language = line.language,
        points = points.toList(),
    )

    private fun lyricLine(text: String, language: String? = "en") = LyricLineEntity(
        lyricLineId = 1L,
        trackId = 1L,
        lineOrder = 1,
        rawStartTimeMs = 1_000L,
        rawEndTimeMs = null,
        rawLineNumber = 1,
        rawText = "[00:01.00]$text",
        startTimeMs = 1_000L,
        endTimeMs = 2_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = language,
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = LineKey.of(language.orEmpty(), text, 1),
    )
}
