package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LineLexeme
import com.lyricautopsy.app.data.LyricLineContext

/**
 * Ticket 11: pure selection rules over one active-only lyric snapshot.
 *
 * Keeping these two lookups out of Compose makes the version-switch contract
 * testable on the JVM: highlighting is computed against the active version's
 * own timing, and a deep link only matches an exact lyric line id inside the
 * active version — never a line order/ordinal that could land on another song
 * or another version's line.
 */

/**
 * Index of the line playing at [positionMs] inside [contexts]: the last line
 * whose start time is at or before the position, or the first line when the
 * position precedes every start. Returns 0 for an empty snapshot (safe state).
 */
fun activeLineIndexAt(contexts: List<LyricLineContext>, positionMs: Long): Int {
    if (contexts.isEmpty()) return 0
    return contexts.indexOfLast { it.current.startTimeMs <= positionMs }.coerceAtLeast(0)
}

/**
 * Exact line-id lookup inside the active snapshot. Null means the referenced
 * line is not part of the currently active version (stale deep link); callers
 * must return to the current Song's safe state instead of guessing by ordinal.
 */
fun activeLineIndexForId(contexts: List<LyricLineContext>, lineId: Long): Int? {
    val index = contexts.indexOfFirst { it.current.lyricLineId == lineId }
    return index.takeIf { it >= 0 }
}

/**
 * True when an occurrence projection may be combined with the displayed
 * active version. Fail-closed: when a displayed version is known, the row's
 * own tag must match it exactly — a blank row tag is rejected rather than
 * trusted. Only when nothing is displayed (legacy untagged fakes) may a blank
 * row tag pass; a tagged row never matches a missing displayed version.
 */
fun LineLexeme.belongsToVersion(displayedVersion: String?): Boolean {
    if (displayedVersion.isNullOrBlank()) return versionUuid.isBlank()
    return versionUuid == displayedVersion
}
