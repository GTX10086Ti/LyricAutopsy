package com.lyricautopsy.app.usercontent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * One tag identity rule, asserted directly on the shared function the repository
 * and the UI tests both use — so the expectation cannot drift from what is
 * actually stored.
 */
class UserContentTagNormalizationTest {
    @Test
    fun `surrounding whitespace and case do not make a second tag`() {
        assertEquals("chorus", normalizeTag("  Chorus "))
        assertEquals("chorus", normalizeTag("CHORUS"))
    }

    @Test
    fun `inner whitespace collapses to one space`() {
        assertEquals("副歌 chorus", normalizeTag("  副歌 \t  Chorus "))
        assertEquals("a b c", normalizeTag("a\nb\tc"))
    }

    @Test
    fun `a blank name is no tag at all`() {
        assertNull(normalizeTag(""))
        assertNull(normalizeTag("   "))
        assertNull(normalizeTag("\t\n"))
    }

    @Test
    fun `a non latin name keeps its characters`() {
        assertEquals("连读", normalizeTag(" 连读 "))
        assertEquals("パーティクル", normalizeTag("パーティクル"))
    }
}
