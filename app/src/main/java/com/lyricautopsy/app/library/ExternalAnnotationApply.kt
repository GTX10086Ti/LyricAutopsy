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

/**
 * Ticket 14: the previewed target captured when the external annotation
 * preview opens. [versionUuid] is the Song's active lyric version at that
 * moment and [recordingRevision] is the primary media source's revision; both
 * are revalidated before a confirmed batch writes anything. [durationMs] is
 * the recording duration used for interval bounds at capture time.
 */
data class ExternalAnnotationTarget(
    val trackId: Long,
    val versionUuid: String,
    val recordingRevision: Int?,
    val durationMs: Long? = null,
)

/** Outcome of one confirmed annotation batch write. */
sealed interface ExternalAnnotationApplyResult {
    data object Applied : ExternalAnnotationApplyResult
    data class Rejected(val reason: String) : ExternalAnnotationApplyResult
}

/**
 * Ticket 14: apply-time guard for confirmed external annotation clips.
 * Production validates and writes in one Room transaction; tests without a
 * database double rely on [validateExternalAnnotationClipsAgainstSnapshot]
 * and the dialog's captured target.
 */
fun interface ExternalAnnotationApplyGuard {
    suspend fun apply(
        clips: List<PracticeClipEntity>,
        target: ExternalAnnotationTarget,
        snapshotLines: List<LyricLineEntity>,
    ): ExternalAnnotationApplyResult
}

/**
 * Ticket 14: a clip snapshot is ready to apply only while it still agrees with
 * the captured target version and the previewed original lines: stable
 * identity, Song owner, source version, live line snapshot, selection text and
 * UTF-16 range, and absolute interval. A live line without a dictionary
 * occurrence (occurrenceId == null) stays valid; an external clip carrying a
 * dictionary occurrence is rejected because external annotations never bind
 * one.
 */
internal fun validateExternalAnnotationClipsAgainstSnapshot(
    clips: List<PracticeClipEntity>,
    target: ExternalAnnotationTarget,
    snapshotLines: List<LyricLineEntity>,
): String? {
    if (clips.isEmpty()) return null
    if (target.trackId <= 0L) return "歌曲归属无效，预览已失效。"
    if (target.versionUuid.isBlank()) return "目标歌词版本缺失，预览已失效。"
    val snapshotById = snapshotLines.associateBy { it.lyricLineId }
    val seenIds = HashSet<String>()
    clips.forEach { clip ->
        if (clip.externalUuid.isBlank() || !seenIds.add(clip.externalUuid)) {
            return "片段身份缺失或重复，预览已失效。"
        }
        if (clip.trackId != target.trackId) return "片段歌曲归属不符，预览已失效。"
        if (clip.source != PRACTICE_CLIP_SOURCE_EXTERNAL) {
            return "片段来源不是外部标注，预览已失效。"
        }
        if (clip.occurrenceId != null) {
            return "外部标注片段不应绑定字典词条，预览已失效。"
        }
        if (clip.sourceVersionUuid != target.versionUuid) {
            return "片段的来源版本与预览目标不一致，预览已失效。"
        }
        val lineId = clip.lyricLineId ?: return "片段未附着到目标版本的原句，预览已失效。"
        val line = snapshotById[lineId] ?: return "片段引用的原句不存在于目标版本，预览已失效。"
        if (line.trackId != target.trackId || line.versionUuid != target.versionUuid) {
            return "片段引用的原句不属于目标版本，预览已失效。"
        }
        if (clip.lineKey != line.lineKey || clip.lineOrder != line.lineOrder ||
            clip.contextText != line.normalizedText
        ) {
            return "片段原句快照与目标版本不一致，预览已失效。"
        }
        val text = clip.selectedText
        if (text.isNullOrBlank()) return "片段节选文本缺失，预览已失效。"
        val start = clip.utf16Start
        val end = clip.utf16End
        if ((start == null) != (end == null)) return "片段文本范围不完整，预览已失效。"
        if (start != null && end != null) {
            if (start < 0 || end > line.normalizedText.length || start >= end) {
                return "片段文本范围超出原句，预览已失效。"
            }
            if (line.normalizedText.substring(start, end) != text) {
                return "片段文本范围与原句不匹配，预览已失效。"
            }
        }
        if (clip.startMs < 0L || clip.endMs <= clip.startMs) {
            return "片段绝对时间范围无效，预览已失效。"
        }
        if (clip.endMs - clip.startMs < EXTERNAL_ANNOTATION_MIN_RANGE_MS) {
            return "片段绝对时间范围过短，预览已失效。"
        }
        target.durationMs?.takeIf { it > 0L }?.let { duration ->
            if (clip.endMs > duration) return "片段结束时间超出当前录音时长，预览已失效。"
        }
    }
    return null
}

/**
 * Ticket 14: revalidates the captured target against live storage state.
 * [activeVersionUuid] is null unless the target version is still the Song's
 * active version; [liveRecordingRevision] is read from the Song's primary
 * media source (null when no source exists). Any difference means the preview
 * is stale and nothing may be written.
 */
internal fun verifyExternalAnnotationTarget(
    target: ExternalAnnotationTarget,
    snapshotLines: List<LyricLineEntity>,
    liveLines: List<LyricLineEntity>,
    activeVersionUuid: String?,
    liveRecordingRevision: Int?,
): String? {
    if (target.trackId <= 0L) return "歌曲归属无效，预览已失效。"
    if (target.versionUuid.isBlank()) return "目标歌词版本缺失，预览已失效。"
    if (activeVersionUuid != target.versionUuid) return "歌词版本已切换，预览已失效。"
    if (liveRecordingRevision != target.recordingRevision) return "录音已更换，预览已失效。"
    if (snapshotLines.isEmpty()) return "预览原句快照为空，预览已失效。"
    if (snapshotLines.any {
            it.trackId != target.trackId || it.versionUuid != target.versionUuid ||
                it.lyricLineId <= 0L
        }
    ) {
        return "预览原句不属于目标版本，预览已失效。"
    }
    if (snapshotLines.map { it.lyricLineId }.distinct().size != snapshotLines.size) {
        return "预览原句快照重复，预览已失效。"
    }
    if (liveLines.size != snapshotLines.size) return "原句已被替换或删除，预览已失效。"
    val liveById = liveLines.associateBy { it.lyricLineId }
    snapshotLines.forEach { snapshot ->
        val live = liveById[snapshot.lyricLineId] ?: return "原句已被替换或删除，预览已失效。"
        if (live.trackId != target.trackId || live.versionUuid != target.versionUuid ||
            live.lineKey != snapshot.lineKey || live.lineOrder != snapshot.lineOrder ||
            live.normalizedText != snapshot.normalizedText
        ) {
            return "原句已变更，预览已失效。"
        }
    }
    return null
}

/**
 * Ticket 14 / P13: identity of a resolved passage. The UTF-16 span wins whenever it
 * is available; the exact excerpt is the fallback for line-level rows and for
 * older/manual clips that carry no span. Two occurrences of "go" in one line
 * therefore stay distinct, while a text-only clip still compares by its text.
 */
private data class PassageIdentity(
    val trackId: Long,
    val lyricLineId: Long?,
    val utf16Start: Int?,
    val utf16End: Int?,
    val text: String,
) {
    val hasSpan: Boolean get() = utf16Start != null && utf16End != null
}

private data class PassageInterval(
    val passage: PassageIdentity,
    val startMs: Long,
    val endMs: Long,
)

/** Both spans present: they must match; otherwise the exact excerpt decides. */
private fun samePassage(a: PassageIdentity, b: PassageIdentity): Boolean {
    if (a.trackId != b.trackId || a.lyricLineId != b.lyricLineId) return false
    return if (a.hasSpan && b.hasSpan) {
        a.utf16Start == b.utf16Start && a.utf16End == b.utf16End
    } else {
        a.text == b.text
    }
}

private fun sameInterval(a: PassageInterval, b: PassageInterval): Boolean =
    a.startMs == b.startMs && a.endMs == b.endMs && samePassage(a.passage, b.passage)

private fun PracticeClipEntity.passageInterval(): PassageInterval = PassageInterval(
    PassageIdentity(trackId, lyricLineId, utf16Start, utf16End, selectedText.orEmpty()),
    startMs,
    endMs,
)

/**
 * Ticket 38: rows that share a song, lyric line and excerpt and carry more
 * than one occurrence get a stable default, so "go go home" adds both words
 * without any learner input. Earlier audio maps to earlier occurrences, with
 * the file index as a tiebreak, which keeps the result identical in either row
 * order. A lone ambiguous row is left unresolved: the app must never silently
 * bind the first occurrence. Explicit [matchChoices] always win, and are
 * re-evaluated on every call so a changed match recomputes every verdict.
 */
private fun defaultMatchChoices(
    rows: List<ExternalAnnotationRow>,
    explicit: Map<Int, ExternalMatchChoice>,
): Map<Int, ExternalMatchChoice> {
    val result = explicit.toMutableMap()
    rows.groupBy { row -> row.line to row.text }.values.forEach { group ->
        val ambiguous = group.filter { it.matches.size > 1 }
            .sortedWith(compareBy<ExternalAnnotationRow> { it.startMs ?: Long.MAX_VALUE }
                .thenBy { it.index })
        if (ambiguous.size < 2) return@forEach
        ambiguous.forEachIndexed { ordinal, row ->
            if (row.index !in result) {
                result[row.index] = ExternalMatchChoice.Occurrence(
                    ordinal.coerceAtMost(row.matches.lastIndex),
                )
            }
        }
    }
    return result
}

/**
 * Builds the single confirmed write plan. Song scope, one-based lyric line,
 * resolved UTF-16 span (or exact excerpt fallback) and the absolute interval
 * form the exact key: collapse those, treat a different timing for the same
 * passage as an alternative and leave it out until the learner explicitly
 * includes it. Preview and confirmation both call this same pure function, so
 * their counts and clips cannot diverge after a match change.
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
    val saved = existingClips.map { it.passageInterval() }
    val effectiveChoices = defaultMatchChoices(rows, matchChoices)
    val accepted = mutableListOf<PassageInterval>()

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
                        else -> (effectiveChoices[row.index] as? ExternalMatchChoice.Occurrence)
                            ?.matchIndex?.takeIf { it in row.matches.indices }
                    }
                    val match = matchIndex?.let { row.matches[it] }
                    val interval = PassageInterval(
                        PassageIdentity(trackId, line.lyricLineId,
                            match?.utf16Start, match?.utf16End, text),
                        start, end,
                    )
                    when {
                        accepted.any { sameInterval(it, interval) } -> ExternalRowDecision(
                            row, ExternalRowOutcome.DUPLICATE_FILE, "与文件中已包含行完全重复；未重复写入。",
                        )
                        saved.any { sameInterval(it, interval) } -> ExternalRowDecision(
                            row, ExternalRowOutcome.DUPLICATE_SAVED, "与已保存片段完全重复；未重复写入。",
                        )
                        accepted.any { samePassage(it.passage, interval.passage) } ||
                            saved.any { samePassage(it.passage, interval.passage) } -> {
                            if (row.index in includedAlternatives) {
                                val clip = buildClip(line, row, text, match, start, end,
                                    createdAt + row.index)
                                accepted += interval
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
                            accepted += interval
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
 * Ticket 14 / spec §6: only an attached external annotation clip that matches
 * the active version, the live line (same live line id, Song owner, line key,
 * order and original text) and its exact selected UTF-16 range may augment
 * word timing. Clips from an older, inactive or deleted version and detached
 * clips never supply timing to another version by line key or ordinal — they
 * still play by their saved absolute range. A live line without a dictionary
 * occurrence (occurrenceId == null) remains valid as long as its text and
 * range match exactly.
 *
 * [activeVersionUuid] is required and must be non-blank: an absent or blank
 * active version never supplies timing. A line without a non-blank [lineKey]
 * also never supplies timing (the key is compared, never skipped).
 */
internal fun annotationClipSuppliesWordTiming(
    clip: PracticeClipEntity,
    line: LyricLineEntity,
    activeVersionUuid: String?,
): Boolean {
    if (activeVersionUuid.isNullOrBlank()) return false
    if (clip.source != PRACTICE_CLIP_SOURCE_EXTERNAL) return false
    if (line.trackId <= 0L || clip.trackId != line.trackId) return false
    val lineId = clip.lyricLineId ?: return false
    if (lineId != line.lyricLineId) return false
    val version = line.versionUuid
    if (version.isBlank()) return false
    if (version != activeVersionUuid) return false
    if (clip.sourceVersionUuid != version) return false
    if (line.lineKey.isBlank() || clip.lineKey != line.lineKey) return false
    if (clip.lineOrder != line.lineOrder) return false
    val start = clip.utf16Start ?: return false
    val end = clip.utf16End ?: return false
    val text = clip.selectedText ?: return false
    if (text.isBlank()) return false
    if (start < 0 || end > line.normalizedText.length || start >= end) return false
    return line.normalizedText.substring(start, end) == text
}

/**
 * Ticket 16 / Ticket 14: imported clips with a resolved occurrence feed the
 * Words layout without rewriting the lyric line. Only clips attached to the
 * line's own active version and exact range are included; unresolved
 * line-level clips, older/detached clips and manually saved passages are
 * deliberately excluded, so no word gets a false timing. Different timings
 * for the same text survive as selectable candidates.
 */
internal fun annotationClipWordTimingSource(
    clips: List<PracticeClipEntity>,
    base: PracticeWordTimingSource,
    activeVersionUuid: String?,
): PracticeWordTimingSource = PracticeWordTimingSource { line ->
    base.timingsFor(line) + clips.filter { clip ->
        annotationClipSuppliesWordTiming(clip, line, activeVersionUuid)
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
    sourceVersionUuid = line.versionUuid.takeIf(String::isNotBlank),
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
