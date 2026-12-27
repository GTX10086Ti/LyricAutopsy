package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage
import com.lyricautopsy.app.usercontent.ImportedLexemeFields

/** What a refreshed recognition pass would do to one existing occurrence. */
enum class ReextractionChangeKind(val label: String) {
    ADDITION("新增位置"),
    REPLACEMENT("替换位置"),
    REMOVAL("移除位置"),
    UNRESOLVED_OVERLAP("未解决重叠"),
}

/** Where a proposed head (and its reading) came from. */
enum class RecognitionSource(val label: String) {
    BUILT_IN("内置词典"),
    IMPORTED("导入词典"),
    /** Ticket 04: a learner-created headword available to future recognition. */
    LEARNER_CREATED("自建词条"),
}

/**
 * One occurrence span before or after re-extraction. Offsets are half-open
 * UTF-16 indices into the original line text, the same offsets Occurrences use.
 * [source] is set for proposed spans; [occurrenceId]/[lexemeId] identify an
 * existing occurrence on the "before" side.
 */
data class ReextractionSpan(
    val surface: String,
    val utf16Start: Int,
    val utf16End: Int,
    val normalizedForm: String,
    val reading: String? = null,
    val ipa: String? = null,
    val meaning: String? = null,
    val source: RecognitionSource? = null,
    val occurrenceId: Long? = null,
    val lexemeId: Long? = null,
) {
    val rangeLabel: String get() = "$utf16Start–$utf16End"
}

/** A saved practice clip that would lose its live Occurrence link. */
data class ReextractionAffectedClip(
    val clipId: Long,
    val externalUuid: String,
    val name: String,
    val occurrenceId: Long,
    val lineKey: String,
    val contextText: String,
    val selectedText: String?,
    val startMs: Long,
    val endMs: Long,
)

/** One line-level comparison entry in the read-only preview. */
data class ReextractionChange(
    val kind: ReextractionChangeKind,
    val lineId: Long,
    val lineKey: String,
    val lineOrder: Int,
    val originalText: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val language: String? = null,
    val before: ReextractionSpan? = null,
    val proposed: ReextractionSpan? = null,
    val affectedClips: List<ReextractionAffectedClip> = emptyList(),
    val note: String? = null,
)

/** Why a line's language could not be inspected by the refreshed pass. */
enum class ReextractionUnavailableReason {
    LANGUAGE_UNCONFIRMED,
    UNSUPPORTED_LANGUAGE,
    PACK_NOT_INSTALLED,
    DICTIONARY_REMOVED,
}

/** One unavailable language group; affected lines stay exactly as stored. */
data class ReextractionUnavailableLanguage(
    val languageTag: String?,
    val displayName: String,
    val reason: ReextractionUnavailableReason,
    val lineCount: Int,
) {
    val explanation: String
        get() = when (reason) {
            ReextractionUnavailableReason.LANGUAGE_UNCONFIRMED ->
                "有 $lineCount 句尚未确认原句语言，相关行保持原样；确认语言后再预览。"
            ReextractionUnavailableReason.UNSUPPORTED_LANGUAGE ->
                "$displayName（${languageTag.orEmpty()}）暂不支持词条提取（当前内置英语、日语核心包），" +
                    "$lineCount 句保持原样。"
            ReextractionUnavailableReason.PACK_NOT_INSTALLED ->
                "${displayName}语言包未安装，${lineCount} 句保持原样。" +
                    "请确认语言包已安装，或重新打开应用以初始化内置核心包后重试。"
            ReextractionUnavailableReason.DICTIONARY_REMOVED ->
                "${displayName}词典已移除，保留已有歌词位置，${lineCount} 句保持原样。" +
                    "导入词典后再检查。"
        }
}

/**
 * Comparison result for exactly one active Lyric version of one Song.
 *
 * Ticket 19 read-only callers only need the changes; Ticket 20 also carries the
 * snapshot the preview was computed from ([lines], [clips], [dictionaryRevisions]
 * and [processedLanguages]) so confirmation can revalidate the exact inputs
 * before writing anything.
 */
data class ReextractionPreview(
    val trackId: Long,
    val songTitle: String,
    val versionUuid: String,
    val versionName: String,
    val changes: List<ReextractionChange>,
    val unavailableLanguages: List<ReextractionUnavailableLanguage> = emptyList(),
    val dictionaryRevisions: Map<String, Long> = emptyMap(),
    val processedLanguages: Set<String> = emptySet(),
    val lines: List<ReextractionLineSnapshot> = emptyList(),
    val clips: List<ReextractionClipSnapshot> = emptyList(),
) {
    val additions: List<ReextractionChange>
        get() = changes.filter { it.kind == ReextractionChangeKind.ADDITION }
    val replacements: List<ReextractionChange>
        get() = changes.filter { it.kind == ReextractionChangeKind.REPLACEMENT }
    val removals: List<ReextractionChange>
        get() = changes.filter { it.kind == ReextractionChangeKind.REMOVAL }
    val unresolved: List<ReextractionChange>
        get() = changes.filter { it.kind == ReextractionChangeKind.UNRESOLVED_OVERLAP }
    val affectedClips: List<ReextractionAffectedClip>
        get() = changes
            .filter { it.kind == ReextractionChangeKind.REPLACEMENT || it.kind == ReextractionChangeKind.REMOVAL }
            .flatMap { it.affectedClips }
            .distinctBy { it.clipId }
    val pendingChangeCount: Int
        get() = additions.size + replacements.size + removals.size
    val hasApplicableChanges: Boolean get() = pendingChangeCount > 0
}

/** One or more reviewed Songs confirmed together as a single change (Ticket 20). */
data class ReextractionBatchPreview(
    val songs: List<ReextractionPreview>,
) {
    val songCount: Int get() = songs.size
    val additions: Int get() = songs.sumOf { it.additions.size }
    val replacements: Int get() = songs.sumOf { it.replacements.size }
    val removals: Int get() = songs.sumOf { it.removals.size }
    val unresolved: Int get() = songs.sumOf { it.unresolved.size }
    val totalChanges: Int get() = songs.sumOf { it.pendingChangeCount }
    val affectedClips: List<ReextractionAffectedClip>
        get() = songs.flatMap { it.affectedClips }.distinctBy { it.clipId }
    val hasApplicableChanges: Boolean get() = totalChanges > 0
}

/** One Song row offered by management for multi-Song re-extraction. */
data class ReextractionSongTarget(
    val trackId: Long,
    val songTitle: String,
    val activeVersionUuid: String?,
    val activeVersionName: String,
    val languageTag: String?,
)

/** One Song's confirmed result inside a batch apply summary. */
data class ReextractionAppliedSong(
    val trackId: Long,
    val songTitle: String,
    val versionUuid: String,
    val changes: Int,
    val affectedClips: Int,
)

/** Existing stored occurrence on the active version, joined with its Lexeme. */
data class ReextractionOccurrenceSnapshot(
    val occurrenceId: Long,
    val lexemeId: Long,
    val language: String,
    val surface: String,
    val utf16Start: Int,
    val utf16End: Int,
    val normalizedForm: String,
    val reading: String? = null,
    val ipa: String? = null,
    val meaning: String? = null,
    /** Nonzero only for pre-existing same-range collision rows kept by the v15 upgrade. */
    val legacySpanSlot: Long = 0L,
    /** Ticket 04: manually chosen links stay untouched until explicitly confirmed. */
    val manuallyAssigned: Boolean = false,
)

/** One active-version line and the occurrences currently stored on it. */
data class ReextractionLineSnapshot(
    val lyricLineId: Long,
    val lineKey: String,
    val lineOrder: Int,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val language: String?,
    val text: String,
    val occurrences: List<ReextractionOccurrenceSnapshot> = emptyList(),
)

/** Saved clip snapshot used only to report affected links. */
data class ReextractionClipSnapshot(
    val clipId: Long,
    val externalUuid: String,
    val name: String,
    val occurrenceId: Long?,
    val lineKey: String,
    val contextText: String,
    val selectedText: String?,
    val startMs: Long,
    val endMs: Long,
)

/**
 * Everything the pure planner reads. It contains no DAO: callers snapshot one
 * active version first, so planning can never write or read a moving target.
 */
data class ReextractionPreviewInput(
    val trackId: Long,
    val songTitle: String,
    val versionUuid: String,
    val versionName: String,
    val lines: List<ReextractionLineSnapshot>,
    /** Only installed compiled packs; absent supported languages are unavailable. */
    val readyPacks: Map<String, LanguagePack>,
    /** Imported dictionary headwords per language tag; memberships never appear. */
    val importedHeadwords: Map<String, List<String>> = emptyMap(),
    /**
     * Ticket 04: learner-created headwords per language tag. They join the
     * recognition candidates so a re-extraction preview can find them while
     * keeping manual links and existing positions untouched.
     */
    val learnerCreatedHeadwords: Map<String, List<String>> = emptyMap(),
    /**
     * Languages whose imported dictionary was previously present (revision > 0)
     * and is now empty because the learner removed it. Their existing positions
     * stay untouched until a dictionary is imported again.
     */
    val removedDictionaryLanguages: Set<String> = emptySet(),
    val clips: List<ReextractionClipSnapshot> = emptyList(),
    /** Ticket 20: relevant dictionary revisions captured with the snapshot. */
    val dictionaryRevisions: Map<String, Long> = emptyMap(),
)

/** Lookup of imported dictionary fields for a proposed head; read-only. */
fun interface ReextractionImportedFieldsReader {
    suspend fun fields(language: String, normalizedForm: String): ImportedLexemeFields?
}

/**
 * Ticket 19 pure comparison planner. It re-runs recognition on the snapshot's
 * original lines, then classifies the difference against stored occurrences:
 * additions, replacements, removals and unresolved overlaps. It never touches
 * storage, so cancellation, restart and version switches cannot revise saved
 * Occurrences, clip links, learner content or schedules.
 */
object ReextractionPreviewPlanner {
    suspend fun plan(
        input: ReextractionPreviewInput,
        importedFields: ReextractionImportedFieldsReader =
            ReextractionImportedFieldsReader { _, _ -> null },
    ): ReextractionPreview {
        val changes = mutableListOf<ReextractionChange>()
        val unavailableCounts = LinkedHashMap<Triple<String?, String, ReextractionUnavailableReason>, Int>()
        val fieldCache = HashMap<Pair<String, String>, ImportedLexemeFields?>()

        fun countUnavailable(
            tag: String?,
            displayName: String,
            reason: ReextractionUnavailableReason,
        ) {
            val key = Triple(tag, displayName, reason)
            unavailableCounts[key] = (unavailableCounts[key] ?: 0) + 1
        }

        for (line in input.lines.sortedWith(compareBy({ it.lineOrder }, { it.lyricLineId }))) {
            val rawTag = line.language?.trim()?.takeIf { it.isNotEmpty() }
            val supported = SupportedLanguage.fromTag(rawTag)
            val pack = rawTag?.let { input.readyPacks[it] } ?: supported?.let { input.readyPacks[it.tag] }
            if (rawTag == null) {
                countUnavailable(
                    null,
                    "未确认语言",
                    ReextractionUnavailableReason.LANGUAGE_UNCONFIRMED,
                )
                continue
            }
            if (supported == null) {
                countUnavailable(
                    rawTag,
                    rawTag,
                    ReextractionUnavailableReason.UNSUPPORTED_LANGUAGE,
                )
                continue
            }
            if (pack == null) {
                countUnavailable(
                    supported.tag,
                    supported.displayName,
                    ReextractionUnavailableReason.PACK_NOT_INSTALLED,
                )
                continue
            }
            val languageTag = supported.tag
            if (languageTag in input.removedDictionaryLanguages) {
                countUnavailable(
                    languageTag,
                    supported.displayName,
                    ReextractionUnavailableReason.DICTIONARY_REMOVED,
                )
                continue
            }
            val learnerHeads = input.learnerCreatedHeadwords[languageTag].orEmpty()
            val importedHeads = input.importedHeadwords[languageTag].orEmpty()
            val heads = (importedHeads + learnerHeads).distinct()
            val extracted = LexemeExtractor.extract(pack, line.text, importedHeads, learnerHeads)
            val builtInForms = if (heads.isEmpty()) {
                extracted.lexemes.map { it.normalizedForm }.toSet()
            } else {
                LexemeExtractor.extract(pack, line.text).lexemes.map { it.normalizedForm }.toSet()
            }

            val proposed = mutableListOf<ReextractionSpan>()
            for (lexeme in extracted.lexemes) {
                val cacheKey = languageTag to lexeme.normalizedForm
                val imported = if (fieldCache.containsKey(cacheKey)) {
                    fieldCache[cacheKey]
                } else {
                    importedFields.fields(languageTag, lexeme.normalizedForm)
                        .also { fieldCache[cacheKey] = it }
                }
                val source = when {
                    lexeme.normalizedForm in builtInForms -> RecognitionSource.BUILT_IN
                    lexeme.normalizedForm in learnerHeads -> RecognitionSource.LEARNER_CREATED
                    else -> RecognitionSource.IMPORTED
                }
                for (occurrence in lexeme.occurrences) {
                    proposed += ReextractionSpan(
                        surface = occurrence.surface,
                        utf16Start = occurrence.utf16Start,
                        utf16End = occurrence.utf16End,
                        normalizedForm = lexeme.normalizedForm,
                        reading = lexeme.reading ?: imported?.reading,
                        ipa = lexeme.ipa ?: imported?.ipa,
                        meaning = lexeme.meaning ?: imported?.meaning,
                        source = source,
                    )
                }
            }
            proposed.sortWith(
                compareBy({ it.utf16Start }, { it.utf16End }, { it.normalizedForm }),
            )

            val lineChanges = diffLine(
                line = line,
                languageTag = languageTag,
                proposed = proposed,
                unresolvedMatches = extracted.unresolved,
                clips = input.clips,
            )
            changes += lineChanges
        }

        val unavailable = unavailableCounts.map { (key, count) ->
            val (tag, displayName, reason) = key
            ReextractionUnavailableLanguage(
                languageTag = tag,
                displayName = displayName,
                reason = reason,
                lineCount = count,
            )
        }.sortedWith(compareBy({ it.reason.ordinal }, { it.languageTag.orEmpty() }))

        val processedLanguages = input.readyPacks.keys
            .filter { it !in input.removedDictionaryLanguages }
            .toSet()
        return ReextractionPreview(
            trackId = input.trackId,
            songTitle = input.songTitle,
            versionUuid = input.versionUuid,
            versionName = input.versionName,
            changes = changes,
            unavailableLanguages = unavailable,
            dictionaryRevisions = input.dictionaryRevisions,
            processedLanguages = processedLanguages,
            lines = input.lines,
            clips = input.clips,
        )
    }

    private fun diffLine(
        line: ReextractionLineSnapshot,
        languageTag: String,
        proposed: List<ReextractionSpan>,
        unresolvedMatches: List<UnresolvedMatch>,
        clips: List<ReextractionClipSnapshot>,
    ): List<ReextractionChange> {
        val changes = mutableListOf<ReextractionChange>()
        val clipByOccurrence = clips
            .filter { it.occurrenceId != null }
            .groupBy { it.occurrenceId }

        // Legacy same-range collisions (and any duplicate span group) stay
        // untouched: they are reported as unresolved overlaps and never
        // reassigned or inserted over by a later pass.
        val collisionGroups = line.occurrences
            .groupBy { it.utf16Start to it.utf16End }
            .filter { (_, rows) -> rows.size > 1 || rows.any { it.legacySpanSlot != 0L } }
        val collisionRanges = collisionGroups.keys
        val collisionOccurrenceIds = collisionGroups.values.flatten().map { it.occurrenceId }.toSet()

        val currentSpans = mutableListOf<ReextractionSpan>()
        val invalidCurrentIds = mutableSetOf<Long>()
        for (occurrence in line.occurrences) {
            val span = ReextractionSpan(
                surface = occurrence.surface,
                utf16Start = occurrence.utf16Start,
                utf16End = occurrence.utf16End,
                normalizedForm = occurrence.normalizedForm,
                reading = occurrence.reading,
                ipa = occurrence.ipa,
                meaning = occurrence.meaning,
                occurrenceId = occurrence.occurrenceId,
                lexemeId = occurrence.lexemeId,
            )
            val validRange = occurrence.utf16Start >= 0 &&
                occurrence.utf16End > occurrence.utf16Start &&
                occurrence.utf16End <= line.text.length
            val matchesText = validRange &&
                line.text.substring(occurrence.utf16Start, occurrence.utf16End) == occurrence.surface
            val matchesLanguage = occurrence.language == languageTag
            if (!matchesText || !matchesLanguage) {
                invalidCurrentIds += occurrence.occurrenceId
                changes += unresolvedChange(
                    line = line,
                    before = span,
                    proposed = null,
                    note = when {
                        !matchesText -> "原位置文本与现有记录不一致，保持原样。"
                        else -> "原位置语言与当前行不一致，保持原样。"
                    },
                )
            } else if (occurrence.occurrenceId in collisionOccurrenceIds) {
                invalidCurrentIds += occurrence.occurrenceId
            }
            currentSpans += span
        }
        val spanByOccurrenceId = currentSpans.associateBy { it.occurrenceId }
        for ((range, rows) in collisionGroups) {
            val proposedOverlap = proposed.firstOrNull { overlaps(it, range.first, range.second) }
            changes += unresolvedChange(
                line = line,
                before = spanByOccurrenceId[rows.first().occurrenceId],
                proposed = proposedOverlap,
                note = "同一歌词位置存在多条旧记录（旧版重复），保持原样。",
            )
        }

        // Exact identity matches stay untouched and never appear as changes.
        val remainingCurrent = currentSpans
            .filter { it.occurrenceId !in invalidCurrentIds }
            .toMutableList()
        val remainingProposed = proposed
            .filter { candidate ->
                collisionRanges.none { range -> overlaps(candidate, range.first, range.second) }
            }
            .toMutableList()
        val proposedIterator = remainingProposed.iterator()
        while (proposedIterator.hasNext()) {
            val candidate = proposedIterator.next()
            val match = remainingCurrent.firstOrNull { current ->
                current.normalizedForm == candidate.normalizedForm &&
                    current.utf16Start == candidate.utf16Start &&
                    current.utf16End == candidate.utf16End &&
                    current.surface == candidate.surface
            }
            if (match != null) {
                remainingCurrent.remove(match)
                proposedIterator.remove()
            }
        }

        // Ticket 04: a manually assigned occurrence is never replaced or removed
        // by automatic recognition; it is reported and stays untouched.
        val manualIds = line.occurrences
            .filter { it.manuallyAssigned }
            .mapTo(mutableSetOf()) { it.occurrenceId }
        val manualCurrent = remainingCurrent.filter { it.occurrenceId in manualIds }
        for (manual in manualCurrent) {
            remainingCurrent.remove(manual)
            val overlap = remainingProposed.filter {
                overlaps(it, requireNotNull(manual.utf16Start), requireNotNull(manual.utf16End))
            }
            remainingProposed.removeAll(overlap)
            changes += unresolvedChange(
                line = line,
                before = manual,
                proposed = overlap.firstOrNull(),
                note = "该位置是手动关联，重新提取保持原样，需明确确认后才能更改。",
            )
        }

        // Ambiguous/overlapping candidates reported by recognition keep the
        // existing binding (or stay unbound) and are never turned into removals
        // or additions.
        val protectedCurrentIds = mutableSetOf<Long>()
        val protectedProposed = mutableSetOf<ReextractionSpan>()
        val seenUnresolved = mutableSetOf<Triple<Int, Int, UnresolvedMatchReason>>()
        for (match in unresolvedMatches) {
            if (!seenUnresolved.add(Triple(match.utf16Start, match.utf16End, match.reason))) continue
            val overlappingCurrent = remainingCurrent.filter { overlaps(it, match.utf16Start, match.utf16End) }
            overlappingCurrent.forEach { protectedCurrentIds += requireNotNull(it.occurrenceId) }
            val overlappingProposed = remainingProposed.filter { overlaps(it, match.utf16Start, match.utf16End) }
            protectedProposed += overlappingProposed
            val candidates = match.candidates.joinToString("、")
            val note = when (match.reason) {
                UnresolvedMatchReason.AMBIGUOUS_HEADS ->
                    "「${match.surface}」可能对应多个词头（$candidates），无法确定，保持原样。"
                UnresolvedMatchReason.PARTIAL_OVERLAP ->
                    "「${match.surface}」与现有词头部分重叠（$candidates），无法确定，保持原样。"
                UnresolvedMatchReason.EQUAL_RANGE_CONFLICT ->
                    "「${match.surface}」与现有词头范围相同但词头不同（$candidates），保持原样。"
            }
            changes += unresolvedChange(
                line = line,
                before = overlappingCurrent.firstOrNull(),
                proposed = overlappingProposed.firstOrNull(),
                note = note,
            )
        }
        remainingCurrent.removeAll { it.occurrenceId in protectedCurrentIds }
        remainingProposed.removeAll { it in protectedProposed }

        // Pair remaining spans by overlap. A clean one-to-one containment is a
        // replacement (including same start with a changed end); crossing
        // partial or many-to-many overlaps are unresolved and stay unchanged.
        val visitedCurrent = mutableSetOf<Long>()
        val visitedProposed = mutableSetOf<ReextractionSpan>()
        for (current in remainingCurrent) {
            val currentId = requireNotNull(current.occurrenceId)
            if (currentId in visitedCurrent) continue
            val componentCurrent = mutableListOf(current)
            val componentProposed = mutableListOf<ReextractionSpan>()
            val queueCurrent = ArrayDeque<ReextractionSpan>()
            val queueProposed = ArrayDeque<ReextractionSpan>()
            visitedCurrent += currentId
            queueCurrent += current
            while (queueCurrent.isNotEmpty() || queueProposed.isNotEmpty()) {
                while (queueCurrent.isNotEmpty()) {
                    val source = queueCurrent.removeFirst()
                    for (candidate in remainingProposed) {
                        if (candidate in visitedProposed) continue
                        if (!overlaps(source, candidate.utf16Start, candidate.utf16End)) continue
                        visitedProposed += candidate
                        componentProposed += candidate
                        queueProposed += candidate
                    }
                }
                while (queueProposed.isNotEmpty()) {
                    val target = queueProposed.removeFirst()
                    for (candidate in remainingCurrent) {
                        val candidateId = requireNotNull(candidate.occurrenceId)
                        if (candidateId in visitedCurrent) continue
                        if (!overlaps(target, candidate.utf16Start, candidate.utf16End)) continue
                        visitedCurrent += candidateId
                        componentCurrent += candidate
                        queueCurrent += candidate
                    }
                }
            }
            if (componentProposed.isEmpty()) {
                changes += ReextractionChange(
                    kind = ReextractionChangeKind.REMOVAL,
                    lineId = line.lyricLineId,
                    lineKey = line.lineKey,
                    lineOrder = line.lineOrder,
                    originalText = line.text,
                    startTimeMs = line.startTimeMs,
                    endTimeMs = line.endTimeMs,
                    language = languageTag,
                    before = current,
                    proposed = null,
                    affectedClips = affectedClips(currentId, clipByOccurrence),
                )
                continue
            }
            val proposedSpan = componentProposed.first()
            if (componentCurrent.size == 1 && componentProposed.size == 1 && contains(current, proposedSpan)) {
                changes += ReextractionChange(
                    kind = ReextractionChangeKind.REPLACEMENT,
                    lineId = line.lyricLineId,
                    lineKey = line.lineKey,
                    lineOrder = line.lineOrder,
                    originalText = line.text,
                    startTimeMs = line.startTimeMs,
                    endTimeMs = line.endTimeMs,
                    language = languageTag,
                    before = current,
                    proposed = proposedSpan,
                    affectedClips = affectedClips(currentId, clipByOccurrence),
                )
            } else {
                changes += unresolvedChange(
                    line = line,
                    before = current,
                    proposed = proposedSpan,
                    note = "现有位置与建议位置重叠，无法确定替换范围，保持原样。",
                )
            }
        }
        for (candidate in remainingProposed) {
            if (candidate in visitedProposed) continue
            changes += ReextractionChange(
                kind = ReextractionChangeKind.ADDITION,
                lineId = line.lyricLineId,
                lineKey = line.lineKey,
                lineOrder = line.lineOrder,
                originalText = line.text,
                startTimeMs = line.startTimeMs,
                endTimeMs = line.endTimeMs,
                language = languageTag,
                before = null,
                proposed = candidate,
            )
        }
        return changes.sortedWith(
            compareBy(
                { it.before?.utf16Start ?: it.proposed?.utf16Start ?: 0 },
                { it.kind.ordinal },
            ),
        )
    }

    private fun unresolvedChange(
        line: ReextractionLineSnapshot,
        before: ReextractionSpan?,
        proposed: ReextractionSpan?,
        note: String,
    ) = ReextractionChange(
        kind = ReextractionChangeKind.UNRESOLVED_OVERLAP,
        lineId = line.lyricLineId,
        lineKey = line.lineKey,
        lineOrder = line.lineOrder,
        originalText = line.text,
        startTimeMs = line.startTimeMs,
        endTimeMs = line.endTimeMs,
        language = line.language,
        before = before,
        proposed = proposed,
        note = note,
    )

    private fun overlaps(span: ReextractionSpan, start: Int, end: Int): Boolean =
        span.utf16Start < end && span.utf16End > start

    private fun contains(outer: ReextractionSpan, inner: ReextractionSpan): Boolean =
        outer.utf16Start <= inner.utf16Start && inner.utf16End <= outer.utf16End ||
            inner.utf16Start <= outer.utf16Start && outer.utf16End <= inner.utf16End

    private fun affectedClips(
        occurrenceId: Long,
        clipsByOccurrence: Map<Long?, List<ReextractionClipSnapshot>>,
    ): List<ReextractionAffectedClip> =
        clipsByOccurrence[occurrenceId].orEmpty().map { clip ->
            ReextractionAffectedClip(
                clipId = clip.clipId,
                externalUuid = clip.externalUuid,
                name = clip.name,
                occurrenceId = occurrenceId,
                lineKey = clip.lineKey,
                contextText = clip.contextText,
                selectedText = clip.selectedText,
                startMs = clip.startMs,
                endMs = clip.endMs,
            )
        }
}
