package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.lyricimport.LrcParseOutcome
import com.lyricautopsy.app.lyricimport.LrcParser
import com.lyricautopsy.app.lyricimport.ReliableInlineSpans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ticket 13: reliable enhanced-LRC recovery without rewriting stored lyrics. */
class EnhancedLrcWordTimingTest {

    private fun existingSongLine(
        raw: String = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home",
        text: String = "go go home",
    ) = LyricLineEntity(
        lyricLineId = 91L,
        trackId = 7L,
        lineOrder = 3,
        rawStartTimeMs = 12_000L,
        rawEndTimeMs = null,
        rawLineNumber = 3,
        rawText = raw,
        startTimeMs = 12_000L,
        endTimeMs = 14_000L,
        timingSource = LyricTimingSource.DERIVED.storageKey,
        normalizedText = text,
        language = "en",
        // Legacy stored layer: a bare timestamp list alone cannot recover text.
        inlineTimingMs = "12000,12350,12800",
        validityState = "VALID",
        lineKey = "en|go go home|1",
    )

    @Test
    fun secondGoOfTheResearchFixtureIsRecoveredFromAnExistingSong() {
        val line = existingSongLine()
        val timings = EnhancedLrcWordTimingSource.timingsFor(line)

        val second = timings.single { it.utf16Start == 3 && it.utf16End == 5 }
        assertEquals("go", line.normalizedText.substring(second.utf16Start, second.utf16End))
        assertEquals(12_350L, second.startMs)
        assertEquals(12_800L, second.endMs)
        assertEquals(ENHANCED_LRC_SOURCE, second.source)
        assertEquals(3, timings.size)
        assertTrue("a bare list carries no UTF-16 boundaries",
            timings.all { it.utf16Start in line.normalizedText.indices && it.utf16End > it.utf16Start })
        assertEquals(listOf(0, 3, 6), timings.map { it.utf16Start })
    }

    @Test
    fun globalAndLineOffsetsShiftTheRecoveredWordRanges() {
        val raw = "[offset:+500][00:12.00]<+250><00:12.00>go <00:12.35>go <00:12.80>home"
        val parsed = (LrcParser.parse(raw) as? com.lyricautopsy.app.lyricimport.LrcParseOutcome.Success)
            ?.result?.lines?.firstOrNull() ?: throw AssertionError("parse failed")
        assertEquals(12_750L, parsed.startTimeMs)
        val line = existingSongLine(raw = raw, text = "go go home").copy(
            rawStartTimeMs = parsed.startTimeMs,
            startTimeMs = parsed.startTimeMs,
            endTimeMs = 14_750L,
        )

        val second = EnhancedLrcWordTimingSource.timingsFor(line)
            .single { it.utf16Start == 3 && it.utf16End == 5 }
        assertEquals(13_100L, second.startMs)
        assertEquals(13_550L, second.endMs)
    }

    @Test
    fun supplementaryCharacterAndTranslationStayOutsideUtf16Coordinates() {
        val raw = "[00:04.00]<00:04.00>🎵 go <00:04.35>home"
        val parsed = (LrcParser.parse(raw) as com.lyricautopsy.app.lyricimport.LrcParseOutcome.Success)
            .result.lines.first()
        assertEquals("🎵 go home", parsed.text)
        assertEquals(listOf(0, 6), parsed.inlineTextRanges?.map { it.utf16Start })
        assertEquals(listOf(5, 10), parsed.inlineTextRanges?.map { it.utf16End })
        assertEquals(listOf("🎵 go", "home"), parsed.inlineTextRanges?.map { it.text })

        // The translated row is a separate lyric line, never part of the word coordinates.
        val original = existingSongLine(raw = raw, text = "🎵 go home").copy(
            rawStartTimeMs = 4_000L, startTimeMs = 4_000L, endTimeMs = 6_000L,
        )
        val timings = EnhancedLrcWordTimingSource.timingsFor(original)
        assertEquals(2, timings.size)
        assertTrue("translated text never enters the word ranges", timings.all {
            val word = original.normalizedText.substring(it.utf16Start, it.utf16End)
            word == "🎵 go" || word == "home"
        })
    }

    @Test
    fun mismatchedOriginalAndLegacyTimestampListsExposeNoWordTiming() {
        val mismatched = existingSongLine(text = "go GO home")
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(mismatched).isEmpty())

        val ordinaryLrc = existingSongLine(
            raw = "[00:12.00]go go home",
            text = "go go home",
        ).copy(inlineTimingMs = "12000,12350,12800")
        assertTrue("a legacy list cannot identify the second go",
            EnhancedLrcWordTimingSource.timingsFor(ordinaryLrc).isEmpty())
    }

    @Test
    fun partiallyTimedLineKeepsOnlySupportedIntervals() {
        val raw = "[00:12.00]first <00:12.35>second"
        val parsed = (LrcParser.parse(raw) as com.lyricautopsy.app.lyricimport.LrcParseOutcome.Success)
            .result.lines.first()
        assertEquals("first second", parsed.text)
        assertEquals(listOf("second"), parsed.inlineTextRanges?.map { it.text })
        val line = existingSongLine(raw = raw, text = "first second")

        val timings = EnhancedLrcWordTimingSource.timingsFor(line)
        assertEquals(1, timings.size)
        assertEquals(6, timings.first().utf16Start)
        assertEquals(12, timings.first().utf16End)
        val tokenization = tokenizePracticeWords(
            line.normalizedText, emptyList(), timings,
        )
        assertTrue("untimed portion remains selectable manually", tokenization.hasUntimedText)
        assertTrue(tokenization.tokens.single { it.text == "first" }.startMs == null)
    }

    /**
     * A real import stores the `[offset:]` header on its own source line, so a
     * lyric line's [LyricLineEntity.rawText] never carries the file offset. The
     * stored raw/normalized starts do carry it, exactly as a reopened library
     * would. No reimport happens in any of these cases.
     */
    private fun storedLineWithFileHeader(
        fileHeader: String,
        rawLine: String,
        expectedStartMs: Long,
        expectedEndMs: Long,
        text: String = "go go home",
    ): LyricLineEntity {
        val parsed = (LrcParser.parse("$fileHeader\n$rawLine") as? LrcParseOutcome.Success)
            ?.result?.lines?.firstOrNull() ?: throw AssertionError("parse failed")
        assertEquals(expectedStartMs, parsed.startTimeMs)
        assertEquals(text, parsed.text)
        return existingSongLine(raw = rawLine, text = text).copy(
            rawStartTimeMs = parsed.startTimeMs,
            startTimeMs = parsed.startTimeMs,
            endTimeMs = expectedEndMs,
            inlineTimingMs = LyricLineImportMapper.serializeInlineTimingMs(parsed.inlineTimingMs),
        )
    }

    @Test
    fun separateFileOffsetHeaderIsAppliedOnceToRecoveredWordTimes() {
        val raw = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home"
        val line = storedLineWithFileHeader("[offset:+500]", raw, 12_500L, 14_500L)

        val timings = EnhancedLrcWordTimingSource.timingsFor(line)
        val second = timings.single { it.utf16Start == 3 && it.utf16End == 5 }
        assertEquals(12_850L, second.startMs)
        assertEquals(13_300L, second.endMs)
        assertEquals(3, timings.size)
    }

    @Test
    fun negativeFileOffsetShiftsRecoveredWordTimesEarlier() {
        val raw = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home"
        val line = storedLineWithFileHeader("[offset:-500]", raw, 11_500L, 13_500L)

        val second = EnhancedLrcWordTimingSource.timingsFor(line)
            .single { it.utf16Start == 3 && it.utf16End == 5 }
        assertEquals(11_850L, second.startMs)
        assertEquals(12_300L, second.endMs)
    }

    @Test
    fun combinedFileAndLineOffsetsAreAppliedExactlyOnce() {
        val raw = "[00:12.00]<+250><00:12.00>go <00:12.35>go <00:12.80>home"
        val line = storedLineWithFileHeader("[offset:-500]", raw, 11_750L, 13_750L)

        val second = EnhancedLrcWordTimingSource.timingsFor(line)
            .single { it.utf16Start == 3 && it.utf16End == 5 }
        assertEquals(12_100L, second.startMs)
        assertEquals(12_550L, second.endMs)
    }

    @Test
    fun headerInsideRawTextIsNeverAppliedTwice() {
        val raw = "[offset:+500][00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home"
        val line = existingSongLine(raw = raw).copy(
            rawStartTimeMs = 12_500L, startTimeMs = 12_500L, endTimeMs = 14_500L,
        )

        val second = EnhancedLrcWordTimingSource.timingsFor(line)
            .single { it.utf16Start == 3 && it.utf16End == 5 }
        assertEquals(12_850L, second.startMs)
        assertEquals(13_300L, second.endMs)
    }

    @Test
    fun reopenedLyricsWithFileOffsetKeepIdentityAndRecoverTheSameTimes() {
        val raw = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home"
        val line = storedLineWithFileHeader("[offset:+500]", raw, 12_500L, 14_500L)
        val before = line.copy()

        val firstPass = EnhancedLrcWordTimingSource.timingsFor(line)
        assertEquals(firstPass, EnhancedLrcWordTimingSource.timingsFor(line))
        assertEquals(before, line)
        assertEquals(12_500L, line.startTimeMs)
        assertEquals("go go home", line.normalizedText)
        assertEquals("en|go go home|1", line.lineKey)
        assertEquals(12_850L, firstPass.single { it.utf16Start == 3 }.startMs)
    }

    @Test
    fun unreliableMappingWithFileOffsetKeepsManualSelectionOnly() {
        val raw = "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home"
        val mismatched = storedLineWithFileHeader("[offset:+500]", raw, 12_500L, 14_500L)
            .copy(normalizedText = "go GO home")

        assertTrue(EnhancedLrcWordTimingSource.timingsFor(mismatched).isEmpty())
        val tokenization = tokenizePracticeWords(mismatched.normalizedText, emptyList(), emptyList())
        assertTrue(tokenization.hasUntimedText)
        assertTrue(tokenization.tokens.none { it.timed })
    }

    @Test
    fun partiallyTimedLineWithFileOffsetOmitsUnsupportedBoundaries() {
        val raw = "[00:12.00]first <00:12.35>second"
        val line = storedLineWithFileHeader("[offset:+500]", raw, 12_500L, 14_500L, text = "first second")

        val timings = EnhancedLrcWordTimingSource.timingsFor(line)
        assertEquals(1, timings.size)
        assertEquals(6, timings.single().utf16Start)
        assertEquals(12_850L, timings.single().startMs)
        val tokenization = tokenizePracticeWords(line.normalizedText, emptyList(), timings)
        assertTrue(tokenization.hasUntimedText)
        assertTrue(tokenization.tokens.single { it.text == "first" }.startMs == null)
    }

    @Test
    fun recoveryDoesNotChangeLyricIdentityOrNormalizedLineRange() {
        val line = existingSongLine()
        val before = line.copy()
        EnhancedLrcWordTimingSource.timingsFor(line)
        assertEquals(before, line)
        assertEquals(12_000L, line.startTimeMs)
        assertEquals(14_000L, line.endTimeMs)
        assertEquals(91L, line.lyricLineId)
        assertEquals("en|go go home|1", line.lineKey)
    }

    /**
     * P05: a line that the raw source and the stored inline layer cannot
     * identify is left untimed. A repeated `[mm:ss]` source line produces two
     * candidates with the same text, and a stored inline layer that agrees with
     * neither must not borrow the nearest occurrence's timestamps: that would
     * silently attach another line's word times to this one.
     */
    @Test
    fun ambiguousRepeatedTimestampsWithDisagreeingInlineLayerStayUntimed() {
        val raw = "[00:12.00][00:30.00]<00:12.50>go <00:13.00>go"
        val parsed = (LrcParser.parse(raw) as com.lyricautopsy.app.lyricimport.LrcParseOutcome.Success)
            .result.lines
        assertEquals(2, parsed.size)
        assertEquals(listOf(12_000L, 30_000L), parsed.map { it.startTimeMs })
        assertTrue(parsed.all { it.text == "go go" })

        val ambiguous = existingSongLine(raw = raw, text = "go go").copy(
            // Neither candidate starts here, and the stored layer matches neither.
            rawStartTimeMs = 12_500L,
            startTimeMs = 12_500L,
            endTimeMs = 14_500L,
            inlineTimingMs = "12400,12900",
        )

        assertTrue(
            "an unidentifiable source line must not borrow another occurrence's word times",
            EnhancedLrcWordTimingSource.timingsFor(ambiguous).isEmpty(),
        )
        val tokenization = tokenizePracticeWords(ambiguous.normalizedText, emptyList(), emptyList())
        assertTrue("manual selection stays available", tokenization.hasUntimedText)
        assertTrue(tokenization.tokens.none { it.timed })
    }

    /**
     * Ticket 29: a lexeme card and a revealed answer do not display the raw LRC
     * line, but their identity-preserving projection must still carry the
     * original text-to-time evidence so the same second "go" is recoverable.
     */
    @Test
    fun occurrenceProjectionKeepsTheOriginalLrcWordTimes() {
        val stored = storedLineWithFileHeader(
            "[offset:+500]",
            "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home",
            12_500L, 14_500L,
        )
        val projected = practiceLineOf(
            trackId = stored.trackId,
            lyricLineId = stored.lyricLineId,
            lineOrder = stored.lineOrder,
            language = stored.language,
            lineText = stored.normalizedText,
            startMs = stored.startTimeMs,
            endMs = stored.endTimeMs,
            rawText = stored.rawText,
            rawStartTimeMs = stored.rawStartTimeMs,
            rawEndTimeMs = stored.rawEndTimeMs,
            inlineTimingMs = stored.inlineTimingMs,
            timingSource = stored.timingSource,
        )

        assertEquals(stored.trackId, projected.trackId)
        assertEquals(stored.lyricLineId, projected.lyricLineId)
        assertEquals("go go home", projected.normalizedText)
        val second = EnhancedLrcWordTimingSource.timingsFor(projected)
            .single { it.utf16Start == 3 && it.utf16End == 5 }
        assertEquals(12_850L, second.startMs)
        assertEquals(13_300L, second.endMs)
        assertEquals(ENHANCED_LRC_SOURCE, second.source)
    }

    // ---- Ticket 09: stored reliable spans take precedence, V1.1 stays fallback ----

    private fun importedLine(
        source: String,
        rule: String = "NONE",
        separator: String? = null,
        durationMs: Long = 60_000L,
    ): LyricLineEntity = LyricLineImportMapper.from(
        reviewed = com.lyricautopsy.app.lyricimport.ReviewedLyricsBuilder.build(
            sourceText = source,
            audioFileName = "song.wav",
            lyricsFileName = "song.lrc",
            splitRule = rule,
            separator = separator,
        ).withLanguageConfirmation("en", false),
        durationMs = durationMs,
        versionUuid = "v9",
    ).first()

    @Test
    fun storedSpansSelectTheSecondRepeatedGoAfterAnEmoji() {
        val line = importedLine(
            "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home\n",
        )
        assertEquals(
            "[{\"utf16Start\":0,\"utf16End\":19,\"timeMs\":12000}," +
                "{\"utf16Start\":20,\"utf16End\":22,\"timeMs\":12350}," +
                "{\"utf16Start\":23,\"utf16End\":27,\"timeMs\":12800}]",
            line.inlineRangesJson,
        )
        val second = EnhancedLrcWordTimingSource.timingsFor(line)
            .single { it.utf16Start == 20 && it.utf16End == 22 }
        assertEquals("go", line.normalizedText.substring(second.utf16Start, second.utf16End))
        assertEquals(12_350L, second.startMs)
        assertEquals(12_800L, second.endMs)
        assertEquals(ENHANCED_LRC_SOURCE, second.source)
        // The untimed first "go" and the emoji still get their own spans.
        assertEquals(listOf(0, 20, 23), EnhancedLrcWordTimingSource.timingsFor(line).map { it.utf16Start })
    }

    @Test
    fun storedSpansAndLegacyAgreeAfterFileOffsetWithoutDoubleShifting() {
        val line = importedLine(
            "[offset:+500][00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home\n",
        ).copy(endTimeMs = 14_500L)
        val stored = EnhancedLrcWordTimingSource.timingsFor(line)
        assertEquals(12_850L, stored.single { it.utf16Start == 3 }.startMs)
        assertEquals(13_300L, stored.single { it.utf16Start == 3 }.endMs)
        // Temporarily hide the stored layer: the V1.1 fallback must produce the
        // exact same spans and times, proving no double shift or disagreement.
        // candidateId is only an alternative's label, not timing evidence.
        val legacy = EnhancedLrcWordTimingSource.timingsFor(line.copy(inlineRangesJson = null))
        assertEquals(
            stored.map { listOf(it.utf16Start, it.utf16End, it.startMs, it.endMs) },
            legacy.map { listOf(it.utf16Start, it.utf16End, it.startMs, it.endMs) },
        )
    }

    @Test
    fun storedSpansOnASplitRowDropTranslationMarkers() {
        val line = importedLine(
            "[00:12.00]<00:12.20>Hold me close<00:12.60> | <00:13.00>抱紧我<00:13.50>\n",
            rule = "CUSTOM",
            separator = " | ",
        ).copy(endTimeMs = 17_000L)
        assertEquals("Hold me close", line.normalizedText)
        assertEquals("12200,12600", line.inlineTimingMs)
        val timings = EnhancedLrcWordTimingSource.timingsFor(line)
        assertEquals(1, timings.size)
        assertEquals(0, timings.single().utf16Start)
        assertEquals(13, timings.single().utf16End)
        assertEquals(12_200L, timings.single().startMs)
        // No later reliable original marker, so the last segment uses the line end.
        assertEquals(17_000L, timings.single().endMs)
    }

    @Test
    fun splitOriginalTimingSurvivesUnmarkedTranslationAndRejectsTamperedRepeatedPosition() {
        val line = importedLine(
            "[00:01.00]<00:01.00>Go\t走\n[00:03.00]Next line\n",
            rule = "CUSTOM",
            separator = "\t",
        ).copy(endTimeMs = 3_000L)
        val timing = EnhancedLrcWordTimingSource.timingsFor(line).single()
        assertEquals("Go", line.normalizedText.substring(timing.utf16Start, timing.utf16End))
        assertEquals(1_000L, timing.startMs)
        assertEquals(3_000L, timing.endMs)

        val repeated = importedLine(
            "[00:01.00]go <00:02.00>go\t走\n[00:03.00]Next line\n",
            rule = "CUSTOM",
            separator = "\t",
        ).copy(endTimeMs = 3_000L)
        val wrongPosition = repeated.copy(
            inlineRangesJson = "[{\"utf16Start\":0,\"utf16End\":2,\"timeMs\":2000}]",
        )
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(wrongPosition).isEmpty())
        assertEquals(2_000L, EnhancedLrcWordTimingSource.timingsFor(repeated).single().startMs)
    }

    @Test
    fun splitMultiwordOriginalWithCustomSeparatorAndFileOffsetValidatesFullStoredRange() {
        val line = importedLine(
            "[offset:+500][00:01.00]<00:01.00>Go <00:02.00>home | 走回家\n[00:03.00]Next line\n",
            rule = "CUSTOM",
            separator = " | ",
        ).copy(endTimeMs = 3_500L)
        val timings = EnhancedLrcWordTimingSource.timingsFor(line)
        assertEquals(listOf(1_500L, 2_500L), timings.map { it.startMs })
        assertEquals(2_500L, timings.first().endMs)
        assertEquals(3_500L, timings.last().endMs)

        val original = line.normalizedText
        val span = requireNotNull(ReliableInlineSpans.deserialize(line.inlineRangesJson)).last()
        val shortened = line.copy(
            inlineRangesJson = "[{\"utf16Start\":${span.utf16Start},\"utf16End\":${span.utf16Start + 1},\"timeMs\":${span.timeMs}}]",
        )
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(shortened).isEmpty())
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(line.copy(normalizedText = "Go homes")).isEmpty())
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(line.copy(
            inlineRangesJson = "[{\"utf16Start\":${span.utf16Start},\"utf16End\":${span.utf16End},\"timeMs\":${span.timeMs + 1}}]",
        )).isEmpty())
        assertEquals("Go home", original)
    }

    @Test
    fun splitStoredSpansRejectSwappedInlineMarkerTimes() {
        val line = importedLine(
            "[00:01.00]<00:01.00>Go <00:02.00>home | 走\n[00:03.00]Next line\n",
            rule = "CUSTOM",
            separator = " | ",
        ).copy(endTimeMs = 3_000L)
        val spans = requireNotNull(ReliableInlineSpans.deserialize(line.inlineRangesJson))
        assertEquals(listOf(1_000L, 2_000L), spans.map { it.timeMs })

        val swapped = line.copy(
            inlineRangesJson = "[{\"utf16Start\":0,\"utf16End\":2,\"timeMs\":2000}," +
                "{\"utf16Start\":3,\"utf16End\":7,\"timeMs\":1000}]",
        )

        assertTrue(EnhancedLrcWordTimingSource.timingsFor(swapped).isEmpty())
    }

    @Test
    fun unreliableStoredSpanFallsBackToEmptyRatherThanFabricatingATime() {
        val good = importedLine(
            "[00:12.00]<00:12.00>go <00:12.35>go <00:12.80>home\n",
        )
        // Adjusted original no longer agrees with the stored spans' text.
        val tampered = good.copy(normalizedText = "go GO home")
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(tampered).isEmpty())

        // A surrogate-splitting span is structurally invalid on reopen.
        val emojiSpans = importedLine(
            "[00:12.00]<00:12.00>Hold me close 😀 go <00:12.35>go <00:12.80>home\n",
        )
        // The emoji occupies UTF-16 [14,16); [15,17) cuts a surrogate pair.
        val surrogateSplit = emojiSpans.copy(
            inlineRangesJson = "[{\"utf16Start\":15,\"utf16End\":17,\"timeMs\":12000}]",
        )
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(surrogateSplit).isEmpty())

        // A translation-only marker's span does not agree with any raw original time.
        val fakeTranslation = good.copy(
            inlineRangesJson = "[{\"utf16Start\":3,\"utf16End\":5,\"timeMs\":99999}]",
        )
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(fakeTranslation).isEmpty())

        // Malformed JSON degrades to the V1.1 path, which on a good raw line
        // still recovers the exact same timings (never a fabricated word).
        val malformed = good.copy(inlineRangesJson = "{not-json")
        assertEquals(
            EnhancedLrcWordTimingSource.timingsFor(good.copy(inlineRangesJson = null)),
            EnhancedLrcWordTimingSource.timingsFor(malformed),
        )
    }

    @Test
    fun legacyUnreliableRowKeepsEmptyTimingWithoutStoredSpans() {
        val line = existingSongLine(text = "go GO home")
        assertTrue(line.inlineRangesJson == null)
        assertTrue(EnhancedLrcWordTimingSource.timingsFor(line).isEmpty())
    }
}
