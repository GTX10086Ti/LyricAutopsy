package com.lyricautopsy.app.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure queue semantics: language isolation, stable order and session completion. */
class ReviewQueueTest {
    @Test
    fun `single language queues are separate`() {
        val english = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
        val japanese = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "ja")

        assertEquals(listOf(3L, 1L), english.orderedLexemeIds)
        assertEquals(listOf(2L), japanese.orderedLexemeIds)
        assertEquals("en", english.languageTag)
        assertEquals("ja", japanese.languageTag)
        assertTrue(ENTRIES.filter { it.lexemeId in english.orderedLexemeIds }
            .all { it.languageTag == "en" })
        assertTrue(ENTRIES.filter { it.lexemeId in japanese.orderedLexemeIds }
            .all { it.languageTag == "ja" })
    }

    @Test
    fun `mixed queue is explicit and contains both languages`() {
        val single = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
        val mixed = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.MIXED)

        assertEquals(ReviewQueueMode.SINGLE, single.mode)
        assertEquals(ReviewQueueMode.MIXED, mixed.mode)
        assertNull(mixed.languageTag)
        assertEquals(3, mixed.orderedLexemeIds.size)
        assertEquals(setOf("en", "ja"), ENTRIES
            .filter { it.lexemeId in mixed.orderedLexemeIds }
            .map { it.languageTag }
            .toSet())
    }

    @Test
    fun `completed lexemes do not reenter remaining or a regenerated queue`() {
        val queue = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
        assertEquals(3L, queue.next)

        val completed = queue.markCompleted(3L)
        assertEquals(listOf(1L), completed.remaining)
        assertEquals(1L, completed.next)

        val regenerated = ReviewQueueState.fromEntries(
            entries = ENTRIES,
            mode = ReviewQueueMode.SINGLE,
            languageTag = "en",
            completedIds = completed.completedIds,
        )
        assertFalse(regenerated.orderedLexemeIds.contains(3L))
        assertEquals(listOf(1L), regenerated.remaining)
    }

    @Test
    fun `stable ordering uses head forms instead of database ids`() {
        val entries = listOf(
            ReviewLexemeEntry(lexemeId = 90L, languageTag = "en", normalizedForm = "zulu"),
            ReviewLexemeEntry(lexemeId = 1L, languageTag = "en", normalizedForm = "apple"),
            ReviewLexemeEntry(lexemeId = 45L, languageTag = "en", normalizedForm = "memory"),
        )

        val queue = ReviewQueueState.fromEntries(entries, ReviewQueueMode.SINGLE, "en")

        assertEquals(listOf(1L, 45L, 90L), queue.orderedLexemeIds)
    }

    private companion object {
        val ENTRIES = listOf(
            ReviewLexemeEntry(1L, "en", "memory"),
            ReviewLexemeEntry(2L, "ja", "残る"),
            ReviewLexemeEntry(3L, "en", "apple"),
        )
    }
}
