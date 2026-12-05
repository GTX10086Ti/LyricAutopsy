package com.lyricautopsy.app

import org.junit.Assert.assertEquals
import org.junit.Test

class PrimaryDestinationTest {
    @Test
    fun `primary navigation has exactly the two approved destinations`() {
        assertEquals(
            listOf("学歌", "背词"),
            PrimaryDestination.entries.map { it.label },
        )
    }
}
