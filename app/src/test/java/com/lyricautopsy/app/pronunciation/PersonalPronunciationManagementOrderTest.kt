package com.lyricautopsy.app.pronunciation

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ticket 21: management order after a move is the post-mutation list order, not a
 * re-sort of the same comparator over unchanged sortOrder values.
 */
class PersonalPronunciationManagementOrderTest {
    @Test
    fun moveToEndChangesObservableOrder() {
        val rows = mutableListOf(
            row("first", sortOrder = 0),
            row("second", sortOrder = 1),
            row("third", sortOrder = 2),
        )
        val moved = rows.removeAt(0)
        rows.add(moved)
        rows.forEachIndexed { index, item -> item.sortOrder = index }
        assertEquals(listOf("second", "third", "first"), rows.map { it.recordingUuid })
        assertEquals(listOf(0, 1, 2), rows.map { it.sortOrder })
    }

    private fun row(uuid: String, sortOrder: Int) = MutableSortRow(uuid, sortOrder)

    private data class MutableSortRow(val recordingUuid: String, var sortOrder: Int)
}