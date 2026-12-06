package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LineLexeme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Single-song browsing model: grouping keeps one row per learning unit, and the
 * shuffle is a pure function of `(seed, lexemeId)` so a session order is stable.
 */
class LexemeBrowsingTest {
    @Test
    fun groupingKeepsOneEntryPerLexemeInFirstAppearanceOrder() {
        val rows = listOf(
            row(lexemeId = 10L, form = "linger", lineOrder = 1, start = 0),
            row(lexemeId = 11L, form = "memory", lineOrder = 1, start = 10),
            row(lexemeId = 10L, form = "linger", lineOrder = 2, start = 0),
        )

        val grouped = groupTrackLexemes(rows)

        // First appearance wins: linger (line 1, offset 0) then memory.
        assertEquals(listOf("linger", "memory"), grouped.map { it.normalizedForm })
        assertEquals(listOf(2, 1), grouped.map { it.occurrenceCount })
    }

    @Test
    fun occurrencesAreOrderedByLineThenOffset() {
        val rows = listOf(
            row(lexemeId = 10L, form = "linger", lineOrder = 3, start = 4),
            row(lexemeId = 10L, form = "linger", lineOrder = 2, start = 9),
            row(lexemeId = 10L, form = "linger", lineOrder = 2, start = 1),
        )

        val occurrences = groupTrackLexemes(rows).single().occurrences

        assertEquals(listOf(2, 2, 3), occurrences.map { it.lineOrder })
        assertEquals(listOf(1, 9, 4), occurrences.map { it.utf16Start })
        // The representative context is the earliest occurrence, not the row order.
        assertEquals("L2", occurrences.first().lineText)
    }

    @Test
    fun generatedContextualMeaningWinsAndIsLabelledAsSuch() {
        val contextual = groupTrackLexemes(
            listOf(
                row(
                    lexemeId = 10L,
                    form = "linger",
                    lineOrder = 1,
                    start = 0,
                    contextualMeaning = "在记忆中久久不散",
                    provenance = LexemeProvenance.GENERATED.storageKey,
                ),
            ),
        ).single()

        assertEquals("在记忆中久久不散", contextual.meaning)
        assertEquals(LexemeMeaningSource.CONTEXTUAL, contextual.meaningSource)
        // The dictionary gloss is still available as the base meaning.
        assertEquals("逗留；萦绕不去", contextual.dictionaryMeaning)
    }

    /**
     * T06 stores the dictionary gloss on the occurrence too, labelled DICTIONARY.
     * It is the *base* meaning, not a contextual one, so it must never be read as
     * "语境义" just because the occurrence column is non-null.
     */
    @Test
    fun dictionaryOccurrenceMeaningIsBaseNotContextual() {
        val t06 = groupTrackLexemes(
            listOf(
                row(
                    lexemeId = 10L,
                    form = "linger",
                    lineOrder = 1,
                    start = 0,
                    contextualMeaning = "逗留；萦绕不去",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                ),
            ),
        ).single()

        assertNull(t06.contextualMeaning)
        assertEquals("逗留；萦绕不去", t06.dictionaryMeaning)
        assertEquals(LexemeMeaningSource.DICTIONARY, t06.meaningSource)
        assertEquals("逗留；萦绕不去", t06.meaning)
    }

    /** When the lexeme row has no baseMeaning, the DICTIONARY occurrence copy is used. */
    @Test
    fun dictionaryMeaningFallsBackToLabeledOccurrenceGloss() {
        val fallback = groupTrackLexemes(
            listOf(
                row(
                    lexemeId = 12L,
                    form = "linger",
                    lineOrder = 1,
                    start = 0,
                    baseMeaning = null,
                    contextualMeaning = "逗留；萦绕不去",
                    provenance = LexemeProvenance.DICTIONARY.storageKey,
                ),
            ),
        ).single()

        assertEquals("逗留；萦绕不去", fallback.dictionaryMeaning)
        assertEquals(LexemeMeaningSource.DICTIONARY, fallback.meaningSource)
    }

    @Test
    fun dictionaryMeaningIsTheFallbackAndNoMeaningIsAnExplicitState() {
        val dictionary = groupTrackLexemes(
            listOf(row(lexemeId = 10L, form = "linger", lineOrder = 1, start = 0)),
        ).single()
        assertEquals("逗留；萦绕不去", dictionary.meaning)
        assertEquals(LexemeMeaningSource.DICTIONARY, dictionary.meaningSource)

        val bare = groupTrackLexemes(
            listOf(
                row(
                    lexemeId = 11L,
                    form = "unknown",
                    lineOrder = 1,
                    start = 0,
                    baseMeaning = null,
                ),
            ),
        ).single()
        assertNull(bare.meaning)
        assertEquals(LexemeMeaningSource.NONE, bare.meaningSource)
    }

    @Test
    fun stableShuffleIsIdenticalForTheSameSeed() {
        val lexemes = sixLexemes()

        val first = stableShuffle(lexemes, seed = 1L).map { it.lexemeId }
        val second = stableShuffle(lexemes, seed = 1L).map { it.lexemeId }

        assertEquals(first, second)
        // A permutation, not a filter: nothing is dropped or duplicated.
        assertEquals(lexemes.map { it.lexemeId }.sorted(), first.sorted())
    }

    @Test
    fun stableShuffleChangesTheOrderWhenTheSeedChanges() {
        val lexemes = sixLexemes()

        val seedOne = stableShuffle(lexemes, seed = 1L).map { it.lexemeId }
        val seedTwo = stableShuffle(lexemes, seed = 2L).map { it.lexemeId }

        // A reshuffle must actually reorder; equal seeds are covered above.
        assertNotEquals(seedOne, seedTwo)
    }

    @Test
    fun emptyInputGivesEmptyOutput() {
        assertTrue(groupTrackLexemes(emptyList()).isEmpty())
        assertTrue(stableShuffle(emptyList(), seed = 7L).isEmpty())
    }

    private fun sixLexemes(): List<BrowsedLexeme> = (1L..6L).map { lexemeId ->
        BrowsedLexeme(
            lexemeId = lexemeId,
            normalizedForm = "word$lexemeId",
            displayForm = "word$lexemeId",
            reading = null,
            ipa = null,
            partOfSpeech = "noun",
            dictionaryMeaning = "释义",
            contextualMeaning = null,
            occurrences = listOf(
                row(lexemeId = lexemeId, form = "word$lexemeId", lineOrder = 1, start = 0),
            ),
        )
    }

    @Suppress("LongParameterList")
    private fun row(
        lexemeId: Long,
        form: String,
        lineOrder: Int,
        start: Int,
        contextualMeaning: String? = null,
        baseMeaning: String? = "逗留；萦绕不去",
        provenance: String? = null,
    ) = LineLexeme(
        occurrenceId = lexemeId * 100 + lineOrder * 10 + start,
        lexemeId = lexemeId,
        lyricLineId = lineOrder.toLong(),
        lineOrder = lineOrder,
        language = "en",
        surface = form,
        utf16Start = start,
        utf16End = start + form.length,
        normalizedForm = form,
        displayForm = form,
        partOfSpeech = "verb",
        ipa = "/ˈlɪŋɡər/",
        reading = null,
        baseMeaning = baseMeaning,
        meaningSource = "DICTIONARY",
        contextualMeaning = contextualMeaning,
        provenance = provenance,
        lineText = "L$lineOrder",
        lineStartMs = lineOrder * 1_000L,
        lineEndMs = lineOrder * 1_000L + 2_000L,
    )
}
