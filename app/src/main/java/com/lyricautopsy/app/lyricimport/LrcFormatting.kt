package com.lyricautopsy.app.lyricimport

/** LRC-style preview time: mm:ss.cc (centiseconds). */
fun formatLrcTimestamp(timeMs: Long): String {
    val safeMs = timeMs.coerceAtLeast(0L)
    val totalCentiseconds = safeMs / 10L
    val minutes = totalCentiseconds / 6_000L
    val seconds = (totalCentiseconds / 100L) % 60L
    val centiseconds = totalCentiseconds % 100L
    return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}." +
        centiseconds.toString().padStart(2, '0')
}

fun ParsedLyricLine.previewRow(): String = "${formatLrcTimestamp(startTimeMs)}  $text"
