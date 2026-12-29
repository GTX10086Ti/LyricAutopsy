package com.lyricautopsy.app.library

import com.lyricautopsy.app.data.LexemeProvenance
import com.lyricautopsy.app.data.LineLexeme

/**
 * One learning unit of a single song, folded from its flat [LineLexeme] rows.
 *
 * [occurrences] are all places the lexeme appears in this song, ordered by line
 * then by text offset; the first one is the card's representative context
 * (original line, Surface, offsets) and every occurrence still keeps its own
 * range for highlighting.
 *
 * The two meaning fields are kept apart by **provenance**, never by mere
 * presence: [dictionaryMeaning] is the head form's dictionary gloss
 * ([com.lyricautopsy.app.data.LexemeEntity.baseMeaning], or the T06 fallback that
 * copies that gloss onto an occurrence and labels it `DICTIONARY`), while
 * [contextualMeaning] is a real per-line sense and only comes from an occurrence
 * whose provenance is `GENERATED`. A `DICTIONARY` occurrence meaning is the same
 * gloss as the base meaning, so it must never be shown as "语境义".
 *
 * This model is a **read-only browsing** view. Single-song browsing never writes
 * Review State or Review Event rows: the global SRS schedule belongs to the
 * review tickets and its due dates must not move because a learner opened a
 * song and looked at a word.
 */
data class BrowsedLexeme(
    val lexemeId: Long,
    val normalizedForm: String,
    val displayForm: String,
    val reading: String?,
    val ipa: String?,
    val partOfSpeech: String?,
    val dictionaryMeaning: String?,
    val contextualMeaning: String?,
    val occurrences: List<LineLexeme>,
    /** Ticket 04: the saved row columns are a learner-created creation snapshot. */
    val learnerCreated: Boolean = false,
    /** Ticket 04: optional learner-written recall cue of a created entry. */
    val recallCue: String? = null,
) {
    /** The exact form as written in the first occurrence's line. */
    val surface: String get() = occurrences.first().surface

    val occurrenceCount: Int get() = occurrences.size

    /** A genuine contextual sense wins; otherwise the dictionary meaning. */
    val meaning: String? get() = contextualMeaning ?: dictionaryMeaning

    /** Labels the source by which field actually carries a meaning, not by luck. */
    val meaningSource: LexemeMeaningSource get() = when {
        contextualMeaning != null -> LexemeMeaningSource.CONTEXTUAL
        dictionaryMeaning != null -> LexemeMeaningSource.DICTIONARY
        else -> LexemeMeaningSource.NONE
    }
}

/** Where the shown meaning came from; stated in text so it never relies on color. */
enum class LexemeMeaningSource(val label: String) {
    CONTEXTUAL("语境义"),
    DICTIONARY("词典基义"),
    NONE("暂无释义"),
}

/**
 * Grammar hints need a Grammar Pack, which does not exist yet. That absence is a
 * *normal* browsing state, not an error: the card states it in neutral text.
 */
enum class GrammarHintState(val label: String) {
    NOT_GENERATED("语法提示：未生成"),
}

/**
 * Folds the flat track projection into one entry per lexeme.
 *
 * Order is the lexeme's first appearance in the song (the projection is already
 * line-then-offset ordered), so the grouped list is deterministic. Ticket 17
 * removed the session shuffle: layout A browses the cards in reading order, a
 * repeated lexeme stays one entry and two distinct identities with the same
 * spelling stay two entries.
 *
 * Meanings are split by provenance: T06 stores the dictionary gloss on both
 * [LineLexeme.baseMeaning] and the occurrence's `contextualMeaning` with
 * `provenance=DICTIONARY`, so that occurrence value is a dictionary meaning, not
 * a contextual one. Only a `GENERATED` occurrence meaning is a real per-line
 * sense.
 */
fun groupTrackLexemes(rows: List<LineLexeme>): List<BrowsedLexeme> =
    rows.groupBy { it.lexemeId }.map { (lexemeId, occurrences) ->
        val ordered = occurrences.sortedWith(
            compareBy<LineLexeme> { it.lineOrder }
                .thenBy { it.utf16Start }
                .thenBy { it.occurrenceId },
        )
        val head = ordered.first()
        BrowsedLexeme(
            lexemeId = lexemeId,
            normalizedForm = head.normalizedForm,
            displayForm = head.displayForm,
            reading = head.reading,
            ipa = head.ipa,
            partOfSpeech = head.partOfSpeech,
            // Prefer the lexeme's own dictionary meaning; fall back to the T06
            // occurrence copy only when it is explicitly labelled DICTIONARY.
            // A learner-created entry resolves only its saved creation snapshot
            // (including an original blank), never an occurrence's copied gloss.
            dictionaryMeaning = if (head.learnerCreated) {
                head.baseMeaning
            } else {
                head.baseMeaning ?: ordered.firstNotNullOfOrNull { occurrence ->
                    if (occurrence.provenance == LexemeProvenance.DICTIONARY.storageKey) {
                        occurrence.contextualMeaning
                    } else {
                        null
                    }
                }
            },
            // A per-line sense is only real when its provenance says a rule
            // generated it for this line; a DICTIONARY occurrence value is the
            // base gloss and must not masquerade as "语境义".
            contextualMeaning = ordered.firstNotNullOfOrNull { occurrence ->
                if (occurrence.provenance == LexemeProvenance.GENERATED.storageKey) {
                    occurrence.contextualMeaning
                } else {
                    null
                }
            },
            occurrences = ordered,
            learnerCreated = head.learnerCreated,
            recallCue = head.recallCue,
        )
    }
