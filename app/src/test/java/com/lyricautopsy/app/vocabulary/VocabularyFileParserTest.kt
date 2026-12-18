package com.lyricautopsy.app.vocabulary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabularyFileParserTest {
    @Test
    fun parsesBomHeadersQuotedDelimitersEscapedQuotesAndMultilineWithSourceRows() {
        val source = "\uFEFFheadword,meaning,note\r\n" +
            "saw,\"cut with a tool, toothed\",\"says \"\"hi\"\"\"\r\n" +
            "\"line\nbreak\",\"multi\nline\",tail\r\n" +
            "last,plain,end\r\n"

        val outcome = VocabularyFileParser.parse(
            text = source,
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = true,
        ) as VocabularyParseOutcome.Success
        val file = outcome.file

        assertEquals(listOf("headword", "meaning", "note"), file.header)
        assertEquals(3, file.columnCount)
        assertEquals(3, file.dataRecords.size)

        val first = file.dataRecords[0]
        assertEquals(2, first.sourceRowNumber)
        assertEquals(listOf("saw", "cut with a tool, toothed", "says \"hi\""), first.cells)

        val second = file.dataRecords[1]
        assertEquals(3, second.sourceRowNumber)
        assertEquals(listOf("line\nbreak", "multi\nline", "tail"), second.cells)

        // The multiline record consumed physical lines 3-5; row 4 starts on 6.
        val third = file.dataRecords[2]
        assertEquals(6, third.sourceRowNumber)
        assertEquals(listOf("last", "plain", "end"), third.cells)
    }

    @Test
    fun parsesTsvWithoutHeadersAndKeepsPhysicalStartLineAcrossMultiline() {
        val source = "a\tb\tc\n\"multi\nline\"\td\t\"x\"\"y\""
        val file = (VocabularyFileParser.parse(
            text = source,
            delimiter = VocabularyImportDelimiter.TSV,
            hasHeaders = false,
        ) as VocabularyParseOutcome.Success).file

        assertEquals(null, file.header)
        assertEquals(2, file.dataRecords.size)
        assertEquals(1, file.dataRecords[0].sourceRowNumber)
        assertEquals(listOf("a", "b", "c"), file.dataRecords[0].cells)
        assertEquals(2, file.dataRecords[1].sourceRowNumber)
        assertEquals(listOf("multi\nline", "d", "x\"y"), file.dataRecords[1].cells)
    }

    @Test
    fun blankLinesAreSkippedWithoutShiftingLaterSourceRows() {
        val source = "a,b\n\nc,d\n"
        val file = (VocabularyFileParser.parse(
            text = source,
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = false,
        ) as VocabularyParseOutcome.Success).file

        assertEquals(2, file.dataRecords.size)
        assertEquals(1, file.dataRecords[0].sourceRowNumber)
        assertEquals(3, file.dataRecords[1].sourceRowNumber)
        assertEquals(listOf("c", "d"), file.dataRecords[1].cells)
    }

    @Test
    fun keepsTrailingEmptyCellAndEmptyFieldsBetweenDelimiters() {
        val file = (VocabularyFileParser.parse(
            text = "a,,\n",
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = false,
        ) as VocabularyParseOutcome.Success).file

        assertEquals(1, file.dataRecords.size)
        assertEquals(listOf("a", "", ""), file.dataRecords[0].cells)

        val trailingDelimiter = (VocabularyFileParser.parse(
            text = "a,",
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = false,
        ) as VocabularyParseOutcome.Success).file
        assertEquals(listOf("a", ""), trailingDelimiter.dataRecords.single().cells)
    }

    @Test
    fun reportsUnclosedQuoteAndExtraCharactersAfterClosingQuote() {
        val unclosed = VocabularyFileParser.parse(
            text = "a,\"b\nc",
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = false,
        ) as VocabularyParseOutcome.Failure
        assertTrue(unclosed.reason.contains("第 1 行"))
        assertTrue(unclosed.reason.contains("引号未闭合"))

        val extra = VocabularyFileParser.parse(
            text = "\"a\"b,c",
            delimiter = VocabularyImportDelimiter.CSV,
            hasHeaders = false,
        ) as VocabularyParseOutcome.Failure
        assertTrue(extra.reason.contains("多余字符"))
    }

    @Test
    fun emptyOrBomOnlyTextProducesNoRecords() {
        listOf("", "\uFEFF", "\n\n").forEach { text ->
            val file = (VocabularyFileParser.parse(
                text = text,
                delimiter = VocabularyImportDelimiter.CSV,
                hasHeaders = true,
            ) as VocabularyParseOutcome.Success).file
            assertEquals(null, file.header)
            assertTrue(file.dataRecords.isEmpty())
            assertEquals(0, file.columnCount)
        }
    }
}
