package com.lyricautopsy.app.pronunciation

import kotlinx.coroutines.flow.Flow

/** Current independent flag and private reading note of one pronunciation owner. */
data class PronunciationFlagState(
    val flagged: Boolean = false,
    val readingNote: String? = null,
)

/**
 * One pronunciation target projected with display and search context.
 * [lexemeId] is null for a dictionary-only target (owned by source + language +
 * normalized headword, never by headword spelling alone).
 */
data class FlaggedPronunciationEntry(
    val targetId: Long,
    val lexemeId: Long?,
    val dictionarySource: String?,
    val language: String,
    val normalizedForm: String,
    val displayForm: String,
    val reading: String? = null,
    val meaning: String? = null,
    val flagged: Boolean = true,
    val readingNote: String? = null,
    /** True when a dictionary-only target's `(language, normalizedForm)` is absent from live `vocabulary_entries`. */
    val sourceRemoved: Boolean = false,
) {
    /** Portable owner identity: two peers sharing a headword never collide. */
    val ownerKey: String
        get() = if (lexemeId != null) {
            "lexeme:$lexemeId"
        } else {
            "dictionary:${dictionarySource.orEmpty()}:$language:$normalizedForm"
        }

    val isDictionaryOnly: Boolean get() = lexemeId == null

    /** Detached dictionary annotation whose source headword is currently missing. */
    val isDetached: Boolean get() = lexemeId == null && sourceRemoved
}

/**
 * Blank notes normalize to null so storage stays sparse; non-blank notes keep
 * the learner's exact text (clearing a flag never clears the note).
 */
fun normalizeReadingNote(raw: String?): String? = raw?.takeIf { it.isNotBlank() }

/**
 * Pure narrowing for the **发音存疑** filter. Only currently flagged owners are
 * returned, de-duplicated by owner identity, in deterministic order. An empty
 * query returns every flagged target; a non-empty query matches headword,
 * reading, meaning or note text (case-insensitive).
 */
fun filterFlaggedPronunciations(
    entries: List<FlaggedPronunciationEntry>,
    query: String,
): List<FlaggedPronunciationEntry> {
    val needle = query.trim()
    return entries.asSequence()
        .filter { it.flagged }
        .distinctBy { it.ownerKey }
        .filter { entry ->
            needle.isEmpty() ||
                entry.displayForm.contains(needle, ignoreCase = true) ||
                entry.normalizedForm.contains(needle, ignoreCase = true) ||
                entry.reading.orEmpty().contains(needle, ignoreCase = true) ||
                entry.meaning.orEmpty().contains(needle, ignoreCase = true) ||
                entry.readingNote.orEmpty().contains(needle, ignoreCase = true)
        }
        .sortedWith(compareBy({ it.normalizedForm }, { it.language }, { it.targetId }))
        .toList()
}

/** Public seam for personal pronunciation flags and reading notes. */
interface PronunciationFlagRepository {
    /** Observes flag/note for one owner; emits default false/null without creating a target row. */
    fun observeFlag(owner: LexemePronunciationOwner): Flow<PronunciationFlagState>

    /** Observes every currently flagged target for the search filter and 存疑 lists. */
    fun observeFlaggedTargets(): Flow<List<FlaggedPronunciationEntry>>

    /**
     * Explicit personal write of both fields together. Never changes written
     * reading, corrections, preferred voice, links, study scope or schedule.
     * Creates the sparse target row only when a flag or non-blank note exists.
     */
    suspend fun saveFlagAndNote(
        owner: LexemePronunciationOwner,
        displayForm: String,
        flagged: Boolean,
        readingNote: String?,
    ): PreferenceMutationResult
}
