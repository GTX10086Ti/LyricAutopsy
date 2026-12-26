package com.lyricautopsy.app.fileimport

import org.junit.Assert.assertEquals
import org.junit.Test

class ImportRoutePreferencesTest {
    @Test
    fun `defaults to the system picker separately for audio and lyrics`() {
        val preferences = ImportRoutePreferences()

        assertEquals(PickerRoute.SYSTEM, preferences.audio)
        assertEquals(PickerRoute.SYSTEM, preferences.lyrics)
        assertEquals(PickerRoute.SYSTEM, preferences.vocabulary)
        assertEquals(PickerRoute.SYSTEM, preferences.routeFor(ImportFileKind.AUDIO))
        assertEquals(PickerRoute.SYSTEM, preferences.routeFor(ImportFileKind.LYRICS))
        assertEquals(PickerRoute.SYSTEM, preferences.routeFor(ImportFileKind.VOCABULARY))
    }

    @Test
    fun `unknown or missing stored values fall back to the system picker`() {
        assertEquals(PickerRoute.SYSTEM, decodeImportRoute(null))
        assertEquals(PickerRoute.SYSTEM, decodeImportRoute(""))
        assertEquals(PickerRoute.SYSTEM, decodeImportRoute("mt_manager"))
        assertEquals(PickerRoute.SYSTEM, decodeImportRoute("OTHER_APP"))
        assertEquals(PickerRoute.OTHER_APP, decodeImportRoute("other_app"))
        assertEquals(PickerRoute.SYSTEM, decodeImportRoute("system"))
    }

    @Test
    fun `audio and lyrics use separate keys and values`() {
        assertEquals("audio_route", routeStorageKey(ImportFileKind.AUDIO))
        assertEquals("lyrics_route", routeStorageKey(ImportFileKind.LYRICS))
        assertEquals("vocabulary_route", routeStorageKey(ImportFileKind.VOCABULARY))
        assertEquals("system", encodeImportRoute(PickerRoute.SYSTEM))
        assertEquals("other_app", encodeImportRoute(PickerRoute.OTHER_APP))
    }

    @Test
    fun `in memory store keeps last successful route per kind independently`() {
        val store = InMemoryImportRoutePreferencesStore()

        store.setRoute(ImportFileKind.AUDIO, PickerRoute.OTHER_APP)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.audio)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.lyrics)

        store.setRoute(ImportFileKind.LYRICS, PickerRoute.OTHER_APP)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.audio)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.lyrics)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.vocabulary)

        // Vocabulary route memory stays independent from audio and lyrics.
        store.setRoute(ImportFileKind.VOCABULARY, PickerRoute.OTHER_APP)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.vocabulary)
        store.setRoute(ImportFileKind.LYRICS, PickerRoute.SYSTEM)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.audio)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.lyrics)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.vocabulary)

        // Both mixed directions stay independent when one kind changes back.
        store.setRoute(ImportFileKind.AUDIO, PickerRoute.SYSTEM)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.vocabulary)

        store.setRoute(ImportFileKind.LYRICS, PickerRoute.SYSTEM)
        store.setRoute(ImportFileKind.VOCABULARY, PickerRoute.SYSTEM)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.lyrics)
        assertEquals(PickerRoute.SYSTEM, store.preferences.value.vocabulary)
    }

    @Test
    fun `in memory store starts from persisted mixed routes`() {
        val store = InMemoryImportRoutePreferencesStore(
            ImportRoutePreferences(audio = PickerRoute.SYSTEM, lyrics = PickerRoute.OTHER_APP),
        )

        assertEquals(PickerRoute.SYSTEM, store.preferences.value.audio)
        assertEquals(PickerRoute.OTHER_APP, store.preferences.value.lyrics)
    }
}
