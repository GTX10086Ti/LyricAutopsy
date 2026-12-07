package com.lyricautopsy.app.review

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Recall stage projection: only the lexeme, its language and queue progress. */
class ReviewRecallProgressTest {
    @Test
    fun `first remaining lexeme becomes the current card`() {
        val queue = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")

        val card = recallCardOf(queue, ENTRIES)!!

        assertEquals(3L, card.lexemeId)
        assertEquals("apple", card.normalizedForm)
        assertEquals("en", card.languageTag)
        assertEquals(1, card.position)
        assertEquals(3, card.total)
        assertEquals("第 1 / 3 词条", card.progressLabel)
        assertEquals("英语 EN", card.badgeLabel)
        assertEquals("复习词条：apple，语言：英语", card.contentDescription)
    }

    @Test
    fun `completed lexemes leave the card and keep their slot counted`() {
        val queue = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")
        val first = recallCardOf(queue, ENTRIES)!!

        val advanced = queue.markCompleted(first.lexemeId)
        val card = recallCardOf(advanced, ENTRIES)!!

        assertEquals(2L, card.lexemeId)
        assertEquals("linger", card.normalizedForm)
        assertEquals(2, card.position)
        assertEquals(3, card.total)
        assertEquals("第 2 / 3 词条", card.progressLabel)
    }

    @Test
    fun `card language follows the lexeme in a mixed queue`() {
        val queue = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.MIXED)

        val afterEnglish = queue.copy(completedIds = setOf(3L, 1L, 2L))
        val card = recallCardOf(afterEnglish, ENTRIES)!!

        assertEquals("残る", card.normalizedForm)
        assertEquals("ja", card.languageTag)
        assertEquals("日语 JA", card.badgeLabel)
        assertEquals(4, card.position)
        assertEquals(5, card.total)
    }

    @Test
    fun `empty and fully completed queues have no card`() {
        val empty = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "de")
        assertNull(recallCardOf(empty, ENTRIES))

        val completed = ReviewQueueState.fromEntries(
            entries = ENTRIES,
            mode = ReviewQueueMode.SINGLE,
            languageTag = "en",
            completedIds = setOf(3L, 1L, 2L),
        )
        assertNull(recallCardOf(completed, ENTRIES))
    }

    @Test
    fun `ids missing from entries are skipped instead of rendering a blank card`() {
        val stale = ReviewQueueState(
            languageTag = "en",
            mode = ReviewQueueMode.SINGLE,
            orderedLexemeIds = listOf(404L, 3L, 1L),
        )

        val card = recallCardOf(stale, ENTRIES)!!

        // The stale id is skipped and also left out of the denominator, so the
        // last card reads "1 / 2" instead of "2 / 3" and progress can close.
        assertEquals(3L, card.lexemeId)
        assertEquals("apple", card.normalizedForm)
        assertEquals(1, card.position)
        assertEquals(2, card.total)
        assertEquals("第 1 / 2 词条", card.progressLabel)

        // Completing the first present id still closes the progress at 2 / 2.
        val last = recallCardOf(stale.markCompleted(3L), ENTRIES)!!
        assertEquals(1L, last.lexemeId)
        assertEquals(2, last.position)
        assertEquals(2, last.total)
        assertEquals("第 2 / 2 词条", last.progressLabel)
        assertNull(recallCardOf(stale.markCompleted(3L).markCompleted(1L), ENTRIES))

        // A queue made only of stale ids has nothing to show at all.
        val allStale = stale.copy(orderedLexemeIds = listOf(404L, 405L))
        assertNull(recallCardOf(allStale, ENTRIES))
    }

    @Test
    fun `a bound lexeme id resolves its own card instead of the queue head`() {
        val queue = ReviewQueueState.fromEntries(ENTRIES, ReviewQueueMode.SINGLE, "en")

        // The head is apple (3); asking for linger (2) must not return the head.
        val bound = recallCardOf(queue, ENTRIES, lexemeId = 2L)!!

        assertEquals(2L, bound.lexemeId)
        assertEquals("linger", bound.normalizedForm)
        assertEquals(2, bound.position)
        assertEquals(3, bound.total)
        assertEquals("第 2 / 3 词条", bound.progressLabel)

        // A completed lexeme still resolves to itself: the binding outranks the
        // "first not-yet-completed" answer used by the recall page.
        assertEquals(3L, recallCardOf(queue.markCompleted(3L), ENTRIES, 3L)!!.lexemeId)

        // Ids the database no longer has, or never had, yield the empty state.
        assertNull(recallCardOf(queue, ENTRIES, lexemeId = 404L))
        assertNull(recallCardOf(queue, ENTRIES, lexemeId = 4L))
        assertNull(
            recallCardOf(
                ReviewQueueState(
                    languageTag = "en",
                    mode = ReviewQueueMode.SINGLE,
                    orderedLexemeIds = listOf(404L, 3L),
                ),
                ENTRIES,
                lexemeId = 404L,
            ),
        )
    }

    @Test
    fun `language badge resolves known tags and keeps unknown tags readable`() {
        assertEquals("英语 EN", languageBadgeLabel("en"))
        assertEquals("日语 JA", languageBadgeLabel("ja"))
        // An unsupported persisted tag still gets a stable, readable badge.
        assertEquals("de DE", languageBadgeLabel("de"))
    }

    private companion object {
        val ENTRIES = listOf(
            ReviewLexemeEntry(1L, "en", "memory"),
            ReviewLexemeEntry(2L, "en", "linger"),
            ReviewLexemeEntry(3L, "en", "apple"),
            ReviewLexemeEntry(4L, "ja", "残る"),
            ReviewLexemeEntry(5L, "ja", "消える"),
        )
    }
}
