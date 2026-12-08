package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.library.LineKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14.3 line matching is a pure rule, so it is tested as data in and data out:
 * no database, no file, no network.
 *
 * The central property is that a line is attached by its **stable key** — and by
 * the `textHash` / `language` echoes around it — never by the row's
 * auto-increment id, which a re-import renumbers. [currentIdsAndOrderDoNotMatter]
 * is the regression that would break first if an id ever leaked into the match.
 *
 * Two rows sharing a key are decided by position in `current`, not by value or
 * id: [theFirstRowListedUnderAKeyOwnsTheMatch] pins that the first one is the
 * target and the second one is uncovered, and that the verdict follows the list
 * order rather than the row's contents.
 */
class GrammarLineMatcherTest {
    @Test
    fun `two pack lines match their current lines by key`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")

        val result = matchGrammarLines(
            packLines = listOf(packLine(first), packLine(second)),
            current = listOf(first, second),
        )

        assertEquals(
            listOf(GrammarLineMatchStatus.MATCHED, GrammarLineMatchStatus.MATCHED),
            result.matches.map { it.status },
        )
        assertSame(first, result.matches[0].matchedLine)
        assertSame(second, result.matches[1].matchedLine)
        assertTrue(result.uncovered.isEmpty())
    }

    @Test
    fun `matching does not depend on database ids or row order`() {
        val first = lyricLine(id = 1, order = 1, text = "Hello world")
        val second = lyricLine(id = 2, order = 2, text = "Sing it again")
        val packLines = listOf(packLine(first), packLine(second))

        // Same content, completely different row ids, and the rows handed in
        // back to front — exactly what a fresh import produces.
        val renumberedFirst = first.copy(lyricLineId = 4_001)
        val renumberedSecond = second.copy(lyricLineId = 4_002)
        val fromRenumberedRows = matchGrammarLines(
            packLines = packLines,
            current = listOf(renumberedSecond, renumberedFirst),
        )

        assertEquals(
            resultSignature(matchGrammarLines(packLines, listOf(first, second))),
            resultSignature(fromRenumberedRows),
        )
        assertSame(renumberedFirst, fromRenumberedRows.matches[0].matchedLine)
        assertSame(renumberedSecond, fromRenumberedRows.matches[1].matchedLine)
    }

    @Test
    fun `a text hash mismatch does not attach the line`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")

        val result = matchGrammarLines(
            packLines = listOf(packLine(line, hash = textHash("Hello world, edited"))),
            current = listOf(line),
        )

        assertEquals(GrammarLineMatchStatus.TEXT_MISMATCH, result.matches.single().status)
        assertNull(result.matches.single().matchedLine)
        // Nothing was attached, so the line is reported as uncovered as well.
        assertEquals(listOf(line), result.uncovered)
    }

    @Test
    fun `a missing text hash skips the text check`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")

        val absent = matchGrammarLines(listOf(packLine(line, hash = null)), listOf(line))
        val blank = matchGrammarLines(listOf(packLine(line, hash = "  ")), listOf(line))

        assertEquals(GrammarLineMatchStatus.MATCHED, absent.matches.single().status)
        assertEquals(GrammarLineMatchStatus.MATCHED, blank.matches.single().status)
    }

    @Test
    fun `a language mismatch does not attach the line`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world", language = "en")

        val result = matchGrammarLines(
            packLines = listOf(packLine(line, language = "ja")),
            current = listOf(line),
        )

        assertEquals(GrammarLineMatchStatus.LANGUAGE_MISMATCH, result.matches.single().status)
        assertNull(result.matches.single().matchedLine)
        assertEquals(listOf(line), result.uncovered)
    }

    @Test
    fun `an untagged pack language skips the language check`() {
        // An empty language is the export's way of saying "this line carries no
        // language of its own", so it can never contradict the stored value.
        val taggedLine = lyricLine(id = 1, order = 1, text = "Hello world", language = "en")
        val untaggedLine = lyricLine(id = 2, order = 2, text = "Hello again", language = null)

        val result = matchGrammarLines(
            packLines = listOf(
                packLine(taggedLine, language = ""),
                packLine(untaggedLine, language = null),
            ),
            current = listOf(taggedLine, untaggedLine),
        )

        assertEquals(
            listOf(GrammarLineMatchStatus.MATCHED, GrammarLineMatchStatus.MATCHED),
            result.matches.map { it.status },
        )
    }

    @Test
    fun `a padded language matches because both sides are trimmed`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world", language = "en")

        // Padding on the pack side is not a difference...
        val paddedPack = matchGrammarLines(
            packLines = listOf(packLine(line, language = " en ")),
            current = listOf(line),
        )
        assertEquals(GrammarLineMatchStatus.MATCHED, paddedPack.matches.single().status)
        assertSame(line, paddedPack.matches.single().matchedLine)

        // ...and neither is padding on the stored side, so the comparison is
        // symmetric rather than trimming one end only.
        val paddedLine = line.copy(
            language = "en ",
            lineKey = LineKey.of("en ", line.normalizedText, 1),
        )
        val paddedCurrent = matchGrammarLines(
            packLines = listOf(packLine(paddedLine, language = "en")),
            current = listOf(paddedLine),
        )
        assertEquals(GrammarLineMatchStatus.MATCHED, paddedCurrent.matches.single().status)
        assertSame(paddedLine, paddedCurrent.matches.single().matchedLine)
    }

    @Test
    fun `a repeated pack key is a duplicate and keeps the first verdict`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")

        val result = matchGrammarLines(
            packLines = listOf(
                packLine(line),
                // The repeat also carries a wrong hash: the duplicate verdict is
                // decided first, so it can neither re-judge nor displace the
                // first line's match.
                packLine(line, hash = textHash("something else")),
            ),
            current = listOf(line),
        )

        assertEquals(GrammarLineMatchStatus.MATCHED, result.matches[0].status)
        assertSame(line, result.matches[0].matchedLine)
        assertEquals(GrammarLineMatchStatus.DUPLICATE_LINE_KEY, result.matches[1].status)
        assertNull(result.matches[1].matchedLine)
        // The single current line stays attached to the first pack line.
        assertTrue(result.uncovered.isEmpty())
    }

    @Test
    fun `an unknown or blank key is invalid`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")

        val result = matchGrammarLines(
            packLines = listOf(
                packLine(line).copy(lineKey = "en|Never in this song|1"),
                packLine(line).copy(lineKey = ""),
                packLine(line).copy(lineKey = "   "),
            ),
            current = listOf(line),
        )

        assertEquals(
            listOf(
                GrammarLineMatchStatus.INVALID_LINE_KEY,
                GrammarLineMatchStatus.INVALID_LINE_KEY,
                GrammarLineMatchStatus.INVALID_LINE_KEY,
            ),
            result.matches.map { it.status },
        )
        assertTrue(result.matches.all { it.matchedLine == null })
        // The two blank keys are not duplicates of each other: a blank key has
        // no identity to duplicate.
        assertEquals(listOf(line), result.uncovered)
    }

    @Test
    fun `current lines without a pack line are uncovered in line order`() {
        val first = lyricLine(id = 11, order = 1, text = "Hello world")
        val second = lyricLine(id = 22, order = 2, text = "Sing it again")
        val third = lyricLine(id = 33, order = 3, text = "One more time")

        // Rows handed in out of order; the uncovered list must still be ordered
        // by `lineOrder`, not by the caller's order.
        val result = matchGrammarLines(
            packLines = listOf(packLine(third), packLine(first)),
            current = listOf(third, second, first),
        )

        assertEquals(listOf(second), result.uncovered)
        // The attached pair is unaffected by the gap.
        assertEquals(
            listOf(GrammarLineMatchStatus.MATCHED, GrammarLineMatchStatus.MATCHED),
            result.matches.map { it.status },
        )
    }

    @Test
    fun `two identical lyric lines keep their own duplicate ordinals`() {
        val firstChorus = lyricLine(id = 1, order = 1, text = "Hold on", ordinal = 1)
        val secondChorus = lyricLine(id = 2, order = 5, text = "Hold on", ordinal = 2)

        // Same text, so the keys differ only in the ordinal: two pack lines are
        // needed, and each must land on its own row instead of being merged.
        assertEquals("en|Hold on|1", firstChorus.lineKey)
        assertEquals("en|Hold on|2", secondChorus.lineKey)

        val result = matchGrammarLines(
            packLines = listOf(packLine(firstChorus), packLine(secondChorus)),
            current = listOf(firstChorus, secondChorus),
        )

        assertEquals(
            listOf(GrammarLineMatchStatus.MATCHED, GrammarLineMatchStatus.MATCHED),
            result.matches.map { it.status },
        )
        assertEquals(1L, result.matches[0].matchedLine?.lyricLineId)
        assertEquals(2L, result.matches[1].matchedLine?.lyricLineId)
        assertTrue(result.uncovered.isEmpty())
    }

    @Test
    fun `one pack line never covers both identical lyric lines`() {
        val firstChorus = lyricLine(id = 1, order = 1, text = "Hold on", ordinal = 1)
        val secondChorus = lyricLine(id = 2, order = 5, text = "Hold on", ordinal = 2)

        val result = matchGrammarLines(
            packLines = listOf(packLine(firstChorus)),
            current = listOf(firstChorus, secondChorus),
        )

        assertEquals(GrammarLineMatchStatus.MATCHED, result.matches.single().status)
        // The twin is a distinct line, so it is uncovered rather than implied.
        assertEquals(listOf(secondChorus), result.uncovered)
    }

    @Test
    fun `two equal rows under one key match the first and uncover the second`() {
        // Same language, text and ordinal, so the same key — only the row id
        // differs, which is exactly what a re-import or a copy produces. The
        // matcher must not collapse them: the first listed row is the target,
        // the second is uncovered, and value equality cannot confuse the two.
        val firstCopy = lyricLine(id = 1, order = 1, text = "Hello world")
        val secondCopy = firstCopy.copy(lyricLineId = 2)

        val result = matchGrammarLines(
            packLines = listOf(packLine(firstCopy)),
            current = listOf(firstCopy, secondCopy),
        )

        val match = result.matches.single()
        assertEquals(GrammarLineMatchStatus.MATCHED, match.status)
        assertSame(firstCopy, match.matchedLine)
        assertEquals(0, match.currentIndex)
        assertEquals(listOf(secondCopy), result.uncovered)
    }

    @Test
    fun `theFirstRowListedUnderAKeyOwnsTheMatch`() {
        val firstCopy = lyricLine(id = 1, order = 1, text = "Hello world")
        val secondCopy = firstCopy.copy(lyricLineId = 2)

        // Same two equal-keyed rows, swapped: the match follows whichever one is
        // listed first, and the other one is the uncovered row. That is the
        // documented "first occurrence owns the key" rule, not an id or value
        // preference.
        val secondFirst = matchGrammarLines(
            packLines = listOf(packLine(firstCopy)),
            current = listOf(secondCopy, firstCopy),
        )

        assertSame(secondCopy, secondFirst.matches.single().matchedLine)
        assertEquals(0, secondFirst.matches.single().currentIndex)
        assertEquals(listOf(firstCopy), secondFirst.uncovered)
    }

    @Test
    fun `empty inputs degrade to invalid and uncovered`() {
        val line = lyricLine(id = 1, order = 1, text = "Hello world")

        val noPackLines = matchGrammarLines(packLines = emptyList(), current = listOf(line))
        assertTrue(noPackLines.matches.isEmpty())
        assertEquals(listOf(line), noPackLines.uncovered)

        val noCurrentLines = matchGrammarLines(
            packLines = listOf(packLine(line)),
            current = emptyList(),
        )
        assertEquals(
            GrammarLineMatchStatus.INVALID_LINE_KEY,
            noCurrentLines.matches.single().status,
        )
        assertTrue(noCurrentLines.uncovered.isEmpty())
    }

    /** Status and attached text, so two runs can be compared without their ids. */
    private fun resultSignature(
        result: GrammarLineMatching,
    ): List<Pair<GrammarLineMatchStatus, String?>> =
        result.matches.map { it.status to it.matchedLine?.normalizedText }

    private fun lyricLine(
        id: Long,
        order: Int,
        text: String,
        language: String? = "en",
        ordinal: Int = 1,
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
        lineKey = LineKey.of(language, text, ordinal),
    )

    /**
     * A pack line echoing [line] the way the prompt asks (key, text, hash and
     * language copied verbatim), with each echo overridable to provoke a
     * mismatch.
     */
    private fun packLine(
        line: LyricLineEntity,
        hash: String? = textHash(line.normalizedText),
        language: String? = line.language,
    ) = GrammarLine(
        lineKey = line.lineKey,
        text = line.normalizedText,
        textHash = hash,
        language = language,
        points = emptyList(),
    )
}
