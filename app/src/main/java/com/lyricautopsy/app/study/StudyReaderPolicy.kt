package com.lyricautopsy.app.study

import com.lyricautopsy.app.data.Familiarity
import com.lyricautopsy.app.data.LineLexeme

/**
 * Ticket 15 · Storyboard A · Database guide section 4
 *
 * Pure presentation policy for the Song reader's study markers, scope summary
 * and Lexeme-tab status. Everything derives from the shared [StudyScopeRow]
 * projection and the active version's Occurrences; nothing here re-derives
 * eligibility or writes any state.
 */
enum class StudyStatus(val label: String) {
    MASTERED("已掌握"),
    FORCE("强制学习"),
    IGNORE("忽略"),
    IN_SCOPE("范围内"),
    OUT_OF_SCOPE("范围外"),
}

/**
 * Readable status of one Lexeme in the Song's 词条 tab.
 *
 * An explicit **ignore** wins first because it removes the Lexeme from study.
 * Mastery then wins over a scope or force status: a mastered word is never
 * marked even when forced into scope. Otherwise a **force** exception explains
 * inclusion, and a followed Lexeme is in or out of the selected scope.
 */
fun studyStatus(row: StudyScopeRow?): StudyStatus {
    val scopeRow = row ?: return StudyStatus.OUT_OF_SCOPE
    val preference = StudyPreference.fromStorageKey(scopeRow.preference)
    val familiarity = Familiarity.fromStorageKey(scopeRow.familiarity)
    return when {
        preference == StudyPreference.IGNORE -> StudyStatus.IGNORE
        familiarity == Familiarity.KNOWN -> StudyStatus.MASTERED
        preference == StudyPreference.FORCE -> StudyStatus.FORCE
        scopeRow.isInScope -> StudyStatus.IN_SCOPE
        else -> StudyStatus.OUT_OF_SCOPE
    }
}

fun studyStatusLabel(row: StudyScopeRow?): String = studyStatus(row).label

/** One eligible Occurrence span in an original line (UTF-16 offsets). */
data class StudyMarkerSpan(
    val occurrenceId: Long,
    val lexemeId: Long,
    val utf16Start: Int,
    val utf16End: Int,
    val surface: String,
)

/**
 * Every eligible Occurrence in [lexemes], including repeats on the same line.
 * [markedLexemeIds] is the set of projection rows with `marked = 1`; words not
 * in that set stay ordinary text. Invalid or out-of-range offsets are dropped
 * so a stale persisted offset can never crash the reader.
 */
fun markedSpans(
    lexemes: List<LineLexeme>,
    markedLexemeIds: Set<Long>,
    lineText: String? = null,
): List<StudyMarkerSpan> {
    if (markedLexemeIds.isEmpty()) return emptyList()
    val limit = lineText?.length ?: Int.MAX_VALUE
    return lexemes.asSequence()
        .filter { it.lexemeId in markedLexemeIds }
        .filter { it.utf16Start >= 0 && it.utf16End > it.utf16Start && it.utf16End <= limit }
        .map {
            StudyMarkerSpan(
                occurrenceId = it.occurrenceId,
                lexemeId = it.lexemeId,
                utf16Start = it.utf16Start,
                utf16End = it.utf16End,
                surface = it.surface,
            )
        }
        .sortedWith(
            compareBy<StudyMarkerSpan> { it.utf16Start }
                .thenBy { it.utf16End }
                .thenBy { it.occurrenceId },
        )
        .toList()
}

/** Display text for the current Song's scope summary (all languages of the active version). */
fun studyScopeSummaryText(summary: TrackScopeSummary): String =
    "学习范围 · 本曲 ${summary.totalLexemes} 词 · 范围内 ${summary.inScopeLexemes} · 可标记 ${summary.markedLexemes}"

/**
 * Explains a zero marker count without hiding lyrics or locking lookup:
 * an empty Song, an empty selected scope, or an all-mastered in-scope set.
 * Returns null when at least one Occurrence is eligible for a marker.
 */
fun studyScopeZeroReason(summary: TrackScopeSummary): String? = when {
    summary.markedLexemes > 0 -> null
    summary.totalLexemes == 0 -> "本曲当前没有可标记的词条。"
    summary.inScopeLexemes == 0 ->
        "本曲词条都不在当前学习范围（未选择分组或已忽略），因此没有可标记的词条。"
    else -> "学习范围内的词条均已掌握，暂无可标记的词条。"
}
