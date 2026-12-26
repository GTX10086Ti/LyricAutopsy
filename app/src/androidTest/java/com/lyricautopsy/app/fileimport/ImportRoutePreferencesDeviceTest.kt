package com.lyricautopsy.app.fileimport

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Real SharedPreferences round trip for Ticket 03 route memory (no Room, no grants). */
@RunWith(AndroidJUnit4::class)
class ImportRoutePreferencesDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun vocabularyRouteUsesItsOwnPreferenceKeyAndDefaultsToSystem() {
        val name = "ticket05_route_store_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val first = SharedPreferencesImportRoutePreferencesStore(prefs)
            assertEquals(PickerRoute.SYSTEM, first.preferences.value.vocabulary)
            first.setRoute(ImportFileKind.VOCABULARY, PickerRoute.OTHER_APP)
            val second = SharedPreferencesImportRoutePreferencesStore(prefs)
            assertEquals(PickerRoute.OTHER_APP, second.preferences.value.vocabulary)
            assertEquals(PickerRoute.SYSTEM, second.preferences.value.audio)
            assertEquals(PickerRoute.SYSTEM, second.preferences.value.lyrics)
            assertEquals("other_app", prefs.getString(KEY_VOCABULARY_ROUTE, null))
            second.setRoute(ImportFileKind.VOCABULARY, PickerRoute.SYSTEM)
            assertEquals(PickerRoute.SYSTEM, SharedPreferencesImportRoutePreferencesStore(prefs).preferences.value.vocabulary)
            assertEquals("system", prefs.getString(KEY_VOCABULARY_ROUTE, null))
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test
    fun separateRoutesSurviveNewStoreInstanceAndInvalidValuesDefaultToSystem() {
        val name = "ticket03_route_store_${UUID.randomUUID()}"
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        try {
            val first = SharedPreferencesImportRoutePreferencesStore(prefs)
            assertEquals(PickerRoute.SYSTEM, first.preferences.value.audio)
            assertEquals(PickerRoute.SYSTEM, first.preferences.value.lyrics)

            // Mixed direction 1: audio other app, lyrics system.
            first.setRoute(ImportFileKind.AUDIO, PickerRoute.OTHER_APP)
            val second = SharedPreferencesImportRoutePreferencesStore(prefs)
            assertEquals(PickerRoute.OTHER_APP, second.preferences.value.audio)
            assertEquals(PickerRoute.SYSTEM, second.preferences.value.lyrics)
            assertEquals("other_app", prefs.getString(KEY_AUDIO_ROUTE, null))
            // Lyrics never succeeded yet, so only its default applies.
            assertEquals(null, prefs.getString(KEY_LYRICS_ROUTE, null))
            assertEquals(PickerRoute.SYSTEM, second.preferences.value.lyrics)

            // Mixed direction 2: audio system, lyrics other app.
            second.setRoute(ImportFileKind.LYRICS, PickerRoute.OTHER_APP)
            second.setRoute(ImportFileKind.AUDIO, PickerRoute.SYSTEM)
            val third = SharedPreferencesImportRoutePreferencesStore(prefs)
            assertEquals(PickerRoute.SYSTEM, third.preferences.value.audio)
            assertEquals(PickerRoute.OTHER_APP, third.preferences.value.lyrics)
            assertEquals("system", prefs.getString(KEY_AUDIO_ROUTE, null))
            assertEquals("other_app", prefs.getString(KEY_LYRICS_ROUTE, null))

            // Corrupt/unknown values safely fall back to Open Document.
            prefs.edit().putString(KEY_AUDIO_ROUTE, "mt_manager").commit()
            prefs.edit().putString(KEY_LYRICS_ROUTE, "unknown").commit()
            val recovered = SharedPreferencesImportRoutePreferencesStore(prefs)
            assertEquals(PickerRoute.SYSTEM, recovered.preferences.value.audio)
            assertEquals(PickerRoute.SYSTEM, recovered.preferences.value.lyrics)
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
