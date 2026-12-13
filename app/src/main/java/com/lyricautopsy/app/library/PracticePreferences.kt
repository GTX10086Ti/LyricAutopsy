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
 * boundary audition. Ticket 06 adds speed and repeat count; ticket 07 adds the
 * speaking gap. Ticket 11 adds the globally persisted editor layout. An
 * untouched preference still starts on Waveform (P01).
 */
data class PracticePreferences(
    /** Spec field `layout`; global across songs, review and app restarts. */
    val layout: PracticeLayout = DEFAULT_LAYOUT,
    val dragStepMs: Long = DEFAULT_DRAG_STEP_MS,
    val nudgeStepMs: Long = DEFAULT_NUDGE_STEP_MS,
    /** Spec field `auto`: learners can edit quietly by turning this off. */
    val autoAudition: Boolean = DEFAULT_AUTO_AUDITION,
    /** Spec field `speed`: practice playback multiplier; ordinary song is untouched. */
    val speed: Float = DEFAULT_SPEED,
    /** Spec field `count`: 1/3/5, or 0 for unlimited. */
    val repeatCount: Int = DEFAULT_REPEAT_COUNT,
    /** Spec field `gap`: 0, 1000, 2000, or -1 for one source-duration pass. */
    val gapMs: Long = DEFAULT_GAP_MS,
) {
    companion object {
        val DEFAULT_LAYOUT: PracticeLayout = PracticeLayout.WAVEFORM
        const val DEFAULT_DRAG_STEP_MS = 1_000L
        const val DEFAULT_NUDGE_STEP_MS = 200L
        const val DEFAULT_AUTO_AUDITION = true
        const val DEFAULT_SPEED = 1f
        const val DEFAULT_REPEAT_COUNT = 0
        const val DEFAULT_GAP_MS = 0L
        val DRAG_STEP_CHOICES: List<Long> = listOf(200L, 500L, 1_000L, 2_000L)
        val NUDGE_STEP_CHOICES: List<Long> = listOf(50L, 100L, 200L, 500L)
        val SPEED_CHOICES: List<Float> = listOf(0.5f, 0.75f, 1f)
        val REPEAT_COUNT_CHOICES: List<Int> = listOf(0, 1, 3, 5)
        val GAP_CHOICES: List<Long> = listOf(0L, 1_000L, 2_000L, -1L)
    }
}

/** Short, stable label used for chips and test tags. */
internal fun formatPracticeSpeed(speed: Float): String = when (speed) {
    0.5f -> "0.5"
    0.75f -> "0.75"
    else -> "1"
}

internal fun formatRepeatCount(count: Int): String = if (count == 0) "∞" else "$count"

/** Compact label for the storyboard's 跟读留白 choices. */
internal fun formatPracticeGap(gapMs: Long): String = when (gapMs) {
    -1L -> "等长"
    0L -> "连续"
    1_000L -> "1s"
    2_000L -> "2s"
    else -> "${gapMs}ms"
}

/** Observable seam: tests change preferences through the UI and read this flow. */
interface PracticePreferencesStore {
    val preferences: StateFlow<PracticePreferences>
    fun setLayout(value: PracticeLayout)
    fun setDragStepMs(value: Long)
    fun setNudgeStepMs(value: Long)
    fun setAutoAudition(value: Boolean)
    fun setSpeed(value: Float)
    fun setRepeatCount(value: Int)
    fun setGapMs(value: Long)
    /**
     * Applies a fully validated document in one transition: one disk commit and
     * one observable state change. Import and reset both use this seam so no
     * learner can observe a half-imported preference set.
     */
    fun applyAll(value: PracticePreferences)
    /** Restores the specification defaults. Clips and the current range are untouched. */
    fun reset()
}

private const val PRACTICE_PREFS_NAME = "listening_practice_preferences"
private const val KEY_LAYOUT = "layout"
private const val KEY_DRAG_STEP_MS = "drag"
private const val KEY_NUDGE_STEP_MS = "fine"
private const val KEY_AUTO_AUDITION = "auto"
private const val KEY_SPEED = "speed"
private const val KEY_REPEAT_COUNT = "count"
private const val KEY_GAP_MS = "gap"

/** Offline, local-only persistence. Keys match the specification's JSON fields. */
class SharedPreferencesPracticePreferencesStore(
    private val prefs: SharedPreferences,
) : PracticePreferencesStore {

    private val _preferences = MutableStateFlow(readPreferences(prefs))
    override val preferences: StateFlow<PracticePreferences> = _preferences.asStateFlow()

    override fun setLayout(value: PracticeLayout) {
        prefs.edit().putString(KEY_LAYOUT, encodePracticeLayout(value)).commit()
        _preferences.value = _preferences.value.copy(layout = value)
    }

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

    override fun setSpeed(value: Float) {
        require(value in PracticePreferences.SPEED_CHOICES) { "Unsupported speed $value" }
        prefs.edit().putFloat(KEY_SPEED, value).commit()
        _preferences.value = _preferences.value.copy(speed = value)
    }

    override fun setRepeatCount(value: Int) {
        require(value in PracticePreferences.REPEAT_COUNT_CHOICES) { "Unsupported count $value" }
        prefs.edit().putInt(KEY_REPEAT_COUNT, value).commit()
        _preferences.value = _preferences.value.copy(repeatCount = value)
    }

    override fun setGapMs(value: Long) {
        require(value in PracticePreferences.GAP_CHOICES) { "Unsupported practice gap $value" }
        prefs.edit().putLong(KEY_GAP_MS, value).commit()
        _preferences.value = _preferences.value.copy(gapMs = value)
    }

    override fun applyAll(value: PracticePreferences) {
        prefs.edit()
            .putString(KEY_LAYOUT, encodePracticeLayout(value.layout))
            .putLong(KEY_DRAG_STEP_MS, value.dragStepMs)
            .putLong(KEY_NUDGE_STEP_MS, value.nudgeStepMs)
            .putBoolean(KEY_AUTO_AUDITION, value.autoAudition)
            .putFloat(KEY_SPEED, value.speed)
            .putInt(KEY_REPEAT_COUNT, value.repeatCount)
            .putLong(KEY_GAP_MS, value.gapMs)
            .commit()
        _preferences.value = value
    }

    override fun reset() = applyAll(PracticePreferences())

    private fun readPreferences(source: SharedPreferences): PracticePreferences {
        fun read(key: String, allowed: List<Long>, default: Long): Long {
            val stored = source.getLong(key, default)
            return stored.takeIf { it in allowed } ?: default
        }
        return PracticePreferences(
            layout = decodePracticeLayout(source.getString(KEY_LAYOUT, null)),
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
            speed = source.getFloat(KEY_SPEED, PracticePreferences.DEFAULT_SPEED)
                .takeIf { it in PracticePreferences.SPEED_CHOICES }
                ?: PracticePreferences.DEFAULT_SPEED,
            repeatCount = source.getInt(KEY_REPEAT_COUNT, PracticePreferences.DEFAULT_REPEAT_COUNT)
                .takeIf { it in PracticePreferences.REPEAT_COUNT_CHOICES }
                ?: PracticePreferences.DEFAULT_REPEAT_COUNT,
            gapMs = read(
                KEY_GAP_MS,
                PracticePreferences.GAP_CHOICES,
                PracticePreferences.DEFAULT_GAP_MS,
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
