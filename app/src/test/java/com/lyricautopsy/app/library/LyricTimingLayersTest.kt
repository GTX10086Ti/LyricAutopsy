package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricTimingLayersTest {
    @Test
    fun `raw and normalized layers stay independent when word timing exists`() {
        val layers = LyricTimingLayers.from(
            entity(
                rawStart = 1_000L,
                rawEnd = 1_600L,
                start = 1_000L,
                end = 1_600L,
                source = LyricTimingSource.RAW,
                inlineTiming = "1300,1450,1600,1800",
            ),
        )

        assertEquals(1_000L, layers.raw.startTimeMs)
        assertEquals(1_600L, layers.raw.endTimeMs)
        assertEquals(1_000L, layers.normalized.startTimeMs)
        assertEquals(1_600L, layers.normalized.endTimeMs)
        assertEquals(LyricTimingSource.RAW, layers.normalized.source)
        assertEquals(listOf(1_300L, 1_450L, 1_600L, 1_800L), layers.wordTimingMs)
        assertEquals(4, layers.wordTimingSegmentCount)
        assertTrue(layers.hasWordTiming)
    }

    @Test
    fun `word timing stays in its own layer and leaves raw and normalized untouched`() {
        val withWordTiming = LyricTimingLayers.from(
            entity(
                rawStart = 2_000L,
                rawEnd = 3_000L,
                start = 2_000L,
                end = 4_000L,
                source = LyricTimingSource.DERIVED,
                inlineTiming = "2100,2600,2900,3100",
            ),
        )

        assertEquals(2_000L, withWordTiming.raw.startTimeMs)
        assertEquals(3_000L, withWordTiming.raw.endTimeMs)
        assertEquals(2_000L, withWordTiming.normalized.startTimeMs)
        assertEquals(4_000L, withWordTiming.normalized.endTimeMs)
        assertEquals(LyricTimingSource.DERIVED, withWordTiming.normalized.source)
        assertEquals(4, withWordTiming.wordTimingMs.size)
    }

    @Test
    fun `manual correction layer is always empty and never rewrites raw or normalized`() {
        val entity = entity(
            rawStart = 2_000L,
            rawEnd = 3_000L,
            start = 2_000L,
            end = 4_000L,
            source = LyricTimingSource.DERIVED,
            inlineTiming = "2100,2600",
        )

        val layers = LyricTimingLayers.from(entity)

        // No correction storage exists yet, so nothing can claim to be corrected.
        assertNull(layers.manualCorrection)
        // Raw and normalized still mirror exactly what was stored.
        assertEquals(entity.rawStartTimeMs, layers.raw.startTimeMs)
        assertEquals(entity.rawEndTimeMs, layers.raw.endTimeMs)
        assertEquals(entity.startTimeMs, layers.normalized.startTimeMs)
        assertEquals(entity.endTimeMs, layers.normalized.endTimeMs)
        assertEquals(LyricTimingSource.DERIVED, layers.normalized.source)
    }

    @Test
    fun `blank or missing inline timing yields an empty word layer`() {
        assertEquals(emptyList<Long>(), LyricTimingLayers.from(entity(inlineTiming = null)).wordTimingMs)
        assertEquals(emptyList<Long>(), LyricTimingLayers.from(entity(inlineTiming = "")).wordTimingMs)
        assertEquals(emptyList<Long>(), LyricTimingLayers.from(entity(inlineTiming = "  ")).wordTimingMs)
    }

    @Test
    fun `unknown provenance key is reported as unknown instead of raw`() {
        val layers = LyricTimingLayers.from(entity(storageKey = "SOMETHING_NEW"))

        assertNull(timingSourceOf("SOMETHING_NEW"))
        assertNull(layers.normalized.source)
        assertEquals("来源未知", layers.normalized.source.presentation().label)
        assertEquals("timing_source_unknown", layers.normalized.source.presentation().testTag)
        // Known keys still map through, so the fallback is only about unknown data.
        assertEquals(LyricTimingSource.RAW, timingSourceOf(LyricTimingSource.RAW.storageKey))
        assertEquals(LyricTimingSource.DERIVED, timingSourceOf(LyricTimingSource.DERIVED.storageKey))
    }

    @Test
    fun `mid track derived end keeps derived source and equals next line start`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "First", "[00:01.00]First"),
                parsed(4_000L, "Second", "[00:04.00]Second"),
                parsed(7_000L, "Third", "[00:07.00]Third"),
            ),
            durationMs = 12_000L,
        )

        val middle = LyricTimingLayers.from(lines[1])
        assertNull(middle.raw.endTimeMs)
        assertEquals(LyricTimingSource.DERIVED, middle.normalized.source)
        assertEquals(4_000L, middle.normalized.startTimeMs)
        assertEquals(lines[2].startTimeMs, middle.normalized.endTimeMs)
        assertEquals(7_000L, middle.normalized.endTimeMs)
    }

    @Test
    fun `final derived line is clamped to track duration and stays derived`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(1_000L, "First", "[00:01.00]First"),
                parsed(9_000L, "Last", "[00:09.00]Last"),
            ),
            durationMs = 10_000L,
        )

        val last = LyricTimingLayers.from(lines[1])
        assertNull(last.raw.endTimeMs)
        assertEquals(LyricTimingSource.DERIVED, last.normalized.source)
        assertEquals(10_000L, last.normalized.endTimeMs)
    }

    @Test
    fun `explicit line end stays raw and inline word timing adds no raw end`() {
        val lines = LyricLineImportMapper.map(
            lines = listOf(
                parsed(
                    startTimeMs = 1_000L,
                    text = "Stay",
                    rawLine = "[00:01.00]Stay",
                    endTimeMs = 1_600L,
                    inlineTimingMs = listOf(1_300L, 1_500L),
                ),
                parsed(
                    startTimeMs = 3_000L,
                    text = "Awhile",
                    rawLine = "[00:03.00]<00:03.20>Awhile",
                    inlineTimingMs = listOf(3_200L),
                ),
            ),
            durationMs = 6_000L,
        )

        val first = LyricTimingLayers.from(lines[0])
        assertEquals(LyricTimingSource.RAW, first.normalized.source)
        assertEquals(1_600L, first.raw.endTimeMs)
        assertEquals(1_600L, first.normalized.endTimeMs)

        // The sibling only has inline word timing, so it stays derived.
        val second = LyricTimingLayers.from(lines[1])
        assertNull(second.raw.endTimeMs)
        assertEquals(LyricTimingSource.DERIVED, second.normalized.source)
        assertEquals(listOf(3_200L), second.wordTimingMs)
        assertEquals(6_000L, second.normalized.endTimeMs)
    }

    @Test
    fun `derivation basis names the actual fallback that produced the end`() {
        assertEquals(
            "原始 LRC 行结束",
            endTimeBasis(rawEndTimeMs = 1_600L, normalizedEndTimeMs = 1_600L, nextStartTimeMs = 3_000L, trackDurationMs = 6_000L),
        )
        assertEquals(
            "由下一行开始时间推导",
            endTimeBasis(rawEndTimeMs = null, normalizedEndTimeMs = 3_000L, nextStartTimeMs = 3_000L, trackDurationMs = 6_000L),
        )
        assertEquals(
            "由曲目时长推导",
            endTimeBasis(rawEndTimeMs = null, normalizedEndTimeMs = 6_000L, nextStartTimeMs = null, trackDurationMs = 6_000L),
        )
        assertEquals(
            "无后继与曲长，取本行开始时间",
            endTimeBasis(rawEndTimeMs = null, normalizedEndTimeMs = 5_000L, nextStartTimeMs = null, trackDurationMs = null),
        )
    }

    @Test
    fun `provenance labels never let a derived end look raw`() {
        val unknownSource: LyricTimingSource? = null

        assertEquals("原始", LyricTimingSource.RAW.presentation().label)
        assertEquals("派生（非原始 LRC 行结束）", LyricTimingSource.DERIVED.presentation().label)
        assertEquals("来源未知", unknownSource.presentation().label)
        assertEquals("timing_source_raw", LyricTimingSource.RAW.presentation().testTag)
        assertEquals("timing_source_derived", LyricTimingSource.DERIVED.presentation().testTag)
        assertEquals("timing_source_unknown", unknownSource.presentation().testTag)
    }

    @Test
    fun `lyric time formatting keeps milliseconds and negative sign`() {
        assertEquals("0:01.000", formatLyricTime(1_000L))
        assertEquals("1:05.250", formatLyricTime(65_250L))
        assertEquals("-0:00.500", formatLyricTime(-500L))
    }

    private fun entity(
        rawStart: Long = 1_000L,
        rawEnd: Long? = null,
        start: Long = 1_000L,
        end: Long = 3_000L,
        source: LyricTimingSource = LyricTimingSource.DERIVED,
        storageKey: String = source.storageKey,
        inlineTiming: String? = null,
    ) = LyricLineEntity(
        trackId = 1L,
        lineOrder = 1,
        rawStartTimeMs = rawStart,
        rawEndTimeMs = rawEnd,
        rawLineNumber = 1,
        rawText = "[00:01.00]Hello",
        startTimeMs = start,
        endTimeMs = end,
        timingSource = storageKey,
        normalizedText = "Hello",
        language = "en",
        inlineTimingMs = inlineTiming,
        validityState = LyricLineValidityState.VALID.storageKey,
    )

    private fun parsed(
        startTimeMs: Long,
        text: String,
        rawLine: String,
        endTimeMs: Long? = null,
        inlineTimingMs: List<Long> = emptyList(),
    ) = ParsedLyricLine(
        startTimeMs = startTimeMs,
        text = text,
        rawLine = rawLine,
        lineNumber = 1,
        endTimeMs = endTimeMs,
        inlineTimingMs = inlineTimingMs,
    )
}
