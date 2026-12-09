package com.lyricautopsy.app.grammar

import com.lyricautopsy.app.data.grammarPointKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Pure logic of the Room sink's stable point identity. DAO/transaction behavior
 * is exercised against a real Room database in the device tests; keeping this
 * part as a unit test makes the key format itself cheap to pin down.
 */
class GrammarPackRoomSinkTest {
    @Test
    fun pointKeyIsStableAndEscapesItsSeparators() {
        val key = grammarPointKey(
            lineKey = "en|Hello world|1",
            type = "tense",
            quote = "is#reading%",
            order = 2,
        )

        assertEquals("en|Hello world|1#tense#is%23reading%25#2", key)
        assertEquals(key, grammarPointKey("en|Hello world|1", "tense", "is#reading%", 2))
    }

    @Test
    fun differentPointsCannotCollideThroughEscapedSeparators() {
        val withSharpInLineKey = grammarPointKey("a#b", "t", "q", 1)
        val withSharpInQuote = grammarPointKey("a", "b", "t#q", 1)

        assertNotEquals(withSharpInLineKey, withSharpInQuote)
    }
}
