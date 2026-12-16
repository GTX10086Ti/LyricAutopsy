package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 15, P13: an annotation file is read and judged off-device. Parsing is
 * pure: no DAO, no preferences, no playback — an invalid file can only produce
 * a rejection, and a valid envelope keeps every row with its own reasons.
 */
class ExternalAnnotationFileTest {
    private val lines = listOf(
        line(order = 1, text = "Train Window", start = 820L, end = 1_340L, rawNumber = 41),
        line(order = 2, text = "go go home", start = 2_000L, end = 3_000L, rawNumber = 42),
        line(order = 3, text = "GO again", start = 4_000L, end = 5_000L, rawNumber = 99),
        line(order = 4, text = "Remember your name", start = 7_200L, end = 10_800L, rawNumber = 100),
    )

    private fun parse(json: String, durationMs: Long? = 18_000L): ExternalAnnotationParse =
        ExternalAnnotationFileParser.parse(json, lines, durationMs)

    private fun preview(json: String, durationMs: Long? = 18_000L): List<ExternalAnnotationRow> {
        val result = parse(json, durationMs)
        assertTrue("expected a preview, got $result", result is ExternalAnnotationParse.Preview)
        return (result as ExternalAnnotationParse.Preview).rows
    }

    private fun rejectedReason(json: String, durationMs: Long? = 18_000L): String {
        val result = parse(json, durationMs)
        assertTrue("expected a rejection, got $result", result is ExternalAnnotationParse.Rejected)
        return (result as ExternalAnnotationParse.Rejected).reason
    }

    @Test
    fun malformedJsonIsRejectedWithAUsefulReason() {
        val reason = rejectedReason("{\"version\":1,\"segments\":[")
        assertTrue(reason.contains("无法解析"))
    }

    @Test
    fun unrelatedDocumentsAreRejectedInsteadOfBeingReadAsSegments() {
        val settingsReason = rejectedReason(
            "{\"version\":1,\"settings\":{\"layout\":\"waveform\",\"drag\":1000}}",
        )
        assertTrue("settings file: $settingsReason", settingsReason.contains("设置"))

        val grammarReason = rejectedReason(
            "{\"format\":\"grammar-pack\",\"schemaVersion\":1,\"manifest\":{},\"lines\":[]}",
        )
        assertTrue("grammar pack: $grammarReason", grammarReason.contains("不是外部标注"))
    }

    @Test
    fun missingOrUnsupportedVersionIsRejected() {
        assertTrue(rejectedReason("{\"segments\":[{\"line\":1}]}").contains("version"))
        assertTrue(rejectedReason("{\"version\":2,\"segments\":[]}").contains("2"))
        assertTrue(rejectedReason("{\"version\":\"1\",\"segments\":[]}").contains("version"))
    }

    @Test
    fun segmentsMustBeANonemptyArray() {
        assertTrue(rejectedReason("{\"version\":1}").contains("segments"))
        assertTrue(rejectedReason("{\"version\":1,\"segments\":{}}").contains("数组"))
        assertTrue(rejectedReason("{\"version\":1,\"segments\":[]}").contains("不能为空"))
    }

    @Test
    fun validEnvelopeKeepsUsableRowsAlongsideRowSpecificReasons() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":1,"text":"Train","startMs":820,"endMs":1340},
                {"line":9,"text":"missing","startMs":100,"endMs":200},
                {"line":2,"text":"home","startMs":2000,"endMs":2400,"estimated":true},
                {"line":4,"text":"Remember your name","startMs":7200,"endMs":7100}
            ]}""",
        )
        assertEquals(4, rows.size)
        assertEquals(1, rows[0].index)
        assertTrue(rows[0].usable)
        assertEquals(1, rows[0].matches.single().occurrenceInLine)
        assertFalse(rows[1].usable)
        assertTrue(rows[1].issues.any { it.contains("line") })
        assertTrue(rows[2].usable)
        assertEquals(true, rows[2].estimated)
        assertFalse(rows[3].usable)
        assertTrue(rows[3].issues.any { it.contains("50") })
    }

    @Test
    fun lineIsOneBasedOriginalNumberNeverRawSourceNumber() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":0,"text":"Train","startMs":820,"endMs":1340},
                {"line":5,"text":"Train","startMs":820,"endMs":1340},
                {"line":"2","text":"Train","startMs":820,"endMs":1340},
                {"line":41,"text":"Train","startMs":820,"endMs":1340}
            ]}""",
        )
        assertTrue(rows[0].issues.any { it.contains("1") })
        assertTrue(rows[1].issues.any { it.contains("4") })
        assertTrue(rows[2].issues.any { it.contains("整数") })
        // 41 is a source-file row number, not a prompt line number.
        assertTrue(rows[3].issues.any { it.contains("范围") })
    }

    @Test
    fun excerptMustBeNonemptyExactAndCaseSensitive() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":3,"text":"GO again","startMs":4000,"endMs":4500},
                {"line":3,"text":"go again","startMs":4000,"endMs":4500},
                {"line":3,"text":"   ","startMs":4000,"endMs":4500},
                {"line":3,"text":" GO","startMs":4000,"endMs":4500}
            ]}""",
        )
        assertTrue("exact sung case must match", rows[0].usable)
        assertTrue("case changed: ${rows[1].issues}", rows[1].issues.any { it.contains("节选") })
        assertTrue("blank text: ${rows[2].issues}", rows[2].issues.any { it.contains("节选") })
        assertTrue("leading space: ${rows[3].issues}", rows[3].issues.any { it.contains("节选") })
        assertEquals(0, rows[1].matches.size)
    }

    @Test
    fun endpointsMustBeAbsoluteIntegersWithMinimumRangeAndTrackBounds() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":1,"text":"Train","startMs":-1,"endMs":1340},
                {"line":2,"text":"home","startMs":2000,"endMs":2049},
                {"line":2,"text":"go","startMs":2000,"endMs":2050},
                {"line":3,"text":"GO again","startMs":17900,"endMs":18001},
                {"line":4,"text":"name","startMs":"820","endMs":1340}
            ]}""",
        )
        assertTrue(rows[0].issues.any { it.contains("非负") })
        assertTrue(rows[1].issues.any { it.contains("50") })
        assertTrue("50 ms inclusive: ${rows[2].issues}", rows[2].usable)
        assertTrue(rows[3].issues.any { it.contains("时长") })
        assertTrue(rows[4].issues.any { it.contains("整数") })
    }

    @Test
    fun fractionalEndpointsAreRejectedAsNonIntegerJson() {
        val reason = rejectedReason(
            """{"version":1,"segments":[
                {"line":1,"text":"Train","startMs":820.5,"endMs":1340}
            ]}""",
        )
        assertTrue("fractional endpoint: $reason", reason.contains("小数"))
    }

    @Test
    fun estimatedFlagIsOptionalBooleanAndItsAbsenceClaimsNoVerification() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":1,"text":"Train","startMs":820,"endMs":1340,"estimated":true},
                {"line":1,"text":"Train","startMs":820,"endMs":1340,"estimated":false},
                {"line":1,"text":"Train","startMs":820,"endMs":1340},
                {"line":1,"text":"Train","startMs":820,"endMs":1340,"estimated":"true"}
            ]}""",
        )
        assertEquals(true, rows[0].estimated)
        assertEquals(false, rows[1].estimated)
        assertNull(rows[2].estimated)
        assertTrue(rows[0].verificationLabel.contains("估算"))
        assertNotEquals(rows[0].verificationLabel, rows[1].verificationLabel)
        assertFalse("omitted flag must not claim verification: ${rows[2].verificationLabel}",
            rows[2].verificationLabel.contains("已核实"))
        assertFalse(rows[2].verificationLabel.contains("估算"))
        assertTrue(rows[3].issues.any { it.contains("布尔") })
    }

    @Test
    fun repeatedTextInALineExposesEveryMatchWithoutBindingToTheFirst() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":2,"text":"go","startMs":2000,"endMs":2300}
            ]}""",
        )
        val row = rows.single()
        assertTrue(row.usable)
        assertEquals(2, row.matches.size)
        assertEquals(listOf(0, 3), row.matches.map { it.utf16Start })
        assertEquals(listOf(1, 2), row.matches.map { it.occurrenceInLine })
        assertEquals(listOf(2, 2), row.matches.map { it.occurrencesInLine })
        assertTrue(row.repeatedTextInLine)
        assertNull("a repeated excerpt starts unresolved, never silently bound", row.selectedMatch)
    }

    @Test
    fun repeatedRowsInsideTheFileAreFlagged() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":2,"text":"go","startMs":2000,"endMs":2300},
                {"line":2,"text":"go","startMs":2400,"endMs":2700}
            ]}""",
        )
        assertNull(rows[0].repeatedInFileWith)
        assertEquals(1, rows[1].repeatedInFileWith)
        assertTrue(rows[1].issues.any { it.contains("重复") })
    }

    /**
     * Ticket 14a review / W3: only otherwise-valid rows take part in in-file
     * repeat detection. An invalid-duration row with the same line/excerpt
     * neither registers as a repeat partner nor becomes one, in either order;
     * the valid row keeps its clean issues so the preview never shows a
     * "repeat with row N" hint pointing at a rejected row.
     */
    @Test
    fun rejectedRowNeverMakesAValidRowLookLikeARepeatInEitherOrder() {
        val valid = """{"line":2,"text":"go","startMs":2000,"endMs":2300}"""
        val invalid = """{"line":2,"text":"go","startMs":2400,"endMs":2410}"""
        listOf(listOf(valid, invalid), listOf(invalid, valid)).forEach { segments ->
            val rows = preview("""{"version":1,"segments":[${segments.joinToString(",")}]}""")
            val validRow = rows.single { it.endMs == 2_300L }
            val invalidRow = rows.single { it.endMs == 2_410L }

            assertTrue("valid order ${segments.first()}: ${validRow.issues}", validRow.usable)
            assertTrue(validRow.issues.isEmpty())
            assertNull("a rejected row is not a repeat partner", validRow.repeatedInFileWith)

            assertFalse(invalidRow.usable)
            assertTrue(invalidRow.issues.any { it.contains("50") })
            assertNull("a rejected row is never flagged as a repeat", invalidRow.repeatedInFileWith)
            assertTrue(
                "rejected row must not carry a repeat issue: ${invalidRow.issues}",
                invalidRow.issues.none { it.contains("重复") },
            )
        }

        // Two valid rows are still flagged; a trailing invalid row does not
        // become their partner even when it shares line and excerpt.
        val rows = preview(
            """{"version":1,"segments":[
                {"line":2,"text":"go","startMs":2000,"endMs":2300},
                {"line":2,"text":"go","startMs":2400,"endMs":2410},
                {"line":2,"text":"go","startMs":2500,"endMs":2700}
            ]}""",
        )
        assertNull(rows[0].repeatedInFileWith)
        assertTrue(rows[0].usable)
        assertNull(rows[1].repeatedInFileWith)
        assertFalse(rows[1].usable)
        assertEquals("the later valid row pairs with the first valid row", 1,
            rows[2].repeatedInFileWith)
        assertTrue(rows[2].issues.single().contains("重复"))
        assertTrue(rows[2].canBeApplied)
    }

    @Test
    fun unknownRecordingDurationDoesNotInventATrackBound() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":4,"text":"Remember your name","startMs":7200,"endMs":10800}
            ]}""",
            durationMs = null,
        )
        assertTrue("${rows.single().issues}", rows.single().usable)
    }

    @Test
    fun mixedFixtureReportsSourceEstimateAndDurationForEachRow() {
        val rows = preview(
            """{"version":1,"segments":[
                {"line":1,"text":"Train","startMs":820,"endMs":1340,"estimated":true},
                {"line":2,"text":"home","startMs":2500,"endMs":3000}
            ]}""",
        )
        assertEquals(520L, rows[0].durationMs)
        assertEquals("外部标注 · 本地文件", rows[0].sourceLabel)
        assertEquals(500L, rows[1].durationMs)
    }

    private fun line(
        order: Int,
        text: String,
        start: Long,
        end: Long,
        rawNumber: Int,
    ) = LyricLineEntity(
        trackId = 1L,
        lineOrder = order,
        rawStartTimeMs = start,
        rawEndTimeMs = end,
        rawLineNumber = rawNumber,
        rawText = "[raw]$text",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|1",
    )
}
