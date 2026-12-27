package com.lyricautopsy.app.review

import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ticket 16: the frozen lexeme snapshot of an active session round-trips
 * through saved state, so a scope edit plus recreation keeps the same ordered
 * identities and current card.
 */
class ReviewSessionEntriesSaverTest {
    @Test
    fun `session entries round-trip with language form and cue`() {
        val entries = listOf(
            ReviewLexemeEntry(1L, "en", "happy", recallCue = "joy"),
            ReviewLexemeEntry(2L, "ja", "心"),
            ReviewLexemeEntry(3L, "ja", "生", recallCue = "食物相关"),
        )

        val slots = save(entries)

        assertEquals(12, slots.size)
        assertEquals(entries, restore(slots))
    }

    @Test
    fun `empty snapshot round-trips as empty`() {
        val slots = save(emptyList())

        assertTrue(slots.isEmpty())
        assertEquals(emptyList<ReviewLexemeEntry>(), restore(slots))
    }

    @Test
    fun `malformed or partial entries are skipped instead of inventing entries`() {
        val slots = listOf<Any>(
            1L, "en", "happy", "",
            "not-a-number", "ja", "心", "",
            3L, "ja", "空", "空の",
            4L, "en",
        )

        assertEquals(
            listOf(
                ReviewLexemeEntry(1L, "en", "happy"),
                ReviewLexemeEntry(3L, "ja", "空", recallCue = "空の"),
            ),
            restore(slots),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun save(entries: List<ReviewLexemeEntry>): List<Any> {
        val scope = object : SaverScope {
            override fun canBeSaved(value: Any): Boolean = true
        }
        val saved = ReviewSessionEntriesSaver.run { scope.run { save(entries) } }
        return saved as? List<Any> ?: emptyList()
    }

    private fun restore(slots: List<Any>): List<ReviewLexemeEntry> =
        ReviewSessionEntriesSaver.restore(slots).orEmpty()
}
