package com.lyricautopsy.app.lexicon

import com.lyricautopsy.app.model.SupportedLanguage

/** One place where a lexeme was found inside a single lyric line. */
data class ExtractedOccurrence(
    val surface: String,
    val utf16Start: Int,
    val utf16End: Int,
)

/**
 * A lexeme found in one line, with every occurrence of it in that line.
 * Dictionary fields are optional because the core pack does not cover every word.
 *
 * [reading] is the kana reading a Japanese pack exposes; English fills [ipa]
 * instead and leaves [reading] null, so the two never stand in for each other.
 */
data class ExtractedLexeme(
    val normalizedForm: String,
    val displayForm: String,
    val partOfSpeech: String?,
    val ipa: String?,
    val reading: String?,
    val meaning: String?,
    val occurrences: List<ExtractedOccurrence>,
)

/** Result of running one pack over one line's display text. */
data class ExtractedLine(
    val language: SupportedLanguage,
    val text: String,
    val lexemes: List<ExtractedLexeme>,
)

/**
 * Pure, database-free extraction: pack in, lexemes out.
 *
 * Rules:
 * - tokens come from [LanguagePack.tokenize], so tokenization/normalization/
 *   lemmatization are entirely language-pack driven;
 * - stop words are skipped (a phrase containing them is kept as a phrase);
 * - tokens sharing a head form become one [ExtractedLexeme] with several
 *   occurrences, which is what keeps repeated hits from duplicating a review unit.
 */
object LexemeExtractor {
    fun extract(pack: LanguagePack, text: String): ExtractedLine {
        if (text.isBlank()) return ExtractedLine(pack.language, text, emptyList())

        val grouped = LinkedHashMap<String, MutableList<TokenSpan>>()
        for (span in pack.tokenize(text)) {
            if (!span.isPhrase && pack.isStopWord(span.surface)) continue
            grouped.getOrPut(span.lemma) { mutableListOf() } += span
        }

        val lexemes = grouped.map { (lemma, spans) ->
            ExtractedLexeme(
                normalizedForm = lemma,
                // The learner sees the surface exactly as it appears in the line.
                displayForm = spans.first().surface,
                partOfSpeech = pack.partOfSpeech(lemma),
                ipa = pack.ipa(lemma),
                reading = pack.reading(lemma),
                meaning = pack.meaning(lemma),
                occurrences = spans.map {
                    ExtractedOccurrence(
                        surface = it.surface,
                        utf16Start = it.utf16Start,
                        utf16End = it.utf16End,
                    )
                },
            )
        }
        return ExtractedLine(pack.language, text, lexemes)
    }
}
