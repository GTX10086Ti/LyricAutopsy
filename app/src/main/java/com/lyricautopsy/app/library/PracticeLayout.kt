package com.lyricautopsy.app.library

/**
 * The three editors of the listening-practice card. Storage keys match the
 * specification's `layout` JSON field. Waveform is the initial default; a
 * missing or unknown value never writes a broken preference over a good one.
 */
enum class PracticeLayout(
    val storageKey: String,
    val label: String,
    val description: String,
) {
    WAVEFORM(
        storageKey = "waveform",
        label = "波形选段",
        description = "在录音波形上拖动 A/B 边界",
    ),
    COMPACT(
        storageKey = "compact",
        label = "紧凑滑杆",
        description = "双端滑杆，留出更多歌词",
    ),
    WORDS(
        storageKey = "words",
        label = "逐词拼选",
        description = "点选原句中的词或短语",
    ),
    ;

    companion object {
        fun fromStorageKey(key: String?): PracticeLayout =
            entries.firstOrNull { it.storageKey == key } ?: WAVEFORM
    }
}

/** Pure codec seams: the SharedPreferences store uses exactly these functions. */
internal fun decodePracticeLayout(stored: String?): PracticeLayout =
    PracticeLayout.fromStorageKey(stored)

internal fun encodePracticeLayout(layout: PracticeLayout): String = layout.storageKey
