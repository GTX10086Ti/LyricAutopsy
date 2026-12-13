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
 * Global listening-practice preferences shared by every song and learning
 * context. Ticket 04 started with the two step values; ticket 05 adds automatic
 * boundary audition. Later tickets add speed, repeats, gap and layout to the
 * same store. No layout value is written here, so an untouched preference still
 * lets Waveform be the initial default when that layout becomes available (P01).
 */
data class PracticePreferences(
    val dragStepMs: Long = DEFAULT_DRAG_STEP_MS,
    val nudgeStepMs: Long = DEFAULT_NUDGE_STEP_MS,
    /** Spec field `auto`: learners can edit quietly by turning this off. */
    val autoAudition: Boolean = DEFAULT_AUTO_AUDITION,
) {
    companion object {
        const val DEFAULT_DRAG_STEP_MS = 1_000L
        const val DEFAULT_NUDGE_STEP_MS = 200L
        const val DEFAULT_AUTO_AUDITION = true
        val DRAG_STEP_CHOICES: List<Long> = listOf(200L, 500L, 1_000L, 2_000L)
        val NUDGE_STEP_CHOICES: List<Long> = listOf(50L, 100L, 200L, 500L)
    }
}

/** Observable seam: tests change preferences through the UI and read this flow. */
interface PracticePreferencesStore {
    val preferences: StateFlow<PracticePreferences>
    fun setDragStepMs(value: Long)
    fun setNudgeStepMs(value: Long)
    fun setAutoAudition(value: Boolean)
    /** Restores the specification defaults. Clips and the current range are untouched. */
    fun reset()
}

private const val PRACTICE_PREFS_NAME = "listening_practice_preferences"
private const val KEY_DRAG_STEP_MS = "drag"
private const val KEY_NUDGE_STEP_MS = "fine"
private const val KEY_AUTO_AUDITION = "auto"

/** Offline, local-only persistence. Keys match the specification's JSON fields. */
class SharedPreferencesPracticePreferencesStore(
    private val prefs: SharedPreferences,
) : PracticePreferencesStore {

    private val _preferences = MutableStateFlow(readPreferences(prefs))
    override val preferences: StateFlow<PracticePreferences> = _preferences.asStateFlow()

    override fun setDragStepMs(value: Long) {
        require(value in PracticePreferences.DRAG_STEP_CHOICES) { "Unsupported drag step $value" }
        prefs.edit().putLong(KEY_DRAG_STEP_MS, value).commit()
        _preferences.value = _preferences.value.copy(dragStepMs = value)
    }

    override fun setNudgeStepMs(value: Long) {
        require(value in PracticePreferences.NUDGE_STEP_CHOICES) { "Unsupported nudge step $value" }
        prefs.edit().putLong(KEY_NUDGE_STEP_MS, value).commit()
        _preferences.value = _preferences.value.copy(nudgeStepMs = value)
    }

    override fun setAutoAudition(value: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_AUDITION, value).commit()
        _preferences.value = _preferences.value.copy(autoAudition = value)
    }

    override fun reset() {
        prefs.edit()
            .remove(KEY_DRAG_STEP_MS)
            .remove(KEY_NUDGE_STEP_MS)
            .remove(KEY_AUTO_AUDITION)
            .commit()
        _preferences.value = PracticePreferences()
    }

    private fun readPreferences(source: SharedPreferences): PracticePreferences {
        fun read(key: String, allowed: List<Long>, default: Long): Long {
            val stored = source.getLong(key, default)
            return stored.takeIf { it in allowed } ?: default
        }
        return PracticePreferences(
            dragStepMs = read(
                KEY_DRAG_STEP_MS,
                PracticePreferences.DRAG_STEP_CHOICES,
                PracticePreferences.DEFAULT_DRAG_STEP_MS,
            ),
            nudgeStepMs = read(
                KEY_NUDGE_STEP_MS,
                PracticePreferences.NUDGE_STEP_CHOICES,
                PracticePreferences.DEFAULT_NUDGE_STEP_MS,
            ),
            autoAudition = source.getBoolean(
                KEY_AUTO_AUDITION,
                PracticePreferences.DEFAULT_AUTO_AUDITION,
            ),
        )
    }
}

@Composable
fun rememberPracticePreferencesStore(
    injected: PracticePreferencesStore? = null,
): PracticePreferencesStore {
    val context = LocalContext.current
    val applicationContext = context.applicationContext
    val defaultStore = remember(applicationContext) {
        SharedPreferencesPracticePreferencesStore(
            applicationContext.getSharedPreferences(PRACTICE_PREFS_NAME, Context.MODE_PRIVATE),
        )
    }
    return injected ?: defaultStore
}
