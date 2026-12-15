package com.lyricautopsy.app.library

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ticket 11: layout is a global preference stored under `layout`. An untouched
 * or legacy store must still start on Waveform, and an unsupported value must
 * never overwrite a good preference with a broken layout.
 */
class PracticeLayoutPreferenceTest {

    @Test
    fun defaultLayoutIsWaveform() {
        assertEquals(PracticeLayout.WAVEFORM, PracticePreferences().layout)
        assertEquals("waveform", encodePracticeLayout(PracticePreferences().layout))
    }

    @Test
    fun allThreeLayoutsRoundTripThroughTheirStableStorageKeys() {
        PracticeLayout.entries.forEach { layout ->
            assertEquals(layout, decodePracticeLayout(encodePracticeLayout(layout)))
        }
        assertEquals("compact", encodePracticeLayout(PracticeLayout.COMPACT))
        assertEquals("words", encodePracticeLayout(PracticeLayout.WORDS))
    }

    @Test
    fun missingOrUnknownLayoutFallsBackToWaveform() {
        assertEquals(PracticeLayout.WAVEFORM, decodePracticeLayout(null))
        assertEquals(PracticeLayout.WAVEFORM, decodePracticeLayout(""))
        assertEquals(PracticeLayout.WAVEFORM, decodePracticeLayout("spectrogram"))
    }

    @Test
    fun everyLayoutHasADescriptionForTheSingleChoiceList() {
        PracticeLayout.entries.forEach { layout ->
            assertEquals(true, layout.description.isNotBlank())
            assertEquals(true, layout.label.isNotBlank())
        }
    }
}
