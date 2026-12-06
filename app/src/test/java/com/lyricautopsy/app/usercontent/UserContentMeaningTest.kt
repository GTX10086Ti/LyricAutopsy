package com.lyricautopsy.app.usercontent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The displayed-meaning rule is the whole override contract: a correction wins,
 * the source meaning is the fallback, and nothing here writes to the source.
 */
class UserContentMeaningTest {
    @Test
    fun `a correction outranks the dictionary meaning`() {
        val (meaning, origin) = effectiveMeaning(
            baseMeaning = "逗留；萦绕不去",
            override = "（此处）久久不散",
        )

        assertEquals("（此处）久久不散", meaning)
        assertEquals(MeaningOrigin.USER_OVERRIDE, origin)
        assertEquals("用户纠正", origin.label)
    }

    @Test
    fun `without a correction the dictionary meaning is shown with its own label`() {
        val (meaning, origin) = effectiveMeaning(baseMeaning = "逗留；萦绕不去", override = null)

        assertEquals("逗留；萦绕不去", meaning)
        assertEquals(MeaningOrigin.DICTIONARY, origin)
    }

    @Test
    fun `a blank correction is not a correction`() {
        val (meaning, origin) = effectiveMeaning(baseMeaning = "留下", override = "   ")

        assertEquals("留下", meaning)
        assertEquals(MeaningOrigin.DICTIONARY, origin)
    }

    @Test
    fun `neither a correction nor a source meaning is an explicit empty state`() {
        val (meaning, origin) = effectiveMeaning(baseMeaning = null, override = "")

        assertNull(meaning)
        assertEquals(MeaningOrigin.NONE, origin)
        assertEquals("暂无释义", origin.label)
    }
}
