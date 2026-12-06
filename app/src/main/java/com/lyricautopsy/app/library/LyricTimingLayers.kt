package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricTimingSource

/**
 * Immutable import-time timing. It is read straight from the `raw*` columns and
 * is never rewritten by normalization, word timing or a later manual correction.
 *
 * [endTimeMs] is the explicit LRC line end only; an end inferred from inline
 * word timing stays in the word-timing layer instead of leaking into raw.
 */
data class RawTiming(
    val startTimeMs: Long,
    val endTimeMs: Long?,
)

/**
 * Normalized timing consumed by detail and (later) playback. [source] records
 * where [endTimeMs] came from, so a derived end time never loses its provenance.
 * A null [source] means the stored key is not a known provenance — it is never
 * guessed to be raw.
 */
data class NormalizedTiming(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val source: LyricTimingSource?,
)

/**
 * Placeholder for the future user-correction layer (T14/T15). It is always null
 * today; when a correction ticket fills it, the correction is written to its own
 * columns and must never rewrite raw or normalized values. [note] is the
 * human-readable reason shown next to a correction.
 */
data class ManualTiming(
    val startTimeMs: Long?,
    val endTimeMs: Long?,
    val note: String? = null,
)

/**
 * Four independent timing layers for one lyric line.
 *
 * Layers are additive, never destructive:
 * - [raw] mirrors the immutable `raw*` columns; its end time is only an explicit
 *   LRC line end, never an end derived from the next line, the track duration or
 *   inline word timing.
 * - [normalized] mirrors `startTimeMs`/`endTimeMs`/`timingSource`.
 * - [wordTimingMs] is deserialized from `inlineTimingMs`; it is its own layer so
 *   writing per-word timings later cannot overwrite the raw line timestamps.
 * - [manualCorrection] is always null for now (no storage yet). When a
 *   correction ticket fills it, the correction must be written to its own
 *   columns and must not rewrite [raw] or [normalized].
 */
data class LyricTimingLayers(
    val raw: RawTiming,
    val normalized: NormalizedTiming,
    val wordTimingMs: List<Long>,
    val manualCorrection: ManualTiming?,
) {
    val hasWordTiming: Boolean get() = wordTimingMs.isNotEmpty()

    val wordTimingSegmentCount: Int get() = wordTimingMs.size

    companion object {
        fun from(entity: LyricLineEntity): LyricTimingLayers = LyricTimingLayers(
            raw = RawTiming(
                startTimeMs = entity.rawStartTimeMs,
                endTimeMs = entity.rawEndTimeMs,
            ),
            normalized = NormalizedTiming(
                startTimeMs = entity.startTimeMs,
                endTimeMs = entity.endTimeMs,
                source = timingSourceOf(entity.timingSource),
            ),
            wordTimingMs = LyricLineImportMapper.deserializeInlineTimingMs(entity.inlineTimingMs),
            // No manual-correction storage exists yet; the layer stays empty
            // instead of being faked from normalized values.
            manualCorrection = null,
        )
    }
}

/**
 * Maps a persisted provenance key to its enum value. An unknown key yields null
 * so it surfaces as "来源未知" instead of being mistaken for raw timing.
 */
internal fun timingSourceOf(storageKey: String): LyricTimingSource? =
    LyricTimingSource.entries.firstOrNull { it.storageKey == storageKey }

/** Single source of truth for the visible provenance label and its test tag. */
data class TimingSourcePresentation(val label: String, val testTag: String)

/** A derived end time must never look like a raw one, even when its basis varies. */
fun LyricTimingSource?.presentation(): TimingSourcePresentation = when (this) {
    LyricTimingSource.RAW -> TimingSourcePresentation("原始", "timing_source_raw")
    LyricTimingSource.DERIVED -> TimingSourcePresentation(
        label = "派生（非原始 LRC 行结束）",
        testTag = "timing_source_derived",
    )
    null -> TimingSourcePresentation("来源未知", "timing_source_unknown")
}

/**
 * How the normalized end time was obtained, described from the stored values so
 * the wording can never drift from the mapper's own fallback order:
 * explicit LRC end, next line start, track duration, own start.
 */
fun endTimeBasis(
    rawEndTimeMs: Long?,
    normalizedEndTimeMs: Long,
    nextStartTimeMs: Long?,
    trackDurationMs: Long?,
): String = when {
    rawEndTimeMs != null -> "原始 LRC 行结束"
    nextStartTimeMs != null && normalizedEndTimeMs == nextStartTimeMs ->
        "由下一行开始时间推导"
    trackDurationMs != null && normalizedEndTimeMs == trackDurationMs ->
        "由曲目时长推导"
    else -> "无后继与曲长，取本行开始时间"
}

/** `m:ss.SSS`; negative imported timestamps keep their sign so they stay visible. */
fun formatLyricTime(timeMs: Long): String {
    val sign = if (timeMs < 0L) "-" else ""
    val absolute = if (timeMs < 0L) -timeMs else timeMs
    val minutes = absolute / 60_000L
    val seconds = (absolute / 1_000L) % 60L
    val millis = absolute % 1_000L
    return "$sign$minutes:${seconds.toString().padStart(2, '0')}." +
        millis.toString().padStart(3, '0')
}
