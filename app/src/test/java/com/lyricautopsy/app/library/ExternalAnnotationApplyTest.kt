package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_EXTERNAL
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG
import com.lyricautopsy.app.data.PracticeClipEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

/**
 * Ticket 16, P13: classification and one-shot plans are pure and can be
 * checked off-device. Nothing here touches Room, preferences or playback.
 */
class ExternalAnnotationApplyTest {
    private val lines = listOf(
        line(order = 1, text = "go go home", start = 2_000L, end = 3_000L),
        line(order = 2, text = "Remember your name", start = 7_200L, end = 10_800L),
    )

    private fun row(
        index: Int,
        line: Int,
        text: String,
        start: Long,
        end: Long,
        issues: List<String> = emptyList(),
        matches: List<ExternalTextMatch>? = null,
        repeatedInFileWith: Int? = null,
    ) = ExternalAnnotationRow(
        index = index,
        line = line,
        text = text,
        startMs = start,
        endMs = end,
        estimated = null,
        issues = issues,
        matches = matches ?: run {
            val source = lines.firstOrNull { it.lineOrder == line }?.normalizedText.orEmpty()
            val at = source.indexOf(text)
            if (at >= 0) listOf(ExternalTextMatch(at, at + text.length, 1, 1)) else emptyList()
        },
        repeatedInFileWith = repeatedInFileWith,
    )

    private fun plan(
        rows: List<ExternalAnnotationRow>,
        existing: List<PracticeClipEntity> = emptyList(),
        omitted: Set<Int> = emptySet(),
        includedAlternatives: Set<Int> = emptySet(),
        choices: Map<Int, ExternalMatchChoice> = emptyMap(),
    ) = planExternalAnnotationApply(
        rows = rows,
        lines = lines,
        trackId = 7L,
        existingClips = existing,
        omitted = omitted,
        includedAlternatives = includedAlternatives,
        matchChoices = choices,
        createdAt = 1_000L,
    )

    @Test
    fun validDistinctRowsArePlannedOnceWithSourceAndEstimate() {
        val result = plan(
            listOf(
                row(1, 1, "home", 2_600, 3_000),
                row(2, 2, "name", 9_400, 9_800),
            ),
        )
        assertEquals(2, result.clips.size)
        assertEquals(listOf(ExternalRowOutcome.ADD, ExternalRowOutcome.ADD),
            result.decisions.map { it.outcome })
        assertEquals(2, result.counts.added)
        assertEquals(0, result.counts.duplicate)
        assertTrue(result.clips.all { it.source == PRACTICE_CLIP_SOURCE_EXTERNAL })
        assertEquals(2_600L, result.clips[0].startMs)
        // An unambiguous excerpt is bound for the word layout.
        assertEquals(6, result.clips[0].utf16Start)
        assertEquals(10, result.clips[0].utf16End)
        assertEquals("home", result.clips[0].selectedText)
    }

    @Test
    fun exactDuplicateInsideFileAndAgainstSavedClipsAreCollapsedNotAdded() {
        val saved = PracticeClipEntity(
            externalUuid = "saved-1", trackId = 7L, lyricLineId = 1L,
            lineKey = "en|go", lineOrder = 1, contextText = "go go home",
            occurrenceId = null, utf16Start = null, utf16End = null,
            selectedText = "home", name = "home", startMs = 2_600L, endMs = 3_000L,
            source = PRACTICE_CLIP_SOURCE_SONG, estimated = false, createdAt = 1L,
        )
        val result = plan(
            listOf(
                row(1, 1, "home", 2_600, 3_000),
                row(2, 1, "home", 2_600, 3_000, repeatedInFileWith = 1,
                    issues = listOf("文件中与第 1 条重复（同句同节选）；由确认步骤决定是否合并。")),
                row(3, 1, "home", 2_600, 3_000),
            ),
            existing = listOf(saved),
        )
        assertEquals(0, result.clips.size)
        assertTrue(result.decisions.all {
            it.outcome == ExternalRowOutcome.DUPLICATE_SAVED ||
                it.outcome == ExternalRowOutcome.DUPLICATE_FILE
        })
        assertEquals(3, result.counts.duplicate)
    }

    @Test
    fun differentTimingIsAnAlternativeUntilExplicitlyIncluded() {
        val saved = PracticeClipEntity(
            externalUuid = "saved-2", trackId = 7L, lyricLineId = 2L,
            lineKey = "en|name", lineOrder = 2, contextText = "Remember your name",
            occurrenceId = null, utf16Start = 14, utf16End = 18,
            selectedText = "name", name = "name", startMs = 9_400L, endMs = 9_800L,
            source = PRACTICE_CLIP_SOURCE_SONG, estimated = false, createdAt = 1L,
        )
        val alternative = row(1, 2, "name", 9_500, 9_900)
        val plain = plan(listOf(alternative), existing = listOf(saved))
        assertEquals(ExternalRowOutcome.ALTERNATIVE, plain.decisions.single().outcome)
        assertTrue(plain.clips.isEmpty())
        assertEquals(1, plain.counts.omitted)

        val included = plan(listOf(alternative), existing = listOf(saved),
            includedAlternatives = setOf(1))
        assertEquals(ExternalRowOutcome.ADD, included.decisions.single().outcome)
        assertEquals(1, included.clips.size)
        assertEquals(9_500L, included.clips.single().startMs)
    }

    @Test
    fun alternativesInsideOneFileCollapseAndRemainDistinctOnlyByRange() {
        val result = plan(
            listOf(
                row(1, 1, "go", 2_000, 2_300,
                    matches = listOf(ExternalTextMatch(0, 2, 1, 2))),
                row(2, 1, "go", 2_400, 2_700,
                    matches = listOf(ExternalTextMatch(0, 2, 1, 2))),
                row(3, 1, "go", 2_000, 2_300,
                    matches = listOf(ExternalTextMatch(0, 2, 1, 2))),
            ),
        )
        assertEquals(ExternalRowOutcome.ADD, result.decisions[0].outcome)
        assertEquals(ExternalRowOutcome.ALTERNATIVE, result.decisions[1].outcome)
        assertEquals(ExternalRowOutcome.DUPLICATE_FILE, result.decisions[2].outcome)
        assertEquals(1, result.clips.size)
    }

    @Test
    fun occurrenceChoiceBindsOnlyTheExplicitMatchAndAmbiguityStaysLineLevel() {
        val ambiguous = row(1, 1, "go", 2_000, 2_300,
            matches = listOf(ExternalTextMatch(0, 2, 1, 2), ExternalTextMatch(3, 5, 2, 2)))
        val unresolved = plan(listOf(ambiguous))
        assertNull(unresolved.clips.single().utf16Start)
        assertNull(unresolved.clips.single().utf16End)

        val explicit = plan(listOf(ambiguous),
            choices = mapOf(1 to ExternalMatchChoice.Occurrence(1)))
        assertEquals(3, explicit.clips.single().utf16Start)
        assertEquals(5, explicit.clips.single().utf16End)
        assertEquals("go", explicit.clips.single().selectedText)

        val lineLevel = plan(listOf(ambiguous),
            choices = mapOf(1 to ExternalMatchChoice.LineLevel))
        assertNull(lineLevel.clips.single().utf16Start)
    }

    private fun goMatches() = listOf(
        ExternalTextMatch(0, 2, 1, 2),
        ExternalTextMatch(3, 5, 2, 2),
    )

    private fun goClip(
        uuid: String,
        start: Int?,
        end: Int?,
        from: Long,
        to: Long,
        source: String = PRACTICE_CLIP_SOURCE_EXTERNAL,
    ) = PracticeClipEntity(
        externalUuid = uuid, trackId = 7L, lyricLineId = 1L,
        lineKey = "en|go go home|1", lineOrder = 1, contextText = "go go home",
        occurrenceId = null, utf16Start = start, utf16End = end,
        selectedText = "go", name = "go", startMs = from, endMs = to,
        source = source, estimated = false, createdAt = 1L,
    )

    /**
     * Ticket 38 / P04 + P13: the two "go" words share a line and an excerpt,
     * but their UTF-16 spans make them distinct passages. Both must be added
     * by default, in either file order, and each must keep its own word timing.
     */
    @Test
    fun repeatedGoRowsDefaultToTwoDistinctAdditionsInEitherOrder() {
        val first = row(1, 1, "go", 12_000, 12_350, matches = goMatches())
        val second = row(2, 1, "go", 12_350, 12_800, matches = goMatches())
        listOf(listOf(first, second), listOf(second, first)).forEach { rows ->
            val result = plan(rows)
            assertEquals(listOf(ExternalRowOutcome.ADD, ExternalRowOutcome.ADD),
                result.decisions.map { it.outcome })
            assertEquals(2, result.counts.added)
            assertEquals(0, result.counts.omitted)
            assertEquals(0, result.counts.duplicate)
            assertEquals(0, result.counts.rejected)
            assertEquals(setOf(0 to 2, 3 to 5),
                result.clips.map { it.utf16Start to it.utf16End }.toSet())
            val timings = annotationClipWordTimingSource(
                result.clips, PracticeWordTimingSource.Empty,
            ).timingsFor(lines[0])
            assertEquals(2, timings.size)
            assertEquals(12_000L, timings.single { it.utf16Start == 0 }.startMs)
            assertEquals(12_350L, timings.single { it.utf16Start == 0 }.endMs)
            assertEquals(12_350L, timings.single { it.utf16Start == 3 }.startMs)
            assertEquals(12_800L, timings.single { it.utf16Start == 3 }.endMs)
        }
    }

    /** Ticket 38 / P13: a saved first "go" cannot absorb the second, even at
     * identical bounds; reimporting both then yields two duplicates. */
    @Test
    fun secondOccurrenceStaysDistinctFromSavedFirstAndReimportsAsTwoDuplicates() {
        val savedFirst = goClip("saved-first", 0, 2, 12_000L, 12_350L)
        val first = row(1, 1, "go", 12_000, 12_350, matches = goMatches())
        val second = row(2, 1, "go", 12_000, 12_350, matches = goMatches())
        val result = plan(listOf(first, second), existing = listOf(savedFirst))
        assertEquals(ExternalRowOutcome.DUPLICATE_SAVED, result.decisions[0].outcome)
        assertEquals(ExternalRowOutcome.ADD, result.decisions[1].outcome)
        assertEquals(3, result.clips.single().utf16Start)

        val explicitSecond = plan(listOf(first), existing = listOf(savedFirst),
            choices = mapOf(1 to ExternalMatchChoice.Occurrence(1)))
        assertEquals(ExternalRowOutcome.ADD, explicitSecond.decisions.single().outcome)

        val reimport = plan(listOf(first, second),
            existing = listOf(savedFirst, result.clips.single()))
        assertEquals(0, reimport.clips.size)
        assertEquals(2, reimport.counts.duplicate)
    }

    /** Ticket 38 / P13: changing a row's occurrence recomputes the verdict,
     * and switching back restores the same counts and confirmed rows. */
    @Test
    fun changingAMatchRecomputesDuplicateAlternativeAndSwitchingBackAgrees() {
        val first = row(1, 1, "go", 12_000, 12_350, matches = goMatches())
        val secondSame = row(2, 1, "go", 12_000, 12_350, matches = goMatches())
        val defaultPlan = plan(listOf(first, secondSame))
        assertEquals(2, defaultPlan.counts.added)

        val asFirst = plan(listOf(first, secondSame),
            choices = mapOf(2 to ExternalMatchChoice.Occurrence(0)))
        assertEquals(ExternalRowOutcome.DUPLICATE_FILE, asFirst.decisions[1].outcome)
        assertEquals(1, asFirst.counts.added)
        assertEquals(1, asFirst.counts.duplicate)

        val switchedBack = plan(listOf(first, secondSame),
            choices = mapOf(2 to ExternalMatchChoice.Occurrence(1)))
        assertEquals(defaultPlan.counts, switchedBack.counts)
        assertEquals(defaultPlan.decisions.map { it.outcome },
            switchedBack.decisions.map { it.outcome })

        val secondDifferent = row(2, 1, "go", 12_400, 12_800, matches = goMatches())
        val alternative = plan(listOf(first, secondDifferent),
            choices = mapOf(2 to ExternalMatchChoice.Occurrence(0)))
        assertEquals(ExternalRowOutcome.ALTERNATIVE, alternative.decisions[1].outcome)
        assertEquals(1, alternative.counts.omitted)
        val included = plan(listOf(first, secondDifferent),
            choices = mapOf(2 to ExternalMatchChoice.Occurrence(0)),
            includedAlternatives = setOf(2))
        assertEquals(2, included.counts.added)
    }

    /** Ticket 38 / P03 + P13: an unresolved line-level clip never supplies
     * timing to either repeated word, and a manual clip stays timing-free. */
    @Test
    fun unresolvedLineLevelClipNeverFeedsEitherGoWord() {
        val source = annotationClipWordTimingSource(
            listOf(
                goClip("first", 0, 2, 12_000L, 12_350L),
                goClip("second", 3, 5, 12_350L, 12_800L),
                goClip("line-level", null, null, 12_000L, 12_800L),
                goClip("manual", 0, 2, 12_100L, 12_300L,
                    source = com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_SONG),
            ),
            PracticeWordTimingSource.Empty,
        )
        val timings = source.timingsFor(lines[0])
        assertEquals(2, timings.size)
        assertEquals(setOf(0, 3), timings.map { it.utf16Start }.toSet())
        assertTrue(timings.none { it.startMs == 12_000L && it.endMs == 12_800L })
        assertTrue(timings.none { it.startMs == 12_100L })
    }

    @Test
    fun omittedInvalidAndAlternativeRowsReportAllFourCounts() {
        val result = plan(
            listOf(
                row(1, 1, "home", 2_600, 3_000),
                row(2, 1, "home", 2_700, 3_000),
                row(3, 1, "home", 2_600, 3_000),
                row(4, 9, "missing", 100, 200, issues = listOf("line 超出范围")),
            ),
            omitted = setOf(2),
        )
        assertEquals(1, result.counts.added)
        assertEquals(1, result.counts.omitted)
        assertEquals(1, result.counts.duplicate)
        assertEquals(1, result.counts.rejected)
        assertEquals(ExternalRowOutcome.REJECTED, result.decisions[3].outcome)
        assertNotNull(result.decisions[1].note)
    }

    @Test
    fun aFailedBatchLeavesExistingClipsUntouched() = runBlocking {
        val dao = InMemoryTicket16Dao()
        val existing = PracticeClipEntity(
            externalUuid = "manual", trackId = 7L, lyricLineId = 1L,
            lineKey = "en|manual", lineOrder = 1, contextText = "go go home",
            occurrenceId = null, utf16Start = null, utf16End = null,
            selectedText = null, name = "manual", startMs = 2_000L, endMs = 2_500L,
            source = PRACTICE_CLIP_SOURCE_SONG, estimated = false, createdAt = 1L,
        )
        dao.insert(existing)
        dao.failNextWrite = true
        val incoming = listOf(
            PracticeClipEntity(
                externalUuid = "new-1", trackId = 7L, lyricLineId = 1L,
                lineKey = "en|a", lineOrder = 1, contextText = "go go home",
                occurrenceId = null, utf16Start = null, utf16End = null,
                selectedText = "go", name = "go", startMs = 2_000L, endMs = 2_300L,
                source = PRACTICE_CLIP_SOURCE_EXTERNAL, estimated = true, createdAt = 2L,
            ),
            PracticeClipEntity(
                externalUuid = "new-2", trackId = 7L, lyricLineId = 1L,
                lineKey = "en|b", lineOrder = 1, contextText = "go go home",
                occurrenceId = null, utf16Start = null, utf16End = null,
                selectedText = "go", name = "go", startMs = 2_000L, endMs = 2_300L,
                source = PRACTICE_CLIP_SOURCE_EXTERNAL, estimated = true, createdAt = 3L,
            ),
        )
        var failed = false
        try {
            dao.insertAll(incoming)
        } catch (_: IllegalStateException) {
            failed = true
        }
        assertTrue("injected failure must throw", failed)
        assertEquals("no partial write may survive", 1, dao.all.size)
        assertEquals("manual", dao.all.single().name)
    }

    /**
     * Ticket 29: an imported clip feeds the word layout only for its own
     * song/line, keeps estimate status, and an ambiguous line-level clip never
     * invents a word boundary. This is the source each practice host composes.
     */
    @Test
    fun annotationWordTimingIsScopedToItsSongAndLineAndKeepsEstimate() {
        val external = { uuid: String, trackId: Long, lineId: Long, text: String,
                         utf16Start: Int?, start: Long, end: Long, estimated: Boolean ->
            PracticeClipEntity(
                externalUuid = uuid, trackId = trackId, lyricLineId = lineId,
                lineKey = "en|$text|1", lineOrder = 1,
                contextText = "go go home", occurrenceId = null,
                utf16Start = utf16Start, utf16End = utf16Start?.plus(text.length),
                selectedText = text, name = text, startMs = start, endMs = end,
                source = PRACTICE_CLIP_SOURCE_EXTERNAL, estimated = estimated, createdAt = 1L,
            )
        }
        val source = annotationClipWordTimingSource(
            listOf(
                external("a", 7L, 1L, "go", 3, 2_600L, 3_000L, true),
                external("b", 8L, 2L, "go", 3, 3_600L, 4_000L, false),
                // Unresolved excerpt: no occurrence span, so no word timing.
                external("c", 7L, 1L, "home", null, 2_100L, 2_500L, false),
            ),
            PracticeWordTimingSource.Empty,
        )

        val own = source.timingsFor(lines[0])
        assertEquals(1, own.size)
        assertEquals(3, own.single().utf16Start)
        assertEquals(2_600L, own.single().startMs)
        assertEquals(3_000L, own.single().endMs)
        assertTrue(own.single().estimated)
        assertEquals(PRACTICE_CLIP_SOURCE_EXTERNAL, own.single().source)
        assertTrue("another song's clip never appears here",
            source.timingsFor(lines[1]).isEmpty())
    }

    /** In-memory DAO with the same failure-injection seam as the device double. */
    private class InMemoryTicket16Dao : com.lyricautopsy.app.data.PracticeClipDao {
        private var rows = listOf<PracticeClipEntity>()
        var failNextWrite = false
        val all: List<PracticeClipEntity> get() = rows

        override fun observeTrackClips(trackId: Long): kotlinx.coroutines.flow.Flow<List<PracticeClipEntity>> =
            kotlinx.coroutines.flow.flowOf(rows.filter { it.trackId == trackId })

        override suspend fun countForLine(trackId: Long, lyricLineId: Long): Int =
            rows.count { it.trackId == trackId && it.lyricLineId == lyricLineId }

        override suspend fun insert(clip: PracticeClipEntity): Long {
            rows = rows + clip
            return clip.id
        }

        override suspend fun insertAll(clips: List<PracticeClipEntity>) {
            if (failNextWrite) {
                failNextWrite = false
                throw IllegalStateException("injected write failure")
            }
            rows = rows + clips
        }

        override suspend fun renameById(clipId: Long, name: String) {
            rows = rows.map { if (it.id == clipId) it.copy(name = name) else it }
        }

        override suspend fun deleteById(clipId: Long) {
            rows = rows.filterNot { it.id == clipId }
        }
    }

    private fun line(order: Int, text: String, start: Long, end: Long) = LyricLineEntity(
        lyricLineId = order.toLong(), trackId = 7L, lineOrder = order,
        rawStartTimeMs = start, rawEndTimeMs = end, rawLineNumber = order + 40,
        rawText = "[raw]$text", startTimeMs = start, endTimeMs = end,
        timingSource = LyricTimingSource.DERIVED.storageKey, normalizedText = text,
        language = "en", inlineTimingMs = null,
        validityState = LyricLineValidityState.VALID.storageKey,
        lineKey = "en|$text|$order",
    )
}
