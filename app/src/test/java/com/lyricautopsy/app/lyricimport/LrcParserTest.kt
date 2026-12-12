package com.lyricautopsy.app.lyricimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun `multiple timestamps metadata tags and empty lines are handled`() {
        val lrc = """
            [ti:Midnight Static]
            [ar:Northbound]
            [al:Night Drive]
            [by:Someone]
            [re:LyricAutopsy]
            [00:12.00][00:24.50]Every memory seems to linger

            [00:30.05]A silver signal fades away
        """.trimIndent()

        val result = parseSuccess(lrc)

        assertEquals(3, result.lines.size)
        assertEquals(listOf(12_000L, 24_500L), result.lines.take(2).map { it.startTimeMs })
        assertEquals("Every memory seems to linger", result.lines[0].text)
        assertEquals("Every memory seems to linger", result.lines[1].text)
        assertEquals("[00:12.00][00:24.50]Every memory seems to linger", result.lines[0].rawLine)
        assertEquals(6, result.lines[0].lineNumber)
        assertEquals(30_050L, result.lines[2].startTimeMs)
        assertEquals(1, result.skippedEmptyLines)
        assertTrue(result.lines.all { it.lineLanguage == null })
        assertTrue(result.lines.all { it.endTimeMs == null })
        assertEquals("Midnight Static", result.title)
        assertEquals("Northbound", result.artist)
    }

    @Test
    fun `global offset metadata shifts every start time`() {
        val result = parseSuccess(
            """
            [offset:+500]
            [00:01.00]First line
            [00:02.00]Second line
            """.trimIndent(),
        )

        assertEquals(500L, result.globalOffsetMs)
        assertEquals(listOf(1_500L, 2_500L), result.lines.map { it.startTimeMs })
    }

    @Test
    fun `global offset appearing after lyric lines applies to every line`() {
        val result = parseSuccess(
            """
            [00:10.00]first
            [00:20.00]second
            [offset:500]
            [00:30.00]third
            """.trimIndent(),
        )

        assertEquals(500L, result.globalOffsetMs)
        assertEquals(
            listOf(10_500L, 20_500L, 30_500L),
            result.lines.map { it.startTimeMs },
        )
    }

    @Test
    fun `negative global offset applies to all lines and never produces negative starts`() {
        val result = parseSuccess(
            """
            [offset:-300]
            [00:00.10]Too early
            [00:01.00]Fine
            """.trimIndent(),
        )

        assertEquals(-300L, result.globalOffsetMs)
        assertEquals(listOf(0L, 700L), result.lines.map { it.startTimeMs })
    }

    @Test
    fun `inline offset affects only its own line`() {
        val result = parseSuccess(
            """
            [00:10.00]Line with offset <+250>
            [00:12.00]Plain line
            """.trimIndent(),
        )

        assertEquals(10_250L, result.lines[0].startTimeMs)
        assertEquals("Line with offset", result.lines[0].text)
        assertEquals(12_000L, result.lines[1].startTimeMs)
    }

    @Test
    fun `enhanced lrc inline timing is stripped from text and kept for later layers`() {
        val result = parseSuccess(
            """
            [00:05.00]Karaoke <00:05.50> line <00:06.00>
            """.trimIndent(),
        )

        assertEquals("Karaoke line", result.lines[0].text)
        assertEquals(listOf(5_500L, 6_000L), result.lines[0].inlineTimingMs)
        assertEquals(5_000L, result.lines[0].startTimeMs)
    }

    @Test
    fun `spaces between adjacent timestamps are tolerated`() {
        val result = parseSuccess("[00:12.00]  [00:24.50]  Shared lyric")

        assertEquals(listOf(12_000L, 24_500L), result.lines.map { it.startTimeMs })
        assertEquals("Shared lyric", result.lines[0].text)
    }

    @Test
    fun `malformed bracket identifies its cause`() {
        val failure = parseFailure(LrcParser.parse("[00:xy]Bad bracket"))

        assertEquals(1, failure.lineNumber)
        assertTrue(failure.reason.contains("格式无效"))
    }

    @Test
    fun `timestamp precision from tenths to milliseconds is supported`() {
        val result = parseSuccess(
            """
            [0:0]Zero
            [01:02.5]Tenths
            [01:03:12]Hundredths
            [01:04.123]Milliseconds
            """.trimIndent(),
        )

        assertEquals(
            listOf(0L, 62_500L, 63_120L, 64_123L),
            result.lines.map { it.startTimeMs },
        )
    }

    @Test
    fun `malformed timestamp identifies line number and cause`() {
        val outcome = LrcParser.parse(
            """
            [00:01.00]Good line
            [00:61.00]Bad seconds
            """.trimIndent(),
        )

        val failure = parseFailure(outcome)
        assertEquals(2, failure.lineNumber)
        assertTrue(failure.reason.contains("秒"))
        assertTrue(failure.describe().contains("第 2 行"))
    }

    @Test
    fun `invalid offset identifies cause`() {
        val failure = parseFailure(
            LrcParser.parse(
                """
                [offset:abc]
                [00:01.00]Line
                """.trimIndent(),
            ),
        )

        assertEquals(1, failure.lineNumber)
        assertTrue(failure.reason.contains("offset"))
    }

    @Test
    fun `line without timestamp identifies cause`() {
        val failure = parseFailure(LrcParser.parse("[00:01.00]Good\norphan line"))

        assertEquals(2, failure.lineNumber)
        assertTrue(failure.reason.contains("时间戳"))
    }

    @Test
    fun `empty and metadata only files identify cause`() {
        val empty = parseFailure(LrcParser.parse("  \n\n"))
        assertEquals(1, empty.lineNumber)
        assertTrue(empty.reason.contains("没有可解析"))

        val metadataOnly = parseFailure(LrcParser.parse("[ti:Only metadata]"))
        assertTrue(metadataOnly.reason.contains("没有可解析"))
    }

    @Test
    fun `byte order mark is removed before parsing`() {
        val result = parseSuccess("\uFEFF[00:02.00]First line")

        assertEquals(listOf(2_000L), result.lines.map { it.startTimeMs })
        assertEquals("First line", result.lines[0].text)
    }

    private fun parseSuccess(lrc: String): LrcParseResult {
        val outcome = LrcParser.parse(lrc)
        assertTrue(outcome is LrcParseOutcome.Success)
        return (outcome as LrcParseOutcome.Success).result
    }

    private fun parseFailure(outcome: LrcParseOutcome): LrcParseFailure {
        assertTrue(outcome is LrcParseOutcome.Failure)
        return (outcome as LrcParseOutcome.Failure).failure
    }
}
