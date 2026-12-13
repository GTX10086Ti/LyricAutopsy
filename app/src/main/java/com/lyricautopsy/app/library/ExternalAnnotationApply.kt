package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import com.lyricautopsy.app.data.PRACTICE_CLIP_SOURCE_EXTERNAL
import com.lyricautopsy.app.data.PracticeClipEntity
import java.util.UUID

/**
 * Ticket 16 / P13: what one confirmed annotation import will do with each
 * previewed row. Classification is pure so a mixed file can be judged before a
 * single row is written, and repeated imports cannot create duplicates.
 */
enum class ExternalRowOutcome {
    /** Valid, distinct and selected: written by the one confirmed batch. */
    ADD,
    /** Same passage as saved work or an earlier row, but a different range. */
    ALTERNATIVE,
    /** Exact duplicate of an earlier row in this file. */
    DUPLICATE_FILE,
    /** Exact duplicate of a clip already saved for this song. */
    DUPLICATE_SAVED,
    /** Learner skipped the row, or an un-included alternative. */
    OMITTED,
    /** Invalid row; never written. */
    REJECTED,
}

data class ExternalRowDecision(
    val row: ExternalAnnotationRow,
    val outcome: ExternalRowOutcome,
    val note: String,
    val clip: PracticeClipEntity? = null,
)

data class ExternalApplyCounts(
    val added: Int = 0,
    val omitted: Int = 0,
    val duplicate: Int = 0,
    val rejected: Int = 0,
) {
    val label: String get() = "新增 $added · 跳过 $omitted · 重复 $duplicate · 无效 $rejected"
}

data class ExternalApplyPlan(
    val decisions: List<ExternalRowDecision>,
    val clips: List<PracticeClipEntity>,
    val counts: ExternalApplyCounts,
)

/**
 * Ticket 15 flags an in-file repeat as an advisory note so the preview can
 * explain it without discarding the row. It must still be classifiable here;
 * a row with any other issue stays rejected.
 */
internal val ExternalAnnotationRow.canBeApplied: Boolean
    get() = usable || (repeatedInFileWith != null && issues.all { it.contains("重复") })

/** Text identity of a passage: an occurrence's UTF-16 span, or a line-level excerpt. */
private data class PassageKey(
    val trackId: Long,
    val lyricLineId: Long,
    val textKey: String,
)

private data class ExactKey(
    val passage: PassageKey,
    val startMs: Long,
    val endMs: Long,
)

/**
 * A clip can be identified by its matched occurrence, its exact excerpt or
 * both. Older/manual clips may keep only the excerpt, so both identities are
 * compared: an imported row must not slip past a saved passage because one
 * side recorded the UTF-16 span and the other recorded only the text.
 */
private fun PracticeClipEntity.passageKeys(): Set<PassageKey> {
    val keys = mutableSetOf<PassageKey>()
    if (utf16Start != null && utf16End != null) {
        keys += PassageKey(trackId, lyricLineId, "occ:$utf16Start-$utf16End")
    }
    if (!selectedText.isNullOrBlank()) {
        keys += PassageKey(trackId, lyricLineId, "line:$selectedText")
    }
    return keys
}

private fun PracticeClipEntity.exactKeys(): Set<ExactKey> =
    passageKeys().map { ExactKey(it, startMs, endMs) }.toSet()

/**
 * Builds the single confirmed write plan. Song scope, one-based lyric line,
 * matched occurrence-or-text and the absolute interval form the exact key:
 * collapse those, treat a different timing for the same passage as an
 * alternative and leave it out until the learner explicitly includes it.
 */
internal fun planExternalAnnotationApply(
    rows: List<ExternalAnnotationRow>,
    lines: List<LyricLineEntity>,
    trackId: Long,
    existingClips: List<PracticeClipEntity>,
    omitted: Set<Int> = emptySet(),
    includedAlternatives: Set<Int> = emptySet(),
    matchChoices: Map<Int, ExternalMatchChoice> = emptyMap(),
    createdAt: Long = System.currentTimeMillis(),
): ExternalApplyPlan {
    val savedExact = existingClips.flatMap { it.exactKeys() }.toSet()
    val savedPassages = existingClips.flatMap { it.passageKeys() }.toSet()
    val seenExact = mutableSetOf<ExactKey>()
    val seenPassages = mutableSetOf<PassageKey>()

    val decisions = mutableListOf<ExternalRowDecision>()
    val clips = mutableListOf<PracticeClipEntity>()
    var counts = ExternalApplyCounts()

    rows.forEach { row ->
        val decision = when {
            row.index in omitted -> ExternalRowDecision(
                row, ExternalRowOutcome.OMITTED, "已跳过；未写入。",
            )
            !row.canBeApplied -> ExternalRowDecision(
                row, ExternalRowOutcome.REJECTED,
                "无效行；未写入。${row.issues.joinToString(" ")}",
            )
            else -> {
                val line = lines.getOrNull((row.line ?: 0) - 1)
                val text = row.text
                val start = row.startMs
                val end = row.endMs
                if (line == null || text.isNullOrBlank() || start == null || end == null) {
                    ExternalRowDecision(row, ExternalRowOutcome.REJECTED, "行或时间不可用；未写入。")
                } else {
                    val matchIndex = when {
                        row.matches.size == 1 -> 0
                        else -> (matchChoices[row.index] as? ExternalMatchChoice.Occurrence)
                            ?.matchIndex?.takeIf { it in row.matches.indices }
                    }
                    val match = matchIndex?.let { row.matches[it] }
                    val passages = buildSet {
                        if (match != null) {
                            add(PassageKey(trackId, line.lyricLineId,
                                "occ:${match.utf16Start}-${match.utf16End}"))
                        }
                        add(PassageKey(trackId, line.lyricLineId, "line:$text"))
                    }
                    val exacts = passages.map { ExactKey(it, start, end) }.toSet()
                    when {
                        exacts.any { it in seenExact } -> ExternalRowDecision(
                            row, ExternalRowOutcome.DUPLICATE_FILE, "与文件中已包含行完全重复；未重复写入。",
                        )
                        exacts.any { it in savedExact } -> ExternalRowDecision(
                            row, ExternalRowOutcome.DUPLICATE_SAVED, "与已保存片段完全重复；未重复写入。",
                        )
                        passages.any { it in seenPassages || it in savedPassages } -> {
                            if (row.index in includedAlternatives) {
                                val clip = buildClip(line, row, text, match, start, end,
                                    createdAt + row.index)
                                seenExact += exacts
                                seenPassages += passages
                                clips += clip
                                ExternalRowDecision(
                                    row, ExternalRowOutcome.ADD, "已显式加入备选时间。", clip,
                                )
                            } else {
                                ExternalRowDecision(
                                    row, ExternalRowOutcome.ALTERNATIVE,
                                    "同一段落的不同时间；可试听，需显式加入才会写入。",
                                )
                            }
                        }
                        else -> {
                            val clip = buildClip(line, row, text, match, start, end,
                                createdAt + row.index)
                            seenExact += exacts
                            seenPassages += passages
                            clips += clip
                            ExternalRowDecision(row, ExternalRowOutcome.ADD, "将写入练习片段。", clip)
                        }
                    }
                }
            }
        }
        counts = when (decision.outcome) {
            ExternalRowOutcome.ADD -> counts.copy(added = counts.added + 1)
            ExternalRowOutcome.OMITTED, ExternalRowOutcome.ALTERNATIVE ->
                counts.copy(omitted = counts.omitted + 1)
            ExternalRowOutcome.DUPLICATE_FILE, ExternalRowOutcome.DUPLICATE_SAVED ->
                counts.copy(duplicate = counts.duplicate + 1)
            ExternalRowOutcome.REJECTED -> counts.copy(rejected = counts.rejected + 1)
        }
        decisions += decision
    }
    return ExternalApplyPlan(decisions, clips, counts)
}

/**
 * Ticket 16: imported clips with a resolved occurrence feed the Words layout
 * without rewriting the lyric line. Unresolved line-level clips and manually
 * saved passages are deliberately excluded, so no word gets a false timing.
 * Different timings for the same text survive as selectable candidates.
 */
internal fun annotationClipWordTimingSource(
    clips: List<PracticeClipEntity>,
    base: PracticeWordTimingSource,
): PracticeWordTimingSource = PracticeWordTimingSource { line ->
    base.timingsFor(line) + clips.filter { clip ->
        clip.source == PRACTICE_CLIP_SOURCE_EXTERNAL &&
            clip.lyricLineId == line.lyricLineId &&
            clip.utf16Start != null && clip.utf16End != null &&
            !clip.selectedText.isNullOrBlank() &&
            clip.utf16Start >= 0 &&
            clip.utf16End <= line.normalizedText.length &&
            clip.utf16Start < clip.utf16End &&
            line.normalizedText.substring(clip.utf16Start, clip.utf16End) == clip.selectedText
    }.map { clip ->
        PracticeWordTiming(
            utf16Start = clip.utf16Start!!,
            utf16End = clip.utf16End!!,
            startMs = clip.startMs,
            endMs = clip.endMs,
            estimated = clip.estimated,
            source = clip.source,
            candidateId = clip.externalUuid,
        )
    }
}

private fun buildClip(
    line: LyricLineEntity,
    row: ExternalAnnotationRow,
    text: String,
    match: ExternalTextMatch?,
    start: Long,
    end: Long,
    createdAt: Long,
): PracticeClipEntity = PracticeClipEntity(
    externalUuid = UUID.randomUUID().toString(),
    trackId = line.trackId,
    lyricLineId = line.lyricLineId,
    lineKey = line.lineKey,
    lineOrder = line.lineOrder,
    contextText = line.normalizedText,
    // An external file has no dictionary occurrence id; only the UTF-16 span
    // and the exact excerpt are carried forward for the word layout.
    occurrenceId = null,
    utf16Start = match?.utf16Start,
    utf16End = match?.utf16End,
    selectedText = text,
    name = text,
    startMs = start,
    endMs = end,
    source = PRACTICE_CLIP_SOURCE_EXTERNAL,
    estimated = row.estimated ?: false,
    createdAt = createdAt,
)
