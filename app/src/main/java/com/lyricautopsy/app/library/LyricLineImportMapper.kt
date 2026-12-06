package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.trackbundle.TrackBundle

/**
 * Converts parsed LRC lines into the persisted lyric-line contract.
 *
 * The raw layer is never rewritten: [LyricLineEntity.rawText] and
 * [LyricLineEntity.rawStartTimeMs] keep the imported values even when the
 * normalized end is clamped to the track duration or an invalid row is flagged.
 */
object LyricLineImportMapper {
    /**
     * [lineLanguages] is the per-line language list (index-aligned to the parsed
     * lines). When supplied it wins over [ParsedLyricLine.lineLanguage]; entries
     * beyond its size fall back to the parsed value. It is never derived from
     * the track's primary language.
     */
    fun from(
        bundle: TrackBundle,
        lineLanguages: List<String?>? = null,
    ): List<LyricLineEntity> = map(
        lines = bundle.lyrics.parseResult.lines,
        durationMs = bundle.durationMs,
        lineLanguages = lineLanguages,
    )

    fun map(
        lines: List<ParsedLyricLine>,
        durationMs: Long?,
        lineLanguages: List<String?>? = null,
    ): List<LyricLineEntity> {
        val trackDuration = durationMs?.takeIf { it >= 0L }
        return lines.mapIndexed { index, line ->
            val inlineTiming = line.inlineTimingMs
            val importedEnd = line.endTimeMs ?: inlineTiming.lastOrNull()
            val hasImportedEnd = importedEnd != null
            val lineLanguage = lineLanguages?.getOrNull(index) ?: line.lineLanguage
            val timingSource = if (hasImportedEnd) {
                LyricTimingSource.RAW
            } else {
                LyricTimingSource.DERIVED
            }
            val nextStartMs = lines.getOrNull(index + 1)?.startTimeMs
            val normalizedEnd = when {
                hasImportedEnd -> importedEnd!!
                nextStartMs != null -> nextStartMs
                trackDuration != null -> trackDuration
                else -> line.startTimeMs
            }

            var invalid = line.startTimeMs < 0L
            if (importedEnd != null && importedEnd < line.startTimeMs) {
                invalid = true
            }
            if (!hasImportedEnd && normalizedEnd < line.startTimeMs) {
                invalid = true
            }
            if (trackDuration != null && line.startTimeMs > trackDuration) {
                invalid = true
            }
            if (index > 0 && line.startTimeMs <= lines[index - 1].startTimeMs) {
                invalid = true
            }
            if (inlineTiming.any { it < 0L } || inlineTiming.zipWithNext().any { (first, second) -> second < first }) {
                invalid = true
            }

            val boundedEnd = if (trackDuration != null && normalizedEnd > trackDuration) {
                invalid = true
                trackDuration
            } else {
                normalizedEnd
            }

            LyricLineEntity(
                trackId = 0L,
                lineOrder = index + 1,
                rawStartTimeMs = line.startTimeMs,
                rawEndTimeMs = importedEnd,
                rawLineNumber = line.lineNumber,
                rawText = line.rawLine,
                startTimeMs = line.startTimeMs,
                endTimeMs = boundedEnd,
                timingSource = timingSource.storageKey,
                normalizedText = line.text,
                language = lineLanguage,
                inlineTimingMs = serializeInlineTimingMs(inlineTiming),
                validityState = if (invalid) {
                    LyricLineValidityState.INVALID_TIMING.storageKey
                } else {
                    LyricLineValidityState.VALID.storageKey
                },
            )
        }
    }

    fun serializeInlineTimingMs(values: List<Long>): String? =
        values.takeIf { it.isNotEmpty() }?.joinToString(",")

    fun deserializeInlineTimingMs(value: String?): List<Long> = value
        ?.takeIf { it.isNotBlank() }
        ?.split(',')
        ?.map { it.toLong() }
        ?: emptyList()
}
