package com.lyricautopsy.app.library

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ticket 15 · Storyboard A
 *
 * The 学习标记 display switch is a rendering preference only: it starts on and
 * is remembered across restarts, and it is never part of the study projection,
 * selection, translation, playback or eligibility state.
 */
interface StudyMarkerPreferenceStore {
    val markersEnabled: StateFlow<Boolean>
    fun setMarkersEnabled(value: Boolean)
}

const val STUDY_MARKER_PREFS_NAME = "study_reader_preferences"
private const val KEY_MARKERS_ENABLED = "markers_enabled"

/** Local-only persistence; the default is on for a fresh install. */
class SharedPreferencesStudyMarkerPreferenceStore(
    private val prefs: SharedPreferences,
) : StudyMarkerPreferenceStore {
    private val _markersEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_MARKERS_ENABLED, true),
    )
    override val markersEnabled: StateFlow<Boolean> = _markersEnabled.asStateFlow()

    override fun setMarkersEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_MARKERS_ENABLED, value).commit()
        _markersEnabled.value = value
    }
}

@Composable
fun rememberStudyMarkerPreferenceStore(
    injected: StudyMarkerPreferenceStore? = null,
): StudyMarkerPreferenceStore {
    val context = LocalContext.current
    val applicationContext = context.applicationContext
    val defaultStore = remember(applicationContext) {
        SharedPreferencesStudyMarkerPreferenceStore(
            applicationContext.getSharedPreferences(STUDY_MARKER_PREFS_NAME, Context.MODE_PRIVATE),
        )
    }
    return injected ?: defaultStore
}
