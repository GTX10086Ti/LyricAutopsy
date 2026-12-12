package com.lyricautopsy.app.library

import kotlin.math.roundToLong

/** The shortest range practice is allowed to audition. */
const val PRACTICE_MIN_DURATION_MS = 50L

/**
 * Hardcoded defaults for Ticket 02. Kept in one value object so Ticket 04 can
 * inject persisted preferences without touching the editor or this arithmetic.
 */
data class PracticeSteps(
    val dragMs: Long = 1_000L,
    val nudgeMs: Long = 200L,
)

val PRACTICE_DEFAULT_STEPS = PracticeSteps()

/** One endpoint pair, always as absolute integer milliseconds from the recording. */
data class PracticeRange(val startMs: Long, val endMs: Long)

/** Start is inclusive, end exclusive; neither endpoint may cross the other. */
fun clampPracticeStart(valueMs: Long, endMs: Long, maxMs: Long? = null): Long {
    val closestToEnd = (endMs - PRACTICE_MIN_DURATION_MS).coerceAtLeast(0L)
    val closestToTrackEnd = maxMs?.let { (it - PRACTICE_MIN_DURATION_MS).coerceAtLeast(0L) }
    val upper = if (closestToTrackEnd != null) minOf(closestToEnd, closestToTrackEnd) else closestToEnd
    return valueMs.coerceIn(0L, upper)
}

/**
 * With an unknown [maxMs] there is no upper limit yet; a later known duration
 * clamps at the recording end. A 50 ms minimum always wins over an upper bound.
 */
fun clampPracticeEnd(valueMs: Long, startMs: Long, maxMs: Long? = null): Long {
    val lower = startMs + PRACTICE_MIN_DURATION_MS
    val upper = maxMs ?: Long.MAX_VALUE
    if (upper <= lower) return lower
    return valueMs.coerceIn(lower, upper)
}

/** Initial draft from a lyric line, keeping a usable line exact and repairing an unusable one. */
fun initialPracticeRange(startMs: Long, endMs: Long, maxMs: Long?): PracticeRange {
    // A reversed pair is still a usable local window: its earlier value opens
    // the draft and its later value bounds it. Neither is written back.
    val lower = minOf(startMs, endMs).coerceAtLeast(0L)
    val upperRaw = maxOf(startMs, endMs).coerceAtLeast(0L)
    val upper = if (maxMs != null && maxMs > 0L) minOf(upperRaw, maxMs) else upperRaw
    if (upper - lower >= PRACTICE_MIN_DURATION_MS) {
        return PracticeRange(lower, upper)
    }
    // A zero-length line gets a manually bounded 50 ms window that fits the
    // known recording, so it can still be narrowed once valid audio exists.
    val boundedStart = if (maxMs != null && maxMs > PRACTICE_MIN_DURATION_MS) {
        lower.coerceAtMost(maxMs - PRACTICE_MIN_DURATION_MS)
    } else {
        lower
    }
    return PracticeRange(boundedStart, boundedStart + PRACTICE_MIN_DURATION_MS)
}

/**
 * Round to the nearest whole step from the value captured at drag start. The
 * fractional milliseconds of the anchor survive, so 12.450 + one 1 s step is
 * 13.450 rather than 13.000. No scale argument: a drag never changes the scale.
 */
fun quantizeDragValue(rawValue: Long, anchorMs: Long, stepMs: Long): Long {
    require(stepMs > 0L)
    val steps = ((rawValue - anchorMs).toDouble() / stepMs.toDouble()).roundToLong()
    return anchorMs + steps * stepMs
}

/** Apply an absolute value to one endpoint, clamped without swapping endpoints. */
fun setPracticeEndpoint(
    range: PracticeRange,
    focusEnd: Boolean,
    valueMs: Long,
    maxMs: Long? = null,
): PracticeRange = if (focusEnd) {
    PracticeRange(range.startMs, clampPracticeEnd(valueMs, range.startMs, maxMs))
} else {
    PracticeRange(clampPracticeStart(valueMs, range.endMs, maxMs), range.endMs)
}

/** Move the focused endpoint by whole steps; used by the labeled minus/plus buttons. */
fun stepPracticeRange(
    range: PracticeRange,
    focusEnd: Boolean,
    steps: Long,
    stepMs: Long,
    maxMs: Long? = null,
): PracticeRange {
    val delta = steps * stepMs
    return setPracticeEndpoint(
        range = range,
        focusEnd = focusEnd,
        valueMs = if (focusEnd) range.endMs + delta else range.startMs + delta,
        maxMs = maxMs,
    )
}

/** Drag result: quantize from the gesture anchor, then clamp the focused endpoint. */
fun setPracticeRangeFromDrag(
    range: PracticeRange,
    focusEnd: Boolean,
    rawValue: Long,
    anchorMs: Long,
    stepMs: Long,
    maxMs: Long? = null,
): PracticeRange = setPracticeEndpoint(
    range = range,
    focusEnd = focusEnd,
    valueMs = quantizeDragValue(rawValue, anchorMs, stepMs),
    maxMs = maxMs,
)

/**
 * `SS.sss`, `SS` (elapsed seconds, including past one minute) or `MM:SS.sss`.
 * A comma is accepted as the decimal separator. At most three fractional
 * digits; anything else is malformed and returns null.
 */
fun parsePracticeTime(input: String): Long? {
    val text = input.trim().replace(',', '.')
    if (text.isEmpty()) return null
    val parts = text.split(':')
    if (parts.size > 2) return null

    val minutes: Long
    val secondsPart: String
    if (parts.size == 2) {
        minutes = parts[0].toLongOrNull() ?: return null
        if (parts[0].isEmpty() || !parts[0].all { it.isDigit() }) return null
        secondsPart = parts[1]
    } else {
        minutes = 0L
        secondsPart = parts[0]
    }
    if (minutes < 0L || minutes > Long.MAX_VALUE / 60_000L) return null

    val dot = secondsPart.indexOf('.')
    val whole = if (dot < 0) secondsPart else secondsPart.substring(0, dot)
    val fraction = if (dot < 0) "" else secondsPart.substring(dot + 1)
    if (whole.isEmpty() || !whole.all { it.isDigit() }) return null
    if (fraction.isNotEmpty() && (fraction.length > 3 || !fraction.all { it.isDigit() })) return null
    if (parts.size == 2 && (whole.length > 2 || whole.toLong() >= 60L)) return null
    val seconds = whole.toLongOrNull() ?: return null
    val millis = if (fraction.isEmpty()) 0L else fraction.padEnd(3, '0').toLong()
    return minutes * 60_000L + seconds * 1_000L + millis
}

/**
 * Around-the-line context kept on each side of the local timeline. The full
 * timeline covers the known recording instead; both leave [PracticeRange]
 * values untouched.
 */
const val PRACTICE_CONTEXT_MS = 1_100L

/** The timeline the compact slider currently shows. */
data class PracticeExtent(val minMs: Long, val maxMs: Long, val full: Boolean)

/**
 * A mark is accepted only when it can become the requested endpoint without
 * crossing the other one, dropping below [PRACTICE_MIN_DURATION_MS] or leaving
 * the known recording. Rejections keep the caller's previous range.
 */
sealed class PracticeMarkResult {
    data class Accepted(val range: PracticeRange, val message: String) : PracticeMarkResult()
    data class Rejected(val message: String) : PracticeMarkResult()
}

/**
 * Capture one absolute playhead value into the requested endpoint. Unlike drag
 * and direct entry a mark never clamps: an invalid position explains itself so
 * the learner can try again while the song keeps playing.
 */
fun markPracticeEndpoint(
    range: PracticeRange,
    markEnd: Boolean,
    positionMs: Long,
    maxMs: Long? = null,
): PracticeMarkResult {
    val bounds = when {
        maxMs != null -> "（00:00.000 – ${formatLyricTime(maxMs)}）"
        else -> ""
    }
    if (positionMs < 0L || (maxMs != null && positionMs > maxMs)) {
        return PracticeMarkResult.Rejected("标记位置超出录音范围$bounds，已保留上次选区。")
    }
    if (markEnd) {
        if (positionMs < range.startMs + PRACTICE_MIN_DURATION_MS) {
            return PracticeMarkResult.Rejected(
                "终点必须晚于起点至少 0.050 秒，已保留上次选区。",
            )
        }
        return PracticeMarkResult.Accepted(
            PracticeRange(range.startMs, positionMs),
            "已标记终点 ${formatLyricTime(positionMs)}",
        )
    }
    if (positionMs > range.endMs - PRACTICE_MIN_DURATION_MS) {
        return PracticeMarkResult.Rejected(
            "起点必须早于终点至少 0.050 秒，已保留上次选区。",
        )
    }
    return PracticeMarkResult.Accepted(
        PracticeRange(positionMs, range.endMs),
        "已标记起点 ${formatLyricTime(positionMs)}",
    )
}

/**
 * Full view is 0..known duration. Local view is the original lyric line and
 * the current selection with [PRACTICE_CONTEXT_MS] on each side, clamped
 * exactly at zero and at the known record end. An unknown duration never
 * claims a full scale; the local view stays usable until one arrives.
 */
fun practiceExtent(
    lineStartMs: Long,
    lineEndMs: Long,
    range: PracticeRange,
    maxMs: Long?,
    full: Boolean,
): PracticeExtent {
    val known = maxMs?.takeIf { it > 0L }
    if (full && known != null) return PracticeExtent(0L, known, full = true)

    val lineLow = minOf(lineStartMs, lineEndMs).coerceAtLeast(0L)
    val lineHigh = maxOf(lineStartMs, lineEndMs).coerceAtLeast(0L)
    val low = minOf(lineLow, range.startMs.coerceAtLeast(0L), range.endMs.coerceAtLeast(0L))
    val high = maxOf(lineHigh, range.startMs.coerceAtLeast(0L), range.endMs.coerceAtLeast(0L))
    val min = (low - PRACTICE_CONTEXT_MS).coerceAtLeast(0L)
    val requestedMax = high + PRACTICE_CONTEXT_MS
    val max = if (known != null) minOf(requestedMax, known).coerceAtLeast(min) else requestedMax
    return PracticeExtent(min, max, full = false)
}

/** Result of an exact-time entry; [Rejected] never changes the draft. */
sealed class PracticeInputResult {
    data class Accepted(val range: PracticeRange) : PracticeInputResult()
    data class Rejected(val message: String) : PracticeInputResult()
}

/**
 * Apply user-typed time exactly when valid. Malformed, reversed, too-short or
 * out-of-track values return a useful explanation and leave the last range.
 */
fun applyPracticeTimeInput(
    range: PracticeRange,
    focusEnd: Boolean,
    input: String,
    maxMs: Long? = null,
): PracticeInputResult {
    val value = parsePracticeTime(input)
        ?: return PracticeInputResult.Rejected(
            "请输入有效时间，例如 12.450 或 1:12.450（最多三位小数）。",
        )
    if (maxMs != null && value > maxMs) {
        return PracticeInputResult.Rejected(
            "时间超出录音范围（00:00.000 – ${formatLyricTime(maxMs)}）。",
        )
    }
    val applied = setPracticeEndpoint(range, focusEnd, value, maxMs)
    val actual = if (focusEnd) applied.endMs else applied.startMs
    if (actual != value) {
        return PracticeInputResult.Rejected(
            if (focusEnd) {
                "终点必须晚于起点至少 0.050 秒，已保留上次选区。"
            } else {
                "起点必须早于终点至少 0.050 秒，已保留上次选区。"
            },
        )
    }
    return PracticeInputResult.Accepted(applied)
}
