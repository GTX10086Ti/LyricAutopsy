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

/**
 * Ticket 14a: how the effective occurrence for a previewed row was decided.
 * Preview renders this value and confirmation writes the same plan, so the
 * learner always sees exactly which occurrence (if any) will receive timing.
 */
enum class ExternalMatchBinding {
    /** Excerpt occurs once in its line; its only occurrence is bound. */
    UNIQUE,
    /** Repeated excerpt bound from valid rows in audio order (same as writes). */
    AUTOMATIC,
    /** Repeated excerpt bound to the learner's explicit occurrence choice. */
    EXPLICIT,
    /** Learner explicitly chose to keep the row as a line-level clip. */
    EXPLICIT_LINE_LEVEL,
    /** Repeated excerpt with no automatic binding yet: never first-match. */
    UNRESOLVED,
    /** Omitted or rejected row: contributes no occurrence binding. */
    NOT_BOUND,
}

data class ExternalRowDecision(
    val row: ExternalAnnotationRow,
    val outcome: ExternalRowOutcome,
    val note: String,
    val clip: PracticeClipEntity? = null,
    /** Effective occurrence index used for the passage, or null for line-level. */
    val effectiveMatchIndex: Int? = null,
    val matchBinding: ExternalMatchBinding = ExternalMatchBinding.NOT_BOUND,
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
 * Ticket 14a: the single validity predicate for taking part in automatic
 * occurrence binding. Rows that fail it are rejected (or skipped if the
 * learner omitted them) and never take an ordinal. A valid row that the
 * learner skipped still takes part: a skip is not an invalid row, so adding
 * or removing a skip must not shift other valid rows' automatic ordinals.
 *
 * The plan loop reuses this same predicate, so the eligible set used by
 * [automaticMatchChoices] and the accepted/rejected decision can never drift.
 */
private fun ExternalAnnotationRow.isEligibleForAutoBinding(
    lines: List<LyricLineEntity>,
): Boolean {
    val lineNumber = line
    return canBeApplied &&
        !text.isNullOrBlank() &&
        startMs != null && endMs != null &&
        lineNumber != null && lines.getOrNull(lineNumber - 1) != null
}

/**
 * Ticket 38 / Ticket 14a: rows that share a song, lyric line and excerpt and
 * carry more than one occurrence get a stable default, so "go go home" adds
 * both words without any learner input. Earlier audio maps to earlier
 * occurrences, with the file index as a tiebreak, which keeps the result
 * identical in either row order.
 *
 * Ticket 14a: only eligible rows (see [isEligibleForAutoBinding]) take part;
 * rejected rows (invalid duration, missing line/excerpt, ...) never take an
 * ordinal or shift a valid row's binding. A lone valid ambiguous row receives
 * no automatic choice: the app must never silently bind the first occurrence.
 * Explicit [explicit] choices always win and are not assigned an automatic
 * ordinal at all.
 */
private fun automaticMatchChoices(
    eligibleRows: List<ExternalAnnotationRow>,
    explicit: Map<Int, ExternalMatchChoice>,
): Map<Int, ExternalMatchChoice> {
    val result = LinkedHashMap<Int, ExternalMatchChoice>()
    eligibleRows.filter { it.matches.size > 1 }
        .groupBy { row -> row.line to row.text }
        .values.forEach { group ->
            if (group.size < 2) return@forEach
            val ordered = group.sortedWith(
                compareBy<ExternalAnnotationRow> { it.startMs ?: Long.MAX_VALUE }
                    .thenBy { it.index },
            )
            ordered.filterNot { it.index in explicit }
                .forEachIndexed { ordinal, row ->
                    result[row.index] = ExternalMatchChoice.Occurrence(
                        ordinal.coerceAtMost(row.matches.lastIndex),
                    )
                }
        }
    return result
}

/**
 * Ticket 14a: one row's effective occurrence and how it was chosen.
 *
 * Explicit choices always take precedence, even when the excerpt has a single
 * occurrence: an explicit [ExternalMatchChoice.Occurrence] binds that index,
 * while an out-of-range index resolves to UNRESOLVED and never falls back to
 * the unique/first match or an automatic ordinal. An explicit
 * [ExternalMatchChoice.LineLevel] always yields EXPLICIT_LINE_LEVEL. Only when
 * no explicit choice exists does a single occurrence bind, followed by an
 * automatic occurrence and finally UNRESOLVED.
 */
private fun resolveMatchBinding(
    row: ExternalAnnotationRow,
    explicit: ExternalMatchChoice?,
    automatic: ExternalMatchChoice?,
): Pair<Int?, ExternalMatchBinding> {
    if (explicit is ExternalMatchChoice.Occurrence) {
        val index = explicit.matchIndex.takeIf { it in row.matches.indices }
            ?: return null to ExternalMatchBinding.UNRESOLVED
        return index to ExternalMatchBinding.EXPLICIT
    }
    if (explicit == ExternalMatchChoice.LineLevel) {
        return null to ExternalMatchBinding.EXPLICIT_LINE_LEVEL
    }
    if (row.matches.size == 1) return 0 to ExternalMatchBinding.UNIQUE
    if (automatic is ExternalMatchChoice.Occurrence) {
        val index = automatic.matchIndex.takeIf { it in row.matches.indices }
            ?: return null to ExternalMatchBinding.UNRESOLVED
        return index to ExternalMatchBinding.AUTOMATIC
    }
    return null to ExternalMatchBinding.UNRESOLVED
}

/**
 * Ticket 14a: the concrete occurrence a previewed row actually binds, or null
 * when it binds none (line-level, unresolved, omitted or rejected). The
 * preview's selected chip and its effective-occurrence label both read this
 * helper, so they always agree with [planExternalAnnotationApply].
 */
internal fun ExternalRowDecision.boundMatchIndex(): Int? {
    if (matchBinding != ExternalMatchBinding.AUTOMATIC &&
        matchBinding != ExternalMatchBinding.EXPLICIT &&
        matchBinding != ExternalMatchBinding.UNIQUE
    ) {
        return null
    }
    return effectiveMatchIndex?.takeIf { it in row.matches.indices }
}

/**
 * Ticket 14a: learner-facing text for a repeated row. The wording depends on
 * both [ExternalRowDecision.outcome] and [ExternalRowDecision.matchBinding]:
 * only an ADD row that binds an occurrence promises a write; alternatives,
 * duplicates, skipped and rejected rows explicitly say that nothing is
 * written (yet). Preview renders this single source; it never rebuilds labels.
 */
internal fun ExternalRowDecision.effectiveOccurrenceLabel(): String {
    val boundIndex = boundMatchIndex()
    val boundPhrase = when {
        boundIndex != null -> when (matchBinding) {
            ExternalMatchBinding.AUTOMATIC ->
                "自动：${row.matches[boundIndex].label}（按音频先后分配；可改选）"
            ExternalMatchBinding.EXPLICIT -> "已选择：${row.matches[boundIndex].label}"
            else -> "将使用：${row.matches[boundIndex].label}"
        }
        matchBinding == ExternalMatchBinding.EXPLICIT_LINE_LEVEL ->
            "整句：不绑定具体出现"
        else -> "未绑定：保留整句片段，不绑定任何出现"
    }
    return when (outcome) {
        ExternalRowOutcome.ADD ->
            if (boundIndex != null && matchBinding == ExternalMatchBinding.EXPLICIT) {
                "$boundPhrase（将写入此出现）"
            } else {
                boundPhrase
            }
        ExternalRowOutcome.ALTERNATIVE -> when {
            boundIndex != null -> "$boundPhrase（备选时间，显式加入前不写入）"
            matchBinding == ExternalMatchBinding.EXPLICIT_LINE_LEVEL ->
                "整句备选：不绑定具体出现（显式加入前不写入）"
            else -> "整句备选：保留整句片段，不绑定任何出现（显式加入前不写入）"
        }
        ExternalRowOutcome.DUPLICATE_FILE, ExternalRowOutcome.DUPLICATE_SAVED ->
            "$boundPhrase（重复：不会再次写入）"
        ExternalRowOutcome.OMITTED -> "已跳过：不会写入"
        ExternalRowOutcome.REJECTED -> "无效行：不会写入"
    }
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
    // Ticket 14a: automatic occurrence choices come from eligible rows only
    // (same predicate the decision loop uses). A rejected row never takes an
    // ordinal and never changes another valid row's binding; an omitted valid
    // row still keeps its place (skip is not invalid).
    val eligibleRows = rows.filter { it.isEligibleForAutoBinding(lines) }
    val automaticChoices = automaticMatchChoices(eligibleRows, matchChoices)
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
            !row.isEligibleForAutoBinding(lines) -> ExternalRowDecision(
                row, ExternalRowOutcome.REJECTED, "行或时间不可用；未写入。",
            )
            else -> {
                // The eligibility predicate above guarantees every field here.
                val line = requireNotNull(lines.getOrNull(requireNotNull(row.line) - 1))
                val text = requireNotNull(row.text)
                val start = requireNotNull(row.startMs)
                val end = requireNotNull(row.endMs)
                val (matchIndex, matchBinding) = resolveMatchBinding(
                    row = row,
                    explicit = matchChoices[row.index],
                    automatic = automaticChoices[row.index],
                )
                val match = matchIndex?.let { row.matches[it] }
                val interval = PassageInterval(
                    PassageIdentity(trackId, line.lyricLineId,
                        match?.utf16Start, match?.utf16End, text),
                    start, end,
                )
                when {
                    accepted.any { sameInterval(it, interval) } -> ExternalRowDecision(
                        row, ExternalRowOutcome.DUPLICATE_FILE, "与文件中已包含行完全重复；未重复写入。",
                        effectiveMatchIndex = matchIndex,
                        matchBinding = matchBinding,
                    )
                    saved.any { sameInterval(it, interval) } -> ExternalRowDecision(
                        row, ExternalRowOutcome.DUPLICATE_SAVED, "与已保存片段完全重复；未重复写入。",
                        effectiveMatchIndex = matchIndex,
                        matchBinding = matchBinding,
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
                                effectiveMatchIndex = matchIndex,
                                matchBinding = matchBinding,
                            )
                        } else {
                            ExternalRowDecision(
                                row, ExternalRowOutcome.ALTERNATIVE,
                                "同一段落的不同时间；可试听，需显式加入才会写入。",
                                effectiveMatchIndex = matchIndex,
                                matchBinding = matchBinding,
                            )
                        }
                    }
                    else -> {
                        val clip = buildClip(line, row, text, match, start, end,
                            createdAt + row.index)
                        accepted += interval
                        clips += clip
                        ExternalRowDecision(
                            row, ExternalRowOutcome.ADD, "将写入练习片段。", clip,
                            effectiveMatchIndex = matchIndex,
                            matchBinding = matchBinding,
                        )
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
