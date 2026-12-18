package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.LyricLineValidityState
import com.lyricautopsy.app.data.LyricTimingSource
import com.lyricautopsy.app.lyricimport.LrcReliableSpan
import com.lyricautopsy.app.lyricimport.ParsedLyricLine
import com.lyricautopsy.app.lyricimport.ReliableInlineSpans
import com.lyricautopsy.app.lyricimport.ReviewedLyrics
import com.lyricautopsy.app.trackbundle.TrackBundle

/**
 * Converts parsed LRC lines into the persisted lyric-line contract.
 *
 * The raw layer is never rewritten: [LyricLineEntity.rawText] and
 * [LyricLineEntity.rawStartTimeMs] keep the imported values even when the
 * normalized end is clamped to the track duration or an invalid row is flagged.
 *
 * [LyricLineEntity.rawEndTimeMs] (and `RAW` provenance) is only written for an
 * explicit LRC line end. An end inferred from the next line, the track duration
 * or inline word timing is normalized/`DERIVED` data and never leaks into raw.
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
        versionUuid: String = "",
    ): List<LyricLineEntity> = map(
        lines = bundle.lyrics.parseResult.lines,
        durationMs = bundle.durationMs,
        lineLanguages = lineLanguages,
        versionUuid = versionUuid,
    )

    /**
     * Persists exactly the reviewed originals and per-line languages of
     * [reviewed], together with the display-only translation columns. The raw
     * source row stays untouched and the translation adds no line key, timing
     * interval or study text.
     */
    fun from(
        reviewed: ReviewedLyrics,
        durationMs: Long?,
        versionUuid: String,
    ): List<LyricLineEntity> {
        val rows = reviewed.rows
        val mapped = map(
            lines = rows.map { row ->
                ParsedLyricLine(
                    startTimeMs = row.startTimeMs,
                    text = row.normalizedOriginal,
                    rawLine = row.rawSourceRow,
                    lineNumber = row.rawLineNumber,
                    endTimeMs = row.explicitEndTimeMs,
                    inlineTimingMs = row.originalInlineTimingMs,
                    rawSourceLine = row.rawSourceRow,
                    sourceRowStartOffset = row.sourceRowStartOffset,
                    sourceRowEndOffset = row.sourceRowEndOffset,
                    sourceBodyStartOffset = row.sourceBodyStartOffset,
                    sourceBodyEndOffset = row.sourceBodyEndOffset,
                    sourceMarkers = row.sourceMarkers,
                    inlineTextRanges = row.inlineTextRanges,
                )
            },
            durationMs = durationMs,
            lineLanguages = reviewed.lineLanguages,
            versionUuid = versionUuid,
        )
        return mapped.mapIndexed { index, entity ->
            val row = rows[index]
            entity.copy(
                translationText = row.translationText,
                translationRow = if (row.translationText != null) {
                    row.translationRow ?: row.rawLineNumber
                } else {
                    null
                },
                // Ticket 09: compact ordered reliable spans on the final
                // original only. The raw inlineTimingMs list stays untouched.
                inlineRangesJson = serializeInlineRangesJson(row.reliableSpans),
            )
        }
    }

    fun map(
        lines: List<ParsedLyricLine>,
        durationMs: Long?,
        lineLanguages: List<String?>? = null,
        versionUuid: String = "",
    ): List<LyricLineEntity> {
        val trackDuration = durationMs?.takeIf { it >= 0L }
        val entities = lines.mapIndexed { index, line ->
            val inlineTiming = line.inlineTimingMs
            // Only an explicit LRC line end belongs to the raw layer; inline word
            // timing is serialized separately and must never become a raw end.
            val rawEnd = line.endTimeMs
            val lineLanguage = lineLanguages?.getOrNull(index) ?: line.lineLanguage
            val timingSource = if (rawEnd != null) {
                LyricTimingSource.RAW
            } else {
                LyricTimingSource.DERIVED
            }
            // Equal starts outside SAME_TIME are distinct originals, not an
            // invalid duplicate. Every row in an equal-start group ends at the
            // next strictly greater start; the last-line fallback is unchanged.
            val nextStartMs = (index + 1 until lines.size)
                .firstOrNull { candidate -> lines[candidate].startTimeMs > line.startTimeMs }
                ?.let { candidate -> lines[candidate].startTimeMs }
            val normalizedEnd: Long = when {
                rawEnd != null -> rawEnd
                nextStartMs != null -> nextStartMs
                trackDuration != null -> trackDuration
                else -> line.startTimeMs
            }

            var invalid = line.startTimeMs < 0L
            if (rawEnd != null && rawEnd < line.startTimeMs) {
                invalid = true
            }
            if (rawEnd == null && normalizedEnd < line.startTimeMs) {
                invalid = true
            }
            if (trackDuration != null && line.startTimeMs > trackDuration) {
                invalid = true
            }
            // A strictly decreasing start is genuinely bad timing data. Equal
            // starts remain separate valid originals with a shared derived end.
            if (index > 0 && line.startTimeMs < lines[index - 1].startTimeMs) {
                invalid = true
            }
            if (inlineTiming.any { it < 0L } || inlineTiming.zipWithNext().any { (first, second) -> second < first }) {
                invalid = true
            }
            // Word timing no longer feeds the normalized end, so these two checks
            // keep the same rows flagged invalid as before that separation: a word
            // timestamp before its own line starts or after the track ends is bad
            // timing data either way.
            if (inlineTiming.any { it < line.startTimeMs }) {
                invalid = true
            }
            if (trackDuration != null && inlineTiming.any { it > trackDuration }) {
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
                versionUuid = versionUuid,
                lineOrder = index + 1,
                rawStartTimeMs = line.startTimeMs,
                rawEndTimeMs = rawEnd,
                rawLineNumber = line.lineNumber,
                rawText = line.rawSourceLine,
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
        // Every persisted line leaves the mapper with its stable identity, so the
        // key does not depend on when (or in which batch) the rows are written.
        return LineKey.assign(entities)
    }

    fun serializeInlineTimingMs(values: List<Long>): String? =
        values.takeIf { it.isNotEmpty() }?.joinToString(",")

    fun deserializeInlineTimingMs(value: String?): List<Long> = value
        ?.takeIf { it.isNotBlank() }
        ?.split(',')
        ?.map { it.toLong() }
        ?: emptyList()

    /** Ticket 09: compact ordered JSON of reliable spans, or null when none. */
    fun serializeInlineRangesJson(spans: List<LrcReliableSpan>): String? =
        ReliableInlineSpans.serialize(spans)

    /** Null means absent or malformed; practice falls back to V1.1 recovery. */
    fun deserializeInlineRangesJson(value: String?): List<LrcReliableSpan>? =
        ReliableInlineSpans.deserialize(value)
}
