package com.lyricautopsy.app.pronunciation

import com.lyricautopsy.app.data.PronunciationLinkEntity
import com.lyricautopsy.app.library.NewLexemeDraft
import com.lyricautopsy.app.library.NewLexemePersonalAudio

/** Immutable snapshot of a dictionary-only annotation before resolution. */
data class DetachedSourceSnapshot(
    val targetId: Long,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val dictionarySource: String?,
    val flagged: Boolean,
    val readingNote: String?,
    val links: List<PronunciationLinkEntity> = emptyList(),
) {
    val linkCount: Int get() = links.size
    val starredCount: Int get() = links.count { it.preferred == 1 }
}

/** Existing lexeme candidate and its personal pronunciation data. */
data class ResolutionTargetSummary(
    val lexemeId: Long,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val reading: String?,
    val meaning: String?,
    val recognitionDefault: Int?,
    val targetId: Long?,
    val flagged: Boolean,
    val readingNote: String?,
    val links: List<PronunciationLinkEntity> = emptyList(),
) {
    val linkCount: Int get() = links.size
    val starredCount: Int get() = links.count { it.preferred == 1 }
}

/**
 * Preview shown before moving a detached annotation onto an existing lexeme.
 * [mergedNote] follows: non-blank destination note first, otherwise source note;
 * both notes are displayed in preview so a competing source note is never hidden.
 */
data class DetachedLinkCandidatePreview(
    val source: DetachedSourceSnapshot,
    val destination: ResolutionTargetSummary,
    val mergedFlagged: Boolean,
    val mergedNote: String?,
    val mergedLinkCount: Int,
    val sharedLinkCount: Int,
    val preferredWinnerUuid: String?,
    val hasNoteConflict: Boolean,
    val hasStarConflict: Boolean,
    val hasCompetingPersonalData: Boolean,
)

/** Candidate list for 关联已有词条. Never selects or moves a target by itself. */
data class DetachedLinkOptions(
    val source: DetachedSourceSnapshot,
    val candidates: List<DetachedLinkCandidatePreview>,
) {
    fun requiresConflictWarningFor(candidate: DetachedLinkCandidatePreview?): Boolean =
        candidate != null && (candidates.size >= 2 || candidate.hasCompetingPersonalData)
}

/** Identity and field expectations captured from a preview; re-checked in the write transaction. */
data class DetachedResolutionExpectation(
    val sourceTargetId: Long,
    val sourceDisplayForm: String,
    val sourceFlagged: Boolean,
    val sourceReadingNote: String?,
    val destinationLexemeId: Long,
    val destinationTargetId: Long?,
    val destinationFlagged: Boolean,
    val destinationReadingNote: String?,
)

sealed interface DetachedResolutionResult {
    data class Success(val lexemeId: Long, val targetId: Long) : DetachedResolutionResult
    data class Stale(val reason: String) : DetachedResolutionResult
    data class Failed(val reason: String) : DetachedResolutionResult
}

object DetachedPronunciationResolutionPolicy {
    const val SOURCE_REMOVED_LABEL = "原词典已移除"
    const val STALE_MESSAGE = "存疑标注或目标词条在预览后已变化，未移动任何数据，请重新确认。"

    fun mergeFlagged(destFlagged: Boolean, sourceFlagged: Boolean): Boolean = destFlagged || sourceFlagged

    fun mergeNote(destNote: String?, sourceNote: String?): String? =
        destNote?.takeIf { it.isNotBlank() } ?: normalizeReadingNote(sourceNote)

    /** Destination's star wins by default; source's star is used only when destination has none. */
    fun preferredWinner(
        sourceLinks: List<PronunciationLinkEntity>,
        destLinks: List<PronunciationLinkEntity>,
    ): String? = destLinks.firstOrNull { it.preferred == 1 }?.recordingUuid
        ?: sourceLinks.firstOrNull { it.preferred == 1 }?.recordingUuid

    fun buildCandidatePreview(
        source: DetachedSourceSnapshot,
        destination: ResolutionTargetSummary,
    ): DetachedLinkCandidatePreview {
        val destUuids = destination.links.map { it.recordingUuid }.toSet()
        val sourceUuids = source.links.map { it.recordingUuid }.toSet()
        val shared = (destUuids intersect sourceUuids).size
        val mergedLinks = destination.linkCount + source.linkCount - shared
        val noteConflict = !destination.readingNote.isNullOrBlank() &&
            !source.readingNote.isNullOrBlank() &&
            destination.readingNote != source.readingNote
        val starConflict = source.starredCount > 0 && destination.starredCount > 0 &&
            preferredWinner(source.links, destination.links) != null &&
            destination.links.firstOrNull { it.preferred == 1 }?.recordingUuid !=
            source.links.firstOrNull { it.preferred == 1 }?.recordingUuid
        val competing = noteConflict || starConflict || source.linkCount > 0 || destination.linkCount > 0 ||
            (!destination.readingNote.isNullOrBlank()) || destination.flagged
        return DetachedLinkCandidatePreview(
            source = source,
            destination = destination,
            mergedFlagged = mergeFlagged(destination.flagged, source.flagged),
            mergedNote = mergeNote(destination.readingNote, source.readingNote),
            mergedLinkCount = mergedLinks,
            sharedLinkCount = shared,
            preferredWinnerUuid = preferredWinner(source.links, destination.links),
            hasNoteConflict = noteConflict,
            hasStarConflict = starConflict,
            hasCompetingPersonalData = competing,
        )
    }

    fun canConfirmSelection(options: DetachedLinkOptions, selectedLexemeId: Long?): Boolean =
        selectedLexemeId != null && options.candidates.any { it.destination.lexemeId == selectedLexemeId }

    fun expectationFor(
        source: DetachedSourceSnapshot,
        preview: DetachedLinkCandidatePreview,
    ): DetachedResolutionExpectation = DetachedResolutionExpectation(
        sourceTargetId = source.targetId,
        sourceDisplayForm = source.displayForm,
        sourceFlagged = source.flagged,
        sourceReadingNote = source.readingNote,
        destinationLexemeId = preview.destination.lexemeId,
        destinationTargetId = preview.destination.targetId,
        destinationFlagged = preview.destination.flagged,
        destinationReadingNote = preview.destination.readingNote,
    )

    fun isSourceFresh(
        currentLexemeId: Long?,
        currentDisplayForm: String?,
        currentFlagged: Boolean?,
        currentReadingNote: String?,
        expected: DetachedResolutionExpectation,
    ): Boolean = currentLexemeId == null &&
        currentDisplayForm == expected.sourceDisplayForm &&
        currentFlagged == expected.sourceFlagged &&
        currentReadingNote == expected.sourceReadingNote

    fun isDestinationFresh(
        destinationExists: Boolean?,
        currentDestTargetId: Long?,
        currentDestFlagged: Boolean?,
        currentDestReadingNote: String?,
        expected: DetachedResolutionExpectation,
    ): Boolean = destinationExists == true &&
        currentDestTargetId == expected.destinationTargetId &&
        (expected.destinationTargetId == null ||
            (currentDestFlagged == expected.destinationFlagged &&
                currentDestReadingNote == expected.destinationReadingNote))
}

/** Public seam for recovering dictionary-only annotations after source removal. */
interface DetachedPronunciationResolutionRepository {
    /** Candidate previews for same-language, same-headword lexemes only. Null if source moved/missing. */
    suspend fun loadLinkOptions(sourceTargetId: Long): DetachedLinkOptions?

    /** Clears only `flagged`, preserving `readingNote` on a dictionary-only target. */
    suspend fun clearDetachedFlag(sourceTargetId: Long): PreferenceMutationResult

    /** Atomically creates one new lexeme (policy defaults/preference) and moves the annotation onto it. */
    suspend fun createLexemeFromDetached(
        sourceTargetId: Long,
        draft: NewLexemeDraft,
        expectedSource: DetachedSourceSnapshot,
        personalAudio: NewLexemePersonalAudio? = null,
    ): DetachedResolutionResult

    /** Atomically merges/moves source annotation onto an explicitly chosen existing lexeme. */
    suspend fun linkDetachedToLexeme(
        sourceTargetId: Long,
        candidateLexemeId: Long,
        expected: DetachedResolutionExpectation,
    ): DetachedResolutionResult
}
