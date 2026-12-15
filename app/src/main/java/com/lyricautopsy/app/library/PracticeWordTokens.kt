package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LyricLineEntity
import java.io.Serializable

/** Storyboard VariantC wording, kept in one place for chips and tests. */
internal const val PRACTICE_WORD_HINT_START = "点词选段 · 再点另一词可连选"
internal const val PRACTICE_WORD_HINT_NEXT = "再选一个词，或再次点选结束"
internal const val PRACTICE_WORD_HINT_MANUAL = "未找到时间，请手动设定 A/B"
internal const val PRACTICE_WORD_HINT_ESTIMATE = "时间为估计"

/**
 * Ticket 36: the decision a Words editor makes before it plays or applies a
 * stored word/phrase time. [durationMs] is the duration of the recording this
 * editor is bound to; null means it is still unknown and the existing locally
 * bounded/manual editing stays available.
 *
 * A time outside a known duration is returned unavailable with a learner-facing
 * reason; it is never trimmed into a shorter playable edge such as the 50 ms
 * clamp boundary. Nothing here rewrites the stored time, so restoring the
 * longer recording makes the very same time available again without reimport.
 */
internal data class PracticeWordRangeAvailability(
    val available: Boolean,
    /** null when available, or when an untimed chip keeps its own manual hint. */
    val reason: String?,
)

internal fun checkPracticeWordRangeAgainstDuration(
    startMs: Long?,
    endMs: Long?,
    durationMs: Long?,
): PracticeWordRangeAvailability {
    if (startMs == null || endMs == null) {
        return PracticeWordRangeAvailability(false, null)
    }
    val known = durationMs?.takeIf { it > 0L }
        ?: return PracticeWordRangeAvailability(true, null)
    if (startMs >= 0L && endMs > startMs && endMs <= known) {
        return PracticeWordRangeAvailability(true, null)
    }
    return PracticeWordRangeAvailability(
        available = false,
        reason = "所选时间 ${formatEditorTime(startMs)}–${formatEditorTime(endMs)} " +
            "超出当前录音时长 ${formatEditorTime(known)}，" +
            "原时间已保留；可手动设定 A/B，恢复原录音后即可播放。",
    )
}

/**
 * Ticket 12: an 出现位置 addressed by its UTF-16 range in the original lyric
 * line. Text is used only to check that the source still agrees with the
 * displayed original; the position, not the string, identifies the occurrence,
 * so a repeated "go" keeps its own identity.
 */
data class PracticeWordOccurrence(
    val occurrenceId: Long?,
    val utf16Start: Int,
    val utf16End: Int,
    val surface: String,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * A timed excerpt with recoverable text boundaries. A bare list of timestamps
 * cannot produce one of these; only validated annotations or a reliably mapped
 * enhanced-LRC source may. [candidateId] separates competing alternatives.
 */
data class PracticeWordTiming(
    val utf16Start: Int,
    val utf16End: Int,
    val startMs: Long,
    val endMs: Long,
    val estimated: Boolean = false,
    val source: String = "",
    val candidateId: String = "",
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/**
 * The seam importers feed. [PracticeWordTimingSource.Empty] keeps legacy songs
 * editable; [EnhancedLrcWordTimingSource] supplies recovered inline timings.
 * Word selection never guesses times from token order or equal division.
 */
fun interface PracticeWordTimingSource {
    fun timingsFor(line: LyricLineEntity): List<PracticeWordTiming>

    companion object {
        val Empty: PracticeWordTimingSource = PracticeWordTimingSource { emptyList() }
    }
}

data class PracticeWordCandidate(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val estimated: Boolean,
    val source: String,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** One selectable chip cut from the original lyric text, never a translation. */
data class PracticeWordToken(
    val text: String,
    val utf16Start: Int,
    val utf16End: Int,
    val occurrenceId: Long? = null,
    val startMs: Long? = null,
    val endMs: Long? = null,
    val estimated: Boolean = false,
    val source: String = "",
    val candidates: List<PracticeWordCandidate> = emptyList(),
) : Serializable {
    val timed: Boolean get() = startMs != null && endMs != null

    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

data class PracticeTokenization(
    val tokens: List<PracticeWordToken>,
    /** A timing overlapped a token without giving it a complete boundary. */
    val partialEvidence: Boolean,
    val hasUntimedText: Boolean,
) : Serializable {
    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** The learner's text selection, kept with the shared draft across layouts. */
data class PracticeWordSelection(
    val utf16Start: Int,
    val utf16End: Int,
    val text: String,
    val startMs: Long?,
    val endMs: Long?,
    val estimated: Boolean = false,
    val source: String = "",
    val occurrenceId: Long? = null,
    /** A manual boundary edit after the tap: no tap is pending any more. */
    val rangeOverridden: Boolean = false,
    /**
     * Ticket 31: the id of the competing timing explicitly chosen for this
     * text span. Empty until a learner picks one; it travels with the draft
     * across layouts and rotation, and never changes the timings it chose
     * from (P13).
     */
    val candidateId: String = "",
) : Serializable {
    val timed: Boolean get() = startMs != null && endMs != null

    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

/** [anchorTokenIndex] -1 means no unfinished second tap. */
data class PracticeWordGesture(
    val anchorTokenIndex: Int = -1,
    val selection: PracticeWordSelection? = null,
) : Serializable {
    fun afterManualEdit(): PracticeWordGesture = copy(
        anchorTokenIndex = -1,
        selection = selection?.copy(rangeOverridden = true),
    )

    fun clearAnchor(): PracticeWordGesture = copy(anchorTokenIndex = -1)

    companion object {
        private const val serialVersionUID: Long = 1L
    }
}

data class PracticeWordTapResult(
    val gesture: PracticeWordGesture,
    /** null keeps the current audio range: untimed text never invents a time. */
    val startMs: Long?,
    val endMs: Long?,
    val audition: Boolean,
    val hint: String,
)

/**
 * Ticket 31: apply a competing timing to the selection the learner already
 * made. Only the time, estimate, source and chosen-candidate id change — the
 * occurrence id, the UTF-16 span and the original text are the selection and
 * stay put. This is a pure gesture transition: it writes no clip, edits no
 * timing source and leaves both inputs untouched (P13). The caller mirrors
 * the resulting time into the shared editor draft so 试听, 循环 and 保存 use it.
 */
fun applyPracticeWordCandidate(
    gesture: PracticeWordGesture,
    candidate: PracticeWordCandidate,
): PracticeWordGesture {
    val selection = gesture.selection ?: return gesture
    return gesture.copy(
        anchorTokenIndex = -1,
        selection = selection.copy(
            startMs = candidate.startMs,
            endMs = candidate.endMs,
            estimated = candidate.estimated,
            source = candidate.source,
            candidateId = candidate.id,
            rangeOverridden = false,
        ),
    )
}

private data class Span(val start: Int, val end: Int) : Comparable<Span> {
    override fun compareTo(other: Span): Int =
        compareValuesBy(this, other, { it.start }, { it.end })
}

/** One chip per code point in [from, to), never splitting a surrogate pair. */
private fun addCodePointSpans(text: String, from: Int, to: Int, into: MutableList<Span>) {
    var offset = from.coerceAtLeast(0)
    val end = to.coerceAtMost(text.length)
    while (offset < end) {
        val next = text.offsetByCodePoints(offset, 1)
        into += Span(offset, next)
        offset = next
    }
}

/** Lyric-position order for two tap targets, independent of their chip index. */
private fun compareWordSpans(a: PracticeWordToken, b: PracticeWordToken): Int =
    compareValuesBy(a, b, { it.utf16Start }, { it.utf16End })

/**
 * Builds chips from the displayed original line.
 *
 * Position is the identity: whitespace runs, occurrence spans and the gaps
 * between them (unlisted particles) are all addressed by UTF-16 offsets. A
 * source form that disagrees with the displayed original is dropped, so a
 * mismatch can never silently bind a timing to a different word.
 */
internal fun tokenizePracticeWords(
    lineText: String,
    occurrences: List<PracticeWordOccurrence> = emptyList(),
    timings: List<PracticeWordTiming> = emptyList(),
): PracticeTokenization {
    val validOccurrences = occurrences.filter { occurrence ->
        occurrence.utf16Start in lineText.indices &&
            occurrence.utf16End in (occurrence.utf16Start + 1)..lineText.length &&
            (occurrence.surface.isBlank() ||
                lineText.substring(occurrence.utf16Start, occurrence.utf16End) == occurrence.surface)
    }
    // A line written without separators is one \S+ run. Treating that run as a
    // single word hides every character a language pack skipped, so unspaced
    // lines use the occurrence-plus-gap path instead of the whitespace path.
    val hasSeparators = lineText.any { it.isWhitespace() }
    val wordSpans = if (hasSeparators) {
        Regex("\\S+").findAll(lineText).map { Span(it.range.first, it.range.last + 1) }.toList()
    } else emptyList()
    val occurrenceSpans = validOccurrences.map { Span(it.utf16Start, it.utf16End) }
    val baseSpans = buildList {
        addAll(wordSpans)
        addAll(occurrenceSpans)
        if (!hasSeparators) {
            // Unspaced scripts: every character between (and beside) a known
            // occurrence stays selectable. Walk gaps by code point so an
            // adjacent supplementary character keeps its surrogate pair.
            // cursor only moves forward, so overlapping occurrences cannot
            // produce a backwards substring or drop a trailing gap.
            var cursor = 0
            occurrenceSpans.sorted().forEach { span ->
                addCodePointSpans(lineText, cursor, span.start, this)
                cursor = maxOf(cursor, span.end)
            }
            addCodePointSpans(lineText, cursor, lineText.length, this)
        }
    }.distinct().sorted()

    val tokens = baseSpans.map { span ->
        val exact = timings.filter { it.utf16Start == span.start && it.utf16End == span.end }
        val primary = exact.firstOrNull()
        val occurrence = validOccurrences.firstOrNull {
            it.utf16Start == span.start && it.utf16End == span.end
        }
        PracticeWordToken(
            text = lineText.substring(span.start, span.end),
            utf16Start = span.start,
            utf16End = span.end,
            occurrenceId = occurrence?.occurrenceId,
            startMs = primary?.startMs,
            endMs = primary?.endMs,
            estimated = primary?.estimated ?: false,
            source = primary?.source.orEmpty(),
            candidates = exact.drop(1).map {
                PracticeWordCandidate(
                    id = it.candidateId,
                    startMs = it.startMs,
                    endMs = it.endMs,
                    estimated = it.estimated,
                    source = it.source,
                )
            },
        )
    }.toMutableList()

    var partialEvidence = false
    timings.forEach { timing ->
        val covered = baseSpans.filter {
            it.start >= timing.utf16Start && it.end <= timing.utf16End
        }
        val exactSpan = covered.firstOrNull {
            it.start == timing.utf16Start && it.end == timing.utf16End
        }
        if (exactSpan == null && covered.isEmpty()) {
            val overlaps = baseSpans.any {
                it.start < timing.utf16End && it.end > timing.utf16Start
            }
            if (overlaps) partialEvidence = true
            return@forEach
        }
        if (covered.size <= 1) return@forEach
        // A phrase with only phrase-level timing: expose its real bounds as one
        // additional chip and leave the individual words untimed.
        val first = covered.first()
        val last = covered.last()
        if (first.start == timing.utf16Start && last.end == timing.utf16End) {
            tokens += PracticeWordToken(
                text = lineText.substring(timing.utf16Start, timing.utf16End),
                utf16Start = timing.utf16Start,
                utf16End = timing.utf16End,
                occurrenceId = validOccurrences.firstOrNull {
                    it.utf16Start == timing.utf16Start && it.utf16End == timing.utf16End
                }?.occurrenceId,
                startMs = timing.startMs,
                endMs = timing.endMs,
                estimated = timing.estimated,
                source = timing.source,
                candidates = timings.filter {
                    it !== timing && it.utf16Start == timing.utf16Start &&
                        it.utf16End == timing.utf16End && it.candidateId != timing.candidateId
                }.map {
                    PracticeWordCandidate(it.candidateId, it.startMs, it.endMs, it.estimated, it.source)
                },
            )
        }
    }

    return PracticeTokenization(
        tokens = tokens,
        partialEvidence = partialEvidence,
        hasUntimedText = tokens.any { !it.timed },
    )
}

/**
 * One tracer-bullet transition of the two-tap gesture. The same pure function
 * drives the song editor, the lexeme card and a revealed review answer.
 */
fun applyPracticeWordTap(
    gesture: PracticeWordGesture,
    tokenIndex: Int,
    tokens: List<PracticeWordToken>,
    lineText: String,
): PracticeWordTapResult {
    if (tokenIndex !in tokens.indices) {
        return PracticeWordTapResult(gesture, null, null, false, "点选原句中的词")
    }
    val anchor = gesture.anchorTokenIndex.takeIf { it in tokens.indices }
    if (anchor == null) {
        val token = tokens[tokenIndex]
        val selection = PracticeWordSelection(
            utf16Start = token.utf16Start,
            utf16End = token.utf16End,
            text = token.text,
            startMs = token.startMs,
            endMs = token.endMs,
            estimated = token.estimated,
            source = token.source,
            occurrenceId = token.occurrenceId,
        )
        val hint = when {
            !selection.timed -> "$PRACTICE_WORD_HINT_NEXT · $PRACTICE_WORD_HINT_MANUAL"
            selection.estimated -> "$PRACTICE_WORD_HINT_NEXT · $PRACTICE_WORD_HINT_ESTIMATE"
            else -> PRACTICE_WORD_HINT_NEXT
        }
        return PracticeWordTapResult(
            gesture = PracticeWordGesture(tokenIndex, selection),
            startMs = token.startMs,
            endMs = token.endMs,
            audition = token.timed,
            hint = hint,
        )
    }
    val tapped = tokens[tokenIndex]
    val anchored = tokens[anchor]
    // Chip order is not lyric order: tokenizePracticeWords appends phrase chips
    // after word chips. Order the pair by their UTF-16 ranges in the ORIGINAL
    // line instead, so tapping a phrase before or after one of its words gives
    // the same text span and time boundaries.
    val (earlier, later) = if (compareWordSpans(anchored, tapped) <= 0) {
        anchored to tapped
    } else {
        tapped to anchored
    }
    val from = minOf(earlier.utf16Start, later.utf16Start)
    val to = minOf(maxOf(earlier.utf16End, later.utf16End), lineText.length)
    // A boundary is supported only by a unit that actually reaches it. For
    // contained/overlapping units this keeps the outer unit's time instead of
    // borrowing the inner unit's end for an outer text boundary.
    val startToken = listOf(earlier, later)
        .filter { it.utf16Start == from && it.startMs != null }
        .minByOrNull { it.utf16End }
    val endToken = listOf(earlier, later)
        .filter { it.utf16End == to && it.endMs != null }
        .maxByOrNull { it.utf16Start }
    val candidateStartMs = startToken?.startMs
    val candidateEndMs = endToken?.endMs
    // Missing or inverted bounds keep the current audio range: no invented
    // 50 ms fallback and no half-populated selection.
    val timesSupported = candidateStartMs != null && candidateEndMs != null &&
        candidateStartMs < candidateEndMs
    val startMs = candidateStartMs.takeIf { timesSupported }
    val endMs = candidateEndMs.takeIf { timesSupported }
    val selection = PracticeWordSelection(
        utf16Start = from,
        utf16End = to,
        text = lineText.substring(from, to),
        startMs = startMs,
        endMs = endMs,
        estimated = earlier.estimated || later.estimated,
        source = if (earlier.source == later.source) earlier.source else "",
        occurrenceId = if (earlier.occurrenceId == later.occurrenceId) earlier.occurrenceId else null,
    )
    val hint = when {
        !selection.timed -> "$PRACTICE_WORD_HINT_START · $PRACTICE_WORD_HINT_MANUAL"
        selection.estimated -> "$PRACTICE_WORD_HINT_START · $PRACTICE_WORD_HINT_ESTIMATE"
        else -> PRACTICE_WORD_HINT_START
    }
    return PracticeWordTapResult(
        gesture = PracticeWordGesture(-1, selection),
        startMs = selection.startMs,
        endMs = selection.endMs,
        audition = selection.timed,
        hint = hint,
    )
}
