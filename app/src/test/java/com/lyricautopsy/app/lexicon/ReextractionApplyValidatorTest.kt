package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.usercontent.ImportedLexemeFields
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 20 pure revalidation contract: any changed active version, original,
 * span, dictionary revision, language readiness or affected clip link makes the
 * preview stale and requires a fresh preview.
 */
class ReextractionApplyValidatorTest {
    private val japanese = JapaneseLanguagePack.INSTANCE

    @Test
    fun identicalFreshSnapshotIsValidAndCarriesRevalidationInputs() = runBlocking {
        val input = baseInput()
        val preview = plan(input)

        assertEquals(ReextractionValidation.Valid, ReextractionApplyValidator.validate(preview, preview))
        assertEquals(mapOf("ja" to 3L), preview.dictionaryRevisions)
        assertEquals(setOf("ja"), preview.processedLanguages)
        assertEquals(input.lines, preview.lines)
        assertEquals(input.clips, preview.clips)
        assertEquals(1, preview.replacements.size)
        assertEquals(1, preview.affectedClips.size)
    }

    @Test
    fun changedActiveVersionIsStale() = runBlocking {
        val preview = plan(baseInput())
        val fresh = preview.copy(versionUuid = "version-b")
        val validation = ReextractionApplyValidator.validate(preview, fresh)
        assertTrue(validation is ReextractionValidation.Stale)
        assertTrue((validation as ReextractionValidation.Stale).reason.contains("版本"))
    }

    @Test
    fun changedOriginalLineOrStoredSpanIsStale() = runBlocking {
        val input = baseInput()
        val preview = plan(input)

        val changedText = input.copy(
            lines = input.lines.map { line ->
                if (line.lyricLineId == 2L) line.copy(text = "心臓の歌") else line
            },
        )
        assertTrue(
            ReextractionApplyValidator.validate(preview, plan(changedText)) is ReextractionValidation.Stale,
        )

        val changedSpan = input.copy(
            lines = input.lines.map { line ->
                if (line.lyricLineId == 2L) {
                    line.copy(
                        occurrences = line.occurrences.map { occurrence ->
                            occurrence.copy(utf16End = 2, surface = "心臓")
                        },
                    )
                } else {
                    line
                }
            },
        )
        assertTrue(
            ReextractionApplyValidator.validate(preview, plan(changedSpan)) is ReextractionValidation.Stale,
        )
    }

    @Test
    fun changedDictionaryRevisionIsStaleEvenWhenTheDiffLooksIdentical() = runBlocking {
        val input = baseInput()
        val preview = plan(input)
        val fresh = plan(input.copy(dictionaryRevisions = mapOf("ja" to 4L)))
        val validation = ReextractionApplyValidator.validate(preview, fresh)
        assertTrue(validation is ReextractionValidation.Stale)
        assertTrue((validation as ReextractionValidation.Stale).reason.contains("词典"))
    }

    @Test
    fun changedProcessedLanguagesOrAvailabilityIsStale() = runBlocking {
        val input = baseInput()
        val preview = plan(input)
        val unavailable = plan(input.copy(readyPacks = emptyMap()))
        assertTrue(
            ReextractionApplyValidator.validate(preview, unavailable) is ReextractionValidation.Stale,
        )
    }

    @Test
    fun changedOrNewAffectedClipLinkIsStale() = runBlocking {
        val input = baseInput()
        val preview = plan(input)

        val detachedClip = input.copy(
            clips = input.clips.map { it.copy(occurrenceId = null) },
        )
        assertTrue(
            ReextractionApplyValidator.validate(preview, plan(detachedClip)) is ReextractionValidation.Stale,
        )

        val extraClip = input.copy(
            clips = input.clips + input.clips.single().copy(clipId = 10L, externalUuid = "clip-10"),
        )
        assertTrue(
            ReextractionApplyValidator.validate(preview, plan(extraClip)) is ReextractionValidation.Stale,
        )
    }

    @Test
    fun batchSummaryCountsSongsChangesAndDistinctAffectedClips() = runBlocking {
        val first = plan(baseInput())
        val second = plan(baseInput()).copy(trackId = 2L, songTitle = "Second")
        val batch = ReextractionBatchPreview(listOf(first, second))

        assertEquals(2, batch.songCount)
        assertEquals(2, batch.replacements)
        assertEquals(2, batch.totalChanges)
        assertTrue(batch.hasApplicableChanges)
        // Both sample previews reference the same clip id, so the batch counts it once.
        assertEquals(1, batch.affectedClips.size)
    }

    private suspend fun plan(input: ReextractionPreviewInput): ReextractionPreview =
        ReextractionPreviewPlanner.plan(input) { language, form ->
            if (language == "ja" && form == "心臓") {
                ImportedLexemeFields(meaning = "心脏", reading = "しんぞう")
            } else {
                null
            }
        }

    private fun baseInput(): ReextractionPreviewInput = ReextractionPreviewInput(
        trackId = 1L,
        songTitle = "夜の空",
        versionUuid = "version-a",
        versionName = "原版.lrc",
        lines = listOf(
            ReextractionLineSnapshot(
                lyricLineId = 1L,
                lineKey = "ja|夜の空|1",
                lineOrder = 1,
                startTimeMs = 1_000L,
                endTimeMs = 3_000L,
                language = "ja",
                text = "夜の空",
                occurrences = listOf(
                    ReextractionOccurrenceSnapshot(11L, 1L, "ja", "夜", 0, 1, "夜", "よる"),
                    ReextractionOccurrenceSnapshot(12L, 2L, "ja", "空", 2, 3, "空", "そら"),
                ),
            ),
            ReextractionLineSnapshot(
                lyricLineId = 2L,
                lineKey = "ja|心臓の音|1",
                lineOrder = 2,
                startTimeMs = 14_000L,
                endTimeMs = 17_000L,
                language = "ja",
                text = "心臓の音",
                occurrences = listOf(
                    ReextractionOccurrenceSnapshot(21L, 3L, "ja", "心", 0, 1, "心", "こころ"),
                ),
            ),
            ReextractionLineSnapshot(
                lyricLineId = 3L,
                lineKey = "ja|夜の心|1",
                lineOrder = 3,
                startTimeMs = 18_000L,
                endTimeMs = 20_000L,
                language = "ja",
                text = "夜の心",
                occurrences = listOf(
                    ReextractionOccurrenceSnapshot(31L, 1L, "ja", "夜", 0, 1, "夜", "よる"),
                    ReextractionOccurrenceSnapshot(32L, 3L, "ja", "心", 2, 3, "心", "こころ"),
                ),
            ),
        ),
        readyPacks = mapOf("ja" to japanese),
        importedHeadwords = mapOf("ja" to listOf("心臓")),
        clips = listOf(
            ReextractionClipSnapshot(
                clipId = 9L,
                externalUuid = "clip-9",
                name = "心の音",
                occurrenceId = 21L,
                lineKey = "ja|心臓の音|1",
                contextText = "心臓の音",
                selectedText = "心",
                startMs = 14_000L,
                endMs = 16_000L,
            ),
        ),
        dictionaryRevisions = mapOf("ja" to 3L),
    )
}
