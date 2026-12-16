package com.lyricautopsy.app.lyricimport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LyricImportPreferencesTest {
    @Test
    fun `default is no split and sanitizer stores separator only for custom`() {
        val defaults = LyricImportPreferences.sanitized(null, null)
        assertEquals("NONE", defaults.splitRule)
        assertNull(defaults.separator)

        val custom = LyricImportPreferences.sanitized("CUSTOM", " / ")
        assertEquals("CUSTOM", custom.splitRule)
        assertEquals(" / ", custom.separator)

        val customMissing = LyricImportPreferences.sanitized("CUSTOM", "")
        assertEquals("NONE", customMissing.splitRule)
        assertNull(customMissing.separator)

        val otherRule = LyricImportPreferences.sanitized("TAB", " / ")
        assertEquals("TAB", otherRule.splitRule)
        assertNull(otherRule.separator)

        val spaceBoundary = LyricImportPreferences.sanitized("SPACE_BOUNDARY", "/")
        assertEquals("SPACE_BOUNDARY", spaceBoundary.splitRule)
        assertNull(spaceBoundary.separator)

        val sameTime = LyricImportPreferences.sanitized("SAME_TIME", "/")
        assertEquals("SAME_TIME", sameTime.splitRule)
        assertNull(sameTime.separator)

        val untimedNext = LyricImportPreferences.sanitized("UNTIMED_NEXT", "/")
        assertEquals("UNTIMED_NEXT", untimedNext.splitRule)
        assertNull(untimedNext.separator)

        val unknown = LyricImportPreferences.sanitized("FUTURE_RULE", "/")
        assertEquals("NONE", unknown.splitRule)
        assertNull(unknown.separator)
    }

    @Test
    fun `in memory store remembers rule and separator together`() {
        val store = InMemoryLyricImportPreferencesStore()
        store.setRule("CUSTOM", " / ")
        assertEquals("CUSTOM", store.preferences.value.splitRule)
        assertEquals(" / ", store.preferences.value.separator)
        store.setRule("SPACES", "/")
        assertEquals("SPACES", store.preferences.value.splitRule)
        assertNull(store.preferences.value.separator)
    }
}
