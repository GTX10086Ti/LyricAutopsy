package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity

/**
 * Stable identity of one lyric line inside its track.
 *
 * The key is `<language>|<normalizedText>|<duplicateOrdinal>` and deliberately
 * contains no database auto-increment id: re-parsing the same source, restarting
 * the app or migrating the database must reproduce exactly the same key. The
 * ordinal counts, from 1, the occurrences of the same `(language, text)` pair
 * within one track, so a repeated chorus line gets `...|1` and `...|2` instead of
 * overwriting or colliding with its twin.
 *
 * A null [LyricLineEntity.language] is written as an empty string, because the
 * `language` column is nullable while the key is not.
 */
object LineKey {
    /** `<language>|<normalizedText>|<duplicateOrdinal>`; null language becomes `""`. */
    fun of(language: String?, normalizedText: String, duplicateOrdinal: Int): String =
        "${language ?: ""}|$normalizedText|$duplicateOrdinal"

    /**
     * Assigns a key to every line that still has a blank one, numbering
     * duplicates within `(track, language, text)` by list order.
     *
     * The group includes the track because the unique index is
     * `(trackId, lineKey)`: the same text in two tracks must not consume two
     * ordinals of one sequence, and two tracks must never share a counter. The
     * import mapper hands in lines that all still carry `trackId = 0`, so there
     * it degenerates to `(language, text)`, exactly as intended; the database
     * write seam hands in one track's rows after the id has been assigned.
     *
     * A line that already carries a non-blank key keeps it untouched: the import
     * mapper computes the keys, and the database write seam runs the same
     * function again as a safety net. Only a blank key — the value every
     * pre-v11 row and every test construction site carries — is derived here.
     *
     * Numbering runs in two passes so the result does not depend on line order:
     * every key already present in the batch is registered first, then each
     * blank line takes the next ordinal of its group that no registered key of
     * the same track occupies yet. A batch of blank lines only — the shape the
     * import mapper always produces — therefore numbers `1, 2, 3, …` by list
     * order exactly as before, while a mixed batch cannot hand a blank line an
     * ordinal a keyed sibling of the same track already uses, whichever of the
     * two comes first.
     *
     * The registry is keyed by track as well, because the key string carries no
     * track id: two tracks may legitimately own the identical key `en|Chorus|1`.
     */
    fun assign(lines: List<LyricLineEntity>): List<LyricLineEntity> {
        // The unique index is (versionUuid, lineKey): equal keys in two versions
        // are expected, so the registry and duplicate counter reset per version.
        // A transient line without a version falls back to its track group.
        val used = HashMap<String, MutableSet<String>>()
        fun scopeOf(line: LyricLineEntity): String =
            if (line.versionUuid.isNotBlank()) "v:${line.versionUuid}" else "t:${line.trackId}"
        lines.forEach { line ->
            if (line.lineKey.isNotBlank()) {
                used.getOrPut(scopeOf(line)) { HashSet() } += line.lineKey
            }
        }
        val seen = HashMap<Triple<String, String, String>, Int>()
        return lines.map { line ->
            if (line.lineKey.isNotBlank()) {
                line
            } else {
                val scope = scopeOf(line)
                val group = Triple(scope, line.language ?: "", line.normalizedText)
                val taken = used.getOrPut(scope) { HashSet() }
                var ordinal = (seen[group] ?: 0) + 1
                while (of(line.language, line.normalizedText, ordinal) in taken) {
                    ordinal++
                }
                val key = of(line.language, line.normalizedText, ordinal)
                seen[group] = ordinal
                taken += key
                line.copy(lineKey = key)
            }
        }
    }
}
