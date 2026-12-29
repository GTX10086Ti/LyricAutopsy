package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PronunciationLinkEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetachedPronunciationResolutionPolicyTest {
    private fun link(
        targetId: Long,
        uuid: String,
        kind: String = "PERSONAL",
        preferred: Int? = null,
        sortOrder: Int = 0,
    ) = PronunciationLinkEntity(
        targetId = targetId,
        recordingUuid = uuid,
        kind = kind,
        customLabel = null,
        sortOrder = sortOrder,
        preferred = preferred,
    )

    private val source = DetachedSourceSnapshot(
        targetId = 40L,
        language = "ja",
        normalizedForm = "生",
        displayForm = "生",
        dictionarySource = PRONUNCIATION_DICTIONARY_BUILTIN,
        flagged = true,
        readingNote = "原名备注",
        links = listOf(link(40, "src-rec", preferred = 1), link(40, "shared-rec")),
    )

    @Test
    fun detachedFlaggedEntrySurvivesNoteAndHeadwordNarrowing() {
        val detached = FlaggedPronunciationEntry(
            targetId = 40L,
            lexemeId = null,
            dictionarySource = PRONUNCIATION_DICTIONARY_BUILTIN,
            language = "ja",
            normalizedForm = "生",
            displayForm = "生",
            flagged = true,
            readingNote = "nama 确认",
            sourceRemoved = true,
        )
        assertTrue(detached.isDetached)
        assertEquals(listOf(40L), filterFlaggedPronunciations(listOf(detached), "nama").map { it.targetId })
        assertEquals(listOf(40L), filterFlaggedPronunciations(listOf(detached), "生").map { it.targetId })
        assertTrue(filterFlaggedPronunciations(listOf(detached), "なま").isEmpty())
        val reconnected = detached.copy(sourceRemoved = false)
        assertFalse(reconnected.isDetached)
    }

    @Test
    fun flagAndNoteMergeRulesAreExplicitAndNeverSilentlyDropSourceNoteInPreview() {
        assertTrue(DetachedPronunciationResolutionPolicy.mergeFlagged(false, true))
        assertTrue(DetachedPronunciationResolutionPolicy.mergeFlagged(true, false))
        assertFalse(DetachedPronunciationResolutionPolicy.mergeFlagged(false, false))
        // Destination non-blank note wins; source note is still surfaced as a conflict.
        assertEquals("目标备注", DetachedPronunciationResolutionPolicy.mergeNote("目标备注", "原备注"))
        assertEquals("原备注", DetachedPronunciationResolutionPolicy.mergeNote("  ", "原备注"))
        assertEquals("原备注", DetachedPronunciationResolutionPolicy.mergeNote(null, "原备注"))
        assertNull(DetachedPronunciationResolutionPolicy.mergeNote(" ", " "))

        val dest = ResolutionTargetSummary(
            lexemeId = 9L, language = "ja", normalizedForm = "生", displayForm = "生",
            reading = "せい", meaning = "学生", recognitionDefault = null,
            targetId = 90L, flagged = false, readingNote = "目标备注",
            links = listOf(link(90, "dest-rec", preferred = 1), link(90, "shared-rec")),
        )
        val preview = DetachedPronunciationResolutionPolicy.buildCandidatePreview(source, dest)
        assertEquals("目标备注", preview.mergedNote)
        assertTrue(preview.mergedFlagged)
        assertTrue(preview.hasNoteConflict)
        assertTrue(preview.hasStarConflict)
        assertTrue(preview.hasCompetingPersonalData)
        assertEquals(3, preview.mergedLinkCount)
        assertEquals(1, preview.sharedLinkCount)
        assertEquals("dest-rec", preview.preferredWinnerUuid)
        assertEquals(2, preview.destination.linkCount)
    }

    @Test
    fun preferredWinnerFallsBackToSourceOnlyWhenDestinationHasNoPreferredLink() {
        val destNoStar = listOf(link(90, "dest-plain", preferred = null))
        assertEquals("src-rec", DetachedPronunciationResolutionPolicy.preferredWinner(source.links, destNoStar))
        assertEquals(
            "dest-rec",
            DetachedPronunciationResolutionPolicy.preferredWinner(
                source.links,
                listOf(link(90, "dest-rec", preferred = 1)),
            ),
        )
        assertNull(
            DetachedPronunciationResolutionPolicy.preferredWinner(
                listOf(link(40, "p", kind = "PERSONAL", preferred = null)),
                destNoStar,
            ),
        )
    }

    @Test
    fun zeroCandidatesProduceEmptyOptionsAndTwoCandidatesRequireExplicitSelection() {
        // 2+ candidates never auto-pick by row order or default marker.
        val previews = listOf(
            DetachedPronunciationResolutionPolicy.buildCandidatePreview(
                source,
                ResolutionTargetSummary(
                    lexemeId = 1L, language = "ja", normalizedForm = "生", displayForm = "生",
                    reading = "なま", meaning = "A", recognitionDefault = 1,
                    targetId = null, flagged = false, readingNote = null,
                ),
            ),
            DetachedPronunciationResolutionPolicy.buildCandidatePreview(
                source,
                ResolutionTargetSummary(
                    lexemeId = 2L, language = "ja", normalizedForm = "生", displayForm = "生",
                    reading = "せい", meaning = "B", recognitionDefault = null,
                    targetId = null, flagged = false, readingNote = null,
                ),
            ),
        )
        val options = DetachedLinkOptions(source = source, candidates = previews)
        assertEquals(2, options.candidates.size)
        assertFalse(options.requiresConflictWarningFor(null))
        assertTrue(options.requiresConflictWarningFor(previews[1]))
        assertFalse(DetachedPronunciationResolutionPolicy.canConfirmSelection(options, null))
        assertTrue(DetachedPronunciationResolutionPolicy.canConfirmSelection(options, previews[1].destination.lexemeId))
        assertFalse(DetachedPronunciationResolutionPolicy.canConfirmSelection(options, 999L))
    }

    @Test
    fun staleExpectationDetectsSourceFlagNoteOwnershipAndDestinationChanges() {
        val dest = ResolutionTargetSummary(
            lexemeId = 9L, language = "ja", normalizedForm = "生", displayForm = "生",
            reading = "せい", meaning = "学生", recognitionDefault = null,
            targetId = 90L, flagged = true, readingNote = "目标备注",
        )
        val preview = DetachedPronunciationResolutionPolicy.buildCandidatePreview(source, dest)
        val expected = DetachedPronunciationResolutionPolicy.expectationFor(source, preview)
        assertNotNull(expected)
        assertTrue(
            DetachedPronunciationResolutionPolicy.isSourceFresh(
                currentLexemeId = null,
                currentDisplayForm = "生",
                currentFlagged = true,
                currentReadingNote = "原名备注",
                expected = expected,
            ),
        )
        // Cancel of resolution wrote nothing -> still fresh; 取消存疑 -> stale.
        assertFalse(
            DetachedPronunciationResolutionPolicy.isSourceFresh(
                currentLexemeId = null,
                currentDisplayForm = "生",
                currentFlagged = false,
                currentReadingNote = "原名备注",
                expected = expected,
            ),
        )
        assertFalse(
            DetachedPronunciationResolutionPolicy.isSourceFresh(
                currentLexemeId = 5L,
                currentDisplayForm = "生",
                currentFlagged = true,
                currentReadingNote = "原名备注",
                expected = expected,
            ),
        )
        assertTrue(
            DetachedPronunciationResolutionPolicy.isDestinationFresh(
                destinationExists = true,
                currentDestTargetId = 90L,
                currentDestFlagged = true,
                currentDestReadingNote = "目标备注",
                expected = expected,
            ),
        )
        assertFalse(
            DetachedPronunciationResolutionPolicy.isDestinationFresh(
                destinationExists = false,
                currentDestTargetId = null,
                currentDestFlagged = null,
                currentDestReadingNote = null,
                expected = expected,
            ),
        )
        assertFalse(
            DetachedPronunciationResolutionPolicy.isDestinationFresh(
                destinationExists = true,
                currentDestTargetId = 91L,
                currentDestFlagged = true,
                currentDestReadingNote = "目标备注",
                expected = expected,
            ),
        )
    }
}
