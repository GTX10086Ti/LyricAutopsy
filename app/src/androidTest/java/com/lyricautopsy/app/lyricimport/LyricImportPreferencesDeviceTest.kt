package com.lyricautopsy.app.lyricimport

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Ticket 06: remembered rule and literal separator survive a new store instance. */
@RunWith(AndroidJUnit4::class)
class LyricImportPreferencesDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "lyric_import_prefs_test_${System.nanoTime()}"

    @After
    fun tearDown() {
        context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        context.deleteSharedPreferences(name)
    }

    @Test
    fun savedRuleAndWhitespaceSeparatorSurviveReopeningAndNonCustomClearsSeparator() {
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val first = SharedPreferencesLyricImportPreferencesStore(prefs)
        assertEquals("NONE", first.preferences.value.splitRule)
        assertNull(first.preferences.value.separator)

        first.setRule("CUSTOM", " / ")
        val reopened = SharedPreferencesLyricImportPreferencesStore(
            context.getSharedPreferences(name, Context.MODE_PRIVATE),
        )
        assertEquals("CUSTOM", reopened.preferences.value.splitRule)
        assertEquals(" / ", reopened.preferences.value.separator)

        reopened.setRule("TAB", " / ")
        val third = SharedPreferencesLyricImportPreferencesStore(
            context.getSharedPreferences(name, Context.MODE_PRIVATE),
        )
        assertEquals("TAB", third.preferences.value.splitRule)
        assertNull(third.preferences.value.separator)
        assertNull(prefs.getString(KEY_LYRIC_SEPARATOR, null))

        // Corrupt/blank custom data decodes to the safe default.
        prefs.edit().putString(KEY_LYRIC_SPLIT_RULE, "CUSTOM").remove(KEY_LYRIC_SEPARATOR).commit()
        val damaged = SharedPreferencesLyricImportPreferencesStore(prefs)
        assertEquals("NONE", damaged.preferences.value.splitRule)
        assertNull(damaged.preferences.value.separator)
    }
}
